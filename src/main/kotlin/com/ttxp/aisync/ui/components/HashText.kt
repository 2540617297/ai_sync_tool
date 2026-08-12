package com.ttxp.aisync.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * 高对比度、适合浅色背景的 Hash 文本颜色调色板（10 色循环）。
 *
 * ## 设计意图（与 README 一致）
 * 相同完整 SHA-256 在项目副本、中央 Revision、同步计划、Diff 标题中应显示为**同一种文字颜色**，
 * 方便人眼快速扫出“这两份内容一样”。颜色只是视觉辅助：
 * - **不**表示版本新旧、优先级或安全状态；
 * - **不**参与业务相等判断——真实比较永远用完整 64 位十六进制 Hash 字符串。
 *
 * 调色板故意避开过淡的颜色，确保在应用默认浅色背景上仍可读。
 */
private val HashDisplayColors = listOf(
    Color(0xFF1D4ED8), // 蓝
    Color(0xFF7E22CE), // 紫
    Color(0xFF0F766E), // 青
    Color(0xFFB45309), // 橙褐
    Color(0xFFBE185D), // 玫红
    Color(0xFF4338CA), // 靛
    Color(0xFF047857), // 绿
    Color(0xFFB91C1C), // 红
    Color(0xFF0369A1), // 天蓝
    Color(0xFF6D28D9), // 紫罗兰
)

/**
 * 计算 SHA-256 的稳定调色板下标。
 *
 * @param hash 完整 Hash；比较前转为小写，使大小写不同的同一十六进制值获得相同颜色。
 * @param paletteSize 正整数调色板大小。
 * @return `[0, paletteSize)` 中的稳定下标；颜色碰撞只影响视觉提示，不影响内容判断。
 */
internal fun sha256ColorIndex(hash: String, paletteSize: Int = HashDisplayColors.size): Int {
    require(hash.isNotBlank()) { "SHA-256 不能为空。" }
    require(paletteSize > 0) { "Hash 调色板不能为空。" }
    val normalized = hash.lowercase(Locale.ROOT)
    var accumulator = 0L
    normalized.forEach { character ->
        // 使用受控正数取模避免 Int 溢出和 abs(Int.MIN_VALUE)，保证不同 JVM 上结果一致。
        accumulator = (accumulator * 131L + character.code) % 2_147_483_647L
    }
    return (accumulator % paletteSize).toInt()
}

/** 返回完整 Hash 对应的稳定展示色。 */
internal fun sha256DisplayColor(hash: String): Color = HashDisplayColors[sha256ColorIndex(hash)]

/**
 * 仅用文字颜色标识一个截断显示的 SHA-256，是全应用统一复用的最小 UI 组件之一。
 *
 * ### 给 Compose 新手的说明
 * `@Composable` 标记表示这是一个可以被其它 Composable（如 [Text] 所在的各个界面）直接调用、
 * 用来描述一小块 UI 的函数；它本身不持有任何可变状态，每次调用都根据传入的参数纯函数式地
 * 计算出应该显示的文字和颜色，因此可以在项目页、制品库页、同步中心页等多处放心复用。
 *
 * @param hash 用于相等判断和颜色映射的完整 SHA-256，不可为空。
 * @param visibleCharacters 界面显示的 Hash 字符数，最少 1，最多为完整长度。
 * @param prefix 默认显示 `SHA-256`，可由调用方替换但不会参与颜色计算。
 * @param modifier 调用方布局修饰符。
 * @param fontSize 文本字号。
 * @param fontWeight 文本字重。
 */
@Composable
internal fun HashText(
    hash: String,
    visibleCharacters: Int = 12,
    prefix: String = "SHA-256",
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Normal,
) {
    require(visibleCharacters > 0) { "Hash 显示长度必须大于 0。" }
    Text(
        text = "$prefix ${hash.take(visibleCharacters)}",
        modifier = modifier,
        color = sha256DisplayColor(hash),
        fontFamily = FontFamily.Monospace,
        fontSize = fontSize,
        fontWeight = fontWeight,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
