package com.ttxp.aisync.infrastructure

import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

/** 不经过 shell 的只读外部命令执行边界，避免配置名称被解释为命令文本。 */
fun interface SafeCommandRunner {
    /**
     * 在指定工作目录执行参数数组。
     *
     * @param command 第一个元素是可执行文件，其余元素逐项传给 ProcessBuilder；不得为空。
     * @param workingDirectory 已验证存在的项目目录。
     * @param timeout 最大等待时间，超时后终止进程树。
     * @return 退出码和合并输出；调用方不得把原始输出直接写入普通日志。
     */
    fun run(command: List<String>, workingDirectory: Path, timeout: Duration): SafeCommandResult

    /**
     * 在不经过 shell 的前提下，为单次子进程增加受控环境变量。
     *
     * @param environmentOverrides 只在该子进程生效的 SecretRef 键值；调用方不得记录或复用。
     * 默认实现仅允许空 Map，以保持测试替身和不需要密钥的调用兼容；生产实现显式覆盖该方法。
     * @throws UnsupportedOperationException 非空注入交给不支持该能力的测试/第三方实现时抛出。
     */
    fun runWithEnvironment(
        command: List<String>,
        workingDirectory: Path,
        timeout: Duration,
        environmentOverrides: Map<String, String>,
    ): SafeCommandResult {
        require(environmentOverrides.isEmpty()) { "当前命令执行器不支持 SecretRef 环境注入" }
        return run(command, workingDirectory, timeout)
    }
}

/** ProcessBuilder 实现；不启用 `cmd /c`、PowerShell 或其它 shell。 */
object ProcessBuilderSafeCommandRunner : SafeCommandRunner {
    /** {@inheritDoc} */
    override fun run(command: List<String>, workingDirectory: Path, timeout: Duration): SafeCommandResult =
        runWithEnvironment(command, workingDirectory, timeout, emptyMap())

    /** {@inheritDoc} */
    override fun runWithEnvironment(
        command: List<String>,
        workingDirectory: Path,
        timeout: Duration,
        environmentOverrides: Map<String, String>,
    ): SafeCommandResult {
        require(command.isNotEmpty() && command.first().isNotBlank()) { "外部命令不能为空" }
        require(timeout.toMillis() in 1..60_000) { "工具验证超时必须在 1 毫秒到 60 秒之间" }
        require(environmentOverrides.keys.all(SAFE_ENVIRONMENT_KEY::matches)) { "SecretRef 环境变量键格式无效" }
        require(environmentOverrides.keys.none { it.uppercase() in RESERVED_ENVIRONMENT_KEYS }) {
            "SecretRef 不允许覆盖进程启动关键环境变量"
        }
        val processBuilder = ProcessBuilder(command)
            .directory(workingDirectory.toFile())
            .redirectErrorStream(true)
        val processEnvironment = processBuilder.environment()
        val isolatedEnvironment = isolateSafeCommandEnvironment(processEnvironment, environmentOverrides)
        processEnvironment.clear()
        processEnvironment.putAll(isolatedEnvironment)
        val process = try {
            processBuilder.start()
        } finally {
            // Process 已获得自己的环境快照后，立即从可变 builder Map 移除明文引用；String 本身无法
            // 主动清零，但不会被保存在执行结果、日志或长生命周期服务字段中。
            environmentOverrides.keys.forEach(processEnvironment::remove)
        }
        /*
         * `mcp list` 属于非交互检查，应用永远不会向子进程输入确认内容。ProcessBuilder 默认创建一条
         * 保持打开的 stdin 管道；若某个 CLI 在无控制台环境下尝试读取信任或认证确认，它会一直等待
         * 而且通常不先刷新提示文本，最终表现为“30 秒超时、无输出”。启动后立即关闭写端，让 CLI
         * 收到 EOF 并正常返回列表或明确错误，同时避免应用误替用户接受任何交互提示。
         */
        try {
            process.outputStream.close()
        } catch (failure: IOException) {
            // stdin 关闭失败后不能把一个可能正在等待输入的进程遗留在后台；先终止子孙，再终止父进程，
            // 随后把原异常交给验证服务归类为 CLI 启动不可用。
            process.descendants().forEach(ProcessHandle::destroyForcibly)
            process.destroyForcibly()
            throw failure
        }
        val outputReader = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mcp-tool-validation-output").apply { isDaemon = true }
        }
        // 必须与 waitFor 并发排空管道；若异常 CLI 输出超过系统管道容量，先 wait 再读会形成死锁。
        // 内存只保留前 64 KiB用于 Server 名匹配，超过部分继续读取但立即丢弃。
        val outputFuture = outputReader.submit<String> {
            process.inputStream.bufferedReader().use { reader ->
                val retained = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    val remaining = 65_536 - retained.length
                    if (remaining > 0) retained.append(buffer, 0, minOf(count, remaining))
                }
                retained.toString()
            }
        }
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly)
                process.destroyForcibly()
                /*
                 * 终止后尽量取得已经排空的前 64 KiB 输出，供上层完成密钥和路径脱敏后展示。异常本身
                 * 不把输出放进 message，避免未处理异常被普通日志记录时泄露外部进程正文。
                 */
                val retainedOutput = runCatching { outputFuture.get(2, TimeUnit.SECONDS) }.getOrDefault("")
                throw SafeCommandExecutionException(
                    reason = SafeCommandFailureReason.TIMEOUT,
                    retainedOutput = retainedOutput,
                    timeout = timeout,
                )
            }
            val output = runCatching { outputFuture.get(2, TimeUnit.SECONDS) }
                .getOrElse {
                    throw SafeCommandExecutionException(
                        reason = SafeCommandFailureReason.OUTPUT_READ_FAILED,
                        retainedOutput = "",
                        timeout = timeout,
                    )
                }
            return SafeCommandResult(process.exitValue(), output)
        } finally {
            outputReader.shutdownNow()
        }
    }

    /** SecretRef 来源键沿用跨工具环境变量可移植格式。 */
    private val SAFE_ENVIRONMENT_KEY = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /** 禁止密钥引用改变可执行文件搜索、动态库加载、Java 参数或 Windows 命令解释器。 */
    private val RESERVED_ENVIRONMENT_KEYS = setOf(
        "PATH",
        "PATHEXT",
        "COMSPEC",
        "SYSTEMROOT",
        "WINDIR",
        "LD_PRELOAD",
        "LD_LIBRARY_PATH",
        "DYLD_INSERT_LIBRARIES",
        "JAVA_TOOL_OPTIONS",
        "JDK_JAVA_OPTIONS",
        "_JAVA_OPTIONS",
    )

    /**
     * 只允许外部 CLI 启动、登录、代理和证书发现所需的宿主环境进入子进程。
     *
     * `NODE_OPTIONS`、`NODE_PATH`、Electron 标志、IDE 调试参数等未列入白名单；这些值来自 GUI
     * 宿主而非 MCP 定义，继承后可能让 `codex.cmd` 在输出前等待调试器或改变 Node 加载行为。
     */
    val BASE_ENVIRONMENT_KEYS = setOf(
        "PATH", "PATHEXT", "COMSPEC", "SYSTEMROOT", "WINDIR", "USERPROFILE", "HOME",
        "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "LANG", "LC_ALL",
        "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "SSL_CERT_FILE", "SSL_CERT_DIR",
    )

    /**
     * 仅保留明确的厂商认证键，不按 `OPENAI_*` 等前缀整段放行。
     *
     * Codex Desktop 可能通过同一前缀发布 app-server 管道或宿主控制变量；这些值不是 CLI 登录凭据，
     * 传入独立 `codex mcp list` 可能让子进程连接宿主并等待。具体 MCP 引用的任意变量仍由
     * overrides 注入，不受本集合限制。
     */
    val AUTH_ENVIRONMENT_KEYS = setOf(
        "OPENAI_API_KEY",
        "ANTHROPIC_API_KEY",
        "CLAUDE_CODE_OAUTH_TOKEN",
        "CURSOR_API_KEY",
    )
}

