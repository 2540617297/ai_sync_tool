package com.ttxp.aisync.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.RuleSyncExecutionApproval
import com.ttxp.aisync.application.RuleSyncExecutionService
import com.ttxp.aisync.application.RuleDeploymentRemovalApproval
import com.ttxp.aisync.application.RuleProjectAgentsEditDraft
import com.ttxp.aisync.application.RuleProjectAgentsEditSnapshot
import com.ttxp.aisync.application.RuleProjectAgentsEditorService
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.RuleCentralArtifactSummary
import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.RuleContentDiff
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.ui.components.HashText
import com.ttxp.aisync.ui.projects.groupProjectsByWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RuleCardBorder = Color(0xFFE2E8F0)
/** Rule 同步树选中态跟随全局主题。 */
private val RuleSelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
private val RuleTreeHeaderBackground = Color(0xFFF8FAFC)
private val RuleSuccessText = Color(0xFF166534)
private val RulePendingText = Color(0xFFC2410C)
private val RuleConflictText = Color(0xFFB91C1C)

/**
 * Rule 同步中心完整纵向切片：中央勾选、项目树订阅、订阅删除、三端转换计划和安全执行。
 *
 * 订阅操作只写 SQLite，生成计划只读中央 `rule.json` 与目标文件；执行必须经过二次确认，并由
 * [RuleSyncExecutionService] 完成过期复核、持久化备份、严格原子安装、项目级回滚和中断恢复。
 */
