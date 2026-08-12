package com.ttxp.aisync.application

import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 保存前预览使用的 MCP Server 连通性探测边界。
 *
 * CLI 的 `mcp list` 只能证明目标配置进入了工具配置层，无法证明 STDIO 命令可启动或 Server
 * 实现了 MCP 协议。该边界负责第二阶段的真实协议探测；实现不得修改真实项目、返回子进程原始
 * 输出，或把环境变量明文带入结果。
 */
fun interface McpPreviewServerProbe {
    /**
     * 探测当前草稿对应的 MCP Server。
     *
     * @param server 编辑器内存中的统一 Server 定义，不得持久化。
     * @param previewRoot 预览服务创建的一次性工作目录；相对工作目录只能在该根内解析。
     * @return 不包含命令输出、路径和密钥明文的稳定探测结论。
     */
    fun probe(
        server: McpServerDefinition,
        previewRoot: Path,
    ): McpPreviewServerProbeResult
}

/**
 * MCP Server 探测状态。
 *
 * [CONNECTED] 是唯一可以支撑预览测试“通过”的状态；不支持的传输或启动入口必须明确返回
 * [UNSUPPORTED]，不能退化为仅凭 CLI 列表结果判断成功。
 */
enum class McpPreviewServerProbeStatus {
    CONNECTED,
    START_FAILED,
    HANDSHAKE_FAILED,
    SECRET_UNAVAILABLE,
    UNSUPPORTED,
}

/**
 * 不含外部进程正文的 MCP Server 探测结果。
 *
 * @property status 稳定状态，供应用服务映射为 UI 结果。
 * @property message 已脱敏的失败说明；不得拼接异常正文、命令参数、标准输出或标准错误。
 */
data class McpPreviewServerProbeResult(
    val status: McpPreviewServerProbeStatus,
    val message: String,
    /** tools/list 返回的安全工具名；不包含描述、参数 Schema 或原始响应。 */
    val toolNames: List<String> = emptyList(),
    /** false 表示 initialize 未声明 tools；true 表示已执行 tools/list；失败或未探测时为 null。 */
    val toolsCapabilityDeclared: Boolean? = null,
    /** Server 返回 nextCursor 或工具数量超过展示上限时为 true。 */
    val toolListTruncated: Boolean = false,
)

/**
 * 通过 STDIO 启动 Server 并执行 MCP `initialize` 握手的生产探测器。
 *
 * 探测器直接使用参数数组启动进程，不经过 shell。它向标准输入写入一条有界 JSON-RPC 请求，只
 * 接受匹配请求 ID 且包含 `result` 的响应；超时、提前退出、协议错误或输出过大均判为失败。完成后
 * 会终止整个子进程树，避免预览测试遗留常驻 Server。
 *
 * Windows 的 `.cmd`/`.bat` 入口需要命令解释器重新解析用户参数，当前版本为避免命令注入而拒绝
 * 执行；用户可改用实际 `.exe`，或使用 `node` 加脚本路径。HTTP/SSE 由 [McpHttpInitializeProbe]
 * 按各自传输协议探测。
 */
