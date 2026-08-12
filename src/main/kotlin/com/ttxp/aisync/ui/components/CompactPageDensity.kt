package com.ttxp.aisync.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * 数据密集型工作页面统一使用的视觉缩放比例。
 *
 * 指南、项目、制品库和同步中心需要同时容纳横向流程、树、表格、详情栏或操作按钮，因此相对于
 * 设置等低密度页面缩小一个密度档。该比例只改变页面内部 dp/sp 到物理像素的换算，不改变窗口尺寸，
 * 也不通过图形缩放裁切内容。
 */
internal const val CompactWorkPageScale = 0.90f

/**
 * 为数据密集型工作页面提供统一的紧凑 Compose 密度。
 *
 * 实现只缩小 [Density.density]，保留系统无障碍字号对应的 [Density.fontScale]。由于 Compose 的
 * dp 和 sp 都依赖像素密度换算，固定宽高、间距、字号以及 Material 控件最小尺寸会按同一比例
 * 缩小；同时父布局的像素约束保持不变，因此页面能够展示更多内容，而不会像 `graphicsLayer`
 * 缩放那样留下未利用空间。
 *
 * @param content 需要应用紧凑密度的页面内容；调用方应仅包裹指南、项目、制品库和同步中心，避免
 * 影响侧栏、设置以及系统级弹窗的既有可读性。
 */
@Composable
internal fun CompactWorkPage(content: @Composable () -> Unit) {
    CompactDensity(scale = CompactWorkPageScale, content = content)
}

/**
 * 在当前 Compose 密度基础上继续应用局部比例缩放。
 *
 * 该能力用于已经处于紧凑工作页中的高密度局部区域，例如制品库 Skill 三栏和其中的行级操作
 * 按钮。比例会与外层密度相乘，因此调用方必须使用接近 1 的正数，并避免无意的多层嵌套。
 * 系统字体缩放值仍原样保留，用户设置的大字体比例不会被覆盖。
 *
 * @param scale 相对于当前局部密度的正数比例；`0.90f` 表示再缩小一个视觉档位。
 * @param content 需要局部缩放的 Compose 内容。
 * @throws IllegalArgumentException 当 [scale] 小于等于 0 时抛出，防止生成无效布局密度。
 */
@Composable
internal fun CompactDensity(
    scale: Float,
    content: @Composable () -> Unit,
) {
    require(scale > 0f) { "紧凑界面缩放比例必须大于 0。" }
    val currentDensity = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(
            density = currentDensity.density * scale,
            fontScale = currentDensity.fontScale,
        ),
        content = content,
    )
}
