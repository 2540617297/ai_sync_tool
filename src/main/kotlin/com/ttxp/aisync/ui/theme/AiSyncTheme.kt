package com.ttxp.aisync.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.domain.AppColorPreset
import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.TextScalePolicy

/**
 * AI Sync Tool 的标准文字尺寸令牌。
 *
 * 新增或重构页面应从以下七个层级选择，不再随意增加 7sp、8sp、19sp、21sp 等一次性数值：
 * - [micro]：Hash 前缀、紧凑表格辅助信息，仅在空间确实受限时使用；
 * - [caption]：标签、时间、次要状态；
 * - [body]：表格和普通正文；
 * - [bodyEmphasis]：需要轻度强调的正文；
 * - [sectionTitle]：卡片和区域标题；
 * - [pageTitle]：页面标题；
 * - [display]：少量需要强强调的展示文本。
 *
 * 全局文字设置通过 [AiSyncTheme] 调整 `fontScale`，这些令牌和遗留 `sp` 都会同步缩放。
 */
object AppTextSize {
    val micro = 10.sp
    val caption = 11.sp
    val body = 12.sp
    val bodyEmphasis = 14.sp
    val sectionTitle = 16.sp
    val pageTitle = 24.sp
    val display = 32.sp
}

/**
 * 应用统一主题入口。
 *
 * 主题保留系统 Density 与无障碍 fontScale，并把用户选择的文字档位乘到系统比例上。主色预设只改变
 * Material 品牌色；错误、成功、警告仍由各业务组件的稳定语义色表达。
 *
 * @param settings 当前持久化设置；外观字段变化后重新组合即可即时生效。
 * @param content 整个应用窗口内容。
 */
