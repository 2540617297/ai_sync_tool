package com.ttxp.aisync.ui.syncv2

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.CentralUserConfigurationSyncService
import com.ttxp.aisync.application.CentralUserMcpSyncState
import com.ttxp.aisync.application.DeploymentStatusService
import com.ttxp.aisync.application.McpSyncExecutionApproval
import com.ttxp.aisync.application.McpSyncExecutionService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.RuleSyncExecutionApproval
import com.ttxp.aisync.application.RuleSyncExecutionService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.SyncExecutionService
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.application.UserEnvironmentDiscoveryService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.SyncExecutionApproval
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncCenterTab
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * 新同步中心主按钮、模式页签和选中边框使用的当前主题主色。
 *
 * 保留原属性名用于控制本次改动范围，但值必须从 [MaterialTheme] 动态读取；禁止重新写死紫色，否则
 * 设置页切换颜色时同步中心会与侧栏和其它页面脱节。
 */
internal val SyncCenterV2Purple: Color
    @Composable get() = MaterialTheme.colorScheme.primary

/** 新同步中心选中态的当前主题浅容器色，不覆盖红/橙/绿业务状态。 */
internal val SyncCenterV2PurpleSoft: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer

/** 页面卡片与输入框共用的浅灰描边。 */
internal val SyncCenterV2Border = Color(0xFFE2E8F0)

/** 页面卡片的中性浅背景，用于挂载入口和拖拽落点。 */
internal val SyncCenterV2PanelBackground = Color(0xFFF8FAFC)

/**
 * 一次需要在快照刷新完成后处理的中央制品定位请求。
 *
 * 页面由 [com.ttxp.aisync.ui.RetainedContentHost] 常驻保留，制品库中新导入的 MCP 可能尚未进入旧快照；
 * 因此请求不能在刷新前消费，必须携带到本次加载成功回调中再解析。
 *
 * @property artifactId 中央制品稳定 ID。
 * @property artifactType 用于防止不同协议制品 ID 被错误定位。
 * @property projectId 可选精确项目 ID；来自项目 Skill 副本右键快捷入口时，只允许预选该项目。
 */
internal data class ArtifactFocusAfterRefresh(
    val artifactId: String,
    val artifactType: ArtifactType,
    val projectId: String? = null,
)

/**
 * 制品库快捷同步所需的用户级目标存在性检查结果。
 *
 * 该结果只决定同步中心是否预选“当前用户”及其工具，不构成写入授权。Skill 通过用户级专用规划器
 * 实时校验标准目标目录，MCP 通过单 Server 状态检查验证精确名称；任一工具读取失败时保留其它工具
 * 的有效结论，并用 [warning] 提醒用户手动复核，避免一次局部权限问题清空全部可证明目标。
 *
 * @property existingTools 已证明存在当前中央制品目标的工具集合；内容可以一致或不同。
 * @property warning 不含文件正文、密钥或原始异常的可选安全提示。
 */
private data class UserTargetNavigationInspection(
    val existingTools: Set<ToolType>,
    val warning: String? = null,
)

/**
 * 只读检查一次制品库快捷跳转关联的用户级目标。
 *
 * @param service 中央制品到用户级目标的专用规划/检查服务；方法不会调用执行入口。
 * @param request 已携带稳定中央 ID 和协议类型的导航请求。
 * @return 已存在工具及安全警告；Rule 当前无统一用户级写入协议，固定返回空集合。
 * 失败条件：单工具路径不可读或中央快照异常时降级为 [UserTargetNavigationInspection.warning]，不会
 * 抛出原始读取异常。副作用：只读取中央快照与用户级标准路径，不写用户文件、订阅或扫描缓存；
 * 应在 IO 线程调用。
 */
private fun inspectNavigationUserTargets(
    service: CentralUserConfigurationSyncService,
    request: ArtifactFocusAfterRefresh,
): UserTargetNavigationInspection = when (request.artifactType) {
    ArtifactType.SKILL -> {
        val existingTools = linkedSetOf<ToolType>()
        var failedToolCount = 0
        ToolType.entries.forEach { tool ->
            runCatching { service.plan(request.artifactId, ArtifactType.SKILL, tool) }
                .onSuccess { plan ->
                    // MISSING 是唯一可证明目标不存在的状态；IN_SYNC 与 UNMANAGED 都表示用户目录
                    // 已有真实 Skill，应带入编排供用户决定保持不变或接管更新。
                    if (plan.state != SyncState.MISSING && plan.executionSupported) existingTools += tool
                }
                .onFailure {
                    // 单工具目标异常不得阻断其它独立目录的判断；原始异常可能含路径细节，界面只报数量。
                    failedToolCount += 1
                }
        }
        UserTargetNavigationInspection(
            existingTools = existingTools,
            warning = if (failedToolCount > 0) {
                "有 $failedToolCount 个用户级 Skill 目标无法安全检查，请手动复核同步目标。"
            } else {
                null
            },
        )
    }

    ArtifactType.MCP -> runCatching { service.inspectMcpUserSyncStates() }
        .fold(
            onSuccess = { snapshot ->
                val existingTools = snapshot.statesByArtifact[request.artifactId]
                    .orEmpty()
                    .filterValues { state ->
                        state == CentralUserMcpSyncState.SYNCED || state == CentralUserMcpSyncState.DIFFERENT
                    }
                    .keys
                UserTargetNavigationInspection(
                    existingTools = existingTools,
                    warning = snapshot.warnings.takeIf(List<String>::isNotEmpty)?.joinToString("；"),
                )
            },
            onFailure = {
                UserTargetNavigationInspection(
                    existingTools = emptySet(),
                    warning = "用户级 MCP 状态读取失败，本次仅按已有项目订阅初始化编排。",
                )
            },
        )

    ArtifactType.RULE -> {
        val existingTools = linkedSetOf<ToolType>()
        var failedToolCount = 0
        ToolType.entries.forEach { tool ->
            runCatching { service.plan(request.artifactId, ArtifactType.RULE, tool) }
                .onSuccess { plan ->
                    if (plan.state != SyncState.MISSING && plan.executionSupported) existingTools += tool
                }
                .onFailure { failedToolCount += 1 }
        }
        UserTargetNavigationInspection(
            existingTools = existingTools,
            warning = if (failedToolCount > 0) {
                "有 $failedToolCount 个用户级 Rule 目标无法安全检查，请手动复核同步目标。"
            } else {
                null
            },
        )
    }
}

/**
 * 一条已经完成自身提交或回滚后的隔离执行失败。
 *
 * 只保存安全展示字段和异常摘要，不记录配置正文、MCP Header、Token 或环境变量密钥解析值。调用方
 * 会继续执行其它条目，最终逐行汇总，让某个 Codex 目标失败时 Cursor 等独立目标仍可成功保留。
 */
internal data class MixedExecutionFailure(
    val artifactType: ArtifactType,
    val artifactName: String,
    val projectName: String?,
    val targetTool: ToolType,
    val message: String,
) {
    /** 转换为用户可直接定位“制品 × 工具 × 作用域”的单行错误。 */
    fun displayMessage(): String {
        val targetScope = projectName?.let { "$it · ${targetTool.displayName}" }
            ?: "用户级 · ${targetTool.displayName}"
        return "${artifactType.displayName} $artifactName → $targetScope：$message"
    }
}

/**
 * 汇总逐项失败并保留每条定位信息。
 *
 * @param failures 已按实际执行顺序收集的失败；允许为空。
 * @return 空列表返回 null，否则每项独占一行，便于用户区分 Codex 与 Cursor 的独立结果。
 */
internal fun mixedExecutionFailureMessage(failures: List<MixedExecutionFailure>): String? =
    failures.takeIf { items -> items.isNotEmpty() }?.joinToString(
        separator = "\n",
        prefix = "以下 ${failures.size} 项同步失败，其它已成功项不会回滚：\n",
    ) { failure -> "• ${failure.displayMessage()}" }

/**
 * 生成一次混合计划执行后的真实结果摘要。
 *
 * 计划展示数与实际执行数必须分开：未授权高风险操作、不可执行、无需执行和未选择项从未进入执行器，不能
 * 被“成功”数量吸收。成功执行但没有净写入也单独说明，避免用户把校验成功误认为文件已经更新。
 *
 * @param prepared 用户最终确认的安全计划以及确认时冻结的未执行分类统计。
 * @param successfulItemCount 实际进入执行器且成功完成的项目数量，可包含没有净写入的安全校验。
 * @param failureCount 实际进入执行器但失败的项目数量。
 * @param writtenItemCount 实际产生净文件或配置写入的项目数量。
 * @param scanSummary 成功写入后的项目扫描缓存刷新摘要。
 * @param modifiedUserTargetCount 发生净写入的用户级目标数量。
 * @return 可直接展示给用户的单段中文摘要，不包含配置正文或敏感值。
 */
