package com.ttxp.aisync.application

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.TreeMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 三种标准 MCP 传输的统一 initialize 探测器。
 *
 * STDIO 委托给进程探测器；Streamable HTTP 与旧 SSE 委托给远程协议探测器。UNKNOWN 必须明确
 * 返回不支持，不能仅凭 CLI 能列出配置就报告连接成功。
 */
class McpInitializeProbe(
    private val stdioProbe: McpPreviewServerProbe = McpStdioInitializeProbe(),
    private val httpProbe: McpPreviewServerProbe = McpHttpInitializeProbe(),
) : McpPreviewServerProbe {
    /** 根据统一模型中的 transport 选择唯一探测协议。 */
    override fun probe(
        server: McpServerDefinition,
        previewRoot: java.nio.file.Path,
    ): McpPreviewServerProbeResult = when (server.transport) {
        McpTransport.STDIO -> stdioProbe.probe(server, previewRoot)
        McpTransport.HTTP,
        McpTransport.SSE,
        -> httpProbe.probe(server, previewRoot)
        McpTransport.UNKNOWN -> McpPreviewServerProbeResult(
            McpPreviewServerProbeStatus.UNSUPPORTED,
            "CLI 已加载配置，但未知传输类型无法执行协议连通性探测。",
        )
    }
}

/**
 * Streamable HTTP 与旧版 HTTP+SSE 的真实 MCP initialize 探测器。
 *
 * Streamable HTTP 向配置 URL 发送 POST initialize，并同时接受 JSON 或 SSE 响应。旧 SSE 先对配置
 * URL 建立事件流、读取 `endpoint` 事件，再向同源消息端点 POST initialize，最后从原事件流等待
 * `message` 响应。所有响应均限制大小并受总超时控制；不会跟随重定向，也不会把认证 Header 发送到
 * SSE 配置 URL 之外的源。
 *
 * Header Literal 按原值发送，环境变量 Header、引用值和 Bearer 使用 [McpSecretResolver] 从当前
 * 进程环境解析。请求和响应正文、URL 查询参数及环境变量值均不得进入返回消息。
 */
