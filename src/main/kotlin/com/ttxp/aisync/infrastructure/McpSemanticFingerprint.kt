package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource

/**
 * 计算跨 Codex、Cursor、Claude 表达格式的 MCP Server 语义指纹。
 *
 * 中央 Revision 的 [McpCanonicalCodec] 必须保留完整统一模型，用于不可变快照、并发校验与恢复；本类
 * 只服务于“两个已解析 Server 是否代表同一运行配置”的比较。目标工具为满足自身协议而补出的默认值，
 * 或把同一环境变量引用投影到不同官方字段时，会先归一化再计算 Hash。未知扩展字段仍参与比较，避免
 * 把无法证明等价的厂商专属行为误判为相同。
 *
 * 该指纹不是持久化内容 Hash，不能写入 Revision、同步基线或安全写入器的 expectedServerHash。
 */
class McpSemanticFingerprint(
    private val canonicalCodec: McpCanonicalCodec = McpCanonicalCodec(),
) {
    /**
     * 计算单个 Server 的稳定语义指纹。
     *
     * @param server 已由统一解析器生成或由编辑器构造的脱敏 MCP 定义；不得包含密钥明文。
     * @return 归一化模型 canonical 字节的 SHA-256；仅适合进程内比较，不作为 Revision 身份。
     * @throws IllegalArgumentException Server 中存在 canonical 编码器不能表达的损坏字段时抛出。
     */
    fun calculate(server: McpServerDefinition): String =
        canonicalCodec.encode(normalizeForComparison(server)).contentHash

    /**
     * 判断两个 Server 是否具有相同跨工具语义。
     *
     * @param first 第一份统一定义，通常来自中央 ACTIVE Revision。
     * @param second 第二份统一定义，通常来自用户或项目工具配置。
     * @return 两份归一化指纹完全相同时返回 true；名称、命令、参数、URL、普通值及未知字段差异仍返回 false。
     */
    fun equivalent(first: McpServerDefinition, second: McpServerDefinition): Boolean =
        calculate(first) == calculate(second)

    /**
     * 把工具协议造成的可证明等价表达收敛到同一个统一模型。
     *
     * `enabled` 未声明和显式 true 都表示启用；`required` 未声明和显式 false 都表示非强制启动。
     * Codex writer 为阻止用户级 false 穿透会主动写 enabled=true，而 Cursor/Claude 的普通 MCP JSON
     * 不承载这两个 Codex 开关，因此跨工具比较必须先消除这两组默认值表达差异。
     * Codex `env_vars` 只能转发同名变量，因此仅把 `KEY = SecretRef(KEY)` 合并为转发变量，保留别名引用
     * 以免掩盖不兼容配置。来源为环境变量的 Secret Header 与 Codex 的 `env_http_headers` 一一等价；
     * 本机安全存储引用不能降级成环境变量名。集合语义的工具列表和转发变量排序去重，命令参数仍
     * 保持原顺序。
     */
    fun normalizeForComparison(server: McpServerDefinition): McpServerDefinition {
        val sameNameSecretEnvironment = server.environment.mapNotNull { (targetKey, value) ->
            val secret = value as? McpConfigValue.Secret ?: return@mapNotNull null
            targetKey.takeIf {
                secret.reference.source == SecretSource.ENVIRONMENT && it == secret.reference.sourceKey
            }
        }
        val secretEnvironmentHeaders = server.headers.mapNotNull { (headerName, value) ->
            val secret = value as? McpConfigValue.Secret ?: return@mapNotNull null
            (headerName to secret.reference.sourceKey).takeIf {
                secret.reference.source == SecretSource.ENVIRONMENT
            }
        }.toMap()

        return server.copy(
            environment = server.environment
                .filterNot { (targetKey, value) ->
                    value is McpConfigValue.Secret &&
                        value.reference.source == SecretSource.ENVIRONMENT &&
                        targetKey == value.reference.sourceKey
                }
                .mapValues { (_, value) -> normalizeConfigValue(value) },
            forwardedEnvironmentVariables = (
                server.forwardedEnvironmentVariables + sameNameSecretEnvironment
                ).distinct().sorted(),
            headers = server.headers
                .filterValues { value ->
                    value !is McpConfigValue.Secret || value.reference.source != SecretSource.ENVIRONMENT
                }
                .mapValues { (_, value) -> normalizeConfigValue(value) },
            environmentHeaders = (server.environmentHeaders + secretEnvironmentHeaders).toSortedMap(),
            bearerToken = server.bearerToken?.let(::normalizeSecretRef),
            // 三种宿主的默认状态都是启用；只有显式 false 会改变运行行为并必须保留为差异。
            enabled = server.enabled?.takeUnless { it },
            // required 是 Codex 的强制初始化开关；未声明与 false 都表示不要求宿主因连接失败而退出。
            required = server.required?.takeIf { it },
            enabledTools = server.enabledTools.distinct().sorted(),
            disabledTools = server.disabledTools.distinct().sorted(),
            unknownFields = server.unknownFields
                .filterNot { (key, value) -> isRedundantTransportDiscriminator(key, value, server) }
                .mapValues { (_, value) -> normalizeRawValue(value) },
        )
    }

    /**
     * 判断未知字段中的连接方式声明是否只是 [McpServerDefinition.transport] 的宿主重复投影。
     *
     * Cursor/Claude 的 `type`、部分 Codex 版本或人工配置中的 `type/transport` 都可能在统一模型已经
     * 推断连接方式后再次出现。仅当键名属于连接方式判别字段、值为已知字符串且与模型完全一致时才
     * 忽略；冲突值、未知 transport 和其它扩展字段继续参与比较，避免掩盖真实行为差异。
     */
    private fun isRedundantTransportDiscriminator(
        key: String,
        value: McpRawValue,
        server: McpServerDefinition,
    ): Boolean {
        if (key !in REDUNDANT_TRANSPORT_FIELD_NAMES) return false
        val declared = (value as? McpRawValue.StringValue)?.value?.trim()?.lowercase() ?: return false
        val equivalentValues = when (server.transport) {
            com.ttxp.aisync.domain.McpTransport.STDIO -> setOf("stdio")
            com.ttxp.aisync.domain.McpTransport.HTTP -> setOf("http", "streamable-http", "streamable_http")
            com.ttxp.aisync.domain.McpTransport.SSE -> setOf("sse")
            com.ttxp.aisync.domain.McpTransport.UNKNOWN -> emptySet()
        }
        return declared in equivalentValues
    }

    /** SecretRef 的内部 ID 不影响运行时取值；比较时只保留来源类型和来源键。 */
    private fun normalizeSecretRef(reference: SecretRef): SecretRef = reference.copy(
        id = "semantic.${reference.source.name.lowercase()}.${reference.sourceKey}",
    )

    /** 归一化受管 Map 中的引用身份，Literal 原值必须逐字参与比较。 */
    private fun normalizeConfigValue(value: McpConfigValue): McpConfigValue = when (value) {
        is McpConfigValue.Literal -> value
        is McpConfigValue.Secret -> McpConfigValue.Secret(normalizeSecretRef(value.reference))
    }

    /** 未知字段结构和值继续参与比较，仅消除其中 SecretRef 的内部 ID 表示差异。 */
    private fun normalizeRawValue(value: McpRawValue): McpRawValue = when (value) {
        McpRawValue.NullValue -> value
        is McpRawValue.StringValue -> value
        is McpRawValue.SecretValue -> McpRawValue.SecretValue(normalizeSecretRef(value.reference))
        is McpRawValue.IntegerValue -> value
        is McpRawValue.DecimalValue -> value
        is McpRawValue.BooleanValue -> value
        is McpRawValue.ArrayValue -> McpRawValue.ArrayValue(value.values.map(::normalizeRawValue))
        is McpRawValue.ObjectValue -> McpRawValue.ObjectValue(
            value.values.mapValues { (_, child) -> normalizeRawValue(child) },
        )
    }

    private companion object {
        /** 仅这两个宿主字段可能与统一模型的 transport 成为可证明的重复表达。 */
        val REDUNDANT_TRANSPORT_FIELD_NAMES = setOf("type", "transport")
    }
}
