package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证跨工具 MCP 语义指纹只消除协议表示差异，不吞掉真实运行配置变化。
 *
 * 测试直接构造解析后的统一模型，不访问开发机工具配置、环境变量或密钥存储。
 */
class McpSemanticFingerprintTest {
    private val fingerprint = McpSemanticFingerprint()

    /**
     * 场景：Cursor 用 SecretRef env/Header 表达引用且省略 enabled/required，Codex 用 env_vars、
     * env_http_headers 并显式写 enabled=true、required=false。
     *
     * 预期：两份配置运行语义相同，即使完整 canonical Hash 不同，语义指纹也必须相同。
     */
    @Test
    fun `treats codex projections and cursor references as equivalent`() {
        val cursor = baseServer().copy(
            environment = mapOf("API_TOKEN" to McpConfigValue.Secret(reference("cursor-env", "API_TOKEN"))),
            headers = mapOf("X-Token" to McpConfigValue.Secret(reference("cursor-header", "HEADER_TOKEN"))),
            enabled = null,
            enabledTools = listOf("query", "schema"),
        )
        val codex = baseServer().copy(
            forwardedEnvironmentVariables = listOf("API_TOKEN"),
            environmentHeaders = mapOf("X-Token" to "HEADER_TOKEN"),
            enabled = true,
            required = false,
            enabledTools = listOf("schema", "query"),
            // 部分 Codex 配置会冗余保留 Cursor 风格 type；它与已解析 STDIO 完全一致时不应制造版本差异。
            unknownFields = mapOf("type" to McpRawValue.StringValue("stdio")),
        )

        assertFalse(
            McpCanonicalCodec().encode(cursor).contentHash == McpCanonicalCodec().encode(codex).contentHash,
            "完整 Revision Hash 应继续保留两种统一模型的结构差异",
        )
        assertTrue(fingerprint.equivalent(cursor, codex))
        assertTrue(
            McpCanonicalCodec().encode(fingerprint.normalizeForComparison(cursor)).contentHash ==
                McpCanonicalCodec().encode(fingerprint.normalizeForComparison(codex)).contentHash,
            "中央对比使用的归一化正文也必须消除宿主默认投影",
        )
    }

    /**
     * 场景：命令参数、显式停用、环境变量别名或未知扩展字段发生变化。
     * 预期：这些字段会改变执行行为或无法证明等价，任何一项变化都不能被归一化掉。
     */
    @Test
    fun `keeps behavior changes and unknown extensions different`() {
        val source = baseServer()

        assertFalse(fingerprint.equivalent(source, source.copy(arguments = listOf("--mode", "write"))))
        assertFalse(fingerprint.equivalent(source, source.copy(enabled = false)))
        assertFalse(
            fingerprint.equivalent(
                source.copy(environment = mapOf("TARGET_TOKEN" to McpConfigValue.Secret(reference("alias", "SOURCE_TOKEN")))),
                source.copy(forwardedEnvironmentVariables = listOf("SOURCE_TOKEN")),
            ),
        )
        assertFalse(
            fingerprint.equivalent(
                source,
                source.copy(unknownFields = mapOf("vendorMode" to McpRawValue.StringValue("fast"))),
            ),
        )
        assertFalse(
            fingerprint.equivalent(
                source,
                source.copy(unknownFields = mapOf("type" to McpRawValue.StringValue("http"))),
            ),
            "与已解析 STDIO 冲突的 type 不能作为冗余宿主字段忽略",
        )
        assertFalse(
            fingerprint.equivalent(
                source,
                source.copy(unknownFields = mapOf("envFile" to McpRawValue.StringValue(".env"))),
            ),
            "Cursor envFile 会改变 Server 的运行环境，不能在三端一致性判断中被归一化掉",
        )
    }

    /** 构造不含 Secret 的 STDIO 基线，参数顺序和普通值均应逐字参与语义比较。 */
    private fun baseServer(): McpServerDefinition = McpServerDefinition(
        name = "docs",
        transport = McpTransport.STDIO,
        command = "docs-mcp",
        arguments = listOf("--mode", "read"),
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

    /** 构造只含引用元数据的 SecretRef；ID 故意可变，用于证明内部 ID 不影响运行语义。 */
    private fun reference(id: String, sourceKey: String): SecretRef = SecretRef(
        id = id,
        source = SecretSource.ENVIRONMENT,
        sourceKey = sourceKey,
    )
}
