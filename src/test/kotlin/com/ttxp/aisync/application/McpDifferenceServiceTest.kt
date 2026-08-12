package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpDifferenceType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 MCP 结构化 Diff 能跨工具比较，并保持用户选择的 Literal/SecretRef 语义。 */
class McpDifferenceServiceTest {
    /**
     * 场景：Cursor 配置相对 Codex 新增 Server，并把直接 Token 改为环境变量引用。
     * 预期：输出稳定字段级差异；Literal 原样显示，SecretRef 显示环境变量名称。
     */
    @Test
    fun `builds cross-tool differences with selected value modes`() {
        val codex = Files.createTempFile("mcp-diff-before", ".toml")
        val cursor = Files.createTempFile("mcp-diff-after", ".json")
        try {
            Files.writeString(
                codex,
                """
                [mcp_servers.docs]
                command = "docs"
                args = ["--old"]
                env = { API_TOKEN = "old-plain-secret" }
                """.trimIndent(),
            )
            Files.writeString(
                cursor,
                """
                {
                  "mcpServers": {
                    "docs": {
                      "command": "docs",
                      "args": ["--new"],
                      "env": { "API_TOKEN": "${'$'}{NEW_TOKEN}" },
                      "customOption": { "mode": "strict", "retries": 2 }
                    },
                    "extra": { "command": "extra" }
                  }
                }
                """.trimIndent(),
            )
            val parser = McpConfigurationParser()
            val differences = McpDifferenceService().compare(
                parser.parse(ToolType.CODEX, codex).document,
                parser.parse(ToolType.CURSOR, cursor).document,
            )

            assertTrue(differences.any { it.serverName == "extra" && it.type == McpDifferenceType.SERVER_ADDED })
            assertTrue(differences.any { it.serverName == "docs" && it.fieldPath == "arguments" })
            val tokenDiff = differences.single { it.fieldPath == "environment.API_TOKEN" }
            assertEquals("old-plain-secret", tokenDiff.beforeSummary)
            assertEquals("SecretRef(NEW_TOKEN)", tokenDiff.afterSummary)
            assertTrue(differences.toString().contains("old-plain-secret"))
            val extensionDiff = differences.single { it.fieldPath == "unknownFields.customOption" }
            assertEquals(null, extensionDiff.beforeSummary)
            assertEquals("{mode: \"strict\", retries: 2}", extensionDiff.afterSummary)
            assertFalse(
                differences.any { it.fieldPath == "unknownFields" },
                "未知字段必须逐键展示，不能退化成看不出字段名的数量摘要",
            )
        } finally {
            Files.deleteIfExists(codex)
            Files.deleteIfExists(cursor)
        }
    }
}
