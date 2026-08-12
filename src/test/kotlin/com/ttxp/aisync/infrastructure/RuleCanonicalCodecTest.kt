package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 验证中央 Rule 快照的确定性、Overlay 保真和来源路径隔离。 */
class RuleCanonicalCodecTest {
    private val codec = RuleCanonicalCodec()

    /**
     * 场景：同一 Cursor Rule 的未知 frontmatter 使用不同 Map 插入顺序。
     * 预期：canonical 字节和 Hash 完全一致，解码后正文及所有工具专属字段无损恢复。
     */
    @Test
    fun `encodes cursor rule deterministically and restores overlay`() {
        val first = cursorDocument(linkedMapOf("zeta" to "last", "alpha" to "first"))
        val second = cursorDocument(linkedMapOf("alpha" to "first", "zeta" to "last"))

        val firstCanonical = codec.encode(first)
        val secondCanonical = codec.encode(second)
        val decoded = codec.decode(firstCanonical.bytes, Path.of("central/rule.json"))

        assertContentEquals(firstCanonical.bytes, secondCanonical.bytes)
        assertEquals(firstCanonical.contentHash, secondCanonical.contentHash)
        assertEquals(first.name, decoded.name)
        assertEquals(first.commonBody, decoded.commonBody)
        assertEquals(first.overlay, decoded.overlay)
        // v2 快照没有 supportedTools；未来增加第四种 Agent 后也不得把旧 Rule 自动扩张到新目标。
        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), decoded.supportedTools)
    }

    /**
     * 场景：内容相同的 Codex AGENTS.md 位于两个不同工作区。
     * 预期：绝对目录不写入中央快照，因此两份内容复用同一 Hash，且快照文本不泄露工作区路径。
     */
    @Test
    fun `excludes codex absolute directory from canonical hash`() {
        val first = RuleDocument(
            name = "项目根规则",
            tool = ToolType.CODEX,
            sourcePath = Path.of("C:/workspace-a/AGENTS.md"),
            commonBody = "# Shared rules",
            overlay = RuleToolOverlay.Codex(Path.of("C:/workspace-a")),
        )
        val second = first.copy(
            sourcePath = Path.of("D:/workspace-b/AGENTS.md"),
            overlay = RuleToolOverlay.Codex(Path.of("D:/workspace-b")),
        )

        val firstCanonical = codec.encode(first)
        val secondCanonical = codec.encode(second)
        val canonicalText = firstCanonical.bytes.toString(Charsets.UTF_8)

        assertEquals(firstCanonical.contentHash, secondCanonical.contentHash)
        assertFalse(canonicalText.contains("workspace-a"))
        assertFalse(canonicalText.contains("C:"))
    }

    /** 构造包含完整 Cursor Overlay 的统一文档，Map 参数用于验证键排序。 */
    private fun cursorDocument(unknown: Map<String, String>): RuleDocument = RuleDocument(
        name = "kotlin-style",
        tool = ToolType.CURSOR,
        sourcePath = Path.of("C:/workspace/.cursor/rules/kotlin-style.mdc"),
        commonBody = "# Kotlin\nUse explicit APIs.",
        overlay = RuleToolOverlay.Cursor(
            description = "Kotlin style",
            globs = listOf("**/*.kt", "**/*.kts"),
            alwaysApply = false,
            unknownFrontmatter = unknown,
        ),
    )
}
