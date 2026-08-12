package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证统一 Rule 到三端目标文件的确定性渲染与字段保留。 */
class RuleTargetFormatRendererTest {
    private val renderer = RuleTargetFormatRenderer()

    /**
     * 场景：Cursor Rule 同格式写回，并转换为 Codex 与 Claude。
     * 预期：Cursor 保留未知字段和 alwaysApply；Codex 仅保留正文；Claude 把 globs 近似映射为 paths。
     */
    @Test
    fun `renders cursor rule for all target tools`() {
        val source = RuleDocument(
            name = "kotlin-style",
            tool = ToolType.CURSOR,
            sourcePath = Path.of(".cursor/rules/kotlin-style.mdc"),
            commonBody = "# Kotlin\nUse explicit APIs.\n\n",
            overlay = RuleToolOverlay.Cursor(
                description = "Kotlin: style",
                globs = listOf("**/*.kt"),
                alwaysApply = false,
                unknownFrontmatter = mapOf("priority" to "high"),
            ),
        )

        val cursor = renderer.render(source, ToolType.CURSOR)
        val cursorAgain = renderer.render(source, ToolType.CURSOR)
        val codexText = renderer.render(source, ToolType.CODEX).bytes.toString(Charsets.UTF_8)
        val claudeText = renderer.render(source, ToolType.CLAUDE).bytes.toString(Charsets.UTF_8)
        val cursorText = cursor.bytes.toString(Charsets.UTF_8)

        assertContentEquals(cursor.bytes, cursorAgain.bytes)
        assertEquals(cursor.contentHash, cursorAgain.contentHash)
        assertTrue(cursorText.contains("alwaysApply: false"))
        assertTrue(cursorText.contains("priority: \"high\""))
        assertEquals("# Kotlin\nUse explicit APIs.\n", codexText)
        assertTrue(claudeText.contains("paths:"))
        assertTrue(claudeText.contains("\"**/*.kt\""))
        assertFalse(claudeText.contains("alwaysApply"))
    }
}
