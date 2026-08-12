package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.LazyMarkdownSuccess
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.NoOpImageTransformerImpl
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.rememberMarkdownState
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.flavours.gfm.GFMElementTypes.HEADER
import org.intellij.markdown.flavours.gfm.GFMElementTypes.ROW
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.TABLE_SEPARATOR

/**
 * 中央 Skill 编辑器使用的安全 Markdown 只读预览。
 *
 * Markdown 的解析、GFM 表格和 Compose 排版交给 multiplatform-markdown-renderer；应用只保留
 * 两项边界适配：Skill YAML frontmatter 转成预览专用代码围栏，以及禁用链接和图片的外部访问。
 * 传入的 [markdown] 永远是保存正文的只读快照，预览转换结果不会返回编辑器、参与 Hash 或写盘。
 *
 * @param markdown 当前源码编辑框中的完整 Markdown，可为空；内容只进入内存解析状态。
 * @param modifier 预览容器布局修饰符，调用方通常提供剩余高度权重。
 */
@Composable
internal fun MarkdownPreview(markdown: String, modifier: Modifier = Modifier) {
    val previewSource = prepareMarkdownPreviewSource(markdown)
    val markdownState = rememberMarkdownState(
        content = previewSource,
        // 编辑器切换文件或修改源码后继续显示上一帧，直到后台解析出新 AST，避免内容区闪空。
        retainState = true,
    )
    val colorScheme = MaterialTheme.colorScheme
    val bodyStyle = TextStyle(
        color = colorScheme.onSurface,
        fontSize = 13.sp,
        lineHeight = 20.sp,
    )
    val codeStyle = TextStyle(
        color = colorScheme.onSurface,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 17.sp,
    )
    val previewTypography = markdownTypography(
        // 默认主题面向文章阅读，标题在编辑对话框内过大；这里使用接近 IDE 文档窗的紧凑层级。
        h1 = bodyStyle.copy(fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold),
        h2 = bodyStyle.copy(fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold),
        h3 = bodyStyle.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
        h4 = bodyStyle.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
        h5 = bodyStyle.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        h6 = bodyStyle.copy(fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
        text = bodyStyle,
        paragraph = bodyStyle,
        ordered = bodyStyle,
        bullet = bodyStyle,
        list = bodyStyle,
        code = codeStyle,
        inlineCode = codeStyle.copy(fontSize = 12.sp, lineHeight = 18.sp),
        quote = bodyStyle.copy(color = colorScheme.onSurfaceVariant, fontStyle = FontStyle.Italic),
        textLink = TextLinkStyles(
            style = bodyStyle.copy(
                color = colorScheme.primary,
                fontWeight = FontWeight.Medium,
                textDecoration = TextDecoration.Underline,
            ).toSpanStyle(),
        ),
        table = codeStyle.copy(fontFamily = FontFamily.Default, fontSize = 12.sp, lineHeight = 17.sp),
    )
    val previewComponents = markdownComponents(
        // 只替换呈现层：代码块和表格仍消费第三方解析器生成的 AST，避免自维护 Markdown 语法。
        codeFence = { model ->
            MarkdownCodeFence(model.content, model.node, model.typography.code) { code, language, style ->
                CentralMarkdownCodePanel(code = code, language = language, style = style)
            }
        },
        codeBlock = { model ->
            MarkdownCodeBlock(model.content, model.node, model.typography.code) { code, language, style ->
                CentralMarkdownCodePanel(code = code, language = language, style = style)
            }
        },
        table = { model ->
            CentralMarkdownTable(
                content = model.content,
                node = model.node,
                style = model.typography.table,
            )
        },
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
    ) {
        if (markdown.isEmpty()) {
            PreviewMessage("Markdown 正文为空")
        } else {
            SelectionContainer {
                CompositionLocalProvider(LocalUriHandler provides DisabledMarkdownUriHandler) {
                    Markdown(
                        markdownState = markdownState,
                        modifier = Modifier.fillMaxSize(),
                        typography = previewTypography,
                        colors = markdownColor(
                            text = colorScheme.onSurface,
                            codeBackground = colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            inlineCodeBackground = colorScheme.surfaceVariant.copy(alpha = 0.75f),
                            dividerColor = colorScheme.outlineVariant,
                            tableBackground = colorScheme.surfaceVariant.copy(alpha = 0.18f),
                        ),
                        padding = markdownPadding(
                            block = 3.dp,
                            list = 2.dp,
                            listItemTop = 2.dp,
                            listItemBottom = 2.dp,
                            listIndent = 16.dp,
                            codeBlock = PaddingValues(0.dp),
                            blockQuote = PaddingValues(horizontal = 10.dp),
                            blockQuoteText = PaddingValues(vertical = 3.dp),
                            // 0.39.x 明确要求绝对左右值，避免 RTL 环境下引用条和文本交换位置。
                            blockQuoteBar = PaddingValues.Absolute(
                                left = 3.dp,
                                top = 2.dp,
                                right = 6.dp,
                                bottom = 2.dp,
                            ),
                        ),
                        dimens = markdownDimens(
                            dividerThickness = 1.dp,
                            codeBackgroundCornerSize = 6.dp,
                            blockQuoteThickness = 3.dp,
                            tableCellWidth = MARKDOWN_TABLE_CELL_WIDTH,
                            tableCellPadding = 0.dp,
                            tableCornerSize = 6.dp,
                        ),
                        components = previewComponents,
                        // 默认 NoOp 转换器不会解析本地文件或下载远程图片；只保留 Markdown 文本结构。
                        imageTransformer = NoOpImageTransformerImpl(),
                        loading = {
                            Box(modifier = it.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        },
                        success = { state, components, successModifier ->
                            // 顶层节点虚拟化能避免较长的 SKILL.md 一次组合全部段落和表格。
                            LazyMarkdownSuccess(
                                state = state,
                                components = components,
                                modifier = successModifier,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                            )
                        },
                        error = { PreviewMessage("Markdown 预览失败，请切换回源码查看") },
                    )
                }
            }
        }
    }
}

/**
 * 绘制适合中央 Skill 编辑器的代码区域。
 *
 * YAML frontmatter 常包含较长的 description，若按普通代码禁止换行会迫使用户横向滚动，因此
 * [language] 为 `yaml` 时启用软换行；其他代码仍保留等宽排版和水平滚动，避免换行改变示例结构。
 * 该组件仅展示 [code]，不会执行、复制或写回任何内容。
 *
 * @param code 第三方解析器提取的代码正文，可为空。
 * @param language 围栏声明的语言，可为空；只用于标签和换行策略。
 * @param style 当前 Markdown 主题提供的代码文本样式。
 */
@Composable
private fun CentralMarkdownCodePanel(code: String, language: String?, style: TextStyle) {
    val normalizedLanguage = language?.trim()?.lowercase().orEmpty()
    val isFrontmatter = normalizedLanguage == MARKDOWN_FRONTMATTER_LANGUAGE
    val label = if (isFrontmatter) MARKDOWN_FRONTMATTER_LABEL else normalizedLanguage.uppercase()
    val textModifier = if (isFrontmatter) {
        Modifier.fillMaxWidth()
    } else {
        Modifier.horizontalScroll(rememberScrollState())
    }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 9.dp)) {
            if (label.isNotBlank()) {
                Text(
                    text = label,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 5.dp),
                )
            }
            Text(
                text = code.trimEnd('\n', '\r'),
                modifier = textModifier,
                style = style,
                softWrap = isFrontmatter,
            )
        }
    }
}