@Composable
internal fun RuleSyncCenterContent(
    planningService: RuleSyncPlanningService,
    executionService: RuleSyncExecutionService,
    requestedArtifactId: String? = null,
    onArtifactRequestConsumed: () -> Unit = {},
) {
    var projects by remember { mutableStateOf<List<RegisteredProject>>(emptyList()) }
    var summaries by remember { mutableStateOf<List<RuleCentralArtifactSummary>>(emptyList()) }
    var subscriptions by remember { mutableStateOf<List<SubscriptionView>>(emptyList()) }
    var plans by remember { mutableStateOf<List<RuleSyncPlan>>(emptyList()) }
    var selectedArtifactId by remember { mutableStateOf<String?>(null) }
    var checkedArtifactIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 右侧“本次”复选只维护一次性订阅 ID 集合，不能隐式改变数据库中的 Rule 订阅。
    var selectedScopeSubscriptionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var planScopeLabel by remember { mutableStateOf("本次范围") }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingRemoval by remember { mutableStateOf<SubscriptionView?>(null) }
    var pendingDeploymentRemoval by remember { mutableStateOf<SubscriptionView?>(null) }
    var deploymentRemovalPlan by remember { mutableStateOf<RuleSyncPlan?>(null) }
    // 删除冲突下的 AGENTS 编辑会话不进入页面持久状态；取消删除即释放明文草稿。
    var projectAgentsEditSnapshot by remember { mutableStateOf<RuleProjectAgentsEditSnapshot?>(null) }
    var projectAgentsEditDraft by remember { mutableStateOf<RuleProjectAgentsEditDraft?>(null) }
    var pendingLegacyMigration by remember { mutableStateOf<SubscriptionView?>(null) }
    var legacyMigrationPlan by remember { mutableStateOf<RuleSyncPlan?>(null) }
    var showExecutionConfirmation by remember { mutableStateOf(false) }
    // Rule Diff 与 Skill 一致使用当前窗口拥有的二级 DialogWindow，关闭时不改变执行选择。
    var diffOperation by remember { mutableStateOf<RuleSyncPlanOperation?>(null) }
    // 页面保留后可能多次接收制品库导航；首次恢复和后续请求必须串行，避免旧快照覆盖新选择。
    var initialLoadCompleted by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val projectAgentsEditorService = remember(planningService) {
        RuleProjectAgentsEditorService(planningService)
    }

    /** 一次读取页面列表，刷新后旧计划立即失效，避免展示过期目标 Hash。 */
    suspend fun reload(preferredArtifactId: String? = selectedArtifactId) {
        val snapshot = withContext(Dispatchers.IO) {
            RuleCenterSnapshot(
                projects = planningService.listProjects(),
                summaries = planningService.listCentralRuleSummaries(),
                subscriptions = planningService.listSubscriptions(),
            )
        }
        projects = snapshot.projects
        summaries = snapshot.summaries
        subscriptions = snapshot.subscriptions
        selectedArtifactId = summaries.firstOrNull { it.artifact.id == preferredArtifactId }?.artifact?.id
            ?: summaries.firstOrNull()?.artifact?.id
        val activeIds = summaries.mapTo(hashSetOf()) { it.artifact.id }
        checkedArtifactIds = checkedArtifactIds.filterTo(linkedSetOf()) { it in activeIds }
    }

    /** 刷新中央 Rule 后应用一次性导航请求，并作废与旧选择关联的计划确认状态。 */
    suspend fun applyArtifactNavigationRequest(requestedId: String) {
        reload(requestedId)
        plans = emptyList()
        showExecutionConfirmation = false
        if (summaries.any { it.artifact.id == requestedId }) {
            selectedArtifactId = requestedId
            checkedArtifactIds = setOf(requestedId)
            errorMessage = null
        } else {
            errorMessage = "中央 Rule 已停用或移除，无法选择。"
        }
        onArtifactRequestConsumed()
    }

    LaunchedEffect(Unit) {
        runCatching {
            // RULE 恢复器只领取 RULE 作业；恢复结束后才允许用户生成或执行新计划。
            val recovered = withContext(Dispatchers.IO) { executionService.recoverInterruptedJobs() }
            requestedArtifactId?.let { applyArtifactNavigationRequest(it) } ?: reload()
            if (recovered.isNotEmpty()) statusMessage = "已检查 ${recovered.size} 个上次中断的 Rule 作业。"
        }.onFailure { error ->
            errorMessage = error.message ?: "加载 Rule 同步中心失败。"
            if (requestedArtifactId != null) onArtifactRequestConsumed()
        }
        initialLoadCompleted = true
    }

    LaunchedEffect(requestedArtifactId) {
        val requestedId = requestedArtifactId ?: return@LaunchedEffect
        if (!initialLoadCompleted) return@LaunchedEffect
        runCatching { applyArtifactNavigationRequest(requestedId) }
            .onFailure { error ->
                errorMessage = error.message ?: "加载指定 Rule 失败。"
                onArtifactRequestConsumed()
            }
    }

    val selectedSummary = summaries.firstOrNull { it.artifact.id == selectedArtifactId }
    val artifactFilter = resolveRuleArtifactFilter(checkedArtifactIds, selectedArtifactId)
    val visibleSubscriptions = subscriptions.filter { it.subscription.artifactId in artifactFilter }
    val visibleSubscriptionIds = visibleSubscriptions.mapTo(linkedSetOf()) { it.subscription.id }
    LaunchedEffect(visibleSubscriptionIds) {
        // 左侧 Rule 组合或持久订阅发生变化时默认选择全部可见关系，之后允许用户缩小单次范围。
        selectedScopeSubscriptionIds = visibleSubscriptionIds
    }
    val issueCount = plans.sumOf { plan ->
        plan.operations.count { it.state in setOf(SyncState.UNMANAGED, SyncState.LOCAL_MODIFIED, SyncState.CONFLICT) }
    }
    val hardBlockingOperations = plans.flatMap(RuleSyncPlan::operations).filter {
        it.state == SyncState.LOCAL_MODIFIED || it.state == SyncState.CONFLICT ||
            !it.compatibility.allowed || !it.executionSupported
    }
    val canExecute = plans.isNotEmpty() && hardBlockingOperations.isEmpty()

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RuleSummaryCard("项目", projects.size.toString(), Modifier.weight(1f))
            RuleSummaryCard("中央 Rule", summaries.size.toString(), Modifier.weight(1f))
            RuleSummaryCard("订阅", subscriptions.size.toString(), Modifier.weight(1f))
            RuleSummaryCard("待处理问题", issueCount.toString(), Modifier.weight(1f))
        }
        statusMessage?.let { Text(it, color = RuleSuccessText, fontSize = 12.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }

        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RuleCentralSelectionPanel(
                summaries = summaries,
                selectedArtifactId = selectedArtifactId,
                checkedArtifactIds = checkedArtifactIds,
                isBusy = isBusy,
                onSelected = { selectedArtifactId = it.artifact.id },
                onCheckedChange = { summary, checked ->
                    checkedArtifactIds = if (checked) checkedArtifactIds + summary.artifact.id else checkedArtifactIds - summary.artifact.id
                    if (checked) selectedArtifactId = summary.artifact.id
                },
                onSubscribeAll = { tool ->
                    val artifact = selectedSummary?.artifact ?: return@RuleCentralSelectionPanel
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) { planningService.subscribeAllProjects(artifact.id, tool) }
                        }.onSuccess { results ->
                            reload(artifact.id)
                            plans = emptyList()
                            statusMessage = "已为 ${results.size} 个项目订阅 ${artifact.name}（${tool.displayName}）；项目文件未修改。"
                        }.onFailure { error -> errorMessage = error.message ?: "批量订阅 Rule 失败。" }
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(0.27f).fillMaxHeight(),
            )
            RuleProjectSubscriptionPanel(
                projects = projects,
                selectedSummary = selectedSummary,
                subscriptions = subscriptions,
                isBusy = isBusy,
                onToggle = { project, tool, subscribed ->
                    val artifact = selectedSummary?.artifact ?: return@RuleProjectSubscriptionPanel
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) {
                                if (subscribed) planningService.unsubscribe(project.id, artifact.id, tool)
                                else planningService.subscribe(project.id, artifact.id, tool)
                            }
                        }.onSuccess {
                            reload(artifact.id)
                            plans = emptyList()
                            statusMessage = if (subscribed) "已取消 Rule 订阅；目标文件保留。" else "已建立 Rule 订阅；尚未写入项目。"
                        }.onFailure { error -> errorMessage = error.message ?: "更新 Rule 订阅失败。" }
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(0.40f).fillMaxHeight(),
            )
            SubscriptionScopePanel(
                artifactLabel = "Rule",
                subscriptions = visibleSubscriptions,
                selectedSubscriptionIds = selectedScopeSubscriptionIds,
                onSelectedSubscriptionIdsChange = { selectedScopeSubscriptionIds = it },
                isBusy = isBusy,
                onCancelSubscription = { pendingRemoval = it },
                onRemoveFromProject = { view ->
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) {
                                planningService.buildRemovalPlan(
                                    view.subscription.projectId,
                                    view.subscription.artifactId,
                                    view.subscription.targetTool,
                                )
                            }
                        }.onSuccess { generated ->
                            projectAgentsEditDraft = null
                            pendingDeploymentRemoval = view
                            deploymentRemovalPlan = generated
                        }.onFailure { error ->
                            errorMessage = error.message ?: "生成 Rule 移除预览失败。"
                        }
                        isBusy = false
                    }
                },
                onMigrateLegacy = { view ->
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) {
                                planningService.buildLegacyMigrationPlan(
                                    view.subscription.projectId,
                                    view.subscription.artifactId,
                                    view.subscription.targetTool,
                                )
                            }
                        }.onSuccess { generated ->
                            pendingLegacyMigration = view
                            legacyMigrationPlan = generated
                        }.onFailure { error ->
                            errorMessage = error.message ?: "生成旧 Rule 协议迁移预览失败。"
                        }
                        isBusy = false
                    }
                },
                onGenerateAll = {
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching { withContext(Dispatchers.IO) { planningService.buildAllPlans() } }
                            .onSuccess { generated ->
                                plans = generated
                                planScopeLabel = "全部订阅"
                                showExecutionConfirmation = generated.isNotEmpty()
                                statusMessage = if (generated.isEmpty()) "当前没有可生成的 Rule 计划。" else null
                            }
                            .onFailure { error -> errorMessage = error.message ?: "生成 Rule 计划失败。" }
                        isBusy = false
                    }
                },
                onGenerateCurrent = {
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) { planningService.buildPlans(selectedScopeSubscriptionIds) }
                        }.onSuccess { generated ->
                            plans = generated
                            planScopeLabel = "本次范围"
                            showExecutionConfirmation = generated.isNotEmpty()
                            statusMessage = if (generated.isEmpty()) "本次范围没有有效 Rule 订阅。" else null
                        }.onFailure { error -> errorMessage = error.message ?: "生成本次 Rule 计划失败。" }
                        isBusy = false
                    }
                },
                canGenerateAll = subscriptions.isNotEmpty(),
                modifier = Modifier.weight(0.33f).fillMaxHeight(),
            )
        }
    }

    pendingRemoval?.let { view ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) pendingRemoval = null },
            title = { Text("取消 Rule 订阅") },
            text = { Text("将删除 ${view.artifactName} → ${view.projectName}（${view.subscription.targetTool.displayName}）的订阅元数据和基线。项目 Rule 文件不会被删除。") },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = {
                        coroutineScope.launch {
                            isBusy = true
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    planningService.unsubscribe(view.subscription.projectId, view.subscription.artifactId, view.subscription.targetTool)
                                }
                            }.onSuccess {
                                pendingRemoval = null
                                reload(selectedArtifactId)
                                plans = emptyList()
                                statusMessage = "已删除 Rule 订阅；项目文件未修改。"
                            }.onFailure { error -> errorMessage = error.message ?: "删除 Rule 订阅失败。" }
                            isBusy = false
                        }
                    },
                ) { Text("仅取消订阅") }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("取消") } },
        )
    }

    pendingDeploymentRemoval?.takeIf { projectAgentsEditSnapshot == null }?.let { view ->
        val removalPlan = deploymentRemovalPlan
        val operation = removalPlan?.operations?.singleOrNull()
        val canRemove = operation?.executionSupported == true &&
            operation.state !in setOf(SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED)
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    pendingDeploymentRemoval = null
                    deploymentRemovalPlan = null
                    projectAgentsEditDraft = null
                }
            },
            title = { Text("从项目移除 Rule") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("${view.artifactName} → ${view.projectName}（${view.subscription.targetTool.displayName}）")
                    Text(
                        "将按目标协议删除该 Rule 的可信项目内容并取消订阅；中央制品、其它项目部署和项目自有内容不受影响。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    operation?.let { preview ->
                        Text("操作：${preview.operationType} / ${preview.state.displayName}", fontSize = 11.sp)
                        Text(preview.targetPath.toString(), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("当前入口", fontSize = 9.sp)
                            preview.containerHash?.let { HashText(it, visibleCharacters = 10, fontSize = 9.sp) }
                            Text("删除后", fontSize = 9.sp)
                            preview.desiredContainerHash?.let { HashText(it, visibleCharacters = 10, fontSize = 9.sp) }
                        }
                        preview.warnings.take(4).forEach { warning ->
                            Text("⚠ $warning", fontSize = 9.sp, color = RulePendingText)
                        }
                    }
                    if (!canRemove) {
                        Text(ruleRemovalBlockingMessage(operation), color = RuleConflictText, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && canRemove,
                    onClick = {
                        val confirmedPlan = removalPlan ?: return@Button
                        coroutineScope.launch {
                            isBusy = true
                            errorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    executionService.executeRemoval(
                                        confirmedPlan,
                                        RuleDeploymentRemovalApproval(projectAgentsEditDraft),
                                    )
                                }
                            }.onSuccess {
                                pendingDeploymentRemoval = null
                                deploymentRemovalPlan = null
                                projectAgentsEditDraft = null
                                reload(selectedArtifactId)
                                plans = emptyList()
                                statusMessage = "已从项目移除 Rule 受管区块并取消订阅。"
                            }.onFailure { error ->
                                errorMessage = error.message ?: "从项目移除 Rule 失败；执行器已恢复或保留恢复现场。"
                            }
                            isBusy = false
                        }
                    },
                ) { Text("确认移除") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (canEditAgentsForRuleRemoval(operation)) {
                        TextButton(
                            enabled = !isBusy,
                            onClick = {
                                coroutineScope.launch {
                                    isBusy = true
                                    errorMessage = null
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            projectAgentsEditorService.open(
                                                view.subscription.projectId,
                                                view.subscription.artifactId,
                                            )
                                        }
                                    }.onSuccess { snapshot -> projectAgentsEditSnapshot = snapshot }
                                        .onFailure { error ->
                                            errorMessage = error.message ?: "无法打开项目 AGENTS.md。"
                                        }
                                    isBusy = false
                                }
                            },
                        ) { Text("编辑 AGENTS.md") }
                    }
                    TextButton(
                        enabled = !isBusy,
                        onClick = {
                            pendingDeploymentRemoval = null
                            deploymentRemovalPlan = null
                            projectAgentsEditDraft = null
                        },
                    ) { Text("取消") }
                }
            },
        )
    }

    projectAgentsEditSnapshot?.let { snapshot ->
        RuleProjectAgentsEditorDialog(
            snapshot = snapshot,
            isBusy = isBusy,
            onDismiss = { projectAgentsEditSnapshot = null },
            onSave = { editedContent ->
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val draft = projectAgentsEditorService.stage(snapshot, editedContent)
                            val refreshedPlan = planningService.buildRemovalPlan(
                                snapshot.projectId,
                                snapshot.artifactId,
                                ToolType.CODEX,
                                draft,
                            )
                            draft to refreshedPlan
                        }
                    }.onSuccess { (draft, refreshedPlan) ->
                        projectAgentsEditSnapshot = null
                        projectAgentsEditDraft = draft
                        deploymentRemovalPlan = refreshedPlan
                        plans = emptyList()
                        statusMessage = "AGENTS.md 修改已暂存并重新检查；确认移除前项目文件未修改。"
                    }.onFailure { error ->
                        errorMessage = error.message ?: "暂存项目 AGENTS.md 修改失败。"
                    }
                    isBusy = false
                }
            },
        )
    }

    pendingLegacyMigration?.let { view ->
        val migrationPlan = legacyMigrationPlan
        val operation = migrationPlan?.operations?.singleOrNull()
        val canMigrate = operation?.executionSupported == true && operation.state == SyncState.OUTDATED
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    pendingLegacyMigration = null
                    legacyMigrationPlan = null
                }
            },
            title = { Text("迁移旧 Codex Rule 协议") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("${view.artifactName} → ${view.projectName}")
                    Text(
                        "当前整份 AGENTS.md 必须仍等于旧同步基线。确认后会将其替换为单个受管区块，并创建 manifest；中央 Rule 和订阅 ID 不变。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    operation?.let { preview ->
                        Text("操作：协议迁移 / ${preview.state.displayName}", fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("旧整文件", fontSize = 9.sp)
                            preview.containerHash?.let { HashText(it, visibleCharacters = 10, fontSize = 9.sp) }
                            Text("新受管文件", fontSize = 9.sp)
                            preview.desiredContainerHash?.let { HashText(it, visibleCharacters = 10, fontSize = 9.sp) }
                        }
                        preview.warnings.take(5).forEach { warning ->
                            Text("⚠ $warning", fontSize = 9.sp, color = RulePendingText)
                        }
                    }
                    if (!canMigrate) {
                        Text("无法证明 AGENTS.md 未被本地修改，迁移不会执行。", color = RuleConflictText, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && canMigrate,
                    onClick = {
                        val confirmedPlan = migrationPlan ?: return@Button
                        coroutineScope.launch {
                            isBusy = true
                            errorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) { executionService.executeLegacyMigration(confirmedPlan) }
                            }.onSuccess {
                                pendingLegacyMigration = null
                                legacyMigrationPlan = null
                                reload(selectedArtifactId)
                                plans = withContext(Dispatchers.IO) { planningService.buildAllPlans() }
                                statusMessage = "旧 Codex Rule 已迁移为受管区块协议。"
                            }.onFailure { error ->
                                errorMessage = error.message ?: "旧 Rule 协议迁移失败；执行器已恢复或保留恢复现场。"
                            }
                            isBusy = false
                        }
                    },
                ) { Text("确认迁移") }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        pendingLegacyMigration = null
                        legacyMigrationPlan = null
                    },
                ) { Text("取消") }
            },
        )
    }

    if (showExecutionConfirmation) {
        // 解析失败、兼容性阻断和硬冲突只用于解释风险；固定跳过后，其余 Rule 仍可安全执行。
        val executablePlans = plans.mapNotNull { plan ->
            val operations = plan.operations.filter { operation ->
                val operationSafe = operation.operationType != SyncOperationType.CONFLICT ||
                    operation.state == SyncState.UNMANAGED
                operation.executionSupported && operation.compatibility.allowed && operationSafe &&
                    !operation.auxiliaryAppendApprovalRequired
            }
            if (operations.isEmpty()) null else plan.copy(operations = operations)
        }
        val allOperations = plans.flatMap(RuleSyncPlan::operations)
        val blockedCount = allOperations.size - executablePlans.sumOf { it.operations.size }
        SyncPlanConfirmationWindow(
            artifactLabel = "Rule",
            scopeLabel = planScopeLabel,
            artifactCount = allOperations.map { it.artifactId }.distinct().size,
            subscriptionCount = allOperations.map { it.subscriptionId }.distinct().size,
            projectCount = plans.count { it.operations.isNotEmpty() },
            toolNames = allOperations.map { it.targetTool.displayName }.distinct().sorted().joinToString(" / "),
            metrics = listOf(
                SyncPlanMetric(
                    "可执行",
                    executablePlans.sumOf { plan -> plan.operations.size },
                    SyncSuccess,
                ),
                SyncPlanMetric("冲突", issueCount, SyncConflict),
                SyncPlanMetric("待创建", allOperations.count { it.state == SyncState.MISSING }, SyncPending),
                SyncPlanMetric("本地修改", allOperations.count { it.state == SyncState.LOCAL_MODIFIED }, SyncConflict),
            ),
            warning = if (blockedCount > 0) "存在 $blockedCount 条冲突或兼容性阻断操作，默认跳过。" else null,
            isBusy = isBusy,
            confirmEnabled = executablePlans.isNotEmpty(),
            onDismiss = { showExecutionConfirmation = false },
            onConfirm = {
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            executablePlans.forEach { plan ->
                                val approvedIds = plan.operations.filter { it.state == SyncState.UNMANAGED }
                                    .mapTo(linkedSetOf(), RuleSyncPlanOperation::subscriptionId)
                                executionService.execute(
                                    plan,
                                    RuleSyncExecutionApproval(
                                        unmanagedOverwriteSubscriptionIds = approvedIds,
                                    ),
                                )
                            }
                        }
                    }.onSuccess {
                        reload(selectedArtifactId)
                        plans = emptyList()
                        showExecutionConfirmation = false
                        statusMessage = "Rule 安全同步已完成，目标格式 Hash 与基线已校验。"
                    }.onFailure { error ->
                        // 失败不关闭窗口，用户仍可查看冲突与目标路径；执行器负责回滚或保留恢复现场。
                        errorMessage = error.message ?: "Rule 同步失败；执行器已回滚或保留人工恢复现场。"
                    }
                    isBusy = false
                }
            },
        ) {
            RulePlanPanel(
                plans = plans,
                modifier = Modifier.fillMaxSize(),
                onViewDiff = { operation -> diffOperation = operation },
            )
        }
        diffOperation?.let { operation ->
            RuleSyncDiffWindow(operation = operation, onDismiss = { diffOperation = null })
        }
    }
}

