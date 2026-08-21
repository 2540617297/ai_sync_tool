package com.ttxp.aisync.ui.artifacts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit

/**
 * 按 Compose 实际等宽字体测量左右 Diff 共用的水平正文宽度。
 *
 * 调用方应传入左右两侧所有可能显示的正文。返回值取真实排版宽度最大值，使共享 [androidx.compose.foundation.ScrollState]
 * 的每个行级视口都报告相同滚动范围；这既避免短行把范围重置为零，也避免按字符数保守估算造成
 * 滚动尾部出现大段空白。测量结果只影响布局，不修改正文。
 *
 * @param texts 左右两侧最终显示的正文；允许空集合和空字符串。
 * @param fontSize 与真实 Diff 正文完全一致的字体大小。
 * @return 最长正文的实际宽度；空内容返回零宽度，调用方可另加水平内边距。
 */
@Composable
internal fun rememberLinkedDiffTextWidth(texts: List<String>, fontSize: TextUnit): Dp {
    val textMeasurer = rememberTextMeasurer(cacheSize = texts.size.coerceIn(16, 1_024))
    val textStyle = remember(fontSize) {
        TextStyle(fontFamily = FontFamily.Monospace, fontSize = fontSize)
    }
    val maximumWidthPixels = remember(texts, textStyle, textMeasurer) {
        texts.maxOfOrNull { text ->
            textMeasurer.measure(
                text = AnnotatedString(text),
                style = textStyle,
                overflow = TextOverflow.Clip,
                softWrap = false,
                maxLines = 1,
            ).size.width
        } ?: 0
    }
    return with(LocalDensity.current) { maximumWidthPixels.toDp() }
}
