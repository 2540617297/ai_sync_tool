package com.ttxp.aisync.application

import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.ToolType
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证三种工具的 Skill 路径映射，尤其是 Codex/Cursor 两套可配置根不会互相串改。 */
class SkillTargetPathPolicyTest {
    /**
     * 场景：新安装没有显式传入 Codex 目录设置。
     * 预期：默认生成 `.codex/skills`，符合产品当前默认选择。
     */
    @Test
    fun `codex uses dot codex skills by default`() {
        assertEquals(
            ".codex/skills/java-review",
            SkillTargetPathPolicy.relativePath(ToolType.CODEX, "java-review"),
        )
    }

    /**
     * 场景：用户在设置中选择 OpenAI 当前推荐的 `.agents/skills`。
     * 预期：只有 Codex 路径切换；相同中央名称仍使用同一安全目录名。
     */
    @Test
    fun `codex can use dot agents skills when configured`() {
        assertEquals(
            ".agents/skills/java-review",
            SkillTargetPathPolicy.relativePath(
                ToolType.CODEX,
                "java-review",
                CodexSkillDirectory.DOT_AGENTS,
            ),
        )
    }

    /**
     * 场景：用户在设置中把 Cursor 主目标切换为共享 `.agents/skills`。
     * 预期：Cursor 使用设置目标，Codex 选项不会干扰该路径。
     */
    @Test
    fun `cursor can use dot agents skills when configured`() {
        assertEquals(
            ".agents/skills/java-review",
            SkillTargetPathPolicy.relativePath(
                tool = ToolType.CURSOR,
                normalizedArtifactName = "java-review",
                cursorDirectory = CursorSkillDirectory.DOT_AGENTS,
            ),
        )
    }

    /**
     * 场景：调用方同时传入 Codex 与 Cursor 选项，但实际目标分别是不同工具。
     * 预期：两个设置只影响所属工具，Claude 继续使用自身固定目录。
     */
    @Test
    fun `codex directory setting does not affect other tools`() {
        assertEquals(
            ".cursor/skills/java-review",
            SkillTargetPathPolicy.relativePath(
                ToolType.CURSOR,
                "java-review",
                CodexSkillDirectory.DOT_AGENTS,
                CursorSkillDirectory.DOT_CURSOR,
            ),
        )
        assertEquals(
            ".claude/skills/java-review",
            SkillTargetPathPolicy.relativePath(
                ToolType.CLAUDE,
                "java-review",
                CodexSkillDirectory.DOT_CODEX,
                CursorSkillDirectory.DOT_AGENTS,
            ),
        )
    }
}
