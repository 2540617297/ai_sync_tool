package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.domain.RuleContentDiffLine
import com.ttxp.aisync.domain.RuleContentDiffLineType
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证 Rule 二级 Diff 为左右联动滚动准备完整且准确的正文测量输入。 */
class RuleSideBySideDiffPresentationTest {
    /**
     * 删除、增加和上下文正文都必须参与共同宽度测量；横跨两栏的折叠提示不属于列对照内容，应排除。
     */
    @Test
    fun `collects visible rule text from both sides for linked scrolling`() {
        val lines = listOf(
            line(RuleContentDiffLineType.REMOVED, "project-only-long-line"),
            line(RuleContentDiffLineType.ADDED, "expected-only-line"),
            line(RuleContentDiffLineType.CONTEXT, "shared-context"),
            line(RuleContentDiffLineType.SEPARATOR, "…省略 20 行…"),
        )

        assertEquals(
            listOf("project-only-long-line", "expected-only-line", "shared-context", "shared-context"),
            ruleDiffHorizontalTexts(lines),
        )
    }

    /** 构造只验证展示分类所需的 Rule Diff 行，不参与文件读取或 Hash 计算。 */
    private fun line(type: RuleContentDiffLineType, text: String): RuleContentDiffLine = RuleContentDiffLine(
        type = type,
        beforeLineNumber = null,
        afterLineNumber = null,
        text = text,
    )
}
