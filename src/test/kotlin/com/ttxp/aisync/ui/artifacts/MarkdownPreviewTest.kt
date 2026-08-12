package com.ttxp.aisync.ui.artifacts

import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Markdown 预览适配层保留源码边界，并确实使用 GFM 解析表格。 */
class MarkdownPreviewTest {
    /**
     * 场景：桌面应用和安装包都固定使用 JRE 17，但第三方新版本可能改用 Java 21 发布。
     * 预期：测试 JVM 能定义预览器的运行期入口类；若依赖再次升级为 class version 65，本测试会在
     * 打包前直接抛出 UnsupportedClassVersionError，而不是等用户点击“Markdown 预览”才崩溃。
     */
    @Test
    fun `renderer bytecode loads on the java 17 application runtime`() {
        val runtimeEntry = Class.forName(
            "com.mikepenz.markdown.model.MarkdownStateKt",
            false,
            javaClass.classLoader,
        )

        assertEquals("com.mikepenz.markdown.model.MarkdownStateKt", runtimeEntry.name)
    }

    /**
     * 场景：Windows CRLF Skill 文档包含成对 YAML frontmatter、标题及表格。
     * 预期：仅预览输入把 frontmatter 转成 yaml 围栏，正文结构不丢失，编辑器原字符串保持不变。
     */
    @Test
    fun `prepares skill frontmatter without changing source text`() {
        val source = "---\r\nname: demo\r\ndescription: preview\r\n---\r\n\r\n# Demo\r\n\r\n| A | B |\r\n|---|---|\r\n| 1 | 2 |"

        val preview = prepareMarkdownPreviewSource(source)

        assertEquals(
            "```yaml\nname: demo\ndescription: preview\n```\n\n# Demo\n\n| A | B |\n|---|---|\n| 1 | 2 |",
            preview,
        )
        assertTrue(source.contains("\r\n"), "预览转换不得回写或规范化编辑器中的 CRLF 源码")
    }

    /**
     * 场景：首行 frontmatter 没有结束边界，或分隔线只出现在普通正文中。
     * 预期：适配层不猜测缺损语义，完整内容原样交给 GFM 解析器。
     */
    @Test
    fun `keeps incomplete or non leading frontmatter unchanged`() {
        val incomplete = "---\nname: unfinished\n# title"
        val ordinaryRule = "intro\n---\noutro"

        assertEquals(incomplete, prepareMarkdownPreviewSource(incomplete))
        assertEquals(ordinaryRule, prepareMarkdownPreviewSource(ordinaryRule))
    }

    /**
     * 场景：预览正文包含 GFM 表头、分隔行、转义竖线和正文行。
     * 预期：第三方使用的 GFM AST 产生 TABLE 节点，而不是退化为三个普通段落。
     */
    @Test
    fun `third party gfm parser recognizes markdown table`() {
        val markdown = """
            | Name | Expression | Result |
            | :--- | :---: | ---: |
            | alpha | a\|b | pass |
            | beta | `x|y` | pending |
        """.trimIndent()
        val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(markdown)

        assertTrue(root.containsType(GFMElementTypes.TABLE), "GFM 表格必须形成结构化 TABLE 节点")
        assertFalse(root.children.isEmpty(), "非空 Markdown 必须生成可供 Compose 渲染的 AST")
    }
}

/** 深度遍历 JetBrains Markdown AST；测试只验证节点类型，不依赖渲染器内部布局实现。 */
private fun ASTNode.containsType(type: org.intellij.markdown.IElementType): Boolean =
    this.type == type || children.any { child -> child.containsType(type) }
