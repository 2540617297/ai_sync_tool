package com.ttxp.aisync.ui.artifacts

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 验证制品库 Skill 三栏拖动策略。
 *
 * 测试只覆盖归一化宽度计算，不启动 Compose 窗口；这样可以稳定验证拖动方向、最小宽度与总宽度
 * 守恒，而鼠标指针和实际竖线由桌面界面人工回归。
 */
class SkillPanelResizePolicyTest {
    /**
     * 场景：用户把左分隔线向右拖动容器宽度的 5%。
     * 预期：左侧归集栏扩大、中间项目副本栏等量缩小，右侧中央库保持不变。
     */
    @Test
    fun `dragging first divider right grows groups panel`() {
        val resized = resizeSkillPanels(
            current = SkillPanelFractions.Default,
            divider = SkillPanelDivider.GROUPS_OCCURRENCES,
            horizontalDeltaFraction = 0.05f,
        )

        assertFractionEquals(0.32f, resized.groups)
        assertFractionEquals(0.38f, resized.occurrences)
        assertFractionEquals(0.30f, resized.central)
        assertNormalized(resized)
    }

    /**
     * 场景：用户把右分隔线向右拖动容器宽度的 6%。
     * 预期：中间项目副本栏扩大、右侧中央库等量缩小，左侧归集栏保持不变。
     */
    @Test
    fun `dragging second divider right grows occurrence panel`() {
        val resized = resizeSkillPanels(
            current = SkillPanelFractions.Default,
            divider = SkillPanelDivider.OCCURRENCES_CENTRAL,
            horizontalDeltaFraction = 0.06f,
        )

        assertFractionEquals(0.27f, resized.groups)
        assertFractionEquals(0.49f, resized.occurrences)
        assertFractionEquals(0.24f, resized.central)
        assertNormalized(resized)
    }

    /**
     * 场景：用户把两条分隔线拖到远超容器范围的位置。
     * 预期：外侧面板均被限制在 18% 以上，中间面板保持 28% 以上，所有权重仍可安全传给 Compose。
     */
    @Test
    fun `extreme drags preserve minimum panel widths`() {
        val groupsMinimized = resizeSkillPanels(
            current = SkillPanelFractions.Default,
            divider = SkillPanelDivider.GROUPS_OCCURRENCES,
            horizontalDeltaFraction = -10f,
        )
        val centralMinimized = resizeSkillPanels(
            current = groupsMinimized,
            divider = SkillPanelDivider.OCCURRENCES_CENTRAL,
            horizontalDeltaFraction = 10f,
        )

        assertTrue(centralMinimized.groups >= 0.18f)
        assertTrue(centralMinimized.occurrences >= 0.28f)
        assertTrue(centralMinimized.central >= 0.18f)
        assertNormalized(centralMinimized)
    }

    /**
     * 断言两个归一化占比在浮点误差范围内相等。
     *
     * @param expected 预期占比。
     * @param actual 实际占比。
     */
    private fun assertFractionEquals(expected: Float, actual: Float) {
        assertTrue(abs(expected - actual) < 0.0001f, "预期 $expected，实际 $actual")
    }

    /**
     * 断言三栏占比之和仍为 1，避免 Compose `weight` 因拖动累计误差产生可见宽度漂移。
     *
     * @param fractions 待检查的三栏占比。
     */
    private fun assertNormalized(fractions: SkillPanelFractions) {
        assertFractionEquals(1f, fractions.groups + fractions.occurrences + fractions.central)
    }
}
