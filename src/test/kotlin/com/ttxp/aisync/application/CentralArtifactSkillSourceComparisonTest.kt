package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 验证制品库“全部副本”中用户级、项目级和中央 ACTIVE Skill 的跨作用域只读对比。
 *
 * 测试使用临时用户主目录、项目工作区和 SQLite，不读取开发机真实用户配置。
 */
class CentralArtifactSkillSourceComparisonTest {
    /**
     * 场景：同名 Skill 同时有一个项目副本和两个用户副本。
     *
     * 预期：用户↔项目、用户↔用户、项目↔中央 ACTIVE 均能产生 Diff，各来源保留自身强类型。
     * 扫描后发生变化的用户目录必须阻断旧对比，越过用户主目录的伪造来源也必须拒绝。
     */
    @Test
    fun `compares user and project skill copies without converting user into project`() {
        val temp = Files.createTempDirectory("ai-sync-skill-source-comparison")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("demo"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val projectSkill = projectRoot.resolve(".agents/skills/shared-review/SKILL.md")
            writeSkill(projectSkill, "project rule")

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            ProjectWorkspaceService(SqliteProjectRepository(database))
                .registerWorkspace(workspace, refreshAfterRegistration = true)
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val projectOccurrence = service.listSkillComparisons().single().occurrences.single()
            val firstUser = userSkill(userHome.resolve(".codex/skills/shared-review"), "first user rule")
            val secondUser = userSkill(userHome.resolve(".claude/skills/shared-review"), "second user rule")

            val crossScope = service.compareSkillSources(
                left = SkillVariantSource.User(firstUser),
                right = SkillVariantSource.Project(projectOccurrence),
                userHome = userHome,
            )
            assertTrue(crossScope.left is SkillVariantSource.User)
            assertTrue(crossScope.right is SkillVariantSource.Project)
            assertEquals(listOf("SKILL.md"), crossScope.files.map { file -> file.relativePath })

            val users = service.compareSkillSources(
                left = SkillVariantSource.User(firstUser),
                right = SkillVariantSource.User(secondUser),
                userHome = userHome,
            )
            assertTrue(users.files.single().previewLines.isNotEmpty())

            // 模拟用户先把 Claude 用户级副本导入中央，再从项目副本的右键菜单执行“对比中央版本库”。
            // 中央来源必须由服务层重新校验 ACTIVE Revision 和实时工作目录 Hash，而不是信任 UI 旧对象。
            val centralArtifact = service.importUserSkill(secondUser, userHome).artifact
            val centralComparison = service.compareSkillSources(
                left = SkillVariantSource.Project(projectOccurrence),
                right = SkillVariantSource.Central(centralArtifact),
                userHome = userHome,
            )
            assertTrue(centralComparison.left is SkillVariantSource.Project)
            assertTrue(centralComparison.right is SkillVariantSource.Central)
            assertEquals(listOf("SKILL.md"), centralComparison.files.map { file -> file.relativePath })

            Files.writeString(firstUser.path.resolve("SKILL.md"), skillText("changed after scan"))
            val stale = assertFailsWith<IllegalArgumentException> {
                service.compareSkillSources(
                    left = SkillVariantSource.User(firstUser),
                    right = SkillVariantSource.Project(projectOccurrence),
                    userHome = userHome,
                )
            }
            assertTrue(stale.message.orEmpty().contains("重新扫描用户环境"))

            val outside = userSkill(temp.resolve("outside/shared-review"), "outside")
            val boundary = assertFailsWith<IllegalArgumentException> {
                service.compareSkillSources(
                    left = SkillVariantSource.User(outside),
                    right = SkillVariantSource.Project(projectOccurrence),
                    userHome = userHome,
                )
            }
            assertTrue(boundary.message.orEmpty().contains("越过当前用户目录"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建一个携带实时安全 Hash 的用户级 Skill 扫描条目。 */
    private fun userSkill(directory: Path, body: String): UserConfigurationArtifact {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("SKILL.md"), skillText(body))
        return UserConfigurationArtifact(
            name = "shared-review",
            type = ArtifactType.SKILL,
            tools = setOf(ToolType.CODEX),
            path = directory,
            contentFingerprint = FileHasher().hash(directory),
            recognitionReason = "测试用户级 Skill",
        )
    }

    /** 创建符合中央 Skill 结构校验的 UTF-8 `SKILL.md`。 */
    private fun writeSkill(path: Path, body: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, skillText(body))
    }

    /** 生成稳定的同名 Skill frontmatter 和可变正文。 */
    private fun skillText(body: String): String = "---\nname: shared-review\n---\n# $body\n"
}
