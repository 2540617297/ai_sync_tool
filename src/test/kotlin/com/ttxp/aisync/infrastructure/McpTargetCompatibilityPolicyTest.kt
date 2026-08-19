package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ToolType
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 验证工具专属 MCP 字段不会在跨工具同步时被静默丢弃或写成目标工具无法识别的配置。
 *
 * 测试只构造统一模型，不创建或读取真实 `.env` 文件，确保密钥文件内容不进入测试输出与 Hash。
 */
class McpTargetCompatibilityPolicyTest {
    /**
     * 场景：从 Cursor 导入的 Server 通过 `envFile` 加载本机 dotenv 文件。
     *
     * 预期：Cursor 同端同步继续原样保留该扩展；Codex 和 Claude 都必须在规划/执行前阻断，因为
     * 两端没有等价的单 Server 字段，应用也不能通过读取 dotenv 文件来伪造等价配置。
     */
    @Test
    fun `cursor envFile is only compatible with cursor target`() {
        val server = baseServer().copy(
            unknownFields = mapOf("envFile" to McpRawValue.StringValue("E:\\mcp-tools\\sonarqube\\.env")),
        )

        assertTrue(McpTargetCompatibilityPolicy.issues(ToolType.CURSOR, server).isEmpty())
        assertTrue(
            McpTargetCompatibilityPolicy.issues(ToolType.CODEX, server)
                .any { issue -> issue.contains("envFile 需先转换") },
        )
        assertTrue(
            McpTargetCompatibilityPolicy.issues(ToolType.CLAUDE, server)
                .any { issue -> issue.contains("envFile 需先转换") },
        )
    }

    /** 构造没有环境变量或工具扩展的最小 STDIO Server，便于测试只观察 envFile 兼容性。 */
    private fun baseServer(): McpServerDefinition = McpServerDefinition(
        name = "sonarqube",
        transport = McpTransport.STDIO,
        command = "java.exe",
        arguments = listOf("-jar", "sonarqube-mcp-server.jar"),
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
}
