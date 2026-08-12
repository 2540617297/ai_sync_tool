package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RawCliOutputChunk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 长任务 CLI 的启动请求；prompt 只通过 UTF-8 stdin 发送，不出现在进程命令行。 */
data class StructuredCliRequest(
    val runId: String,
    val command: List<String>,
    val workingDirectory: Path,
    val prompt: String,
    val timeout: Duration = Duration.ofMinutes(20),
)

/** CLI 完成结果；stdout/stderr 只供当前 Adapter 解析，调用方不得写普通日志。 */
data class StructuredCliResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val cancelled: Boolean,
    val timedOut: Boolean,
    val remainingProcessIds: List<Long> = emptyList(),
)

/** 用户取消后仍存在已跟踪进程时抛出的稳定异常，UI 必须展示 CANCEL_FAILED 而非成功停止。 */
class CliCancellationException(val remainingProcessIds: List<Long>) : IllegalStateException(
    if (remainingProcessIds.isEmpty()) "AI 分析已由用户停止" else "CLI 停止失败，仍存活 PID：${remainingProcessIds.joinToString()}",
)

/**
 * AI 识别专用结构化 CLI 执行器。
 *
 * 与 MCP 写后验证的 `SafeCommandRunner` 分离：本执行器支持 stdin、stdout/stderr 独立并发排空、
 * 长超时、原始 Chunk 回调和按 runId 终止完整进程树。用户取消只请求进程结束，不提前取消 Reader，
 * Reader 会继续读到 EOF，避免管道阻塞或丢失 CLI 的最终中断说明。
 */
class StructuredCliRunner {
    private data class RunningProcess(
        val process: Process,
        val cancelRequested: AtomicBoolean,
        val windowsJobObject: WindowsJobObject?,
        val observedDescendants: MutableSet<ProcessHandle> = ConcurrentHashMap.newKeySet(),
    )

    private val running = ConcurrentHashMap<String, RunningProcess>()

