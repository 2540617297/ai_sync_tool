package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.domain.CursorRuleApplicationMode
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.ManagedClaudeSettings
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import com.ttxp.aisync.domain.ToolType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Rule 编辑器预览复用生产渲染语义，并清晰区分三端目标路径。 */
class RuleEditorModelsTest {
    /**
     * 标准 Rule 同时选择三端时，Codex 使用 Guidance、Cursor 使用结构化 MDC、Claude 使用共享区块。
     */
    @Test
    fun `previews composable rule for each selected target`() {
        val draft = ManagedRuleDraft(
            title = "Kotlin Style",
            kind = ManagedRuleKind.STANDARD_TEXT,
            content = "# Kotlin\n\nUse explicit APIs.\n",
            supportedTools = ToolType.entries.toSet(),
            targetFileStem = "shared-kotlin-style",
            cursorSettings = CursorRuleApplicationMode.SPECIFIC_FILES.createSettings(
                fileName = "kotlin-style.mdc",
                description = "",
                globs = listOf("**/*.kt"),
            ),
            claudeSettings = ManagedClaudeSettings("kotlin-style.md", listOf("**/*.kt")),
            routingTitle = "Kotlin 编码规范",
            routingSummary = "Kotlin source conventions",
        )

        val previews = ruleEditorTargetPreviews(draft).associateBy(RuleEditorTargetPreview::tool)

        val codexPreviewFiles = previews.getValue(ToolType.CODEX).files
        // UI 直接按该稳定顺序上下渲染，不再创建 Codex 文件子标签。
        assertEquals(
            listOf("AGENTS.md", ".codex/guidance/shared-kotlin-style.md"),
            codexPreviewFiles.map(RuleEditorPreviewFile::relativePath),
        )
        val codexFiles = codexPreviewFiles.associateBy(RuleEditorPreviewFile::relativePath)
        assertEquals(
            setOf(".codex/guidance/shared-kotlin-style.md", "AGENTS.md"),
            codexFiles.keys,
        )
        assertTrue(codexFiles.getValue("AGENTS.md").content.contains("# Kotlin 编码规范"))
        assertTrue(codexFiles.getValue("AGENTS.md").content.contains("Kotlin source conventions"))
        assertTrue(codexFiles.getValue("AGENTS.md").content.contains(".codex/guidance/shared-kotlin-style.md"))

        val cursorFile = previews.getValue(ToolType.CURSOR).files.single()
        assertEquals(".cursor/rules/shared-kotlin-style.mdc", cursorFile.relativePath)
        assertTrue(cursorFile.content.contains("globs:"))
        assertFalse(cursorFile.content.contains("description:"))
        val claudeFile = previews.getValue(ToolType.CLAUDE).files.single()
        assertEquals(".claude/rules/shared-kotlin-style.md", claudeFile.relativePath)
        assertTrue(claudeFile.content.contains("paths:"))
        assertTrue(claudeFile.content.contains("Use explicit APIs."))
    }

    /** 原始 Cursor MDC 预览必须保持 Cursor 原文，并明确转换成 Claude 独立模块文件而非共享入口。 */
    @Test
    fun `previews raw cursor source with independent claude target`() {
        val source = "---\ndescription: Kotlin files\nglobs: [\"**/*.kt\"]\nalwaysApply: false\n---\n# Kotlin\n"
        val draft = ManagedRuleDraft(
            title = "Kotlin Raw Rule",
            kind = ManagedRuleKind.CURSOR_MDC,
            content = source,
            supportedTools = setOf(ToolType.CURSOR, ToolType.CLAUDE),
            targetFileStem = "raw-kotlin",
            routingSummary = "Kotlin files",
        )

        val previews = ruleEditorTargetPreviews(draft).associateBy(RuleEditorTargetPreview::tool)

        assertEquals(source, previews.getValue(ToolType.CURSOR).files.single().content)
        assertEquals(".cursor/rules/raw-kotlin.mdc", previews.getValue(ToolType.CURSOR).files.single().relativePath)
        assertEquals(".claude/rules/raw-kotlin.md", previews.getValue(ToolType.CLAUDE).files.single().relativePath)
        assertTrue(previews.getValue(ToolType.CLAUDE).files.single().content.contains("paths:"))
    }

    /** 只有真正的智能应用组合才能把 MDC description 复用于 Codex；指定文件模式会忽略它。 */
    @Test
    fun `extracts intelligent description only when cursor actually uses it`() {
        val intelligent = "---\ndescription: Review service boundaries\nalwaysApply: false\n---\n# Review\n"
        val specificFiles = "---\ndescription: Ignored by Cursor\nglobs: **/*.kt\nalwaysApply: false\n---\n# Kotlin\n"
        val always = "---\ndescription: Ignored by Cursor\nalwaysApply: true\n---\n# Always\n"

        assertEquals("Review service boundaries", cursorMdcIntelligentDescription(intelligent))
        assertEquals(null, cursorMdcIntelligentDescription(specificFiles))
        assertEquals(null, cursorMdcIntelligentDescription(always))
    }

    /** Codex 标题为空时必须由生产编解码器回退为 Rule 文件名主体，并体现在 AGENTS 预览中。 */
    @Test
    fun `codex preview falls back to rule file name when routing title is empty`() {
        val draft = ManagedRuleDraft(
            title = "fallback-rule",
            kind = ManagedRuleKind.STANDARD_TEXT,
            content = "# Fallback\n",
            supportedTools = setOf(ToolType.CODEX),
            targetFileStem = "fallback-rule",
            routingTitle = "",
            routingHeadingLevel = RuleRoutingHeadingLevel.LEVEL_2,
        )

        val agentsPreview = ruleEditorTargetPreviews(draft)
            .single()
            .files
            .first { it.relativePath == "AGENTS.md" }

        assertTrue(agentsPreview.content.startsWith("## fallback-rule\n"))
    }
}