class McpHttpInitializeProbe(
    private val secretResolver: McpSecretResolver = McpSecretResolver(),
    private val objectMapper: ObjectMapper = ObjectMapper(),
    private val timeout: Duration = Duration.ofSeconds(10),
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
) : McpPreviewServerProbe {
    /**
     * 对 HTTP 或 SSE Server 执行一次有界 initialize 探测。
     *
     * @param previewRoot 远程传输不读取该目录；保留参数以满足统一探测边界。
     * @return CONNECTED 只表示协议握手成功，不表示每个业务 MCP tool 均可调用。
     */
    override fun probe(
        server: McpServerDefinition,
        previewRoot: java.nio.file.Path,
    ): McpPreviewServerProbeResult {
        if (server.transport != McpTransport.HTTP && server.transport != McpTransport.SSE) {
            return McpPreviewServerProbeResult(
                McpPreviewServerProbeStatus.UNSUPPORTED,
                "当前远程探测器不支持该传输类型。",
            )
        }
        val endpoint = parseEndpoint(server.url)
            ?: return handshakeFailed("CLI 已加载配置，但远程 MCP URL 不是有效的 HTTP/HTTPS 地址。")
        val headerResolution = resolveHeaders(server)
        if (headerResolution.result != null) return headerResolution.result
        val headers = requireNotNull(headerResolution.headers)

        /*
         * HttpRequest.timeout 不能约束响应头返回后持续打开的 SSE InputStream，因此在外层增加统一
         * Future 超时。超时或完成时关闭所有已登记响应流，确保旧 SSE 不遗留长连接。
         */
        val openStreams = ConcurrentLinkedQueue<InputStream>()
        val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "mcp-http-preview-probe").apply { isDaemon = true }
        }
        val future = executor.submit<McpPreviewServerProbeResult> {
            if (server.transport == McpTransport.HTTP) {
                probeStreamableHttp(endpoint, headers, openStreams)
            } else {
                // 前置校验已把另一合法分支限定为旧 SSE。
                probeLegacySse(endpoint, headers, openStreams)
            }
        }
        return try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            handshakeFailed("CLI 已加载配置，但远程 MCP initialize 握手超时。")
        } catch (_: SecurityException) {
            handshakeFailed("CLI 已加载配置，但当前系统策略拒绝远程 MCP 连接。")
        } catch (_: Exception) {
            // 网络、TLS、协议读取和 Future 包装异常统一脱敏，禁止附带 URL、Header 或响应正文。
            handshakeFailed("CLI 已加载配置，但远程 MCP 连接或 initialize 握手失败。")
        } finally {
            openStreams.forEach { stream -> runCatching { stream.close() } }
            executor.shutdownNow()
        }
    }

    /** 按 Streamable HTTP 规范 POST initialize，并接受 JSON 或 SSE 两种合法响应类型。 */
    private fun probeStreamableHttp(
        endpoint: URI,
        headers: Map<String, String>,
        openStreams: ConcurrentLinkedQueue<InputStream>,
    ): McpPreviewServerProbeResult {
        val request = requestBuilder(endpoint, headers)
            .header("Content-Type", JSON_CONTENT_TYPE)
            .header("Accept", "$JSON_CONTENT_TYPE, $SSE_CONTENT_TYPE")
            .POST(HttpRequest.BodyPublishers.ofString(streamableInitializeRequest(), StandardCharsets.UTF_8))
            .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        val body = response.body().also(openStreams::add)
        if (response.statusCode() !in 200..299) {
            return handshakeFailed("CLI 已加载配置，但 Streamable HTTP initialize 返回 HTTP ${response.statusCode()}。")
        }
        val initializeNode = readJsonRpcResponse(response, body, INITIALIZE_REQUEST_ID)
            ?: return handshakeFailed("CLI 已加载配置，但 Streamable HTTP 未返回匹配的 initialize 响应。")
        val initialization = parseInitializeNode(initializeNode, "Streamable HTTP")
        initialization.failure?.let { return it }
        val state = requireNotNull(initialization.state)
        val sessionId = response.headers().firstValue("Mcp-Session-Id").orElse(null)
        if (sessionId != null && !validSessionId(sessionId)) {
            return handshakeFailed("CLI 已加载配置，但 Streamable HTTP 返回了无效的会话标识。")
        }

        val initializedResponse = sendStreamableRequest(
            endpoint = endpoint,
            headers = headers,
            protocolVersion = state.protocolVersion,
            sessionId = sessionId,
            body = INITIALIZED_NOTIFICATION,
        )
        initializedResponse.body().use {
            if (initializedResponse.statusCode() !in 200..299) {
                return handshakeFailed(
                    "CLI 已加载配置并完成 initialize，但 Streamable HTTP 拒绝 initialized 通知。",
                )
            }
            // initialized 是通知，成功响应通常为 202；立即关闭任何意外正文，不参与结果判断。
        }
        if (!state.supportsTools) {
            return connected("Streamable HTTP", McpProbeToolList(emptyList(), false), supportsTools = false)
        }

        val toolsResponse = sendStreamableRequest(
            endpoint = endpoint,
            headers = headers,
            protocolVersion = state.protocolVersion,
            sessionId = sessionId,
            body = TOOLS_LIST_REQUEST,
        )
        val toolsBody = toolsResponse.body().also(openStreams::add)
        if (toolsResponse.statusCode() !in 200..299) {
            toolsBody.close()
            return handshakeFailed(
                "CLI 已加载配置并完成 initialize，但 Streamable HTTP tools/list 返回 HTTP ${toolsResponse.statusCode()}。",
            )
        }
        val toolsNode = readJsonRpcResponse(toolsResponse, toolsBody, TOOLS_LIST_REQUEST_ID)
            ?: return handshakeFailed("CLI 已加载配置并完成 initialize，但 Streamable HTTP 未返回 tools/list 响应。")
        val tools = parseToolList(toolsNode)
            ?: return handshakeFailed("CLI 已加载配置并完成 initialize，但 Streamable HTTP tools/list 响应无效。")
        return connected("Streamable HTTP", tools, supportsTools = true)
    }

    /**
     * 按 2024-11-05 HTTP+SSE 规范执行 endpoint 发现和 initialize。
     *
     * 消息端点可以是相对 URI，但解析后必须与配置 URL 同源；这是为了避免携带 Bearer 或自定义
     * 认证 Header 的请求被恶意 endpoint 事件重定向到其它主机。
     */
    private fun probeLegacySse(
        sseEndpoint: URI,
        headers: Map<String, String>,
        openStreams: ConcurrentLinkedQueue<InputStream>,
    ): McpPreviewServerProbeResult {
        val getRequest = requestBuilder(sseEndpoint, headers)
            .header("Accept", SSE_CONTENT_TYPE)
            .GET()
            .build()
        val getResponse = httpClient.send(getRequest, HttpResponse.BodyHandlers.ofInputStream())
        val eventStream = getResponse.body().also(openStreams::add)
        if (getResponse.statusCode() !in 200..299 || getResponse.contentType() != SSE_CONTENT_TYPE) {
            eventStream.close()
            return handshakeFailed("CLI 已加载配置，但 SSE 事件流端点未返回有效的 text/event-stream。")
        }
        val reader = BoundedSseReader(eventStream)
        val rawMessageEndpoint = reader.firstEventData("endpoint")
            ?: return handshakeFailed("CLI 已加载配置，但 SSE 未返回消息 endpoint 事件。")
        val messageEndpoint = runCatching { sseEndpoint.resolve(rawMessageEndpoint.trim()) }.getOrNull()
            ?.takeIf { candidate -> validRemoteEndpoint(candidate) && sameOrigin(sseEndpoint, candidate) }
            ?: return handshakeFailed("CLI 已加载配置，但 SSE 消息 endpoint 无效或与配置地址不同源。")

        val postRequest = requestBuilder(messageEndpoint, headers)
            .header("Content-Type", JSON_CONTENT_TYPE)
            .header("Accept", "$JSON_CONTENT_TYPE, $SSE_CONTENT_TYPE")
            .POST(HttpRequest.BodyPublishers.ofString(legacySseInitializeRequest(), StandardCharsets.UTF_8))
            .build()
        val postResponse = httpClient.send(postRequest, HttpResponse.BodyHandlers.ofInputStream())
        val directInitializeNode = postResponse.body().use { postBody ->
            if (postResponse.statusCode() !in 200..299) {
                return handshakeFailed("CLI 已加载配置，但 SSE initialize POST 返回 HTTP ${postResponse.statusCode()}。")
            }
            /*
             * 标准旧 SSE 把响应发回 GET 事件流，POST 通常只返回 202。兼容少量直接返回 JSON 的实现，
             * 但仅在明确的 application/json Content-Type 下解析，不能把任意页面正文当协议响应。
             */
            if (postResponse.contentType() == JSON_CONTENT_TYPE) {
                val directBody = readBoundedBody(postBody)
                if (directBody.isNotEmpty()) runCatching { objectMapper.readTree(directBody) }.getOrNull() else null
            } else {
                // 标准 202 响应无正文；仍有界排空，避免连接复用前遗留数据。
                readBoundedBody(postBody)
                null
            }
        }
        val initializeNode = directInitializeNode ?: reader.firstJsonRpcResponse(INITIALIZE_REQUEST_ID)
        val initialization = parseInitializeNode(initializeNode, "SSE")
        initialization.failure?.let { return it }
        val state = requireNotNull(initialization.state)

        val initializedStatus = postLegacySseMessage(
            endpoint = messageEndpoint,
            headers = headers,
            body = INITIALIZED_NOTIFICATION,
        )
        if (initializedStatus !in 200..299) {
            return handshakeFailed("CLI 已加载配置并完成 initialize，但 SSE 拒绝 initialized 通知。")
        }
        if (!state.supportsTools) {
            return connected("SSE", McpProbeToolList(emptyList(), false), supportsTools = false)
        }
        val toolsStatus = postLegacySseMessage(
            endpoint = messageEndpoint,
            headers = headers,
            body = TOOLS_LIST_REQUEST,
        )
        if (toolsStatus !in 200..299) {
            return handshakeFailed("CLI 已加载配置并完成 initialize，但 SSE tools/list POST 失败。")
        }
        val toolsNode = reader.firstJsonRpcResponse(TOOLS_LIST_REQUEST_ID)
        val tools = parseToolList(toolsNode)
            ?: return handshakeFailed("CLI 已加载配置并完成 initialize，但 SSE tools/list 响应无效。")
        return connected("SSE", tools, supportsTools = true)
    }

    /** 发送 Streamable HTTP 会话内消息，自动携带协商版本和可选 Session ID。 */
    private fun sendStreamableRequest(
        endpoint: URI,
        headers: Map<String, String>,
        protocolVersion: String,
        sessionId: String?,
        body: String,
    ): HttpResponse<InputStream> {
        val builder = requestBuilder(endpoint, headers)
            .header("Content-Type", JSON_CONTENT_TYPE)
            .header("Accept", "$JSON_CONTENT_TYPE, $SSE_CONTENT_TYPE")
            .header("MCP-Protocol-Version", protocolVersion)
        if (sessionId != null) builder.header("Mcp-Session-Id", sessionId)
        return httpClient.send(
            builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
            HttpResponse.BodyHandlers.ofInputStream(),
        )
    }

    /** 向旧 SSE 消息端点发送一条 JSON-RPC 消息并有界排空普通 HTTP 响应。 */
    private fun postLegacySseMessage(
        endpoint: URI,
        headers: Map<String, String>,
        body: String,
    ): Int {
        val response = httpClient.send(
            requestBuilder(endpoint, headers)
                .header("Content-Type", JSON_CONTENT_TYPE)
                .header("Accept", "$JSON_CONTENT_TYPE, $SSE_CONTENT_TYPE")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build(),
            HttpResponse.BodyHandlers.ofInputStream(),
        )
        // 旧 SSE 的 JSON-RPC 响应来自 GET 事件流，POST 正文不作为成功证据并立即关闭。
        response.body().close()
        return response.statusCode()
    }

    /**
     * 解析静态 Header、环境变量 Header 和 Bearer。
     *
     * 系统协议 Header 由探测器独占，配置不得覆盖；值中的 CR/LF 会被拒绝，防止请求拆分。返回对象
     * 只在当前调用栈持有明文 Map，错误结果始终使用固定摘要。
     */
    private fun resolveHeaders(
        server: McpServerDefinition,
    ): HeaderResolution {
        val resolution = runCatching {
            secretResolver.resolve(server, server.environmentHeaders.values.toSet())
        }.getOrElse {
            return HeaderResolution(
                result = McpPreviewServerProbeResult(
                    McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                    "CLI 已加载配置，但远程 MCP 认证值无法安全解析。",
                ),
            )
        }
        if (resolution.missingSourceKeys.isNotEmpty()) {
            return HeaderResolution(
                result = McpPreviewServerProbeResult(
                    McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                    "CLI 已加载配置，但仍有 ${resolution.missingSourceKeys.size} 个远程认证来源不可用。",
                ),
            )
        }
        val headers = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        server.headers.forEach { (name, value) ->
            val resolvedValue = when (value) {
                is McpConfigValue.Literal -> value.value
                is McpConfigValue.Secret -> resolution.environment[value.reference.sourceKey]
                    ?: return HeaderResolution(
                        result = McpPreviewServerProbeResult(
                            McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                            "CLI 已加载配置，但远程 MCP Header 密钥不可用。",
                        ),
                    )
            }
            if (!safeHeader(name, resolvedValue)) {
                return HeaderResolution(result = handshakeFailed("CLI 已加载配置，但远程 MCP Header 不符合安全规则。"))
            }
            headers[name] = resolvedValue
        }
        server.environmentHeaders.forEach { (name, sourceKey) ->
            val value = resolution.environment[sourceKey]
                ?: return HeaderResolution(
                    result = McpPreviewServerProbeResult(
                        McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                        "CLI 已加载配置，但远程 MCP 环境变量 Header 不可用。",
                    ),
                )
            if (!safeHeader(name, value)) {
                return HeaderResolution(result = handshakeFailed("CLI 已加载配置，但远程 MCP Header 不符合安全规则。"))
            }
            headers[name] = value
        }
        server.bearerToken?.let { reference ->
            val token = resolution.environment[reference.sourceKey]
                ?: return HeaderResolution(
                    result = McpPreviewServerProbeResult(
                        McpPreviewServerProbeStatus.SECRET_UNAVAILABLE,
                        "CLI 已加载配置，但 Bearer 认证值不可用。",
                    ),
                )
            if (!safeHeader("Authorization", "Bearer $token")) {
                return HeaderResolution(result = handshakeFailed("CLI 已加载配置，但 Bearer 认证值不符合安全规则。"))
            }
            // 显式 Bearer 是统一模型的标准认证字段，优先于同名附加 Header。
            headers["Authorization"] = "Bearer $token"
        }
        return HeaderResolution(headers = headers)
    }

    /** 构造带总超时和自定义 Header 的请求；协议 Header 由具体调用点补充。 */
    private fun requestBuilder(endpoint: URI, headers: Map<String, String>): HttpRequest.Builder =
        HttpRequest.newBuilder(endpoint)
            .timeout(timeout)
            .apply { headers.forEach { (name, value) -> header(name, value) } }

    /**
     * 从普通 JSON 或 SSE HTTP 响应中读取 JSON-RPC 节点。
     *
     * Content-Type 必须精确属于协议允许的两种类型；正文有界读取且不会出现在错误结果。
     */
    private fun readJsonRpcResponse(
        response: HttpResponse<InputStream>,
        body: InputStream,
        expectedId: String,
    ): JsonNode? = when (response.contentType()) {
        JSON_CONTENT_TYPE -> body.use { stream ->
            val bytes = readBoundedBody(stream)
            runCatching { objectMapper.readTree(bytes) }.getOrNull()
        }
        SSE_CONTENT_TYPE -> body.use { stream ->
            BoundedSseReader(stream).firstJsonRpcResponse(expectedId)
        }
        else -> null
    }

    /**
     * 验证 initialize result 并提取后续请求所需状态。
     *
     * 必需结构阻止普通 HTTP 200 JSON 或代理健康检查结果被误判为 MCP；Server 声明 tools
     * capability 时，调用方必须继续完成 tools/list 才能报告完整通过。
     */
    private fun parseInitializeNode(node: JsonNode?, transportName: String): InitializeResolution {
        if (node == null || node.path("id").asText() != INITIALIZE_REQUEST_ID) {
            return InitializeResolution(
                failure = handshakeFailed("CLI 已加载配置，但 $transportName 未返回匹配的 initialize 响应。"),
            )
        }
        if (node.has("error")) {
            return InitializeResolution(
                failure = handshakeFailed("CLI 已加载配置，但 $transportName initialize 返回协议错误。"),
            )
        }
        val result = node.path("result")
        val protocolVersion = result.path("protocolVersion").asText()
        val validResult = result.isObject &&
            protocolVersion.isNotBlank() &&
            result.path("capabilities").isObject &&
            result.path("serverInfo").isObject &&
            result.path("serverInfo").path("name").asText().isNotBlank()
        return if (validResult) {
            InitializeResolution(
                state = InitializeState(
                    protocolVersion = protocolVersion,
                    supportsTools = result.path("capabilities").has("tools"),
                ),
            )
        } else {
            InitializeResolution(
                failure = handshakeFailed(
                    "CLI 已加载配置，但 $transportName initialize 响应缺少必要的 MCP 字段。",
                ),
            )
        }
    }

    /** 把 tools/list 结构投影为有界工具名列表；描述和 inputSchema 永不进入结果。 */
    private fun parseToolList(node: JsonNode?): McpProbeToolList? {
        if (node == null || node.path("id").asText() != TOOLS_LIST_REQUEST_ID || node.has("error")) return null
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
        return McpProbeToolList(names, exceededLimit || nextCursor.isNotBlank())
    }

    /** 构造包含工具摘要的成功结果。 */
    private fun connected(
        transportName: String,
        tools: McpProbeToolList,
        supportsTools: Boolean,
    ): McpPreviewServerProbeResult {
        val message = when {
            !supportsTools -> "预览配置已生成，$transportName 已完成 MCP initialize；Server 未声明 tools 能力。"
            tools.truncated -> "预览配置已生成，$transportName 已完成 MCP initialize，并读取到首批 ${tools.names.size} 个工具。"
            else -> "预览配置已生成，$transportName 已完成 MCP initialize，并读取到 ${tools.names.size} 个工具。"
        }
        return McpPreviewServerProbeResult(
            status = McpPreviewServerProbeStatus.CONNECTED,
            message = message,
            toolNames = tools.names,
            toolsCapabilityDeclared = supportsTools,
            toolListTruncated = tools.truncated,
        )
    }

    /** 返回固定的远程握手失败状态，不拼接 URL、Header、响应正文或异常消息。 */
    private fun handshakeFailed(message: String) =
        McpPreviewServerProbeResult(McpPreviewServerProbeStatus.HANDSHAKE_FAILED, message)

    private companion object {
        const val INITIALIZE_REQUEST_ID = "1"
        const val TOOLS_LIST_REQUEST_ID = "2"
        const val JSON_CONTENT_TYPE = "application/json"
        const val SSE_CONTENT_TYPE = "text/event-stream"
        const val STREAMABLE_PROTOCOL_VERSION = "2025-06-18"
        const val LEGACY_SSE_PROTOCOL_VERSION = "2024-11-05"
        const val MAX_RESPONSE_BYTES = 1024 * 1024
        const val MAX_TOOL_NAMES = 200
        const val MAX_TOOL_NAME_LENGTH = 128
        const val INITIALIZED_NOTIFICATION =
            """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
        const val TOOLS_LIST_REQUEST =
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}"""

        /** Java HttpClient 或 MCP 探测器自身控制的 Header，配置不得覆盖。 */
        val RESERVED_HEADERS = setOf(
            "accept",
            "connection",
            "content-length",
            "content-type",
            "expect",
            "host",
            "mcp-protocol-version",
            "mcp-session-id",
            "origin",
            "transfer-encoding",
            "upgrade",
        )

        /** RFC 7230 token 的保守子集，足够覆盖常见认证及租户 Header。 */
        val HEADER_NAME_PATTERN = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")

        fun streamableInitializeRequest(): String = initializeRequest(STREAMABLE_PROTOCOL_VERSION)

        fun legacySseInitializeRequest(): String = initializeRequest(LEGACY_SSE_PROTOCOL_VERSION)

        fun initializeRequest(protocolVersion: String): String =
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"$protocolVersion","capabilities":{},"clientInfo":{"name":"ai-sync-tool","version":"0.4.0"}}}"""
    }

    /** Header 解析的内部联合结果；headers 中可能包含明文，禁止离开本探测器调用栈。 */
    private data class HeaderResolution(
        val headers: Map<String, String>? = null,
        val result: McpPreviewServerProbeResult? = null,
    )

    /** initialize 成功后继续完成会话所需的最小状态。 */
    private data class InitializeState(
        val protocolVersion: String,
        val supportsTools: Boolean,
    )

    /** initialize 解析只允许状态或失败二选一。 */
    private data class InitializeResolution(
        val state: InitializeState? = null,
        val failure: McpPreviewServerProbeResult? = null,
    )

    /** tools/list 的有界安全投影。 */
    private data class McpProbeToolList(
        val names: List<String>,
        val truncated: Boolean,
    )

    /** 校验用户 Header 名和值；协议保留名、控制字符和超长值均被拒绝。 */
    private fun safeHeader(name: String, value: String): Boolean =
        HEADER_NAME_PATTERN.matches(name) &&
            name.lowercase() !in RESERVED_HEADERS &&
            value.length <= MAX_HEADER_VALUE_LENGTH &&
            '\r' !in value &&
            '\n' !in value
}

/**
 * 有界 SSE 事件读取器。
 *
 * 读取器遵循空行分隔事件及多行 data 拼接规则，忽略注释和未知字段。单行、单事件及整个流都有
 * 独立上限；持续连接的时间边界由外层 Future 超时负责。
 */
private class BoundedSseReader(private val input: InputStream) {
    private var totalBytes: Int = 0

    /** 返回指定事件类型的首个 data；流结束前未找到时返回 null。 */
    fun firstEventData(expectedEvent: String): String? {
        while (totalBytes < MAX_SSE_TOTAL_BYTES) {
            val event = nextEvent() ?: return null
            if (event.type == expectedEvent) return event.data
        }
        return null
    }

    /** 返回首个 data 可解析且请求 ID 匹配的 JSON-RPC 响应。 */
    fun firstJsonRpcResponse(expectedId: String? = null): JsonNode? {
        val mapper = ObjectMapper()
        while (totalBytes < MAX_SSE_TOTAL_BYTES) {
            val event = nextEvent() ?: return null
            if (event.type != null && event.type != "message") continue
            val node = runCatching { mapper.readTree(event.data) }.getOrNull() ?: continue
            if (expectedId == null || node.path("id").asText() == expectedId) return node
        }
        return null
    }

    /** 读取一个完整事件；空事件和纯注释会被跳过。 */
    private fun nextEvent(): SseEvent? {
        var eventType: String? = null
        val dataLines = mutableListOf<String>()
        while (totalBytes < MAX_SSE_TOTAL_BYTES) {
            val rawLine = readRemoteBoundedLine(input, MAX_SSE_LINE_BYTES) ?: return null
            totalBytes += rawLine.size + 1
            val line = String(rawLine, StandardCharsets.UTF_8)
            if (line.isEmpty()) {
                if (eventType != null || dataLines.isNotEmpty()) {
                    val data = dataLines.joinToString("\n")
                    require(data.toByteArray(StandardCharsets.UTF_8).size <= MAX_SSE_EVENT_BYTES) {
                        "SSE 事件超过安全上限"
                    }
                    return SseEvent(eventType, data)
                }
                continue
            }
            if (line.startsWith(':')) continue
            val separator = line.indexOf(':')
            val field = if (separator >= 0) line.substring(0, separator) else line
            val value = if (separator >= 0) line.substring(separator + 1).removePrefix(" ") else ""
            when (field) {
                "event" -> eventType = value
                "data" -> dataLines += value
            }
        }
        return null
    }

    private data class SseEvent(val type: String?, val data: String)

    private companion object {
        const val MAX_SSE_LINE_BYTES = 256 * 1024
        const val MAX_SSE_EVENT_BYTES = 1024 * 1024
        const val MAX_SSE_TOTAL_BYTES = 2 * 1024 * 1024
    }
}

/** 读取最多 1 MiB 的 HTTP 正文；超过上限立即失败，避免健康探测占用无界内存。 */
private fun readBoundedBody(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        require(total <= 1024 * 1024) { "远程 MCP 响应超过安全上限" }
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

/** SSE 专用有界行读取；返回值不含 CR/LF。 */
private fun readRemoteBoundedLine(input: InputStream, maxBytes: Int): ByteArray? {
    val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
    while (true) {
        val next = input.read()
        if (next == -1) return output.toByteArray().takeIf(ByteArray::isNotEmpty)
        if (next == '\n'.code) {
            val bytes = output.toByteArray()
            return if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.copyOf(bytes.size - 1) else bytes
        }
        require(output.size() < maxBytes) { "SSE 响应行超过安全上限" }
        output.write(next)
    }
}

/** 只接受不含账号、片段且具有主机的 HTTP/HTTPS URI。 */
private fun parseEndpoint(rawUrl: String?): URI? =
    rawUrl?.trim()?.takeIf(String::isNotEmpty)
        ?.let { value -> runCatching { URI.create(value) }.getOrNull() }
        ?.takeIf(::validRemoteEndpoint)

private fun validRemoteEndpoint(endpoint: URI): Boolean =
    endpoint.scheme?.lowercase() in setOf("http", "https") &&
        !endpoint.host.isNullOrBlank() &&
        endpoint.userInfo == null &&
        endpoint.fragment == null

/** 比较 scheme、host 和归一化端口，阻止旧 SSE endpoint 把认证信息转发到其它源。 */
private fun sameOrigin(left: URI, right: URI): Boolean =
    left.scheme.equals(right.scheme, ignoreCase = true) &&
        left.host.equals(right.host, ignoreCase = true) &&
        effectivePort(left) == effectivePort(right)

private fun effectivePort(uri: URI): Int = when {
    uri.port >= 0 -> uri.port
    uri.scheme.equals("https", ignoreCase = true) -> 443
    else -> 80
}

/**
 * 校验 Streamable HTTP Session ID。
 *
 * 2025-06-18 规范要求值只含 0x21..0x7E 可见 ASCII；额外限制 1024 字符，防止异常服务用超长
 * Header 占用内存或触发后续请求头上限。
 */
private fun validSessionId(value: String): Boolean =
    value.isNotEmpty() &&
        value.length <= 1024 &&
        value.all { character -> character.code in 0x21..0x7E }

/** 取得不含参数的标准 Content-Type，允许服务附带 charset。 */
private fun HttpResponse<*>.contentType(): String? =
    headers().firstValue("Content-Type").orElse(null)
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase()

private const val MAX_HEADER_VALUE_LENGTH = 16 * 1024
