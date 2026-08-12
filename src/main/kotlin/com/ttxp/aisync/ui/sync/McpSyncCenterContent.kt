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
import androidx.compose.material3.OutlinedTextField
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
import com.ttxp.aisync.application.McpSyncExecutionApproval
import com.ttxp.aisync.application.McpSyncExecutionService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.McpToolValidationStatus
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.McpCentralArtifactSummary
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.ui.components.HashText
import com.ttxp.aisync.ui.projects.groupProjectsByWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** MCP 页面卡片描边；与 Skill 同步中心和制品库保持一致。 */
private val McpCardBorder = Color(0xFFE2E8F0)

/** 当前高亮中央 MCP 的背景。 */
/** MCP 同步树和密钥来源选中态跟随全局主题。 */
private val McpSelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer

/** 项目树一级工作区节点背景。 */
private val McpTreeHeaderBackground = Color(0xFFF8FAFC)

/** MCP 成功、已同步和 VALID 状态颜色。 */
private val McpSuccessText = Color(0xFF166534)

/** MCP 待更新、环境变量密钥缺失等需要处理状态颜色。 */
private val McpPendingText = Color(0xFFC2410C)

/** MCP 冲突、验证失败和阻断状态颜色。 */
private val McpConflictText = Color(0xFFB91C1C)

/** MCP 可选能力被用户主动跳过时的中性提示色，避免使用成功色表达未执行的外部 CLI 验收。 */
private val McpNeutralText = Color(0xFF64748B)

/**
 * MCP 同步中心完整纵向切片：中央选择、项目订阅、订阅删除、只读计划和安全执行。
 *
 * 页面所有阻塞操作都切换到 IO 调度器。订阅按钮只修改 SQLite；计划按钮只读取中央快照和项目
 * 配置；执行按钮必须经过确认，并由 [McpSyncExecutionService] 完成双 Hash、备份、原子写入和
 * 必要回滚。CLI 可见性验证是用户显式勾选的附加验收，默认不参与写入成败，避免本机登录、网络或
 * 项目信任状态把“生成配置文件”回滚。环境变量引用只在 MCP 编辑器维护，本页面不再提供重复入口。
 */