class McpStdioInitializeProbe(
    private val secretResolver: McpSecretResolver = McpSecretResolver(),
    private val objectMapper: ObjectMapper = ObjectMapper(),
    private val timeout: Duration = Duration.ofSeconds(10),
    private val environmentLookup: (String) -> String? = System::getenv,
) : McpPreviewServerProbe {
    /**
     * 启动 STDIO Server 并等待 initialize 响应。
     *
     * @throws 无异常向 UI 传播；所有启动、协议和清理异常都会转换为脱敏状态。
     */
    override fun probe(
        server: McpServerDefinition,
        previewRoot: Path,
    ): McpPreviewServerProbeResult {
        if (server.transport != McpTransport.STDIO) {
            return McpPreviewServerProbeResult(
                McpPreviewServerProbeStatus.UNSUPPORTED,
                "CLI 已加载配置；当前版本暂不支持 ${server.transport.displayName()} 的协议连通性探测。",
            )
        }
        val command = server.command?.trim().orEmpty()
        if (command.isEmpty()) {
            return startFailed("CLI 已加载配置，但 STDIO 启动命令为空。")
        }
        val root = previewRoot.toAbsolutePath().normalize()
        val workingDirectory = resolveWorkingDirectory(root, server.workingDirectory)
            ?: return startFailed("CLI 已加载配置，但 STDIO 工作目录不存在或超出隔离目录。")
        val executable = resolveExecutable(command, workingDirectory)
            ?: return startFailed("CLI 已加载配置，但无法找到或启动 STDIO 命令。")
        if (executable.isWindowsBatchFile()) {
            return McpPreviewServerProbeResult(
                McpPreviewServerProbeStatus.UNSUPPORTED,
                "CLI 已加载配置；为避免 shell 参数注入，当前预览暂不执行 .cmd/.bat 启动入口。",
            )
        }

        val secretResolution = runCatching { secretResolver.resolve(server) }
            .getOrElse {
                return McpPreviewServerProbeResult(
                    McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                    "CLI 已加载配置，但环境变量引用无法解析，未启动 STDIO Server。",
                )
            }
        if (secretResolution.missingSourceKeys.isNotEmpty()) {
            return McpPreviewServerProbeResult(
                McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                "CLI 已加载配置，但仍有 ${secretResolution.missingSourceKeys.size} 个环境变量不可用。",
            )
        }
        val environment = buildServerEnvironment(server, secretResolution.environment)
            ?: return startFailed("CLI 已加载配置，但 STDIO 环境变量名称不符合安全规则。")

        var process: Process? = null
        val executor = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "mcp-preview-probe").apply { isDaemon = true }
        }
        return try {
            val builder = ProcessBuilder(listOf(executable.toString()) + server.arguments)
                .directory(workingDirectory.toFile())
            builder.environment().putAll(environment)
            process = builder.start()
            val runningProcess = process

            // 标准错误只负责持续排空，避免 Server 因管道写满而阻塞；内容始终丢弃且不进入日志。
            executor.submit {
                runCatching {
                    runningProcess.errorStream.use { input ->
                        input.transferTo(OutputStream.nullOutputStream())
                    }
                }
            }
            val initializeFuture = executor.submit<com.fasterxml.jackson.databind.JsonNode?> {
                awaitJsonRpcResponse(runningProcess.inputStream, INITIALIZE_REQUEST_ID)
            }
            /*
             * initialize 响应返回前保持 stdin 打开。部分 Server 把 EOF 解释为客户端断开，如果发送后
             * 立即关闭会把一个可用 Server 误报为提前退出；finally 中的进程树清理负责关闭流。
             */
            val writer = runningProcess.outputStream.bufferedWriter(StandardCharsets.UTF_8)
            sendProtocolMessage(writer, INITIALIZE_REQUEST)
            val initializeNode = initializeFuture.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
            val initialization = parseInitializeResponse(initializeNode)
                ?: return handshakeFailed(
                    "CLI 已加载配置，STDIO Server 已响应，但 MCP initialize 响应无效。",
                )
            if (initialization.error) {
                return handshakeFailed(
                    "CLI 已加载配置，STDIO Server 已响应，但 MCP initialize 返回协议错误。",
                )
            }
            sendProtocolMessage(writer, INITIALIZED_NOTIFICATION)
            if (!initialization.supportsTools) {
                return McpPreviewServerProbeResult(
                    McpPreviewServerProbeStatus.CONNECTED,
                    "预览配置已生成，STDIO Server 已完成 MCP initialize；Server 未声明 tools 能力。",
                    toolsCapabilityDeclared = false,
                )
            }

            val toolsFuture = executor.submit<com.fasterxml.jackson.databind.JsonNode?> {
                awaitJsonRpcResponse(runningProcess.inputStream, TOOLS_LIST_REQUEST_ID)
            }
            sendProtocolMessage(writer, TOOLS_LIST_REQUEST)
            val toolsNode = toolsFuture.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
            val tools = parseToolListResponse(toolsNode)
                ?: return handshakeFailed(
                    "CLI 已加载配置并完成 initialize，但 STDIO Server 的 tools/list 响应无效。",
                )
            McpPreviewServerProbeResult(
                status = McpPreviewServerProbeStatus.CONNECTED,
                message = if (tools.truncated) {
                    "预览配置已生成，STDIO Server 已完成 MCP initialize，并读取到首批 ${tools.names.size} 个工具。"
                } else {
                    "预览配置已生成，STDIO Server 已完成 MCP initialize，并读取到 ${tools.names.size} 个工具。"
                },
                toolNames = tools.names,
                toolsCapabilityDeclared = true,
                toolListTruncated = tools.truncated,
            )
        } catch (_: TimeoutException) {
            handshakeFailed("CLI 已加载配置，STDIO Server 已启动，但 MCP initialize 握手超时。")
        } catch (_: SecurityException) {
            startFailed("CLI 已加载配置，但当前系统策略拒绝启动 STDIO Server。")
        } catch (_: Exception) {
            // IOException、提前退出和 Future 包装异常都只返回固定摘要，避免泄露路径、参数或输出。
            startFailed("CLI 已加载配置，但 STDIO Server 启动或 initialize 握手失败。")
        } finally {
            process?.let(::terminateProcessTree)
            executor.shutdownNow()
        }
    }

    /**
     * 读取有界的换行分隔 JSON-RPC 响应。
     *
     * Server 可以在正式响应前输出少量非协议文本，因此逐行尝试 JSON 解析；总读取量和单行长度均
     * 受限，防止异常或恶意子进程无限占用内存。
     */
    private fun awaitJsonRpcResponse(
        input: InputStream,
        expectedId: String,
    ): com.fasterxml.jackson.databind.JsonNode? {
        var totalBytes = 0
        while (totalBytes < MAX_TOTAL_RESPONSE_BYTES) {
            val line = readBoundedLine(input, MAX_RESPONSE_LINE_BYTES) ?: break
            // 换行符也计入总量，避免持续空行绕过总读取上限。
            totalBytes += line.size + 1
            if (line.isEmpty()) continue
            val node = runCatching {
                objectMapper.readTree(String(line, StandardCharsets.UTF_8))
            }.getOrNull() ?: continue
            if (node.path("id").asText() == expectedId) {
                return node
            }
        }
        return null
    }

    /** 校验 STDIO initialize 必需结构并提取 tools capability。 */
    private fun parseInitializeResponse(node: com.fasterxml.jackson.databind.JsonNode?): StdioInitialization? {
        if (node == null) return null
        if (node.has("error")) return StdioInitialization(error = true, supportsTools = false)
        val result = node.path("result")
        val valid = result.isObject &&
            result.path("protocolVersion").asText().isNotBlank() &&
            result.path("capabilities").isObject &&
            result.path("serverInfo").isObject &&
            result.path("serverInfo").path("name").asText().isNotBlank()
        return if (valid) {
            StdioInitialization(
                error = false,
                supportsTools = result.path("capabilities").has("tools"),
            )
        } else {
            null
        }
    }

    /** 解析 tools/list，并只保留有界工具名，不返回描述或参数 Schema。 */
    private fun parseToolListResponse(node: com.fasterxml.jackson.databind.JsonNode?): StdioToolList? {
        if (node == null || node.has("error")) return null
        val toolsNode = node.path("result").path("tools")
        if (!toolsNode.isArray) return null
        val names = mutableListOf<String>()
        var exceededLimit = false
        toolsNode.forEach { tool ->
            val name = tool.path("name").asText()
            if (name.isBlank() || name.length > MAX_TOOL_NAME_LENGTH || name.any(Char::isISOControl)) return null
            if (names.size < MAX_TOOL_NAMES) {
                if (name !in names) names += name
            } else {
                exceededLimit = true
            }
        }
        val nextCursor = node.path("result").path("nextCursor").asText()
        return StdioToolList(names, exceededLimit || nextCursor.isNotBlank())
    }

    /** 向持续打开的 STDIO 会话发送一条换行分隔 JSON-RPC 消息。 */
    private fun sendProtocolMessage(writer: java.io.BufferedWriter, message: String) {
        writer.write(message)
        writer.newLine()
        writer.flush()
    }

    /** 解析并约束 Server 工作目录；相对路径不得越过一次性预览根。 */
    private fun resolveWorkingDirectory(root: Path, rawWorkingDirectory: String?): Path? {
        if (rawWorkingDirectory.isNullOrBlank()) return root
        val raw = runCatching { Path.of(rawWorkingDirectory) }.getOrNull() ?: return null
        val resolved = if (raw.isAbsolute) raw.normalize() else root.resolve(raw).normalize()
        if (!raw.isAbsolute && !resolved.startsWith(root)) return null
        return resolved.takeIf { Files.isDirectory(it) }
    }

    /**
     * 把逻辑命令解析为实际文件，避免修改后的子进程 PATH 影响可执行文件选择。
     *
     * 带路径的相对命令按 Server 工作目录解析；裸命令按当前进程 PATH 搜索。Windows 只考虑
     * `.exe/.com/.cmd/.bat`，其中批处理入口会由调用方明确拒绝。
     */
    private fun resolveExecutable(command: String, workingDirectory: Path): Path? {
        val commandPath = runCatching { Path.of(command) }.getOrNull() ?: return null
        val hasPathSeparator = command.contains('/') || command.contains('\\')
        if (commandPath.isAbsolute || hasPathSeparator) {
            val candidate = if (commandPath.isAbsolute) commandPath.normalize() else workingDirectory.resolve(commandPath).normalize()
            return candidate.takeIf(Files::isRegularFile)
        }
        val windows = isWindows()
        val suffixes = if (windows && commandPath.fileName.toString().substringAfterLast('.', "").isEmpty()) {
            listOf("", ".exe", ".com", ".cmd", ".bat")
        } else {
            listOf("")
        }
        val pathValue = environmentLookup("PATH").orEmpty()
        return pathValue.split(System.getProperty("path.separator"))
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map { it.trim('"') }
            .flatMap { directory -> suffixes.asSequence().map { suffix -> Path.of(directory).resolve(command + suffix) } }
            .firstOrNull(Files::isRegularFile)
    }

    /**
     * 构造仅供 Server 子进程使用的环境覆盖。
     *
     * Literal 按配置原值传递；密钥值按引用来源解析后映射到目标变量名。目标变量名必须符合可移植
     * 环境变量格式，防止平台相关的非法键在启动阶段产生不透明行为。
     */
    private fun buildServerEnvironment(
        server: McpServerDefinition,
        resolvedSecrets: Map<String, String>,
    ): Map<String, String>? {
        val environment = linkedMapOf<String, String>()
        for ((targetKey, value) in server.environment) {
            if (!ENVIRONMENT_KEY_PATTERN.matches(targetKey)) return null
            environment[targetKey] = when (value) {
                is McpConfigValue.Literal -> value.value
                is McpConfigValue.Secret -> resolvedSecrets[value.reference.sourceKey] ?: return null
            }
        }
        return environment
    }

    /** 返回固定的启动失败状态，调用方不得附带异常正文。 */
    private fun startFailed(message: String) =
        McpPreviewServerProbeResult(McpPreviewServerProbeStatus.START_FAILED, message)

    /** 返回固定的协议握手失败状态，调用方不得附带 Server 输出。 */
    private fun handshakeFailed(message: String) =
        McpPreviewServerProbeResult(McpPreviewServerProbeStatus.HANDSHAKE_FAILED, message)

    private companion object {
        /** MCP initialize 请求 ID 使用固定数字，响应匹配时统一按文本 `"1"` 比较。 */
        const val INITIALIZE_REQUEST_ID = "1"
        const val TOOLS_LIST_REQUEST_ID = "2"

        /** 当前应用支持的稳定 MCP 协议版本；Server 可在响应中协商兼容版本。 */
        const val INITIALIZE_REQUEST =
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"ai-sync-tool","version":"0.4.0"}}}"""

        /** initialize 成功后的生命周期通知；无请求 ID，不等待响应。 */
        const val INITIALIZED_NOTIFICATION =
            """{"jsonrpc":"2.0","method":"notifications/initialized"}"""

        /** 工具能力存在时读取首批工具名称。 */
        const val TOOLS_LIST_REQUEST =
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}"""

        /** 单条协议响应最大 1 MiB；initialize 正常响应远小于该值。 */
        const val MAX_RESPONSE_LINE_BYTES = 1024 * 1024

        /** 跳过非协议输出时的总读取上限 2 MiB，超过后按握手失败处理。 */
        const val MAX_TOTAL_RESPONSE_BYTES = 2 * 1024 * 1024

        /** 工具名称展示上限；超出或存在 nextCursor 时标记列表未完整加载。 */
        const val MAX_TOOL_NAMES = 200
        const val MAX_TOOL_NAME_LENGTH = 128

        /** 跨平台环境变量名约束；值不做内容改写。 */
        val ENVIRONMENT_KEY_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    }

    /** STDIO initialize 的最小会话状态。 */
    private data class StdioInitialization(
        val error: Boolean,
        val supportsTools: Boolean,
    )

    /** STDIO tools/list 的有界安全投影。 */
    private data class StdioToolList(
        val names: List<String>,
        val truncated: Boolean,
    )
}

