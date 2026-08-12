package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.AiCliModel
import com.ttxp.aisync.domain.AiCliModelCatalog
import com.ttxp.aisync.domain.AiModelCatalogStatus
import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.ToolType
import java.io.BufferedReader
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 在 CLI 已通过安装、版本和登录检查后读取当前账号可见的模型目录。
 *
 * 模型目录与认证状态分离：实现失败时调用方仍可使用 CLI 默认模型或安全字符白名单约束的人工 ID。
 * 所有命令均由应用固定生成，不读取项目源码，也不发起一次模型推理。
 */
fun interface AiCliModelDiscovery {
    /**
     * @param tool 已通过基础校验的 CLI。
     * @param workingDirectory 已登记项目根，仅作为 CLI 工作目录；发现命令不会读取其正文。
     * @return 当前进程内模型能力快照，不应持久化为长期账号权限事实。
     */
    fun discover(tool: ToolType, workingDirectory: Path): AiCliModelCatalog
}

/**
 * 三种本地 CLI 的模型发现实现。
 *
 * Codex 使用正式 `app-server` JSONL 协议的 `model/list`；Cursor 使用公开 `models` 命令；Claude
 * 当前没有稳定模型枚举命令，但公开 `--effort`，因此只声明推理强度能力。
 */
class PlatformAiCliModelDiscovery(
    private val resolver: AiCliCommandResolver = PlatformAiCliCommandResolver,
    private val runner: SafeCommandRunner = ProcessBuilderSafeCommandRunner,
    private val codexClient: CodexAppServerModelClient = CodexAppServerModelClient(),
) : AiCliModelDiscovery {
    /** {@inheritDoc} */
    override fun discover(tool: ToolType, workingDirectory: Path): AiCliModelCatalog = when (tool) {
        ToolType.CODEX -> runCatching {
            val models = codexClient.listModels(
                command = resolver.resolve(ToolType.CODEX, listOf("app-server")),
                workingDirectory = workingDirectory,
                timeout = MODEL_DISCOVERY_TIMEOUT,
            )
            check(models.isNotEmpty()) { "Codex 未返回可见模型" }
            AiCliModelCatalog(
                status = AiModelCatalogStatus.AVAILABLE,
                models = models,
                message = "已读取 ${models.size} 个当前账号可见模型。",
            )
        }.getOrElse {
            AiCliModelCatalog(
                status = AiModelCatalogStatus.FAILED,
                message = "Codex CLI 可用，但模型列表读取失败；仍可使用 CLI 默认模型或手动输入模型 ID。",
            )
        }

        ToolType.CURSOR -> runCatching {
            val result = runner.run(
                resolver.resolve(ToolType.CURSOR, listOf("models")),
                workingDirectory,
                MODEL_DISCOVERY_TIMEOUT,
            )
            check(result.exitCode == 0) { "Cursor models 命令失败" }
            val models = parseCursorModels(result.output)
            check(models.isNotEmpty()) { "Cursor 未返回可见模型" }
            AiCliModelCatalog(
                status = AiModelCatalogStatus.AVAILABLE,
                models = models,
                message = "已读取 ${models.size} 个当前账号可见模型。",
            )
        }.getOrElse {
            AiCliModelCatalog(
                status = AiModelCatalogStatus.FAILED,
                message = "Cursor CLI 可用，但模型列表读取失败；仍可使用 CLI 默认模型或手动输入模型 ID。",
            )
        }

        ToolType.CLAUDE -> AiCliModelCatalog(
            status = AiModelCatalogStatus.UNSUPPORTED,
            supportedReasoningEfforts = listOf(
                AiReasoningEffort.LOW,
                AiReasoningEffort.MEDIUM,
                AiReasoningEffort.HIGH,
                AiReasoningEffort.XHIGH,
                AiReasoningEffort.MAX,
            ),
            message = "Claude CLI 当前不提供稳定模型列表；可使用默认模型、常用别名或手动模型 ID。",
        )
    }

    /**
     * 解析 Cursor `models` 的公开文本格式。
     *
     * 只接受“安全模型 ID - 展示名称”行，标题、提示、ANSI 控制序列和未知格式全部忽略。重复 ID
     * 保留首次出现项，以保持 CLI 给出的优先顺序。
     */
    internal fun parseCursorModels(output: String): List<AiCliModel> {
        val seen = linkedSetOf<String>()
        return output.lineSequence()
            .map { line -> ANSI_ESCAPE_PATTERN.replace(line, "").trim() }
            .mapNotNull { line ->
                val match = CURSOR_MODEL_LINE.matchEntire(line) ?: return@mapNotNull null
                val id = match.groupValues[1]
                if (!seen.add(id)) return@mapNotNull null
                val rawDisplayName = match.groupValues[2].trim()
                val default = CURSOR_DEFAULT_MARKER.containsMatchIn(rawDisplayName)
                val displayName = rawDisplayName.replace(CURSOR_DEFAULT_MARKER, "").trim().ifBlank { id }
                AiCliModel(id = id, displayName = displayName, isDefault = default)
            }
            .take(MAX_MODELS)
            .toList()
    }

    private companion object {
        val MODEL_DISCOVERY_TIMEOUT: Duration = Duration.ofSeconds(30)
        const val MAX_MODELS = 500
        val CURSOR_MODEL_LINE = Regex("^([A-Za-z0-9._/:+\\-]{1,120})\\s+-\\s+(.{1,200})$")
        val CURSOR_DEFAULT_MARKER = Regex("\\s*\\((?:current,\\s*)?default\\)\\s*$", RegexOption.IGNORE_CASE)
        val ANSI_ESCAPE_PATTERN = Regex("\\u001B\\[[;\\d]*[ -/]*[@-~]")
    }
}

