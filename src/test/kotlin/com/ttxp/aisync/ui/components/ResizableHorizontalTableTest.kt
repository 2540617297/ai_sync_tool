package com.ttxp.aisync.ui.components

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证可调整表格的纯列宽策略。
 *
 * 测试不启动 Compose 窗口，也不访问文件系统、数据库或项目配置；它只覆盖宽视口补齐、窄视口
 * 横向溢出和拖动最小宽度三条布局约束，使项目、MCP、Rule 三张表复用相同且稳定的行为。
 */
class ResizableHorizontalTableTest {
    /**
     * 场景：两列偏好总宽为 300dp，视口提供 600dp。
     * 预期：多余空间按 1:2 的既有比例补齐，两列总宽严格等于视口，常见宽窗口不留下空白。
     */
    @Test
    fun `fills wide viewport while preserving preferred proportions`() {
        val widths = resolveResizableTableColumnWidths(
            preferredWidths = listOf(100.dp, 200.dp),
            minimumWidths = listOf(60.dp, 80.dp),
            availableWidth = 600.dp,
        )

        assertEquals(200f, widths[0].value, absoluteTolerance = 0.001f)
        assertEquals(400f, widths[1].value, absoluteTolerance = 0.001f)
        assertEquals(600f, widths.sumOf { it.value.toDouble() }.toFloat(), absoluteTolerance = 0.001f)
    }

    /**
     * 场景：各列最小宽度总和超过窄视口。
     * 预期：不压缩或隐藏任何列，最终总宽继续大于视口，由 UI 的共享横向滚动条承载溢出部分。
     */
    @Test
    fun `keeps readable widths when columns overflow viewport`() {
        val widths = resolveResizableTableColumnWidths(
            preferredWidths = listOf(70.dp, 90.dp, 110.dp),
            minimumWidths = listOf(80.dp, 100.dp, 120.dp),
            availableWidth = 220.dp,
        )

        assertEquals(listOf(80.dp, 100.dp, 120.dp), widths)
        assertTrue(widths.sumOf { it.value.toDouble() } > 220.0)
    }

    /**
     * 场景：用户先向右扩大第一列，再大幅向左拖动同一边界。
     * 预期：扩大值被记住；缩小时严格停在该列 80dp 最小宽度，不能把列拖到不可恢复的零宽。
     */
    @Test
    fun `dragging updates preference and respects column minimum`() {
        val state = ResizableTableColumnState.create(
            initialWidths = listOf(120.dp, 100.dp),
            minimumWidths = listOf(80.dp, 70.dp),
        )

        state.resizeColumn(columnIndex = 0, horizontalDelta = 40.dp)
        assertEquals(160.dp, state.resolvedWidths(availableWidth = 0.dp)[0])

        state.resizeColumn(columnIndex = 0, horizontalDelta = (-500).dp)
        assertEquals(80.dp, state.resolvedWidths(availableWidth = 0.dp)[0])
    }
}
