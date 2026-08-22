package com.ttxp.aisync.ui.syncv2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.ttxp.aisync.application.CentralUserSyncPlan
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactSubscription
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.FileDiff
import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.McpCentralArtifactSummary
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.RuleCompatibilityAssessment
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 验证新版同步中心的纯展示聚合和执行范围过滤。
 *
 * 测试不启动 Compose，也不访问 SQLite/文件系统；目标是锁定“工具级订阅合并成项目制品行”以及
 * “覆盖必须逐卡授权且真正冲突始终阻断”的安全语义。
 */
class SyncCenterV2ModelsTest {
    /**
     * 场景：用户级 MCP 与中央内容一致，计划动作为无需写入。
     * 预期：统一确认窗显示“已同步 · 无变化”，不向用户暴露 `IN_SYNC · NO_CHANGE` 内部枚举名。
     */
    @Test
    fun `formats user target plan status in Chinese`() {
        assertEquals(
            "已同步 · 无变化",
            mixedUserPlanStatusLabel(SyncState.IN_SYNC, SyncOperationType.NO_CHANGE),
        )
    }

    /** 部署状态必须作为第三个一级页签紧跟拖拽编排，避免以后枚举调整让入口顺序回退。 */
    @Test
    fun keepsDeploymentStatusToTheRightOfDragOrchestration() {
        assertEquals(
            listOf("拖拽编排", "订阅管理", "部署状态"),
            SyncCenterV2Mode.entries.map(SyncCenterV2Mode::displayName),
        )
    }

