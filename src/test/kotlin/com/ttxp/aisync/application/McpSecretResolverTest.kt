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

/** 验证环境变量引用只从当前进程环境解析，不存在应用本地密钥或调用方明文兜底。 */
class McpSecretResolverTest {
    /** 场景：部分引用存在于进程环境；预期只返回存在的值，并稳定报告其它缺失变量名。 */
    @Test
    fun `resolves only process environment and reports missing keys`() {
        val resolver = McpSecretResolver(environmentLookup = { key ->
            if (key == "PRIMARY_TOKEN") "environment-primary" else null
        })

        val result = resolver.resolve(server("PRIMARY_TOKEN", "MISSING_TOKEN"))

        assertEquals(mapOf("PRIMARY_TOKEN" to "environment-primary"), result.environment)
        assertEquals(listOf("MISSING_TOKEN"), result.missingSourceKeys)
        assertFalse(result.toString().contains("mcp.docs"))
    }

    /** 场景：远程 Header 额外声明环境变量名；预期与模型引用一起解析且不写回 Server。 */
    @Test
    fun `resolves additional environment header source keys`() {
        val resolver = McpSecretResolver(environmentLookup = { key -> "value-for-$key" })

        val result = resolver.resolve(server("PRIMARY_TOKEN"), setOf("HEADER_TOKEN"))

        assertEquals("value-for-PRIMARY_TOKEN", result.environment["PRIMARY_TOKEN"])
        assertEquals("value-for-HEADER_TOKEN", result.environment["HEADER_TOKEN"])
        assertEquals(emptyList(), result.missingSourceKeys)
    }

    /** 构造包含给定环境变量引用的最小 Server。 */
    private fun server(vararg sourceKeys: String): McpServerDefinition = McpServerDefinition(
        name = "docs",
        transport = McpTransport.STDIO,
        command = "docs-mcp",
        arguments = emptyList(),
        url = null,
        workingDirectory = null,
        environment = sourceKeys.associateWith { key ->
            McpConfigValue.Secret(SecretRef("mcp.docs.${key.lowercase()}", SecretSource.ENVIRONMENT, key))
        },
        forwardedEnvironmentVariables = emptyList(),
        headers = emptyMap(),
        environmentHeaders = emptyMap(),
        bearerToken = null,
        enabled = null,
        required = null,
        enabledTools = emptyList(),
        disabledTools = emptyList(),
        unknownFields = emptyMap<String, McpRawValue>(),
    )
}