/** 页面一次刷新使用的不可变快照，避免部分列表先后覆盖造成选择错位。 */
private data class RuleCenterSnapshot(
    val projects: List<RegisteredProject>,
    val summaries: List<RuleCentralArtifactSummary>,
    val subscriptions: List<SubscriptionView>,
)

/** 复选优先；没有复选时回退当前高亮中央 Rule。 */
internal fun resolveRuleArtifactFilter(checkedIds: Set<String>, selectedId: String?): Set<String> = when {
    checkedIds.isNotEmpty() -> checkedIds
    selectedId != null -> setOf(selectedId)
    else -> emptySet()
}

@Composable
private fun RuleSummaryCard(label: String, value: String, modifier: Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(10.dp), color = Color.White, border = BorderStroke(1.dp, RuleCardBorder)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** 中央 Rule 选择与复选过滤；批量按钮使用 Codex/Cursor/Claude 完整名称。 */
@Composable
private fun RuleCentralSelectionPanel(
    summaries: List<RuleCentralArtifactSummary>,
    selectedArtifactId: String?,
    checkedArtifactIds: Set<String>,
    isBusy: Boolean,
    onSelected: (RuleCentralArtifactSummary) -> Unit,
    onCheckedChange: (RuleCentralArtifactSummary, Boolean) -> Unit,
    onSubscribeAll: (ToolType) -> Unit,
    modifier: Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    // 搜索不修改 Rule 复选状态，用户清空查询后仍能看到先前选择并继续生成本次计划。
    val filteredSummaries = summaries.filter { it.artifact.name.contains(searchQuery.trim(), ignoreCase = true) }
    RulePanel(modifier) {
        RulePanelTitle("选择中央 Rule")
        SyncSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            placeholder = "搜索 Rule 名称...",
        )
        if (summaries.isEmpty()) {
            RuleCenterMessage("中央库中没有 ACTIVE Rule。")
        } else {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(filteredSummaries, key = { it.artifact.id }) { summary ->
                    val selected = summary.artifact.id == selectedArtifactId
                    Row(
                        modifier = Modifier.fillMaxWidth().background(if (selected) RuleSelectedBackground else Color.Transparent)
                            .clickable { onSelected(summary) }.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = summary.artifact.id in checkedArtifactIds, onCheckedChange = { onCheckedChange(summary, it) })
                        Column(modifier = Modifier.weight(1f)) {
                            Text(summary.artifact.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${summary.sourceTool?.displayName ?: "未知"} · ${summary.overlaySummary}", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (summary.localOnly) Text("仅来源项目", fontSize = 9.sp, color = RuleConflictText)
                            summary.artifact.activeContentHash?.let { HashText(it, visibleCharacters = 8, fontSize = 9.sp) }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolType.entries.forEach { tool ->
                OutlinedButton(
                    enabled = !isBusy && selectedArtifactId != null,
                    onClick = { onSubscribeAll(tool) },
                    modifier = Modifier.weight(1f),
                ) { Text("${tool.displayName} 全部", fontSize = 8.sp) }
            }
        }
    }
}

/** 工作区/项目树；子项目仅缩进，不增加字母 L。 */
@Composable
private fun RuleProjectSubscriptionPanel(
    projects: List<RegisteredProject>,
    selectedSummary: RuleCentralArtifactSummary?,
    subscriptions: List<SubscriptionView>,
    isBusy: Boolean,
    onToggle: (RegisteredProject, ToolType, Boolean) -> Unit,
    modifier: Modifier,
) {
    val groups = remember(projects) { groupProjectsByWorkspace(projects) }
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }
    var matrixMode by remember { mutableStateOf(false) }
    val artifactId = selectedSummary?.artifact?.id
    val subscribedKeys = subscriptions.filter { it.subscription.artifactId == artifactId }
        .mapTo(hashSetOf()) { it.subscription.projectId to it.subscription.targetTool }
    RulePanel(modifier) {
        RulePanelTitle(selectedSummary?.let { "项目订阅：${it.artifact.name}" } ?: "项目订阅")
        ProjectSubscriptionViewToggle(matrixMode = matrixMode, onModeChange = { matrixMode = it })
        if (selectedSummary == null) {
            RuleCenterMessage("选择中央 Rule 后配置订阅。")
        } else {
            if (matrixMode) {
                ProjectSubscriptionMatrix(
                    projects = projects,
                    subscribedKeys = subscribedKeys,
                    disabledTools = emptySet(),
                    isBusy = isBusy,
                    onToggle = onToggle,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
            LazyColumn(Modifier.fillMaxSize()) {
                groups.forEach { group ->
                    item(key = "workspace:${group.workspaceKey}") {
                        val expanded = expandedGroups[group.workspaceKey] != false
                        Row(
                            modifier = Modifier.fillMaxWidth().background(RuleTreeHeaderBackground)
                                .clickable { expandedGroups[group.workspaceKey] = !expanded }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (expanded) "▼" else "▶", fontSize = 10.sp)
                            Column(modifier = Modifier.weight(1f).padding(start = 7.dp)) {
                                Text(group.workspacePath.fileName?.toString() ?: group.workspacePath.toString(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Text(group.workspacePath.toString(), fontSize = 8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("${group.projects.size} 项", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (expandedGroups[group.workspaceKey] != false) {
                        items(group.projects, key = RegisteredProject::id) { project ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(project.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(project.rootPath.toString(), fontSize = 8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                ToolType.entries.forEach { tool ->
                                    val subscribed = (project.id to tool) in subscribedKeys
                                    OutlinedButton(enabled = !isBusy, onClick = { onToggle(project, tool, subscribed) }) {
                                        Text(if (subscribed) "✓ ${tool.displayName}" else tool.displayName, fontSize = 9.sp, color = if (subscribed) RuleSuccessText else MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/** 从左到右展示 Rule 到项目目标的订阅，并明确分离取消订阅与受管区块移除。 */
@Composable
private fun RuleSubscriptionListPanel(
    subscriptions: List<SubscriptionView>,
    isBusy: Boolean,
    onDelete: (SubscriptionView) -> Unit,
    onRemoveFromProject: (SubscriptionView) -> Unit,
    onMigrateLegacy: (SubscriptionView) -> Unit,
    modifier: Modifier,
) {
    RulePanel(modifier) {
        RulePanelTitle("当前订阅（${subscriptions.size}）")
        if (subscriptions.isEmpty()) {
            RuleCenterMessage("当前过滤范围没有 Rule 订阅。")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(subscriptions, key = { it.subscription.id }) { view ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${view.artifactName} → ${view.projectName}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text("${view.subscription.targetTool.displayName} · ${view.subscription.targetRelativePath}", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            if (view.subscription.targetTool == ToolType.CODEX) {
                                TextButton(enabled = !isBusy, onClick = { onMigrateLegacy(view) }) {
                                    Text("协议迁移", fontSize = 9.sp)
                                }
                            }
                            TextButton(enabled = !isBusy, onClick = { onRemoveFromProject(view) }) {
                                Text("从项目移除", fontSize = 9.sp, color = MaterialTheme.colorScheme.error)
                            }
                            TextButton(enabled = !isBusy, onClick = { onDelete(view) }) {
                                Text("取消订阅", fontSize = 9.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Rule 项目计划列表；只展示安全摘要、Hash 和最多三条警告，不展示完整规则正文。
 *
 * 选择参数仅在混合二次确认窗启用；“×”表示本次不处理该 Rule，不会删除真实项目 Rule 或订阅。
 */
@Composable
internal fun RulePlanPanel(
    plans: List<RuleSyncPlan>,
    modifier: Modifier,
    selectedSubscriptionIds: Set<String>? = null,
    userLevelExistingSubscriptionIds: Set<String> = emptySet(),
    selectionEnabled: Boolean = true,
    onSelectionChange: ((RuleSyncPlanOperation, Boolean) -> Unit)? = null,
    onRemove: ((RuleSyncPlanOperation) -> Unit)? = null,
    onViewDiff: ((RuleSyncPlanOperation) -> Unit)? = null,
) {
    Column(modifier) {
        if (plans.isEmpty()) {
            RuleCenterMessage("请返回订阅关系面板重新生成 Rule 同步计划。")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(plans, key = RuleSyncPlan::projectId) { plan ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${plan.projectName} · ${plan.operations.size} 项操作", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        // Composable 调用必须处于组合上下文，不能把函数引用交给普通集合回调。
                        plan.operations.forEach { operation ->
                            RuleOperationPreview(
                                operation = operation,
                                selected = selectedSubscriptionIds?.contains(operation.subscriptionId),
                                userLevelExists = operation.subscriptionId in userLevelExistingSubscriptionIds,
                                selectionEnabled = selectionEnabled,
                                onSelectionChange = onSelectionChange,
                                onRemove = onRemove,
                                onViewDiff = onViewDiff,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 单条 Rule 计划预览；目标 canonical/文件 Hash 分开显示，并可选展示二次确认控件。 */
@Composable
private fun RuleOperationPreview(
    operation: RuleSyncPlanOperation,
    selected: Boolean?,
    userLevelExists: Boolean,
    selectionEnabled: Boolean,
    onSelectionChange: ((RuleSyncPlanOperation, Boolean) -> Unit)?,
    onRemove: ((RuleSyncPlanOperation) -> Unit)?,
    onViewDiff: ((RuleSyncPlanOperation) -> Unit)?,
) {
    val stateColor = when (operation.state) {
        SyncState.IN_SYNC -> RuleSuccessText
        SyncState.OUTDATED, SyncState.MISSING -> RulePendingText
        SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED -> RuleConflictText
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (userLevelExists) UserLevelExistingCardBackground else Color(0xFFF8FAFC),
        border = BorderStroke(
            width = if (userLevelExists) 2.dp else 1.dp,
            color = if (userLevelExists) UserLevelExistingBorder else RuleCardBorder,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selected != null && onSelectionChange != null) {
                    Checkbox(
                        checked = selected,
                        enabled = selectionEnabled,
                        onCheckedChange = { checked -> onSelectionChange(operation, checked) },
                    )
                }
                Text(
                    "${operation.artifactName} → ${operation.targetTool.displayName}",
                    modifier = Modifier.weight(1f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (userLevelExists) {
                    UserLevelExistingBadge()
                }
                Text("${operation.operationType} / ${operation.state.displayName}", fontSize = 10.sp, color = stateColor)
                if (onRemove != null) {
                    TextButton(
                        enabled = selectionEnabled,
                        onClick = { onRemove(operation) },
                    ) {
                        Text("×", color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                    }
                }
            }
            if (userLevelExists) {
                UserLevelExistingNotice(operation.targetTool)
            }
            Text(operation.targetPath.toString(), fontSize = 8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when (operation.managementMode) {
                    com.ttxp.aisync.domain.RuleTargetManagementMode.MANAGED_BLOCK -> "受管区块 · 共享入口文件"
                    com.ttxp.aisync.domain.RuleTargetManagementMode.REFERENCED_GUIDANCE ->
                        "Codex Guidance · AGENTS 辅助引用"
                    com.ttxp.aisync.domain.RuleTargetManagementMode.INDEPENDENT_FILE -> "独立 Rule 文件"
                },
                fontSize = 8.sp,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("中央", fontSize = 9.sp)
                HashText(operation.centralHash, visibleCharacters = 9, fontSize = 9.sp)
                Text("目标格式", fontSize = 9.sp)
                if (operation.desiredTargetHash.isNotEmpty()) HashText(operation.desiredTargetHash, visibleCharacters = 9, fontSize = 9.sp) else Text("不可生成", fontSize = 9.sp, color = RuleConflictText)
                operation.containerHash?.let {
                    Text("入口文件", fontSize = 9.sp)
                    HashText(it, visibleCharacters = 9, fontSize = 9.sp)
                }
            }
            val diffSummaries = buildList {
                operation.contentDiff?.let { add("正文：${ruleContentDiffSummary(it)}") }
                operation.auxiliaryContainerDiff?.let { add("AGENTS.md：${ruleContentDiffSummary(it)}") }
            }
            if (diffSummaries.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        diffSummaries.joinToString("  |  "),
                        modifier = Modifier.weight(1f),
                        fontSize = 8.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (onViewDiff != null) {
                        TextButton(onClick = { onViewDiff(operation) }) { Text("查看 Diff", fontSize = 9.sp) }
                    }
                }
            }
            operation.warnings.take(3).forEach { warning -> Text("⚠ $warning", fontSize = 8.sp, color = RulePendingText) }
        }
    }
}

/** 计划卡片只保留差异摘要，完整逐行内容统一进入二级 Diff 窗口。 */
private fun ruleContentDiffSummary(diff: RuleContentDiff): String {
    val changeLabel = when (diff.changeType) {
        RuleContentChangeType.CREATE -> "新增正文"
        RuleContentChangeType.UPDATE -> "更新正文"
        RuleContentChangeType.DELETE -> "删除正文"
        RuleContentChangeType.NO_CHANGE -> "正文无变化"
    }
    val countLabel = if (diff.addedLineCount != null && diff.removedLineCount != null) {
        "+${diff.addedLineCount} / -${diff.removedLineCount} 行"
    } else {
        "逐行统计不可用"
    }
    return "内容变化 · $changeLabel · $countLabel"
}

@Composable
private fun RulePanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier, shape = RoundedCornerShape(11.dp), color = Color.White, border = BorderStroke(1.dp, RuleCardBorder)) {
        Column(content = content)
    }
}

@Composable
private fun RulePanelTitle(text: String) {
    Text(text, modifier = Modifier.padding(12.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
}

@Composable
private fun ColumnScope.RuleCenterMessage(text: String) {
    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