/**
 * Codex app-server 的最小只读客户端，仅实现初始化和分页 `model/list`。
 *
 * 该客户端不会创建 thread/turn，不会发送提示词或项目内容。stdout 只解析 JSONL 协议，stderr 被并发
 * 排空但不返回给普通日志；超时、协议异常或目录过大时终止完整子进程树并返回受控失败。
 */
class CodexAppServerModelClient(
    private val mapper: ObjectMapper = ObjectMapper(),
) {
    /**
     * 启动一次短生命周期 app-server 并获取所有可见模型。
     *
     * @param command 已解析的 `codex app-server` 参数数组。
     * @param workingDirectory 进程工作目录，不会被本方法扫描。
     * @param timeout 整个握手和分页读取的总上限。
     * @throws IllegalStateException app-server 超时、提前退出、返回错误或协议不完整时抛出。
     */
    fun listModels(command: List<String>, workingDirectory: Path, timeout: Duration): List<AiCliModel> {
        require(command.isNotEmpty() && command.first().isNotBlank()) { "Codex app-server 命令不能为空" }
        require(timeout.toMillis() in 1..60_000) { "模型目录读取超时必须在 1 毫秒到 60 秒之间" }
        val process = ProcessBuilder(command)
            .directory(workingDirectory.toFile())
            .redirectErrorStream(false)
            .start()
        val executor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "codex-model-catalog").apply { isDaemon = true }
        }
        val stderrFuture = executor.submit {
            // stderr 可能包含认证或本机环境细节，只排空防死锁，不保存也不拼入异常消息。
            process.errorStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                while (reader.read(buffer) >= 0) {
                    // 只排空管道；stderr 可能包含认证或本机信息，不能进入结果或普通日志。
                }
            }
        }
        val exchangeFuture = executor.submit<List<AiCliModel>> {
            process.outputStream.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                    send(
                        writer,
                        mapper.createObjectNode().apply {
                            put("method", "initialize")
                            put("id", INITIALIZE_REQUEST_ID)
                            set<JsonNode>(
                                "params",
                                mapper.createObjectNode().apply {
                                    set<JsonNode>(
                                        "clientInfo",
                                        mapper.createObjectNode().apply {
                                            put("name", "ai_sync_tool")
                                            put("title", "AI Sync Tool")
                                            put("version", "0.4.0")
                                        },
                                    )
                                },
                            )
                        },
                    )
                    requireSuccessfulResponse(readResponse(reader, INITIALIZE_REQUEST_ID), "Codex app-server 初始化失败")
                    send(
                        writer,
                        mapper.createObjectNode().apply {
                            put("method", "initialized")
                            set<JsonNode>("params", mapper.createObjectNode())
                        },
                    )
                    readAllModelPages(reader, writer)
                }
            }
        }
        return try {
            exchangeFuture.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            throw IllegalStateException("Codex 模型目录读取超时或协议失败", error)
        } finally {
            exchangeFuture.cancel(true)
            stderrFuture.cancel(true)
            terminateProcessTree(process)
            executor.shutdownNow()
        }
    }

    /** 按 nextCursor 分页，设置总页数和总模型数上限，防止异常服务无限返回。 */
    private fun readAllModelPages(reader: BufferedReader, writer: java.io.BufferedWriter): List<AiCliModel> {
        val models = linkedMapOf<String, AiCliModel>()
        var cursor: String? = null
        var requestId = FIRST_MODEL_REQUEST_ID
        repeat(MAX_PAGES) {
            val params = mapper.createObjectNode().apply {
                put("limit", PAGE_SIZE)
                put("includeHidden", false)
                cursor?.let { value -> put("cursor", value) }
            }
            send(
                writer,
                mapper.createObjectNode().apply {
                    put("method", "model/list")
                    put("id", requestId)
                    set<JsonNode>("params", params)
                },
            )
            val response = requireSuccessfulResponse(
                readResponse(reader, requestId),
                "Codex model/list 返回失败",
            )
            val result = response.path("result")
            result.path("data").takeIf(JsonNode::isArray)?.forEach { node ->
                parseCodexModel(node)?.let { model ->
                    if (models.size < MAX_MODELS) models.putIfAbsent(model.id, model)
                }
            }
            cursor = result.path("nextCursor").takeIf(JsonNode::isTextual)?.asText()?.takeIf(String::isNotBlank)
            if (cursor == null || models.size >= MAX_MODELS) return models.values.toList()
            requestId += 1
        }
        throw IllegalStateException("Codex 模型目录分页超过安全上限")
    }

    /** 仅保留 CLI 可安全接收的模型 ID和界面需要的公开能力字段。 */
    internal fun parseCodexModel(node: JsonNode): AiCliModel? {
        val id = node.path("model").takeIf(JsonNode::isTextual)?.asText()
            ?: node.path("id").takeIf(JsonNode::isTextual)?.asText()
            ?: return null
        if (!SAFE_MODEL_ID.matches(id)) return null
        val efforts = node.path("supportedReasoningEfforts")
            .takeIf(JsonNode::isArray)
            ?.mapNotNull { option ->
                val value = if (option.isTextual) option.asText() else option.path("reasoningEffort").asText(null)
                AiReasoningEffort.fromCliValue(value)
            }
            ?.distinct()
            .orEmpty()
        val displayName = node.path("displayName").takeIf(JsonNode::isTextual)?.asText()
            ?.replace(CONTROL_CHARACTERS, "")
            ?.take(MAX_DISPLAY_NAME)
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: id
        return AiCliModel(
            id = id,
            displayName = displayName,
            isDefault = node.path("isDefault").asBoolean(false),
            supportedReasoningEfforts = efforts,
            defaultReasoningEffort = AiReasoningEffort.fromCliValue(
                node.path("defaultReasoningEffort").takeIf(JsonNode::isTextual)?.asText(),
            ),
        )
    }

    /** 读取指定响应 ID；通知和其它响应会被忽略，但总行数和单行长度都有上限。 */
    private fun readResponse(reader: BufferedReader, expectedId: Int): JsonNode {
        repeat(MAX_PROTOCOL_LINES) {
            val line = reader.readLine() ?: throw IllegalStateException("Codex app-server 提前结束")
            require(line.length <= MAX_JSON_LINE_LENGTH) { "Codex app-server 响应超过安全上限" }
            val node = runCatching { mapper.readTree(line) }.getOrNull() ?: return@repeat
            if (node.path("id").asInt(Int.MIN_VALUE) == expectedId) return node
        }
        throw IllegalStateException("Codex app-server 未返回预期响应")
    }

    /** app-server 错误正文可能带账号信息，因此只判断 error 是否存在，不向上透传原始内容。 */
    private fun requireSuccessfulResponse(response: JsonNode, failureMessage: String): JsonNode {
        check(!response.hasNonNull("error") && response.has("result")) { failureMessage }
        return response
    }

    /** 每条 JSON-RPC 消息独占一行并立即 flush，保证服务端不会等待缓冲区。 */
    private fun send(writer: java.io.BufferedWriter, message: JsonNode) {
        writer.write(mapper.writeValueAsString(message))
        writer.newLine()
        writer.flush()
    }

    /** 先请求普通终止，再强制清理后代和主进程，避免短生命周期探测残留后台服务。 */
    private fun terminateProcessTree(process: Process) {
        process.descendants().forEach(ProcessHandle::destroy)
        process.destroy()
        if (process.isAlive) {
            process.descendants().forEach(ProcessHandle::destroyForcibly)
            process.destroyForcibly()
        }
    }

    private companion object {
        const val INITIALIZE_REQUEST_ID = 1
        const val FIRST_MODEL_REQUEST_ID = 2
        const val PAGE_SIZE = 100
        const val MAX_PAGES = 10
        const val MAX_MODELS = 500
        const val MAX_PROTOCOL_LINES = 2_000
        const val MAX_JSON_LINE_LENGTH = 4 * 1024 * 1024
        const val MAX_DISPLAY_NAME = 160
        val SAFE_MODEL_ID = Regex("[A-Za-z0-9._/:+\\-]{1,120}")
        val CONTROL_CHARACTERS = Regex("[\\u0000-\\u001F\\u007F]")
    }
}
