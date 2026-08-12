package com.ttxp.aisync.application

import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * 验证用户在应用启动确认框选择刷新后，项目扫描缓存和中央 Skill 工作目录会在同一轮中刷新。
 *
 * 测试只使用临时项目、临时中央目录和临时 SQLite，不读取或修改开发者真实工作空间。
 */
class ApplicationStartupRefreshServiceTest {
    /**
     * 场景：既有项目缓存保存旧 Skill Hash，同时中央工作目录中新增了一个尚未登记的 Skill。
     * 预期：启动协调器更新项目缓存、导入中央 Skill，并返回两个区域的成功结果且无顶层失败。
     */
    @Test
    fun `refreshes registered projects and central skill directory together`() {
        val temp = Files.createTempDirectory("ai-sync-startup-refresh")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val projectRoot = Files.createDirectories(temp.resolve("workspace/demo-project"))
            val projectSkill = projectRoot.resolve(".agents/skills/project-review/SKILL.md")
            Files.createDirectories(projectSkill.parent)
            Files.writeString(projectSkill, skillContent("project-review", "旧项目内容"))
            val registered = projectService.registerDirectoryAsProject(projectRoot)
            val oldChecksum = projectService.getCachedScanResult(registered.id)!!.artifacts.single().checksum

            // 登记后的现场变化模拟应用关闭期间由用户或 Git 更新项目；启动刷新必须替换旧缓存。
            Files.writeString(projectSkill, skillContent("project-review", "新项目内容"))

            val storage = CentralRegistryStorage(temp.resolve("registry"))
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = storage,
            )
            val centralSkill = Files.createDirectories(storage.skillWorkingRoot().resolve("central-review"))
            Files.writeString(centralSkill.resolve("SKILL.md"), skillContent("central-review", "中央新内容"))

            val result = ApplicationStartupRefreshService(projectService, centralService).refresh()

            assertEquals(1, result.registeredProjectCount)
            assertEquals(1, result.projectRefresh?.refreshedCount)
            assertTrue(result.projectRefresh?.issues.orEmpty().isEmpty())
            val newChecksum = projectService.getCachedScanResult(registered.id)!!.artifacts.single().checksum
            assertNotEquals(oldChecksum, newChecksum)
            assertEquals(1, result.centralSkillRefresh?.createdArtifactCount)
            assertEquals(listOf("central-review"), centralService.listLocalArtifacts().map { it.name })
            assertTrue(result.failures.isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：当前数据库没有任何登记项目，但中央工作目录存在应用关闭期间人工投放的 Skill。
     * 预期：协调器跳过项目批量扫描但仍刷新制品库，不能把中央刷新错误地依赖于工作空间存在。
     */
    @Test
    fun `refreshes central skill directory even when no project is registered`() {
        val temp = Files.createTempDirectory("ai-sync-startup-central-only-refresh")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val storage = CentralRegistryStorage(temp.resolve("registry"))
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = storage,
            )
            val centralSkill = Files.createDirectories(storage.skillWorkingRoot().resolve("central-only"))
            Files.writeString(centralSkill.resolve("SKILL.md"), skillContent("central-only", "仅中央目录"))

            val result = ApplicationStartupRefreshService(projectService, centralService).refresh()

            assertEquals(0, result.registeredProjectCount)
            assertEquals(null, result.projectRefresh)
            assertEquals(1, result.centralSkillRefresh?.createdArtifactCount)
            assertEquals(listOf("central-only"), centralService.listLocalArtifacts().map { it.name })
            assertTrue(result.failures.isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 构造同时满足项目扫描与中央目录校验的最小 Skill 正文。 */
    private fun skillContent(name: String, body: String): String = """
        ---
        name: $name
        description: 启动刷新测试夹具
        ---
        # $body
    """.trimIndent()
}