/**
 * 把 GFM 表格绘制成有明确单元格边界的紧凑数据表。
 *
 * 第三方默认表格主要依赖背景色分区，在桌面编辑器浅色主题下边界不明显；这里根据解析后的
 * [ASTNode] 识别表头和数据行，增加表头底色、完整网格及斑马纹。列较多时整表横向滚动，单元格
 * 宽度保持稳定，避免挤压到无法阅读。解析失败或没有表头时回退显示原始片段，不猜测列结构。
 *
 * @param content 完整的预览 Markdown，节点偏移量以此字符串为基准。
 * @param node 当前 GFM 表格根节点。
 * @param style 表格正文文本样式。
 */
@Composable
private fun CentralMarkdownTable(content: String, node: ASTNode, style: TextStyle) {
    val headerNode = node.findChildOfType(HEADER)
    val columnCount = headerNode?.children?.count { it.type == CELL } ?: 0
    if (headerNode == null || columnCount == 0) {
        Text(
            text = content.substring(node.startOffset, node.endOffset),
            style = style,
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        )
        return
    }

    val rows = node.children.filter { child -> child.type == HEADER || child.type == ROW }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Column(modifier = Modifier.requiredWidth(MARKDOWN_TABLE_CELL_WIDTH * columnCount)) {
                rows.forEachIndexed { rowIndex, rowNode ->
                    CentralMarkdownTableRow(
                        content = content,
                        node = rowNode,
                        columnCount = columnCount,
                        style = style,
                        isHeader = rowNode.type == HEADER,
                        striped = rowIndex > 0 && rowIndex % 2 == 0,
                    )
                }
            }
        }
    }
}