internal fun mixedExecutionCompletionMessage(
    prepared: PreparedMixedExecution,
    successfulItemCount: Int,
    failureCount: Int,
    writtenItemCount: Int,
    scanSummary: String,
    modifiedUserTargetCount: Int,
): String = buildString {
    val executedItemCount = successfulItemCount + failureCount
    append("逐项同步完成：计划显示 ${prepared.displayedItemCount} 项，实际执行 $executedItemCount 项，")
    append("成功 $successfulItemCount 项，失败 $failureCount 项。")
    if (writtenItemCount == 0) {
        append(" 本次没有同步项产生文件写入。")
    } else {
        append(" 成功写入 $writtenItemCount 项。")
    }
    append(
        " 未执行：未授权高风险操作 ${prepared.unapprovedOverwriteCount} 项、不可执行 ${prepared.blockedItemCount} 项、" +
            "无需执行 ${prepared.noActionItemCount} 项、未选择 ${prepared.unselectedDirectItemCount} 项。",
    )
    append(" $scanSummary")
    if (prepared.userPlans.isNotEmpty()) append(" 用户级成功写入 $modifiedUserTargetCount 项。")
    append(" 执行日志与相关备份已保留。")
}

/**
 * 在前序 MCP 单元可能更新共享配置文件后，为下一 Server 刷新容器 Hash。
 *
 * 只允许共享文件 Hash 等容器派生字段变化；用户确认的订阅、项目、工具、Revision、中央 Server
 * Hash、当前 Server Hash、状态和动作必须保持不变。任一业务字段漂移都按过期计划拒绝，不能借
 * “逐项重规划”扩大用户授权。
 *
 * @param approvedPlan 确认窗口放行且只包含一个 Server 的原计划。
 * @param planningService MCP 专用只读规划服务。
 * @return 使用最新共享文件 Hash、仍与原授权业务字段一致的单 Server 计划。
 * @throws IllegalArgumentException 输入不是单操作计划或实时计划发生业务漂移时抛出。
 */
internal fun refreshIsolatedMcpPlan(
    approvedPlan: McpSyncPlan,
    planningService: McpSyncPlanningService,
): McpSyncPlan {
    require(approvedPlan.operations.size == 1) { "MCP 隔离重规划只接受一条 Server 操作。" }
    val approved = approvedPlan.operations.single()
    val freshPlan = planningService.buildPlans(setOf(approved.subscriptionId)).singleOrNull()
        ?: throw IllegalArgumentException("MCP 订阅已移除或无法重新规划：${approved.artifactName}")
    val fresh = freshPlan.operations.singleOrNull()
        ?: throw IllegalArgumentException("MCP 实时计划未返回唯一 Server：${approved.artifactName}")
    require(
        freshPlan.projectId == approvedPlan.projectId &&
            fresh.subscriptionId == approved.subscriptionId &&
            fresh.artifactId == approved.artifactId &&
            fresh.targetTool == approved.targetTool &&
            fresh.targetPath == approved.targetPath &&
            fresh.activeVersionId == approved.activeVersionId &&
            fresh.centralHash == approved.centralHash &&
            fresh.targetServerHash == approved.targetServerHash &&
            fresh.operationType == approved.operationType &&
            fresh.state == approved.state,
    ) {
        "MCP Server 在确认后发生业务变化，请重新生成计划：${approved.artifactName}"
    }
    return freshPlan.copy(operations = listOf(fresh))
}

/**
 * 在前序受管 Rule 可能更新共享入口文件或 manifest 后，为下一规则刷新容器 Hash。
 *
 * 允许变化的只有入口文件/manifest 的组合 Hash；订阅身份、Revision、中央和目标规则 Hash、动作
 * 与状态均须和用户确认时一致。这样既能串行更新同一容器，又不会默许外部修改或中央版本漂移。
 */
internal fun refreshIsolatedRulePlan(
    approvedPlan: RuleSyncPlan,
    planningService: RuleSyncPlanningService,
): RuleSyncPlan {
    require(approvedPlan.operations.size == 1) { "Rule 隔离重规划只接受一条规则操作。" }
    val approved = approvedPlan.operations.single()
    val freshPlan = planningService.buildPlans(setOf(approved.subscriptionId)).singleOrNull()
        ?: throw IllegalArgumentException("Rule 订阅已移除或无法重新规划：${approved.artifactName}")
    val fresh = freshPlan.operations.singleOrNull()
        ?: throw IllegalArgumentException("Rule 实时计划未返回唯一规则：${approved.artifactName}")
    require(
        freshPlan.projectId == approvedPlan.projectId &&
            fresh.subscriptionId == approved.subscriptionId &&
            fresh.artifactId == approved.artifactId &&
            fresh.targetTool == approved.targetTool &&
            fresh.targetPath == approved.targetPath &&
            fresh.activeVersionId == approved.activeVersionId &&
            fresh.centralHash == approved.centralHash &&
            fresh.desiredTargetHash == approved.desiredTargetHash &&
            fresh.targetHash == approved.targetHash &&
            fresh.operationType == approved.operationType &&
            fresh.state == approved.state &&
            fresh.auxiliaryAppendApprovalRequired == approved.auxiliaryAppendApprovalRequired,
    ) {
        "Rule 在确认后发生业务变化，请重新生成计划：${approved.artifactName}"
    }
    return freshPlan.copy(operations = listOf(fresh))
}

/**
 * 只在指定快照中解析制品库跳转目标。
 *
 * @param snapshot 已完成最新数据库读取的同步中心快照，不能传入页面激活前的缓存。
 * @param request 制品库产生的一次性定位请求。
 * @return ID 和类型都匹配的 ACTIVE 制品；目标已停用、删除或类型不符时返回 `null`。
 */
internal fun resolveArtifactFocusAfterRefresh(
    snapshot: SyncCenterV2Snapshot,
    request: ArtifactFocusAfterRefresh,
): SyncCenterArtifactItem? = snapshot.artifacts.firstOrNull { artifact ->
    artifact.id == request.artifactId && artifact.type == request.artifactType
}

/**
 * 新版同步中心入口。
 *
 * 页面只编排持久订阅和一次性订阅 ID 范围：项目文件读取由三类规划服务完成，项目文件写入只允许
 * 通过三类执行服务。即使一次计划同时包含 Skill、MCP、Rule，执行时仍保持协议隔离。
 *
 * @param skillPlanningService Skill 订阅与目录计划服务。
 * @param skillExecutionService Skill 原子目录替换和项目级补偿执行服务。
 * @param mcpPlanningService MCP Server 级规划服务。
 * @param mcpExecutionService MCP 共享配置局部写入与 CLI 验证服务。
 * @param rulePlanningService Rule 独立文件/受管区块规划服务。
 * @param ruleExecutionService Rule 单文件或双文件补偿执行服务。
 * @param projectWorkspaceService 项目扫描服务；仅在同步执行器确认项目文件修改成功后刷新对应项目，
 * 原子替换 SQLite 扫描缓存，不扫描未执行、NO_CHANGE、失败或已回滚的项目。
 * @param onProjectScanCacheChanged 至少一个成功修改项目完成重新扫描后的应用级失效通知；调用方据此
 * 让制品库等常驻页面丢弃旧项目副本快照。
 * @param initialSnapshot 启动统一刷新时由根组件预先生成的实时快照；首次进入直接复用。仅当启动
 * 状态检查失败或独立使用本页面时为空，此时页面只加载元数据且状态显示“待检查”。
 * @param isActive 当前是否为侧栏正在展示的页面。页面重新激活时只重读元数据并保留仍有效的最近
 * 检查状态，不自动重新计算全部目标 Hash。
 * @param requestedArtifactId 制品库跳转带入的一次性中央制品 ID。
 * @param requestedArtifactType 跳转制品类型，用于校验 ID 并定位拖拽编排左侧卡片。
 * @param requestedProjectId 可选精确项目 ID；非空时右侧只预选该项目并放入本次 Skill。
 * @param onArtifactRequestConsumed 请求成功定位或确认失效后的清理回调。
 * @param centralUserSyncService 中央制品到当前操作系统用户配置的一次性规划/执行服务；用户目录
 * 不注册为项目，也不创建订阅或项目扫描缓存。
 * @param userEnvironmentDiscoveryService 用户级配置只读发现服务；生成项目计划时用于提前提示同名、
 * 同工具用户级配置，扫描结果只影响默认勾选，不参与写入授权。
 * @param deploymentStatusService 三协议实时部署状态聚合服务；只读检查复用规划器，不产生执行授权。
 */
