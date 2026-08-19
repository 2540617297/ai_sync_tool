package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Cursor dotenv 值只在交互计划中短暂存在，并严格按用户选择转换。 */
class McpEnvFileConverterTest {
    /**
     * 场景：项目 `.cursor/mcp.json` 使用相对 `.env`，文件含 export、普通值和多行引号值。
     * 预期：相对路径按项目根解析；显式 env 值优先，其余键可分别选择环境引用或普通值。
     */
    @Test
    fun `applies independent user choices for project envFile values`() {
        val root = Files.createTempDirectory("mcp-env-file-convert")
        try {
            val config = Files.createDirectories(root.resolve(".cursor")).resolve("mcp.json")
            Files.writeString(config, "{}")
            Files.writeString(
                root.resolve(".env"),
                """# local secrets
export SONAR_TOKEN=top-secret-token
STORAGE_PATH=secret-path-from-file
MULTILINE="first-secret-line
second-secret-line"
""",
            )
            val original = baseServer().copy(
                environment = mapOf("STORAGE_PATH" to McpConfigValue.Literal("E:\\safe-storage")),
                forwardedEnvironmentVariables = listOf("SONAR_TOKEN", "UNCHANGED"),
                unknownFields = mapOf("envFile" to McpRawValue.StringValue(".env")),
            )

            val converter = McpEnvFileConverter()
            val plan = requireNotNull(converter.inspect(original, config))
            val converted = converter.apply(
                plan,
                mapOf(
                    "SONAR_TOKEN" to McpEnvFileValueChoice.USER_ENVIRONMENT,
                    "MULTILINE" to McpEnvFileValueChoice.LITERAL,
                ),
            )

            assertEquals(listOf("STORAGE_PATH"), plan.shadowedVariableNames)
            assertTrue(plan.variables.first { it.name == "SONAR_TOKEN" }.suspectedSecret)
            assertTrue("envFile" !in converted.server.unknownFields)
            assertEquals(McpConfigValue.Literal("E:\\safe-storage"), converted.server.environment["STORAGE_PATH"])
            assertEquals("SONAR_TOKEN", (converted.server.environment["SONAR_TOKEN"] as McpConfigValue.Secret).reference.sourceKey)
            assertEquals(McpConfigValue.Literal("first-secret-line\nsecond-secret-line"), converted.server.environment["MULTILINE"])
            assertEquals(listOf("UNCHANGED"), converted.server.forwardedEnvironmentVariables)
            assertEquals("top-secret-token", converted.userEnvironmentValues.single().revealValue())
            val canonical = String(McpCanonicalCodec().encode(converted.server).bytes)
            assertFalse(canonical.contains("top-secret-token"))
            assertFalse(canonical.contains("secret-path-from-file"))
            assertTrue(canonical.contains("first-secret-line"))
            assertFalse(plan.toString().contains("top-secret-token"))
            assertFalse(converted.userEnvironmentValues.single().toString().contains("top-secret-token"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：dotenv 存在不受支持的活动行且包含敏感正文。
     * 预期：转换拒绝并只报告行号，异常不得回显该行内容。
     */
    @Test
    fun `rejects malformed dotenv without leaking line content`() {
        val root = Files.createTempDirectory("mcp-env-file-invalid")
        try {
            val env = root.resolve(".env")
            Files.writeString(env, "SONAR_TOKEN=ok\nsecret-token-without-assignment")
            val server = baseServer().copy(
                unknownFields = mapOf("envFile" to McpRawValue.StringValue(env.toString())),
            )

            val error = assertFailsWith<IllegalArgumentException> {
                McpEnvFileConverter().inspect(server, null)
            }
            assertTrue(error.message.orEmpty().contains("第 2 行"))
            assertFalse(error.message.orEmpty().contains("secret-token"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** 构造最小 STDIO Server；测试只关注 envFile 转换，不启动外部进程。 */
    private fun baseServer(): McpServerDefinition = McpServerDefinition(
        name = "sonarqube",
        transport = McpTransport.STDIO,
        command = "java",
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
}
