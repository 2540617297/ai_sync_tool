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
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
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
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.application.SyncExecutionService
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.SyncJob
import com.ttxp.aisync.domain.SyncExecutionApproval
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.isEligibleConflictOverwrite
import com.ttxp.aisync.ui.components.HashText
import com.ttxp.aisync.ui.projects.groupProjectsByWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 卡片描边颜色，与项目和制品库页面保持一致。 */
private val CardBorder = Color(0xFFE2E8F0)

/** 当前选中制品的浅蓝背景。 */
/** Skill 同步树选中态跟随全局主题。 */
private val SelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer

/** 项目订阅树的工作区标题背景，用于区分一级工作区节点和二级项目节点。 */
private val TreeHeaderBackground = Color(0xFFF8FAFC)

/** 安全或成功状态颜色。 */
private val SuccessText = Color(0xFF166534)

/** 冲突和高风险状态颜色。 */
private val ConflictText = Color(0xFFB91C1C)

/** 待创建或待更新状态颜色。 */
private val PendingText = Color(0xFFC2410C)

/**
 * 展示 Skill 订阅管理、同步计划和经用户确认的安全执行入口。
 *
 * @param service 订阅和计划应用服务。所有阻塞数据库与文件 Hash 操作都切换到 IO 调度器。
 * @param executionService 真实写入服务；内部强制执行二次校验、备份、原子替换和回滚。
 * @param requestedArtifactId 制品库右键“同步”带入的一次性中央制品 ID；允许为空。
 * @param onArtifactRequestConsumed 请求成功应用到选中和勾选状态后的回调，用于清除根页面导航参数。
 */
/*
 * Compose 新手提示：与其它两个页面一样，下面的 `var xxx by remember { mutableStateOf(...) }`
 * 都是驱动界面刷新的“状态”；一旦被重新赋值，Compose 会自动重新绘制读取过它们的部分界面。
 * 本页面的核心心智模型是“订阅是意图，计划是只读预览”：用户先在“项目订阅”面板勾选
 * 哪些项目应该同步哪个中央 Skill（写入 subscription 表），再在右侧选择本次订阅范围并生成计划，
 * 服务会实时对比中央内容和目标项目现状，计算出一份完全只读的 [SyncPlan] 供用户查看，
 * 用户确认后才把计划交给 [SyncExecutionService]；页面本身不直接操作文件系统，也不能绕过执行器复核。
 */
