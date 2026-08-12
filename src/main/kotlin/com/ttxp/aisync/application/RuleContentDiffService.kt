package com.ttxp.aisync.application

import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.RuleContentDiff
import com.ttxp.aisync.domain.RuleContentDiffLine
import com.ttxp.aisync.domain.RuleContentDiffLineType
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 为 Rule 同步计划生成有界、只读的 UTF-8 逐行 Diff。
 *
 * 本服务不读取文件、不写项目，也不参与是否允许执行的安全决策。调用方传入已经用于规划的当前正文和
 * 期望正文；服务通过字符数、行数和 LCS 矩阵三重上限约束内存，超过限制时返回可展示的原因，而不是
 * 让 Diff 失败拖垮整个同步计划。
 *
 * @param contextLines 每个变更块前后保留的上下文行数，必须非负。
 * @param maxPreviewLines 最多返回给界面的 Diff 行数，分隔行也计入，必须大于零。
 * @param maxTextCharacters 单侧允许解码的最大字符数，避免超长单行占用过多内存。
 * @param maxInputLines 单侧允许进入 LCS 的最大行数。
 * @param maxMatrixCells LCS 动态规划矩阵最大单元数；算法空间复杂度为 O(left * right)。
 */
class RuleContentDiffService(
    private val contextLines: Int = 2,
    private val maxPreviewLines: Int = 24,
    private val maxTextCharacters: Int = 200_000,
    private val maxInputLines: Int = 600,
    private val maxMatrixCells: Int = 250_000,
) {
    init {
        require(contextLines >= 0) { "Diff 上下文行数不能为负数" }
        require(maxPreviewLines > 0) { "Diff 预览行数必须大于零" }
        require(maxTextCharacters > 0 && maxInputLines > 0 && maxMatrixCells > 0) { "Diff 安全上限必须大于零" }
    }

    /**
     * 比较当前正文与期望正文。
     *
     * @param before 当前项目中的正文；null 表示文件或受管区块不存在。
     * @param after 本次计划期望的正文；null 表示计划删除该文件或受管区块。
     * @return 变化类型、增删统计和有限上下文。非法 UTF-8 或超限内容通过 unavailableReason 返回。
     * @throws IllegalArgumentException 仅构造参数非法时由 init 抛出；正文问题不会抛出。
     */
    fun compare(before: ByteArray?, after: ByteArray?): RuleContentDiff {
        val changeType = changeType(before, after)
        if (changeType == RuleContentChangeType.NO_CHANGE) {
            return RuleContentDiff(changeType, 0, 0, emptyList(), truncated = false)
        }

        val beforeText = decode(before)
        val afterText = decode(after)
        val decodeProblem = beforeText.error ?: afterText.error
        if (decodeProblem != null) {
            return unavailable(changeType, decodeProblem)
        }
        val beforeLines = splitLines(beforeText.text.orEmpty())
        val afterLines = splitLines(afterText.text.orEmpty())
        if (beforeLines.size > maxInputLines || afterLines.size > maxInputLines) {
            return unavailable(changeType, "内容行数超过安全预览上限（每侧最多 $maxInputLines 行）")
        }
        val matrixCells = (beforeLines.size.toLong() + 1L) * (afterLines.size.toLong() + 1L)
        if (matrixCells > maxMatrixCells) {
            return unavailable(changeType, "内容差异矩阵超过安全预览上限，请通过外部 Diff 查看完整正文")
        }

        val allLines = buildLineDiff(beforeLines, afterLines)
        val addedLineCount = allLines.count { it.type == RuleContentDiffLineType.ADDED }
        val removedLineCount = allLines.count { it.type == RuleContentDiffLineType.REMOVED }
        val preview = if (changeType == RuleContentChangeType.UPDATE && addedLineCount == 0 && removedLineCount == 0) {
            // 字节 Hash 不同但规范化后的逻辑行完全一致，通常意味着 CRLF/LF 或文件末尾换行变化。
            // 显式给出结构化提示，避免界面出现“更新正文 +0/-0”却没有任何可解释内容。
            PreviewSelection(
                listOf(
                    RuleContentDiffLine(
                        RuleContentDiffLineType.SEPARATOR,
                        null,
                        null,
                        "仅换行符或文件末尾换行发生变化",
                    ),
                ),
                truncated = false,
            )
        } else {
            selectContext(allLines)
        }
        return RuleContentDiff(
            changeType = changeType,
            addedLineCount = addedLineCount,
            removedLineCount = removedLineCount,
            lines = preview.lines,
            truncated = preview.truncated,
        )
    }

    /** 根据 null 表示的“存在性”和字节相等性确定变化方向；换行差异仍属于 UPDATE。 */
    private fun changeType(before: ByteArray?, after: ByteArray?): RuleContentChangeType = when {
        before == null && after == null -> RuleContentChangeType.NO_CHANGE
        before == null -> RuleContentChangeType.CREATE
        after == null -> RuleContentChangeType.DELETE
        before.contentEquals(after) -> RuleContentChangeType.NO_CHANGE
        else -> RuleContentChangeType.UPDATE
    }

    /** 严格解码 UTF-8；替换字符会掩盖真实差异，因此遇到非法序列时明确关闭预览。 */
    private fun decode(bytes: ByteArray?): DecodedText {
        if (bytes == null) return DecodedText("")
        return runCatching {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
            if (text.length > maxTextCharacters) {
                DecodedText(error = "内容字符数超过安全预览上限（每侧最多 $maxTextCharacters 字符）")
            } else {
                DecodedText(text)
            }
        }.getOrElse { DecodedText(error = "内容不是有效 UTF-8，无法生成逐行预览") }
    }

    /** 统一换行后拆分逻辑行；文件末尾的结构性换行不额外制造一个空行。 */
    private fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        return if (normalized.endsWith('\n')) lines.dropLast(1) else lines
    }

    /**
     * 使用最长公共子序列生成稳定逐行结果。
     *
     * 矩阵规模已经由调用方检查；相同行为优先消费左侧删除行，使同一输入重复规划时顺序完全一致。
     */
    private fun buildLineDiff(before: List<String>, after: List<String>): List<RuleContentDiffLine> {
        val lcs = Array(before.size + 1) { IntArray(after.size + 1) }
        for (beforeIndex in before.indices.reversed()) {
            for (afterIndex in after.indices.reversed()) {
                lcs[beforeIndex][afterIndex] = if (before[beforeIndex] == after[afterIndex]) {
                    lcs[beforeIndex + 1][afterIndex + 1] + 1
                } else {
                    maxOf(lcs[beforeIndex + 1][afterIndex], lcs[beforeIndex][afterIndex + 1])
                }
            }
        }

        val result = mutableListOf<RuleContentDiffLine>()
        var beforeIndex = 0
        var afterIndex = 0
        while (beforeIndex < before.size || afterIndex < after.size) {
            when {
                beforeIndex < before.size && afterIndex < after.size && before[beforeIndex] == after[afterIndex] -> {
                    result += RuleContentDiffLine(
                        RuleContentDiffLineType.CONTEXT,
                        beforeIndex + 1,
                        afterIndex + 1,
                        before[beforeIndex],
                    )
                    beforeIndex++
                    afterIndex++
                }
                afterIndex >= after.size ||
                    (beforeIndex < before.size && lcs[beforeIndex + 1][afterIndex] >= lcs[beforeIndex][afterIndex + 1]) -> {
                    result += RuleContentDiffLine(
                        RuleContentDiffLineType.REMOVED,
                        beforeIndex + 1,
                        null,
                        before[beforeIndex],
                    )
                    beforeIndex++
                }
                else -> {
                    result += RuleContentDiffLine(
                        RuleContentDiffLineType.ADDED,
                        null,
                        afterIndex + 1,
                        after[afterIndex],
                    )
                    afterIndex++
                }
            }
        }
        return result
    }

    /**
     * 只保留变化行及其邻近上下文，并在不连续片段之间插入分隔行。
     * 先计算完整候选再统一截断，保证 [RuleContentDiff.truncated] 能准确提示界面还有内容未展示。
     */
    private fun selectContext(lines: List<RuleContentDiffLine>): PreviewSelection {
        val changedIndexes = lines.indices.filter { lines[it].type != RuleContentDiffLineType.CONTEXT }
        if (changedIndexes.isEmpty()) return PreviewSelection(emptyList(), truncated = false)
        val included = sortedSetOf<Int>()
        changedIndexes.forEach { index ->
            val start = maxOf(0, index - contextLines)
            val end = minOf(lines.lastIndex, index + contextLines)
            for (candidate in start..end) included += candidate
        }
        val contextual = buildList {
            var previous: Int? = null
            included.forEach { index ->
                if (previous != null && index > previous!! + 1) {
                    add(RuleContentDiffLine(RuleContentDiffLineType.SEPARATOR, null, null, "…"))
                }
                add(lines[index])
                previous = index
            }
        }
        return PreviewSelection(
            lines = contextual.take(maxPreviewLines),
            truncated = contextual.size > maxPreviewLines || included.size < lines.size,
        )
    }

    /** 创建不含正文的降级结果，避免异常内容通过错误消息进入日志或界面。 */
    private fun unavailable(changeType: RuleContentChangeType, reason: String): RuleContentDiff = RuleContentDiff(
        changeType = changeType,
        addedLineCount = null,
        removedLineCount = null,
        lines = emptyList(),
        truncated = false,
        unavailableReason = reason,
    )

    /** 严格 UTF-8 解码的内部结果；text 与 error 至多一个有业务值。 */
    private data class DecodedText(val text: String? = null, val error: String? = null)

    /** 上下文裁剪结果；truncated 同时表示上下文折叠或硬行数截断。 */
    private data class PreviewSelection(val lines: List<RuleContentDiffLine>, val truncated: Boolean)
}
