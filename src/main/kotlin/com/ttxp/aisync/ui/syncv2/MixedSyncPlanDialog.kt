package com.ttxp.aisync.ui.syncv2

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.CentralUserSyncPlan
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.FileDiff
import com.ttxp.aisync.domain.McpCentralArtifactSummary
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.isEligibleConflictOverwrite
import com.ttxp.aisync.ui.sync.RuleSyncDiffWindow
import com.ttxp.aisync.ui.sync.McpSyncDiffTarget
import com.ttxp.aisync.ui.sync.McpSyncDiffWindow
import com.ttxp.aisync.ui.sync.McpSyncDiffWindowState
import com.ttxp.aisync.ui.sync.SyncConflict
import com.ttxp.aisync.ui.sync.SyncPending
import com.ttxp.aisync.ui.sync.SyncPlanConfirmationWindow
import com.ttxp.aisync.ui.sync.SyncPlanMetric
import com.ttxp.aisync.ui.sync.SyncSuccess
import com.ttxp.aisync.ui.sync.SkillSyncDiffWindow
import com.ttxp.aisync.ui.sync.SkillSyncDiffWindowState
import com.ttxp.aisync.ui.sync.SkillSyncDiffTarget
import com.ttxp.aisync.ui.sync.toSkillSyncDiffTarget
import kotlinx.coroutines.launch

/**
 * 用户确认后允许交给三类执行服务的精确计划集合。
 *
 * 该模型已经移除硬冲突、缺失 SecretRef 和 Rule 兼容性阻断项，但仍保留原始类型，禁止把三类操作
 * 合并成通用文件写入。`unmanaged*SubscriptionIds` 只包含用户勾选接管后实际进入执行集合的订阅。
 */
internal data class PreparedMixedExecution(
    val skillPlans: List<SyncPlan>,
    val mcpPlans: List<McpSyncPlan>,
    val rulePlans: List<RuleSyncPlan>,
    val unmanagedSkillSubscriptionIds: Set<String>,
    /** 用户逐项确认以中央版本替换项目修改的真实双边 Skill 冲突订阅。 */
    val conflictOverwriteSkillSubscriptionIds: Set<String>,
    val unmanagedMcpSubscriptionIds: Set<String>,
    val unmanagedRuleSubscriptionIds: Set<String>,
    /**
     * 用户级计划没有订阅 ID，保留原计划交回专用服务执行。列表已经排除协议不支持项；UNMANAGED
     * 目标随本次计划确认默认接管，但执行服务仍会按中央 ID、工具和目标 Hash 完整重规划。
     */
    val userPlans: List<CentralUserSyncPlan>,
    val allowUserUnmanagedOverwrite: Boolean,
    val confirmDeletes: Boolean,
    /**
     * 是否在项目级 MCP 写入后调用目标 CLI 执行 `mcp list` 强验收。
     *
     * 默认由确认窗置为 false：同步本身已经完成应用内解析、Server Hash 和共享配置文件 Hash 校验，
     * CLI 额外依赖本机登录、网络、项目是否被目标工具信任等运行时条件。只有用户明确勾选时，失败才
     * 会交给 MCP 执行器在基线提交前回滚。
     */
    val validateMcpWithCli: Boolean,
) {
    val isEmpty: Boolean
        get() = skillPlans.isEmpty() && mcpPlans.isEmpty() && rulePlans.isEmpty() && userPlans.isEmpty()
}

/**
 * 混合确认窗中一条可勾选执行项的稳定身份。
 *
 * 项目级以订阅 ID 为稳定键，用户级没有订阅，因此使用中央制品 ID 与目标工具组合。协议类型和
 * 作用域同时入键，防止历史数据异常时不同来源的相同字符串发生碰撞。
 */
internal data class MixedPlanItemKey(
    val scope: MixedPlanItemScope,
    val artifactType: ArtifactType,
    val stableId: String,
    val targetTool: com.ttxp.aisync.domain.ToolType,
)

/** 区分项目订阅操作与一次性用户级目标，避免两类计划被同一个勾选键误合并。 */
internal enum class MixedPlanItemScope {
    PROJECT,
    USER,
}

/** 返回确认窗内全部项目和用户级计划项的稳定键。 */
internal fun allMixedPlanItemKeys(bundle: MixedSyncPlanBundle): Set<MixedPlanItemKey> = buildSet {
    bundle.skillPlans.flatMap(SyncPlan::operations).forEach { operation ->
        add(operation.selectionKey(ArtifactType.SKILL))
    }
    bundle.mcpPlans.flatMap(McpSyncPlan::operations).forEach { operation ->
        add(operation.selectionKey(ArtifactType.MCP))
    }
    bundle.rulePlans.flatMap(RuleSyncPlan::operations).forEach { operation ->
        add(operation.selectionKey(ArtifactType.RULE))
    }
    bundle.userPlans.forEach { plan -> add(plan.selectionKey()) }
}

/**
 * 生成二次确认窗口的默认勾选集合。
 *
 * 已存在对应用户级配置的项目操作默认不勾选，避免无意创建重复项目级配置；用户手动重新勾选即
 * 表示明确选择项目级强制增加。其余计划沿用原有默认执行语义，硬冲突仍由安全过滤器最终阻断。
 */
internal fun defaultSelectedMixedPlanItemKeys(bundle: MixedSyncPlanBundle): Set<MixedPlanItemKey> {
    val userLevelExistingIds = bundle.userLevelExistingSubscriptionIds
    return allMixedPlanItemKeys(bundle).filterTo(linkedSetOf()) { key ->
        key.scope == MixedPlanItemScope.USER || key.stableId !in userLevelExistingIds
    }
}

/** Skill 操作转为项目级勾选键。 */
private fun SyncPlanOperation.selectionKey(type: ArtifactType): MixedPlanItemKey =
    MixedPlanItemKey(MixedPlanItemScope.PROJECT, type, subscriptionId, targetTool)

/** MCP 操作转为项目级勾选键。 */
private fun com.ttxp.aisync.domain.McpSyncPlanOperation.selectionKey(type: ArtifactType): MixedPlanItemKey =
    MixedPlanItemKey(MixedPlanItemScope.PROJECT, type, subscriptionId, targetTool)

