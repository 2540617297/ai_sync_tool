package com.ttxp.aisync.ui.syncv2

import com.ttxp.aisync.application.CentralArtifactService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证拖拽编排的新订阅生命周期。
 *
 * 测试使用隔离的临时 SQLite 和项目目录，覆盖“拖入不落库、生成计划前暂存、丢弃草稿只撤销新建
 * 订阅并保留旧订阅”的完整边界；测试不调用执行服务，因此不会把中央 Skill 写入目标项目。
 */
class DragSubscriptionLifecycleTest {
    /**
     * 场景：目标项目拖拽前已有 Codex 订阅，本次草稿同时选择 Codex 与 Cursor。
     *
     * 预期：创建草稿本身不增加订阅；暂存时复用 Codex 并只把 Cursor 标记为临时；丢弃后 Cursor
     * 被撤销而原 Codex 订阅保持不变。
     */
    @Test
    fun discardingDraftRemovesOnlyNewSubscriptionAndPreservesExistingOne() {
        val temp = Files.createTempDirectory("ai-sync-drag-subscription-lifecycle")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            createProjectWithSkill(workspace.resolve("source-service"), "shared-review")
            createEmptyProject(workspace.resolve("target-service"))

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projects = SqliteProjectRepository(database)
            val central = SqliteCentralArtifactRepository(database)
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val registered = ProjectWorkspaceService(projects)
                .registerWorkspace(workspace, refreshAfterRegistration = true)
                .projects
            val targetProject = registered.single { project -> project.name == "target-service" }
            val centralService = CentralArtifactService(
                repository = central,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = centralService.importLocalSkill(
                centralService.listSkillComparisons().single().occurrences.single(),
            )
            val skillPlanning = SyncPlanningService(projects, central, subscriptions)
            val mcpPlanning = McpSyncPlanningService(projects, central, subscriptions)
            val rulePlanning = RuleSyncPlanningService(projects, central, subscriptions)
            val existingCodex = skillPlanning.subscribe(
                targetProject.id,
                imported.artifact.id,
                ToolType.CODEX,
            )
            val assignment = DragAssignment(
                projectId = targetProject.id,
                artifact = SyncCenterArtifactItem(
                    id = imported.artifact.id,
                    name = imported.artifact.name,
                    type = ArtifactType.SKILL,
                    catalogRevision = imported.artifact.activeCatalogRevision,
                ),
                targetTools = setOf(ToolType.CODEX, ToolType.CURSOR),
            )

            // 仅构造拖拽草稿不会触发 subscribe；数据库中仍只有原 Codex 订阅。
            assertEquals(1, skillPlanning.listSubscriptions().size)

            val staged = stageDragSubscriptions(
                assignments = listOf(assignment),
                skillPlanningService = skillPlanning,
                mcpPlanningService = mcpPlanning,
                rulePlanningService = rulePlanning,
            ).single()

            assertEquals(existingCodex.id, staged.subscriptionIdsByTool[ToolType.CODEX])
            assertEquals(setOf(ToolType.CURSOR), staged.provisionalTools)
            assertEquals(2, skillPlanning.listSubscriptions().size)

            discardProvisionalDragSubscriptions(
                assignments = listOf(staged),
                skillPlanningService = skillPlanning,
                mcpPlanningService = mcpPlanning,
                rulePlanningService = rulePlanning,
            )

            val remaining = skillPlanning.listSubscriptions()
            assertEquals(1, remaining.size)
            assertEquals(existingCodex.id, remaining.single().subscription.id)
            assertEquals(ToolType.CODEX, remaining.single().subscription.targetTool)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建可被工作区扫描和导入的 Maven Skill 项目。 */
    private fun createProjectWithSkill(root: Path, skillName: String) {
        createEmptyProject(root)
        val skillFile = root.resolve(".agents/skills/$skillName/SKILL.md")
        Files.createDirectories(skillFile.parent)
        Files.writeString(skillFile, "---\nname: $skillName\n---\n# shared review")
    }

    /** 创建只有 Maven 与 IntelliJ 标记的空目标项目；不会预置任何 AI 工具目录。 */
    private fun createEmptyProject(root: Path) {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        Files.createDirectories(root.resolve(".idea"))
    }
}