@Composable
fun AiSyncTheme(
    settings: ApplicationSettings,
    content: @Composable () -> Unit,
) {
    val currentDensity = LocalDensity.current
    val colorScheme = aiSyncLightColorScheme(settings.colorPreset)
    val typography = Typography(
        bodySmall = TextStyle(fontSize = AppTextSize.caption),
        bodyMedium = TextStyle(fontSize = AppTextSize.body),
        bodyLarge = TextStyle(fontSize = AppTextSize.bodyEmphasis),
        labelSmall = TextStyle(fontSize = AppTextSize.micro, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = AppTextSize.caption, fontWeight = FontWeight.Medium),
        labelLarge = TextStyle(fontSize = AppTextSize.body, fontWeight = FontWeight.Medium),
        titleSmall = TextStyle(fontSize = AppTextSize.bodyEmphasis, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = AppTextSize.sectionTitle, fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
        headlineSmall = TextStyle(fontSize = AppTextSize.pageTitle, fontWeight = FontWeight.Bold),
        headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
        displaySmall = TextStyle(fontSize = AppTextSize.display, fontWeight = FontWeight.Bold),
    )

    CompositionLocalProvider(
        LocalDensity provides Density(
            density = currentDensity.density,
            fontScale = currentDensity.fontScale * TextScalePolicy.effectiveScale(settings.textScalePercent),
        ),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}

/**
 * 构建完整的浅色 Material 配色。
 *
 * Material3 的 [lightColorScheme] 对未传入的色槽会使用框架默认紫色。按钮、FilterChip、Checkbox、
 * 导航选中态分别读取 primary、secondaryContainer、surfaceTint 等不同色槽；因此不能只设置 primary，
 * 否则用户选择蓝色或青色后，部分控件仍会显示紫色。这里为每个预设统一提供主色、容器色、次色和
 * 第三强调色，并固定中性表面与错误语义色。
 *
 * 此函数保持为无 Compose 状态的纯映射，便于单元测试验证每个预设没有遗漏默认紫色色槽。
 *
 * @param preset 用户选择的稳定颜色枚举。
 * @return 可直接传给 [MaterialTheme] 的完整浅色方案。
 */
internal fun aiSyncLightColorScheme(preset: AppColorPreset): ColorScheme {
    val palette = when (preset) {
        AppColorPreset.PURPLE -> AppPalette(
            primary = Color(0xFF6750A4),
            primaryContainer = Color(0xFFF1ECF8),
            onPrimaryContainer = Color(0xFF35245F),
            secondary = Color(0xFF7C5AA6),
            secondaryContainer = Color(0xFFEDE5F4),
            onSecondaryContainer = Color(0xFF382C48),
            tertiary = Color(0xFF8A4F70),
            tertiaryContainer = Color(0xFFF8E7F0),
            onTertiaryContainer = Color(0xFF55213C),
        )
        AppColorPreset.BLUE -> AppPalette(
            primary = Color(0xFF2563EB),
            primaryContainer = Color(0xFFE8F1FF),
            onPrimaryContainer = Color(0xFF123A7A),
            secondary = Color(0xFF3B6FB6),
            secondaryContainer = Color(0xFFDCE9FA),
            onSecondaryContainer = Color(0xFF173A66),
            tertiary = Color(0xFF006A83),
            tertiaryContainer = Color(0xFFD0F3FC),
            onTertiaryContainer = Color(0xFF004E61),
        )
        AppColorPreset.TEAL -> AppPalette(
            primary = Color(0xFF0F766E),
            primaryContainer = Color(0xFFE2F4F1),
            onPrimaryContainer = Color(0xFF0B4A45),
            secondary = Color(0xFF3B746F),
            secondaryContainer = Color(0xFFD7ECE8),
            onSecondaryContainer = Color(0xFF153E3A),
            tertiary = Color(0xFF526F42),
            tertiaryContainer = Color(0xFFE1F1D5),
            onTertiaryContainer = Color(0xFF2D4A20),
        )
        AppColorPreset.GREEN -> AppPalette(
            primary = Color(0xFF2E7D32),
            primaryContainer = Color(0xFFE5F4E7),
            onPrimaryContainer = Color(0xFF174B1C),
            secondary = Color(0xFF527A55),
            secondaryContainer = Color(0xFFDDEEDD),
            onSecondaryContainer = Color(0xFF254727),
            tertiary = Color(0xFF4D6F2F),
            tertiaryContainer = Color(0xFFE2F0D4),
            onTertiaryContainer = Color(0xFF2B4A16),
        )
        AppColorPreset.ORANGE -> AppPalette(
            primary = Color(0xFFB45309),
            primaryContainer = Color(0xFFFFEBD9),
            onPrimaryContainer = Color(0xFF6B2F00),
            secondary = Color(0xFF9A6030),
            secondaryContainer = Color(0xFFFFE4CC),
            onSecondaryContainer = Color(0xFF5B3517),
            tertiary = Color(0xFF856400),
            tertiaryContainer = Color(0xFFFFEEAE),
            onTertiaryContainer = Color(0xFF523D00),
        )
        AppColorPreset.ROSE -> AppPalette(
            primary = Color(0xFFBE185D),
            primaryContainer = Color(0xFFFCE7F3),
            onPrimaryContainer = Color(0xFF831843),
            secondary = Color(0xFFA43F68),
            secondaryContainer = Color(0xFFF9DDE8),
            onSecondaryContainer = Color(0xFF66233F),
            tertiary = Color(0xFF8B4A3B),
            tertiaryContainer = Color(0xFFFFE2D9),
            onTertiaryContainer = Color(0xFF5D2A20),
        )
    }
    return lightColorScheme(
        primary = palette.primary,
        onPrimary = Color.White,
        primaryContainer = palette.primaryContainer,
        onPrimaryContainer = palette.onPrimaryContainer,
        inversePrimary = palette.primaryContainer,
        secondary = palette.secondary,
        onSecondary = Color.White,
        secondaryContainer = palette.secondaryContainer,
        onSecondaryContainer = palette.onSecondaryContainer,
        tertiary = palette.tertiary,
        onTertiary = Color.White,
        tertiaryContainer = palette.tertiaryContainer,
        onTertiaryContainer = palette.onTertiaryContainer,
        background = Color(0xFFF7F8FA),
        onBackground = Color(0xFF1B1B1F),
        surface = Color.White,
        onSurface = Color(0xFF1B1B1F),
        /*
         * Material3 的 DropdownMenu、AlertDialog 等浮层不会只读取 surface，而会分别读取
         * surfaceContainer、surfaceContainerHigh 等新增色槽。若不显式覆盖，这些色槽会保留
         * 框架默认的浅紫色，即使用户已经切换成蓝、绿等主题。这里统一为无色相的灰白阶，
         * 让下拉项、二级弹框和普通卡片共享一致的中性背景。
         */
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFE5E7EB),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFAFBFC),
        surfaceContainer = Color(0xFFF7F8FA),
        surfaceContainerHigh = Color(0xFFF3F4F6),
        surfaceContainerHighest = Color(0xFFEFF1F4),
        surfaceVariant = Color(0xFFF1F3F6),
        onSurfaceVariant = Color(0xFF475569),
        surfaceTint = palette.primary,
        inverseSurface = Color(0xFF303034),
        inverseOnSurface = Color(0xFFF4F4F7),
        error = Color(0xFFB91C1C),
        onError = Color.White,
        errorContainer = Color(0xFFFEE2E2),
        onErrorContainer = Color(0xFF7F1D1D),
        outline = Color(0xFF94A3B8),
        outlineVariant = Color(0xFFE2E8F0),
        scrim = Color.Black,
    )
}

/**
 * 单个主题预设的品牌色槽。
 *
 * 只保存会随用户选择变化的九个颜色；背景、正文、边框及错误色在所有预设中保持一致，避免切换
 * 主题时改变信息层级或成功/失败等业务含义。
 */
private data class AppPalette(
    val primary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
)
