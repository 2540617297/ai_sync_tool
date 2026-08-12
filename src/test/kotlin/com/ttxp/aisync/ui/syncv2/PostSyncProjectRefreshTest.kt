package com.ttxp.aisync.ui.syncv2

import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * 验证同步成功项目的扫描缓存刷新范围和失败隔离。
 *
 * 测试使用无文件副作用的扫描替身，只关注编排层约束：跨协议重复命中的项目只能刷新一次，
 * 单项目扫描失败不能阻断其它成功项目，空范围不能退化为“刷新全部项目”。
 */
class PostSyncProjectRefreshTest {
    /**
     * 场景：同一项目被 Skill 与 MCP 成功修改而重复进入集合，另一项目扫描失败，第三个项目成功。
     *
     * 预期：按首次出现顺序各调用一次；成功和失败分别归集，失败不会阻断后续项目。
     */
    @Test
    fun refreshesDistinctProjectsAndKeepsGoingAfterOneFailure() {
        val calls = mutableListOf<String>()

        val result = refreshProjectsAfterSuccessfulSync(
            projectIds = listOf("project-a", "project-a", "project-b", "project-c"),
        ) { projectId ->
            calls += projectId
            if (projectId == "project-b") error("目录暂时不可读")
        }

        assertEquals(listOf("project-a", "project-b", "project-c"), calls)
        assertEquals(listOf("project-a", "project-c"), result.refreshedProjectIds)
        assertEquals(
            listOf(PostSyncProjectRefreshIssue("project-b", "目录暂时不可读")),
            result.issues,
        )
    }

    /**
     * 场景：同步计划全部为 NO_CHANGE，调用方传入空成功修改集合。
     *
     * 预期：扫描替身一次也不调用，成功和失败结果均为空，避免意外扩大为全项目扫描。
     */
    @Test
    fun emptySuccessfulMutationScopeDoesNotInvokeScanner() {
        var callCount = 0

        val result = refreshProjectsAfterSuccessfulSync(emptyList()) {
            callCount += 1
        }

        assertEquals(0, callCount)
        assertEquals(emptyList(), result.refreshedProjectIds)
        assertEquals(emptyList(), result.issues)
    }

    /**
     * 场景：项目已登记并缓存 Skill v1，随后模拟同步执行器把项目文件成功替换为 v2。
     *
     * 预期：同步后刷新函数通过真实 [ProjectWorkspaceService] 重新扫描，并把新 Hash 原子写入
     * 隔离的 SQLite；该测试只操作临时目录，不读取或修改开发者的真实项目。
     */
    @Test
    fun successfulRefreshReplacesSqliteScanCacheWithCurrentProjectHash() {
        val temp = Files.createTempDirectory("ai-sync-post-sync-project-refresh")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val skillFile = projectRoot.resolve(".agents/skills/review/SKILL.md")
            Files.createDirectories(skillFile.parent)
            Files.writeString(skillFile, "---\nname: review\n---\n# v1")

            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
            )
            val project = service.registerDirectoryAsProject(projectRoot)
            val oldHash = service.getCachedScanResult(project.id)!!.artifacts.single().checksum

            // 模拟三类执行器完成原子安装后的磁盘现场；刷新函数自身不负责写项目文件。
            Files.writeString(skillFile, "---\nname: review\n---\n# v2")
            val result = refreshProjectsAfterSuccessfulSync(listOf(project.id)) { projectId ->
                service.refreshProject(projectId)
            }
            val newHash = service.getCachedScanResult(project.id)!!.artifacts.single().checksum

            assertEquals(listOf(project.id), result.refreshedProjectIds)
            assertEquals(emptyList(), result.issues)
            assertNotEquals(oldHash, newHash)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