@Composable
internal fun SkillSyncCenterContent(
    service: SyncPlanningService,
    executionService: SyncExecutionService,
    requestedArtifactId: String? = null,
    onArtifactRequestConsumed: () -> Unit = {},
) {
    // 全部已登记项目，驱动“项目订阅”面板的行列表。
    var projects by remember { mutableStateOf<List<RegisteredProject>>(emptyList()) }
    // local 命名空间下已导入的中央制品，驱动“选择中央 Skill”面板。
    var artifacts by remember { mutableStateOf<List<CentralArtifact>>(emptyList()) }
    // 当前全部订阅关系（项目 × 制品 × 目标工具），驱动订阅开关高亮和右侧订阅列表。
    var subscriptions by remember { mutableStateOf<List<SubscriptionView>>(emptyList()) }
    // 最近一次“生成本次/全部同步计划”的只读结果；订阅发生变化后主动清空，避免执行过期计划。
    var plans by remember { mutableStateOf<List<SyncPlan>>(emptyList()) }
    // “选择中央 Skill”面板当前选中的制品 ID，决定“项目订阅”面板具体针对哪个制品操作。
    var selectedArtifactId by remember { mutableStateOf<String?>(null) }
    // 复选集合用于右侧“当前订阅”的多 Skill 过滤；空集合时回退到当前高亮选择。
    var checkedArtifactIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 本次范围只保存订阅 ID，不修改 SQLite；生成计划和执行前复核都使用这组稳定边界。
    var selectedScopeSubscriptionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 计划窗口明确标记来源，防止用户把“全部订阅”误认为右侧当前勾选范围。
    var planScopeLabel by remember { mutableStateOf("本次范围") }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // 生成计划后立即打开独立只读确认窗；只有窗内二次确认才会进入真实执行器。
    var showExecutionConfirmation by remember { mutableStateOf(false) }
    // 当前等待用户确认删除的订阅；删除只影响应用元数据和基线，不删除项目内已同步的 Skill。
    var pendingSubscriptionRemoval by remember { mutableStateOf<SubscriptionView?>(null) }
    var recentJobs by remember { mutableStateOf<List<SyncJob>>(emptyList()) }
    // 区分首次加载与缓存页面收到的后续制品库请求，避免两个 LaunchedEffect 并发 reload 后互相覆盖选择。
    var initialLoadCompleted by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    /**
     * 从 SQLite 重新加载列表。计划不会自动复用，因为目标目录可能已经发生变化。
     *
     * @param preferredArtifactId 操作完成后希望保持选中的制品 ID；不存在时回退到第一个。
     */
    suspend fun reload(preferredArtifactId: String? = selectedArtifactId) {
        val snapshot = withContext(Dispatchers.IO) {
            Triple(service.listProjects(), service.listLocalArtifacts(), service.listSubscriptions())
        }
        projects = snapshot.first
        artifacts = snapshot.second
        subscriptions = snapshot.third
        recentJobs = withContext(Dispatchers.IO) { executionService.listRecentJobs(5) }
        selectedArtifactId = artifacts.firstOrNull { it.id == preferredArtifactId }?.id ?: artifacts.firstOrNull()?.id
        val availableIds = artifacts.mapTo(hashSetOf(), CentralArtifact::id)
        // 中央制品停用或移除后清理过期勾选，避免右侧因为不可见 ID 被过滤为空。
        checkedArtifactIds = checkedArtifactIds.filterTo(linkedSetOf()) { it in availableIds }
    }

    /**
     * 应用制品库发来的明确 Skill 导航意图。
     *
     * 缓存页面可能仍持有旧计划，因此必须先刷新中央列表，再替换单 Skill 选择并关闭旧确认窗；
     * 本方法不创建订阅也不执行同步。请求无论找到目标与否都会被消费，避免以后普通侧栏返回时重放。
     */
    suspend fun applyArtifactNavigationRequest(requestedId: String) {
        reload(requestedId)
        plans = emptyList()
        showExecutionConfirmation = false
        if (artifacts.any { it.id == requestedId }) {
            selectedArtifactId = requestedId
            checkedArtifactIds = setOf(requestedId)
            errorMessage = null
        } else {
            errorMessage = "制品已停用或移除，无法在同步中心选择。"
        }
        onArtifactRequestConsumed()
    }

    LaunchedEffect(Unit) {
        runCatching {
            // 进入同步中心时先处理上次进程异常中断的日志；恢复完成后再读取计划和历史状态。
            val recovered = withContext(Dispatchers.IO) { executionService.recoverInterruptedJobs() }
            requestedArtifactId?.let { applyArtifactNavigationRequest(it) } ?: reload()
            if (recovered.isNotEmpty()) {
                val manualCount = recovered.count { it.job.status == com.ttxp.aisync.domain.SyncJobStatus.RECOVERY_REQUIRED }
                statusMessage = if (manualCount == 0) {
                    "已检查并恢复 ${recovered.size} 个上次中断的同步作业。"
                } else {
                    "发现 $manualCount 个作业需要人工恢复，请查看执行日志和保留的 rollback/备份路径。"
                }
            }
        }
            .onFailure { error ->
                errorMessage = error.message ?: "加载同步中心失败。"
                // 数据库读取失败时也必须清除一次性请求，否则相同 ID 的下一次导航不会产生状态变化。
                if (requestedArtifactId != null) onArtifactRequestConsumed()
            }
        initialLoadCompleted = true
    }

    LaunchedEffect(requestedArtifactId) {
        val requestedId = requestedArtifactId ?: return@LaunchedEffect
        // 首次请求由上面的恢复流程串行处理；只有页面已经缓存后到达的新请求才走这里。
        if (!initialLoadCompleted) return@LaunchedEffect
        runCatching { applyArtifactNavigationRequest(requestedId) }
            .onFailure { error ->
                errorMessage = error.message ?: "加载指定 Skill 失败。"
                onArtifactRequestConsumed()
            }
    }

    val selectedArtifact = artifacts.firstOrNull { it.id == selectedArtifactId }
    val visibleSubscriptions = remember(subscriptions, checkedArtifactIds, selectedArtifactId) {
        val artifactFilter = resolveSubscriptionArtifactFilter(checkedArtifactIds, selectedArtifactId)
        subscriptions.filter { it.subscription.artifactId in artifactFilter }
    }
    val visibleSubscriptionIds = visibleSubscriptions.mapTo(linkedSetOf()) { it.subscription.id }
    LaunchedEffect(visibleSubscriptionIds) {
        // 左侧制品范围或持久订阅变化时默认纳入当前可见订阅；用户随后取消单条勾选不会触发此 Effect。
        selectedScopeSubscriptionIds = visibleSubscriptionIds
    }
    val conflictCount = plans.sumOf { plan ->
        plan.operations.count { it.operationType == SyncOperationType.CONFLICT }
    }
    val unmanagedConflictCount = plans.sumOf { plan ->
        plan.operations.count { it.operationType == SyncOperationType.CONFLICT && it.state == SyncState.UNMANAGED }
    }
    // LOCAL_MODIFIED、双边 CONFLICT 和读取失败会留在预览中解释原因，但执行时固定跳过。

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SummaryCard("项目", projects.size.toString(), Modifier.weight(1f))
            SummaryCard("中央 Skill", artifacts.size.toString(), Modifier.weight(1f))
            SummaryCard("订阅", subscriptions.size.toString(), Modifier.weight(1f))
            SummaryCard("计划冲突", conflictCount.toString(), Modifier.weight(1f))
        }

        statusMessage?.let { Text(it, color = SuccessText, fontSize = 13.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }

        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ArtifactSelectionPanel(
                artifacts = artifacts,
                selectedArtifactId = selectedArtifactId,
                checkedArtifactIds = checkedArtifactIds,
                onSelected = { selectedArtifactId = it.id },
                onCheckedChange = { artifact, checked ->
                    checkedArtifactIds = if (checked) {
                        checkedArtifactIds + artifact.id
                    } else {
                        checkedArtifactIds - artifact.id
                    }
                    // 勾选也代表用户准备查看/操作该 Skill；切换当前项可让中间项目树立即对应它。
                    if (checked) selectedArtifactId = artifact.id
                },
                onSubscribeAll = { tool ->
                    val artifact = selectedArtifact ?: return@ArtifactSelectionPanel
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) { service.subscribeAllProjects(artifact.id, tool) }
                        }.onSuccess { results ->
                            reload(artifact.id)
                            plans = emptyList()
                            statusMessage = "已为 ${results.size} 个项目订阅 ${artifact.name}（${tool.displayName}）。"
                        }.onFailure { error -> errorMessage = error.message ?: "批量订阅失败。" }
                        isBusy = false
                    }
                },
                isBusy = isBusy,
                modifier = Modifier.weight(0.27f).fillMaxHeight(),
            )

            ProjectSubscriptionPanel(
                projects = projects,
                artifact = selectedArtifact,
                subscriptions = subscriptions,
                isBusy = isBusy,
                onToggle = { project, tool, subscribed ->
                    val artifact = selectedArtifact ?: return@ProjectSubscriptionPanel
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) {
                                if (subscribed) {
                                    service.unsubscribe(project.id, artifact.id, tool)
                                } else {
                                    service.subscribe(project.id, artifact.id, tool)
                                }
                            }
                        }.onSuccess {
                            reload(artifact.id)
                            plans = emptyList()
                            statusMessage = if (subscribed) "已取消订阅。" else "已建立订阅；尚未写入项目。"
                        }.onFailure { error -> errorMessage = error.message ?: "更新订阅失败。" }
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(0.40f).fillMaxHeight(),
            )

            SubscriptionScopePanel(
                artifactLabel = "Skill",
                subscriptions = visibleSubscriptions,
                selectedSubscriptionIds = selectedScopeSubscriptionIds,
                onSelectedSubscriptionIdsChange = { selectedScopeSubscriptionIds = it },
                isBusy = isBusy,
                onCancelSubscription = { pendingSubscriptionRemoval = it },
                onGenerateAll = {
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching { withContext(Dispatchers.IO) { service.buildAllPlans() } }
                            .onSuccess { generated ->
                                plans = generated
                                planScopeLabel = "全部订阅"
                                showExecutionConfirmation = generated.isNotEmpty()
                                statusMessage = if (generated.isEmpty()) "当前没有可生成的 Skill 计划。" else null
                            }
                            .onFailure { error -> errorMessage = error.message ?: "生成 Skill 计划失败。" }
                        isBusy = false
                    }
                },
                onGenerateCurrent = {
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) { service.buildPlans(selectedScopeSubscriptionIds) }
                        }.onSuccess { generated ->
                            plans = generated
                            planScopeLabel = "本次范围"
                            showExecutionConfirmation = generated.isNotEmpty()
                            statusMessage = if (generated.isEmpty()) "本次范围没有有效 Skill 订阅。" else null
                        }.onFailure { error -> errorMessage = error.message ?: "生成本次 Skill 计划失败。" }
                        isBusy = false
                    }
                },
                canGenerateAll = subscriptions.isNotEmpty(),
                modifier = Modifier.weight(0.33f).fillMaxHeight(),
            )
        }
    }

    if (showExecutionConfirmation) {
        val unmanagedOperations = plans.flatMap(SyncPlan::operations)
            .filter { it.operationType == SyncOperationType.CONFLICT && it.state == SyncState.UNMANAGED }
        // 硬冲突始终保留在只读明细中但不会传给执行器；UNMANAGED 随整份计划最终确认默认接管。
        val executablePlans = plans.mapNotNull { plan ->
            val operations = plan.operations.filter { operation ->
                operation.operationType != SyncOperationType.CONFLICT ||
                    operation.state == SyncState.UNMANAGED
            }
            if (operations.isEmpty()) null else plan.copy(operations = operations)
        }
        val allOperations = plans.flatMap(SyncPlan::operations)
        val projectCount = plans.count { it.operations.isNotEmpty() }
        SyncPlanConfirmationWindow(
            artifactLabel = "Skill",
            scopeLabel = planScopeLabel,
            artifactCount = allOperations.map { it.artifactId }.distinct().size,
            subscriptionCount = allOperations.map { it.subscriptionId }.distinct().size,
            projectCount = projectCount,
            toolNames = allOperations.map { it.targetTool.displayName }.distinct().sorted().joinToString(" / "),
            metrics = listOf(
                SyncPlanMetric(
                    "可执行",
                    executablePlans.sumOf { plan -> plan.operations.size },
                    SyncSuccess,
                ),
                SyncPlanMetric("冲突", conflictCount, SyncConflict),
                SyncPlanMetric("待创建", allOperations.count { it.state == SyncState.MISSING }, SyncPending),
                SyncPlanMetric("本地修改", allOperations.count { it.state == SyncState.LOCAL_MODIFIED }, SyncConflict),
            ),
            warning = if (conflictCount > 0) "存在冲突项，默认跳过，不影响其余安全操作。" else null,
            isBusy = isBusy,
            confirmEnabled = executablePlans.isNotEmpty(),
            onDismiss = { showExecutionConfirmation = false },
            onConfirm = {
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            executionService.executeBatch(
                                plans = executablePlans,
                                approval = SyncExecutionApproval(
                                    // 最终“是否执行”确认同时接受计划中已展示的删除 Diff 与未受管目标；
                                    // 执行器仍按这些精确订阅 ID、目标 Hash 和实时重规划结果限制写入。
                                    confirmDeletes = true,
                                    unmanagedOverwriteSubscriptionIds =
                                        unmanagedOperations.mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId),
                                ),
                            )
                        }
                    }.onSuccess { batchResult ->
                        val failed = batchResult.failedResult
                        if (failed == null) {
                            reload(selectedArtifactId)
                            recentJobs = withContext(Dispatchers.IO) { executionService.listRecentJobs(5) }
                            plans = emptyList()
                            showExecutionConfirmation = false
                            statusMessage = "Skill 安全同步已完成；备份与执行日志已保留。"
                        } else {
                            // 失败时保留确认窗和原计划，方便用户查看具体项目后取消或重新处理。
                            errorMessage = "${failed.job.projectName} 执行${failed.job.status.displayName}；" +
                                "后续 ${batchResult.skippedPlans.size} 个项目未启动：${failed.job.errorMessage.orEmpty()}"
                        }
                    }.onFailure { error ->
                        errorMessage = error.message ?: "Skill 同步失败；执行器已回滚或保留恢复现场。"
                    }
                    isBusy = false
                }
            },
        ) {
            PlanListPanel(plans = plans, modifier = Modifier.fillMaxSize())
        }
    }

    pendingSubscriptionRemoval?.let { view ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) pendingSubscriptionRemoval = null },
            title = { Text("删除当前订阅") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("确定删除“${view.artifactName} → ${view.projectName}”的 ${view.subscription.targetTool.displayName} 订阅吗？")
                    Text(
                        "订阅及其同步基线会从应用数据库中移除；项目目录中已有的 Skill 和中央快照不会被删除。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = {
                        coroutineScope.launch {
                            isBusy = true
                            errorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    service.unsubscribe(
                                        projectId = view.subscription.projectId,
                                        artifactId = view.subscription.artifactId,
                                        targetTool = view.subscription.targetTool,
                                    )
                                }
                            }.onSuccess {
                                reload(view.subscription.artifactId)
                                plans = emptyList()
                                pendingSubscriptionRemoval = null
                                statusMessage = "已删除 ${view.artifactName} → ${view.projectName}（${view.subscription.targetTool.displayName}）订阅。"
                            }.onFailure { error ->
                                errorMessage = error.message ?: "删除订阅失败。"
                            }
                            isBusy = false
                        }
                    },
                ) { Text(if (isBusy) "删除中" else "确认删除") }
            },
            dismissButton = {
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = { pendingSubscriptionRemoval = null },
                ) { Text("取消") }
            },
        )
    }
}

