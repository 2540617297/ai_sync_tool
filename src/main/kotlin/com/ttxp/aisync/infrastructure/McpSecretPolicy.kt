package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource
import java.util.Locale

/**
 * MCP 配置的统一密钥识别与 SecretRef 生成策略。
 *
 * 本策略识别环境变量占位符，并为用户显式选择的 SecretRef/Bearer 配置生成稳定引用。字段名敏感性
 * 只用于未知扩展字段的保守保护和界面提示；官方 `env`、`headers`、`http_headers` 中用户直接填写
 * 的值按 Codex 原生配置语义保留，不再仅因键名包含 token/authorization 就强制改写。
 */
object McpSecretPolicy {
    /** 常见密钥字段片段；采用保守包含判断，兼容 snake_case、kebab-case 与 camelCase。 */
    private val sensitiveFieldFragments = listOf(
        "token", "secret", "password", "passwd", "apikey", "api_key", "api-key",
        "authorization", "cookie", "credential",
    )

    /** 支持 `${VAR}` 与 `${env:VAR}` 两种常见环境变量占位符，不解析或展开真实值。 */
    private val environmentPlaceholderPattern = Regex("^\\$\\{(?:env:)?([A-Za-z_][A-Za-z0-9_]*)}$")

    /**
     * 判断字段名是否具有敏感语义。
     *
     * @param fieldName 环境变量、Header 或未知字段名称；允许任意大小写。
     * @return 命中常见认证/密钥词时为 `true`。
     */
    fun isSensitiveField(fieldName: String): Boolean {
        val normalized = fieldName.lowercase(Locale.ROOT)
        return sensitiveFieldFragments.any(normalized::contains)
    }

    /**
     * 将字符串转换为普通值或 SecretRef。
     *
     * @param serverName MCP Server 名，用于生成稳定引用 ID。
     * @param fieldName 当前字段名。
     * @param value 原始字符串；普通文本原样保留，环境变量占位符转换为引用。
     * @param forceSecret 调用方确认该字段属于认证通道时强制转引用，例如 Bearer Token。
     * @return 不包含非必要密钥明文的配置值。
     */
    fun protect(
        serverName: String,
        fieldName: String,
        value: String,
        forceSecret: Boolean = false,
    ): McpConfigValue {
        val placeholderKey = environmentPlaceholderKey(value)
        if (forceSecret || placeholderKey != null) {
            val sourceKey = placeholderKey ?: fieldName.toEnvironmentKey()
            return McpConfigValue.Secret(reference(serverName, fieldName, sourceKey))
        }
        return McpConfigValue.Literal(value)
    }

    /** 返回 `${VAR}` 或 `${env:VAR}` 占位符中的环境变量名；非占位符返回空。 */
    fun environmentPlaceholderKey(value: String): String? =
        environmentPlaceholderPattern.matchEntire(value.trim())?.groupValues?.get(1)

    /**
     * 为已经以“环境变量名”表达的配置创建引用，例如 Codex `bearer_token_env_var`。
     *
     * @param serverName MCP Server 名。
     * @param fieldName 统一模型字段名，用于生成引用 ID。
     * @param sourceKey 目标机器环境变量名，必须非空。
     * @return 不读取环境变量值的引用对象。
     */
    fun reference(serverName: String, fieldName: String, sourceKey: String): SecretRef {
        require(sourceKey.isNotBlank()) { "SecretRef 环境变量名不能为空" }
        val serverId = serverName.toReferenceSegment()
        val fieldId = fieldName.toReferenceSegment()
        return SecretRef(
            id = "mcp.$serverId.$fieldId",
            source = SecretSource.ENVIRONMENT,
            sourceKey = sourceKey,
        )
    }

    /** 把自由文本规范化为只包含小写字母、数字和连字符的引用片段。 */
    private fun String.toReferenceSegment(): String = lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifBlank { "value" }

    /** 强制 SecretRef 且未显式声明环境变量时生成可执行的建议变量名，不包含原始值。 */
    private fun String.toEnvironmentKey(): String = uppercase(Locale.ROOT)
        .replace(Regex("[^A-Z0-9]+"), "_")
        .trim('_')
        .ifBlank { "MCP_SECRET" }
}