/**
 * 绘制一行已解析的 Markdown 表格。
 *
 * @param content 完整 Markdown，交给第三方行内文本组件解析链接、强调等语法。
 * @param node 表头或数据行 AST 节点。
 * @param columnCount 表头确定的列数；不足的行用空单元格补齐，保证网格纵向对齐。
 * @param style 单元格基础样式。
 * @param isHeader 是否为表头；表头采用强调字重和主题色背景。
 * @param striped 是否使用斑马纹背景，帮助横向追踪较宽表格。
 */
@Composable
private fun CentralMarkdownTableRow(
    content: String,
    node: ASTNode,
    columnCount: Int,
    style: TextStyle,
    isHeader: Boolean,
    striped: Boolean,
) {
    val cells = node.children.filter { child -> child.type == CELL && child.type != TABLE_SEPARATOR }
    val backgroundColor = when {
        isHeader -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        striped -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f)
        else -> MaterialTheme.colorScheme.surface
    }
    val cellBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)

    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(backgroundColor)) {
        repeat(columnCount) { columnIndex ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .border(0.5.dp, cellBorderColor)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val cell = cells.getOrNull(columnIndex)
                if (cell != null) {
                    MarkdownTableBasicText(
                        content = content,
                        cell = cell,
                        style = if (isHeader) style.copy(fontWeight = FontWeight.SemiBold) else style,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 统一空正文和解析失败提示，使异步渲染异常不会遮住返回源码模式的入口。 */
@Composable
private fun PreviewMessage(message: String) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 生成只供预览解析器消费的 Markdown。
 *
 * Skill 文件开头的 `---` 是 YAML frontmatter，而 GFM 会把它当水平线；这里仅在存在成对边界时
 * 把元数据包成 `yaml` 代码围栏。正文顺序和空行继续保留，原始 [markdown] 不会被修改。未闭合
 * 或不在首行的 `---` 按普通 Markdown 交给第三方解析器，避免猜测文档含义。
 *
 * @param markdown 编辑器中的原始完整文本，允许 CRLF、CR、LF 或空字符串。
 * @return 第三方渲染器的内存输入；没有合法 frontmatter 时原样返回。
 */
internal fun prepareMarkdownPreviewSource(markdown: String): String {
    val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    if (lines.firstOrNull()?.trim() != MARKDOWN_FRONTMATTER_BOUNDARY) return markdown

    val closingIndex = (1 until lines.size).firstOrNull { index ->
        lines[index].trim() == MARKDOWN_FRONTMATTER_BOUNDARY
    } ?: return markdown
    val frontmatter = lines.subList(1, closingIndex).joinToString("\n")
    val body = lines.drop(closingIndex + 1).joinToString("\n")

    return buildString {
        append("```yaml\n")
        append(frontmatter)
        append("\n```")
        if (body.isNotEmpty()) {
            append('\n')
            append(body)
        }
    }
}

/**
 * Markdown 链接的进程内终点。
 *
 * 第三方渲染器通过 [LocalUriHandler] 打开链接；预览属于中央制品检查界面，点击任何协议都必须
 * 没有副作用，因此这里刻意不调用桌面浏览器、文件管理器或自定义 URI 处理器。
 */
private object DisabledMarkdownUriHandler : UriHandler {
    override fun openUri(uri: String) = Unit
}

private const val MARKDOWN_FRONTMATTER_BOUNDARY = "---"
private const val MARKDOWN_FRONTMATTER_LANGUAGE = "yaml"
private const val MARKDOWN_FRONTMATTER_LABEL = "YAML 元数据"
private val MARKDOWN_TABLE_CELL_WIDTH = 140.dp
