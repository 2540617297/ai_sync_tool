package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.McpSecretPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 结构化 MCP 编辑器纯模型测试。
 *
 * 测试不启动 Compose 窗口，也不访问数据库或项目配置文件，只验证 UI 输入到中央统一模型的转换：
 * Literal 按用户输入原样保存，SecretRef 只在用户主动选择环境变量来源时创建。
 */
class McpEditorModelsTest {
    /**
     * 场景：从 Codex 导入的远程 Server 使用官方 bearer_token_env_var。
     * 预期：编辑器把它显示为独立 Bearer 认证，不再作为不可见高级字段；保存后可修改来源键，
     * 且不会额外生成 Authorization Header。
     */
    @Test
    fun `exposes and edits imported bearer authentication`() {
        val original = emptyServer("docs").copy(
            transport = McpTransport.HTTP,
            command = null,
            url = "https://example.invalid/mcp",
            bearerToken = McpSecretPolicy.reference("docs", "bearer-token", "OLD_DOCS_TOKEN"),
        )

        val authentication = mcpEditorAuthentication(original)
        val edited = buildEditedMcpServer(
            original = original,
            rawName = "docs",
            transport = McpTransport.HTTP,
            command = "",
            url = original.url.orEmpty(),
            arguments = "",
            workingDirectory = "",
            authentication = authentication.copy(sourceKey = "NEW_DOCS_TOKEN"),
            rows = mcpEditorRows(original),
        )

        assertEquals(McpEditorAuthenticationMode.BEARER_TOKEN, authentication.mode)
        assertEquals("OLD_DOCS_TOKEN", authentication.sourceKey)
        assertTrue(mcpEditorRows(original).isEmpty())
        assertEquals("NEW_DOCS_TOKEN", edited.bearerToken?.sourceKey)
        assertTrue(edited.headers.isEmpty())
    }

    /**
     * 场景：既有远程 Server 使用 X-Auth-token SecretRef，用户再启用标准 Bearer。
     * 预期：自定义认证仍作为附加 Header 行完整展示，标准认证初始为“无”；保存后 Bearer 与
     * X-Auth-token、普通业务 Header 同时存在，二者不是互斥关系。
     */
    @Test
    fun `keeps custom header independent and combines it with bearer`() {
        val original = emptyServer("remote").copy(
            transport = McpTransport.SSE,
            command = null,
            url = "https://example.invalid/sse",
            headers = linkedMapOf(
                "X-Auth-token" to McpConfigValue.Secret(
                    McpSecretPolicy.reference("remote", "X-Auth-token", "REMOTE_TOKEN"),
                ),
                "X-Region" to McpConfigValue.Literal("cn"),
            ),
        )

        val authentication = mcpEditorAuthentication(original)
        val rows = mcpEditorRows(original)
        val edited = buildEditedMcpServer(
            original = original,
            rawName = "remote",
            transport = McpTransport.SSE,
            command = "",
            url = original.url.orEmpty(),
            arguments = "",
            workingDirectory = "",
            authentication = McpEditorAuthentication(
                mode = McpEditorAuthenticationMode.BEARER_TOKEN,
                sourceKey = "STANDARD_BEARER_TOKEN",
            ),
            rows = rows,
        )

        assertEquals(McpEditorAuthenticationMode.NONE, authentication.mode)
        assertEquals(listOf("X-Auth-token", "X-Region"), rows.map(McpEditorConfigRow::key))
        assertEquals("STANDARD_BEARER_TOKEN", edited.bearerToken?.sourceKey)
        assertEquals(
            "REMOTE_TOKEN",
            assertIs<McpConfigValue.Secret>(edited.headers.getValue("X-Auth-token")).reference.sourceKey,
        )
        assertEquals(McpConfigValue.Literal("cn"), edited.headers["X-Region"])
    }