/**
 * 读取一条不含换行符的有界字节行。
 *
 * @return 到达 EOF 且没有数据时返回 null；超过上限时抛出，由外层转换为脱敏握手失败。
 */
private fun readBoundedLine(input: InputStream, maxBytes: Int): ByteArray? {
    val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
    while (true) {
        val next = input.read()
        if (next == -1) return output.toByteArray().takeIf { it.isNotEmpty() }
        if (next == '\n'.code) {
            val bytes = output.toByteArray()
            return if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.copyOf(bytes.size - 1) else bytes
        }
        require(output.size() < maxBytes) { "MCP initialize 响应行超过安全上限" }
        output.write(next)
    }
}

/** 尽力终止探测进程及其后代；清理失败不覆盖原始测试结论。 */
private fun terminateProcessTree(process: Process) {
    val descendants = runCatching { process.descendants().toList().asReversed() }.getOrDefault(emptyList())
    descendants.forEach { child -> runCatching { child.destroy() } }
    runCatching { process.destroy() }
    runCatching { process.waitFor(300, TimeUnit.MILLISECONDS) }
    descendants.filter(ProcessHandle::isAlive).forEach { child -> runCatching { child.destroyForcibly() } }
    if (process.isAlive) runCatching { process.destroyForcibly() }
}

/** 判断解析后的命令是否必须经过 Windows 命令解释器。 */
private fun Path.isWindowsBatchFile(): Boolean {
    val extension = fileName.toString().substringAfterLast('.', "").lowercase(Locale.ROOT)
    return extension == "cmd" || extension == "bat"
}

/** 返回协议名，仅用于不包含 URL、Header 或密钥的安全说明。 */
private fun McpTransport.displayName(): String = when (this) {
    McpTransport.STDIO -> "STDIO"
    McpTransport.HTTP -> "Streamable HTTP"
    McpTransport.SSE -> "SSE"
    McpTransport.UNKNOWN -> "未知传输"
}

/** 操作系统判断只影响可执行文件后缀搜索，不影响配置语义。 */
private fun isWindows(): Boolean =
    System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")
