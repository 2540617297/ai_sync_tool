package com.ttxp.aisync.application

import com.ttxp.aisync.domain.CodexSkillDirectory
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证 Codex Skill 的“设置目标与项目已有目标取并集”规则。
 *
 * 每个用例只在临时项目目录创建所需现场，不写数据库；返回顺序固定以便订阅层把第一项作为设置主目标。
 */
class CodexSkillSyncTargetPolicyTest {
    /** 两边都不存在时只返回设置选择的 `.codex/skills`。 */
    @Test
    fun `uses configured codex target when project has no copy`() {
        val project = createTempDirectory("codex-target-none")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_CODEX,
        )

        assertEquals(listOf(".codex/skills/review"), paths)
    }

    /** 设置与唯一现场目录一致时不创建第二份目标。 */
    @Test
    fun `uses one target when configured directory already matches project`() {
        val project = createTempDirectory("codex-target-matched")
        writeSkill(project.resolve(".agents/skills/review"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_AGENTS,
        )

        assertEquals(listOf(".agents/skills/review"), paths)
    }

    /** 只有官网目录但设置为 `.codex/skills` 时，设置目标和官网现有目标都要同步。 */
    @Test
    fun `adds existing agents target when configured target is codex`() {
        val project = createTempDirectory("codex-target-existing-agents")
        writeSkill(project.resolve(".agents/skills/review"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_CODEX,
        )

        assertEquals(listOf(".codex/skills/review", ".agents/skills/review"), paths)
    }

    /** 只有 `.codex/skills` 但设置为官网目录时，设置目标和 Codex 现有目标都要同步。 */
    @Test
    fun `adds existing codex target when configured target is agents`() {
        val project = createTempDirectory("codex-target-existing-codex")
        writeSkill(project.resolve(".codex/skills/review"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_AGENTS,
        )

        assertEquals(listOf(".agents/skills/review", ".codex/skills/review"), paths)
    }

    /** 两边都有时无论设置选择哪边都只返回两个去重目标，且设置目标排在第一位。 */
    @Test
    fun `syncs both existing directories without duplicating configured target`() {
        val project = createTempDirectory("codex-target-both")
        writeSkill(project.resolve(".codex/skills/review"), "review")
        writeSkill(project.resolve(".agents/skills/review"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_AGENTS,
        )

        assertEquals(listOf(".agents/skills/review", ".codex/skills/review"), paths)
    }

    /** frontmatter 逻辑名称相同但文件夹名不同时，应复用真实目录而不是在同一根下再创建一份。 */
    @Test
    fun `reuses existing directory matched by frontmatter name`() {
        val project = createTempDirectory("codex-target-frontmatter-name")
        writeSkill(project.resolve(".agents/skills/team-review"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_CODEX,
        )

        assertEquals(listOf(".codex/skills/review", ".agents/skills/team-review"), paths)
    }

    /** 执行器同父创建的隐藏 staging 目录即使包含同名 Skill，也不能被误认为第二个项目目标。 */
    @Test
    fun `ignores hidden synchronization staging directories`() {
        val project = createTempDirectory("codex-target-staging")
        writeSkill(project.resolve(".agents/skills/.review.ai-sync-staging-job"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_CODEX,
        )

        assertEquals(listOf(".codex/skills/review"), paths)
    }

    /**
     * 验证目标：损坏的旁路 Skill 不得扩大为整个 Codex 目标规划失败。
     * 场景：共享根同时包含声明大写非法 name 的无关目录，以及当前制品的合法逻辑同名目录。
     * 输入：中央规范名 `review`，设置主目标为 `.codex/skills`。
     * 预期：忽略非法候选并继续复用合法 `.agents/skills/team-review`，方法不抛异常。
     */
    @Test
    fun `ignores unrelated invalid skill name while resolving codex targets`() {
        val project = createTempDirectory("codex-target-invalid-neighbor")
        writeSkill(project.resolve(".agents/skills/broken"), "Broken-Name")
        writeSkill(project.resolve(".agents/skills/team-review"), "review")

        val paths = CodexSkillSyncTargetPolicy.relativePaths(
            project,
            "review",
            CodexSkillDirectory.DOT_CODEX,
        )

        assertEquals(listOf(".codex/skills/review", ".agents/skills/team-review"), paths)
    }

    /** 创建一个可由同步目标策略证明身份的普通目录型 Skill。 */
    private fun writeSkill(directory: java.nio.file.Path, logicalName: String) {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("SKILL.md"), "---\nname: $logicalName\n---\n# Test")
    }
}