/**
 * 构造 MCP CLI 子进程的隔离环境快照。
 *
 * @param inherited GUI/JVM 当前环境；只读取，不修改。
 * @param overrides 当前 MCP 解析出的环境变量及应用固定的 `CODEX_HOME`。
 * @return 新 Map；基础白名单与厂商认证变量先继承，随后由 [overrides] 覆盖同名键。
 *
 * 调用方在进入本函数前已经拒绝 PATH、动态库和 JVM 启动类保留键，因此 MCP 配置不能借覆盖值改变
 * 可执行文件搜索或宿主运行时。函数不记录键值，测试只断言键集合和覆盖优先级。
 */
internal fun isolateSafeCommandEnvironment(
    inherited: Map<String, String>,
    overrides: Map<String, String>,
): Map<String, String> = buildMap {
    inherited.forEach { (key, value) ->
        val upper = key.uppercase()
        if (
            upper in ProcessBuilderSafeCommandRunner.BASE_ENVIRONMENT_KEYS ||
            upper in ProcessBuilderSafeCommandRunner.AUTH_ENVIRONMENT_KEYS
        ) {
            put(key, value)
        }
    }
    putAll(overrides)
}

/** 外部命令最小结果；原始输出只允许验证器在内存中匹配 Server 名。 */
data class SafeCommandResult(
    val exitCode: Int,
    val output: String,
)

/**
 * 安全命令执行失败类型。
 *
 * 该枚举只描述稳定阶段，不包含命令、路径、环境变量或外部进程输出，可安全用于 UI 诊断分类。
 */
enum class SafeCommandFailureReason {
    /** 超过调用方给定时限，执行器已经终止进程树。 */
    TIMEOUT,

    /** 进程已经结束，但无法在额外读取时限内完成输出收集。 */
    OUTPUT_READ_FAILED,
}

/**
 * 携带有界输出的内部执行异常。
 *
 * [retainedOutput] 仍是未经脱敏的外部进程正文，只允许 MCP 验证服务立即清洗；不得记录、展示或
 * 持久化。异常 message 固定且不包含正文，默认堆栈日志不会泄露该属性。
 *
 * @property reason 稳定失败阶段。
 * @property retainedOutput 执行器最多保留的前 64 KiB 原始输出。
 * @property timeout 本次命令时限，供安全诊断说明使用。
 */
class SafeCommandExecutionException(
    val reason: SafeCommandFailureReason,
    val retainedOutput: String,
    val timeout: Duration,
) : IllegalStateException("受控外部命令未正常完成")
