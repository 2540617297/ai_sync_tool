package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.SecretRef

/**
 * 判断 SecretRef 在当前机器上是否具有可用来源。
 *
 * 实现只能返回布尔值，不能读取或返回变量内容。是否可用只取决于启动应用的当前进程是否继承了
 * 同名非空环境变量；应用没有额外的本地值存储或回填通道。
 */
fun interface McpSecretAvailability {
    /**
     * @param reference 不含密钥值的引用描述。
     * @return 当前进程是否能定位该引用；不保证目标 Server 启动成功。
     */
    fun isAvailable(reference: SecretRef): Boolean
}

/** 仅环境变量的兼容检查器；适用于不启用本地存储的测试或受限运行环境。 */
object ProcessEnvironmentMcpSecretAvailability : McpSecretAvailability {
    /** {@inheritDoc} */
    override fun isAvailable(reference: SecretRef): Boolean =
        McpSecretSourceKeyPolicy.isSafeForProcessInjection(reference.sourceKey) &&
            !System.getenv(reference.sourceKey).isNullOrEmpty()
}

/**
 * 收集统一 MCP Server 中显式及未知字段携带的全部 SecretRef，并计算缺失来源。
 *
 * 递归未知对象/数组是为了避免未来工具把认证字段放入当前版本尚未建模的扩展结构后，UI 错误显示
 * “无需密钥”。结果只包含稳定引用键，不包含任何环境变量值。
 */
class McpSecretRefInspector(
    private val availability: McpSecretAvailability = ProcessEnvironmentMcpSecretAvailability,
) {
    /**
     * @param server 已完成脱敏保护的统一 Server。
     * @return 按来源键去重并排序的全部引用和缺失引用。
     */
    fun inspect(server: McpServerDefinition): McpSecretRefInspection {
        val references = references(server)
        return McpSecretRefInspection(
            secretRefKeys = references.map(SecretRef::sourceKey),
            missingSecretRefKeys = references.filterNot(availability::isAvailable).map(SecretRef::sourceKey),
        )
    }

    /**
     * 返回 Server 的稳定 SecretRef 集合，供存在性检查、受控解析和管理界面共享同一递归规则。
     *
     * @param server 已完成脱敏保护的统一 Server。
     * @return 按来源与来源键去重、排序的引用；不包含任何密钥值。
     */
    fun references(server: McpServerDefinition): List<SecretRef> = buildList {
        server.environment.values.forEach { value -> if (value is McpConfigValue.Secret) add(value.reference) }
        server.headers.values.forEach { value -> if (value is McpConfigValue.Secret) add(value.reference) }
        server.bearerToken?.let(::add)
        server.unknownFields.values.forEach { value -> collectRawReferences(value, this) }
    }.distinctBy { it.source to it.sourceKey }
        .sortedWith(compareBy({ it.source.ordinal }, { it.sourceKey }))

    /** 深度遍历未知字段；普通字符串和数值永远不会被误当成 SecretRef。 */
    private fun collectRawReferences(value: McpRawValue, target: MutableList<SecretRef>) {
        when (value) {
            is McpRawValue.SecretValue -> target += value.reference
            is McpRawValue.ArrayValue -> value.values.forEach { child -> collectRawReferences(child, target) }
            is McpRawValue.ObjectValue -> value.values.values.forEach { child -> collectRawReferences(child, target) }
            McpRawValue.NullValue,
            is McpRawValue.StringValue,
            is McpRawValue.IntegerValue,
            is McpRawValue.DecimalValue,
            is McpRawValue.BooleanValue,
            -> Unit
        }
    }
}

/** SecretRef 检查结果；仅包含来源键名，不包含实际密钥。 */
data class McpSecretRefInspection(
    val secretRefKeys: List<String>,
    val missingSecretRefKeys: List<String>,
)