    /**
     * 启动并等待一个 CLI 任务。
     *
     * @param request 工作目录必须是普通目录；命令必须已经由受控 resolver 生成。
     * @param onRawOutput Reader 线程上的快速回调；实现不得执行阻塞数据库或 UI 操作。
     */
    suspend fun run(
        request: StructuredCliRequest,
        onRawOutput: (RawCliOutputChunk) -> Unit,
    ): StructuredCliResult = withContext(Dispatchers.IO) {
        require(request.command.isNotEmpty() && request.command.first().isNotBlank()) { "AI CLI 命令不能为空" }
        require(Files.isDirectory(request.workingDirectory)) { "AI CLI 工作目录不存在：${request.workingDirectory}" }
        require(!request.timeout.isZero && !request.timeout.isNegative && request.timeout <= Duration.ofHours(2)) {
            "AI CLI 超时必须在 1 毫秒到 2 小时之间"
        }
        val builder = ProcessBuilder(request.command)
            .directory(request.workingDirectory.toFile())
            .redirectErrorStream(false)
        applyEnvironmentWhitelist(builder.environment())
        val process = builder.start()
        // 必须在写入 prompt 前尽早加入 Job，减少包装器生成未受管后代的竞态窗口；失败时保留跨平台回退。
        val state = RunningProcess(process, AtomicBoolean(false), WindowsJobObject.attach(process.pid()))
        check(running.putIfAbsent(request.runId, state) == null) { "AI CLI 批次正在运行：${request.runId}" }

        val sequence = AtomicLong(0L)
        val readerPool = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "ai-recognition-cli-output").apply { isDaemon = true }
        }
        val stdoutFuture = readerPool.submit<String> {
            drain(process.inputStream, RawCliOutputChannel.STDOUT, sequence, onRawOutput)
        }
        val stderrFuture = readerPool.submit<String> {
            drain(process.errorStream, RawCliOutputChannel.STDERR, sequence, onRawOutput)
        }
        var timedOut = false
        try {
            process.outputStream.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                writer.write(request.prompt)
                writer.flush()
            }
            if (!process.waitFor(request.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                timedOut = true
                state.cancelRequested.set(true)
                terminateProcessTree(process)
            }
            // 无论正常完成、超时还是用户取消，都等 Reader 读到 EOF；强制终止后管道会关闭。
            val stdout = stdoutFuture.get(10, TimeUnit.SECONDS)
            val stderr = stderrFuture.get(10, TimeUnit.SECONDS)
            StructuredCliResult(
                exitCode = if (process.isAlive) -1 else process.exitValue(),
                stdout = stdout,
                stderr = stderr,
                cancelled = state.cancelRequested.get(),
                timedOut = timedOut,
                remainingProcessIds = buildList {
                    if (process.isAlive) add(process.pid())
                    addAll(state.observedDescendants.filter(ProcessHandle::isAlive).map(ProcessHandle::pid))
                }.distinct(),
            )
        } finally {
            running.remove(request.runId)
            state.windowsJobObject?.close()
            readerPool.shutdownNow()
            if (process.isAlive) terminateProcessTree(process)
        }
    }

    /**
     * 请求终止指定批次的 CLI 和当前可观察到的全部后代。
     *
     * 返回 `false` 表示批次已经结束或尚未启动；返回 `true` 仅表示取消请求已送达，最终是否完全终止
     * 由 [run] 的结果和会话状态确认。
     */
    fun cancel(runId: String): Boolean {
        val state = running[runId] ?: return false
        if (!state.cancelRequested.compareAndSet(false, true)) return true
        state.observedDescendants += runCatching { state.process.descendants().toList() }.getOrDefault(emptyList())
        runCatching { state.process.outputStream.close() }
        // Windows 先关闭 Job 由内核终止全部后代，再用 ProcessHandle 做跨平台回退和最终收尾。
        state.windowsJobObject?.close()
        terminateProcessTree(state.process)
        return true
    }

    /** 并发排空单个通道，并把结构化解析所需正文限制在 8 MiB。超量内容仍继续读取和回调。 */
    private fun drain(
        stream: InputStream,
        channel: RawCliOutputChannel,
        sequence: AtomicLong,
        onRawOutput: (RawCliOutputChunk) -> Unit,
    ): String = stream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
        val retained = StringBuilder()
        val buffer = CharArray(4096)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            val text = String(buffer, 0, count)
            runCatching {
                onRawOutput(
                    RawCliOutputChunk(
                        sequence = sequence.incrementAndGet(),
                        channel = channel,
                        receivedAt = Instant.now(),
                        text = text,
                    ),
                )
            }
            retained.append(text)
            if (retained.length > MAX_PROTOCOL_CHARACTERS) {
                // 结构化终态通常位于输出尾部，因此协议缓冲保留最新内容；原始控制台另有头尾保留策略。
                retained.delete(0, retained.length - MAX_PROTOCOL_CHARACTERS)
            }
        }
        retained.toString()
    }

    /**
     * 先正常终止，2 秒后再按“后代 → 根进程”顺序强制终止并复核。
     *
     * Windows 主路径先由 Job Object 终止完整进程组；本方法继续使用 Java ProcessHandle 覆盖非 Windows、
     * Job 分配失败和最终收尾。无法证明结束时调用方会得到仍存活的进程并标记取消失败。
     */
    private fun terminateProcessTree(process: Process) {
        val tracked = runCatching { process.descendants().toList() }.getOrDefault(emptyList())
        tracked.asReversed().forEach { handle -> runCatching { handle.destroy() } }
        runCatching { process.destroy() }
        runCatching { process.waitFor(GRACEFUL_TERMINATION_MILLIS, TimeUnit.MILLISECONDS) }
        tracked.asReversed().filter(ProcessHandle::isAlive).forEach { handle -> runCatching { handle.destroyForcibly() } }
        if (process.isAlive) runCatching { process.destroyForcibly() }
        runCatching { process.waitFor(FORCED_TERMINATION_MILLIS, TimeUnit.MILLISECONDS) }
    }

    /**
     * 仅继承 CLI 登录、可执行搜索、系统临时目录和代理所需环境；不把任意项目 SecretRef 注入子进程。
     * 厂商 API Key 若已由用户作为 CLI 登录方式放在当前环境中，需要保留才能维持正常认证。
     */
    private fun applyEnvironmentWhitelist(environment: MutableMap<String, String>) {
        val inherited = environment.toMap()
        environment.clear()
        inherited.forEach { (key, value) ->
            val upper = key.uppercase()
            if (upper in BASE_ENVIRONMENT_KEYS || AUTH_ENVIRONMENT_PREFIXES.any(upper::startsWith)) {
                environment[key] = value
            }
        }
    }

    private companion object {
        const val MAX_PROTOCOL_CHARACTERS = 8 * 1024 * 1024
        const val GRACEFUL_TERMINATION_MILLIS = 2_000L
        const val FORCED_TERMINATION_MILLIS = 3_000L
        val BASE_ENVIRONMENT_KEYS = setOf(
            "PATH", "PATHEXT", "COMSPEC", "SYSTEMROOT", "WINDIR", "USERPROFILE", "HOME",
            "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "LANG", "LC_ALL", "HTTP_PROXY", "HTTPS_PROXY",
            "NO_PROXY", "SSL_CERT_FILE", "SSL_CERT_DIR",
        )
        val AUTH_ENVIRONMENT_PREFIXES = listOf("OPENAI_", "ANTHROPIC_", "CLAUDE_", "CURSOR_")
    }
}