/** Rule 操作转为项目级勾选键。 */
private fun com.ttxp.aisync.domain.RuleSyncPlanOperation.selectionKey(type: ArtifactType): MixedPlanItemKey =
    MixedPlanItemKey(MixedPlanItemScope.PROJECT, type, subscriptionId, targetTool)

/** 一次性用户计划使用中央制品 ID 与目标工具形成稳定键。 */
private fun CentralUserSyncPlan.selectionKey(): MixedPlanItemKey =
    MixedPlanItemKey(MixedPlanItemScope.USER, artifactType, artifactId, targetTool)

/**
 * 新同步中心的统一只读计划确认窗。
 *
 * 订阅管理允许一次范围同时包含 Skill、MCP、Rule，因此这里用类型页签展示三套原生计划模型。
 * [onConfirm] 只返回已经过滤的计划集合；调用方仍必须交给对应执行服务重新规划和校验，窗口本身
 * 不接触数据库或项目文件。
 *
 * @param bundle 三类规划器产生的原始只读计划。
 * @param mcpSummariesByArtifactId MCP SecretRef 与摘要安全状态，用于复用旧同步中心的执行阻断规则。
 * @param isBusy 是否正在执行；忙碌时禁止重复确认和关闭窗口。
 * @param executionError 最近一次执行错误；失败时窗口保持打开并展示该摘要。
 * @param loadSkillDiffPreview 用户点击 Skill 操作“查看 Diff”时的按需只读加载器；不改变任何执行授权。
 * @param loadUserSkillDiffPreview 用户点击用户级 Skill“查看 Diff”时的按需只读加载器。
 * @param loadMcpDiffPreview 用户点击项目级 MCP 操作“查看 Diff”时的旧计划证据复核加载器。
 * @param loadUserMcpDiffPreview 用户点击用户级 MCP 操作“查看 Diff”时的完整重规划加载器。
 * @param onConfirm 用户确认后的安全计划回调。
 * @param onDismiss 用户取消确认窗口的回调。
 */
