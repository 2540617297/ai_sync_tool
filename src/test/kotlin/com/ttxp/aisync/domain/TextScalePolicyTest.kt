package com.ttxp.aisync.domain

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证连续文字百分比的安全范围和实际倍率。
 *
 * 新界面的 100% 以调整前滑块 105% 为视觉基准；滑杆仍必须保留整数百分比和明确上下限，
 * 防止任意浮点缩放造成配置漂移或紧凑表格不可用。
 */
class TextScalePolicyTest {
    /**
     * 场景：计算滑杆最小值、标准值、任意中间值和最大值的 Compose 倍率。
     * 预期：100% 严格等于调整前滑块 105% 的 1.1025 倍率，其它值按相同比例连续变化。
     */
    @Test
    fun `effective scale uses old 105 percent as the new 100 percent baseline`() {
        assertEquals(0.882f, TextScalePolicy.effectiveScale(80), absoluteTolerance = 0.0001f)
        assertEquals(1.1025f, TextScalePolicy.effectiveScale(100), absoluteTolerance = 0.0001f)
        assertEquals(1.289925f, TextScalePolicy.effectiveScale(117), absoluteTolerance = 0.0001f)
        assertEquals(1.323f, TextScalePolicy.effectiveScale(120), absoluteTolerance = 0.0001f)
    }

    /**
     * 场景：用户升级前停留在截图所示的 105%，设置文件尚无新基准版本标记。
     * 预期：迁移后显示为 100%，且新旧实际倍率都保持 1.1025，不发生视觉跳变。
     */
    @Test
    fun `previous 105 percent migrates to new 100 percent without resizing text`() {
        assertEquals(100, TextScalePolicy.migratePreviousSliderPercent(105))
        assertEquals(
            1.05f * 1.05f,
            TextScalePolicy.effectiveScale(
                TextScalePolicy.migratePreviousSliderPercent(105),
            ),
            absoluteTolerance = 0.0001f,
        )
    }

    /**
     * 场景：校验滑杆边界内外的整数百分比。
     * 预期：80% 和 120% 可用，越界值必须被仓储或设置服务拒绝。
     */
    @Test
    fun `supported range is inclusive and rejects unsafe values`() {
        assertEquals(true, TextScalePolicy.isSupported(80))
        assertEquals(true, TextScalePolicy.isSupported(120))
        assertEquals(false, TextScalePolicy.isSupported(79))
        assertEquals(false, TextScalePolicy.isSupported(121))
    }

    /**
     * 场景：滑块使用围绕标准值对称的 80%–120% 范围。
     * 预期：100% 到上下限的距离都为 20，直接使用百分比即可位于轨道正中央。
     */
    @Test
    fun `slider range keeps 100 percent at the physical center`() {
        assertEquals(
            TextScalePolicy.DEFAULT_PERCENT - TextScalePolicy.MIN_PERCENT,
            TextScalePolicy.MAX_PERCENT - TextScalePolicy.DEFAULT_PERCENT,
        )
    }
}