@Composable
internal fun SyncCenterV2Screen(
    skillPlanningService: SyncPlanningService,
    skillExecutionService: SyncExecutionService,
    mcpPlanningService: McpSyncPlanningService,
    mcpExecutionService: McpSyncExecutionService,
    rulePlanningService: RuleSyncPlanningService,
    ruleExecutionService: RuleSyncExecutionService,
    projectWorkspaceService: ProjectWorkspaceService,
    centralUserSyncService: CentralUserConfigurationSyncService,
    userEnvironmentDiscoveryService: UserEnvironmentDiscoveryService,
    deploymentStatusService: DeploymentStatusService,
    onProjectScanCacheChanged: () -> Unit,
    initialSnapshot: SyncCenterV2Snapshot? = null,
    isActive: Boolean = true,
    requestedArtifactId: String? = null,
    requestedArtifactType: ArtifactType? = null,
    requestedProjectId: String? = null,
    initialSelectedTab: SyncCenterTab = SyncCenterTab.DRAG_ORCHESTRATION,
    onSelectedTabChanged: (SyncCenterTab) -> Unit = {},
    onArtifactRequestConsumed: () -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    // 首次组合恢复上次正常退出时的页签；页签内部草稿仍由页面 remember 保留且不会跨进程恢复。
    var selectedMode by remember { mutableStateOf(initialSelectedTab) }

    /**
     * 更新同步中心顶层页签并把最后界面位置报告给窗口生命周期。
     *
     * @param tab 拖拽编排、订阅管理或部署状态页签，不可为空。
     * @return 无返回值；不会生成计划、执行同步或修改任何项目文件。正常退出时窗口层会持久化该值。
     */
    fun selectSyncCenterTab(tab: SyncCenterTab) {
        selectedMode = tab
        onSelectedTabChanged(tab)
    }
    // 根组件已经在启动统一遮罩期间生成实时快照；首次进入直接复用，不能再次计算全部订阅目标
    // Hash。若启动状态检查失败导致该值为空，页面只加载数据库元数据并显示“待检查”。
    var snapshot by remember(initialSnapshot) { mutableStateOf(initialSnapshot) }
    var initialSnapshotPending by remember(initialSnapshot) { mutableStateOf(initialSnapshot != null) }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var selectedTreeSubscriptionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedDragProjectIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var dragUserTargetSelected by remember { mutableStateOf(false) }
    var dragAssignments by remember { mutableStateOf<List<DragAssignment>>(emptyList()) }
    var userDragAssignments by remember { mutableStateOf<List<UserDragAssignment>>(emptyList()) }
    var focusedArtifactId by remember { mutableStateOf<String?>(null) }
    var planBundle by remember { mutableStateOf<MixedSyncPlanBundle?>(null) }
    var planExecutionError by remember { mutableStateOf<String?>(null) }

    /**
     * 刷新页面快照不会改动订阅或项目文件。刷新后裁剪已失效的临时选择，避免删除项目/订阅后旧 ID
     * 继续进入计划。拖拽草稿允许尚未创建订阅 ID，因此刷新时只能裁剪失效 ID，不能因为 ID 集合为空
     * 就删除整条草稿；已被外部取消的临时订阅同时移出临时工具标记。[focusAfterRefresh] 非空时，
     * 只有本次刷新成功后才定位并消费请求，禁止用保留页面中的旧快照提前判断制品不存在。
     *
     * @param successMessage 刷新成功后显示的可选状态文案。
     * @param focusAfterRefresh 需要基于本次新快照处理的制品定位请求；普通刷新传 `null`。
     * @param warningMessage 数据加载成功后仍需保留的非阻断警告；用于提示同步成功但个别项目重扫失败。
     * @param inspectLiveState 是否调用三类规划器读取项目目标并计算实时 Hash。自动进入页面固定为
     * `false`；只有用户主动刷新、订阅变更或同步执行完成后才传 `true`。
     */
    fun reloadSnapshot(
        successMessage: String? = null,
        focusAfterRefresh: ArtifactFocusAfterRefresh? = null,
        warningMessage: String? = null,
        inspectLiveState: Boolean = false,
    ) {
        // 制品库跳转是新编排会话。先快照旧草稿供 IO 层撤销临时订阅，成功后再完整替换页面状态；
        // 若撤销或加载失败则保留旧界面和一次性请求，避免“界面清空但数据库残留临时订阅”。
        val assignmentsToDiscardForNavigation = if (focusAfterRefresh == null) emptyList() else dragAssignments
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    if (focusAfterRefresh != null && assignmentsToDiscardForNavigation.isNotEmpty()) {
                        discardProvisionalDragSubscriptions(
                            assignments = assignmentsToDiscardForNavigation,
                            skillPlanningService = skillPlanningService,
                            mcpPlanningService = mcpPlanningService,
                            rulePlanningService = rulePlanningService,
                        )
                    }
                    val loaded = loadSyncCenterV2Snapshot(
                        skillPlanningService = skillPlanningService,
                        mcpPlanningService = mcpPlanningService,
                        rulePlanningService = rulePlanningService,
                        projectWorkspaceService = projectWorkspaceService,
                        inspectLiveState = inspectLiveState,
                    )
                    /*
                     * 制品库快捷定位 Skill/MCP 时同步检查用户级三工具目标。普通刷新不增加文件访问；
                     * 检查结果只初始化编排，真正生成和执行计划时仍由用户级服务重新规划并复核 Hash。
                     */
                    val userTargetInspection = focusAfterRefresh?.let { request ->
                        inspectNavigationUserTargets(centralUserSyncService, request)
                    }
                    loaded to userTargetInspection
                }
            }.onSuccess { (loadedSnapshot, userTargetInspection) ->
                /*
                 * 仅重读元数据时保留本会话最近一次明确检查得到的状态，但只保留仍然存在的订阅。
                 * 这样页面往返不会重复 Hash，也不会把已删除订阅的旧状态挂到新数据上；从未检查过
                 * 的会话保持空状态，项目树明确显示“待检查”。
                 */
                val validLoadedSubscriptionIds = loadedSnapshot.subscriptions
                    .mapTo(hashSetOf()) { view -> view.subscription.id }
                val previousSnapshot = snapshot
                val loaded = if (!inspectLiveState && previousSnapshot != null) {
                    loadedSnapshot.copy(
                        statesBySubscriptionId = previousSnapshot.statesBySubscriptionId
                            .filterKeys(validLoadedSubscriptionIds::contains),
                        baselineSubscriptionIds = previousSnapshot.baselineSubscriptionIds
                            .intersect(validLoadedSubscriptionIds),
                    )
                } else {
                    loadedSnapshot
                }
                snapshot = loaded
                val validSubscriptionIds = loaded.subscriptions.mapTo(hashSetOf()) { view -> view.subscription.id }
                val validProjectIds = loaded.projects.mapTo(hashSetOf()) { project -> project.id }
                val validArtifactIds = loaded.artifacts.mapTo(hashSetOf()) { artifact -> artifact.id }
                selectedTreeSubscriptionIds = selectedTreeSubscriptionIds.intersect(validSubscriptionIds)
                selectedDragProjectIds = selectedDragProjectIds.intersect(validProjectIds)
                dragAssignments = dragAssignments.mapNotNull { assignment ->
                    val keptIdsByTool = assignment.subscriptionIdsByTool.filterValues { subscriptionId ->
                        subscriptionId in validSubscriptionIds
                    }
                    assignment.copy(
                        subscriptionIdsByTool = keptIdsByTool,
                        provisionalTools = assignment.provisionalTools
                            .intersect(keptIdsByTool.keys)
                            .filterTo(linkedSetOf()) { tool ->
                                val subscriptionId = keptIdsByTool[tool]
                                subscriptionId !in loaded.baselineSubscriptionIds
                            },
                    ).takeIf {
                        assignment.projectId in validProjectIds && assignment.targetTools.isNotEmpty()
                    }
                }
                // 用户级草稿没有数据库订阅可裁剪，只按最新 ACTIVE 中央制品保留；工具集合来自封闭枚举。
                userDragAssignments = userDragAssignments.filter { assignment ->
                    assignment.artifact.id in validArtifactIds
                }
                successMessage?.let { statusMessage = it }
                // 重载开始时会清空旧错误；仅在新快照读取成功后恢复本次操作产生的非阻断警告。
                warningMessage?.let { errorMessage = it }
                focusAfterRefresh?.let { request ->
                    // 无论目标随后仍有效与否，新跳转都不继承上一次保留页面中的项目、草稿和计划。
                    selectedDragProjectIds = emptySet()
                    dragUserTargetSelected = false
                    dragAssignments = emptyList()
                    userDragAssignments = emptyList()
                    focusedArtifactId = null
                    planBundle = null
                    planExecutionError = null
                    val requested = resolveArtifactFocusAfterRefresh(loaded, request)
                    if (requested == null) {
                        errorMessage = "请求同步的中央制品已停用或移除。"
                    } else {
                        selectSyncCenterTab(SyncCenterV2Mode.DRAG_ORCHESTRATION)
                        focusedArtifactId = requested.id
                        /*
                         * Skill 的 IN_SYNC/UNMANAGED 与 MCP 的 SYNCED/DIFFERENT 都证明用户目标真实
                         * 存在；内容差异只影响后续计划是否要求接管，不应让既有作用域从编排中消失。
                         * 缺失、停用或无法判断的目标不能被猜测为存在。
                         */
                        val existingUserTools = userTargetInspection?.existingTools.orEmpty()
                        val freshDraft = freshArtifactNavigationDraft(
                            snapshot = loaded,
                            artifact = requested,
                            existingUserTools = existingUserTools,
                            requestedProjectId = request.projectId,
                        )
                        selectedDragProjectIds = freshDraft.selectedProjectIds
                        dragAssignments = freshDraft.assignments
                        dragUserTargetSelected = freshDraft.userTargetSelected
                        userDragAssignments = freshDraft.userAssignments
                        statusMessage =
                            if (request.projectId != null && freshDraft.selectedProjectIds.isEmpty()) {
                                "已定位 ${requested.type.displayName}：${requested.name}，但目标项目或该项目副本已失效，请返回制品库刷新后重试。"
                            } else if (freshDraft.selectedProjectIds.isEmpty() && !freshDraft.userTargetSelected) {
                                "已定位 ${requested.type.displayName}：${requested.name}；暂无项目副本或已有订阅，请手动选择目标项目。"
                            } else {
                                buildString {
                                    append("已定位 ${requested.type.displayName}：${requested.name}，并重新选择 ")
                                    append("${freshDraft.selectedProjectIds.size} 个相关项目")
                                    if (freshDraft.userTargetSelected) {
                                        append("、当前用户")
                                    }
                                    append("。")
                                }
                            }
                        userTargetInspection?.warning?.let { warning -> errorMessage = warning }
                    }
                    // 只有加载成功后才能确认请求有效或失效；加载失败时保留请求，用户重新进入页面可重试。
                    onArtifactRequestConsumed()
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "加载新版同步中心失败。"
            }
            isBusy = false
        }
    }

    /**
     * 按精确订阅 ID 和显式制品类型映射构建混合计划。
     *
     * 调用方必须已经切换到 IO 线程。类型映射来自页面快照或拖拽草稿，不能根据订阅 ID 格式猜测；
     * 三类规划器仍分别接收自己的 ID 集合，避免跨协议规划。
     */
    fun buildMixedPlanBundle(
        subscriptionIds: Set<String>,
        typeBySubscriptionId: Map<String, ArtifactType>,
        scopeLabel: String,
    ): MixedSyncPlanBundle {
        val skillIds = subscriptionIds.filterTo(linkedSetOf()) {
            typeBySubscriptionId[it] == ArtifactType.SKILL
        }
        val mcpIds = subscriptionIds.filterTo(linkedSetOf()) {
            typeBySubscriptionId[it] == ArtifactType.MCP
        }
        val ruleIds = subscriptionIds.filterTo(linkedSetOf()) {
            typeBySubscriptionId[it] == ArtifactType.RULE
        }
        val plannedBundle = MixedSyncPlanBundle(
            scopeLabel = scopeLabel,
            skillPlans = if (skillIds.isEmpty()) emptyList() else skillPlanningService.buildPlans(skillIds),
            mcpPlans = if (mcpIds.isEmpty()) emptyList() else mcpPlanningService.buildPlans(mcpIds),
            rulePlans = if (ruleIds.isEmpty()) emptyList() else rulePlanningService.buildPlans(ruleIds),
        )
        /*
         * 用户级扫描失败不能被解释为“不存在”，否则重复项目级配置会被默认勾选。失败时保留项目
         * 计划并附加显式警告；扫描成功才计算精确订阅 ID，用户仍可在确认窗手动强制勾选。
         */
        return runCatching { userEnvironmentDiscoveryService.scan() }
            .fold(
                onSuccess = { userSnapshot ->
                    plannedBundle.copy(
                        userLevelExistingSubscriptionIds = findSubscriptionsWithUserLevelCounterpart(
                            bundle = plannedBundle,
                            userArtifacts = userSnapshot.artifacts,
                        ),
                    )
                },
                onFailure = { error ->
                    plannedBundle.copy(
                        userLevelDiscoveryWarning =
                            "用户级配置扫描失败，无法自动判断重复项：${error.message ?: "未知错误"}",
                    )
                },
            )
    }

    /**
     * 使用明确订阅 ID 生成三类计划。空集合直接提示，不允许调用任一规划器的“全部”兜底接口，
     * 从而保证项目按钮、树勾选和拖拽编排都不会扩大用户选择范围。
     */
    fun generatePlans(subscriptionIds: Set<String>, scopeLabel: String) {
        val currentSnapshot = snapshot ?: return
        if (subscriptionIds.isEmpty()) {
            statusMessage = "当前范围没有可生成计划的订阅。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            planExecutionError = null
            runCatching {
                withContext(Dispatchers.IO) {
                    buildMixedPlanBundle(
                        subscriptionIds = subscriptionIds,
                        typeBySubscriptionId = currentSnapshot.artifactTypeBySubscriptionId,
                        scopeLabel = scopeLabel,
                    )
                }
            }.onSuccess { generated ->
                if (generated.isEmpty) {
                    statusMessage = "当前范围没有有效同步计划。"
                } else {
                    planBundle = generated
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "生成同步计划失败。"
            }
            isBusy = false
        }
    }

    /**
     * 把拖拽草稿转换成只读计划。
     *
     * 生成计划前才为缺失工具创建临时订阅。规划失败会只撤销本次调用新建的订阅；先前成功生成计划
     * 留下的临时订阅继续属于当前草稿，可供用户重试或通过移除/清空显式撤销。
     */
    fun generateDragPlans() {
        val currentAssignments = dragAssignments
        val currentUserAssignments = userDragAssignments
        if (currentAssignments.isEmpty() && currentUserAssignments.isEmpty()) {
            statusMessage = "当前拖拽编排为空。"
            return
        }
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            planExecutionError = null
            runCatching {
                withContext(Dispatchers.IO) {
                    val staged = if (currentAssignments.isEmpty()) {
                        emptyList()
                    } else {
                        stageDragSubscriptions(
                            assignments = currentAssignments,
                            skillPlanningService = skillPlanningService,
                            mcpPlanningService = mcpPlanningService,
                            rulePlanningService = rulePlanningService,
                        )
                    }
                    val newlyCreated = staged.mapIndexedNotNull { index, assignment ->
                        val newTools = assignment.provisionalTools - currentAssignments[index].provisionalTools
                        assignment.copy(provisionalTools = newTools).takeIf { newTools.isNotEmpty() }
                    }
                    try {
                        val subscriptionIds = staged.flatMapTo(linkedSetOf(), DragAssignment::subscriptionIds)
                        val typeBySubscriptionId = buildMap {
                            staged.forEach { assignment ->
                                assignment.subscriptionIds.forEach { subscriptionId ->
                                    put(subscriptionId, assignment.artifact.type)
                                }
                            }
                        }
                        val projectBundle = buildMixedPlanBundle(
                            subscriptionIds = subscriptionIds,
                            typeBySubscriptionId = typeBySubscriptionId,
                            scopeLabel = "拖拽编排",
                        )
                        val userPlans = currentUserAssignments.map { assignment ->
                            centralUserSyncService.plan(
                                artifactId = assignment.artifact.id,
                                artifactType = assignment.artifact.type,
                                targetTool = assignment.targetTool,
                            )
                        }
                        staged to projectBundle.copy(userPlans = userPlans)
                    } catch (error: Throwable) {
                        val cleanupError = runCatching {
                            discardProvisionalDragSubscriptions(
                                assignments = newlyCreated,
                                skillPlanningService = skillPlanningService,
                                mcpPlanningService = mcpPlanningService,
                                rulePlanningService = rulePlanningService,
                            )
                        }.exceptionOrNull()
                        cleanupError?.let(error::addSuppressed)
                        throw error
                    }
                }
            }.onSuccess { (staged, generated) ->
                dragAssignments = staged
                if (generated.isEmpty) {
                    statusMessage = "当前拖拽编排没有有效同步计划。"
                } else {
                    planBundle = generated
                    statusMessage = if (staged.isEmpty()) {
                        "已生成用户级只读计划；确认后才会写入当前用户配置。"
                    } else {
                        "已生成只读计划；本次新项目订阅将在同步成功后保留，用户级目标不创建订阅。"
                    }
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "生成拖拽同步计划失败；本次新建的临时订阅已撤销。"
            }
            isBusy = false
        }
    }

    /**
     * 丢弃一组拖拽分配，并撤销其中尚未通过同步确认的临时订阅。
     *
     * 已有长期订阅不在 [DragAssignment.provisionalTools] 中，绝不会被此流程删除。只有全部撤销成功后
     * 才更新页面草稿，失败时保留原卡片供用户刷新核对。
     */
    fun discardDragAssignments(
        assignmentsToDiscard: List<DragAssignment>,
        successMessage: String,
        afterSuccess: () -> Unit = {},
    ) {
        if (assignmentsToDiscard.isEmpty()) {
            afterSuccess()
            statusMessage = successMessage
            return
        }
        val discardedKeys = assignmentsToDiscard.mapTo(hashSetOf()) { assignment ->
            assignment.projectId to assignment.artifact.id
        }
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            var shouldRefresh = false
            runCatching {
                withContext(Dispatchers.IO) {
                    discardProvisionalDragSubscriptions(
                        assignments = assignmentsToDiscard,
                        skillPlanningService = skillPlanningService,
                        mcpPlanningService = mcpPlanningService,
                        rulePlanningService = rulePlanningService,
                    )
                }
            }.onSuccess {
                dragAssignments = dragAssignments.filterNot { assignment ->
                    (assignment.projectId to assignment.artifact.id) in discardedKeys
                }
                afterSuccess()
                statusMessage = successMessage
                shouldRefresh = assignmentsToDiscard.any { assignment ->
                    assignment.provisionalTools.isNotEmpty()
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "撤销拖拽草稿失败，请刷新订阅管理核对实际状态。"
            }
            isBusy = false
            if (shouldRefresh) reloadSnapshot()
        }
    }

    /**
     * 保存制品卡片二级框确认的完整工具集合，并维护“本次编排范围”。
     *
     * 新增工具只更新内存草稿，并尽量复用页面快照中的启用长期订阅；移除长期订阅工具也只缩小本次
     * 计划范围，不删除订阅或基线。若被移除工具属于本轮生成计划时创建的临时订阅，则必须先在 IO
     * 线程通过对应规划服务撤销，成功后才发布页面状态，避免数据库残留不可见草稿。
     *
     * @param projectId 卡片所属项目稳定 ID。
     * @param artifactId 卡片对应中央制品稳定 ID。
     * @param tools 二级框确认后的完整目标工具集合，不能为空。
     */
    fun changeDragAssignmentTools(
        projectId: String,
        artifactId: String,
        tools: Set<ToolType>,
    ) {
        if (isBusy || tools.isEmpty()) return
        val current = dragAssignments.firstOrNull { assignment ->
            assignment.projectId == projectId && assignment.artifact.id == artifactId
        } ?: return
        val existingSubscriptionIdsByTool = snapshot?.subscriptions
            ?.filter { view ->
                view.subscription.projectId == projectId &&
                    view.subscription.artifactId == artifactId &&
                    view.subscription.enabled
            }
            ?.associate { view -> view.subscription.targetTool to view.subscription.id }
            .orEmpty()
        val updated = replaceDragAssignmentTools(current, tools, existingSubscriptionIdsByTool)
        val provisionalToolsToRemove = removedProvisionalTools(current, tools)

        /** 只替换目标卡片，保留同项目和其它项目的全部编排顺序。 */
        fun publishUpdatedAssignment() {
            dragAssignments = dragAssignments.map { assignment ->
                if (assignment.projectId == projectId && assignment.artifact.id == artifactId) {
                    updated
                } else {
                    assignment
                }
            }
            // 工具范围变化会使已经展示的计划失效；下次执行必须重新生成并按订阅 ID 复核。
            planBundle = null
            planExecutionError = null
            statusMessage = "已调整 ${current.artifact.name} 的目标工具；长期订阅和项目文件保持不变。"
            errorMessage = null
        }

        if (provisionalToolsToRemove.isEmpty()) {
            publishUpdatedAssignment()
            return
        }

        // 只交给撤销器本次取消的临时工具，不能连带删除仍选工具或历史长期订阅。
        val provisionalToolAssignment = current.copy(
            targetTools = provisionalToolsToRemove,
            subscriptionIdsByTool = current.subscriptionIdsByTool.filterKeys { tool ->
                tool in provisionalToolsToRemove
            },
            provisionalTools = provisionalToolsToRemove,
        )
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            var shouldRefresh = false
            runCatching {
                withContext(Dispatchers.IO) {
                    discardProvisionalDragSubscriptions(
                        assignments = listOf(provisionalToolAssignment),
                        skillPlanningService = skillPlanningService,
                        mcpPlanningService = mcpPlanningService,
                        rulePlanningService = rulePlanningService,
                    )
                }
            }.onSuccess {
                publishUpdatedAssignment()
                shouldRefresh = true
            }.onFailure { error ->
                errorMessage = error.message ?: "撤销临时工具订阅失败，卡片状态已保留，请刷新后重试。"
            }
            isBusy = false
            if (shouldRefresh) reloadSnapshot()
        }
    }

    /**
     * 按“单个制品 × 单个工具”隔离执行确认计划，并汇总每一项结果。
     *
     * 每个 Skill/MCP/Rule 操作都进入独立作业和自身补偿边界；某项失败完成回滚后继续下一项，因此
     * Codex MCP 验证失败不会撤销或阻断 Cursor。MCP Server 和受管 Rule 可能共享配置容器，下一项
     * 执行前必须重新规划以刷新前一成功写入产生的新容器 Hash，同时核对用户确认的制品 Revision、
     * 目标内容和动作均未漂移。
     *
     * 执行结束后只重新扫描实际产生成功写入的项目：NO_CHANGE、失败和已回滚项目不进入集合；同一
     * 项目跨协议写入多次只刷新一次。失败按制品、工具、项目逐行展示，已成功条目不做批量回滚。
     */
    fun executePreparedPlans(prepared: PreparedMixedExecution) {
        // Compose 状态只在主线程快照一次；IO 执行期间不读取可变草稿，避免用户操作与清理范围漂移。
        val dragDraftAtConfirmation = dragAssignments
        val userDraftAtConfirmation = userDragAssignments
        val preparedProjectSubscriptionIds = buildSet {
            prepared.skillPlans.flatMap(SyncPlan::operations).forEach { add(it.subscriptionId) }
            prepared.mcpPlans.flatMap(McpSyncPlan::operations).forEach { add(it.subscriptionId) }
            prepared.rulePlans.flatMap(RuleSyncPlan::operations).forEach { add(it.subscriptionId) }
        }
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            planExecutionError = null
            // LinkedHashSet 同时承担去重和稳定顺序职责，确保跨协议重复命中同一项目时只扫描一次。
            val successfulModifiedProjectIds = linkedSetOf<String>()
            var modifiedUserTargetCount = 0
            val failures = mutableListOf<MixedExecutionFailure>()
            val failedProjectSubscriptionIds = linkedSetOf<String>()
            val failedUserTargets = linkedSetOf<Pair<String, ToolType>>()
            var successfulItemCount = 0
            var successfulWriteItemCount = 0
            var draftCleanupWarning: String? = null
            withContext(Dispatchers.IO) {
                // 一次确认只生成一个展示批次 ID；每条操作仍建立独立 job、备份和补偿事务。
                val operationBatchId = UUID.randomUUID().toString()

                splitSkillPlansByOperation(prepared.skillPlans).forEach { isolatedPlan ->
                    val operation = isolatedPlan.operations.single()
                    runCatching {
                        val batchResult = skillExecutionService.executeBatch(
                            plans = listOf(isolatedPlan),
                            approval = SyncExecutionApproval(
                                confirmDeletes = prepared.confirmDeletes,
                                unmanagedOverwriteSubscriptionIds =
                                    prepared.unmanagedSkillSubscriptionIds.intersect(setOf(operation.subscriptionId)),
                                conflictOverwriteSubscriptionIds =
                                    prepared.conflictOverwriteSkillSubscriptionIds.intersect(setOf(operation.subscriptionId)),
                            ),
                            batchId = operationBatchId,
                        )
                        val result = batchResult.results.singleOrNull()
                            ?: error("Skill 隔离执行未返回作业结果。")
                        check(result.success) {
                            result.job.errorMessage ?: "Skill 执行失败且已完成自身回滚。"
                        }
                        // SUCCEEDED 表示发生净写入；NO_CHANGE 只产生 SKIPPED，不需要刷新项目扫描缓存。
                        if (result.records.any { record -> record.stage == SyncExecutionStage.SUCCEEDED }) {
                            successfulModifiedProjectIds += result.job.projectId
                            successfulWriteItemCount += 1
                        }
                    }.onSuccess {
                        successfulItemCount += 1
                    }.onFailure { error ->
                        failedProjectSubscriptionIds += operation.subscriptionId
                        failures += MixedExecutionFailure(
                            artifactType = ArtifactType.SKILL,
                            artifactName = operation.artifactName,
                            projectName = isolatedPlan.projectName,
                            targetTool = operation.targetTool,
                            message = error.message ?: "Skill 同步失败。",
                        )
                    }
                }

                splitMcpPlansByOperation(prepared.mcpPlans).forEach { approvedPlan ->
                    val operation = approvedPlan.operations.single()
                    runCatching {
                        /*
                         * 前一 Server 可能已更新同一 JSON/TOML 文件。重新规划只接受容器 Hash 的合理
                         * 推进；制品 Revision、Server Hash 或动作漂移会由下面的稳定字段校验拒绝。
                         */
                        val executablePlan = refreshIsolatedMcpPlan(approvedPlan, mcpPlanningService)
                        val result = mcpExecutionService.execute(
                            plan = executablePlan,
                            approval = McpSyncExecutionApproval(
                                unmanagedOverwriteSubscriptionIds =
                                    prepared.unmanagedMcpSubscriptionIds.intersect(setOf(operation.subscriptionId)),
                                validateWithCli = prepared.validateMcpWithCli,
                            ),
                            batchId = operationBatchId,
                        )
                        if (result.writes.isNotEmpty()) {
                            successfulModifiedProjectIds += result.projectId
                            successfulWriteItemCount += 1
                        }
                    }.onSuccess {
                        successfulItemCount += 1
                    }.onFailure { error ->
                        failedProjectSubscriptionIds += operation.subscriptionId
                        failures += MixedExecutionFailure(
                            artifactType = ArtifactType.MCP,
                            artifactName = operation.artifactName,
                            projectName = approvedPlan.projectName,
                            targetTool = operation.targetTool,
                            message = error.message ?: "MCP 同步或工具验证失败。",
                        )
                    }
                }

                splitRulePlansByOperation(prepared.rulePlans).forEach { approvedPlan ->
                    val operation = approvedPlan.operations.single()
                    runCatching {
                        // 受管区块共享入口文件和 manifest；逐项重规划避免使用上一条写入前的旧 Hash。
                        val executablePlan = refreshIsolatedRulePlan(approvedPlan, rulePlanningService)
                        val result = ruleExecutionService.execute(
                            plan = executablePlan,
                            approval = RuleSyncExecutionApproval(
                                unmanagedOverwriteSubscriptionIds =
                                    prepared.unmanagedRuleSubscriptionIds.intersect(setOf(operation.subscriptionId)),
                                agentsAppendSubscriptionIds =
                                    prepared.agentsAppendRuleSubscriptionIds.intersect(setOf(operation.subscriptionId)),
                            ),
                            batchId = operationBatchId,
                        )
                        if (result.writes.isNotEmpty()) {
                            successfulModifiedProjectIds += result.projectId
                            successfulWriteItemCount += 1
                        }
                    }.onSuccess {
                        successfulItemCount += 1
                    }.onFailure { error ->
                        failedProjectSubscriptionIds += operation.subscriptionId
                        failures += MixedExecutionFailure(
                            artifactType = ArtifactType.RULE,
                            artifactName = operation.artifactName,
                            projectName = approvedPlan.projectName,
                            targetTool = operation.targetTool,
                            message = error.message ?: "Rule 同步失败。",
                        )
                    }
                }

                /*
                 * 用户级目标本身已经是一项一个安全计划。失败只回滚当前用户目标并继续后续目标；
                 * 用户目录不参与项目扫描缓存或订阅基线。
                 */
                prepared.userPlans.forEach { plan ->
                    runCatching {
                        centralUserSyncService.execute(
                            approvedPlan = plan,
                            allowUnmanagedOverwrite = prepared.allowUserUnmanagedOverwrite,
                            batchId = operationBatchId,
                        )
                    }.onSuccess { result ->
                        successfulItemCount += 1
                        if (result.changed) {
                            modifiedUserTargetCount += 1
                            successfulWriteItemCount += 1
                        }
                    }.onFailure { error ->
                        failedUserTargets += plan.artifactId to plan.targetTool
                        failures += MixedExecutionFailure(
                            artifactType = plan.artifactType,
                            artifactName = plan.artifactName,
                            projectName = null,
                            targetTool = plan.targetTool,
                            message = error.message ?: "用户级同步失败。",
                        )
                    }
                }

                /*
                 * 生成拖拽计划时会暂存缺失订阅。用户在二次确认窗取消勾选或点“×”后，这些未执行
                 * 临时订阅必须撤销；既有长期订阅不在 provisionalTools 中，绝不会被此处删除。
                 */
                val omittedProvisionalAssignments = dragDraftAtConfirmation.mapNotNull { assignment ->
                    val omittedTools = assignment.provisionalTools.filterTo(linkedSetOf()) { tool ->
                        assignment.subscriptionIdsByTool[tool] !in preparedProjectSubscriptionIds
                    }
                    assignment.copy(provisionalTools = omittedTools).takeIf { omittedTools.isNotEmpty() }
                }
                if (omittedProvisionalAssignments.isNotEmpty()) {
                    draftCleanupWarning = runCatching {
                        discardProvisionalDragSubscriptions(
                            assignments = omittedProvisionalAssignments,
                            skillPlanningService = skillPlanningService,
                            mcpPlanningService = mcpPlanningService,
                            rulePlanningService = rulePlanningService,
                        )
                    }.exceptionOrNull()?.let { error ->
                        "未勾选项的临时订阅未能全部撤销，请在拖拽编排中刷新核对：${error.message ?: "未知错误"}"
                    }
                }
            }

            /*
             * 部分失败时仍可能有其它条目成功提交。统一刷新成功项目，单项目扫描失败只形成警告，
             * 不把已经完成的同步伪装成失败，也不触发已成功条目的反向恢复。
             */
            val scanRefresh = withContext(Dispatchers.IO) {
                refreshProjectsAfterSuccessfulSync(successfulModifiedProjectIds) { projectId ->
                    projectWorkspaceService.refreshProject(projectId)
                }
            }
            if (scanRefresh.refreshedProjectIds.isNotEmpty()) {
                onProjectScanCacheChanged()
            }
            val projectNamesById = snapshot?.projects.orEmpty().associate { project -> project.id to project.name }
            val scanWarning = scanRefresh.issues.takeIf { issues -> issues.isNotEmpty() }
                ?.joinToString("；", prefix = "同步写入已成功，但以下项目扫描缓存刷新失败：") { issue ->
                    "${projectNamesById[issue.projectId] ?: issue.projectId}：${issue.message}"
                }
            val scanSummary = when {
                successfulModifiedProjectIds.isEmpty() ->
                    "没有项目文件发生净变化，无需刷新扫描缓存。"
                scanRefresh.refreshedProjectIds.isEmpty() ->
                    "存在项目写入，但没有项目扫描缓存刷新成功。"
                else ->
                    "已重新扫描 ${scanRefresh.refreshedProjectIds.size} 个成功修改的项目并更新 SQLite 缓存。"
            }
            if (draftCleanupWarning == null) {
                /*
                 * 只保留失败项供用户重试。成功项已经写入基线，未勾选项已撤销临时订阅；继续保留
                 * 它们会在下一次计划中制造无意义 NO_CHANGE 或重新创建用户已移除的目标。
                 */
                dragAssignments = dragDraftAtConfirmation.mapNotNull { assignment ->
                    val failedEntries = assignment.subscriptionIdsByTool.filterValues { subscriptionId ->
                        subscriptionId in failedProjectSubscriptionIds
                    }
                    assignment.copy(
                        targetTools = failedEntries.keys,
                        subscriptionIdsByTool = failedEntries,
                        provisionalTools = assignment.provisionalTools.intersect(failedEntries.keys),
                    ).takeIf { failedEntries.isNotEmpty() }
                }
                userDragAssignments = userDraftAtConfirmation.filter { assignment ->
                    (assignment.artifact.id to assignment.targetTool) in failedUserTargets
                }
            }
            /*
             * 部分失败时确认窗不能关闭：用户需要在同一窗口看到失败摘要。此时把窗口内计划裁剪到
             * 失败项，避免成功项继续展示执行前 Hash；全部成功才关闭窗口并清除旧执行错误。
             */
            val executionWarning = mixedExecutionFailureMessage(failures)
            val combinedWarning = listOfNotNull(scanWarning, executionWarning, draftCleanupWarning)
                .joinToString("\n")
                .ifBlank { null }
            if (failures.isEmpty()) {
                planBundle = null
                planExecutionError = null
            } else {
                planBundle = planBundle?.let { currentBundle ->
                    retainFailedMixedPlanItems(
                        bundle = currentBundle,
                        failedProjectSubscriptionIds = failedProjectSubscriptionIds,
                        failedUserTargets = failedUserTargets,
                    )
                }
                planExecutionError = combinedWarning
            }
            reloadSnapshot(
                successMessage = mixedExecutionCompletionMessage(
                    prepared = prepared,
                    successfulItemCount = successfulItemCount,
                    failureCount = failures.size,
                    writtenItemCount = successfulWriteItemCount,
                    scanSummary = scanSummary,
                    modifiedUserTargetCount = modifiedUserTargetCount,
                ),
                warningMessage = combinedWarning,
                inspectLiveState = true,
            )
            isBusy = false
        }
    }

    // 保留页面不会因侧栏切换而重新创建，所以返回时重读中央库、项目和订阅元数据；该自动路径不
    // 调用规划器计算目标 Hash。带完整制品请求时交给下面的 effect，避免同一次激活重复加载。
    LaunchedEffect(isActive) {
        val hasCompleteFocusRequest = requestedArtifactId != null && requestedArtifactType != null
        if (isActive && !hasCompleteFocusRequest) {
            if (initialSnapshotPending) {
                // 根组件的实时快照已经是当前统一刷新结果，首次进入只消费它，不再启动第二轮规划。
                initialSnapshotPending = false
            } else {
                reloadSnapshot()
            }
        }
    }

    // 从制品库进入同步中心时，先刷新中央数据，再用新快照定位目标。请求变化和页面重新激活都会
    // 重新触发；页面隐藏期间不读取数据库，也不提前消费一次性请求。
    LaunchedEffect(isActive, requestedArtifactId, requestedArtifactType, requestedProjectId) {
        val artifactId = requestedArtifactId
        val artifactType = requestedArtifactType
        if (isActive && artifactId != null && artifactType != null) {
            // 跨页面定位需要重读最新元数据；已有根快照不再作为尚未消费的首次进入优化。
            initialSnapshotPending = false
            reloadSnapshot(
                focusAfterRefresh = ArtifactFocusAfterRefresh(
                    artifactId = artifactId,
                    artifactType = artifactType,
                    projectId = requestedProjectId,
                ),
            )
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SyncCenterV2Mode.entries.forEach { mode ->
                val selected = mode == selectedMode
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) SyncCenterV2Purple else Color.White,
                    border = BorderStroke(1.dp, if (selected) SyncCenterV2Purple else SyncCenterV2Border),
                    onClick = {
                        selectSyncCenterTab(mode)
                        statusMessage = null
                        errorMessage = null
                    },
                ) {
                    Text(
                        text = mode.displayName,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 9.dp),
                        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        statusMessage?.let { message ->
            Text(message, color = SyncCenterV2Purple, fontSize = 11.sp)
        }
        errorMessage?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
        }

        val currentSnapshot = snapshot
        if (selectedMode == SyncCenterV2Mode.DEPLOYMENT_STATUS) {
            DeploymentStatusMode(
                deploymentService = deploymentStatusService,
                isActive = isActive,
                onSyncRequested = { artifactId, artifactType ->
                    // 部署状态只能发起新的页内导航请求；真正计划仍在拖拽编排刷新并定位制品后生成。
                    reloadSnapshot(
                        focusAfterRefresh = ArtifactFocusAfterRefresh(
                            artifactId = artifactId,
                            artifactType = artifactType,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else if (currentSnapshot == null) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, SyncCenterV2Border),
                color = Color.White,
            ) {
                Text(
                    text = if (isBusy) "正在加载项目、中央制品和订阅数据…" else "尚未取得同步中心数据。",
                    modifier = Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            // 计划器要求新目标先取得精确订阅 ID，但在同步成功前它们仍属于拖拽草稿。订阅管理使用
            // 过滤快照，避免临时关系提前显示或被“同步全部订阅”扩大进其它操作。
            val provisionalDragSubscriptionIds = dragAssignments.flatMapTo(linkedSetOf()) { assignment ->
                assignment.provisionalTools.mapNotNull { tool -> assignment.subscriptionIdsByTool[tool] }
            }
            val subscriptionManagementSnapshot = currentSnapshot.withoutSubscriptions(
                provisionalDragSubscriptionIds,
            )
            when (selectedMode) {
                SyncCenterV2Mode.PROJECT_TREE -> ProjectTreeMode(
                    snapshot = subscriptionManagementSnapshot,
                    selectedSubscriptionIds = selectedTreeSubscriptionIds,
                    isBusy = isBusy,
                    onSelectedSubscriptionIdsChange = { selectedTreeSubscriptionIds = it },
                    onSubscriptionsChanged = { message ->
                        reloadSnapshot(message, inspectLiveState = true)
                    },
                    onError = { error -> errorMessage = error },
                    onRefresh = {
                        reloadSnapshot("订阅管理数据已刷新。", inspectLiveState = true)
                    },
                    onSyncAll = {
                        generatePlans(
                            subscriptionIds = subscriptionManagementSnapshot.subscriptions
                                .mapTo(linkedSetOf()) { view -> view.subscription.id },
                            scopeLabel = "全部项目订阅",
                        )
                    },
                    onSyncSelected = {
                        generatePlans(selectedTreeSubscriptionIds, "订阅管理所选制品")
                    },
                    onSyncProject = { projectId ->
                        generatePlans(
                            subscriptionIds = subscriptionManagementSnapshot.subscriptions
                                .filter { view -> view.subscription.projectId == projectId }
                                .mapTo(linkedSetOf()) { view -> view.subscription.id },
                            scopeLabel = "单项目",
                        )
                    },
                    skillPlanningService = skillPlanningService,
                    mcpPlanningService = mcpPlanningService,
                    rulePlanningService = rulePlanningService,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )

                SyncCenterV2Mode.DRAG_ORCHESTRATION -> DragOrchestrationMode(
                    snapshot = currentSnapshot,
                    selectedProjectIds = selectedDragProjectIds,
                    userTargetSelected = dragUserTargetSelected,
                    assignments = dragAssignments,
                    userAssignments = userDragAssignments,
                    focusedArtifactId = focusedArtifactId,
                    isBusy = isBusy,
                    onSelectedProjectIdsChange = { selected ->
                        val removedAssignments = dragAssignments.filter { assignment ->
                            assignment.projectId !in selected
                        }
                        discardDragAssignments(
                            assignmentsToDiscard = removedAssignments,
                            successMessage = "已更新目标项目；被移除项目的编排草稿已撤销。",
                            afterSuccess = { selectedDragProjectIds = selected },
                        )
                    },
                    onUserTargetSelectedChange = { selected ->
                        // 移除用户级目标只清除内存草稿；用户级规划前不会创建订阅或写入配置。
                        if (!selected) userDragAssignments = emptyList()
                        dragUserTargetSelected = selected
                    },
                    onAssignmentsAdded = { incomingAssignments ->
                        // 多选拖拽必须作为一次状态变更提交。逐项写 Compose State 可能在同一帧读取旧列表，
                        // 因此先在局部集合中按“项目 + 制品”合并，再一次性发布完整不可变列表。
                        val mergedByKey = dragAssignments.associateByTo(linkedMapOf()) { current ->
                            current.projectId to current.artifact.id
                        }
                        incomingAssignments.forEach { incoming ->
                            val key = incoming.projectId to incoming.artifact.id
                            mergedByKey[key] = mergedByKey[key]?.let { current ->
                                mergeDragAssignments(current, incoming)
                            } ?: incoming
                        }
                        dragAssignments = mergedByKey.values.sortedWith(
                            compareBy<DragAssignment> { it.projectId }
                                .thenBy { it.artifact.type.ordinal }
                                .thenBy { it.artifact.name.lowercase() },
                        )
                        focusedArtifactId = null
                    },
                    onUserAssignmentsAdded = { incomingAssignments ->
                        userDragAssignments = mergeUserDragAssignments(userDragAssignments, incomingAssignments)
                        focusedArtifactId = null
                    },
                    onAssignmentRemoved = { projectId, artifactId ->
                        val removed = dragAssignments.filter { assignment ->
                            assignment.projectId == projectId && assignment.artifact.id == artifactId
                        }
                        discardDragAssignments(
                            assignmentsToDiscard = removed,
                            successMessage = "已移除编排草稿；本次新建的临时订阅已撤销。",
                        )
                    },
                    onAssignmentToolsChange = ::changeDragAssignmentTools,
                    onUserAssignmentRemoved = { artifactId ->
                        userDragAssignments = userDragAssignments.filterNot { assignment ->
                            assignment.artifact.id == artifactId
                        }
                        statusMessage = "已移除用户级编排草稿；尚未写入任何用户配置。"
                    },
                    onUserAssignmentToolsChange = { artifactId, tools ->
                        runCatching {
                            replaceUserDragAssignmentTools(userDragAssignments, artifactId, tools)
                        }.onSuccess { updated ->
                            userDragAssignments = updated
                            val artifactName = updated.first { assignment ->
                                assignment.artifact.id == artifactId
                            }.artifact.name
                            statusMessage = "已更新 $artifactName 的用户级目标工具；尚未写入任何配置。"
                        }.onFailure {
                            errorMessage = "用户级编排草稿已变化，请重新拖入该制品。"
                        }
                    },
                    onClearAssignments = {
                        val userDraftExisted = userDragAssignments.isNotEmpty()
                        discardDragAssignments(
                            assignmentsToDiscard = dragAssignments,
                            successMessage = if (userDraftExisted) {
                                "已清空全部同步目标及项目/用户级编排；本次新建的临时订阅已全部撤销。"
                            } else {
                                "已清空全部同步目标与编排；本次新建的临时订阅已全部撤销。"
                            },
                            // 必须等临时订阅全部撤销成功后再移除项目和当前用户目标；失败时保留目标供核对。
                            afterSuccess = {
                                // 用户级草稿本身不创建订阅，但必须与项目草稿作为同一次界面事务提交；
                                // 提前清空会在项目临时订阅撤销失败时留下无法恢复的半清理状态。
                                userDragAssignments = emptyList()
                                selectedDragProjectIds = emptySet()
                                dragUserTargetSelected = false
                            },
                        )
                    },
                    onRefresh = {
                        reloadSnapshot("拖拽编排数据已刷新。", inspectLiveState = true)
                    },
                    onGeneratePlan = ::generateDragPlans,
                    onStatus = { message ->
                        statusMessage = message
                        errorMessage = null
                    },
                    onError = { error -> errorMessage = error },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )

                // 该分支已在外层单独渲染；保留枚举穷尽分支，避免未来新增模式时被静默忽略。
                SyncCenterV2Mode.DEPLOYMENT_STATUS -> Unit
            }
        }
    }

    planBundle?.let { bundle ->
        MixedSyncPlanDialog(
            bundle = bundle,
            mcpSummariesByArtifactId = snapshot?.mcpSummariesByArtifactId.orEmpty(),
            isBusy = isBusy,
            executionError = planExecutionError,
            loadSkillDiffPreview = { operation ->
                withContext(Dispatchers.IO) {
                    skillPlanningService.buildDiffPreview(operation)
                }
            },
            loadUserSkillDiffPreview = { plan ->
                withContext(Dispatchers.IO) {
                    centralUserSyncService.buildSkillDiffPreview(plan)
                }
            },
            loadMcpDiffPreview = { operation ->
                withContext(Dispatchers.IO) {
                    mcpPlanningService.buildDiffPreview(operation)
                }
            },
            loadUserMcpDiffPreview = { plan ->
                withContext(Dispatchers.IO) {
                    centralUserSyncService.buildMcpDiffPreview(plan)
                }
            },
            loadUserRuleDiffPreview = { plan ->
                withContext(Dispatchers.IO) {
                    centralUserSyncService.buildRuleDiffPreview(plan)
                }
            },
            onConfirm = ::executePreparedPlans,
            onDismiss = {
                if (!isBusy) {
                    planBundle = null
                    planExecutionError = null
                }
            },
        )
    }
}

/**
 * 在 IO 线程构建新版同步中心快照。
 *
 * [inspectLiveState] 为 `true` 时，三类 `buildAllPlans` 读取中央、目标和基线 Hash，用于项目树
 * 状态徽标；为 `false` 时只读取 SQLite/中央摘要并让状态保持“待检查”。两种模式都不会创建作业
 * 或写项目文件。实时检查任一读取失败会让本次刷新失败，避免用部分状态冒充完整结构树。
 */
internal fun loadSyncCenterV2Snapshot(
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
    projectWorkspaceService: ProjectWorkspaceService,
    inspectLiveState: Boolean = true,
): SyncCenterV2Snapshot {
    val projects = skillPlanningService.listProjects()
    val skillArtifacts = skillPlanningService.listLocalArtifacts().map { artifact -> artifact.toSyncCenterItem() }
    val mcpSummaries = mcpPlanningService.listCentralMcpSummaries()
    val mcpArtifacts = mcpSummaries.map { summary ->
        summary.artifact.toSyncCenterItem(
            warning = buildList {
                addAll(summary.warnings)
                if (summary.missingSecretRefKeys.isNotEmpty()) {
                    add("缺少环境变量密钥：${summary.missingSecretRefKeys.joinToString()}")
                }
            }.joinToString("；").ifBlank { null },
        )
    }
    val ruleSummaries = rulePlanningService.listCentralRuleSummaries()
    val ruleArtifacts = ruleSummaries.map { summary ->
        summary.artifact.toSyncCenterItem(summary.warnings.joinToString("；").ifBlank { null })
    }
    val skillSubscriptions = skillPlanningService.listSubscriptions()
    val mcpSubscriptions = mcpPlanningService.listSubscriptions()
    val ruleSubscriptions = rulePlanningService.listSubscriptions()
    // 元数据模式用于页面后续激活时只重读结构数据；空计划会让新订阅状态保持未知，但项目、中央
    // 制品和订阅仍可正常管理。任何执行入口都会按订阅 ID 重新生成实时计划。
    val skillPlans = if (inspectLiveState) skillPlanningService.buildAllPlans() else emptyList()
    val mcpPlans = if (inspectLiveState) mcpPlanningService.buildAllPlans() else emptyList()
    val rulePlans = if (inspectLiveState) rulePlanningService.buildAllPlans() else emptyList()
    val states = buildMap {
        val skillOperations = skillPlans.flatMap { plan ->
            plan.operations.map { operation -> plan.projectId to operation }
        }
        skillOperations.forEach { (_, operation) ->
            put(operation.subscriptionId, operation.state)
        }
        /*
         * Codex Skill 双目录使用两个内部订阅 ID，但设置树只展示一个逻辑订阅。可见行必须合并同项目、
         * 同制品、同工具的全部物理目标状态，避免设置目标已同步时掩盖另一目录的冲突或缺失。
         */
        skillSubscriptions.forEach { view ->
            val relatedStates = skillOperations.asSequence()
                .filter { (projectId, operation) ->
                    projectId == view.subscription.projectId &&
                        operation.artifactId == view.subscription.artifactId &&
                        operation.targetTool == view.subscription.targetTool
                }
                .map { (_, operation) -> operation.state }
                .toList()
            mergeSyncStates(relatedStates)?.let { merged -> put(view.subscription.id, merged) }
        }
        mcpPlans.flatMap(McpSyncPlan::operations).forEach { operation ->
            put(operation.subscriptionId, operation.state)
        }
        rulePlans.flatMap(RuleSyncPlan::operations).forEach { operation ->
            put(operation.subscriptionId, operation.state)
        }
    }
    val baselineSubscriptionIds = buildSet {
        skillPlans.flatMap(SyncPlan::operations).filter { operation -> operation.baselineHash != null }
            .forEach { operation -> add(operation.subscriptionId) }
        mcpPlans.flatMap(McpSyncPlan::operations).filter { operation -> operation.baselineHash != null }
            .forEach { operation -> add(operation.subscriptionId) }
        rulePlans.flatMap(RuleSyncPlan::operations).filter { operation ->
            operation.baselineCentralHash != null || operation.baselineTargetHash != null
        }.forEach { operation -> add(operation.subscriptionId) }
    }
    /*
     * 三类项目扫描项都保留“名称 + 项目 + 工具”关系。MCP 虽存放于共享配置文件，但扫描结果已经
     * 拆分到 Server 粒度；Rule 关系也只用于快捷编排恢复现场范围，不作为受管区块身份或覆盖证据。
     * 真正写入前仍由各类型规划器按订阅 ID、目标路径和实时 Hash 独立复核。
     */
    val copyToolsByTypeNameAndProject = buildMap<
        ArtifactType,
        MutableMap<String, MutableMap<String, MutableSet<ToolType>>>,
    > {
        projects.forEach { project ->
            projectWorkspaceService.getCachedScanResult(project.id)?.artifacts.orEmpty()
                .asSequence()
                .filter { discovered -> discovered.type in setOf(ArtifactType.SKILL, ArtifactType.MCP, ArtifactType.RULE) }
                .forEach { discovered ->
                    getOrPut(discovered.type, ::linkedMapOf)
                        .getOrPut(discovered.name.trim().lowercase(Locale.ROOT), ::linkedMapOf)
                        .getOrPut(project.id, ::linkedSetOf)
                        .add(discovered.tool)
                }
        }
    }
    val skillCopyToolsByArtifactAndProject = skillArtifacts.associate { artifact ->
        artifact.id to copyToolsByTypeNameAndProject[ArtifactType.SKILL].orEmpty()[
            artifact.name.trim().lowercase(Locale.ROOT),
        ].orEmpty().mapValues { (_, tools) -> tools.toSet() }
    }
    val mcpCopyToolsByArtifactAndProject = mcpArtifacts.associate { artifact ->
        artifact.id to copyToolsByTypeNameAndProject[ArtifactType.MCP].orEmpty()[
            artifact.name.trim().lowercase(Locale.ROOT),
        ].orEmpty().mapValues { (_, tools) -> tools.toSet() }
    }
    val ruleCopyToolsByArtifactAndProject = ruleArtifacts.associate { artifact ->
        artifact.id to copyToolsByTypeNameAndProject[ArtifactType.RULE].orEmpty()[
            artifact.name.trim().lowercase(Locale.ROOT),
        ].orEmpty().mapValues { (_, tools) -> tools.toSet() }
    }
    return SyncCenterV2Snapshot(
        projects = projects,
        artifacts = (skillArtifacts + mcpArtifacts + ruleArtifacts).sortedWith(
            compareBy<SyncCenterArtifactItem> { artifact -> artifact.type.ordinal }
                .thenBy { artifact -> artifact.name.lowercase() }
                .thenBy { artifact -> artifact.id },
        ),
        subscriptionsByType = mapOf(
            ArtifactType.SKILL to skillSubscriptions,
            ArtifactType.MCP to mcpSubscriptions,
            ArtifactType.RULE to ruleSubscriptions,
        ),
        statesBySubscriptionId = states,
        mcpSummariesByArtifactId = mcpSummaries.associateBy { summary -> summary.artifact.id },
        skillCopyToolsByArtifactAndProject = skillCopyToolsByArtifactAndProject,
        mcpCopyToolsByArtifactAndProject = mcpCopyToolsByArtifactAndProject,
        ruleCopyToolsByArtifactAndProject = ruleCopyToolsByArtifactAndProject,
        baselineSubscriptionIds = baselineSubscriptionIds,
    )
}
