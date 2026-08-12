package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 验证三工具 MCP 配置按用户选择保留 Literal/环境变量引用语义，并安全处理未知扩展字段。 */
class McpConfigurationParserTest {
    private val parser = McpConfigurationParser()

    /**
     * 场景：Codex TOML 同时包含 STDIO、HTTP、工具白名单、未知字段和多种密钥表达。
     * 预期：官方 env/http_headers 的直接值原样保留，工具原生环境变量字段继续转成引用，未知字段保留。
     */
    @Test
    fun `parses codex servers and protects secrets`() {
        val file = Files.createTempFile("codex-mcp", ".toml")
        try {
            Files.writeString(
                file,
                """
                model = "example-model"

                [mcp_servers.local]
                command = "db-mcp"
                args = ["--readonly"]
                cwd = "tools"
                enabled = true
                required = true
                env = { MODE = "readonly", API_TOKEN = "super-secret" }
                env_vars = ["LOCAL_TOKEN", { name = "REMOTE_TOKEN", source = "remote" }]
                enabled_tools = ["query"]
                custom_flag = "keep-me"

                [mcp_servers.remote]
                url = "https://example.com/mcp"
                bearer_token_env_var = "GITHUB_TOKEN"
                http_headers = { Authorization = "Bearer should-not-leak", "X-Mode" = "safe" }
                env_http_headers = { "X-Auth" = "AUTH_ENV" }
                """.trimIndent(),
            )

            val result = parser.parse(ToolType.CODEX, file)
            val local = result.document.servers.single { it.name == "local" }
            val remote = result.document.servers.single { it.name == "remote" }

            assertEquals(McpTransport.STDIO, local.transport)
            assertEquals(listOf("--readonly"), local.arguments)
            assertEquals(McpConfigValue.Literal("readonly"), local.environment["MODE"])
            assertEquals(McpConfigValue.Literal("super-secret"), local.environment["API_TOKEN"])
            assertEquals(listOf("LOCAL_TOKEN", "REMOTE_TOKEN"), local.forwardedEnvironmentVariables)
            assertEquals(McpRawValue.StringValue("keep-me"), local.unknownFields["custom_flag"])
            assertEquals(McpTransport.HTTP, remote.transport)
            assertEquals("GITHUB_TOKEN", remote.bearerToken?.sourceKey)
            assertEquals(McpConfigValue.Literal("Bearer should-not-leak"), remote.headers["Authorization"])
            assertEquals(McpConfigValue.Literal("safe"), remote.headers["X-Mode"])
            assertEquals("AUTH_ENV", remote.environmentHeaders["X-Auth"])
            assertTrue("model" in result.document.unknownTopLevelFields)
            assertTrue(result.toString().contains("super-secret"))
            assertTrue(result.toString().contains("should-not-leak"))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * 场景：Cursor JSON 包含 HTTP Server、未知嵌套对象、环境变量占位符和普通字段。
     * 预期：结构及未知字段保留，`${CURSOR_TOKEN}` 只留下环境变量引用，不展开或保存真实值。
     */
    @Test
    fun `parses cursor json and preserves unknown fields safely`() {
        val file = Files.createTempFile("cursor-mcp", ".json")
        try {
            Files.writeString(
                file,
                """
                {
                  "version": 2,
                  "mcpServers": {
                    "docs": {
                      "type": "streamable-http",
                      "url": "https://example.com/mcp",
                      "headers": {
                        "Authorization": "${'$'}{CURSOR_TOKEN}",
                        "X-Region": "cn"
                      },
                      "custom": {
                        "customSecret": "do-not-store",
                        "retry": 3
                      }
                    }
                  }
                }
                """.trimIndent(),
            )

            val result = parser.parse(ToolType.CURSOR, file)
            val server = result.document.servers.single()

            assertEquals(McpTransport.HTTP, server.transport)
            assertEquals("CURSOR_TOKEN", assertIs<McpConfigValue.Secret>(server.headers["Authorization"]).reference.sourceKey)
            assertEquals(McpConfigValue.Literal("cn"), server.headers["X-Region"])
            val custom = assertIs<McpRawValue.ObjectValue>(server.unknownFields["custom"])
            assertIs<McpRawValue.SecretValue>(custom.values["customSecret"])
            assertEquals(McpRawValue.IntegerValue(3), custom.values["retry"])
            assertEquals(McpRawValue.IntegerValue(2), result.document.unknownTopLevelFields["version"])
            assertFalse(result.toString().contains("do-not-store"))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * 场景：Cursor 与 Claude 的标准 Bearer 认证使用各自环境变量占位符。
     * 预期：解析器把完整 `Authorization: Bearer <占位符>` 归一为 bearerToken，而不是普通
     * Header SecretRef；这样导入后的编辑器能够明确显示认证方式并跨工具无损投影。
     */
    @Test
    fun `normalizes cursor and claude bearer authorization placeholders`() {
        val cases = listOf(
            ToolType.CURSOR to "Bearer ${'$'}{env:CURSOR_TOKEN}",
            ToolType.CLAUDE to "Bearer ${'$'}{CLAUDE_TOKEN}",
        )

        cases.forEach { (tool, authorization) ->
            val file = Files.createTempFile("mcp-bearer-${tool.name.lowercase()}", ".json")
            try {
                Files.writeString(
                    file,
                    """{"mcpServers":{"docs":{"type":"http","url":"https://example.invalid/mcp","headers":{"Authorization":"$authorization","X-Region":"cn"}}}}""",
                )

                val server = parser.parse(tool, file).document.servers.single()

                assertEquals(
                    if (tool == ToolType.CURSOR) "CURSOR_TOKEN" else "CLAUDE_TOKEN",
                    server.bearerToken?.sourceKey,
                )
                assertFalse(server.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
                assertEquals(McpConfigValue.Literal("cn"), server.headers["X-Region"])
            } finally {
                Files.deleteIfExists(file)
            }
        }
    }

    /**
     * 场景：用户显式导入 JSON，其中既有直接认证 Header，也有环境变量占位符。
     * 预期：直接 Header 按原值进入 Literal，占位符转换为环境变量引用；解析器不捕获真实值。
     */
    @Test
    fun `explicit import preserves literal headers and environment placeholders`() {
        val file = Files.createTempFile("cursor-mcp-secret-capture", ".json")
        try {
            Files.writeString(
                file,
                """{"mcpServers":{"docs":{"url":"https://example.test/mcp","headers":{"Authorization":"actual-token","X-Api-Key":"${'$'}{DOCS_API_KEY}"}}}}""",
            )

            val result = parser.parse(ToolType.CURSOR, file)
            val server = result.document.servers.single()
            assertEquals(McpConfigValue.Literal("actual-token"), server.headers["Authorization"])
            assertIs<McpConfigValue.Secret>(server.headers["X-Api-Key"])
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * 场景：后台项目扫描沿用默认解析入口读取含直接 Token 的官方 env 字段。
     * 预期：解析结果保持 Literal，确保后续导入和跨工具投影不擅自改变用户配置语义。
     */
    @Test
    fun `default scan path preserves literal environment values`() {
        val file = Files.createTempFile("cursor-mcp-default-redaction", ".json")
        try {
            Files.writeString(
                file,
                """{"mcpServers":{"docs":{"command":"docs-mcp","env":{"API_TOKEN":"scan-only-secret"}}}}""",
            )

            val result = parser.parse(ToolType.CURSOR, file)

            assertEquals(
                McpConfigValue.Literal("scan-only-secret"),
                result.document.servers.single().environment["API_TOKEN"],
            )
            assertTrue(result.toString().contains("scan-only-secret"))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * 场景：Cursor/Claude 用户级 MCP 文件已经存在但内容为空或仅包含空白字符。
     * 预期：解析为没有 Server 的合法空配置，避免用户级同步状态把占位文件误报为“无法判断”。
     */
    @Test
    fun `treats blank cursor and claude json mcp files as empty configuration`() {
        listOf(ToolType.CURSOR to "", ToolType.CLAUDE to " \r\n\t ").forEach { (tool, content) ->
            val file = Files.createTempFile("blank-${tool.name.lowercase()}-mcp", ".json")
            try {
                Files.writeString(file, content)

                val result = parser.parse(tool, file)

                assertTrue(result.document.servers.isEmpty())
                assertTrue(result.document.unknownTopLevelFields.isEmpty())
                assertTrue(result.warnings.isEmpty())
            } finally {
                Files.deleteIfExists(file)
            }
        }
    }

    /**
     * 场景：JSON 语法损坏。
     * 预期：抛出不包含文件正文的明确错误，由项目扫描器转换为非致命问题。
     */
    @Test
    fun `rejects malformed json without echoing source content`() {
        val file = Files.createTempFile("broken-mcp", ".json")
        try {
            Files.writeString(file, "{\"mcpServers\": { \"token\": \"very-secret\"")

            val error = assertFailsWith<IllegalArgumentException> { parser.parse(ToolType.CLAUDE, file) }

            assertTrue(error.message.orEmpty().contains("语法无效"))
            assertFalse(error.message.orEmpty().contains("very-secret"))
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
