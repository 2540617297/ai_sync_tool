package com.ttxp.aisync.ui.theme

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.ttxp.aisync.domain.AppColorPreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * 验证应用主题预设对 Material 品牌色槽的完整覆盖。
 *
 * 这些测试只检查纯颜色映射，不启动桌面窗口；目标是阻止后续新增预设时只设置 primary，导致按钮、
 * FilterChip、Checkbox、下拉菜单或弹框重新回落到 Material 默认紫色。
 */
class AiSyncThemeTest {
    /**
     * 场景：逐一构建设置页提供的全部主题。
     * 预期：六种主题拥有互不相同的主色，表面染色与主色一致，且所有容器色均覆盖框架默认值。
     */
    @Test
    fun `all presets provide distinct complete material brand colors`() {
        val defaultScheme = lightColorScheme()
        val schemes = AppColorPreset.entries.associateWith(::aiSyncLightColorScheme)

        assertEquals(6, schemes.size)
        assertEquals(6, schemes.values.map { scheme -> scheme.primary }.distinct().size)
        schemes.forEach { (preset, scheme) ->
            assertEquals(Color.White, scheme.onPrimary, "$preset 的主按钮文字必须保持可读")
            assertEquals(scheme.primary, scheme.surfaceTint, "$preset 的 Surface 染色必须跟随主色")
            assertNotEquals(
                defaultScheme.secondaryContainer,
                scheme.secondaryContainer,
                "$preset 未覆盖 secondaryContainer，会让选中控件回落为默认紫色",
            )
            assertNotEquals(
                defaultScheme.tertiaryContainer,
                scheme.tertiaryContainer,
                "$preset 未覆盖 tertiaryContainer，会让次级强调内容回落为默认紫色",
            )
            assertEquals(
                Color(0xFFF7F8FA),
                scheme.surfaceContainer,
                "$preset 的下拉菜单背景必须使用统一中性色",
            )
            assertEquals(
                Color(0xFFF3F4F6),
                scheme.surfaceContainerHigh,
                "$preset 的默认弹框背景必须使用统一中性色",
            )
            assertNotEquals(
                defaultScheme.surfaceContainer,
                scheme.surfaceContainer,
                "$preset 未覆盖 surfaceContainer，会让下拉菜单保留默认浅紫色",
            )
            assertNotEquals(
                defaultScheme.surfaceContainerHigh,
                scheme.surfaceContainerHigh,
                "$preset 未覆盖 surfaceContainerHigh，会让弹框保留默认浅紫色",
            )
        }
    }

    /**
     * 场景：选择紫色以外的任意主题。
     * 预期：主色、次色及其容器均不等于 Material 默认方案对应色，避免局部残留默认紫色。
     */
    @Test
    fun `non purple presets do not reuse material default purple roles`() {
        val defaultScheme = lightColorScheme()

        AppColorPreset.entries
            .filterNot { preset -> preset == AppColorPreset.PURPLE }
            .forEach { preset ->
                val scheme = aiSyncLightColorScheme(preset)
                assertNotEquals(defaultScheme.primary, scheme.primary, "$preset 的 primary 仍是默认紫色")
                assertNotEquals(defaultScheme.secondary, scheme.secondary, "$preset 的 secondary 仍是默认紫灰")
                assertNotEquals(
                    defaultScheme.secondaryContainer,
                    scheme.secondaryContainer,
                    "$preset 的选中容器仍是默认紫色",
                )
            }
    }
}