@Composable
internal fun McpSyncCenterContent(
    planningService: McpSyncPlanningService,
    executionService: McpSyncExecutionService,
    requestedArtifactId: String? = null,
    onArtifactRequestConsumed: () -> Unit = {},
) {
    var projects by remember { mutableStateOf<List<RegisteredProject>>(emptyList()) }
    var summaries by remember { mutableStateOf<List<McpCentralArtifactSummary>>(emptyList()) }
    var subscriptions by remember { mutableStateOf<List<SubscriptionView>>(emptyList()) }
    var plans by remember { mutableStateOf<List<McpSyncPlan>>(emptyList()) }
    var selectedArtifactId by remember { mutableStateOf<String?>(null) }
    var checkedArtifactIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 本次范围只记录订阅 ID；右侧复选不会新增、删除或停用持久订阅。
    var selectedScopeSubscriptionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var planScopeLabel by remember { mutableStateOf("本次范围") }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingRemoval by remember { mutableStateOf<SubscriptionView?>(null) }
    var showExecutionConfirmation by remember { mutableStateOf(false) }
    var validateWithCli by remember { mutableStateOf(false) }
    // 验证状态只来自本页面本次真实执行；生成计划不会伪造 VALID。
    val validationBySubscription = remember { mutableStateMapOf<String, McpToolValidationStatus>() }
    // 缓存页收到新制品导航时必须等待首次恢复完成，避免并发刷新造成选择回退。
    var initialLoadCompleted by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    /** 从应用服务原子地刷新 UI 所需列表；计划必须重新生成，不能在刷新后继续复用。 */
    suspend fun reload(preferredArtifactId: String? = selectedArtifactId) {
        val snapshot = withContext(Dispatchers.IO) {
            McpCenterSnapshot(
                projects = planningService.listProjects(),
                summaries = planningService.listCentralMcpSummaries(),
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

    /** 刷新 MCP 中央列表并应用一次性跨页面请求；不会创建订阅、读取密钥值或执行配置写入。 */
    suspend fun applyArtifactNavigationRequest(requestedId: String) {
        reload(requestedId)
        plans = emptyList()
        validationBySubscription.clear()
        showExecutionConfirmation = false
        validateWithCli = false
        if (summaries.any { it.artifact.id == requestedId }) {
            selectedArtifactId = requestedId
            checkedArtifactIds = setOf(requestedId)
            errorMessage = null
        } else {
            errorMessage = "中央 MCP 已停用或移除，无法选择。"
        }
        onArtifactRequestConsumed()
    }

    LaunchedEffect(Unit) {
        runCatching {
            // MCP 作业只能由 MCP 恢复器领取；恢复完成后再展示计划入口，避免用户叠加新执行。
            val recovered = withContext(Dispatchers.IO) { executionService.recoverInterruptedJobs() }
            requestedArtifactId?.let { applyArtifactNavigationRequest(it) } ?: reload()
            if (recovered.isNotEmpty()) statusMessage = "已检查 ${recovered.size} 个上次中断的 MCP 作业。"
        }.onFailure { error ->
            errorMessage = error.message ?: "加载 MCP 同步中心失败。"
            if (requestedArtifactId != null) onArtifactRequestConsumed()
        }
        initialLoadCompleted = true
    }

    LaunchedEffect(requestedArtifactId) {
        val requestedId = requestedArtifactId ?: return@LaunchedEffect
        if (!initialLoadCompleted) return@LaunchedEffect
        runCatching { applyArtifactNavigationRequest(requestedId) }
            .onFailure { error ->
                errorMessage = error.message ?: "加载指定 MCP 失败。"
                onArtifactRequestConsumed()
            }
    }

    val selectedSummary = summaries.firstOrNull { it.artifact.id == selectedArtifactId }
    val artifactFilter = resolveMcpArtifactFilter(checkedArtifactIds, selectedArtifactId)
    val visibleSubscriptions = subscriptions.filter { it.subscription.artifactId in artifactFilter }
    val visibleSubscriptionIds = visibleSubscriptions.mapTo(linkedSetOf()) { it.subscription.id }
    LaunchedEffect(visibleSubscriptionIds) {
        // 中央 MCP 选择或订阅关系变化时默认纳入当前可见项；普通本次勾选不会重新触发初始化。
        selectedScopeSubscriptionIds = visibleSubscriptionIds
    }
    val summariesById = summaries.associateBy { it.artifact.id }
    val conflictCount = plans.sumOf { plan -> plan.operations.count { it.state in setOf(SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED) } }
    val hardBlockingOperations = plans.flatMap(McpSyncPlan::operations).filter {
        it.state == SyncState.LOCAL_MODIFIED || it.state == SyncState.CONFLICT
    }
    val missingSecretOperations = plans.flatMap(McpSyncPlan::operations).filter { operation ->
        summariesById[operation.artifactId]?.missingSecretRefKeys?.isNotEmpty() == true
    }
    val summaryErrors = plans.flatMap(McpSyncPlan::operations).filter { operation ->
        summariesById[operation.artifactId]?.warnings?.isNotEmpty() == true
    }
    val canExecute = plans.isNotEmpty() && hardBlockingOperations.isEmpty() &&
        missingSecretOperations.isEmpty() && summaryErrors.isEmpty()

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            McpSummaryCard("项目", projects.size.toString(), Modifier.weight(1f))
            McpSummaryCard("中央 MCP", summaries.size.toString(), Modifier.weight(1f))
            McpSummaryCard("订阅", subscriptions.size.toString(), Modifier.weight(1f))
            McpSummaryCard("待处理问题", (conflictCount + missingSecretOperations.size).toString(), Modifier.weight(1f))
        }

        statusMessage?.let { Text(it, color = McpSuccessText, fontSize = 12.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }

        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            McpCentralSelectionPanel(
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
                    val artifact = selectedSummary?.artifact ?: return@McpCentralSelectionPanel
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching {
                            withContext(Dispatchers.IO) { planningService.subscribeAllProjects(artifact.id, tool) }
                        }.onSuccess { results ->
                            reload(artifact.id)
                            plans = emptyList()
                            validationBySubscription.clear()
                            statusMessage = "已为 ${results.size} 个项目订阅 ${artifact.name}（${tool.displayName}）。"
                        }.onFailure { error -> errorMessage = error.message ?: "批量订阅 MCP 失败。" }
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(0.27f).fillMaxHeight(),
            )

            McpProjectSubscriptionPanel(
                projects = projects,
                selectedSummary = selectedSummary,
                subscriptions = subscriptions,
                isBusy = isBusy,
                onToggle = { project, tool, subscribed ->
                    val artifact = selectedSummary?.artifact ?: return@McpProjectSubscriptionPanel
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
                            validationBySubscription.clear()
                            statusMessage = if (subscribed) "已取消 MCP 订阅。" else "已建立 MCP 订阅；尚未写入项目。"
                        }.onFailure { error -> errorMessage = error.message ?: "更新 MCP 订阅失败。" }
                        isBusy = false
                    }
                },
                modifier = Modifier.weight(0.40f).fillMaxHeight(),
            )

            SubscriptionScopePanel(
                artifactLabel = "MCP",
                subscriptions = visibleSubscriptions,
                selectedSubscriptionIds = selectedScopeSubscriptionIds,
                onSelectedSubscriptionIdsChange = { selectedScopeSubscriptionIds = it },
                isBusy = isBusy,
                onCancelSubscription = { pendingRemoval = it },
                onGenerateAll = {
                    coroutineScope.launch {
                        isBusy = true
                        errorMessage = null
                        runCatching { withContext(Dispatchers.IO) { planningService.buildAllPlans() } }
                            .onSuccess { generated ->
                                plans = generated
                                planScopeLabel = "全部订阅"
                                validateWithCli = false
                                validationBySubscription.clear()
                                showExecutionConfirmation = generated.isNotEmpty()
                                statusMessage = if (generated.isEmpty()) "当前没有可生成的 MCP 计划。" else null
                            }
                            .onFailure { error -> errorMessage = error.message ?: "生成 MCP 计划失败。" }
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
                            validateWithCli = false
                            validationBySubscription.clear()
                            showExecutionConfirmation = generated.isNotEmpty()
                            statusMessage = if (generated.isEmpty()) "本次范围没有有效 MCP 订阅。" else null
                        }.onFailure { error -> errorMessage = error.message ?: "生成本次 MCP 计划失败。" }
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
            title = { Text("删除 MCP 订阅") },
            text = {
                Text(
                    "将删除 ${view.artifactName} → ${view.projectName}（${view.subscription.targetTool.displayName}）的订阅元数据和同步基线。项目配置中的 MCP Server 不会被删除。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = {
                        coroutineScope.launch {
                            isBusy = true
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    planningService.unsubscribe(
                                        view.subscription.projectId,
                                        view.subscription.artifactId,
                                        view.subscription.targetTool,
                                    )
                                }
                            }.onSuccess {
                                pendingRemoval = null
                                reload(selectedArtifactId)
                                plans = emptyList()
                                validationBySubscription.clear()
                                statusMessage = "已删除 MCP 订阅；项目配置未修改。"
                            }.onFailure { error -> errorMessage = error.message ?: "删除 MCP 订阅失败。" }
                            isBusy = false
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("取消") } },
        )
    }

    if (showExecutionConfirmation) {
        // 缺少环境变量密钥、摘要异常和硬冲突都保留展示，但固定从执行集合移除。
        val executablePlans = plans.mapNotNull { plan ->
            val operations = plan.operations.filter { operation ->
                val summary = summariesById[operation.artifactId]
                val metadataSafe = summary?.missingSecretRefKeys.orEmpty().isEmpty() && summary?.warnings.orEmpty().isEmpty()
                val operationSafe = operation.operationType != SyncOperationType.CONFLICT ||
                    operation.state == SyncState.UNMANAGED
                metadataSafe && operationSafe
            }
            if (operations.isEmpty()) null else plan.copy(operations = operations)
        }
        val allOperations = plans.flatMap(McpSyncPlan::operations)
        val blockedCount = allOperations.size - executablePlans.sumOf { it.operations.size }
        SyncPlanConfirmationWindow(
            artifactLabel = "MCP",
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
                SyncPlanMetric("冲突", conflictCount, SyncConflict),
                SyncPlanMetric("待创建", allOperations.count { it.state == SyncState.MISSING }, SyncPending),
                SyncPlanMetric("本地修改", allOperations.count { it.state == SyncState.LOCAL_MODIFIED }, SyncConflict),
            ),
            warning = if (blockedCount > 0) "存在 $blockedCount 条冲突、环境变量密钥或摘要异常操作，默认跳过。" else null,
            isBusy = isBusy,
            confirmEnabled = executablePlans.isNotEmpty(),
            onDismiss = { showExecutionConfirmation = false },
            onConfirm = {
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            buildMap<String, McpToolValidationStatus> {
                                executablePlans.forEach { plan ->
                                    val approvedIds = plan.operations.filter { it.state == SyncState.UNMANAGED }
                                        .mapTo(linkedSetOf(), McpSyncPlanOperation::subscriptionId)
                                    val result = executionService.execute(
                                        plan,
                                        McpSyncExecutionApproval(
                                            unmanagedOverwriteSubscriptionIds = approvedIds,
                                            validateWithCli = validateWithCli,
                                        ),
                                    )
                                    if (validateWithCli) {
                                        // validations 只对应实际写入操作；NO_CHANGE 不调用 CLI，因此不会产生验证结果。
                                        plan.operations.filter { it.operationType != SyncOperationType.NO_CHANGE }
                                            .zip(result.validations)
                                            .forEach { (operation, validation) -> put(operation.subscriptionId, validation.status) }
                                    }
                                }
                            }
                        }
                    }.onSuccess { validationUpdates ->
                        validationBySubscription.putAll(validationUpdates)
                        reload(selectedArtifactId)
                        plans = emptyList()
                        showExecutionConfirmation = false
                        statusMessage = if (validateWithCli) {
                            "MCP 安全同步和 CLI 验证已完成。"
                        } else {
                            "MCP 安全同步已完成，已按选择跳过 CLI 验收。"
                        }
                    }.onFailure { error ->
                        errorMessage = error.message ?: "MCP 同步失败；已按执行器结果回滚或保留恢复现场。"
                    }
                    isBusy = false
                }
            },
            footerConfirmation = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = validateWithCli, onCheckedChange = { validateWithCli = it })
                    Text("执行后运行 MCP CLI 验收", fontSize = 10.sp)
                }
            },
        ) {
            McpPlanPanel(
                plans = plans,
                summariesById = summariesById,
                validationBySubscription = validationBySubscription,
                cliValidationEnabled = validateWithCli,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 页面一次刷新需要的不可变数据，避免多个协程分别覆盖部分列表。 */
private data class McpCenterSnapshot(
    val projects: List<RegisteredProject>,
    val summaries: List<McpCentralArtifactSummary>,
    val subscriptions: List<SubscriptionView>,
)

/** 复选优先；没有复选时回退高亮项，使当前订阅过滤行为与 Skill 页签一致。 */
internal fun resolveMcpArtifactFilter(checkedIds: Set<String>, selectedId: String?): Set<String> = when {
    checkedIds.isNotEmpty() -> checkedIds
    selectedId != null -> setOf(selectedId)
    else -> emptySet()
}

/** 顶部统计卡片。 */
@Composable
private fun McpSummaryCard(label: String, value: String, modifier: Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(10.dp), color = Color.White, border = BorderStroke(1.dp, McpCardBorder)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** 中央 MCP 列表、复选过滤和按工具批量订阅入口。 */
@Composable
private fun McpCentralSelectionPanel(
    summaries: List<McpCentralArtifactSummary>,
    selectedArtifactId: String?,
    checkedArtifactIds: Set<String>,
    isBusy: Boolean,
    onSelected: (McpCentralArtifactSummary) -> Unit,
    onCheckedChange: (McpCentralArtifactSummary, Boolean) -> Unit,
    onSubscribeAll: (ToolType) -> Unit,
    modifier: Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    // 过滤只收窄中央 MCP 列表，已勾选制品和临时订阅范围保持不变。
    val filteredSummaries = summaries.filter { it.artifact.name.contains(searchQuery.trim(), ignoreCase = true) }
    McpPanel(modifier) {
        McpPanelTitle("选择中央 MCP")
        SyncSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            placeholder = "搜索 MCP 名称...",
        )
        if (summaries.isEmpty()) {
            McpCenterMessage("中央库中没有 ACTIVE MCP。")
        } else {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(filteredSummaries, key = { it.artifact.id }) { summary ->
                    val selected = summary.artifact.id == selectedArtifactId
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(if (selected) McpSelectedBackground else Color.Transparent)
                            .clickable { onSelected(summary) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = summary.artifact.id in checkedArtifactIds,
                            onCheckedChange = { checked -> onCheckedChange(summary, checked) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(summary.artifact.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(summary.transport.name.lowercase(), fontSize = 9.sp, color = MaterialTheme.colorScheme.primary)
                                summary.artifact.activeContentHash?.let { HashText(it, visibleCharacters = 8, fontSize = 9.sp) }
                            }
                            when {
                                summary.warnings.isNotEmpty() -> Text("摘要读取失败", fontSize = 9.sp, color = McpConflictText)
                                summary.missingSecretRefKeys.isNotEmpty() -> Text("缺少 ${summary.missingSecretRefKeys.size} 个环境变量密钥", fontSize = 9.sp, color = McpPendingText)
                                summary.secretRefKeys.isNotEmpty() -> Text("环境变量密钥完整", fontSize = 9.sp, color = McpSuccessText)
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            OutlinedButton(enabled = !isBusy && selectedArtifactId != null, onClick = { onSubscribeAll(ToolType.CODEX) }, modifier = Modifier.weight(1f)) { Text("Codex 全部", fontSize = 9.sp) }
            OutlinedButton(enabled = !isBusy && selectedArtifactId != null, onClick = { onSubscribeAll(ToolType.CURSOR) }, modifier = Modifier.weight(1f)) { Text("Cursor 全部", fontSize = 9.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            OutlinedButton(
                enabled = !isBusy && selectedArtifactId != null,
                onClick = { onSubscribeAll(ToolType.CLAUDE) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Claude 全部", fontSize = 9.sp)
            }
        }
    }
}

/** 工作区/项目树；子项目只使用缩进，不添加字母 L。 */
@Composable
private fun McpProjectSubscriptionPanel(
    projects: List<RegisteredProject>,
    selectedSummary: McpCentralArtifactSummary?,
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
    McpPanel(modifier) {
        McpPanelTitle(selectedSummary?.let { "项目订阅：${it.artifact.name}" } ?: "项目订阅")
        ProjectSubscriptionViewToggle(matrixMode = matrixMode, onModeChange = { matrixMode = it })
        if (selectedSummary == null) {
            McpCenterMessage("选择中央 MCP 后配置订阅。")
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
                            modifier = Modifier.fillMaxWidth().background(McpTreeHeaderBackground)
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
                                    OutlinedButton(
                                        enabled = !isBusy,
                                        onClick = { onToggle(project, tool, subscribed) },
                                    ) {
                                        Text(
                                            if (subscribed) "✓ ${tool.displayName}" else tool.displayName,
                                            fontSize = 9.sp,
                                            color = if (subscribed) McpSuccessText else MaterialTheme.colorScheme.primary,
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

/** 从左到右展示 MCP Server 到目标项目的订阅，并提供元数据删除入口。 */
@Composable
private fun McpSubscriptionListPanel(
    subscriptions: List<SubscriptionView>,
    isBusy: Boolean,
    onDelete: (SubscriptionView) -> Unit,
    modifier: Modifier,
) {
    McpPanel(modifier) {
        McpPanelTitle("当前订阅（${subscriptions.size}）")
        if (subscriptions.isEmpty()) {
            McpCenterMessage("当前过滤范围没有 MCP 订阅。")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(subscriptions, key = { it.subscription.id }) { view ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${view.artifactName} → ${view.projectName}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${view.subscription.targetTool.displayName} · ${view.subscription.targetRelativePath}",
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(enabled = !isBusy, onClick = { onDelete(view) }) { Text("删除", fontSize = 9.sp, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

/**
 * MCP 项目计划与每个 Server 的环境变量密钥、Diff 和真实 CLI 验证状态。
 *
 * 可选选择参数只服务混合确认窗：旧版 MCP 页面不传时保持原展示；“×”仅移出本次确认清单，
 * 不删除中央 Server、项目订阅或共享配置文件中的任何内容。
 *
 * @param cliValidationEnabled 当前确认窗口是否启用写后 CLI 验收。CLI 验收默认关闭时，未产生验证
 * 结果是预期行为，不能继续展示为“待验证”，否则会误导用户认为还有后台任务未完成。
 */
@Composable
internal fun McpPlanPanel(
    plans: List<McpSyncPlan>,
    summariesById: Map<String, McpCentralArtifactSummary>,
    validationBySubscription: Map<String, McpToolValidationStatus>,
    cliValidationEnabled: Boolean = false,
    modifier: Modifier,
    selectedSubscriptionIds: Set<String>? = null,
    userLevelExistingSubscriptionIds: Set<String> = emptySet(),
    selectionEnabled: Boolean = true,
    onSelectionChange: ((McpSyncPlanOperation, Boolean) -> Unit)? = null,
    onRemove: ((McpSyncPlanOperation) -> Unit)? = null,
) {
    Column(modifier) {
        if (plans.isEmpty()) {
            McpCenterMessage("请返回订阅关系面板重新生成 MCP 同步计划。")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(plans, key = McpSyncPlan::projectId) { plan ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${plan.projectName} · ${plan.operations.size} 项操作", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        plan.operations.forEach { operation ->
                            McpOperationPreview(
                                operation = operation,
                                summary = summariesById[operation.artifactId],
                                validationStatus = validationBySubscription[operation.subscriptionId],
                                cliValidationEnabled = cliValidationEnabled,
                                selected = selectedSubscriptionIds?.contains(operation.subscriptionId),
                                userLevelExists = operation.subscriptionId in userLevelExistingSubscriptionIds,
                                selectionEnabled = selectionEnabled,
                                onSelectionChange = onSelectionChange,
                                onRemove = onRemove,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 单条 MCP 操作预览；结构化差异已由应用服务脱敏。 */
@Composable
private fun McpOperationPreview(
    operation: McpSyncPlanOperation,
    summary: McpCentralArtifactSummary?,
    validationStatus: McpToolValidationStatus?,
    cliValidationEnabled: Boolean,
    selected: Boolean?,
    userLevelExists: Boolean,
    selectionEnabled: Boolean,
    onSelectionChange: ((McpSyncPlanOperation, Boolean) -> Unit)?,
    onRemove: ((McpSyncPlanOperation) -> Unit)?,
) {
    val stateColor = when (operation.state) {
        SyncState.IN_SYNC -> McpSuccessText
        SyncState.OUTDATED, SyncState.MISSING -> McpPendingText
        SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED -> McpConflictText
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (userLevelExists) UserLevelExistingCardBackground else Color(0xFFF8FAFC),
        border = BorderStroke(
            width = if (userLevelExists) 2.dp else 1.dp,
            color = if (userLevelExists) UserLevelExistingBorder else McpCardBorder,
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
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("中央", fontSize = 9.sp)
                HashText(operation.centralHash, visibleCharacters = 10, fontSize = 9.sp)
                Text("环境变量密钥", fontSize = 9.sp)
                val missing = summary?.missingSecretRefKeys.orEmpty()
                Text(
                    when {
                        summary == null -> "未知"
                        missing.isNotEmpty() -> "缺少 ${missing.joinToString()}"
                        summary.secretRefKeys.isNotEmpty() -> "完整"
                        else -> "无需密钥"
                    },
                    fontSize = 9.sp,
                    color = if (missing.isEmpty()) McpSuccessText else McpConflictText,
                )
                Text("CLI", fontSize = 9.sp)
                val cliPresentation = mcpCliValidationPresentation(
                    operation = operation,
                    validationStatus = validationStatus,
                    cliValidationEnabled = cliValidationEnabled,
                )
                Text(
                    cliPresentation.label,
                    fontSize = 9.sp,
                    color = cliPresentation.color,
                )
            }
            operation.differences.take(4).forEach { difference ->
                Text(
                    "${difference.type} · ${difference.fieldPath}: ${difference.beforeSummary ?: "无"} → ${difference.afterSummary ?: "无"}",
                    fontSize = 8.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            operation.warnings.take(2).forEach { warning -> Text("⚠ $warning", fontSize = 8.sp, color = McpPendingText) }
        }
    }
}

/**
 * 生成 MCP 同步卡片上的 CLI 验收展示文案。
 *
 * 这里刻意把“应用内写入验证”和“工具 CLI 验收”分开：同步执行器始终会做配置解析、Hash 和原子
 * 写入校验；CLI 只是用户可选的额外加载检查。默认不启用 CLI 时，缺少 [validationStatus] 不是
 * 待办状态，而是明确跳过，避免同一计划中同时出现“无需验证”和“待验证”的歧义。
 */
private fun mcpCliValidationPresentation(
    operation: McpSyncPlanOperation,
    validationStatus: McpToolValidationStatus?,
    cliValidationEnabled: Boolean,
): McpCliValidationPresentation {
    validationStatus?.let { status ->
        return McpCliValidationPresentation(
            label = status.name,
            color = if (status == McpToolValidationStatus.VALID) McpSuccessText else McpConflictText,
        )
    }
    return when {
        operation.operationType == SyncOperationType.NO_CHANGE -> McpCliValidationPresentation(
            label = "无需 CLI",
            color = McpSuccessText,
        )
        cliValidationEnabled -> McpCliValidationPresentation(
            label = "待 CLI 验收",
            color = McpPendingText,
        )
        else -> McpCliValidationPresentation(
            label = "已跳过 CLI",
            color = McpNeutralText,
        )
    }
}

/** MCP 同步卡片中 CLI 验收状态的纯展示模型，便于后续把枚举名替换为本地化文案。 */
private data class McpCliValidationPresentation(
    val label: String,
    val color: Color,
)

/** MCP 页面白色通用面板。 */
@Composable
private fun McpPanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier, shape = RoundedCornerShape(11.dp), color = Color.White, border = BorderStroke(1.dp, McpCardBorder)) {
        Column(content = content)
    }
}

/** MCP 面板标题。 */
@Composable
private fun McpPanelTitle(text: String) {
    Text(text, modifier = Modifier.padding(12.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
}

/** MCP 面板空状态。 */
@Composable
private fun ColumnScope.McpCenterMessage(text: String) {
    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
