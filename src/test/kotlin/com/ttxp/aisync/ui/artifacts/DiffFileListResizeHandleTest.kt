package com.ttxp.aisync.ui.artifacts

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 验证 Skill Diff 文件导航栏的拖动方向、上下限与非法边界保护。 */
class DiffFileListResizeHandleTest {
    /** 向左拖动应缩小列表、向右拖动应扩大列表，且中间值不应被额外取整。 */
    @Test
    fun `resizes file list in drag direction`() {
        assertEquals(190.dp, resizeDiffFileListWidth(230.dp, (-40).dp))
        assertEquals(310.dp, resizeDiffFileListWidth(230.dp, 80.dp))
    }

    /** 过量拖动必须停在公共最小和最大宽度，确保文件导航与双栏正文均保留可用空间。 */
    @Test
    fun `clamps file list to shared bounds`() {
        assertEquals(MinimumDiffFileListWidth, resizeDiffFileListWidth(230.dp, (-1_000).dp))
        assertEquals(MaximumDiffFileListWidth, resizeDiffFileListWidth(230.dp, 1_000.dp))
    }

    /** 调用方若传入反转的自定义边界应立即失败，不能由 coerceIn 产生含糊的运行期行为。 */
    @Test
    fun `rejects reversed custom bounds`() {
        assertFailsWith<IllegalArgumentException> {
            resizeDiffFileListWidth(
                currentWidth = 200.dp,
                horizontalDelta = 10.dp,
                minimumWidth = 300.dp,
                maximumWidth = 100.dp,
            )
        }
    }
}