    /**
     * 场景：编辑一个同时包含普通环境变量、Header SecretRef 与未暴露高级字段的既有 Server。
     * 预期：结构化行准确区分作用域和值类型；Codex env_http_headers 也显示并归一为 Header SecretRef，
     * 保存后其它高级字段和未知字段保持不变，真实密钥从未出现。
     */
    @Test
    fun `round trips structured rows while preserving advanced fields`() {
        val original = emptyServer("remote").copy(
            transport = McpTransport.HTTP,
            url = "https://old.example.invalid/mcp",
            environment = linkedMapOf("LOG_LEVEL" to McpConfigValue.Literal("info")),
            headers = linkedMapOf(
                "X-Auth-token" to McpConfigValue.Secret(
                    McpSecretPolicy.reference("remote", "X-Auth-token", "MCP_AUTH_TOKEN"),
                ),
            ),
            environmentHeaders = mapOf("X-Trace" to "TRACE_ID"),
            enabledTools = listOf("query"),
            unknownFields = mapOf("vendorOption" to McpRawValue.BooleanValue(true)),
        )

        val authentication = mcpEditorAuthentication(original)
        val rows = mcpEditorRows(original)
        val edited = buildEditedMcpServer(
            original = original,
            rawName = "remote",
            transport = McpTransport.HTTP,
            command = "",
            url = "https://new.example.invalid/mcp",
            arguments = "",
            workingDirectory = "",
            authentication = authentication,
            rows = rows,
        )

        assertEquals(3, rows.size)
        assertEquals(McpEditorConfigScope.ENVIRONMENT, rows[0].scope)
        assertEquals(McpEditorValueKind.LITERAL, rows[0].valueKind)
        assertEquals(McpEditorConfigScope.HEADER, rows[1].scope)
        assertEquals(McpEditorValueKind.SECRET_REF, rows[1].valueKind)
        assertEquals("X-Auth-token", rows[1].key)
        assertEquals("MCP_AUTH_TOKEN", rows[1].value)
        assertEquals("X-Trace", rows[2].key)
        assertEquals("TRACE_ID", rows[2].value)
        assertEquals("https://new.example.invalid/mcp", edited.url)
        assertTrue(edited.environmentHeaders.isEmpty())
        assertEquals(listOf("query"), edited.enabledTools)
        assertEquals(McpRawValue.BooleanValue(true), edited.unknownFields["vendorOption"])
        assertEquals(
            "MCP_AUTH_TOKEN",
            assertIs<McpConfigValue.Secret>(edited.headers.getValue("X-Auth-token")).reference.sourceKey,
        )
        assertEquals(
            "TRACE_ID",
            assertIs<McpConfigValue.Secret>(edited.headers.getValue("X-Trace")).reference.sourceKey,
        )
    }

    /**
     * 场景：按用户示例创建一个 HTTP 与两个 SSE Server，并为 X-Auth-token 选择 SecretRef。
     * 预期：三条 URL/transport 均准确保存，Header 只含统一来源键，不包含示例中的真实 Token。
     */
    @Test
    fun `builds example http and sse servers with one shared secret source`() {
        val examples = listOf(
            Triple("flux-db", McpTransport.HTTP, "https://test6.wmsdev.net:18083/a07SysBizSrv/mcp/message"),
            Triple("tmssrv", McpTransport.SSE, "https://test6.wmsdev.net:18081/tmssrv/sse"),
            Triple("scesrv", McpTransport.SSE, "https://test6.wmsdev.net:18081/scesrv/sse"),
        )

        val editedServers = examples.map { (name, transport, url) ->
            buildEditedMcpServer(
                original = emptyServer(name),
                rawName = name,
                transport = transport,
                command = "",
                url = url,
                arguments = "",
                workingDirectory = "",
                rows = listOf(
                    McpEditorConfigRow(
                        id = 0,
                        scope = McpEditorConfigScope.HEADER,
                        key = "X-Auth-token",
                        valueKind = McpEditorValueKind.SECRET_REF,
                        value = "WMSDEV_MCP_AUTH_TOKEN",
                    ),
                ),
            )
        }

        assertEquals(listOf(McpTransport.HTTP, McpTransport.SSE, McpTransport.SSE), editedServers.map { it.transport })
        assertEquals(examples.map { it.third }, editedServers.map { it.url })
        editedServers.forEach { server ->
            val secret = assertIs<McpConfigValue.Secret>(server.headers.getValue("X-Auth-token"))
            assertEquals("WMSDEV_MCP_AUTH_TOKEN", secret.reference.sourceKey)
            assertTrue(server.toString().contains("WMSDEV_MCP_AUTH_TOKEN"))
        }
    }

