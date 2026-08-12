package com.ttxp.aisync.ui.syncv2

import com.ttxp.aisync.application.CentralArtifactService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证同步中心快照的“仅元数据”和“实时状态”两种加载边界。
 *
 * 测试使用临时 SQLite、项目目录和中央仓库，不读取开发者真实配置。核心目标是保证启动统一刷新
 * 之后的普通元数据重载不会为了状态徽标再次规划全部订阅。
 */
class SyncCenterV2SnapshotLoadingTest {
    /**
     * 场景：项目订阅了一个中央 Skill，但目标目录尚不存在。
     *
     * 预期：仅元数据模式可以列出项目、制品和订阅，但状态映射为空，UI 应显示“待检查”；显式实时
     * 模式才调用规划器并得到 `MISSING`。两次读取都不得创建目标目录或修改项目文件。
     */
    @Test
    fun `metadata mode leaves subscription state unchecked until explicit live inspection`() {
        val temp = Files.createTempDirectory("ai-sync-center-metadata-snapshot")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projectRepository)
            val projectRoot = Files.createDirectories(temp.resolve("workspace/demo"))
            val project = workspaceService.registerDirectoryAsProject(projectRoot)

            val storage = CentralRegistryStorage(temp.resolve("registry"))
            val workingSkill = Files.createDirectories(storage.skillWorkingRoot().resolve("review-skill"))
            Files.writeString(
                workingSkill.resolve("SKILL.md"),
                """
                ---
                name: review-skill
                description: 同步中心元数据模式测试夹具
                ---
                # Review
                """.trimIndent(),
            )
            val centralService = CentralArtifactService(centralRepository, storage)
            centralService.refreshLocalSkillDirectory()
            val artifact = centralService.listLocalArtifacts().single()

            val skillPlanningService = SyncPlanningService(
                projectRepository,
                centralRepository,
                subscriptionRepository,
            )
            skillPlanningService.subscribe(project.id, artifact.id, ToolType.CODEX)
            val mcpPlanningService = McpSyncPlanningService(
                projectRepository,
                centralRepository,
                subscriptionRepository,
            )
            val rulePlanningService = RuleSyncPlanningService(
                projectRepository,
                centralRepository,
                subscriptionRepository,
            )

            val metadataSnapshot = loadSyncCenterV2Snapshot(
                skillPlanningService = skillPlanningService,
                mcpPlanningService = mcpPlanningService,
                rulePlanningService = rulePlanningService,
                projectWorkspaceService = workspaceService,
                inspectLiveState = false,
            )
            assertEquals(1, metadataSnapshot.projects.size)
            assertEquals(1, metadataSnapshot.artifacts.size)
            assertEquals(1, metadataSnapshot.subscriptions.size)
            assertTrue(metadataSnapshot.statesBySubscriptionId.isEmpty())

            val liveSnapshot = loadSyncCenterV2Snapshot(
                skillPlanningService = skillPlanningService,
                mcpPlanningService = mcpPlanningService,
                rulePlanningService = rulePlanningService,
                projectWorkspaceService = workspaceService,
                inspectLiveState = true,
            )
            assertEquals(setOf(SyncState.MISSING), liveSnapshot.statesBySubscriptionId.values.toSet())
            assertEquals(false, Files.exists(projectRoot.resolve(".codex/skills/review-skill")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
