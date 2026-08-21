package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.SkillVariantLineDiff
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证统一文本差异到 IDEA 风格左右双栏的行对齐转换。 */
class SideBySideDiffAlignmentTest {
    /** 连续两个左侧旧行和一个右侧新行应配成两行，后续共同上下文必须恢复同一视觉行。 */
    @Test
    fun `pairs replacement blocks and realigns following context`() {
        val rows = alignSideBySideLines(
            listOf(
                SkillVariantLineDiff(SkillVariantLineChangeType.CONTEXT, 1, 1, "before"),
                SkillVariantLineDiff(SkillVariantLineChangeType.LEFT_ONLY, 2, null, "old-a"),
                SkillVariantLineDiff(SkillVariantLineChangeType.LEFT_ONLY, 3, null, "old-b"),
                SkillVariantLineDiff(SkillVariantLineChangeType.RIGHT_ONLY, null, 2, "new-a"),
                SkillVariantLineDiff(SkillVariantLineChangeType.CONTEXT, 4, 3, "after"),
            ),
        )

        assertEquals(4, rows.size)
        assertEquals("old-a", rows[1].leftText)
        assertEquals("new-a", rows[1].rightText)
        assertTrue(rows[1].leftChanged)
        assertTrue(rows[1].rightChanged)
        assertEquals("old-b", rows[2].leftText)
        assertEquals(null, rows[2].rightText)
        assertTrue(rows[2].leftChanged)
        assertFalse(rows[2].rightChanged)
        assertEquals("after", rows[3].leftText)
        assertEquals("after", rows[3].rightText)
    }

    /**
     * 制品库按左到右比较时左侧独有行是删除、右侧独有行是新增；同步窗口按项目右侧应用中央左侧，
     * 两侧语义必须反转，防止共享 UI 后把同步新增显示成红色删除。
     */
    @Test
    fun `reverses add and remove semantics for central to project preview`() {
        assertEquals(
            SkillDiffLineAction.REMOVE,
            resolveSkillDiffLineAction(
                changed = true,
                isLeft = true,
                applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
            ),
        )
        assertEquals(
            SkillDiffLineAction.ADD,
            resolveSkillDiffLineAction(
                changed = true,
                isLeft = false,
                applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
            ),
        )
        assertEquals(
            SkillDiffLineAction.ADD,
            resolveSkillDiffLineAction(
                changed = true,
                isLeft = true,
                applyDirection = SkillDiffApplyDirection.RIGHT_TO_LEFT,
            ),
        )
        assertEquals(
            SkillDiffLineAction.REMOVE,
            resolveSkillDiffLineAction(
                changed = true,
                isLeft = false,
                applyDirection = SkillDiffApplyDirection.RIGHT_TO_LEFT,
            ),
        )
        assertEquals(
            SkillDiffLineAction.UNCHANGED,
            resolveSkillDiffLineAction(
                changed = false,
                isLeft = true,
                applyDirection = SkillDiffApplyDirection.RIGHT_TO_LEFT,
            ),
        )
    }

    /**
     * 联动滚动的宽度测量必须同时包含左右正文与变化前缀；否则较长的一侧可能超过共同滚动范围，
     * 或左右使用不同 maxValue 后无法保持相同列位置。
     */
    @Test
    fun `collects both rendered sides for linked horizontal measurement`() {
        val rows = listOf(
            SideBySideDiffRow(
                leftLineNumber = 1,
                leftText = "central-long-line",
                leftChanged = true,
                rightLineNumber = 1,
                rightText = "project-line",
                rightChanged = true,
            ),
        )

        assertEquals(
            listOf("+ central-long-line", "− project-line"),
            skillDiffHorizontalTexts(rows, SkillDiffApplyDirection.RIGHT_TO_LEFT),
        )
    }
}