    /**
     * 场景：用户在“标头”分组直接填写 Authorization Key/Value。
     * 预期：与 Codex 原生 MCP 表单一致，值按 Literal 原样保存，不根据字段名强制转换为 SecretRef。
     */
    @Test
    fun `preserves sensitive literal header selected by user`() {
        val edited = buildEditedMcpServer(
            original = emptyServer("remote"),
            rawName = "remote",
            transport = McpTransport.HTTP,
            command = "",
            url = "https://example.invalid/mcp",
            arguments = "",
            workingDirectory = "",
            rows = listOf(
                McpEditorConfigRow(
                    0,
                    McpEditorConfigScope.HEADER,
                    "Authorization",
                    McpEditorValueKind.LITERAL,
                    "Bearer direct-token",
                ),
            ),
        )

        assertEquals(McpConfigValue.Literal("Bearer direct-token"), edited.headers["Authorization"])
    }

    /**
     * 场景：用户在保存前预览一个包含 Bearer、Header SecretRef 和普通 Header 的远程 MCP。
     * 预期：Codex 展示 env_http_headers / bearer_token_env_var，Cursor 与 Claude 展示各自占位符；
     * 所有预览都只包含来源键，不包含窗口内可能填写的本机真实密钥。
     */
    @Test
    fun `previews target files without expanding secret values`() {
        val server = buildEditedMcpServer(
            original = emptyServer("remote"),
            rawName = "remote",
            transport = McpTransport.HTTP,
            command = "",
            url = "https://example.invalid/mcp",
            arguments = "",
            workingDirectory = "",
            authentication = McpEditorAuthentication(
                mode = McpEditorAuthenticationMode.BEARER_TOKEN,
                sourceKey = "REMOTE_BEARER_TOKEN",
            ),
            rows = listOf(
                McpEditorConfigRow(0, McpEditorConfigScope.HEADER, "X-Auth-token", McpEditorValueKind.SECRET_REF, "REMOTE_TOKEN"),
                McpEditorConfigRow(1, McpEditorConfigScope.HEADER, "X-Region", McpEditorValueKind.LITERAL, "cn"),
            ),
        )

        val previews = mcpEditorTargetPreviews(server).associateBy(McpEditorTargetPreview::tool)
        val codex = previews.getValue(ToolType.CODEX).content
        val cursor = previews.getValue(ToolType.CURSOR).content
        val claude = previews.getValue(ToolType.CLAUDE).content

        assertTrue(codex.contains("env_http_headers"))
        assertTrue(codex.contains("bearer_token_env_var = \"REMOTE_BEARER_TOKEN\""))
        assertTrue(codex.contains("\"X-Auth-token\" = \"REMOTE_TOKEN\""))
        assertTrue(cursor.contains("\"Authorization\" : \"Bearer \${env:REMOTE_BEARER_TOKEN}\""))
        assertTrue(cursor.contains("\"X-Auth-token\" : \"\${env:REMOTE_TOKEN}\""))
        assertTrue(claude.contains("\"Authorization\" : \"Bearer \${REMOTE_BEARER_TOKEN}\""))
        assertTrue(claude.contains("\"X-Auth-token\" : \"\${REMOTE_TOKEN}\""))
        previews.values.forEach { preview ->
            assertTrue(!preview.content.contains("visible-local-secret"))
        }
    }