@Composable
internal fun MixedSyncPlanDialog(
    bundle: MixedSyncPlanBundle,
    mcpSummariesByArtifactId: Map<String, McpCentralArtifactSummary>,
    isBusy: Boolean,
    executionError: String?,
    loadSkillDiffPreview: suspend (SyncPlanOperation) -> List<com.ttxp.aisync.domain.SkillVariantFileDiff>,
    loadUserSkillDiffPreview: suspend (CentralUserSyncPlan) -> List<com.ttxp.aisync.domain.SkillVariantFileDiff>,
    loadMcpDiffPreview: suspend (McpSyncPlanOperation) -> com.ttxp.aisync.domain.McpCentralComparison,
    loadUserMcpDiffPreview: suspend (CentralUserSyncPlan) -> com.ttxp.aisync.domain.McpCentralComparison,
    onConfirm: (PreparedMixedExecution) -> Unit,
    onDismiss: () -> Unit,
) {
    var validateMcpWithCli by remember(bundle) { mutableStateOf(false) }
    var conflictOverwriteSkillSubscriptionIds by remember(bundle) { mutableStateOf<Set<String>>(emptySet()) }
    var skillDiffState by remember(bundle) { mutableStateOf<SkillSyncDiffWindowState?>(null) }
    var mcpDiffState by remember(bundle) { mutableStateOf<McpSyncDiffWindowState?>(null) }
    var ruleDiffOperation by remember(bundle) { mutableStateOf<com.ttxp.aisync.domain.RuleSyncPlanOperation?>(null) }
    var selectedItemKeys by remember(bundle) {
        mutableStateOf(defaultSelectedMixedPlanItemKeys(bundle))
    }
    var removedItemKeys by remember(bundle) { mutableStateOf<Set<MixedPlanItemKey>>(emptySet()) }
    val coroutineScope = rememberCoroutineScope()
    val availableTypes = buildList {
        if (bundle.skillPlans.isNotEmpty() || bundle.userPlans.any { it.artifactType == ArtifactType.SKILL }) {
            add(ArtifactType.SKILL)
        }
        if (bundle.mcpPlans.isNotEmpty() || bundle.userPlans.any { it.artifactType == ArtifactType.MCP }) {
            add(ArtifactType.MCP)
        }
        if (bundle.rulePlans.isNotEmpty() || bundle.userPlans.any { it.artifactType == ArtifactType.RULE }) {
            add(ArtifactType.RULE)
        }
    }
    var selectedType by remember(bundle) { mutableStateOf(availableTypes.firstOrNull() ?: ArtifactType.SKILL) }
    val prepared = remember(
        bundle,
        mcpSummariesByArtifactId,
        validateMcpWithCli,
        conflictOverwriteSkillSubscriptionIds,
        selectedItemKeys,
    ) {
        prepareMixedExecution(
            bundle = bundle,
            mcpSummariesByArtifactId = mcpSummariesByArtifactId,
            validateMcpWithCli = validateMcpWithCli,
            conflictOverwriteSkillSubscriptionIds = conflictOverwriteSkillSubscriptionIds,
            selectedItemKeys = selectedItemKeys,
        )
    }
    /*
     * “×”只移除本次确认窗中的展示与执行项，不删除数据库订阅或本地配置。过滤后的计划仍保留
     * 原项目容器，便于复用三类原生预览面板并保持项目名、警告和 Diff 能力。
     */
    val visibleSkillPlans = bundle.skillPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            operation.selectionKey(ArtifactType.SKILL) !in removedItemKeys
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val visibleMcpPlans = bundle.mcpPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            operation.selectionKey(ArtifactType.MCP) !in removedItemKeys
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val visibleRulePlans = bundle.rulePlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            operation.selectionKey(ArtifactType.RULE) !in removedItemKeys
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val visibleUserPlans = bundle.userPlans.filter { plan -> plan.selectionKey() !in removedItemKeys }
    val allSkillOperations = visibleSkillPlans.flatMap(SyncPlan::operations)
    val allMcpOperations = visibleMcpPlans.flatMap(McpSyncPlan::operations)
    val allRuleOperations = visibleRulePlans.flatMap(RuleSyncPlan::operations)
    val allStates = buildList {
        addAll(allSkillOperations.map { operation -> operation.state })
        addAll(allMcpOperations.map { operation -> operation.state })
        addAll(allRuleOperations.map { operation -> operation.state })
        addAll(visibleUserPlans.map(CentralUserSyncPlan::state))
    }
    val totalOperationCount = allSkillOperations.size + allMcpOperations.size + allRuleOperations.size + visibleUserPlans.size
    val artifactIds = buildSet {
        allSkillOperations.forEach { add(it.artifactId) }
        allMcpOperations.forEach { add(it.artifactId) }
        allRuleOperations.forEach { add(it.artifactId) }
        visibleUserPlans.forEach { add(it.artifactId) }
    }
    val projectIds = buildSet {
        visibleSkillPlans.forEach { add(it.projectId) }
        visibleMcpPlans.forEach { add(it.projectId) }
        visibleRulePlans.forEach { add(it.projectId) }
    }
    val toolNames = buildSet {
        allSkillOperations.forEach { add(it.targetTool.displayName) }
        allMcpOperations.forEach { add(it.targetTool.displayName) }
        allRuleOperations.forEach { add(it.targetTool.displayName) }
        visibleUserPlans.forEach { add(it.targetTool.displayName) }
    }.sorted().joinToString(" / ")
    val selectedProjectSubscriptionIds = selectedItemKeys
        .filterTo(linkedSetOf()) { key -> key.scope == MixedPlanItemScope.PROJECT }
        .mapTo(linkedSetOf(), MixedPlanItemKey::stableId)
    // 即使用户把全部安全项取消勾选，也允许确认“本次不执行”，以便上层撤销由拖拽计划暂存的订阅。
    val hasExplicitlyExcludedItems = allMixedPlanItemKeys(bundle).any { key -> key !in selectedItemKeys }

    /** 更新单行二次确认状态；使用不可变集合替换以确保 Compose 正确重组。 */
    fun updateItemSelection(key: MixedPlanItemKey, checked: Boolean) {
        if (isBusy || key in removedItemKeys) return
        selectedItemKeys = if (checked) selectedItemKeys + key else selectedItemKeys - key
        if (!checked && key.artifactType == ArtifactType.SKILL) {
            // 取消执行项时同步撤销其高风险授权，避免用户重新勾选后沿用此前不可见的强制覆盖选择。
            conflictOverwriteSkillSubscriptionIds = conflictOverwriteSkillSubscriptionIds - key.stableId
        }
    }

    /** 从本次确认清单移除一行；该动作不调用任何仓储或文件写入服务。 */
    fun removeItem(key: MixedPlanItemKey) {
        if (isBusy) return
        selectedItemKeys = selectedItemKeys - key
        removedItemKeys = removedItemKeys + key
        if (key.artifactType == ArtifactType.SKILL) {
            conflictOverwriteSkillSubscriptionIds = conflictOverwriteSkillSubscriptionIds - key.stableId
        }
    }

    SyncPlanConfirmationWindow(
        artifactLabel = "项目",
        scopeLabel = bundle.scopeLabel,
        artifactCount = artifactIds.size,
        subscriptionCount = totalOperationCount,
        projectCount = projectIds.size + visibleUserPlans.map(CentralUserSyncPlan::targetTool).distinct().size,
        toolNames = toolNames,
        metrics = listOf(
            SyncPlanMetric(
                label = "可执行",
                value = prepared.skillPlans.sumOf { plan -> plan.operations.size } +
                    prepared.mcpPlans.sumOf { plan -> plan.operations.size } +
                    prepared.rulePlans.sumOf { plan -> plan.operations.size } + prepared.userPlans.size,
                color = SyncSuccess,
            ),
            SyncPlanMetric(
                label = "冲突",
                value = allStates.count { state -> state in setOf(SyncState.CONFLICT, SyncState.UNMANAGED) },
                color = SyncConflict,
            ),
            SyncPlanMetric(
                label = "待创建",
                value = allStates.count { state -> state == SyncState.MISSING },
                color = SyncPending,
            ),
            SyncPlanMetric(
                label = "本地修改",
                value = allStates.count { state -> state == SyncState.LOCAL_MODIFIED },
                color = SyncConflict,
            ),
        ),
        warning = buildList {
            // 计划风险跟随各协议、项目和具体操作展示；顶部只保留无法归属到单行的全局读取或执行错误。
            bundle.userLevelDiscoveryWarning?.takeIf(String::isNotBlank)?.let(::add)
            executionError?.takeIf(String::isNotBlank)?.let(::add)
        }.joinToString(" ").ifBlank { null },
        isBusy = isBusy,
        confirmEnabled = !prepared.isEmpty || hasExplicitlyExcludedItems,
        onConfirm = { onConfirm(prepared) },
        onDismiss = onDismiss,
        windowTitle = "同步计划",
        showScopeFacts = false,
        footerConfirmation = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectedType == ArtifactType.MCP && allMcpOperations.isNotEmpty()) {
                    Checkbox(
                        checked = validateMcpWithCli,
                        enabled = !isBusy,
                        onCheckedChange = { checked -> validateMcpWithCli = checked },
                    )
                    Text("执行后运行 MCP CLI 验收", fontSize = 10.sp)
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                // 页签与下方统一计划卡共用 20dp 内容边距，形成稳定的左侧对齐线。
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                availableTypes.forEach { type ->
                    val selected = type == selectedType
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) SyncCenterV2Purple else Color.White,
                        border = BorderStroke(1.dp, if (selected) SyncCenterV2Purple else SyncCenterV2Border),
                        onClick = { selectedType = type },
                    ) {
                        Text(
                            text = type.displayName,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 7.dp),
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                // 用户级和项目级属于同一确认范围，必须共用一个滚动容器；各协议面板在该模式下
                // 只按内容自然展开，不再创建会互相争夺高度的嵌套 LazyColumn。
                key(selectedType) {
                    Column(
                        // 宽屏确认窗中卡片若紧贴内容区边缘会显得被横向拉扯。统一滚动层负责提供
                        // 适度左右留白，使用户级与项目级分组整体向中间收拢且保持完全相同的宽度。
                        modifier = Modifier.fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                    when (selectedType) {
                    ArtifactType.SKILL -> {
                        val userPlans = visibleUserPlans.filter { it.artifactType == ArtifactType.SKILL }
                        if (userPlans.isEmpty() && allSkillOperations.isEmpty()) {
                            MixedPlanTabEmptyState(ArtifactType.SKILL)
                        } else {
                            UserTargetPlanPanel(
                                plans = userPlans,
                                selectedItemKeys = selectedItemKeys,
                                selectionEnabled = !isBusy,
                                onSelectionChange = ::updateItemSelection,
                                onRemove = ::removeItem,
                                modifier = Modifier.fillMaxWidth(),
                                embeddedInParentScroll = true,
                                onViewDiff = { plan ->
                                    val target = SkillSyncDiffTarget(
                                        stableKey = "user:${plan.artifactId}:${plan.targetTool.name}",
                                        artifactName = plan.artifactName,
                                        targetTool = plan.targetTool,
                                        targetPath = requireNotNull(plan.targetPath),
                                        revisionLabel = plan.activeVersionId ?: plan.centralContentHash.take(12),
                                        targetScopeLabel = "当前用户",
                                    )
                                    skillDiffState = SkillSyncDiffWindowState(target = target)
                                    coroutineScope.launch {
                                        runCatching { loadUserSkillDiffPreview(plan) }
                                            .onSuccess { files ->
                                                if (skillDiffState?.target?.stableKey == target.stableKey) {
                                                    skillDiffState = SkillSyncDiffWindowState(target = target, files = files)
                                                }
                                            }
                                            .onFailure { error ->
                                                if (skillDiffState?.target?.stableKey == target.stableKey) {
                                                    skillDiffState = SkillSyncDiffWindowState(
                                                        target = target,
                                                        error = error.message ?: "生成用户级 Skill Diff 失败。",
                                                    )
                                                }
                                            }
                                    }
                                },
                            )
                            if (allSkillOperations.isNotEmpty()) {
                                visibleSkillPlans.forEach { plan ->
                                    UnifiedPlanGroupHeader(plan.projectName, plan.operations.size)
                                    plan.operations.forEach { operation ->
                                        UnifiedPlanOperationCard(
                                            presentation = operation.toUnifiedPresentation(
                                                scopeLabel = plan.projectName,
                                                userLevelExists = operation.subscriptionId in bundle.userLevelExistingSubscriptionIds,
                                            ),
                                            selected = operation.subscriptionId in selectedProjectSubscriptionIds,
                                            selectionEnabled = !isBusy,
                                            onSelectionChange = { checked ->
                                                updateItemSelection(operation.selectionKey(ArtifactType.SKILL), checked)
                                            },
                                            onRemove = { removeItem(operation.selectionKey(ArtifactType.SKILL)) },
                                            onViewDiff = {
                                            // 先打开加载态子窗口，再在当前确认窗的协程作用域内按需读取正文。
                                            // 结果回来时只更新仍然打开的同一操作，用户提前关闭后不得被异步结果重新弹出。
                                            val target = operation.toSkillSyncDiffTarget()
                                            skillDiffState = SkillSyncDiffWindowState(target = target)
                                            coroutineScope.launch {
                                                runCatching { loadSkillDiffPreview(operation) }
                                                    .onSuccess { files ->
                                                        if (skillDiffState?.target?.stableKey == target.stableKey) {
                                                            skillDiffState = SkillSyncDiffWindowState(
                                                                target = target,
                                                                files = files,
                                                            )
                                                        }
                                                    }
                                                    .onFailure { error ->
                                                        if (skillDiffState?.target?.stableKey == target.stableKey) {
                                                            skillDiffState = SkillSyncDiffWindowState(
                                                                target = target,
                                                                error = error.message ?: "生成 Skill Diff 失败。",
                                                            )
                                                        }
                                                    }
                                            }
                                        },
                                            forceOverwrite = operation.subscriptionId in conflictOverwriteSkillSubscriptionIds,
                                            // “目标缺失/创建”没有可覆盖的现场；只有具备目标 Hash、可信
                                            // 基线和 Diff 的 Skill 本地修改或双边冲突才提供强制覆盖控件。
                                            onForceOverwriteChange = if (shouldShowConflictOverwriteControl(operation)) {
                                                { checked ->
                                                    if (!isBusy) {
                                                        conflictOverwriteSkillSubscriptionIds = if (checked) {
                                                            conflictOverwriteSkillSubscriptionIds + operation.subscriptionId
                                                        } else {
                                                            conflictOverwriteSkillSubscriptionIds - operation.subscriptionId
                                                        }
                                                        if (checked) {
                                                            // 覆盖授权同时把本条操作纳入本次执行范围。
                                                            selectedItemKeys = selectedItemKeys +
                                                                operation.selectionKey(ArtifactType.SKILL)
                                                        }
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ArtifactType.MCP -> {
                        val userPlans = visibleUserPlans.filter { it.artifactType == ArtifactType.MCP }
                        if (userPlans.isEmpty() && allMcpOperations.isEmpty()) {
                            MixedPlanTabEmptyState(ArtifactType.MCP)
                        } else {
                            UserTargetPlanPanel(
                                plans = userPlans,
                                selectedItemKeys = selectedItemKeys,
                                selectionEnabled = !isBusy,
                                onSelectionChange = ::updateItemSelection,
                                onRemove = ::removeItem,
                                modifier = Modifier.fillMaxWidth(),
                                embeddedInParentScroll = true,
                                onViewDiff = { plan ->
                                    val target = McpSyncDiffTarget(
                                        stableKey = "user:${plan.artifactId}:${plan.targetTool.name}",
                                        artifactName = plan.artifactName,
                                        targetTool = plan.targetTool,
                                        targetPath = requireNotNull(plan.targetPath),
                                        targetScopeLabel = "当前用户",
                                        revisionLabel = plan.activeVersionId ?: plan.centralContentHash.take(12),
                                    )
                                    mcpDiffState = McpSyncDiffWindowState(target = target)
                                    coroutineScope.launch {
                                        runCatching { loadUserMcpDiffPreview(plan) }
                                            .onSuccess { comparison ->
                                                if (mcpDiffState?.target?.stableKey == target.stableKey) {
                                                    mcpDiffState = McpSyncDiffWindowState(target, comparison)
                                                }
                                            }
                                            .onFailure { error ->
                                                if (mcpDiffState?.target?.stableKey == target.stableKey) {
                                                    mcpDiffState = McpSyncDiffWindowState(
                                                        target = target,
                                                        error = error.message ?: "生成用户级 MCP Diff 失败。",
                                                    )
                                                }
                                            }
                                    }
                                },
                            )
                            if (allMcpOperations.isNotEmpty()) {
                                visibleMcpPlans.forEach { plan ->
                                    UnifiedPlanGroupHeader(plan.projectName, plan.operations.size)
                                    plan.operations.forEach { operation ->
                                        UnifiedPlanOperationCard(
                                            presentation = operation.toUnifiedPresentation(
                                                scopeLabel = plan.projectName,
                                                userLevelExists = operation.subscriptionId in bundle.userLevelExistingSubscriptionIds,
                                                summary = mcpSummariesByArtifactId[operation.artifactId],
                                            ),
                                            selected = operation.subscriptionId in selectedProjectSubscriptionIds,
                                            selectionEnabled = !isBusy,
                                            onSelectionChange = { checked ->
                                                updateItemSelection(operation.selectionKey(ArtifactType.MCP), checked)
                                            },
                                            onRemove = { removeItem(operation.selectionKey(ArtifactType.MCP)) },
                                            onViewDiff = {
                                                val target = McpSyncDiffTarget(
                                                    stableKey = "project:${operation.subscriptionId}",
                                                    artifactName = operation.artifactName,
                                                    targetTool = operation.targetTool,
                                                    targetPath = operation.targetPath,
                                                    targetScopeLabel = "项目当前",
                                                    revisionLabel = operation.activeVersionId,
                                                )
                                                mcpDiffState = McpSyncDiffWindowState(target = target)
                                                coroutineScope.launch {
                                                    runCatching { loadMcpDiffPreview(operation) }
                                                        .onSuccess { comparison ->
                                                            if (mcpDiffState?.target?.stableKey == target.stableKey) {
                                                                mcpDiffState = McpSyncDiffWindowState(target, comparison)
                                                            }
                                                        }
                                                        .onFailure { error ->
                                                            if (mcpDiffState?.target?.stableKey == target.stableKey) {
                                                                mcpDiffState = McpSyncDiffWindowState(
                                                                    target = target,
                                                                    error = error.message ?: "生成项目级 MCP Diff 失败。",
                                                                )
                                                            }
                                                        }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ArtifactType.RULE -> {
                        val userPlans = visibleUserPlans.filter { it.artifactType == ArtifactType.RULE }
                        if (userPlans.isEmpty() && allRuleOperations.isEmpty()) {
                            MixedPlanTabEmptyState(ArtifactType.RULE)
                        } else {
                            UserTargetPlanPanel(
                                plans = userPlans,
                                selectedItemKeys = selectedItemKeys,
                                selectionEnabled = !isBusy,
                                onSelectionChange = ::updateItemSelection,
                                onRemove = ::removeItem,
                                modifier = Modifier.fillMaxWidth(),
                                embeddedInParentScroll = true,
                            )
                            if (allRuleOperations.isNotEmpty()) {
                                visibleRulePlans.forEach { plan ->
                                    UnifiedPlanGroupHeader(plan.projectName, plan.operations.size)
                                    plan.operations.forEach { operation ->
                                        UnifiedPlanOperationCard(
                                            presentation = operation.toUnifiedPresentation(
                                                scopeLabel = plan.projectName,
                                                userLevelExists = operation.subscriptionId in bundle.userLevelExistingSubscriptionIds,
                                            ),
                                            selected = operation.subscriptionId in selectedProjectSubscriptionIds,
                                            selectionEnabled = !isBusy,
                                            onSelectionChange = { checked ->
                                                updateItemSelection(operation.selectionKey(ArtifactType.RULE), checked)
                                            },
                                            onRemove = { removeItem(operation.selectionKey(ArtifactType.RULE)) },
                                            onViewDiff = (operation.contentDiff ?: operation.auxiliaryContainerDiff)?.let {
                                                { ruleDiffOperation = operation }
                                            },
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
            // 子 Diff 窗口在同步计划 DialogWindow 的内容组合层级中创建，从而继承正确 owner；
            // 它只展示应用服务返回的不可变数据，不会读取或写入项目文件。
            skillDiffState?.let { state ->
                SkillSyncDiffWindow(state = state, onDismiss = { skillDiffState = null })
            }
            mcpDiffState?.let { state ->
                McpSyncDiffWindow(state = state, onDismiss = { mcpDiffState = null })
            }
            ruleDiffOperation?.let { operation ->
                RuleSyncDiffWindow(operation = operation, onDismiss = { ruleDiffOperation = null })
            }
        }
    }
}

/**
 * 复用旧同步中心已经验证过的放行规则，生成真正可提交执行器的计划。
 *
 * UNMANAGED 随用户对整份计划的最终确认默认进入执行集合，并继续转换为精确订阅 ID 授权；真正的
 * `LOCAL_MODIFIED` 和 `CONFLICT` 不借用该默认接管。只有同时位于
 * [conflictOverwriteSkillSubscriptionIds] 且具备完整 Hash、基线和 Diff 证据的 Skill 本地修改或
 * 双边冲突可进入执行集合。MCP 缺少 SecretRef/摘要异常、Rule 不兼容/执行协议未开放仍固定阻断。Skill 文件删除也
 * 随整份计划的最终确认默认接受，后端继续通过 [PreparedMixedExecution.confirmDeletes] 传递明确授权。
 */
internal fun prepareMixedExecution(
    bundle: MixedSyncPlanBundle,
    mcpSummariesByArtifactId: Map<String, McpCentralArtifactSummary>,
    selectedItemKeys: Set<MixedPlanItemKey> = allMixedPlanItemKeys(bundle),
    validateMcpWithCli: Boolean = false,
    conflictOverwriteSkillSubscriptionIds: Set<String> = emptySet(),
): PreparedMixedExecution {
    val skillPlans = bundle.skillPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            operation.selectionKey(ArtifactType.SKILL) in selectedItemKeys &&
                (
                    operation.operationType != SyncOperationType.CONFLICT ||
                        operation.state == SyncState.UNMANAGED ||
                        (
                            operation.isEligibleConflictOverwrite() &&
                                operation.subscriptionId in conflictOverwriteSkillSubscriptionIds
                            )
                    )
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val mcpPlans = bundle.mcpPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            val summary = mcpSummariesByArtifactId[operation.artifactId]
            val metadataSafe = summary?.missingSecretRefKeys.orEmpty().isEmpty() &&
                summary?.warnings.orEmpty().isEmpty()
            val operationSafe = operation.operationType != SyncOperationType.CONFLICT ||
                operation.state == SyncState.UNMANAGED
            operation.selectionKey(ArtifactType.MCP) in selectedItemKeys && metadataSafe && operationSafe
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val rulePlans = bundle.rulePlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            val operationSafe = operation.operationType != SyncOperationType.CONFLICT ||
                operation.state == SyncState.UNMANAGED
            operation.selectionKey(ArtifactType.RULE) in selectedItemKeys &&
                operation.executionSupported && operation.compatibility.allowed && operationSafe
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val userPlans = bundle.userPlans.filter { plan ->
        plan.selectionKey() in selectedItemKeys &&
            plan.executionSupported &&
            (
                plan.operationType != SyncOperationType.CONFLICT ||
                    plan.state == SyncState.UNMANAGED
                )
    }
    return PreparedMixedExecution(
        skillPlans = skillPlans,
        mcpPlans = mcpPlans,
        rulePlans = rulePlans,
        unmanagedSkillSubscriptionIds = skillPlans.flatMap(SyncPlan::operations)
            .filter { operation -> operation.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf()) { operation -> operation.subscriptionId },
        conflictOverwriteSkillSubscriptionIds = skillPlans.flatMap(SyncPlan::operations)
            .filter { operation ->
                operation.isEligibleConflictOverwrite() && operation.subscriptionId in conflictOverwriteSkillSubscriptionIds
            }
            .mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId),
        unmanagedMcpSubscriptionIds = mcpPlans.flatMap(McpSyncPlan::operations)
            .filter { operation -> operation.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf()) { operation -> operation.subscriptionId },
        unmanagedRuleSubscriptionIds = rulePlans.flatMap(RuleSyncPlan::operations)
            .filter { operation -> operation.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf()) { operation -> operation.subscriptionId },
        userPlans = userPlans,
        allowUserUnmanagedOverwrite = true,
        confirmDeletes = true,
        validateMcpWithCli = validateMcpWithCli,
    )
}

/**
 * 在协议页签顶部展示用户级一次性计划。
 *
 * 用户级计划没有项目订阅和基线，因此只显示真实目标、状态、动作与原因。空列表不占据高度；
 * 多个用户目标使用紧凑卡片纵向排列，项目原生计划继续由下方既有面板展示。
 *
 * @param plans 当前协议的可见用户级计划；空列表会直接返回且不占布局空间。
 * @param selectedItemKeys 当前仍被勾选执行的稳定计划键集合。
 * @param selectionEnabled 是否允许修改勾选状态；执行或加载期间应传入 false。
 * @param onSelectionChange 用户切换勾选状态时的回调，不直接触发任何文件写入。
 * @param onRemove 用户从本次确认清单移除一项时的回调，不删除订阅或目标文件。
 * @param modifier 面板尺寸策略。
 * @param embeddedInParentScroll 是否由统一计划父容器负责整体滚动；为 `true` 时按内容自然展开。
 * @param onViewDiff 当前协议用户级计划按需打开完整只读 Diff 的回调；Rule 保持为空。
 */
@Composable
private fun UserTargetPlanPanel(
    plans: List<CentralUserSyncPlan>,
    selectedItemKeys: Set<MixedPlanItemKey>,
    selectionEnabled: Boolean,
    onSelectionChange: (MixedPlanItemKey, Boolean) -> Unit,
    onRemove: (MixedPlanItemKey) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp),
    embeddedInParentScroll: Boolean = false,
    onViewDiff: ((CentralUserSyncPlan) -> Unit)? = null,
) {
    if (plans.isEmpty()) return
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        UnifiedPlanGroupHeader("当前用户", plans.size)
        if (embeddedInParentScroll) {
            plans.forEach { plan ->
                UserTargetPlanCard(
                    plan,
                    selectedItemKeys,
                    selectionEnabled,
                    onSelectionChange,
                    onRemove,
                    onViewDiff,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                items(
                    items = plans,
                    key = { plan -> "${plan.artifactId}-${plan.targetTool.name}" },
                ) { plan ->
                    UserTargetPlanCard(
                        plan,
                        selectedItemKeys,
                        selectionEnabled,
                        onSelectionChange,
                        onRemove,
                        onViewDiff,
                    )
                }
            }
        }
    }
}

/** 统一渲染一条用户级计划卡；滚动策略由父面板决定，卡片本身不持有滚动状态。 */
@Composable
private fun UserTargetPlanCard(
    plan: CentralUserSyncPlan,
    selectedItemKeys: Set<MixedPlanItemKey>,
    selectionEnabled: Boolean,
    onSelectionChange: (MixedPlanItemKey, Boolean) -> Unit,
    onRemove: (MixedPlanItemKey) -> Unit,
    onViewDiff: ((CentralUserSyncPlan) -> Unit)?,
) {
    val itemKey = plan.selectionKey()
    UnifiedPlanOperationCard(
        presentation = plan.toUnifiedPresentation(),
        selected = itemKey in selectedItemKeys,
        selectionEnabled = selectionEnabled,
        onSelectionChange = { checked -> onSelectionChange(itemKey, checked) },
        onRemove = { onRemove(itemKey) },
        onViewDiff = onViewDiff?.takeIf {
            plan.fileDiffs.isNotEmpty() || plan.artifactType == ArtifactType.MCP
        }?.let { callback ->
            { callback(plan) }
        },
    )
}

/** 用户级与项目级共用的计划分组标题，避免作用域不同导致字号、间距和计数文案漂移。 */
@Composable
private fun UnifiedPlanGroupHeader(label: String, operationCount: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(
            "$operationCount 项操作",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 9.sp,
        )
    }
}

/**
 * 用户级和项目级共用的计划卡展示数据。
 *
 * 该模型只统一信息顺序和视觉，不改变三类协议的执行对象。用户级没有订阅基线时 [baselineHash]
 * 保持为空，界面显示“无”；不得为了视觉一致伪造安全证据。
 */
private data class UnifiedPlanPresentation(
    val stableKey: String,
    val scopeLabel: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: String,
    val state: SyncState,
    val operationLabel: String,
    val centralHash: String,
    val targetHash: String?,
    val baselineHash: String?,
    val warnings: List<String>,
    val fileDiffs: List<FileDiff> = emptyList(),
    val differenceLines: List<String> = emptyList(),
    val userLevelExists: Boolean = false,
)

/**
 * 判断统一计划卡是否应展示 Skill 强制覆盖授权。
 *
 * CREATE/MISSING 没有既有目标可覆盖；读取错误形成的无证据冲突也不能展示一个永远无法生效的控件。
 * 有可信基线的 LOCAL_MODIFIED 与双边 CONFLICT 均可逐项选择放弃项目修改并恢复中央版本。
 * 该门槛与执行准备阶段共用领域证据判断，避免 UI 与安全过滤规则漂移。
 */
internal fun shouldShowConflictOverwriteControl(operation: SyncPlanOperation): Boolean =
    operation.isEligibleConflictOverwrite()

/** 把一次性用户级计划投影为统一卡片；真实执行仍保留 [CentralUserSyncPlan]。 */
private fun CentralUserSyncPlan.toUnifiedPresentation(): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "user:$artifactId:${targetTool.name}",
    scopeLabel = "当前用户",
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath?.toString() ?: "无可执行目标",
    state = state,
    operationLabel = operationType.mixedPlanDisplayName(),
    centralHash = centralContentHash,
    targetHash = targetContentHash,
    baselineHash = null,
    warnings = listOf(explanation),
    fileDiffs = fileDiffs,
    differenceLines = mcpDifferences.map { difference ->
        "${difference.fieldPath}：${difference.beforeSummary ?: "不存在"} → ${difference.afterSummary ?: "不存在"}"
    },
)

/** 把项目级 Skill 操作投影为统一卡片，保留文件差异和用户级重复提示。 */
private fun SyncPlanOperation.toUnifiedPresentation(
    scopeLabel: String,
    userLevelExists: Boolean,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "project:$subscriptionId",
    scopeLabel = scopeLabel,
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath.toString(),
    state = state,
    operationLabel = operationType.mixedPlanDisplayName(),
    centralHash = centralHash,
    targetHash = targetHash,
    baselineHash = baselineHash,
    warnings = warnings,
    fileDiffs = fileDiffs,
    userLevelExists = userLevelExists,
)

/** 把项目级 MCP 操作投影为统一卡片，结构化差异使用与用户级相同的文本位置。 */
private fun McpSyncPlanOperation.toUnifiedPresentation(
    scopeLabel: String,
    userLevelExists: Boolean,
    summary: McpCentralArtifactSummary?,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "project:$subscriptionId",
    scopeLabel = scopeLabel,
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath.toString(),
    state = state,
    operationLabel = operationType.mixedPlanDisplayName(),
    centralHash = centralHash,
    targetHash = targetServerHash,
    baselineHash = baselineHash,
    warnings = buildList {
        addAll(warnings)
        addAll(summary?.warnings.orEmpty())
        if (!summary?.missingSecretRefKeys.isNullOrEmpty()) {
            add("缺少环境变量：${summary.missingSecretRefKeys.joinToString()}")
        }
    }.distinct(),
    differenceLines = differences.map { difference ->
        "${difference.fieldPath}：${difference.beforeSummary ?: "不存在"} → ${difference.afterSummary ?: "不存在"}"
    },
    userLevelExists = userLevelExists,
)

/** 把项目级 Rule 操作投影为统一卡片；正文与 AGENTS 辅助入口 Diff 仍由专用窗口分面展示。 */
private fun RuleSyncPlanOperation.toUnifiedPresentation(
    scopeLabel: String,
    userLevelExists: Boolean,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "project:$subscriptionId",
    scopeLabel = scopeLabel,
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath.toString(),
    state = state,
    operationLabel = operationType.mixedPlanDisplayName(),
    centralHash = centralHash,
    targetHash = targetHash,
    baselineHash = baselineTargetHash,
    warnings = warnings,
    differenceLines = buildList {
        contentDiff?.takeIf { it.changeType != com.ttxp.aisync.domain.RuleContentChangeType.NO_CHANGE }?.let {
            add("规则正文存在差异，可打开 Diff 查看逐行内容。")
        }
        auxiliaryContainerDiff
            ?.takeIf { it.changeType != com.ttxp.aisync.domain.RuleContentChangeType.NO_CHANGE }
            ?.let { add("AGENTS.md 引用存在差异，可打开 Diff 查看逐行内容。") }
    },
    userLevelExists = userLevelExists,
)

/**
 * 渲染用户级与项目级完全相同的计划操作卡。
 *
 * @param presentation 中立展示数据，不可交给任何执行器。
 * @param selected 是否纳入本次执行范围。
 * @param selectionEnabled 是否允许修改选择和授权。
 * @param onSelectionChange 勾选变化回调，只更新确认窗状态。
 * @param onRemove 从本次确认清单移除；不删除订阅或目标文件。
 * @param onViewDiff 打开协议专用只读 Diff；为空时不展示入口。
 * @param forceOverwrite 是否已授权覆盖项目级真实双边 Skill 冲突。
 * @param onForceOverwriteChange 覆盖授权回调；仅符合条件的项目级 Skill 非空。
 */
@Composable
private fun UnifiedPlanOperationCard(
    presentation: UnifiedPlanPresentation,
    selected: Boolean,
    selectionEnabled: Boolean,
    onSelectionChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onViewDiff: (() -> Unit)? = null,
    forceOverwrite: Boolean = false,
    onForceOverwriteChange: ((Boolean) -> Unit)? = null,
) {
    var detailsExpanded by remember(presentation.stableKey, presentation.fileDiffs, presentation.differenceLines) {
        mutableStateOf(false)
    }
    val statusColor = when (presentation.state) {
        SyncState.IN_SYNC -> SyncSuccess
        SyncState.OUTDATED, SyncState.MISSING -> SyncPending
        SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED -> SyncConflict
    }
    val cardColor = when (presentation.state) {
        SyncState.IN_SYNC -> Color(0xFFF3FAF6)
        SyncState.OUTDATED, SyncState.MISSING -> Color(0xFFFFFBEB)
        SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED -> Color(0xFFFEF2F2)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = cardColor,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.65f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = selected,
                    enabled = selectionEnabled,
                    onCheckedChange = onSelectionChange,
                )
                Text(
                    "${presentation.artifactName} → ${presentation.targetTool.displayName}",
                    modifier = Modifier.weight(1f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(shape = RoundedCornerShape(10.dp), color = SyncCenterV2PurpleSoft) {
                    Text(
                        presentation.scopeLabel,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        color = SyncCenterV2Purple,
                        fontSize = 8.sp,
                    )
                }
                if (presentation.userLevelExists) {
                    Text("用户级已存在", color = SyncPending, fontSize = 8.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "${presentation.operationLabel} · ${presentation.state.displayName}",
                    color = statusColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (onViewDiff != null) {
                    TextButton(onClick = onViewDiff) {
                        Text("查看 Diff${presentation.fileDiffs.takeIf { it.isNotEmpty() }?.let { "（${it.size}）" }.orEmpty()}", fontSize = 9.sp)
                    }
                }
                TextButton(enabled = selectionEnabled, onClick = onRemove) {
                    Text("移除", color = MaterialTheme.colorScheme.error, fontSize = 9.sp)
                }
            }
            if (presentation.userLevelExists) {
                Text(
                    "已存在 ${presentation.targetTool.displayName} 用户级配置；项目级默认不勾选，手动勾选后仍会写入项目。",
                    color = SyncPending,
                    fontSize = 9.sp,
                )
            }
            Text(
                presentation.targetPath,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                maxLines = 1,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("中央 ${presentation.centralHash.take(12)}", fontSize = 9.sp)
                Text("· 目标 ${presentation.targetHash?.take(12) ?: "不存在"}", fontSize = 9.sp)
                Text("· 基线 ${presentation.baselineHash?.take(12) ?: "无"}", fontSize = 9.sp)
            }
            presentation.warnings.forEach { warning ->
                Text("⚠ $warning", color = statusColor, fontSize = 9.sp, maxLines = 2)
            }
            val detailCount = presentation.fileDiffs.size + presentation.differenceLines.size
            if (detailCount > 0) {
                val added = presentation.fileDiffs.count { diff -> diff.changeType == FileChangeType.ADD }
                val modified = presentation.fileDiffs.count { diff -> diff.changeType == FileChangeType.MODIFY }
                val deleted = presentation.fileDiffs.count { diff -> diff.changeType == FileChangeType.DELETE }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (presentation.fileDiffs.isNotEmpty()) {
                            "文件变化 ${presentation.fileDiffs.size} · 新增 $added · 修改 $modified · 删除 $deleted"
                        } else {
                            "结构化差异 ${presentation.differenceLines.size} 项"
                        },
                        modifier = Modifier.weight(1f),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { detailsExpanded = !detailsExpanded }) {
                        Text(if (detailsExpanded) "收起明细" else "展开明细（$detailCount）", fontSize = 9.sp)
                    }
                }
                if (detailsExpanded) {
                    presentation.fileDiffs.take(20).forEach { diff ->
                        val marker = when (diff.changeType) {
                            FileChangeType.ADD -> "+"
                            FileChangeType.MODIFY -> "~"
                            FileChangeType.DELETE -> "-"
                            FileChangeType.UNCHANGED -> "="
                        }
                        Text("$marker ${diff.relativePath}", fontSize = 8.sp)
                    }
                    presentation.differenceLines.take(20).forEach { line -> Text("• $line", fontSize = 8.sp) }
                    if (detailCount > 20) Text("另有 ${detailCount - 20} 项。", fontSize = 8.sp)
                }
            }
            if (onForceOverwriteChange != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = forceOverwrite,
                        enabled = selectionEnabled,
                        onCheckedChange = onForceOverwriteChange,
                    )
                    Text("强制使用中央版本覆盖项目 Skill", color = SyncConflict, fontSize = 9.sp)
                }
            }
        }
    }
}

/**
 * 展示当前协议页签已经没有任何计划项的真实空状态。
 *
 * 计划项可能在确认窗内被逐条移除，因此这里不引导用户返回其他页面，避免把本地展示结果错误描述成
 * 订阅关系缺失。该组件不提供写入或重新规划入口。
 *
 * @param type 当前协议类型，用于生成与页签一致的提示文本。
 */
@Composable
private fun MixedPlanTabEmptyState(type: ArtifactType) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "当前 ${type.displayName} 页签没有计划项。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
    }
}

/**
 * 生成统一计划确认窗中用户级目标的中文状态标签。
 *
 * 领域状态已经提供中文 [SyncState.displayName]，操作类型则在此 UI 边界显式转换，避免把
 * `IN_SYNC`、`NO_CHANGE` 等内部协议枚举泄露给用户。该函数只格式化文本，不改变计划状态、
 * 执行授权或 MCP/Skill/Rule 的同步行为。
 *
 * @param state 中央内容与用户级目标比较得到的只读同步状态。
 * @param operationType 当前计划建议的操作类型；执行前仍由对应服务重新规划与校验。
 * @return 格式为“状态 · 操作”的中文短标签，例如“已同步 · 无变化”。
 */
internal fun mixedUserPlanStatusLabel(
    state: SyncState,
    operationType: SyncOperationType,
): String = "${state.displayName} · ${operationType.mixedPlanDisplayName()}"

/** 用户级计划操作的中文展示名；只服务于确认窗，不修改领域枚举的持久化名称。 */
private fun SyncOperationType.mixedPlanDisplayName(): String = when (this) {
    SyncOperationType.CREATE -> "创建"
    SyncOperationType.UPDATE -> "更新"
    SyncOperationType.DELETE -> "删除"
    SyncOperationType.NO_CHANGE -> "无变化"
    SyncOperationType.CONFLICT -> "冲突"
}
