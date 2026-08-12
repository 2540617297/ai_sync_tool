package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpConfigurationDocument
import com.ttxp.aisync.domain.McpDifference
import com.ttxp.aisync.domain.McpDifferenceType
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition

/** 未建模字段的 UI 摘要上限；防止大型嵌套扩展配置撑满计划或对比窗口。 */
private const val MAX_RAW_VALUE_SUMMARY_CHARACTERS = 240
/** 单层数组/对象最多展开的元素数；其余元素以省略数量表示，但仍参与实际差异判定。 */
private const val MAX_RAW_VALUE_COLLECTION_ITEMS = 8
/** 未建模字段最多展开四层；更深结构显示类型占位，避免恶意或异常配置造成过深递归。 */
private const val MAX_RAW_VALUE_NESTING_DEPTH = 4

/**
 * 对两个统一 MCP 文档执行确定性、脱敏的结构化比较。
 *
 * 服务不读取源文件，不连接 Server，也不会把 [McpConfigValue.Secret] 的真实值（模型中本就不存在）
 * 写入差异。输出按 Server 名和字段路径排序，便于 UI、测试和后续 SyncPlan 稳定展示。
 */
class McpDifferenceService {
    /**
     * 比较两个文档中的 Server 与已建模字段。
     *
     * @param before 旧版本或项目当前 MCP 文档。
     * @param after 新版本或中央 ACTIVE MCP 文档。
     * @return 新增、删除和字段变化列表；完全一致时为空。工具类型不同也允许比较，用于跨工具预览。
     */
    fun compare(before: McpConfigurationDocument, after: McpConfigurationDocument): List<McpDifference> {
        val oldServers = before.servers.associateBy(McpServerDefinition::name)
        val newServers = after.servers.associateBy(McpServerDefinition::name)
        val names = (oldServers.keys + newServers.keys).sortedWith(String.CASE_INSENSITIVE_ORDER)
        return buildList {
            names.forEach { name ->
                val old = oldServers[name]
                val new = newServers[name]
                when {
                    old == null && new != null -> add(
                        McpDifference(McpDifferenceType.SERVER_ADDED, name, "server", null, new.transport.name),
                    )
                    old != null && new == null -> add(
                        McpDifference(McpDifferenceType.SERVER_REMOVED, name, "server", old.transport.name, null),
                    )
                    old != null && new != null -> addAll(compareServer(old, new))
                }
            }
            compareRawMap(
                serverName = "<document>",
                fieldName = "unknownTopLevelFields",
                before = before.unknownTopLevelFields,
                after = after.unknownTopLevelFields,
            )
        }.sortedWith(compareBy(McpDifference::serverName, McpDifference::fieldPath))
    }

    /** 比较单个同名 Server；所有值先转换为安全摘要。 */
    private fun compareServer(before: McpServerDefinition, after: McpServerDefinition): List<McpDifference> = buildList {
        changed(before.name, "transport", before.transport.name, after.transport.name)
        changed(before.name, "command", before.command, after.command)
        changed(before.name, "arguments", before.arguments.joinToString(" "), after.arguments.joinToString(" "))
        changed(before.name, "url", before.url, after.url)
        changed(before.name, "workingDirectory", before.workingDirectory, after.workingDirectory)
        changed(before.name, "enabled", before.enabled?.toString(), after.enabled?.toString())
        changed(before.name, "required", before.required?.toString(), after.required?.toString())
        changed(before.name, "forwardedEnvironmentVariables", before.forwardedEnvironmentVariables.joinToString(), after.forwardedEnvironmentVariables.joinToString())
        changed(before.name, "enabledTools", before.enabledTools.joinToString(), after.enabledTools.joinToString())
        changed(before.name, "disabledTools", before.disabledTools.joinToString(), after.disabledTools.joinToString())
        changed(before.name, "bearerToken", before.bearerToken?.let { "SecretRef(${it.sourceKey})" }, after.bearerToken?.let { "SecretRef(${it.sourceKey})" })
        compareConfigMap(before.name, "environment", before.environment, after.environment)
        compareConfigMap(before.name, "headers", before.headers, after.headers)
        comparePlainMap(before.name, "environmentHeaders", before.environmentHeaders, after.environmentHeaders)
        compareRawMap(before.name, "unknownFields", before.unknownFields, after.unknownFields)
    }

    /** 比较环境变量/Header Map；Secret 只显示引用来源键。 */
    private fun MutableList<McpDifference>.compareConfigMap(
        serverName: String,
        fieldName: String,
        before: Map<String, McpConfigValue>,
        after: Map<String, McpConfigValue>,
    ) {
        (before.keys + after.keys).sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { key ->
            changed(serverName, "$fieldName.$key", before[key].safeSummary(), after[key].safeSummary())
        }
    }