    /**
     * 场景：预览 STDIO Server 的参数、工作目录和环境变量。
     * 预期：Codex 使用 TOML table，Cursor/Claude 使用 mcpServers JSON；普通环境变量按用户输入展示。
     */
    @Test
    fun `previews stdio server in all supported target formats`() {
        val server = buildEditedMcpServer(
            original = emptyServer("local"),
            rawName = "local",
            transport = McpTransport.STDIO,
            command = "node",
            url = "",
            arguments = "server.js\n--stdio",
            workingDirectory = "",
            rows = listOf(
                McpEditorConfigRow(0, McpEditorConfigScope.ENVIRONMENT, "LOG_LEVEL", McpEditorValueKind.LITERAL, "debug"),
            ),
        )

        val previews = mcpEditorTargetPreviews(server)

        assertEquals(listOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), previews.map(McpEditorTargetPreview::tool))
        assertTrue(previews.getValue(ToolType.CODEX).contains("[mcp_servers.\"local\"]"))
        assertTrue(previews.getValue(ToolType.CURSOR).contains("\"mcpServers\""))
        assertTrue(previews.getValue(ToolType.CLAUDE).contains("\"type\" : \"stdio\""))
        assertTrue(previews.all { it.content.contains("LOG_LEVEL") && it.content.contains("debug") })
    }

    /**
     * 场景：从 Cursor 导入的 STDIO Server 包含 `envFile`，用户在中央编辑器中查看或清除该路径。
     *
     * 预期：编辑器只读取路径字符串而不打开 dotenv 文件；Cursor 生成原样预览，Codex/Claude
     * 明确标记需转换且不生成伪配置。用户清空字段后，新 Revision 不再携带该扩展。
     */
    @Test
    fun `edits cursor envFile and suppresses incompatible target previews`() {
        val original = emptyServer("sonarqube").copy(
            unknownFields = mapOf("envFile" to McpRawValue.StringValue("E:\\mcp-tools\\sonarqube\\.env")),
        )

        val cursorEnvironmentFile = mcpEditorCursorEnvFile(original)
        val previews = mcpEditorTargetPreviews(original).associateBy(McpEditorTargetPreview::tool)

        assertEquals("E:\\mcp-tools\\sonarqube\\.env", cursorEnvironmentFile)
        assertTrue(previews.getValue(ToolType.CURSOR).compatibilityIssues.isEmpty())
        assertTrue(previews.getValue(ToolType.CURSOR).content.contains("\"envFile\""))
        assertTrue(previews.getValue(ToolType.CODEX).content.isEmpty())
        assertTrue(previews.getValue(ToolType.CODEX).compatibilityIssues.any { it.contains("envFile") })
        assertTrue(previews.getValue(ToolType.CLAUDE).content.isEmpty())
        assertTrue(previews.getValue(ToolType.CLAUDE).compatibilityIssues.any { it.contains("envFile") })

        val cleared = buildEditedMcpServer(
            original = original,
            rawName = original.name,
            transport = original.transport,
            command = original.command.orEmpty(),
            url = "",
            arguments = "",
            workingDirectory = "",
            cursorEnvironmentFile = "",
            rows = emptyList(),
        )
        assertTrue("envFile" !in cleared.unknownFields)
    }

    /**
     * 场景：用户打开编辑窗口后没有修改任何字段。
     * 预期：保存按钮应保持置灰；判断基于统一 Server 语义，而不是强制创建新 Revision。
     */
    @Test
    fun `does not enable save when editor has no changes`() {
        val original = emptyServer("local")
        val baseline = buildEditedMcpServer(
            original = original,
            rawName = original.name,
            transport = original.transport,
            command = original.command.orEmpty(),
            url = "",
            arguments = "",
            workingDirectory = "",
            rows = emptyList(),
        )

        val enabled = hasMcpEditorSaveChanges(
            initialServer = original,
            baselineServer = baseline,
            currentServer = baseline,
            rawFormChanged = false,
        )

        assertEquals(false, enabled)
    }

    /**
     * 场景：用户只增加参数尾部空行或字段首尾空白，保存后统一模型不会变化。
     * 预期：保存仍然置灰，避免创建内容完全相同的中央 Revision。
     */
    @Test
    fun `does not enable save for input differences normalized away`() {
        val original = emptyServer("local").copy(arguments = listOf("--stdio"))
        val baseline = buildEditedMcpServer(
            original = original,
            rawName = "local",
            transport = McpTransport.STDIO,
            command = "tool",
            url = "",
            arguments = "--stdio",
            workingDirectory = "",
            rows = emptyList(),
        )
        val current = buildEditedMcpServer(
            original = original,
            rawName = " local ",
            transport = McpTransport.STDIO,
            command = " tool ",
            url = "",
            arguments = "--stdio\n\n",
            workingDirectory = "   ",
            rows = emptyList(),
        )

        val enabled = hasMcpEditorSaveChanges(
            initialServer = original,
            baselineServer = baseline,
            currentServer = current,
            rawFormChanged = true,
        )

        assertEquals(false, enabled)
    }

    /**
     * 场景：用户删除必填命令，当前表单已经无法构建 Server。
     * 预期：保存按钮保持可点击，由点击后的统一校验显示错误，而不是无解释地置灰。
     */
    @Test
    fun `enables save for invalid changed form so validation can explain`() {
        val original = emptyServer("local")

        val enabled = hasMcpEditorSaveChanges(
            initialServer = original,
            baselineServer = original,
            currentServer = null,
            rawFormChanged = true,
        )

        assertEquals(true, enabled)
    }

    /**
     * 场景：用户选择标准 Bearer 认证后，又在高级配置声明 Authorization Header。
     * 预期：保存前拒绝重复认证来源，避免目标 writer 生成两个互相覆盖的 Authorization 值。
     */
    @Test
    fun `rejects authorization header duplicated by bearer authentication`() {
        val error = assertFailsWith<IllegalArgumentException> {
            buildEditedMcpServer(
                original = emptyServer("remote"),
                rawName = "remote",
                transport = McpTransport.HTTP,
                command = "",
                url = "https://example.invalid/mcp",
                arguments = "",
                workingDirectory = "",
                authentication = McpEditorAuthentication(
                    mode = McpEditorAuthenticationMode.BEARER_TOKEN,
                    sourceKey = "REMOTE_TOKEN",
                ),
                rows = listOf(
                    McpEditorConfigRow(
                        0,
                        McpEditorConfigScope.HEADER,
                        "Authorization",
                        McpEditorValueKind.SECRET_REF,
                        "OTHER_TOKEN",
                    ),
                ),
            )
        }

        assertTrue(error.message.orEmpty().contains("配置键重复"))
    }

    /**
     * 场景：用户添加大小写不同但语义相同的两个 HTTP Header。
     * 预期：Header 按协议大小写不敏感规则判重并阻止保存，避免目标工具合并结果不确定。
     */
    @Test
    fun `rejects duplicate header names case insensitively`() {
        val error = assertFailsWith<IllegalArgumentException> {
            buildEditedMcpServer(
                original = emptyServer("remote"),
                rawName = "remote",
                transport = McpTransport.SSE,
                command = "",
                url = "https://example.invalid/sse",
                arguments = "",
                workingDirectory = "",
                rows = listOf(
                    McpEditorConfigRow(0, McpEditorConfigScope.HEADER, "X-Mode", McpEditorValueKind.LITERAL, "a"),
                    McpEditorConfigRow(1, McpEditorConfigScope.HEADER, "x-mode", McpEditorValueKind.LITERAL, "b"),
                ),
            )
        }

        assertTrue(error.message.orEmpty().contains("配置键重复"))
    }

    /** 创建不含密钥和高级选项的基础 Server，供每个测试只覆盖其关注字段。 */
    private fun emptyServer(name: String): McpServerDefinition = McpServerDefinition(
        name = name,
        transport = McpTransport.STDIO,
        command = "tool",
        arguments = emptyList(),
        url = null,
        workingDirectory = null,
        environment = emptyMap(),
        forwardedEnvironmentVariables = emptyList(),
        headers = emptyMap(),
        environmentHeaders = emptyMap(),
        bearerToken = null,
        enabled = null,
        required = null,
        enabledTools = emptyList(),
        disabledTools = emptyList(),
        unknownFields = emptyMap(),
    )

    /** 测试中按工具取预览正文；缺失目标说明预览列表顺序或覆盖范围被破坏。 */
    private fun List<McpEditorTargetPreview>.getValue(tool: ToolType): String =
        first { it.tool == tool }.content
}
