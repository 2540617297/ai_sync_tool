package com.ttxp.aisync.application

import com.ttxp.aisync.domain.CursorSkillDirectory
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证 Cursor Skill 的“设置目标与项目已有目标取并集”规则。
 *
 * 所有现场都位于临时目录；策略只读取目录状态，不写数据库，也不修改任何真实项目。
 */
class CursorSkillSyncTargetPolicyTest {
    /** 两边都不存在时，只返回默认设置选择的 `.cursor/skills`。 */
    @Test
    fun `uses configured cursor target when project has no copy`() {
        val project = createTempDirectory("cursor-target-none")

        val paths = CursorSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CursorSkillDirectory.DOT_CURSOR,
        )

        assertEquals(listOf(".cursor/skills/review"), paths)
    }

    /** 项目只有共享 `.agents/skills` 副本时，设置主目标与已有副本都进入独立同步范围。 */
    @Test
    fun `adds existing agents target when configured target is cursor`() {
        val project = createTempDirectory("cursor-target-existing-agents")
        writeSkill(project.resolve(".agents/skills/review"), "review")

        val paths = CursorSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CursorSkillDirectory.DOT_CURSOR,
        )

        assertEquals(listOf(".cursor/skills/review", ".agents/skills/review"), paths)
    }

    /** 切到共享目录后，项目已有 `.cursor/skills` 副本仍保留，且设置目标稳定排在第一位。 */
    @Test
    fun `keeps existing cursor target when configured target is agents`() {
        val project = createTempDirectory("cursor-target-existing-cursor")
        writeSkill(project.resolve(".cursor/skills/review"), "review")

        val paths = CursorSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CursorSkillDirectory.DOT_AGENTS,
        )

        assertEquals(listOf(".agents/skills/review", ".cursor/skills/review"), paths)
    }

    /** frontmatter 逻辑名称匹配时复用真实目录名，避免在同一根重复创建标准 slug。 */
    @Test
    fun `reuses existing directory matched by frontmatter name`() {
        val project = createTempDirectory("cursor-target-frontmatter")
        writeSkill(project.resolve(".cursor/skills/team-review"), "review")

        val paths = CursorSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CursorSkillDirectory.DOT_AGENTS,
        )

        assertEquals(listOf(".agents/skills/review", ".cursor/skills/team-review"), paths)
    }

    /**
     * 创建一个普通目录型 Skill。
     *
     * @param directory 临时项目内的目标目录，不得指向真实用户路径。
     * @param logicalName 写入 frontmatter 的逻辑名称。
     */
    private fun writeSkill(directory: java.nio.file.Path, logicalName: String) {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("SKILL.md"), "---\nname: $logicalName\n---\n# Test")
    }
}
