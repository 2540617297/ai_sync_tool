package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证 Rule 三端目标约定及项目边界防护。 */
class RuleTargetPathPolicyTest {
    /**
     * 场景：同一中央规则分别订阅给三种工具。
     * 预期：Codex 使用根 AGENTS.md，Cursor/Claude 使用各自模块化规则目录和扩展名。
     */
    @Test
    fun `maps rule to standard tool paths`() {
        assertEquals("AGENTS.md", RuleTargetPathPolicy.relativePath(ToolType.CODEX, "kotlin-style"))
        assertEquals(".cursor/rules/kotlin-style.mdc", RuleTargetPathPolicy.relativePath(ToolType.CURSOR, "kotlin-style"))
        assertEquals(".claude/rules/kotlin-style.md", RuleTargetPathPolicy.relativePath(ToolType.CLAUDE, "kotlin-style"))
        assertTrue(RuleTargetPathPolicy.relativePath(ToolType.CURSOR, "中文规范").startsWith(".cursor/rules/rule-"))
    }

    /** Codex Guidance 路径保持可读、位于保留目录内，且不暴露内部 ID 或追加 Hash。 */
    @Test
    fun `builds stable readable codex guidance path without hash suffix`() {
        val path = RuleTargetPathPolicy.codexGuidanceRelativePath("java-style", ".codex/guidance")

        assertEquals(".codex/guidance/java-style.md", path)
        assertTrue("--" !in path)
    }

    /**
     * 场景：用户在设置页把 Codex Rule 根改为团队目录。
     * 预期：文件名算法保持不变，只替换目录，并拒绝任何父级跳转。
     */
    @Test
    fun `uses configured codex guidance directory safely`() {
        assertEquals(
            ".team/codex-rules/java-style.md",
            RuleTargetPathPolicy.codexGuidanceRelativePath("java-style", ".team/codex-rules"),
        )
        assertFailsWith<IllegalArgumentException> {
            RuleTargetPathPolicy.codexGuidanceRelativePath("java-style", "../outside")
        }
    }

    /**
     * 场景：数据库目标路径被篡改为绝对路径或包含父级跳转。
     * 预期：解析阶段拒绝越过已登记项目根目录，且合法路径始终落在项目内部。
     */
    @Test
    fun `rejects target path traversal`() {
        val root = Path.of("C:/workspace/project")
        assertTrue(RuleTargetPathPolicy.resolveInsideProject(root, "AGENTS.md").startsWith(root))
        assertFailsWith<IllegalArgumentException> {
            RuleTargetPathPolicy.resolveInsideProject(root, "../AGENTS.md")
        }
        assertFailsWith<IllegalArgumentException> {
            RuleTargetPathPolicy.resolveInsideProject(root, "C:/outside/AGENTS.md")
        }
    }
}
