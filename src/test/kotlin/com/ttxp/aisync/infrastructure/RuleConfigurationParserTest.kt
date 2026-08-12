package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证 Cursor/Claude Rule frontmatter 与 Codex 目录作用域能够进入统一 Overlay。 */
class RuleConfigurationParserTest {
    private val parser = RuleConfigurationParser()

    /**
     * 场景：Cursor MDC 包含块数组 globs、alwaysApply 和未来未知字段。
     * 预期：已知元数据强类型化、未知字段保留，公共正文不再包含 frontmatter。
     */
    @Test
    fun `parses cursor mdc overlay and preserves unknown metadata`() {
        val file = Files.createTempFile("cursor-rule", ".mdc")
        try {
            Files.writeString(
                file,
                """
                ---
                description: Kotlin services
                globs:
                  - "**/*.kt"
                  - "**/*.kts"
                alwaysApply: false
                futureMode: strict
                ---
                # Kotlin Rule
                Run tests.
                """.trimIndent(),
            )

            val result = parser.parse(ToolType.CURSOR, file)
            val overlay = result.document.overlay as RuleToolOverlay.Cursor

            assertEquals("Kotlin services", overlay.description)
            assertEquals(listOf("**/*.kt", "**/*.kts"), overlay.globs)
            assertEquals(false, overlay.alwaysApply)
            assertEquals("strict", overlay.unknownFrontmatter["futureMode"])
            assertTrue(result.document.commonBody.startsWith("# Kotlin Rule"))
            assertTrue(result.warnings.isEmpty())
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * 场景：Claude 本地规则带 paths。
     * 预期：标记 localOnly 并返回禁止共享的可读警告。
     */
    @Test
    fun `marks claude local rule as local only`() {
        val directory = Files.createTempDirectory("claude-local-rule")
        val file = directory.resolve("CLAUDE.local.md")
        try {
            Files.writeString(file, "---\npaths: [\"src/**\"]\n---\n# Local")

            val result = parser.parse(ToolType.CLAUDE, file)
            val overlay = result.document.overlay as RuleToolOverlay.Claude

            assertTrue(overlay.localOnly)
            assertEquals(listOf("src/**"), overlay.paths)
            assertTrue(result.warnings.single().contains("默认禁止同步"))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /** frontmatter 缺少结束分隔符时必须失败，防止把元数据误当正文进行转换。 */
    @Test
    fun `rejects unterminated rule frontmatter`() {
        val file = Files.createTempFile("broken-rule", ".mdc")
        try {
            Files.writeString(file, "---\ndescription: broken\n# body")
            assertFailsWith<IllegalArgumentException> { parser.parse(ToolType.CURSOR, file) }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
