package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import java.nio.file.Path
import java.security.MessageDigest

/**
 * 生成并识别 Codex `AGENTS.md` 中的模块化 Rule 辅助入口。
 *
 * 入口没有隐藏的逐 Rule 所有权标记；本编解码器只提供确定性文本、逻辑 Hash 和保守发现。调用方只能
 * 在旧完整文本唯一命中时自动替换。旧文本缺失或重复代表用户可能已经修改现场，普通同步不得猜测
 * 覆盖。具体 Guidance 文件 Hash 才是 Rule 同步状态证据，本类返回的 Hash 不参与三方内容状态判断。
 */
class RuleAgentsEntryCodec(
    private val objectMapper: ObjectMapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS),
) {
    /**
     * 把版本化路由字段渲染为稳定 Markdown 和 SHA-256。
     *
     * @param title 非空 AGENTS 标题，不得包含换行。
     * @param headingLevel 标题的一至三级 Markdown 层级；会进入逻辑 Hash，防止预览后层级漂移。
     * @param summary 可为空的单段概要；内部换行会规范化为空格，避免破坏条目边界。
     * @param referencePath 项目内 Guidance 相对路径；绝对路径和父目录跳转会被拒绝。
     * @param applicationScope 默认范围只写引用；必输范围额外声明处理任务前必须完整读取。
     * @return 可追加到 AGENTS 的文本、规范化字段与逻辑 Hash。
     */
    fun encode(
        title: String,
        summary: String,
        referencePath: String,
        applicationScope: RuleApplicationScope = RuleApplicationScope.DEFAULT,
        headingLevel: RuleRoutingHeadingLevel = RuleRoutingHeadingLevel.LEVEL_1,
    ): EncodedRuleAgentsEntry {
        val normalizedTitle = title.trim().also {
            require(it.isNotEmpty() && '\n' !in it && '\r' !in it) { "AGENTS Rule 标题不能为空或包含换行" }
        }
        val normalizedSummary = summary.lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ")
        val normalizedReference = normalizeReferencePath(referencePath)
        val canonical = objectMapper.createObjectNode().also { root ->
            root.put("schemaVersion", SCHEMA_VERSION)
            root.put("title", normalizedTitle)
            root.put("headingLevel", headingLevel.name)
            root.put("summary", normalizedSummary)
            root.put("referencePath", normalizedReference)
            root.put("applicationScope", applicationScope.name)
        }
        val canonicalBytes = objectMapper.writer().writeValueAsBytes(canonical)
        val markdown = buildString {
            append(headingLevel.markdownPrefix).append(' ').append(normalizedTitle).append("\n\n")
            if (normalizedSummary.isNotEmpty()) append(normalizedSummary).append("\n\n")
            if (applicationScope == RuleApplicationScope.REQUIRED) {
                append("处理相关任务前，必须完整读取并遵守：\n\n")
            }
            append("- [").append(normalizedReference).append("](").append(normalizedReference).append(")\n")
        }
        return EncodedRuleAgentsEntry(
            title = normalizedTitle,
            headingLevel = headingLevel,
            summary = normalizedSummary,
            referencePath = normalizedReference,
            applicationScope = applicationScope,
            markdown = markdown,
            contentHash = hash(canonicalBytes),
        )
    }

    /**
     * 在 manifest 缺失时按“完整条目 → 稳定 ref → 标题概要”顺序保守发现。
     *
     * 结果只决定是否需要首次追加，不证明入口仍由应用管理。标题概要搜索要求两者均非空，避免空概要
     * 退化为只按常见标题命中；同 ref 即使正文被用户改写也视为已有，防止产生重复入口。
     */
    fun discover(agentsText: String, desired: EncodedRuleAgentsEntry): RuleAgentsEntryDiscovery {
        if (agentsText.contains(desired.markdown)) return RuleAgentsEntryDiscovery.EXACT_ENTRY
        if (agentsText.contains("(${desired.referencePath})") || agentsText.contains(desired.referencePath)) {
            return RuleAgentsEntryDiscovery.REFERENCE_PATH
        }
        if (desired.summary.isNotEmpty() &&
            agentsText.contains(desired.title) && agentsText.contains(desired.summary)
        ) {
            return RuleAgentsEntryDiscovery.TITLE_AND_SUMMARY
        }
        return RuleAgentsEntryDiscovery.MISSING
    }

    /**
     * 根据上次路由快照规划一次不带隐藏标记的 AGENTS 文本变化。
     *
     * @param agentsText 当前完整 AGENTS 文本；文件不存在时传空字符串。
     * @param previous manifest 对应的旧路由快照；manifest 缺失时为 null。
     * @param desired 当前中央 Revision 生成的期望入口。
     * @return 保守变化：旧完整条目唯一命中才替换；无历史时只有三类发现均缺失才追加。
     */
    fun planMutation(
        agentsText: String,
        previous: EncodedRuleAgentsEntry?,
        desired: EncodedRuleAgentsEntry,
    ): PlannedRuleAgentsMutation {
        if (previous?.contentHash == desired.contentHash) {
            return PlannedRuleAgentsMutation(RuleAgentsMutationType.NO_CHANGE, agentsText)
        }
        if (previous != null) {
            val offsets = exactOffsets(agentsText, previous.markdown)
            return if (offsets.size == 1) {
                val offset = offsets.single()
                PlannedRuleAgentsMutation(
                    RuleAgentsMutationType.REPLACE,
                    agentsText.replaceRange(offset, offset + previous.markdown.length, desired.markdown),
                )
            } else {
                PlannedRuleAgentsMutation(
                    RuleAgentsMutationType.PRESERVE_MANUAL,
                    agentsText,
                    if (offsets.isEmpty()) "旧 AGENTS 入口已被删除或修改，普通同步尊重人工现场。" else
                        "AGENTS 中存在多份旧入口，普通同步拒绝猜测替换。",
                )
            }
        }
        val discovery = discover(agentsText, desired)
        if (discovery != RuleAgentsEntryDiscovery.MISSING) {
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.DISCOVERED,
                agentsText,
                "manifest 缺失，但已通过 ${discovery.displayName} 发现疑似现有入口，不重复追加。",
            )
        }
        val separator = when {
            agentsText.isEmpty() -> ""
            agentsText.endsWith("\n\n") -> ""
            agentsText.endsWith('\n') -> "\n"
            else -> "\n\n"
        }
        return PlannedRuleAgentsMutation(
            RuleAgentsMutationType.APPEND,
            agentsText + separator + desired.markdown,
        )
    }

    /** 返回所有非重叠精确命中位置；空目标由编码器前置约束保证不会出现。 */
    private fun exactOffsets(text: String, target: String): List<Int> = buildList {
        var from = 0
        while (from <= text.length - target.length) {
            val index = text.indexOf(target, from)
            if (index < 0) break
            add(index)
            from = index + target.length
        }
    }

    /** 统一 Windows 分隔符并验证引用始终停留在项目内部。 */
    private fun normalizeReferencePath(value: String): String {
        val normalized = value.trim().replace('\\', '/')
        val path = Path.of(normalized)
        require(normalized.isNotEmpty() && !path.isAbsolute && path.none { it.toString() == ".." }) {
            "AGENTS Rule 引用路径不安全：$value"
        }
        return normalized
    }

    /** 使用固定 SHA-256 小写十六进制，便于直接写入项目 manifest。 */
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private companion object {
        /** 路由字段或规范化规则发生不兼容变化时必须递增。 */
        const val SCHEMA_VERSION: Int = 3
    }
}