    /** 比较不含真实密钥的普通字符串 Map。 */
    private fun MutableList<McpDifference>.comparePlainMap(
        serverName: String,
        fieldName: String,
        before: Map<String, String>,
        after: Map<String, String>,
    ) {
        (before.keys + after.keys).sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { key ->
            changed(serverName, "$fieldName.$key", before[key], after[key])
        }
    }

    /**
     * 逐键比较未建模扩展字段，让用户看到真正变化的是哪个字段，而不是只有“数量不同”。
     *
     * [McpRawValue.SecretValue] 永远只显示引用来源键；其它值按受限深度和长度生成确定性摘要。字段名
     * 保留在 [McpDifference.fieldPath] 中，便于 UI 给出“中央新增/项目缺少”的具体解释。
     */
    private fun MutableList<McpDifference>.compareRawMap(
        serverName: String,
        fieldName: String,
        before: Map<String, McpRawValue>,
        after: Map<String, McpRawValue>,
    ) {
        (before.keys + after.keys).sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { key ->
            changed(
                serverName = serverName,
                fieldPath = "$fieldName.$key",
                before = before[key]?.safeSummary(),
                after = after[key]?.safeSummary(),
            )
        }
    }

    /** 仅在摘要真正变化时追加字段差异。 */
    private fun MutableList<McpDifference>.changed(
        serverName: String,
        fieldPath: String,
        before: String?,
        after: String?,
    ) {
        if (before != after) add(McpDifference(McpDifferenceType.FIELD_CHANGED, serverName, fieldPath, before, after))
    }

    /** 配置值的安全摘要；Literal 可展示，Secret 永远只展示引用键。 */
    private fun McpConfigValue?.safeSummary(): String? = when (this) {
        null -> null
        is McpConfigValue.Literal -> value
        is McpConfigValue.Secret -> "SecretRef(${reference.sourceKey})"
    }

    /** 把未建模值转换成可见但有界的安全摘要；SecretRef 绝不展开真实值。 */
    private fun McpRawValue.safeSummary(): String {
        val rendered = renderRawValue(depth = 0)
        return if (rendered.length <= MAX_RAW_VALUE_SUMMARY_CHARACTERS) {
            rendered
        } else {
            rendered.take(MAX_RAW_VALUE_SUMMARY_CHARACTERS - 1) + "…"
        }
    }

    /** 递归渲染受限结构；对象键排序确保同一输入始终产生相同展示。 */
    private fun McpRawValue.renderRawValue(depth: Int): String = when (this) {
        McpRawValue.NullValue -> "null"
        is McpRawValue.StringValue -> "\"${value.escapeRawSummaryText()}\""
        is McpRawValue.SecretValue -> "SecretRef(${reference.sourceKey})"
        is McpRawValue.IntegerValue -> value.toString()
        is McpRawValue.DecimalValue -> value.toString()
        is McpRawValue.BooleanValue -> value.toString()
        is McpRawValue.ArrayValue -> if (depth >= MAX_RAW_VALUE_NESTING_DEPTH) {
            "[${values.size} 项]"
        } else {
            val visible = values.take(MAX_RAW_VALUE_COLLECTION_ITEMS).joinToString(", ") { child ->
                child.renderRawValue(depth + 1)
            }
            val omitted = values.size - MAX_RAW_VALUE_COLLECTION_ITEMS
            "[$visible${if (omitted > 0) ", …另 $omitted 项" else ""}]"
        }
        is McpRawValue.ObjectValue -> if (depth >= MAX_RAW_VALUE_NESTING_DEPTH) {
            "{${values.size} 个字段}"
        } else {
            val entries = values.entries.sortedBy { entry -> entry.key.lowercase() }
            val visible = entries.take(MAX_RAW_VALUE_COLLECTION_ITEMS).joinToString(", ") { (key, child) ->
                "$key: ${child.renderRawValue(depth + 1)}"
            }
            val omitted = entries.size - MAX_RAW_VALUE_COLLECTION_ITEMS
            "{$visible${if (omitted > 0) ", …另 $omitted 个字段" else ""}}"
        }
    }

    /** 转义控制字符和引号，避免字符串摘要破坏一行字段结构。 */
    private fun String.escapeRawSummaryText(): String = buildString(length) {
        this@escapeRawSummaryText.forEach { character ->
            append(
                when (character) {
                    '\\' -> "\\\\"
                    '"' -> "\\\""
                    '\n' -> "\\n"
                    '\r' -> "\\r"
                    '\t' -> "\\t"
                    else -> character
                },
            )
        }
    }
}