    /** 同一制品挂载到两个工具时只显示一行，并采用风险更高的冲突状态。 */
    @Test
    fun consolidatesToolSubscriptionsIntoOneProjectArtifact() {
        val project = project("project-1", "WMS")
        val codex = subscriptionView(
            subscriptionId = "sub-codex",
            project = project,
            artifactId = "skill-1",
            artifactName = "java-code-review",
            tool = ToolType.CODEX,
        )
        val cursor = subscriptionView(
            subscriptionId = "sub-cursor",
            project = project,
            artifactId = "skill-1",
            artifactName = "java-code-review",
            tool = ToolType.CURSOR,
        )
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(
                SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3),
            ),
            subscriptionsByType = mapOf(ArtifactType.SKILL to listOf(codex, cursor)),
            statesBySubscriptionId = mapOf(
                "sub-codex" to SyncState.IN_SYNC,
                "sub-cursor" to SyncState.CONFLICT,
            ),
            mcpSummariesByArtifactId = emptyMap(),
        )

        val mounted = mountedArtifactsForProject(project, snapshot)

        assertEquals(1, mounted.size)
        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR), mounted.single().subscriptions.map { it.subscription.targetTool }.toSet())
        assertTrue(mounted.single().isSubscribed(ToolType.CODEX))
        assertTrue(mounted.single().isSubscribed(ToolType.CURSOR))
        assertFalse(mounted.single().isSubscribed(ToolType.CLAUDE))
        assertEquals(SyncState.CONFLICT, mounted.single().state)
    }

    /**
     * 场景：同一项目同时订阅完全同名的 Skill 与 MCP，并另有一个 Rule；用户在订阅管理查询框前
     * 选择 MCP 后，既可能按制品名查询，也可能按项目名查询。
     * 预期：类型条件始终优先且精确，只显示 MCP；“全部”仍返回两个同名制品，空查询选择 Rule 时
     * 只返回 Rule，证明项目名称命中不会绕过类型筛选。
     */
    @Test
    fun filtersSameNameSubscriptionsBySelectedArtifactType() {
        val project = project("project-1", "WMS")
        val skill = subscriptionView("sub-skill", project, "skill-query", "db-query", ToolType.CODEX)
        val mcp = subscriptionView("sub-mcp", project, "mcp-query", "db-query", ToolType.CODEX)
        val rule = subscriptionView("sub-rule", project, "rule-review", "code-review", ToolType.CURSOR)
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(
                SyncCenterArtifactItem("skill-query", "db-query", ArtifactType.SKILL, 1),
                SyncCenterArtifactItem("mcp-query", "db-query", ArtifactType.MCP, 1),
                SyncCenterArtifactItem("rule-review", "code-review", ArtifactType.RULE, 1),
            ),
            subscriptionsByType = mapOf(
                ArtifactType.SKILL to listOf(skill),
                ArtifactType.MCP to listOf(mcp),
                ArtifactType.RULE to listOf(rule),
            ),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
        )
        val mounted = mountedArtifactsForProject(project, snapshot)

        val mcpByArtifactName = filterProjectTreeMountedArtifacts(project, mounted, ArtifactType.MCP, " DB-QUERY ")
        val mcpByProjectName = filterProjectTreeMountedArtifacts(project, mounted, ArtifactType.MCP, "wms")
        val allSameName = filterProjectTreeMountedArtifacts(project, mounted, selectedType = null, query = "db-query")
        val ruleOnly = filterProjectTreeMountedArtifacts(project, mounted, ArtifactType.RULE, query = "")

        assertEquals(listOf("mcp-query"), mcpByArtifactName.map { it.artifact.id })
        assertEquals(listOf("mcp-query"), mcpByProjectName.map { it.artifact.id })
        assertEquals(listOf("skill-query", "mcp-query"), allSameName.map { it.artifact.id })
        assertEquals(listOf("rule-review"), ruleOnly.map { it.artifact.id })
    }

    /**
     * 同一制品重复拖入时必须保留已创建的临时工具标记，并把新选工具作为待订阅项加入草稿。
     *
     * 场景也覆盖制品库快捷同步只带入已有 Codex 后，用户直接追加 Cursor、Claude；原 Codex
     * 订阅不得要求先移除，也不能被新工具选择覆盖。
     */
    @Test
    fun mergesRepeatedDragAssignmentsWithoutLosingProvisionalState() {
        val artifact = SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3)
        val existing = DragAssignment(
            projectId = "project-1",
            artifact = artifact,
            targetTools = setOf(ToolType.CODEX),
            subscriptionIdsByTool = mapOf(ToolType.CODEX to "sub-codex"),
            provisionalTools = setOf(ToolType.CODEX),
        )
        val incoming = DragAssignment(
            projectId = "project-1",
            artifact = artifact,
            targetTools = setOf(ToolType.CURSOR, ToolType.CLAUDE),
        )

        val merged = mergeDragAssignments(existing, incoming)

        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), merged.targetTools)
        assertEquals(mapOf(ToolType.CODEX to "sub-codex"), merged.subscriptionIdsByTool)
        assertEquals(setOf(ToolType.CODEX), merged.provisionalTools)
        assertEquals(setOf(ToolType.CURSOR, ToolType.CLAUDE), merged.pendingTools)
    }

    /** 卡片二级框必须完整替换工具集合，并在取消时清理对应的计划身份和临时标记。 */
    @Test
    fun replacesAssignmentToolsFromCardDialog() {
        val artifact = SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3)
        val original = DragAssignment(
            projectId = "project-1",
            artifact = artifact,
            targetTools = setOf(ToolType.CODEX, ToolType.CURSOR),
            subscriptionIdsByTool = mapOf(
                ToolType.CODEX to "sub-codex",
                ToolType.CURSOR to "sub-cursor",
            ),
            provisionalTools = setOf(ToolType.CODEX),
        )

        val updated = replaceDragAssignmentTools(
            assignment = original,
            selectedTools = setOf(ToolType.CURSOR, ToolType.CLAUDE),
            existingSubscriptionIdsByTool = mapOf(ToolType.CLAUDE to "sub-claude"),
        )

        assertEquals(setOf(ToolType.CURSOR, ToolType.CLAUDE), updated.targetTools)
        assertEquals(
            mapOf(ToolType.CURSOR to "sub-cursor", ToolType.CLAUDE to "sub-claude"),
            updated.subscriptionIdsByTool,
        )
        assertEquals(emptySet(), updated.provisionalTools)
        assertEquals(setOf(ToolType.CODEX), removedProvisionalTools(original, updated.targetTools))
    }

    /**
     * 左侧中央制品应遵循桌面列表多选：普通点击替换、Ctrl 切换、Shift 选择连续范围，
     * Ctrl+Shift 在原选择上追加范围；连续选择顺序也必须支持从下往上反选。
     */
    @Test
    fun appliesDesktopCtrlAndShiftArtifactSelection() {
        val visibleIds = listOf("skill-a", "skill-b", "skill-c", "skill-d")

        val plain = updateArtifactMultiSelection(visibleIds, emptySet(), null, "skill-b", false, false)
        assertEquals(setOf("skill-b"), plain.selectedIds)
        assertEquals("skill-b", plain.anchorId)

        val ctrl = updateArtifactMultiSelection(
            visibleIds,
            plain.selectedIds,
            plain.anchorId,
            "skill-d",
            ctrlPressed = true,
            shiftPressed = false,
        )
        assertEquals(setOf("skill-b", "skill-d"), ctrl.selectedIds)
        assertEquals("skill-d", ctrl.anchorId)

        val reverseShift = updateArtifactMultiSelection(
            visibleIds,
            ctrl.selectedIds,
            ctrl.anchorId,
            "skill-b",
            ctrlPressed = false,
            shiftPressed = true,
        )
        assertEquals(setOf("skill-b", "skill-c", "skill-d"), reverseShift.selectedIds)
        assertEquals("skill-d", reverseShift.anchorId)

        val appendedRange = updateArtifactMultiSelection(
            visibleIds,
            reverseShift.selectedIds,
            reverseShift.anchorId,
            "skill-a",
            ctrlPressed = true,
            shiftPressed = true,
        )
        assertEquals(visibleIds.toSet(), appendedRange.selectedIds)
        assertEquals("skill-d", appendedRange.anchorId)
    }

    /**
     * 从已选卡片开始拖动应携带全部选中制品并保持中央列表顺序；从未选卡片开始拖动只携带该项，
     * 防止搜索切换后残留的隐藏选择被意外加入项目。
     */
    @Test
    fun resolvesMultiArtifactDragPayloadFromDraggedSelectionState() {
        val artifacts = listOf(
            SyncCenterArtifactItem("skill-a", "A", ArtifactType.SKILL, 1),
            SyncCenterArtifactItem("skill-b", "B", ArtifactType.SKILL, 1),
            SyncCenterArtifactItem("skill-c", "C", ArtifactType.SKILL, 1),
        )

        val selectedPayload = resolveArtifactDragPayload(
            draggedArtifact = artifacts[2],
            allArtifacts = artifacts,
            selectedArtifactIds = setOf("skill-c", "skill-a"),
        )
        val unselectedPayload = resolveArtifactDragPayload(
            draggedArtifact = artifacts[1],
            allArtifacts = artifacts,
            selectedArtifactIds = setOf("skill-c", "skill-a"),
        )

        assertEquals(listOf("skill-a", "skill-c"), selectedPayload.map(SyncCenterArtifactItem::id))
        assertEquals(listOf("skill-b"), unselectedPayload.map(SyncCenterArtifactItem::id))
    }

    /** 点击已有且待更新的中央 Skill 时，应明确提示仍允许拖入并会生成更新操作。 */
    @Test
    fun explainsExistingOutdatedSubscriptionWhenArtifactIsClicked() {
        val project = project("project-1", "WMS")
        val subscription = subscriptionView(
            subscriptionId = "sub-codex",
            project = project,
            artifactId = "skill-1",
            artifactName = "java-code-review",
            tool = ToolType.CODEX,
        )
        val artifact = SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3)
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(artifact),
            subscriptionsByType = mapOf(ArtifactType.SKILL to listOf(subscription)),
            statesBySubscriptionId = mapOf("sub-codex" to SyncState.OUTDATED),
            mcpSummariesByArtifactId = emptyMap(),
        )

        val message = dragArtifactGuidance(artifact, listOf(project), snapshot)

        assertTrue(message.contains("仍允许继续拖入"))
        assertTrue(message.contains("计划会生成更新操作"))
    }

    /** 拖拽临时订阅在同步成功前不得出现在订阅管理快照或批量同步范围中。 */
    @Test
    fun hidesProvisionalDragSubscriptionFromSubscriptionManagement() {
        val project = project("project-1", "WMS")
        val codex = subscriptionView(
            subscriptionId = "existing-codex",
            project = project,
            artifactId = "skill-1",
            artifactName = "java-code-review",
            tool = ToolType.CODEX,
        )
        val cursorDraft = subscriptionView(
            subscriptionId = "draft-cursor",
            project = project,
            artifactId = "skill-1",
            artifactName = "java-code-review",
            tool = ToolType.CURSOR,
        )
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(
                SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3),
            ),
            subscriptionsByType = mapOf(ArtifactType.SKILL to listOf(codex, cursorDraft)),
            statesBySubscriptionId = mapOf(
                "existing-codex" to SyncState.IN_SYNC,
                "draft-cursor" to SyncState.MISSING,
            ),
            mcpSummariesByArtifactId = emptyMap(),
        )

        val visible = snapshot.withoutSubscriptions(setOf("draft-cursor"))

        assertEquals(listOf("existing-codex"), visible.subscriptions.map { it.subscription.id })
        assertFalse("draft-cursor" in visible.statesBySubscriptionId)
    }

    /**
     * 项目选择更新后，命中判断必须从“无项目”立即切换到当前项目；即使边界缓存仍含旧项目，也
     * 只能命中当前选择的新项目。
     *
     * 该回归样本同时锁定“选择项目后仍提示先选择项目”和“移除第一个项目、添加第二个项目后，
     * 拖拽仍显示第一个项目”两个修复边界。
     */
    @Test
    fun resolvesDropTargetOnlyFromCurrentProjectSelection() {
        val oldProject = project("old-project", "OLD")
        val newProject = project("new-project", "NEW")
        val bounds = mapOf(
            oldProject.id to Rect(left = 0f, top = 0f, right = 100f, bottom = 100f),
            newProject.id to Rect(left = 120f, top = 0f, right = 220f, bottom = 100f),
        )

        val beforeSelectionResult = resolveCurrentDropTarget(
            pointerInWindow = Offset(150f, 50f),
            selectedProjects = emptyList(),
            dropBounds = bounds,
        )
        val staleAreaResult = resolveCurrentDropTarget(
            pointerInWindow = Offset(50f, 50f),
            selectedProjects = listOf(newProject),
            dropBounds = bounds,
        )
        val currentAreaResult = resolveCurrentDropTarget(
            pointerInWindow = Offset(150f, 50f),
            selectedProjects = listOf(newProject),
            dropBounds = bounds,
        )

        assertEquals(null, beforeSelectionResult)
        assertEquals(null, staleAreaResult)
        assertEquals(newProject, currentAreaResult)
    }

    /**
     * 制品库新导入 MCP 后，页面激活前的旧快照不应完成定位；刷新得到新快照后必须能按 ID 和类型
     * 精确找到该制品，防止一次性跳转请求被旧缓存提前消费。
     */
    @Test
    fun resolvesArtifactNavigationFromRefreshedSnapshotOnly() {
        val importedMcp = SyncCenterArtifactItem(
            id = "mcp-new",
            name = "new-mcp-server",
            type = ArtifactType.MCP,
            catalogRevision = 1,
        )
        val staleSnapshot = SyncCenterV2Snapshot(
            projects = emptyList(),
            artifacts = emptyList(),
            subscriptionsByType = emptyMap(),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
        )
        val refreshedSnapshot = staleSnapshot.copy(artifacts = listOf(importedMcp))
        val request = ArtifactFocusAfterRefresh(importedMcp.id, ArtifactType.MCP)

        assertNull(resolveArtifactFocusAfterRefresh(staleSnapshot, request))
        assertEquals(importedMcp, resolveArtifactFocusAfterRefresh(refreshedSnapshot, request))
    }

    /**
     * Skill 快捷同步必须选择同名项目副本和已有订阅项目的并集，同时过滤已经移除的项目 ID。
     *
     * 该测试锁定“未订阅但已有 Skill 副本”不会漏选，以及扫描缓存残留不会让失效项目重新出现。
     */
    @Test
    fun selectsSkillCopiesAndSubscribedProjectsForArtifactNavigation() {
        val copyProject = project("copy-project", "COPY")
        val subscribedProject = project("subscribed-project", "SUBSCRIBED")
        val subscription = subscriptionView(
            subscriptionId = "sub-codex",
            project = subscribedProject,
            artifactId = "skill-1",
            artifactName = "java-code-review",
            tool = ToolType.CODEX,
        )
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(copyProject, subscribedProject),
            artifacts = listOf(
                SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3),
            ),
            subscriptionsByType = mapOf(ArtifactType.SKILL to listOf(subscription)),
            statesBySubscriptionId = mapOf("sub-codex" to SyncState.IN_SYNC),
            mcpSummariesByArtifactId = emptyMap(),
            skillCopyToolsByArtifactAndProject = mapOf(
                "skill-1" to mapOf(
                    copyProject.id to setOf(ToolType.CURSOR),
                    "removed-project" to setOf(ToolType.CODEX),
                ),
            ),
        )

        val selected = suggestedProjectIdsForArtifactNavigation(snapshot, "skill-1")

        assertEquals(setOf(copyProject.id, subscribedProject.id), selected)

        val assignments = suggestedDragAssignmentsForArtifactNavigation(snapshot, snapshot.artifacts.single())
        assertEquals(setOf(copyProject.id, subscribedProject.id), assignments.map(DragAssignment::projectId).toSet())
        assertEquals(
            setOf(ToolType.CURSOR),
            assignments.single { assignment -> assignment.projectId == copyProject.id }.targetTools,
        )
        val subscribedAssignment = assignments.single { assignment -> assignment.projectId == subscribedProject.id }
        assertEquals(setOf(ToolType.CODEX), subscribedAssignment.targetTools)
        assertEquals(mapOf(ToolType.CODEX to "sub-codex"), subscribedAssignment.subscriptionIdsByTool)
    }

    /**
     * 场景：同名中央 Skill 在两个项目中都有副本，用户从其中一个副本右键发起同步。
     * 预期：拖拽编排只选中右击项目并放入该 Skill，不得因同名副本把另一项目扩大进来。
     */
    @Test
    fun scopesProjectCopyNavigationDraftToRequestedProject() {
        val requestedProject = project("requested-project", "REQUESTED")
        val otherProject = project("other-project", "OTHER")
        val artifact = SyncCenterArtifactItem("skill-1", "java-code-review", ArtifactType.SKILL, 3)
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(requestedProject, otherProject),
            artifacts = listOf(artifact),
            subscriptionsByType = emptyMap(),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
            skillCopyToolsByArtifactAndProject = mapOf(
                artifact.id to mapOf(
                    requestedProject.id to setOf(ToolType.CODEX),
                    otherProject.id to setOf(ToolType.CURSOR),
                ),
            ),
        )

        val draft = freshArtifactNavigationDraft(
            snapshot = snapshot,
            artifact = artifact,
            requestedProjectId = requestedProject.id,
        )

        assertEquals(setOf(requestedProject.id), draft.selectedProjectIds)
        assertEquals(
            listOf(DragAssignment(requestedProject.id, artifact, setOf(ToolType.CODEX))),
            draft.assignments,
        )
        assertFalse(draft.userTargetSelected)
        assertTrue(draft.userAssignments.isEmpty())
    }

    /** 非 Skill 制品没有可用项目副本关系时，快捷同步仍应自动选择全部已有启用订阅项目。 */
    @Test
    fun selectsSubscribedProjectsForNonSkillArtifactNavigation() {
        val project = project("project-1", "WMS")
        val subscription = subscriptionView(
            subscriptionId = "sub-mcp",
            project = project,
            artifactId = "mcp-1",
            artifactName = "flux-db",
            tool = ToolType.CURSOR,
        )
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(SyncCenterArtifactItem("mcp-1", "flux-db", ArtifactType.MCP, 2)),
            subscriptionsByType = mapOf(ArtifactType.MCP to listOf(subscription)),
            statesBySubscriptionId = mapOf("sub-mcp" to SyncState.OUTDATED),
            mcpSummariesByArtifactId = emptyMap(),
        )

        assertEquals(setOf(project.id), suggestedProjectIdsForArtifactNavigation(snapshot, "mcp-1"))
        val assignment = suggestedDragAssignmentsForArtifactNavigation(snapshot, snapshot.artifacts.single()).single()
        assertEquals(setOf(ToolType.CURSOR), assignment.targetTools)
        assertEquals(mapOf(ToolType.CURSOR to "sub-mcp"), assignment.subscriptionIdsByTool)
        assertEquals(emptySet(), suggestedProjectIdsForArtifactNavigation(snapshot, "missing-artifact"))
    }

    /**
     * Rule 快捷同步需要把项目扫描到的同名工具与已有订阅合并，不能只恢复订阅项目。
     * 扫描关系不携带订阅 ID；已有订阅仍必须保留精确 ID，供生成计划时复用。
     */
    @Test
    fun mergesRuleProjectToolsAndSubscriptionsForArtifactNavigation() {
        val project = project("rule-project", "RULE")
        val artifact = SyncCenterArtifactItem("rule-1", "review", ArtifactType.RULE, 4)
        val subscription = subscriptionView(
            subscriptionId = "sub-rule-codex",
            project = project,
            artifactId = artifact.id,
            artifactName = artifact.name,
            tool = ToolType.CODEX,
        )
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(artifact),
            subscriptionsByType = mapOf(ArtifactType.RULE to listOf(subscription)),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
            ruleCopyToolsByArtifactAndProject = mapOf(
                artifact.id to mapOf(project.id to setOf(ToolType.CURSOR)),
            ),
        )

        val assignment = suggestedDragAssignmentsForArtifactNavigation(snapshot, artifact).single()

        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR), assignment.targetTools)
        assertEquals(mapOf(ToolType.CODEX to "sub-rule-codex"), assignment.subscriptionIdsByTool)
    }

    /**
     * 场景：同一个中央 MCP 同时存在于 Codex 用户级配置和两个项目现场，但 Cursor 用户级不存在。
     *
     * 预期：快捷同步自动选中 Codex 用户级目标，并把 MCP 放入同工具的项目卡片；仅有 Cursor 项目
     * 副本不能被猜测为用户已采用，也不能自动扩大本轮编排范围。
     */
    @Test
    fun createsMcpUserAndProjectDraftFromMatchingExistingUserTool() {
        val codexProject = project("codex-project", "CODEX")
        val cursorProject = project("cursor-project", "CURSOR")
        val artifact = SyncCenterArtifactItem("mcp-1", "flux-db", ArtifactType.MCP, 2)
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(codexProject, cursorProject),
            artifacts = listOf(artifact),
            subscriptionsByType = emptyMap(),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
            mcpCopyToolsByArtifactAndProject = mapOf(
                artifact.id to mapOf(
                    codexProject.id to setOf(ToolType.CODEX),
                    cursorProject.id to setOf(ToolType.CURSOR),
                ),
            ),
        )

        val draft = freshArtifactNavigationDraft(
            snapshot = snapshot,
            artifact = artifact,
            existingUserTools = setOf(ToolType.CODEX),
        )

        assertEquals(setOf(codexProject.id), draft.selectedProjectIds)
        assertTrue(draft.userTargetSelected)
        assertEquals(
            listOf(DragAssignment(codexProject.id, artifact, setOf(ToolType.CODEX))),
            draft.assignments,
        )
        assertEquals(listOf(UserDragAssignment(artifact, ToolType.CODEX)), draft.userAssignments)
    }

    /**
     * 场景：中央 Skill 已经同步到 Codex/Cursor 用户级目录，且项目中没有副本或长期订阅。
     * 预期：从制品库点击“同步”后仍自动选中“当前用户”，并精确恢复两个已存在工具；不能因为
     * Skill 没有项目卡片而退化为要求用户重新手动选择同步目标。
     */
    @Test
    fun restoresExistingSkillUserTargetsForArtifactNavigation() {
        val artifact = SyncCenterArtifactItem("skill-user", "code-review", ArtifactType.SKILL, 3)
        val snapshot = SyncCenterV2Snapshot(
            projects = emptyList(),
            artifacts = listOf(artifact),
            subscriptionsByType = emptyMap(),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
        )

        val draft = freshArtifactNavigationDraft(
            snapshot = snapshot,
            artifact = artifact,
            existingUserTools = setOf(ToolType.CODEX, ToolType.CURSOR),
        )

        assertTrue(draft.selectedProjectIds.isEmpty())
        assertTrue(draft.assignments.isEmpty())
        assertTrue(draft.userTargetSelected)
        assertEquals(
            listOf(
                UserDragAssignment(artifact, ToolType.CODEX),
                UserDragAssignment(artifact, ToolType.CURSOR),
            ),
            draft.userAssignments,
        )
    }

    /** 用户级 MCP 不存在时，未订阅的项目扫描副本不得被快捷同步静默加入编排。 */
    @Test
    fun ignoresUnsubscribedMcpProjectCopiesWithoutExistingUserTarget() {
        val project = project("project-1", "WMS")
        val artifact = SyncCenterArtifactItem("mcp-1", "flux-db", ArtifactType.MCP, 2)
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(project),
            artifacts = listOf(artifact),
            subscriptionsByType = emptyMap(),
            statesBySubscriptionId = emptyMap(),
            mcpSummariesByArtifactId = emptyMap(),
            mcpCopyToolsByArtifactAndProject = mapOf(
                artifact.id to mapOf(project.id to setOf(ToolType.CODEX)),
            ),
        )

        val draft = freshArtifactNavigationDraft(snapshot, artifact)

        assertTrue(draft.selectedProjectIds.isEmpty())
        assertTrue(draft.assignments.isEmpty())
        assertFalse(draft.userTargetSelected)
        assertTrue(draft.userAssignments.isEmpty())
    }

    /**
     * 场景：保留页面的上一次编排曾选择旧项目和旧制品，用户又从制品库同步另一条 MCP。
     * 预期：新导航草稿只包含当前 MCP 的订阅项目；旧项目即使仍有合法订阅，也不能被并集带入。
     */
    @Test
    fun createsFreshArtifactNavigationDraftWithoutPreviousArtifactProjects() {
        val oldProject = project("old-project", "OLD")
        val requestedProject = project("requested-project", "REQUESTED")
        val oldArtifact = SyncCenterArtifactItem("old-mcp", "old-server", ArtifactType.MCP, 1)
        val requestedArtifact = SyncCenterArtifactItem("requested-mcp", "requested-server", ArtifactType.MCP, 2)
        val snapshot = SyncCenterV2Snapshot(
            projects = listOf(oldProject, requestedProject),
            artifacts = listOf(oldArtifact, requestedArtifact),
            subscriptionsByType = mapOf(
                ArtifactType.MCP to listOf(
                    subscriptionView("old-sub", oldProject, oldArtifact.id, oldArtifact.name, ToolType.CODEX),
                    subscriptionView("requested-sub", requestedProject, requestedArtifact.id, requestedArtifact.name, ToolType.CURSOR),
                ),
            ),
            statesBySubscriptionId = mapOf("old-sub" to SyncState.IN_SYNC, "requested-sub" to SyncState.OUTDATED),
            mcpSummariesByArtifactId = emptyMap(),
        )

        val draft = freshArtifactNavigationDraft(snapshot, requestedArtifact)

        assertEquals(setOf(requestedProject.id), draft.selectedProjectIds)
        assertEquals(listOf(requestedProject.id), draft.assignments.map(DragAssignment::projectId))
        assertEquals(setOf(requestedArtifact.id), draft.assignments.map { assignment -> assignment.artifact.id }.toSet())
    }

    /** 未受管和硬冲突都不得随整份计划默认执行；前者等待逐卡授权，后者永久阻断。 */
    @Test
    fun unmanagedRequiresPerItemApprovalAndDoesNotReleaseHardConflict() {
        val plan = SyncPlan(
            id = "plan-1",
            projectId = "project-1",
            projectName = "WMS",
            createdAt = Instant.EPOCH,
            operations = listOf(
                skillOperation("safe", SyncOperationType.CREATE, SyncState.MISSING),
                skillOperation("unmanaged", SyncOperationType.CONFLICT, SyncState.UNMANAGED),
                skillOperation("hard", SyncOperationType.CONFLICT, SyncState.CONFLICT),
            ),
            warnings = emptyList(),
        )
        val bundle = MixedSyncPlanBundle(
            scopeLabel = "单项目",
            skillPlans = listOf(plan),
            mcpPlans = emptyList(),
            rulePlans = emptyList(),
        )

        val prepared = prepareMixedExecution(bundle, emptyMap())

        assertEquals(setOf("safe"), prepared.skillPlans.single().operations.map { it.subscriptionId }.toSet())
        assertFalse("hard" in prepared.unmanagedSkillSubscriptionIds)
        assertFalse("unmanaged" in prepared.unmanagedSkillSubscriptionIds)
        assertEquals(1, prepared.unapprovedOverwriteCount)
        assertEquals(1, prepared.blockedItemCount)
        assertTrue(prepared.confirmDeletes, "整份计划的最终确认应默认接受已展示的 Skill 删除 Diff")
    }

    /**
     * 场景：两个 Skill 分别是证据完整的本地修改和真实双边冲突，另一个只是无 Diff 证据的规划错误；
     * 用户对三者都尝试选择强制使用中央版本。
     * 预期：只有证据完整且订阅 ID 精确匹配的受管冲突进入执行集合，错误冲突继续保持阻断。
     */
    @Test
    fun releasesOnlyExplicitlyApprovedProvableSkillConflict() {
        val provableConflict = skillOperation("provable", SyncOperationType.CONFLICT, SyncState.CONFLICT).copy(
            targetHash = "b".repeat(64),
            baselineHash = "c".repeat(64),
            fileDiffs = listOf(
                FileDiff(
                    relativePath = "SKILL.md",
                    changeType = FileChangeType.MODIFY,
                    centralHash = "a".repeat(64),
                    targetHash = "b".repeat(64),
                ),
            ),
        )
        val provableLocalModified = provableConflict.copy(
            subscriptionId = "local-modified",
            state = SyncState.LOCAL_MODIFIED,
        )
        val unreadableConflict = skillOperation("unreadable", SyncOperationType.CONFLICT, SyncState.CONFLICT)
        val bundle = MixedSyncPlanBundle(
            scopeLabel = "单项目",
            skillPlans = listOf(
                SyncPlan(
                    id = "plan-force-conflict",
                    projectId = "project-1",
                    projectName = "WMS",
                    createdAt = Instant.EPOCH,
                    operations = listOf(provableConflict, provableLocalModified, unreadableConflict),
                    warnings = emptyList(),
                ),
            ),
            mcpPlans = emptyList(),
            rulePlans = emptyList(),
        )

        val prepared = prepareMixedExecution(
            bundle = bundle,
            mcpSummariesByArtifactId = emptyMap(),
            selectedItemKeys = setOf(
                projectItemKey(ArtifactType.SKILL, "provable"),
                projectItemKey(ArtifactType.SKILL, "local-modified"),
                projectItemKey(ArtifactType.SKILL, "unreadable"),
            ),
            approvedOverwriteItemKeys = setOf(
                projectItemKey(ArtifactType.SKILL, "provable"),
                projectItemKey(ArtifactType.SKILL, "local-modified"),
                projectItemKey(ArtifactType.SKILL, "unreadable"),
            ),
        )

        assertEquals(
            listOf("provable", "local-modified"),
            prepared.skillPlans.single().operations.map(SyncPlanOperation::subscriptionId),
        )
        assertEquals(setOf("provable", "local-modified"), prepared.conflictOverwriteSkillSubscriptionIds)
    }

    /**
     * 场景：目标目录不存在的 Skill 是正常 CREATE/MISSING，另两个 Skill 分别是证据完整的本地修改和
     * 双边冲突。
     * 预期：创建项绝不显示“强制覆盖项目 Skill”，两种可证明的受管冲突均显示该控件。
     */
    @Test
    fun showsConflictOverwriteControlOnlyForProvableExistingTarget() {
        val missing = skillOperation("missing", SyncOperationType.CREATE, SyncState.MISSING)
        val provableConflict = skillOperation("conflict", SyncOperationType.CONFLICT, SyncState.CONFLICT).copy(
            targetHash = "b".repeat(64),
            baselineHash = "c".repeat(64),
            fileDiffs = listOf(
                FileDiff(
                    relativePath = "SKILL.md",
                    changeType = FileChangeType.MODIFY,
                    centralHash = "a".repeat(64),
                    targetHash = "b".repeat(64),
                ),
            ),
        )
        val provableLocalModified = provableConflict.copy(
            subscriptionId = "local-modified",
            state = SyncState.LOCAL_MODIFIED,
        )

        assertEquals(MixedPlanExecutionMode.DIRECT, mixedPlanExecutionCapability(missing).mode)
        assertEquals(
            MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
            mixedPlanExecutionCapability(provableConflict).mode,
        )
        assertEquals(
            MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
            mixedPlanExecutionCapability(provableLocalModified).mode,
        )
    }

    /**
     * 三类项目协议必须使用同一执行资格语义：未受管可逐卡覆盖，MCP/Rule 受管冲突保持阻断，
     * 已同步项只展示而不执行。该测试直接锁定纯分类函数，避免颜色和准备阶段各写一套判断。
     */
    @Test
    fun classifiesSkillMcpAndRuleExecutionModesConsistently() {
        val inSyncSkill = skillOperation("skill-synced", SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
        val unmanagedMcp = mcpOperation("mcp-unmanaged", ToolType.CODEX).copy(
            operationType = SyncOperationType.CONFLICT,
            state = SyncState.UNMANAGED,
        )
        val modifiedMcp = unmanagedMcp.copy(subscriptionId = "mcp-modified", state = SyncState.LOCAL_MODIFIED)
        val unmanagedRule = ruleOperation("rule-unmanaged", ToolType.CURSOR).copy(
            operationType = SyncOperationType.CONFLICT,
            state = SyncState.UNMANAGED,
        )
        val modifiedRule = unmanagedRule.copy(subscriptionId = "rule-modified", state = SyncState.CONFLICT)

        assertEquals(MixedPlanExecutionMode.NO_ACTION, mixedPlanExecutionCapability(inSyncSkill).mode)
        assertEquals(
            MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
            mixedPlanExecutionCapability(unmanagedMcp, null).mode,
        )
        assertEquals(MixedPlanExecutionMode.BLOCKED, mixedPlanExecutionCapability(modifiedMcp, null).mode)
        assertEquals(
            MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
            mixedPlanExecutionCapability(unmanagedRule).mode,
        )
        assertEquals(MixedPlanExecutionMode.BLOCKED, mixedPlanExecutionCapability(modifiedRule).mode)
    }

    /**
     * Codex Guidance 正文没有变化，但 AGENTS.md 辅助入口 Hash 不同。
     * 预期：整项仍是黄色可执行修复，默认进入执行计划，不能被正文 NO_CHANGE 归为无需执行。
     */
    @Test
    fun treatsCodexAgentsOnlyChangeAsExecutableRuleRepair() {
        val operation = ruleOperation("codex-agents-repair", ToolType.CODEX).copy(
            operationType = SyncOperationType.NO_CHANGE,
            state = SyncState.IN_SYNC,
            targetHash = "b".repeat(64),
            baselineCentralHash = "a".repeat(64),
            baselineTargetHash = "b".repeat(64),
            managementMode = RuleTargetManagementMode.REFERENCED_GUIDANCE,
            containerHash = "c".repeat(64),
            desiredContainerHash = "d".repeat(64),
            manifestHash = "e".repeat(64),
            desiredManifestHash = "e".repeat(64),
        )
        val plan = RuleSyncPlan("project", "WMS", listOf(operation), emptyList())
        val bundle = MixedSyncPlanBundle("单项目", emptyList(), emptyList(), listOf(plan))

        val capability = mixedPlanExecutionCapability(operation)
        val defaults = defaultSelectedMixedPlanItemKeys(bundle)
        val prepared = prepareMixedExecution(bundle, emptyMap())

        assertTrue(operation.requiresReferencedBundleRepair())
        assertEquals(MixedPlanExecutionMode.DIRECT, capability.mode)
        assertEquals(setOf(projectItemKey(ArtifactType.RULE, operation.subscriptionId)), defaults)
        assertEquals(listOf(operation), prepared.rulePlans.single().operations)
        assertEquals(1, prepared.executionItemCount)
        assertEquals(0, prepared.noActionItemCount)
    }

    /**
     * Codex AGENTS 疑似入口被人工改写且 ref 缺失时，只能逐卡授权在文件末尾追加。
     * 默认选择和执行准备不得把它当成普通黄色修复；授权后必须携带独立 Rule 追加授权 ID。
     */
    @Test
    fun requiresPerCardApprovalForCodexAgentsAppendAfterManualContent() {
        val operation = ruleOperation("codex-agents-append", ToolType.CODEX).copy(
            operationType = SyncOperationType.NO_CHANGE,
            state = SyncState.IN_SYNC,
            managementMode = RuleTargetManagementMode.REFERENCED_GUIDANCE,
            containerHash = "c".repeat(64),
            desiredContainerHash = "d".repeat(64),
            manifestHash = "e".repeat(64),
            desiredManifestHash = "e".repeat(64),
            auxiliaryAppendApprovalRequired = true,
        )
        val bundle = MixedSyncPlanBundle(
            "单项目",
            emptyList(),
            emptyList(),
            listOf(RuleSyncPlan("project", "WMS", listOf(operation), emptyList())),
        )
        val key = projectItemKey(ArtifactType.RULE, operation.subscriptionId)

        val capability = mixedPlanExecutionCapability(operation)
        val defaults = defaultSelectedMixedPlanItemKeys(bundle)
        val unapproved = prepareMixedExecution(bundle, emptyMap(), selectedItemKeys = setOf(key))
        val approved = prepareMixedExecution(
            bundle,
            emptyMap(),
            selectedItemKeys = setOf(key),
            approvedOverwriteItemKeys = setOf(key),
        )

        assertEquals(MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL, capability.mode)
        assertTrue(capability.approvalLabel.orEmpty().contains("文件末尾追加"))
        assertTrue(defaults.isEmpty())
        assertTrue(unapproved.rulePlans.isEmpty())
        assertEquals(1, unapproved.unapprovedOverwriteCount)
        assertEquals(setOf(operation.subscriptionId), approved.agentsAppendRuleSubscriptionIds)
        assertEquals(listOf(operation), approved.rulePlans.single().operations)
    }

    /** 缺少 SecretRef 的 MCP 即使原始状态可创建，也必须显示为不可执行并从默认选择中排除。 */
    @Test
    fun blocksMcpWithMissingSecretFromDefaultSelection() {
        val operation = mcpOperation("mcp-secret", ToolType.CODEX)
        val summary = McpCentralArtifactSummary(
            artifact = CentralArtifact(
                id = operation.artifactId,
                namespace = ArtifactNamespace.LOCAL,
                type = ArtifactType.MCP,
                name = operation.artifactName,
                normalizedName = operation.artifactName,
                storageKey = operation.artifactName,
                activeVersionId = operation.activeVersionId,
                activeCatalogRevision = 1,
                activeContentHash = operation.centralHash,
                createdAt = Instant.EPOCH,
                updatedAt = Instant.EPOCH,
            ),
            transport = McpTransport.STDIO,
            secretRefKeys = listOf("API_TOKEN"),
            missingSecretRefKeys = listOf("API_TOKEN"),
            warnings = emptyList(),
        )
        val bundle = MixedSyncPlanBundle(
            scopeLabel = "MCP Secret",
            skillPlans = emptyList(),
            mcpPlans = listOf(McpSyncPlan("project", "WMS", listOf(operation), emptyList())),
            rulePlans = emptyList(),
        )

        val summaries = mapOf(operation.artifactId to summary)
        val capability = mixedPlanExecutionCapability(operation, summary)
        val defaults = defaultSelectedMixedPlanItemKeys(bundle, summaries)
        val prepared = prepareMixedExecution(bundle, summaries, selectedItemKeys = allMixedPlanItemKeys(bundle))

        assertEquals(MixedPlanExecutionMode.BLOCKED, capability.mode)
        assertTrue(defaults.isEmpty())
        assertTrue(prepared.mcpPlans.isEmpty())
        assertEquals(1, prepared.blockedItemCount)
    }

    /** 执行结果必须把显示、执行、写入和未执行原因拆开，零写入不得伪装成同步更新成功。 */
    @Test
    fun reportsNonExecutedItemsAndZeroWritesExplicitly() {
        val plan = SyncPlan(
            id = "summary-plan",
            projectId = "project",
            projectName = "WMS",
            createdAt = Instant.EPOCH,
            operations = listOf(
                skillOperation("safe", SyncOperationType.CREATE, SyncState.MISSING),
                skillOperation("unmanaged", SyncOperationType.CONFLICT, SyncState.UNMANAGED),
                skillOperation("blocked", SyncOperationType.CONFLICT, SyncState.CONFLICT),
                skillOperation("synced", SyncOperationType.NO_CHANGE, SyncState.IN_SYNC),
            ),
            warnings = emptyList(),
        )
        val bundle = MixedSyncPlanBundle("单项目", listOf(plan), emptyList(), emptyList())
        val prepared = prepareMixedExecution(bundle, emptyMap())

        val message = mixedExecutionCompletionMessage(
            prepared = prepared,
            successfulItemCount = 1,
            failureCount = 0,
            writtenItemCount = 0,
            scanSummary = "没有项目文件发生净变化，无需刷新扫描缓存。",
            modifiedUserTargetCount = 0,
        )

        assertTrue(message.contains("计划显示 4 项，实际执行 1 项"))
        assertTrue(message.contains("本次没有同步项产生文件写入"))
        assertTrue(message.contains("未授权高风险操作 1 项"))
        assertTrue(message.contains("不可执行 1 项"))
        assertTrue(message.contains("无需执行 1 项"))
    }

    /**
     * 同一中央制品重复拖入同一用户工具只能保留一项，不同工具必须保持独立目标。
     */
    @Test
    fun mergesUserTargetsWithoutCreatingSyntheticProjects() {
        val artifact = SyncCenterArtifactItem("skill-user", "review", ArtifactType.SKILL, 1)

        val merged = mergeUserDragAssignments(
            existing = listOf(UserDragAssignment(artifact, ToolType.CODEX)),
            incoming = listOf(
                UserDragAssignment(artifact, ToolType.CODEX),
                UserDragAssignment(artifact, ToolType.CURSOR),
            ),
        )

        assertEquals(2, merged.size)
        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR), merged.mapTo(linkedSetOf()) { it.targetTool })
    }

    /**
     * 场景：统一用户落点中的同一 Skill 原先选择 Codex/Cursor，用户二次编辑为 Claude。
     * 预期：只替换该 Skill 的完整工具集合，另一个 MCP 草稿保持不变，且不会生成项目身份。
     */
    @Test
    fun replacesToolsForOneArtifactInUnifiedUserTarget() {
        val skill = SyncCenterArtifactItem("skill-user", "review", ArtifactType.SKILL, 1)
        val mcp = SyncCenterArtifactItem("mcp-user", "github", ArtifactType.MCP, 2)
        val existing = listOf(
            UserDragAssignment(skill, ToolType.CODEX),
            UserDragAssignment(skill, ToolType.CURSOR),
            UserDragAssignment(mcp, ToolType.CODEX),
        )

        val replaced = replaceUserDragAssignmentTools(existing, skill.id, setOf(ToolType.CLAUDE))

        assertEquals(
            setOf(skill.id to ToolType.CLAUDE, mcp.id to ToolType.CODEX),
            replaced.mapTo(linkedSetOf()) { assignment -> assignment.artifact.id to assignment.targetTool },
        )
    }

    /**
     * 场景：用户把一批制品释放到项目 A，并勾选“应用到所有已选目标”。
     * 预期：范围展开到项目 A、项目 B 和当前用户；未勾选时仍只保留实际释放的项目 A。
     */
    @Test
    fun expandsDroppedArtifactsToEverySelectedTargetOnlyWhenConfirmed() {
        val projectA = project("project-a", "A")
        val projectB = project("project-b", "B")
        val selectedProjects = listOf(projectA, projectB)

        val primaryOnly = resolveDragTargetScope(
            primaryProjectId = projectA.id,
            selectedProjects = selectedProjects,
            userTargetSelected = true,
            applyToAllTargets = false,
        )
        val allTargets = resolveDragTargetScope(
            primaryProjectId = projectA.id,
            selectedProjects = selectedProjects,
            userTargetSelected = true,
            applyToAllTargets = true,
        )

        assertEquals(listOf(projectA), primaryOnly.projects)
        assertFalse(primaryOnly.includeCurrentUser)
        assertEquals(selectedProjects, allTargets.projects)
        assertTrue(allTargets.includeCurrentUser)
    }

    /** 用户级未受管目标必须逐卡授权；不支持的用户 Rule 即使被传入选择集合也不会被放行。 */
    @Test
    fun requiresApprovalForUnmanagedUserPlanAndStillFiltersUnsupportedProtocol() {
        val unmanagedSkill = CentralUserSyncPlan(
            artifactId = "skill-user",
            artifactName = "review",
            artifactType = ArtifactType.SKILL,
            targetTool = ToolType.CODEX,
            targetPath = Path.of("C:/Users/test/.codex/skills/review"),
            centralContentHash = "central",
            targetContentHash = "local",
            targetFileHash = "local",
            state = SyncState.UNMANAGED,
            operationType = SyncOperationType.CONFLICT,
            explanation = "需要接管",
        )
        val unsupportedRule = CentralUserSyncPlan(
            artifactId = "rule-user",
            artifactName = "rules",
            artifactType = ArtifactType.RULE,
            targetTool = ToolType.CURSOR,
            targetPath = null,
            centralContentHash = "central",
            targetContentHash = null,
            targetFileHash = null,
            state = SyncState.CONFLICT,
            operationType = SyncOperationType.CONFLICT,
            explanation = "协议不支持",
            executionSupported = false,
        )
        val bundle = MixedSyncPlanBundle(
            scopeLabel = "用户级",
            skillPlans = emptyList(),
            mcpPlans = emptyList(),
            rulePlans = emptyList(),
            userPlans = listOf(unmanagedSkill, unsupportedRule),
        )

        val unmanagedKey = MixedPlanItemKey(
            scope = MixedPlanItemScope.USER,
            artifactType = ArtifactType.SKILL,
            stableId = unmanagedSkill.artifactId,
            targetTool = unmanagedSkill.targetTool,
        )
        val defaultPrepared = prepareMixedExecution(bundle, emptyMap())
        val prepared = prepareMixedExecution(
            bundle = bundle,
            mcpSummariesByArtifactId = emptyMap(),
            selectedItemKeys = allMixedPlanItemKeys(bundle),
            approvedOverwriteItemKeys = setOf(unmanagedKey),
        )

        assertTrue(defaultPrepared.userPlans.isEmpty())
        assertEquals(1, defaultPrepared.unapprovedOverwriteCount)
        assertEquals(1, defaultPrepared.blockedItemCount)
        assertEquals(listOf(unmanagedSkill), prepared.userPlans)
        assertTrue(prepared.allowUserUnmanagedOverwrite)
    }

    /**
     * 同名同工具用户级配置必须让项目目标默认不勾选，但其它工具仍正常默认选择。
     *
     * 用户手工把 Codex 键重新加入选择集合后，安全过滤器应允许该项目级操作进入执行计划，证明
     * 提示不是永久阻断，而是用户明确“仍要增加项目级”的二次确认。
     */
    @Test
    fun defaultsProjectTargetOffWhenMatchingUserLevelConfigurationExists() {
        val codexOperation = skillOperation(
            subscriptionId = "sub-codex",
            operationType = SyncOperationType.CREATE,
            state = SyncState.MISSING,
            artifactName = "review",
            tool = ToolType.CODEX,
        )
        val cursorOperation = skillOperation(
            subscriptionId = "sub-cursor",
            operationType = SyncOperationType.CREATE,
            state = SyncState.MISSING,
            artifactName = "review",
            tool = ToolType.CURSOR,
        )
        val rawBundle = MixedSyncPlanBundle(
            scopeLabel = "单项目",
            skillPlans = listOf(
                SyncPlan(
                    id = "plan-user-level-warning",
                    projectId = "project-1",
                    projectName = "WMS",
                    createdAt = Instant.EPOCH,
                    operations = listOf(codexOperation, cursorOperation),
                    warnings = emptyList(),
                ),
            ),
            mcpPlans = emptyList(),
            rulePlans = emptyList(),
        )
        val userArtifact = UserConfigurationArtifact(
            name = "review",
            type = ArtifactType.SKILL,
            tools = setOf(ToolType.CODEX),
            path = Path.of("C:/Users/test/.codex/skills/review"),
            contentFingerprint = "user-hash",
            recognitionReason = "测试用户级 Skill",
        )
        val existingIds = findSubscriptionsWithUserLevelCounterpart(rawBundle, listOf(userArtifact))
        val bundle = rawBundle.copy(userLevelExistingSubscriptionIds = existingIds)

        val defaults = defaultSelectedMixedPlanItemKeys(bundle)
        val defaultPrepared = prepareMixedExecution(bundle, emptyMap(), selectedItemKeys = defaults)
        val forcedKeys = defaults + MixedPlanItemKey(
            scope = MixedPlanItemScope.PROJECT,
            artifactType = ArtifactType.SKILL,
            stableId = "sub-codex",
            targetTool = ToolType.CODEX,
        )
        val forcedPrepared = prepareMixedExecution(bundle, emptyMap(), selectedItemKeys = forcedKeys)

        assertEquals(setOf("sub-codex"), existingIds)
        assertEquals(listOf("sub-cursor"), defaultPrepared.skillPlans.single().operations.map { it.subscriptionId })
        assertEquals(
            setOf("sub-codex", "sub-cursor"),
            forcedPrepared.skillPlans.single().operations.mapTo(linkedSetOf()) { it.subscriptionId },
        )
    }

    /**
     * 三类项目计划都必须拆成单订阅执行单元，锁定“一个工具失败不连带另一个工具”的事务边界。
     *
     * 测试只验证纯模型拆分，不触碰文件系统；具体原子写入和回滚继续由三类执行服务各自测试覆盖。
     */
    @Test
    fun splitsSkillMcpAndRulePlansIntoSingleOperationUnits() {
        val skillPlan = SyncPlan(
            id = "skill-plan",
            projectId = "project-1",
            projectName = "WMS",
            createdAt = Instant.EPOCH,
            operations = listOf(
                skillOperation("skill-codex", SyncOperationType.CREATE, SyncState.MISSING),
                skillOperation("skill-cursor", SyncOperationType.CREATE, SyncState.MISSING),
            ),
            warnings = emptyList(),
        )
        val mcpPlan = McpSyncPlan(
            projectId = "project-1",
            projectName = "WMS",
            operations = listOf(mcpOperation("mcp-codex", ToolType.CODEX), mcpOperation("mcp-cursor", ToolType.CURSOR)),
            warnings = emptyList(),
        )
        val rulePlan = RuleSyncPlan(
            projectId = "project-1",
            projectName = "WMS",
            operations = listOf(ruleOperation("rule-codex", ToolType.CODEX), ruleOperation("rule-cursor", ToolType.CURSOR)),
            warnings = emptyList(),
        )

        val skillUnits = splitSkillPlansByOperation(listOf(skillPlan))
        val mcpUnits = splitMcpPlansByOperation(listOf(mcpPlan))
        val ruleUnits = splitRulePlansByOperation(listOf(rulePlan))

        assertEquals(listOf(1, 1), skillUnits.map { it.operations.size })
        assertEquals(listOf("skill-codex", "skill-cursor"), skillUnits.map { it.operations.single().subscriptionId })
        assertEquals(listOf(1, 1), mcpUnits.map { it.operations.size })
        assertEquals(listOf("mcp-codex", "mcp-cursor"), mcpUnits.map { it.operations.single().subscriptionId })
        assertEquals(listOf(1, 1), ruleUnits.map { it.operations.size })
        assertEquals(listOf("rule-codex", "rule-cursor"), ruleUnits.map { it.operations.single().subscriptionId })
    }

    /**
     * 场景：一次混合同步中 Skill 与用户级目标失败，MCP 和 Rule 已成功提交。
     * 预期：失败后保留确认窗时，内存计划只保留失败项；成功项不再携带旧 Hash 出现在可重试窗口中。
     */
    @Test
    fun retainsOnlyFailedItemsWhenKeepingDialogAfterExecutionFailure() {
        val failedUserPlan = CentralUserSyncPlan(
            artifactId = "user-skill",
            artifactName = "review",
            artifactType = ArtifactType.SKILL,
            targetTool = ToolType.CODEX,
            targetPath = Path.of("C:/Users/test/.codex/skills/review"),
            centralContentHash = "central",
            targetContentHash = null,
            targetFileHash = null,
            state = SyncState.MISSING,
            operationType = SyncOperationType.CREATE,
            explanation = "用户级缺失",
        )
        val successfulUserPlan = failedUserPlan.copy(
            artifactId = "user-rule",
            artifactType = ArtifactType.RULE,
            targetTool = ToolType.CURSOR,
        )
        val bundle = MixedSyncPlanBundle(
            scopeLabel = "混合同步",
            skillPlans = listOf(
                SyncPlan(
                    id = "skill-plan",
                    projectId = "project-1",
                    projectName = "WMS",
                    createdAt = Instant.EPOCH,
                    operations = listOf(
                        skillOperation("skill-failed", SyncOperationType.CREATE, SyncState.MISSING),
                        skillOperation("skill-success", SyncOperationType.CREATE, SyncState.MISSING),
                    ),
                    warnings = emptyList(),
                ),
            ),
            mcpPlans = listOf(
                McpSyncPlan(
                    projectId = "project-1",
                    projectName = "WMS",
                    operations = listOf(mcpOperation("mcp-success", ToolType.CODEX)),
                    warnings = emptyList(),
                ),
            ),
            rulePlans = listOf(
                RuleSyncPlan(
                    projectId = "project-1",
                    projectName = "WMS",
                    operations = listOf(ruleOperation("rule-success", ToolType.CURSOR)),
                    warnings = emptyList(),
                ),
            ),
            userPlans = listOf(failedUserPlan, successfulUserPlan),
            userLevelExistingSubscriptionIds = setOf("skill-failed", "skill-success"),
        )

        val retained = retainFailedMixedPlanItems(
            bundle = bundle,
            failedProjectSubscriptionIds = setOf("skill-failed"),
            failedUserTargets = setOf("user-skill" to ToolType.CODEX),
        )

        assertEquals(listOf("skill-failed"), retained.skillPlans.single().operations.map { it.subscriptionId })
        assertTrue(retained.mcpPlans.isEmpty())
        assertTrue(retained.rulePlans.isEmpty())
        assertEquals(listOf(failedUserPlan), retained.userPlans)
        assertEquals(setOf("skill-failed"), retained.userLevelExistingSubscriptionIds)
    }

    /** 逐项错误摘要必须同时保留协议、制品、项目和工具，不能只显示最后一次异常。 */
    @Test
    fun reportsEveryIsolatedFailureWithItsExactTarget() {
        val message = mixedExecutionFailureMessage(
            listOf(
                MixedExecutionFailure(ArtifactType.MCP, "flux-db", "WMS", ToolType.CODEX, "CLI 验证失败"),
                MixedExecutionFailure(ArtifactType.RULE, "review", "TMS", ToolType.CURSOR, "目标已变化"),
            ),
        ).orEmpty()

        assertTrue(message.contains("MCP flux-db → WMS · Codex：CLI 验证失败"))
        assertTrue(message.contains("Rule review → TMS · Cursor：目标已变化"))
        assertTrue(message.contains("其它已成功项不会回滚"))
    }

    /** 创建测试项目；路径只用于模型展示，不会在磁盘创建目录。 */
    private fun project(id: String, name: String): RegisteredProject = RegisteredProject(
        id = id,
        name = name,
        rootPath = Path.of("C:/fixtures/$name"),
        workspacePath = Path.of("C:/fixtures"),
        buildSystem = ProjectBuildSystem.GRADLE,
        tags = emptySet(),
        lastScannedAt = Instant.EPOCH,
        artifactCount = 0,
        issueCount = 0,
    )

    /** 创建工具级订阅展示行，供项目制品合并测试使用。 */
    private fun subscriptionView(
        subscriptionId: String,
        project: RegisteredProject,
        artifactId: String,
        artifactName: String,
        tool: ToolType,
    ): SubscriptionView = SubscriptionView(
        subscription = ArtifactSubscription(
            id = subscriptionId,
            projectId = project.id,
            artifactId = artifactId,
            targetTool = tool,
            targetRelativePath = ".agents/skills/$artifactName",
            enabled = true,
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH,
        ),
        projectName = project.name,
        artifactName = artifactName,
        activeCatalogRevision = 1,
        activeContentHash = "a".repeat(64),
    )

    /** 创建只包含状态判断所需字段的 Skill 操作，不执行任何文件 IO。 */
    private fun skillOperation(
        subscriptionId: String,
        operationType: SyncOperationType,
        state: SyncState,
        artifactName: String = subscriptionId,
        tool: ToolType = ToolType.CODEX,
    ): SyncPlanOperation = SyncPlanOperation(
        subscriptionId = subscriptionId,
        artifactId = "artifact-$subscriptionId",
        artifactName = artifactName,
        targetTool = tool,
        targetPath = Path.of("C:/fixtures/WMS/.agents/skills/$subscriptionId"),
        activeVersionId = "version-$subscriptionId",
        operationType = operationType,
        state = state,
        centralHash = "a".repeat(64),
        targetHash = null,
        baselineHash = null,
        fileDiffs = emptyList<FileDiff>(),
        warnings = emptyList(),
    )

    /** 构造项目级计划稳定键，避免测试通过订阅 ID 绕开协议与作用域隔离。 */
    private fun projectItemKey(
        artifactType: ArtifactType,
        subscriptionId: String,
        tool: ToolType = ToolType.CODEX,
    ): MixedPlanItemKey = MixedPlanItemKey(
        scope = MixedPlanItemScope.PROJECT,
        artifactType = artifactType,
        stableId = subscriptionId,
        targetTool = tool,
    )

    /** 创建只包含隔离拆分所需字段的 MCP 操作，不包含 Header、Token 或其它敏感值。 */
    private fun mcpOperation(subscriptionId: String, tool: ToolType): McpSyncPlanOperation =
        McpSyncPlanOperation(
            subscriptionId = subscriptionId,
            artifactId = "artifact-$subscriptionId",
            artifactName = subscriptionId,
            targetTool = tool,
            targetPath = Path.of("C:/fixtures/WMS/.mcp.json"),
            activeVersionId = "version-$subscriptionId",
            operationType = SyncOperationType.CREATE,
            state = SyncState.MISSING,
            centralHash = "a".repeat(64),
            targetFileHash = null,
            targetServerHash = null,
            baselineHash = null,
            differences = emptyList(),
            warnings = emptyList(),
        )

    /** 创建可执行的独立 Rule 操作，用于验证计划拆分边界，不生成或写入规则正文。 */
    private fun ruleOperation(subscriptionId: String, tool: ToolType): RuleSyncPlanOperation =
        RuleSyncPlanOperation(
            subscriptionId = subscriptionId,
            artifactId = "artifact-$subscriptionId",
            artifactName = subscriptionId,
            targetTool = tool,
            targetPath = Path.of("C:/fixtures/WMS/rules/$subscriptionId.md"),
            activeVersionId = "version-$subscriptionId",
            operationType = SyncOperationType.CREATE,
            state = SyncState.MISSING,
            centralHash = "a".repeat(64),
            desiredTargetHash = "b".repeat(64),
            targetHash = null,
            baselineCentralHash = null,
            baselineTargetHash = null,
            compatibility = RuleCompatibilityAssessment(allowed = true, warnings = emptyList()),
            warnings = emptyList(),
        )
}
