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
 * 在旧完整文本唯一命中时自动替换。例外是 manifest 已证明中央路由身份未变，但现场丢失了该 ref：
 * 此时可以只补回已订阅的确定性入口。具体 Guidance 文件 Hash 才是 Rule 同步状态证据，本类返回的 Hash 不参与
 * 三方内容状态判断。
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
     * @return 保守变化：旧完整条目唯一命中才替换；中央路由身份未变时会校验现场 ref 并补回；
     * 无历史时只有三类发现均缺失才追加。
     */
    fun planMutation(
        agentsText: String,
        previous: EncodedRuleAgentsEntry?,
        desired: EncodedRuleAgentsEntry,
    ): PlannedRuleAgentsMutation {
        if (previous?.contentHash == desired.contentHash) {
            return planUnchangedManagedEntry(agentsText, desired)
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

    /**
     * 规划删除一个由 manifest 精确证明的 Codex Rule 辅助入口。
     *
     * 删除协议不使用标题、概要或相似路径做模糊匹配：只有上次 Revision 渲染出的完整 Markdown 在
     * `AGENTS.md` 中唯一命中时才删除；入口已经完全不存在时保持幂等。如果相同引用仍以人工改写形式
     * 存在，或完整条目重复出现，则返回 [RuleAgentsMutationType.PRESERVE_MANUAL]，由上层阻断整个
     * Guidance Bundle 删除，避免留下悬空引用或误删项目自有说明。
     *
     * @param agentsText 当前完整 `AGENTS.md` 文本；文件不存在时传空字符串。
     * @param previous manifest 中 `agentsEntryHash` 对应的历史确定性入口，不可为空。
     * @return 删除后的完整文本及安全提示；本方法只计算内存快照，不写项目文件。
     */
    fun planRemoval(
        agentsText: String,
        previous: EncodedRuleAgentsEntry,
    ): PlannedRuleAgentsMutation {
        val candidates = listOf(
            previous.markdown,
            previous.markdown.replace("\n", "\r\n"),
        ).distinct().flatMap { markdown -> exactOffsets(agentsText, markdown).map { it to markdown } }
        if (candidates.size == 1) {
            val (offset, markdown) = candidates.single()
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.REMOVE,
                agentsText.removeRange(offset, offset + markdown.length),
            )
        }
        if (candidates.size > 1) {
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.PRESERVE_MANUAL,
                agentsText,
                "AGENTS 中存在多份同一受管入口，删除操作拒绝猜测目标。",
            )
        }
        if (agentsText.contains(previous.referencePath)) {
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.PRESERVE_MANUAL,
                agentsText,
                "AGENTS 中的 Rule 引用已被人工改写，删除操作拒绝留下悬空引用。",
            )
        }
        return PlannedRuleAgentsMutation(
            RuleAgentsMutationType.NO_CHANGE,
            agentsText,
            "AGENTS 中的受管入口已不存在，本次只移除 Guidance 与 manifest 身份。",
        )
    }

    /**
     * 当 manifest 中的入口 Hash 与当前中央入口一致时，仍复核 `AGENTS.md` 现场。
     *
     * 逻辑 Hash 相同只说明中央路由字段没有改版，不能证明用户文件中的 Markdown ref 仍存在。
     * 若用户只删除了标准链接行，使用唯一的标题/概要前缀原位补齐，避免复制标题；若整个入口
     * 都被删除，则在保留其他项目说明的前提下重新追加。同一 ref 仍以其它文本形式存在或前缀重复时，
     * 不猜测用户意图，继续保留人工现场。
     */
    private fun planUnchangedManagedEntry(
        agentsText: String,
        desired: EncodedRuleAgentsEntry,
    ): PlannedRuleAgentsMutation {
        val exact = listOf(
            desired.markdown,
            desired.markdown.replace("\n", "\r\n"),
        ).distinct().flatMap { markdown -> exactOffsets(agentsText, markdown) }
        if (exact.size == 1) {
            return PlannedRuleAgentsMutation(RuleAgentsMutationType.NO_CHANGE, agentsText)
        }
        if (exact.size > 1) {
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.PRESERVE_MANUAL,
                agentsText,
                "AGENTS 中存在多份同一受管入口，普通同步拒绝猜测删改。",
            )
        }

        // 完整标准条目不存在但 ref 路径仍存在时，说明用户可能只改写了展示文本；
        // 先保留该人工入口，不让后续的标题/概要前缀修复又追加一条相同 ref。
        if (agentsText.contains(desired.referencePath)) {
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.PRESERVE_MANUAL,
                agentsText,
                "AGENTS 中仍存在同一 ref 的人工入口，普通同步不重复追加。",
            )
        }

        val referenceLine = "- [${desired.referencePath}](${desired.referencePath})\n"
        val entryPrefix = desired.markdown.removeSuffix(referenceLine)
        // Windows 编辑器可能在用户删除 ref 时把整份 AGENTS 改为 CRLF；匹配时同时接受两种换行，
        // 但修复内容继续沿用命中现场的换行风格，避免一次 ref 修复改动无关字节。
        val prefixMatches = listOf(
            entryPrefix to desired.markdown,
            entryPrefix.replace("\n", "\r\n") to desired.markdown.replace("\n", "\r\n"),
        ).distinctBy { it.first }.flatMap { (prefix, replacement) ->
            exactOffsets(agentsText, prefix).map { offset -> Triple(offset, prefix, replacement) }
        }
        if (entryPrefix != desired.markdown && prefixMatches.size == 1) {
            val (offset, matchedPrefix, replacement) = prefixMatches.single()
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.REPLACE,
                agentsText.replaceRange(offset, offset + matchedPrefix.length, replacement),
                "检测到已订阅的 AGENTS Rule 引用行缺失，本次同步将原位补齐。",
            )
        }

        // 旧版本或人工排版可能保留了同一标题与概要，却改变了标题层级，并把 REQUIRED 提示和 ref
        // 一并删掉。manifest 的逻辑 Hash 已证明当前订阅身份未变化时，可以用“相邻且唯一”的标题/概要
        // 定位该受管入口；修复仅追加中央要求的缺失后缀，保留现场标题层级，避免覆盖无关排版选择。
        val managedCoreMatches = incompleteManagedCoreMatches(agentsText, desired)
        if (managedCoreMatches.size == 1) {
            val match = managedCoreMatches.single()
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.REPLACE,
                agentsText.replaceRange(
                    match.offset,
                    match.offset + match.matchedCore.length,
                    match.matchedCore + match.missingSuffix,
                ),
                "检测到已订阅的 AGENTS Rule 仅剩标题和简介，本次同步将原位补齐读取提示与 ref。",
            )
        }

        val lineBreak = if ("\r\n" in agentsText) "\r\n" else "\n"
        val separator = when {
            agentsText.isEmpty() -> ""
            agentsText.endsWith(lineBreak + lineBreak) -> ""
            agentsText.endsWith(lineBreak) -> lineBreak
            else -> lineBreak + lineBreak
        }
        val discovery = discover(agentsText, desired)
        if (discovery != RuleAgentsEntryDiscovery.MISSING) {
            // manifest 已证明订阅身份且 ref 在前置分支中确认完全不存在，但标题/概要现场无法安全原位
            // 替换。生成“保留人工内容 + 文件尾追加”的确定性目标，让 UI 要求逐卡授权后再执行；
            // 独立变化类型会阻止执行器把它误当作普通黄色修复。
            return PlannedRuleAgentsMutation(
                RuleAgentsMutationType.APPEND_AFTER_MANUAL,
                agentsText + separator + desired.markdown.replace("\n", lineBreak),
                "AGENTS 中存在已被人工改写的疑似入口且 ref 已缺失；确认后将保留现有内容，并在文件末尾追加完整中央入口。",
            )
        }
        return PlannedRuleAgentsMutation(
            RuleAgentsMutationType.APPEND,
            agentsText + separator + desired.markdown.replace("\n", lineBreak),
            "检测到已订阅的 AGENTS Rule 引用整体缺失，本次同步将重新补齐。",
        )
    }

    /**
     * 查找只剩标题与概要的唯一受管入口，并计算应该追加的中央后缀。
     *
     * 仅枚举产品支持的一至三级标题，且要求标题和概要连续、命中位于完整行边界；这样不会因为文件中
     * 分散出现同名词和相同概要而误接管人工内容。调用方只会在 manifest Hash 与中央入口一致时使用
     * 该结果，因此这里允许标题层级与中央不同，但不会模糊匹配标题或概要文本。
     *
     * @param agentsText 当前完整 `AGENTS.md` 文本，可使用 LF 或 CRLF，文件末尾可没有换行。
     * @param desired 当前订阅 Revision 生成的标准入口，概要必须非空才具备足够的定位证据。
     * @return 所有满足边界约束的候选；调用方只在唯一命中时执行修复。
     */
    private fun incompleteManagedCoreMatches(
        agentsText: String,
        desired: EncodedRuleAgentsEntry,
    ): List<IncompleteManagedCoreMatch> {
        if (desired.summary.isEmpty()) return emptyList()
        val desiredCore = "${desired.headingLevel.markdownPrefix} ${desired.title}\n\n${desired.summary}"
        check(desired.markdown.startsWith(desiredCore)) { "AGENTS 标准入口结构与标题概要定位协议不一致" }
        val suffix = desired.markdown.removePrefix(desiredCore)

        return RuleRoutingHeadingLevel.entries.flatMap { headingLevel ->
            val lfCore = "${headingLevel.markdownPrefix} ${desired.title}\n\n${desired.summary}"
            listOf(lfCore to suffix, lfCore.replace("\n", "\r\n") to suffix.replace("\n", "\r\n"))
                .distinctBy { it.first }
                .flatMap { (candidate, candidateSuffix) ->
                    exactOffsets(agentsText, candidate)
                        .filter { offset -> isCompleteLineRange(agentsText, offset, candidate.length) }
                        .map { offset -> IncompleteManagedCoreMatch(offset, candidate, candidateSuffix) }
                }
        }
    }

    /** 标题必须从新行开始，概要必须在行尾或文件尾结束，防止匹配更长的人工段落。 */
    private fun isCompleteLineRange(text: String, offset: Int, length: Int): Boolean {
        val startsAtLineBoundary = offset == 0 || text[offset - 1] == '\n'
        val end = offset + length
        val endsAtLineBoundary = end == text.length || text[end] == '\r' || text[end] == '\n'
        return startsAtLineBoundary && endsAtLineBoundary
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

/** 只剩标题与概要的受管入口候选，以及按现场换行风格生成的缺失后缀。 */
private data class IncompleteManagedCoreMatch(
    val offset: Int,
    val matchedCore: String,
    val missingSuffix: String,
)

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

/** AGENTS 辅助入口的保守变化类型；追加、替换和删除类型会产生新文件字节。 */
enum class RuleAgentsMutationType {
    NO_CHANGE,
    APPEND,
    /** 无法安全定位人工片段时保留全部现场，并在用户逐卡授权后于文件末尾追加标准入口。 */
    APPEND_AFTER_MANUAL,
    REPLACE,
    /** 删除 manifest 能够精确证明的唯一历史入口。 */
    REMOVE,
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