/** 一条确定性的 AGENTS Rule 辅助入口；[contentHash] 不代表 AGENTS 现场文件 Hash。 */
data class EncodedRuleAgentsEntry(
    val title: String,
    val headingLevel: RuleRoutingHeadingLevel,
    val summary: String,
    val referencePath: String,
    val applicationScope: RuleApplicationScope,
    val markdown: String,
    val contentHash: String,
)

/** manifest 缺失时对当前 AGENTS 现场的保守发现结果。 */
enum class RuleAgentsEntryDiscovery {
    /** 完整的当前期望条目已经存在。 */
    EXACT_ENTRY,

    /** 相同稳定 ref 已存在，标题或概要可能被用户修改。 */
    REFERENCE_PATH,

    /** 标题与非空概要存在，但没有识别到标准 ref。 */
    TITLE_AND_SUMMARY,

    /** 三种证据均不存在，首次部署可以追加。 */
    MISSING;

    /** 用于规划提示的稳定中文说明，不暴露内部枚举名。 */
    val displayName: String
        get() = when (this) {
            EXACT_ENTRY -> "完整条目"
            REFERENCE_PATH -> "稳定引用路径"
            TITLE_AND_SUMMARY -> "标题与概要"
            MISSING -> "无入口"
        }
}

/** AGENTS 辅助入口的保守变化类型；只有 APPEND/REPLACE 会产生新文件字节。 */
enum class RuleAgentsMutationType {
    NO_CHANGE,
    APPEND,
    REPLACE,
    DISCOVERED,
    PRESERVE_MANUAL,
}

/**
 * 一次纯内存 AGENTS 变化计划。
 *
 * @property desiredText 变化后的完整文件文本；非写入类型与输入完全相同。
 * @property warning 人工现场或降级发现说明，只用于 UI/审计，不参与 Rule 状态计算。
 */
data class PlannedRuleAgentsMutation(
    val type: RuleAgentsMutationType,
    val desiredText: String,
    val warning: String? = null,
)