/** 展示页面顶部的统计数字。 */
@Composable
private fun SummaryCard(label: String, value: String, modifier: Modifier) {
    Surface(
        modifier = modifier.height(68.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * 展示可订阅中央 Skill 和按工具批量订阅入口。
 * 批量按钮只写订阅表，不会生成或执行计划。
 *
 * @param artifacts 当前全部 ACTIVE local 中央 Skill；允许为空。
 * @param selectedArtifactId 当前高亮 Skill ID，决定中间项目订阅面板的操作对象。
 * @param checkedArtifactIds 用户复选的 Skill ID 集合，决定右侧当前订阅的多项过滤范围。
 * @param onSelected 单击列表行时的高亮选择回调，不改变复选集合。
 * @param onCheckedChange 复选状态变化回调，第二个参数为变化后的勾选状态。
 * @param onSubscribeAll 按目标工具批量订阅全部项目的回调，只传递工具类型。
 * @param isBusy 页面后台任务状态；为 `true` 时禁止再次发起批量订阅。
 * @param modifier 调用方提供的面板尺寸约束。
 */
@Composable
private fun ArtifactSelectionPanel(
    artifacts: List<CentralArtifact>,
    selectedArtifactId: String?,
    checkedArtifactIds: Set<String>,
    onSelected: (CentralArtifact) -> Unit,
    onCheckedChange: (CentralArtifact, Boolean) -> Unit,
    onSubscribeAll: (ToolType) -> Unit,
    isBusy: Boolean,
    modifier: Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    // 搜索只影响中央列表可见项，不会取消既有复选或改变右侧本次范围。
    val filteredArtifacts = artifacts.filter { it.name.contains(searchQuery.trim(), ignoreCase = true) }
    Panel(modifier) {
        PanelTitle("选择中央 Skill")
        SyncSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            placeholder = "搜索 Skill 名称...",
        )
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(filteredArtifacts, key = CentralArtifact::id) { artifact ->
                val selected = artifact.id == selectedArtifactId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (selected) SelectedBackground else Color.Transparent)
                        .clickable { onSelected(artifact) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = artifact.id in checkedArtifactIds,
                        onCheckedChange = { checked -> onCheckedChange(artifact, checked) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(artifact.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("生效中 r${artifact.activeCatalogRevision ?: "-"}", fontSize = 10.sp, color = SuccessText)
                            artifact.activeContentHash?.let { hash ->
                                HashText(hash = hash, visibleCharacters = 10, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
        if (artifacts.isEmpty()) {
            Text("请先在制品库导入 Skill。", Modifier.padding(12.dp), fontSize = 11.sp)
        } else {
            Text("批量订阅全部项目", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), fontSize = 11.sp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                ToolType.entries.forEach { tool ->
                    OutlinedButton(
                        onClick = { onSubscribeAll(tool) },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        // 工具名必须完整展示，避免 Codex/Cursor/Claude 被截成难以辨认的三个字符。
                        Text(tool.displayName, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

/**
 * 解析“当前订阅”应采用的中央制品过滤集合。
 *
 * @param checkedArtifactIds 用户显式勾选的一个或多个制品 ID；非空时优先级最高。
 * @param selectedArtifactId 当前高亮制品 ID；仅在没有任何勾选项时作为单选过滤条件。
 * @return 用于过滤订阅的制品 ID 集合；两种输入都为空时返回空集合，不泄漏其他制品订阅。
 */
internal fun resolveSubscriptionArtifactFilter(
    checkedArtifactIds: Set<String>,
    selectedArtifactId: String?,
): Set<String> = if (checkedArtifactIds.isNotEmpty()) {
    checkedArtifactIds
} else {
    selectedArtifactId?.let(::setOf).orEmpty()
}

/**
 * 展示项目对当前中央制品的三工具订阅开关。
 *
 * 每个按钮代表“某项目 × 当前选中制品 × 某 AI 工具”这一唯一组合是否已建立订阅；
 * 点击会调用父级 [onToggle] 回调，由父级决定调用 `service.subscribe` 还是 `service.unsubscribe`
 * ——按钮本身只根据 [subscriptions] 判断当前是否已订阅并切换展示文案/颜色，不直接访问服务。
 * 建立或取消订阅仅写入 `subscription` 表，不会触发任何项目文件的读写。
 */
@Composable
private fun ProjectSubscriptionPanel(
    projects: List<RegisteredProject>,
    artifact: CentralArtifact?,
    subscriptions: List<SubscriptionView>,
    isBusy: Boolean,
    onToggle: (RegisteredProject, ToolType, Boolean) -> Unit,
    modifier: Modifier,
) {
    val groups = remember(projects) { groupProjectsByWorkspace(projects) }
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }
    var matrixMode by remember { mutableStateOf(false) }

    // 项目登记或工作区迁移后同步清理过期展开状态；新出现的工作区默认展开，方便立即授权。
    LaunchedEffect(groups.map { it.workspaceKey }) {
        val currentKeys = groups.mapTo(mutableSetOf()) { it.workspaceKey }
        expandedGroups.keys.retainAll(currentKeys)
        groups.forEach { group -> expandedGroups.putIfAbsent(group.workspaceKey, true) }
    }

    Panel(modifier) {
        PanelTitle(artifact?.let { "项目订阅：${it.name}" } ?: "项目订阅")
        ProjectSubscriptionViewToggle(matrixMode = matrixMode, onModeChange = { matrixMode = it })
        if (artifact == null) {
            CenterMessage("选择中央 Skill 后配置订阅。")
        } else if (projects.isEmpty()) {
            CenterMessage("尚未登记可订阅的项目。")
        } else {
            // 预先建立“项目 + 工具”集合，避免树中每个按钮在重组时重复遍历全部订阅。
            val subscribedKeys = remember(subscriptions, artifact.id) {
                subscriptions.asSequence()
                    .filter { it.subscription.artifactId == artifact.id }
                    .map { it.subscription.projectId to it.subscription.targetTool }
                    .toSet()
            }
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(TreeHeaderBackground)
                                .clickable {
                                    expandedGroups[group.workspaceKey] = !(expandedGroups[group.workspaceKey] ?: true)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(if (expandedGroups[group.workspaceKey] != false) "▼" else "▶", fontSize = 10.sp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    group.workspacePath.fileName?.toString() ?: group.workspacePath.toString(),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    group.workspacePath.toString(),
                                    fontSize = 9.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text("${group.projects.size} 项", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                    if (expandedGroups[group.workspaceKey] != false) {
                        items(group.projects, key = RegisteredProject::id) { project ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                    Text(
                                        project.rootPath.toString(),
                                        fontSize = 9.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                ToolType.entries.forEach { tool ->
                                    val subscribed = (project.id to tool) in subscribedKeys
                                    OutlinedButton(
                                        onClick = { onToggle(project, tool, subscribed) },
                                        enabled = !isBusy,
                                    ) {
                                        Text(
                                            if (subscribed) "✓ ${tool.displayName}" else tool.displayName,
                                            fontSize = 10.sp,
                                            color = if (subscribed) SuccessText else MaterialTheme.colorScheme.primary,
                                        )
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

/**
 * 从左到右展示“中央 Skill → 项目”的全部订阅，并提供单条删除入口。
 *
 * @param subscriptions 当前启用订阅；空列表时展示引导文案。
 * @param isBusy 页面是否正在执行数据库或文件操作；忙碌时禁止重复删除。
 * @param onDelete 用户点击删除后的确认入口；本组件不直接修改数据库或项目文件。
 * @param modifier 调用方提供的尺寸约束。
 */
@Composable
private fun SubscriptionListPanel(
    subscriptions: List<SubscriptionView>,
    isBusy: Boolean,
    onDelete: (SubscriptionView) -> Unit,
    modifier: Modifier,
) {
    Panel(modifier) {
        PanelTitle("当前订阅（${subscriptions.size}）")
        if (subscriptions.isEmpty()) {
            CenterMessage("尚未建立订阅。")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(subscriptions, key = { it.subscription.id }) { view ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            // 中央制品位于左侧、目标项目位于右侧，方向与实际同步流向保持一致。
                            Text("${view.artifactName} → ${view.projectName}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${view.subscription.targetTool.displayName} · ${view.subscription.targetRelativePath}",
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            enabled = !isBusy,
                            onClick = { onDelete(view) },
                        ) {
                            Text("删除", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 展示按项目分组的只读计划。
 *
 * 卡片内最多预览 20 条文件变化，防止大型 Skill 占满主确认窗；[onViewDiff] 非空时提供独立
 * “查看 Diff”入口，由调用方按需读取安全文本预览。旧版单类型同步中心可不传回调，保持原有行为。
 *
 * @param selectedSubscriptionIds 非空引用表示启用逐项二次确认；集合中的订阅显示为勾选。
 * @param userLevelExistingSubscriptionIds 已发现对应用户级配置的项目订阅，仅显示重复风险提示。
 * @param selectionEnabled false 时保留当前选择但禁止在执行期间修改。
 * @param onSelectionChange 用户切换单条订阅是否参与本次同步的回调。
 * @param onRemove 用户点击“×”从本次确认清单移除单条订阅的回调；不删除真实订阅或文件。
 * @param conflictOverwriteSubscriptionIds 已由用户逐项确认“强制使用中央版本”的本地修改或双边冲突订阅。
 * @param onConflictOverwriteChange 强制覆盖授权变化回调；为空时保持旧单类型页面只读阻断语义。
 */
@Composable
internal fun PlanListPanel(
    plans: List<SyncPlan>,
    modifier: Modifier,
    onViewDiff: ((SyncPlanOperation) -> Unit)? = null,
    selectedSubscriptionIds: Set<String>? = null,
    userLevelExistingSubscriptionIds: Set<String> = emptySet(),
    selectionEnabled: Boolean = true,
    onSelectionChange: ((SyncPlanOperation, Boolean) -> Unit)? = null,
    onRemove: ((SyncPlanOperation) -> Unit)? = null,
    conflictOverwriteSubscriptionIds: Set<String> = emptySet(),
    onConflictOverwriteChange: ((SyncPlanOperation, Boolean) -> Unit)? = null,
) {
    Column(modifier) {
        if (plans.isEmpty()) {
            CenterMessage("请返回订阅关系面板重新生成同步计划。")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(plans, key = SyncPlan::id) { plan ->
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text("${plan.projectName} · ${plan.operations.size} 项操作", fontWeight = FontWeight.Bold)
                        plan.operations.forEach { operation ->
                            OperationPreview(
                                operation = operation,
                                onViewDiff = onViewDiff,
                                selected = selectedSubscriptionIds?.contains(operation.subscriptionId),
                                userLevelExists = operation.subscriptionId in userLevelExistingSubscriptionIds,
                                selectionEnabled = selectionEnabled,
                                onSelectionChange = onSelectionChange,
                                onRemove = onRemove,
                                forceOverwrite = operation.subscriptionId in conflictOverwriteSubscriptionIds,
                                onForceOverwriteChange = onConflictOverwriteChange,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 展示单个订阅的状态、Hash、目标路径和发生变化的文件。 */
@Composable
private fun OperationPreview(
    operation: SyncPlanOperation,
    onViewDiff: ((SyncPlanOperation) -> Unit)?,
    selected: Boolean?,
    userLevelExists: Boolean,
    selectionEnabled: Boolean,
    onSelectionChange: ((SyncPlanOperation, Boolean) -> Unit)?,
    onRemove: ((SyncPlanOperation) -> Unit)?,
    forceOverwrite: Boolean,
    onForceOverwriteChange: ((SyncPlanOperation, Boolean) -> Unit)?,
) {
    var fileDetailsExpanded by remember(operation.subscriptionId, operation.fileDiffs) { mutableStateOf(false) }
    val statusColor = when (operation.state) {
        SyncState.IN_SYNC -> SuccessText
        SyncState.OUTDATED, SyncState.MISSING -> PendingText
        SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED -> ConflictText
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = if (userLevelExists) UserLevelExistingCardBackground else Color(0xFFF8FAFC),
        border = BorderStroke(
            width = if (userLevelExists) 2.dp else 1.dp,
            color = if (userLevelExists) UserLevelExistingBorder else CardBorder,
        ),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                )
                if (userLevelExists) {
                    UserLevelExistingBadge()
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${operation.operationType.skillPlanDisplayName()} / ${operation.state.displayName}", color = statusColor, fontSize = 11.sp)
                    if (onViewDiff != null && operation.fileDiffs.isNotEmpty()) {
                        TextButton(onClick = { onViewDiff(operation) }) {
                            Text("查看 Diff（${operation.fileDiffs.size}）", fontSize = 9.sp)
                        }
                    }
                    if (onRemove != null) {
                        TextButton(
                            enabled = selectionEnabled,
                            onClick = { onRemove(operation) },
                        ) {
                            Text("移除", color = MaterialTheme.colorScheme.error, fontSize = 9.sp)
                        }
                    }
                }
            }
            if (userLevelExists) {
                UserLevelExistingNotice(operation.targetTool)
            }
            Text(operation.targetPath.toString(), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("中央", fontSize = 10.sp)
                HashText(hash = operation.centralHash, visibleCharacters = 12, fontSize = 10.sp)
                Text("· 目标", fontSize = 10.sp)
                operation.targetHash?.let { hash ->
                    HashText(hash = hash, visibleCharacters = 12, fontSize = 10.sp)
                } ?: Text("不存在", fontSize = 10.sp)
                Text("· 基线", fontSize = 10.sp)
                operation.baselineHash?.let { hash ->
                    HashText(hash = hash, visibleCharacters = 12, fontSize = 10.sp)
                } ?: Text("无", fontSize = 10.sp)
            }
            operation.warnings.forEach { warning ->
                Text("⚠ $warning", color = ConflictText, fontSize = 10.sp)
            }
            if (operation.isEligibleConflictOverwrite() && onForceOverwriteChange != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFFFEF2F2),
                    border = BorderStroke(1.dp, ConflictText.copy(alpha = 0.55f)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = forceOverwrite,
                            enabled = selectionEnabled,
                            onCheckedChange = { checked -> onForceOverwriteChange(operation, checked) },
                        )
                        Column(Modifier.weight(1f)) {
                            Text("强制使用中央版本覆盖项目 Skill", color = ConflictText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text("项目当前修改会被完整备份后替换；仅授权本条订阅、本次计划和当前 Hash。", color = ConflictText, fontSize = 9.sp)
                        }
                    }
                }
            }
            if (operation.fileDiffs.isNotEmpty()) {
                val changeSummary = FileChangeType.entries.mapNotNull { type ->
                    operation.fileDiffs.count { diff -> diff.changeType == type }
                        .takeIf { count -> count > 0 }
                        ?.let { count -> "${type.displayName} $count" }
                }.joinToString(" · ")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(changeSummary, modifier = Modifier.weight(1f), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { fileDetailsExpanded = !fileDetailsExpanded }) {
                        Text(if (fileDetailsExpanded) "收起文件明细" else "展开文件明细（${operation.fileDiffs.size}）", fontSize = 9.sp)
                    }
                }
                if (fileDetailsExpanded) {
                    operation.fileDiffs.take(20).forEach { diff ->
                        val prefix = when (diff.changeType) {
                            FileChangeType.ADD -> "+"
                            FileChangeType.MODIFY -> "~"
                            FileChangeType.DELETE -> "-"
                            FileChangeType.UNCHANGED -> "="
                        }
                        Text("$prefix ${diff.changeType.displayName} ${diff.relativePath}", fontSize = 10.sp)
                    }
                    if (operation.fileDiffs.size > 20) {
                        Text(
                            "仅展示前 20 项，另有 ${operation.fileDiffs.size - 20} 项；可使用“查看 Diff”核对完整清单。",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** Skill 计划卡片使用中文操作名，避免把内部枚举直接暴露给用户。 */
private fun SyncOperationType.skillPlanDisplayName(): String = when (this) {
    SyncOperationType.CREATE -> "创建"
    SyncOperationType.UPDATE -> "更新"
    SyncOperationType.DELETE -> "删除"
    SyncOperationType.NO_CHANGE -> "无变化"
    SyncOperationType.CONFLICT -> "冲突"
}

/** 通用白色面板容器。 */
@Composable
private fun Panel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(11.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Column(content = content)
    }
}

/** 面板标题。 */
@Composable
private fun PanelTitle(text: String) {
    Text(text, modifier = Modifier.padding(12.dp), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
}

/** 面板空状态提示。 */
@Composable
private fun ColumnScope.CenterMessage(text: String) {
    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
    }
}
