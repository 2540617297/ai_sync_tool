package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 验证同步中心 SecretRef 摘要只处理引用键，不读取或回显密钥值。 */
class McpSecretRefInspectorTest {
    /**
     * 场景：Server 同时在环境变量、Header、Bearer 和未知嵌套字段中声明 SecretRef。
     * 预期：引用按键去重排序，存在性策略只返回布尔值，缺失集合不包含任何真实密钥内容。
     */
    @Test
    fun `collects explicit and nested secret references without values`() {
        val token = reference("TOKEN")
        val password = reference("DB_PASSWORD")
        val nested = reference("NESTED_SECRET")
        val inspector = McpSecretRefInspector { reference -> reference.sourceKey == "TOKEN" }
        val server = server(
            environment = mapOf("API_TOKEN" to McpConfigValue.Secret(token)),
            headers = mapOf("Authorization" to McpConfigValue.Secret(password)),
            bearerToken = token,
            unknownFields = mapOf(
                "extension" to McpRawValue.ObjectValue(
                    mapOf("credentials" to McpRawValue.ArrayValue(listOf(McpRawValue.SecretValue(nested)))),
                ),
            ),
        )

        val result = inspector.inspect(server)

        assertEquals(listOf("DB_PASSWORD", "NESTED_SECRET", "TOKEN"), result.secretRefKeys)
        assertEquals(listOf("DB_PASSWORD", "NESTED_SECRET"), result.missingSecretRefKeys)
        assertFalse(result.toString().contains("actual-secret-value"))
    }

    /**
     * 场景：Server 只有普通文本配置。
     * 预期：不调用存在性检查器，UI 可以明确显示“无需密钥”而不是“未知”。
     */
    @Test
    fun `returns empty status for server without secret references`() {
        var availabilityCalled = false
        val inspector = McpSecretRefInspector {
            availabilityCalled = true
            false
        }

        val result = inspector.inspect(server(environment = mapOf("LOG_LEVEL" to McpConfigValue.Literal("info"))))

        assertEquals(emptyList(), result.secretRefKeys)
        assertEquals(emptyList(), result.missingSecretRefKeys)
        assertFalse(availabilityCalled)
    }

    /** 创建只含测试关注字段的统一 Server，其余字段使用无副作用默认值。 */
    private fun server(
        environment: Map<String, McpConfigValue> = emptyMap(),
        headers: Map<String, McpConfigValue> = emptyMap(),
        bearerToken: SecretRef? = null,
        unknownFields: Map<String, McpRawValue> = emptyMap(),
    ): McpServerDefinition = McpServerDefinition(
        name = "database",
        transport = McpTransport.STDIO,
        command = "database-mcp",
        arguments = emptyList(),
        url = null,
        workingDirectory = null,
        environment = environment,
        forwardedEnvironmentVariables = emptyList(),
        headers = headers,
        environmentHeaders = emptyMap(),
        bearerToken = bearerToken,
        enabled = null,
        required = null,
        enabledTools = emptyList(),
        disabledTools = emptyList(),
        unknownFields = unknownFields,
    )

    /** 测试引用只包含来源键和稳定 ID，不包含对应环境变量值。 */
    private fun reference(sourceKey: String): SecretRef = SecretRef(
        id = "mcp.database.${sourceKey.lowercase()}",
        source = SecretSource.ENVIRONMENT,
        sourceKey = sourceKey,
    )
}
