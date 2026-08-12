package com.ttxp.aisync.application

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 使用进程内 HTTP Server 验证远程 MCP 预览探测。
 *
 * 测试覆盖 Streamable HTTP 的 JSON 响应、Session Header、initialized、tools/list，以及旧 SSE 的
 * endpoint 发现和消息回流。所有连接只绑定 127.0.0.1，不依赖外网、真实 CLI 或用户 MCP 服务。
 */
class McpHttpInitializeProbeTest {
    /**
     * 场景：Streamable HTTP Server 返回合法 initialize、会话 ID，并声明 tools capability。
     * 预期：探测器携带 Bearer、静态 Header、环境变量 Header及后续会话 Header，最终只返回两个
     * 工具名，不在结果中泄露认证值或工具 Schema。
     */
    @Test
    fun `streamable http initializes session and lists tools`() {
        val requests = Collections.synchronizedList(mutableListOf<CapturedRequest>())
        val fixture = LocalHttpFixture { exchange ->
            val body = String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8)
            requests += CapturedRequest(
                body = body,
                authorization = exchange.requestHeaders.getFirst("Authorization"),
                environmentHeader = exchange.requestHeaders.getFirst("X-Environment-Auth"),
                protocolVersion = exchange.requestHeaders.getFirst("MCP-Protocol-Version"),
                sessionId = exchange.requestHeaders.getFirst("Mcp-Session-Id"),
            )
            when {
                body.contains("\"method\":\"initialize\"") -> {
                    exchange.responseHeaders.add("Mcp-Session-Id", "preview-session-1")
                    exchange.sendJson(INITIALIZE_WITH_TOOLS)
                }
                body.contains("\"method\":\"notifications/initialized\"") -> {
                    exchange.sendResponseHeaders(202, -1)
                    exchange.close()
                }
                body.contains("\"method\":\"tools/list\"") -> {
                    exchange.sendJson(TOOLS_LIST)
                }
                else -> {
                    exchange.sendResponseHeaders(400, -1)
                    exchange.close()
                }
            }
        }
        val previewRoot = Files.createTempDirectory("mcp-http-probe-test")
        try {
            val result = McpHttpInitializeProbe(
                secretResolver = McpSecretResolver(environmentLookup = { key ->
                    when (key) {
                        "REMOTE_BEARER_TOKEN" -> "bearer-secret-value"
                        "REMOTE_HEADER_TOKEN" -> "header-secret-value"
                        else -> null
                    }
                }),
                timeout = Duration.ofSeconds(5),
            ).probe(
                server = remoteServer(
                    transport = McpTransport.HTTP,
                    url = fixture.url("/mcp"),
                    headers = mapOf("X-Tenant" to McpConfigValue.Literal("tenant-a")),
                    environmentHeaders = mapOf("X-Environment-Auth" to "REMOTE_HEADER_TOKEN"),
                    bearerToken = SecretRef(
                        id = "mcp.remote.authorization",
                        source = SecretSource.ENVIRONMENT,
                        sourceKey = "REMOTE_BEARER_TOKEN",
                    ),
                ),
                previewRoot = previewRoot,
            )

            assertEquals(McpPreviewServerProbeStatus.CONNECTED, result.status)
            assertEquals(listOf("query_database", "list_connections"), result.toolNames)
            assertFalse(result.toolListTruncated)
            assertFalse(result.toString().contains("bearer-secret-value"))
            assertFalse(result.toString().contains("header-secret-value"))
            assertEquals(3, requests.size)
            assertTrue(requests.all { it.authorization == "Bearer bearer-secret-value" })
            assertTrue(requests.all { it.environmentHeader == "header-secret-value" })
            assertEquals("2025-06-18", requests.last().protocolVersion)
            assertEquals("preview-session-1", requests.last().sessionId)
        } finally {
            fixture.close()
            previewRoot.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：旧 SSE Server 先发送相对消息 endpoint，再通过该 endpoint 接收 initialize、initialized
     * 和 tools/list，并把两个有 ID 的响应写回原事件流。
     * 预期：探测器保持同一 SSE 流完成生命周期并返回工具名称，不能把 202 POST 单独当作成功证据。
     */
    @Test
    fun `legacy sse discovers message endpoint and lists tools from event stream`() {
        val outboundEvents = LinkedBlockingQueue<String>()
        val completedResponses = CountDownLatch(2)
        val fixture = LocalSseFixture(outboundEvents, completedResponses)
        val previewRoot = Files.createTempDirectory("mcp-sse-probe-test")
        try {
            val result = McpHttpInitializeProbe(timeout = Duration.ofSeconds(5)).probe(
                server = remoteServer(
                    transport = McpTransport.SSE,
                    url = fixture.url("/sse"),
                    headers = mapOf("X-Tenant" to McpConfigValue.Literal("tenant-sse")),
                ),
                previewRoot = previewRoot,
            )

            assertEquals(McpPreviewServerProbeStatus.CONNECTED, result.status)
            assertEquals(listOf("search_docs", "read_doc"), result.toolNames)
            assertTrue(completedResponses.await(1, TimeUnit.SECONDS))
            assertEquals(
                listOf("initialize", "notifications/initialized", "tools/list"),
                fixture.receivedMethods.toList(),
            )
        } finally {
            fixture.close()
            previewRoot.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：普通 HTTP 健康检查返回 200 和任意 JSON，但不是 MCP InitializeResult。
     * 预期：探测器返回 HANDSHAKE_FAILED，防止“网络可达”再次被误报为 MCP 测试通过。
     */
    @Test
    fun `http 200 health json is not accepted as mcp initialize`() {
        val fixture = LocalHttpFixture { exchange ->
            exchange.sendJson("""{"status":"ok"}""")
        }
        val previewRoot = Files.createTempDirectory("mcp-http-health-json-test")
        try {
            val result = McpHttpInitializeProbe(timeout = Duration.ofSeconds(5)).probe(
                server = remoteServer(McpTransport.HTTP, fixture.url("/mcp")),
                previewRoot = previewRoot,
            )

            assertEquals(McpPreviewServerProbeStatus.HANDSHAKE_FAILED, result.status)
            assertTrue(result.toolNames.isEmpty())
        } finally {
            fixture.close()
            previewRoot.toFile().deleteRecursively()
        }
    }

    /** 构造不含真实外部地址和持久密钥的最小远程 Server。 */
    private fun remoteServer(
        transport: McpTransport,
        url: String,
        headers: Map<String, McpConfigValue> = emptyMap(),
        environmentHeaders: Map<String, String> = emptyMap(),
        bearerToken: SecretRef? = null,
    ): McpServerDefinition = McpServerDefinition(
        name = "remote-test",
        transport = transport,
        command = null,
        arguments = emptyList(),
        url = url,
        workingDirectory = null,
        environment = emptyMap(),
        forwardedEnvironmentVariables = emptyList(),
        headers = headers,
        environmentHeaders = environmentHeaders,
        bearerToken = bearerToken,
        enabled = null,
        required = null,
        enabledTools = emptyList(),
        disabledTools = emptyList(),
        unknownFields = emptyMap(),
    )

    /** 测试断言需要的请求安全摘要；body 只含固定测试 JSON-RPC，不含生产数据。 */
    private data class CapturedRequest(
        val body: String,
        val authorization: String?,
        val environmentHeader: String?,
        val protocolVersion: String?,
        val sessionId: String?,
    )

    private companion object {
        const val INITIALIZE_WITH_TOOLS =
            """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1.0"}}}"""

        const val TOOLS_LIST =
            """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"query_database","description":"not returned by probe","inputSchema":{"type":"object"}},{"name":"list_connections","inputSchema":{"type":"object"}}]}}"""

        const val SSE_TOOLS_LIST =
            """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"search_docs","inputSchema":{"type":"object"}},{"name":"read_doc","inputSchema":{"type":"object"}}]}}"""
    }

    /**
     * 单端点 Streamable HTTP 测试夹具。
     *
     * 每个请求由缓存线程池处理，关闭时停止 Server 和线程池，避免测试 JVM 遗留非守护线程。
     */
    private class LocalHttpFixture(private val handler: (HttpExchange) -> Unit) : AutoCloseable {
        private val executor = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange -> handler(exchange) }
            this.executor = this@LocalHttpFixture.executor
            start()
        }

        fun url(path: String): String = "http://127.0.0.1:${server.address.port}$path"

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    /**
     * 旧 HTTP+SSE 双端点测试夹具。
     *
     * `/sse` 保持事件流并转发队列中的 JSON-RPC；`/messages` 返回 202 后把请求对应响应放入队列。
     */
    private class LocalSseFixture(
        private val outboundEvents: LinkedBlockingQueue<String>,
        private val completedResponses: CountDownLatch,
    ) : AutoCloseable {
        val receivedMethods = Collections.synchronizedList(mutableListOf<String>())
        private val executor = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/sse", ::handleSse)
            createContext("/messages", ::handleMessage)
            this.executor = this@LocalSseFixture.executor
            start()
        }

        fun url(path: String): String = "http://127.0.0.1:${server.address.port}$path"

        private fun handleSse(exchange: HttpExchange) {
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                writer.write("event: endpoint\ndata: /messages?session=fixture\n\n")
                writer.flush()
                repeat(2) {
                    val message = outboundEvents.poll(4, TimeUnit.SECONDS) ?: return@repeat
                    writer.write("event: message\ndata: $message\n\n")
                    writer.flush()
                    completedResponses.countDown()
                }
            }
            exchange.close()
        }

        private fun handleMessage(exchange: HttpExchange) {
            val body = String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8)
            val method = when {
                body.contains("\"method\":\"initialize\"") -> "initialize"
                body.contains("\"method\":\"notifications/initialized\"") -> "notifications/initialized"
                body.contains("\"method\":\"tools/list\"") -> "tools/list"
                else -> "unknown"
            }
            receivedMethods += method
            exchange.sendResponseHeaders(202, -1)
            exchange.close()
            when (method) {
                "initialize" -> outboundEvents.put(INITIALIZE_WITH_TOOLS.replace("2025-06-18", "2024-11-05"))
                "tools/list" -> outboundEvents.put(SSE_TOOLS_LIST)
                else -> Unit
            }
        }

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}

/** 向本地夹具返回 JSON；响应长度和编码固定，避免 chunked 行为影响协议测试。 */
private fun HttpExchange.sendJson(json: String) {
    val bytes = json.toByteArray(StandardCharsets.UTF_8)
    responseHeaders.add("Content-Type", "application/json; charset=utf-8")
    sendResponseHeaders(200, bytes.size.toLong())
    responseBody.use { output -> output.write(bytes) }
    close()
}
