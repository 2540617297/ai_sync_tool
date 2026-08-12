package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证保存前 CLI 测试使用正式目标格式、隔离临时目录，并且只有配置检查与协议探测同时成功时
 * 返回通过。
 *
 * 测试替换外部 CLI 边界，不启动开发机上的真实 Codex、Cursor 或 Claude 进程。
 */
class McpPreviewCliTestServiceTest {
    /**
     * 场景：Cursor 草稿格式兼容，CLI 验证与协议探测替身都返回成功。
     * 预期：服务向两个阶段传递同一隔离目录、返回 PASSED，并在调用结束后删除整个隔离目录。
     */
    @Test
    fun `materializes cursor preview for cli and deletes temporary workspace`() {
        var observedRoot: Path? = null
        val validator = McpPreviewCliValidator { tool, projectRoot, serverName ->
            observedRoot = projectRoot
            assertEquals(ToolType.CURSOR, tool)
            assertEquals("docs", serverName)
            val target = projectRoot.resolve(".cursor/mcp.json")
            assertTrue(Files.isRegularFile(target))
            assertTrue(Files.readString(target).contains("\"docs\""))
            McpToolValidationResult(McpToolValidationStatus.VALID, "Cursor CLI 已识别目标 MCP Server。")
        }
        val probe = McpPreviewServerProbe { server, projectRoot ->
            assertEquals("docs", server.name)
            assertEquals(observedRoot, projectRoot)
            McpPreviewServerProbeResult(
                McpPreviewServerProbeStatus.CONNECTED,
                "STDIO Server 已完成 initialize 并读取工具。",
                toolNames = listOf("search_docs", "read_doc"),
                toolsCapabilityDeclared = true,
            )
        }
        val service = isolatedService(validator, probe)

        val result = service.test(
            tool = ToolType.CURSOR,
            server = stdioServer(),
        )

        assertEquals(McpPreviewCliTestStatus.PASSED, result.status)
        assertEquals(listOf("search_docs", "read_doc"), result.toolNames)
        assertEquals(true, result.toolsCapabilityDeclared)
        assertFalse(Files.exists(requireNotNull(observedRoot)))
    }

    /**
     * 场景：CLI `mcp list` 能列出 Server，但配置中的启动命令实际上不存在。
     * 预期：第二阶段启动失败必须返回 CONNECTION_FAILED，不能继续沿用列表结果显示“通过”。
     */
    @Test
    fun `does not pass when cli lists server but stdio command cannot start`() {
        val validator = McpPreviewCliValidator { _, _, _ ->
            McpToolValidationResult(McpToolValidationStatus.VALID, "CLI 已识别目标 MCP Server。")
        }
        val failingProbe = McpPreviewServerProbe { _, _ ->
            McpPreviewServerProbeResult(
                McpPreviewServerProbeStatus.START_FAILED,
                "CLI 已加载配置，但无法找到或启动 STDIO 命令。",
            )
        }
        val service = isolatedService(validator, failingProbe)

        val result = service.test(
            tool = ToolType.CODEX,
            server = stdioServer().copy(command = "node1"),
        )

        assertEquals(McpPreviewCliTestStatus.CONNECTION_FAILED, result.status)
        assertFalse(result.passed)
        assertTrue(result.message.contains("无法找到或启动"))
    }

    /**
     * 场景：目标 Codex CLI 配置检查超时，但同一草稿的 STDIO initialize 与 tools/list 均成功。
     * 预期：服务仍执行协议探测并保留工具列表，返回“协议已连接、CLI 警告”，不能把 CLI 故障误报为
     * MCP Server 不可用，也不能丢弃真实连通性证据。
     */
    @Test
    fun `keeps successful protocol result when cli configuration check fails`() {
        var probeCalled = false
        val validator = McpPreviewCliValidator { _, _, _ ->
            McpToolValidationResult(
                status = McpToolValidationStatus.COMMAND_FAILED,
                message = "Codex MCP 列表命令执行超时。",
                diagnosticLog = "阶段: CLI 配置检查\n结果: 执行超时",
            )
        }
        val probe = McpPreviewServerProbe { _, _ ->
            probeCalled = true
            McpPreviewServerProbeResult(
                status = McpPreviewServerProbeStatus.CONNECTED,
                message = "STDIO Server 已完成 initialize 与 tools/list。",
                toolNames = listOf("query_database"),
                toolsCapabilityDeclared = true,
            )
        }
        val service = isolatedService(validator, probe)

        val result = service.test(ToolType.CODEX, stdioServer())

        assertTrue(probeCalled)
        assertEquals(McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING, result.status)
        assertTrue(result.protocolConnected)
        assertFalse(result.passed)
        assertEquals(McpToolValidationStatus.COMMAND_FAILED, result.cliValidationStatus)
        assertEquals(McpPreviewServerProbeStatus.CONNECTED, result.protocolProbeStatus)
        assertEquals(listOf("query_database"), result.toolNames)
        assertTrue(result.message.contains("已完成 initialize"))
        assertTrue(result.message.contains("列表命令执行超时"))
    }

