package com.ttxp.aisync.application

import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Rule 跨工具转换不会静默吞掉作用域或传播本地专用规则。 */
class RuleCompatibilityServiceTest {
    private val service = RuleCompatibilityService()

    /** Cursor globs 与未知 frontmatter 转为 Codex 时必须同时产生作用域和保留字段警告。 */
    @Test
    fun `warns when cursor scope cannot map exactly to codex`() {
        val source = RuleDocument(
            name = "kotlin",
            tool = ToolType.CURSOR,
            sourcePath = Path.of(".cursor/rules/kotlin.mdc"),
            commonBody = "# Kotlin",
            overlay = RuleToolOverlay.Cursor("Kotlin", listOf("**/*.kt"), false, mapOf("future" to "strict")),
        )

        val assessment = service.assess(source, ToolType.CODEX)

        assertTrue(assessment.allowed)
        assertTrue(assessment.warnings.any { it.contains("globs") })
        assertTrue(assessment.warnings.any { it.contains("未知") })
    }

    /** CLAUDE.local.md 跨工具同步必须直接阻断，而不是只给普通提醒。 */
    @Test
    fun `blocks claude local rule conversion`() {
        val source = RuleDocument(
            name = "CLAUDE.local",
            tool = ToolType.CLAUDE,
            sourcePath = Path.of("CLAUDE.local.md"),
            commonBody = "# Private",
            overlay = RuleToolOverlay.Claude(localOnly = true, paths = emptyList(), unknownFrontmatter = emptyMap()),
        )

        val assessment = service.assess(source, ToolType.CURSOR)

        assertFalse(assessment.allowed)
        assertTrue(assessment.warnings.single().contains("禁止"))
    }
}
