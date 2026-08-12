package com.ttxp.aisync.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证 Rule/MCP 共用右侧详情栏的拖拽方向与宽度边界。
 *
 * 测试只调用无副作用的比例函数，不组合桌面窗口，也不访问中央制品或用户设置。
 */
class ResizableRightDetailPaneTest {
    /**
     * 场景：用户把详情左边缘向右拖动整个容器宽度的 5%。
     * 预期：右侧详情比例减少 5%，左侧主列表获得对应空间。
     */
    @Test
    fun `dragging divider right narrows detail pane`() {
        assertEquals(
            0.34f,
            resizeRightDetailFraction(
                currentFraction = DEFAULT_RIGHT_DETAIL_FRACTION,
                horizontalDeltaFraction = 0.05f,
            ),
            absoluteTolerance = 0.0001f,
        )
    }

    /**
     * 场景：用户把分隔线向左拖动 8%。
     * 预期：详情栏扩大 8%，方向与鼠标移动保持直觉一致。
     */
    @Test
    fun `dragging divider left expands detail pane`() {
        assertEquals(
            0.47f,
            resizeRightDetailFraction(
                currentFraction = DEFAULT_RIGHT_DETAIL_FRACTION,
                horizontalDeltaFraction = -0.08f,
            ),
            absoluteTolerance = 0.0001f,
        )
    }

    /**
     * 场景：用户持续向两侧拖动，输入远超页面可用范围。
     * 预期：详情栏分别停在最小、最大比例，任何一侧都不会变成零宽或覆盖另一侧。
     */
    @Test
    fun `extreme dragging is clamped to readable bounds`() {
        assertEquals(
            MIN_RIGHT_DETAIL_FRACTION,
            resizeRightDetailFraction(DEFAULT_RIGHT_DETAIL_FRACTION, 10f),
        )
        assertEquals(
            MAX_RIGHT_DETAIL_FRACTION,
            resizeRightDetailFraction(DEFAULT_RIGHT_DETAIL_FRACTION, -10f),
        )
    }
}
