package com.ttxp.aisync.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import com.ttxp.aisync.domain.RuleToolOverlay.Cursor

/**
 * 验证 Cursor 四种官方应用模式与 MDC frontmatter 字段组合之间的领域约束。
 *
 * 测试不依赖 Compose，确保服务层和未来其它入口即使绕过当前编辑弹窗，也能复用相同的规范化语义。
 */
class CursorRuleApplicationModeTest {
    /** 始终应用只写 alwaysApply=true，不能残留 description 或 globs。 */
    @Test
    fun `always mode discards conditional fields`() {
        val settings = CursorRuleApplicationMode.ALWAYS.createSettings(
            fileName = "team-rule.mdc",
            description = "Should be ignored",
            globs = listOf("**/*.kt"),
        )

        assertEquals(true, settings.alwaysApply)
        assertNull(settings.description)
        assertEquals(emptyList(), settings.globs)
    }

    /** 指定文件模式只保留去重后的非空 globs，并拒绝空作用域。 */
    @Test
    fun `specific files mode requires and normalizes globs`() {
        val settings = CursorRuleApplicationMode.SPECIFIC_FILES.createSettings(
            fileName = "team-rule.mdc",
            description = "Should be ignored",
            globs = listOf(" **/*.kt ", "", "**/*.kt", "src/**"),
        )

        assertEquals(false, settings.alwaysApply)
        assertNull(settings.description)
        assertEquals(listOf("**/*.kt", "src/**"), settings.globs)
        assertFailsWith<IllegalArgumentException> {
            CursorRuleApplicationMode.SPECIFIC_FILES.createSettings("team-rule.mdc", "", emptyList())
        }
    }

    /** 智能模式只保留非空 description；手动模式则不携带任何自动触发字段。 */
    @Test
    fun `intelligent and manual modes use distinct trigger metadata`() {
        val intelligent = CursorRuleApplicationMode.INTELLIGENT.createSettings(
            fileName = "team-rule.mdc",
            description = "  Review Kotlin service changes  ",
            globs = listOf("**/*.kt"),
        )
        val manual = CursorRuleApplicationMode.MANUAL.createSettings(
            fileName = "team-rule.mdc",
            description = "Should be ignored",
            globs = listOf("**/*.kt"),
        )

        assertEquals("Review Kotlin service changes", intelligent.description)
        assertEquals(emptyList(), intelligent.globs)
        assertEquals(CursorRuleApplicationMode.INTELLIGENT, intelligent.applicationMode)
        assertNull(manual.description)
        assertEquals(emptyList(), manual.globs)
        assertEquals(CursorRuleApplicationMode.MANUAL, manual.applicationMode)
        assertFailsWith<IllegalArgumentException> {
            CursorRuleApplicationMode.INTELLIGENT.createSettings("team-rule.mdc", "  ", emptyList())
        }
    }

    /** 旧版自由组合字段按触发强度恢复模式，并在规范化时只保留该模式允许的字段。 */
    @Test
    fun `legacy mixed fields normalize to one application mode`() {
        val legacy = ManagedCursorSettings(
            fileName = "legacy.mdc",
            description = "Legacy description",
            globs = listOf("**/*.java"),
            alwaysApply = false,
        )

        assertEquals(CursorRuleApplicationMode.SPECIFIC_FILES, legacy.applicationMode)
        assertEquals(
            ManagedCursorSettings("legacy.mdc", null, listOf("**/*.java"), alwaysApply = false),
            legacy.normalizedForApplicationMode(),
        )
    }

    /** Cursor 官方优先级决定只有无 globs、非始终应用的 description 才是智能应用说明。 */
    @Test
    fun `cursor overlay exposes only effective intelligent description`() {
        assertEquals(
            "Review backend changes",
            Cursor("  Review backend changes  ", emptyList(), false, emptyMap()).intelligentApplicationDescription(),
        )
        assertNull(Cursor("Ignored", listOf("**/*.kt"), false, emptyMap()).intelligentApplicationDescription())
        assertNull(Cursor("Ignored", emptyList(), true, emptyMap()).intelligentApplicationDescription())
        assertNull(Cursor("  ", emptyList(), false, emptyMap()).intelligentApplicationDescription())
    }
}