    /**
     * 场景：目标电脑没有安装 Claude CLI，但远程 HTTP MCP 可以完成 initialize。
     * 预期：缺失 CLI 只形成目标配置兼容性警告，HTTP 协议结论仍为已连接；这保证某一厂商工具未
     * 安装时不会阻止用户验证与该工具无关的 MCP Server 本身。
     */
    @Test
    fun `tests protocol when selected vendor cli is not installed`() {
        val validator = McpPreviewCliValidator { _, _, _ ->
            McpToolValidationResult(
                status = McpToolValidationStatus.CLI_UNAVAILABLE,
                message = "未找到或无法启动 Claude Code CLI。",
            )
        }
        val probe = McpPreviewServerProbe { _, _ ->
            McpPreviewServerProbeResult(
                status = McpPreviewServerProbeStatus.CONNECTED,
                message = "Streamable HTTP Server 已完成 initialize。",
                toolsCapabilityDeclared = false,
            )
        }
        val service = isolatedService(validator, probe)

        val result = service.test(
            tool = ToolType.CLAUDE,
            server = stdioServer().copy(
                transport = McpTransport.HTTP,
                command = null,
                url = "https://example.invalid/mcp",
            ),
        )

        assertEquals(McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING, result.status)
        assertTrue(result.protocolConnected)
        assertEquals(McpToolValidationStatus.CLI_UNAVAILABLE, result.cliValidationStatus)
        assertEquals(McpPreviewServerProbeStatus.CONNECTED, result.protocolProbeStatus)
    }

    /**
     * 场景：生产 STDIO 探测器收到系统中不存在的可执行文件名。
     * 预期：在发送 initialize 前返回 START_FAILED，结果不包含命令名或临时目录等诊断细节。
     */
    @Test
    fun `production stdio probe rejects missing executable without leaking command`() {
        val previewRoot = Files.createTempDirectory("mcp-probe-missing-command-test")
        val missingCommand = "ai-sync-missing-mcp-command-7f44c67a"
        try {
            val result = McpStdioInitializeProbe().probe(
                server = stdioServer().copy(command = missingCommand),
                previewRoot = previewRoot,
            )

            assertEquals(McpPreviewServerProbeStatus.START_FAILED, result.status)
            assertFalse(result.message.contains(missingCommand))
            assertFalse(result.message.contains(previewRoot.toString()))
        } finally {
            previewRoot.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：草稿包含 Claude Code 无法安全表达的工作目录字段。
     * 预期：服务在生成临时文件和启动 CLI 前返回 INCOMPATIBLE，避免执行必然无效的命令。
     */
    @Test
    fun `rejects incompatible target before invoking cli`() {
        var validatorCalled = false
        val validator = McpPreviewCliValidator { _, _, _ ->
            validatorCalled = true
            McpToolValidationResult(McpToolValidationStatus.VALID, "unexpected")
        }
        val service = isolatedService(
            validator = validator,
            probe = McpPreviewServerProbe { _, _ ->
                error("不兼容配置不应进入协议探测")
            },
        )

        val result = service.test(
            tool = ToolType.CLAUDE,
            server = stdioServer().copy(workingDirectory = "tools/mcp"),
        )

        assertEquals(McpPreviewCliTestStatus.INCOMPATIBLE, result.status)
        assertFalse(validatorCalled)
        assertTrue(result.message.contains("工作目录"))
    }

    /** 构造不包含真实密钥的最小 STDIO Server。 */
    private fun stdioServer(): McpServerDefinition = McpServerDefinition(
        name = "docs",
        transport = McpTransport.STDIO,
        command = "docs-mcp",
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

    /**
     * 为单元测试创建独立的预览父目录并构造服务。
     *
     * @param validator 不启动真实 CLI 的配置检查替身。
     * @param probe 不连接真实 MCP Server 的协议探测替身。
     * @return 使用测试专属父目录的服务；单次随机子目录仍由生产创建和清理逻辑负责。
     *
     * 父目录自身通过 `deleteOnExit` 延迟删除，避免测试触碰用户真实应用数据目录；被测服务必须在
     * 每次调用结束前删除其随机子目录，否则 JVM 退出时父目录删除也会失败并暴露测试回归。
     */
    private fun isolatedService(
        validator: McpPreviewCliValidator,
        probe: McpPreviewServerProbe,
    ): McpPreviewCliTestService {
        val workspaceDirectory = Files.createTempDirectory("mcp-preview-service-test-parent-")
        workspaceDirectory.toFile().deleteOnExit()
        return McpPreviewCliTestService(
            validator = validator,
            serverProbe = probe,
            previewWorkspaceDirectory = workspaceDirectory,
        )
    }
}
