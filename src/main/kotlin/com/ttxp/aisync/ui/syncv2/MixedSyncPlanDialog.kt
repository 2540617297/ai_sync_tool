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
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.isEligibleConflictOverwrite
import com.ttxp.aisync.ui.sync.RuleSyncDiffWindow
import com.ttxp.aisync.ui.sync.UserRuleSyncDiffTarget
import com.ttxp.aisync.ui.sync.UserRuleSyncDiffWindow
import com.ttxp.aisync.ui.sync.UserRuleSyncDiffWindowState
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
    /** 已逐卡确认“保留 AGENTS 人工现场并在文件末尾追加中央入口”的 Rule 订阅。 */
    val agentsAppendRuleSubscriptionIds: Set<String>,
    /**
     * 用户级计划没有订阅 ID，保留原计划交回专用服务执行。列表已经排除协议不支持项；只有逐卡
     * 授权的 UNMANAGED 目标才会进入列表，执行服务仍按中央 ID、工具和目标 Hash 完整重规划。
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
    /** 确认窗最初展示的全部计划项数量，包括无需执行和不可执行项。 */
    val displayedItemCount: Int,
    /** 尚未逐卡确认覆盖，因此本次明确不会执行的高风险项数量。 */
    val unapprovedOverwriteCount: Int,
    /** 因协议、安全证据或兼容性限制而不可执行的项目数量。 */
    val blockedItemCount: Int,
    /** 已经同步、无需交给执行器重复校验的项目数量。 */
    val noActionItemCount: Int,
    /** 原本可以直接执行，但用户取消勾选或移除的项目数量。 */
    val unselectedDirectItemCount: Int,
) {
    val isEmpty: Boolean
        get() = skillPlans.isEmpty() && mcpPlans.isEmpty() && rulePlans.isEmpty() && userPlans.isEmpty()

    /** 真正会进入四类执行服务的项目数量；该值是确认按钮和结果摘要的唯一执行口径。 */
    val executionItemCount: Int
        get() = skillPlans.sumOf { plan -> plan.operations.size } +
            mcpPlans.sumOf { plan -> plan.operations.size } +
            rulePlans.sumOf { plan -> plan.operations.size } + userPlans.size
}

/**
 * 一条混合计划在当前确认窗口中的真实执行方式。
 *
 * 该枚举刻意与 [SyncState] 分离：同一个冲突状态可能具备完整覆盖证据，也可能因为读取失败而永久
 * 阻断。颜色、默认勾选和最终过滤必须共用本枚举，不能再仅凭状态猜测是否会执行。
 */
internal enum class MixedPlanExecutionMode {
    /** 可以直接执行，默认纳入本次计划。 */
    DIRECT,

    /** 可以执行，但必须逐卡明确授权覆盖已有目标。 */
    REQUIRES_OVERWRITE_APPROVAL,

    /** 当前证据或协议不允许执行。 */
    BLOCKED,

    /** 中央与目标已经一致，不需要调用执行器。 */
    NO_ACTION,
}

/**
 * 统一计划项的执行资格及用户可读原因。
 *
 * @property mode 当前真实执行方式。
 * @property reason 需要确认或阻断的原因；直接执行和无需执行也保留明确说明，避免 UI 自行拼接语义。
 * @property approvalLabel 高风险项的逐卡授权文案；仅 [MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL] 使用。
 */
internal data class MixedPlanExecutionCapability(
    val mode: MixedPlanExecutionMode,
    val reason: String,
    val approvalLabel: String? = null,
)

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
 * 只有真实执行方式为 DIRECT 的项目默认勾选；覆盖、阻断和无变化项一律不选。已存在对应用户级
 * 配置的项目操作即使可直接执行也默认不勾选，避免无意创建重复项目级配置。
 */
internal fun defaultSelectedMixedPlanItemKeys(
    bundle: MixedSyncPlanBundle,
    mcpSummariesByArtifactId: Map<String, McpCentralArtifactSummary> = emptyMap(),
): Set<MixedPlanItemKey> {
    val userLevelExistingIds = bundle.userLevelExistingSubscriptionIds
    return mixedPlanCapabilities(bundle, mcpSummariesByArtifactId)
        .filterTo(linkedMapOf()) { (_, capability) -> capability.mode == MixedPlanExecutionMode.DIRECT }
        .keys
        .filterTo(linkedSetOf()) { key ->
            key.scope == MixedPlanItemScope.USER || key.stableId !in userLevelExistingIds
        }
}

/** Skill 只有证据完整的受管冲突以及未受管现场允许逐卡覆盖，其余冲突保持阻断。 */
internal fun mixedPlanExecutionCapability(operation: SyncPlanOperation): MixedPlanExecutionCapability = when {
    operation.operationType == SyncOperationType.NO_CHANGE || operation.state == SyncState.IN_SYNC ->
        MixedPlanExecutionCapability(MixedPlanExecutionMode.NO_ACTION, "中央与目标已经一致，无需执行。")
    operation.state == SyncState.UNMANAGED -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
        "目标已有不同内容且没有可信同步基线，必须明确确认后才能覆盖。",
        "确认使用中央版本覆盖未受管项目 Skill 并执行",
    )
    operation.isEligibleConflictOverwrite() -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
        "项目 Skill 已被修改；完整基线和 Diff 允许在明确授权后恢复中央版本。",
        "确认放弃项目修改，使用中央版本覆盖并执行",
    )
    operation.operationType == SyncOperationType.CONFLICT -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.BLOCKED,
        operation.warnings.firstOrNull()?.takeIf(String::isNotBlank)
            ?: "当前冲突缺少可信目标 Hash、同步基线或 Diff 证据，本次不可执行。",
    )
    else -> MixedPlanExecutionCapability(MixedPlanExecutionMode.DIRECT, "当前操作可以安全执行。")
}

/** MCP 继续禁止强制覆盖受管冲突；缺失 SecretRef 和中央摘要异常同样属于真实阻断。 */
internal fun mixedPlanExecutionCapability(
    operation: McpSyncPlanOperation,
    summary: McpCentralArtifactSummary?,
): MixedPlanExecutionCapability {
    val metadataProblems = buildList {
        if (!summary?.missingSecretRefKeys.isNullOrEmpty()) {
            add("缺少环境变量：${summary.missingSecretRefKeys.joinToString()}")
        }
        addAll(summary?.warnings.orEmpty())
    }.distinct()
    if (metadataProblems.isNotEmpty()) {
        return MixedPlanExecutionCapability(MixedPlanExecutionMode.BLOCKED, metadataProblems.joinToString("；"))
    }
    return when {
        operation.operationType == SyncOperationType.NO_CHANGE || operation.state == SyncState.IN_SYNC ->
            MixedPlanExecutionCapability(MixedPlanExecutionMode.NO_ACTION, "中央 Server 与目标已经一致，无需执行。")
        operation.state == SyncState.UNMANAGED -> MixedPlanExecutionCapability(
            MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
            "目标已有同名 Server 且没有可信同步基线，必须明确确认后才能覆盖。",
            "确认使用中央 Server 覆盖未受管目标并执行",
        )
        operation.operationType == SyncOperationType.CONFLICT -> MixedPlanExecutionCapability(
            MixedPlanExecutionMode.BLOCKED,
            operation.warnings.firstOrNull()?.takeIf(String::isNotBlank)
                ?: "MCP 本地修改或双边冲突不支持强制覆盖，本次不可执行。",
        )
        else -> MixedPlanExecutionCapability(MixedPlanExecutionMode.DIRECT, "当前操作可以安全执行。")
    }
}

/** Rule 兼容性和协议能力优先于状态判断；当前版本不开放受管冲突强制覆盖。 */
internal fun mixedPlanExecutionCapability(operation: RuleSyncPlanOperation): MixedPlanExecutionCapability = when {
    !operation.executionSupported -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.BLOCKED,
        operation.warnings.firstOrNull()?.takeIf(String::isNotBlank) ?: "当前 Rule 协议只支持预览，本次不可执行。",
    )
    !operation.compatibility.allowed -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.BLOCKED,
        operation.compatibility.warnings.joinToString("；").ifBlank { "目标工具无法安全表达该 Rule，本次不可执行。" },
    )
    operation.auxiliaryAppendApprovalRequired -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
        "AGENTS.md 中存在无法安全原位替换的人工片段；可以保留全部现有内容，并在文件末尾追加完整中央入口。",
        "确认保留现有 AGENTS.md 内容，在文件末尾追加中央 Rule 入口并执行",
    )
    operation.requiresReferencedBundleRepair() -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.DIRECT,
        "Rule 正文已经一致，但 Codex AGENTS.md 辅助入口或项目 manifest 需要更新。",
    )
    operation.operationType == SyncOperationType.NO_CHANGE || operation.state == SyncState.IN_SYNC ->
        MixedPlanExecutionCapability(MixedPlanExecutionMode.NO_ACTION, "中央 Rule 与目标已经一致，无需执行。")
    operation.state == SyncState.UNMANAGED -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
        "目标已有不同内容且没有可信同步基线，必须明确确认后才能重建受管 Rule。",
        "确认使用中央 Rule 覆盖未受管目标并执行",
    )
    operation.operationType == SyncOperationType.CONFLICT -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.BLOCKED,
        operation.warnings.firstOrNull()?.takeIf(String::isNotBlank)
            ?: "Rule 本地修改或双边冲突不支持强制覆盖，本次不可执行。",
    )
    else -> MixedPlanExecutionCapability(MixedPlanExecutionMode.DIRECT, "当前操作可以安全执行。")
}

/**
 * 判断 Codex Guidance Bundle 是否仍有正文以外的待写入内容。
 *
 * Rule 的目标 Hash 只代表 Guidance 正文；`AGENTS.md` 辅助入口和 manifest 分别使用容器 Hash 与清单
 * Hash。正文相同但任一辅助 Hash 不同仍必须进入执行器修复，不能被 NO_CHANGE 提前归为无需执行。
 */
internal fun RuleSyncPlanOperation.requiresReferencedBundleRepair(): Boolean =
    managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE &&
        (containerHash != desiredContainerHash || manifestHash != desiredManifestHash)

/** 用户级目标没有订阅基线；未受管覆盖仍必须逐卡授权，协议不支持项始终阻断。 */
internal fun mixedPlanExecutionCapability(plan: CentralUserSyncPlan): MixedPlanExecutionCapability = when {
    !plan.executionSupported -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.BLOCKED,
        plan.explanation.ifBlank { "当前用户级协议不支持安全写入，本次不可执行。" },
    )
    plan.operationType == SyncOperationType.NO_CHANGE || plan.state == SyncState.IN_SYNC ->
        MixedPlanExecutionCapability(MixedPlanExecutionMode.NO_ACTION, "中央制品与用户级目标已经一致，无需执行。")
    plan.state == SyncState.UNMANAGED -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL,
        plan.explanation.ifBlank { "用户级目标已有不同内容，必须明确确认后才能覆盖。" },
        "确认使用中央版本覆盖用户级目标并执行",
    )
    plan.operationType == SyncOperationType.CONFLICT -> MixedPlanExecutionCapability(
        MixedPlanExecutionMode.BLOCKED,
        plan.explanation.ifBlank { "当前用户级冲突不可安全覆盖，本次不可执行。" },
    )
    else -> MixedPlanExecutionCapability(MixedPlanExecutionMode.DIRECT, "当前操作可以安全执行。")
}

/** 汇总原始计划中每一项的稳定键和真实执行资格，供选择、展示和执行准备共同使用。 */
internal fun mixedPlanCapabilities(
    bundle: MixedSyncPlanBundle,
    mcpSummariesByArtifactId: Map<String, McpCentralArtifactSummary>,
): Map<MixedPlanItemKey, MixedPlanExecutionCapability> = buildMap {
    bundle.skillPlans.flatMap(SyncPlan::operations).forEach { operation ->
        put(operation.selectionKey(ArtifactType.SKILL), mixedPlanExecutionCapability(operation))
    }
    bundle.mcpPlans.flatMap(McpSyncPlan::operations).forEach { operation ->
        put(
            operation.selectionKey(ArtifactType.MCP),
            mixedPlanExecutionCapability(operation, mcpSummariesByArtifactId[operation.artifactId]),
        )
    }
    bundle.rulePlans.flatMap(RuleSyncPlan::operations).forEach { operation ->
        put(operation.selectionKey(ArtifactType.RULE), mixedPlanExecutionCapability(operation))
    }
    bundle.userPlans.forEach { plan -> put(plan.selectionKey(), mixedPlanExecutionCapability(plan)) }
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
 * @param loadUserRuleDiffPreview 用户点击用户级 Rule“查看 Diff”时的多文件协议重规划加载器。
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
    loadUserRuleDiffPreview: suspend (CentralUserSyncPlan) -> List<com.ttxp.aisync.application.UserRuleFileDiffPreview>,
    onConfirm: (PreparedMixedExecution) -> Unit,
    onDismiss: () -> Unit,
) {
    var validateMcpWithCli by remember(bundle) { mutableStateOf(false) }
    val capabilities = remember(bundle, mcpSummariesByArtifactId) {
        mixedPlanCapabilities(bundle, mcpSummariesByArtifactId)
    }
    var approvedOverwriteItemKeys by remember(bundle) { mutableStateOf<Set<MixedPlanItemKey>>(emptySet()) }
    var skillDiffState by remember(bundle) { mutableStateOf<SkillSyncDiffWindowState?>(null) }
    var mcpDiffState by remember(bundle) { mutableStateOf<McpSyncDiffWindowState?>(null) }
    var ruleDiffOperation by remember(bundle) { mutableStateOf<com.ttxp.aisync.domain.RuleSyncPlanOperation?>(null) }
    var userRuleDiffState by remember(bundle) { mutableStateOf<UserRuleSyncDiffWindowState?>(null) }
    var selectedItemKeys by remember(bundle) {
        mutableStateOf(defaultSelectedMixedPlanItemKeys(bundle, mcpSummariesByArtifactId))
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
        approvedOverwriteItemKeys,
        selectedItemKeys,
    ) {
        prepareMixedExecution(
            bundle = bundle,
            mcpSummariesByArtifactId = mcpSummariesByArtifactId,
            validateMcpWithCli = validateMcpWithCli,
            approvedOverwriteItemKeys = approvedOverwriteItemKeys,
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
    val visibleCapabilities = capabilities.filterKeys { key -> key !in removedItemKeys }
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
    // 即使用户把全部安全项取消勾选，也允许确认“本次不执行”，以便上层撤销由拖拽计划暂存的订阅。
    val hasExplicitlyExcludedItems = capabilities.any { (key, capability) ->
        capability.mode == MixedPlanExecutionMode.DIRECT && key !in selectedItemKeys
    }

    /** 更新单行二次确认状态；使用不可变集合替换以确保 Compose 正确重组。 */
    fun updateItemSelection(key: MixedPlanItemKey, checked: Boolean) {
        if (isBusy || key in removedItemKeys) return
        selectedItemKeys = if (checked) selectedItemKeys + key else selectedItemKeys - key
        if (!checked) {
            // 取消执行项时同步撤销高风险授权，避免重新勾选后沿用此前不可见的覆盖选择。
            approvedOverwriteItemKeys = approvedOverwriteItemKeys - key
        }
    }

    /** 高风险卡只提供这一处授权入口；勾选同时纳入执行，取消同时撤销执行选择。 */
    fun updateOverwriteApproval(key: MixedPlanItemKey, approved: Boolean) {
        if (isBusy || key in removedItemKeys) return
        approvedOverwriteItemKeys = if (approved) approvedOverwriteItemKeys + key else approvedOverwriteItemKeys - key
        selectedItemKeys = if (approved) selectedItemKeys + key else selectedItemKeys - key
    }

    /** 从本次确认清单移除一行；该动作不调用任何仓储或文件写入服务。 */
    fun removeItem(key: MixedPlanItemKey) {
        if (isBusy) return
        selectedItemKeys = selectedItemKeys - key
        removedItemKeys = removedItemKeys + key
        approvedOverwriteItemKeys = approvedOverwriteItemKeys - key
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
                label = "本次执行",
                value = prepared.executionItemCount,
                color = SyncSuccess,
            ),
            SyncPlanMetric(
                label = "需逐卡确认",
                value = visibleCapabilities.count { (key, capability) ->
                    capability.mode == MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL &&
                        key !in approvedOverwriteItemKeys
                },
                color = SyncPending,
            ),
            SyncPlanMetric(
                label = "不可执行",
                value = visibleCapabilities.values.count { capability -> capability.mode == MixedPlanExecutionMode.BLOCKED },
                color = SyncConflict,
            ),
            SyncPlanMetric(
                label = "无需执行",
                value = visibleCapabilities.values.count { capability -> capability.mode == MixedPlanExecutionMode.NO_ACTION },
                color = SyncSuccess,
            ),
        ),
        warning = buildList {
            // 计划风险跟随各协议、项目和具体操作展示；顶部只保留无法归属到单行的全局读取或执行错误。
            bundle.userLevelDiscoveryWarning?.takeIf(String::isNotBlank)?.let(::add)
            executionError?.takeIf(String::isNotBlank)?.let(::add)
            val unapprovedCount = visibleCapabilities.count { (key, capability) ->
                capability.mode == MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL && key !in approvedOverwriteItemKeys
            }
            val blockedCount = visibleCapabilities.values.count { capability -> capability.mode == MixedPlanExecutionMode.BLOCKED }
            if (unapprovedCount > 0) add("有 $unapprovedCount 项需要逐卡确认覆盖，当前不会执行。")
            if (blockedCount > 0) add("有 $blockedCount 项当前不可执行，确认后仍会保留现场内容。")
        }.joinToString(" ").ifBlank { null },
        isBusy = isBusy,
        confirmEnabled = !prepared.isEmpty || hasExplicitlyExcludedItems,
        onConfirm = { onConfirm(prepared) },
        onDismiss = onDismiss,
        windowTitle = "同步计划",
        confirmButtonLabel = "执行已选 ${prepared.executionItemCount} 项",
        finalConfirmationText = "确认后只执行当前明确勾选的 ${prepared.executionItemCount} 项；未授权高风险操作、不可执行和已同步项不会进入执行器。执行器仍会重新规划、校验 Hash、备份并在失败时回滚。",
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
                                capabilities = capabilities,
                                selectedItemKeys = selectedItemKeys,
                                approvedOverwriteItemKeys = approvedOverwriteItemKeys,
                                selectionEnabled = !isBusy,
                                onSelectionChange = ::updateItemSelection,
                                onOverwriteApprovalChange = ::updateOverwriteApproval,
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
                                        val itemKey = operation.selectionKey(ArtifactType.SKILL)
                                        UnifiedPlanOperationCard(
                                            presentation = operation.toUnifiedPresentation(
                                                scopeLabel = plan.projectName,
                                                userLevelExists = operation.subscriptionId in bundle.userLevelExistingSubscriptionIds,
                                                capability = capabilities.getValue(itemKey),
                                            ),
                                            selected = itemKey in selectedItemKeys,
                                            overwriteApproved = itemKey in approvedOverwriteItemKeys,
                                            selectionEnabled = !isBusy,
                                            onSelectionChange = { checked ->
                                                updateItemSelection(itemKey, checked)
                                            },
                                            onOverwriteApprovalChange = { approved -> updateOverwriteApproval(itemKey, approved) },
                                            onRemove = { removeItem(itemKey) },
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
                                capabilities = capabilities,
                                selectedItemKeys = selectedItemKeys,
                                approvedOverwriteItemKeys = approvedOverwriteItemKeys,
                                selectionEnabled = !isBusy,
                                onSelectionChange = ::updateItemSelection,
                                onOverwriteApprovalChange = ::updateOverwriteApproval,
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
                                        val itemKey = operation.selectionKey(ArtifactType.MCP)
                                        UnifiedPlanOperationCard(
                                            presentation = operation.toUnifiedPresentation(
                                                scopeLabel = plan.projectName,
                                                userLevelExists = operation.subscriptionId in bundle.userLevelExistingSubscriptionIds,
                                                summary = mcpSummariesByArtifactId[operation.artifactId],
                                                capability = capabilities.getValue(itemKey),
                                            ),
                                            selected = itemKey in selectedItemKeys,
                                            overwriteApproved = itemKey in approvedOverwriteItemKeys,
                                            selectionEnabled = !isBusy,
                                            onSelectionChange = { checked ->
                                                updateItemSelection(itemKey, checked)
                                            },
                                            onOverwriteApprovalChange = { approved -> updateOverwriteApproval(itemKey, approved) },
                                            onRemove = { removeItem(itemKey) },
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
                                capabilities = capabilities,
                                selectedItemKeys = selectedItemKeys,
                                approvedOverwriteItemKeys = approvedOverwriteItemKeys,
                                selectionEnabled = !isBusy,
                                onSelectionChange = ::updateItemSelection,
                                onOverwriteApprovalChange = ::updateOverwriteApproval,
                                onRemove = ::removeItem,
                                modifier = Modifier.fillMaxWidth(),
                                embeddedInParentScroll = true,
                                onViewDiff = { plan ->
                                    val target = UserRuleSyncDiffTarget(
                                        stableKey = "user:${plan.artifactId}:${plan.targetTool.name}",
                                        artifactName = plan.artifactName,
                                        targetTool = plan.targetTool,
                                        targetPath = requireNotNull(plan.targetPath).toString(),
                                    )
                                    userRuleDiffState = UserRuleSyncDiffWindowState(target = target)
                                    coroutineScope.launch {
                                        runCatching { loadUserRuleDiffPreview(plan) }
                                            .onSuccess { files ->
                                                if (userRuleDiffState?.target?.stableKey == target.stableKey) {
                                                    userRuleDiffState = UserRuleSyncDiffWindowState(target, files)
                                                }
                                            }
                                            .onFailure { error ->
                                                if (userRuleDiffState?.target?.stableKey == target.stableKey) {
                                                    userRuleDiffState = UserRuleSyncDiffWindowState(
                                                        target = target,
                                                        error = error.message ?: "生成用户级 Rule Diff 失败。",
                                                    )
                                                }
                                            }
                                    }
                                },
                            )
                            if (allRuleOperations.isNotEmpty()) {
                                visibleRulePlans.forEach { plan ->
                                    UnifiedPlanGroupHeader(plan.projectName, plan.operations.size)
                                    plan.operations.forEach { operation ->
                                        val itemKey = operation.selectionKey(ArtifactType.RULE)
                                        UnifiedPlanOperationCard(
                                            presentation = operation.toUnifiedPresentation(
                                                scopeLabel = plan.projectName,
                                                userLevelExists = operation.subscriptionId in bundle.userLevelExistingSubscriptionIds,
                                                capability = capabilities.getValue(itemKey),
                                            ),
                                            selected = itemKey in selectedItemKeys,
                                            overwriteApproved = itemKey in approvedOverwriteItemKeys,
                                            selectionEnabled = !isBusy,
                                            onSelectionChange = { checked ->
                                                updateItemSelection(itemKey, checked)
                                            },
                                            onOverwriteApprovalChange = { approved -> updateOverwriteApproval(itemKey, approved) },
                                            onRemove = { removeItem(itemKey) },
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
            userRuleDiffState?.let { state ->
                UserRuleSyncDiffWindow(state = state, onDismiss = { userRuleDiffState = null })
            }
        }
    }
}

/**
 * 复用旧同步中心已经验证过的放行规则，生成真正可提交执行器的计划。
 *
 * 所有计划先通过 [mixedPlanCapabilities] 得到唯一执行资格。直接执行项必须被选中；覆盖项必须同时
 * 被选中且存在逐卡授权；阻断和无变化项永远不会进入执行器。这样即使调用方传入过期或伪造的选择
 * 集合，安全过滤也不会与卡片显示语义分叉。Skill 文件删除仍随最终确认通过现有独立授权传递。
 */
internal fun prepareMixedExecution(
    bundle: MixedSyncPlanBundle,
    mcpSummariesByArtifactId: Map<String, McpCentralArtifactSummary>,
    selectedItemKeys: Set<MixedPlanItemKey> = defaultSelectedMixedPlanItemKeys(bundle, mcpSummariesByArtifactId),
    validateMcpWithCli: Boolean = false,
    approvedOverwriteItemKeys: Set<MixedPlanItemKey> = emptySet(),
): PreparedMixedExecution {
    val capabilities = mixedPlanCapabilities(bundle, mcpSummariesByArtifactId)

    /** 同时校验选择和授权；覆盖项缺少任意一项都明确归入“未授权”，不会静默降级为普通选择。 */
    fun isExecutable(key: MixedPlanItemKey): Boolean = when (capabilities.getValue(key).mode) {
        MixedPlanExecutionMode.DIRECT -> key in selectedItemKeys
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL ->
            key in selectedItemKeys && key in approvedOverwriteItemKeys
        MixedPlanExecutionMode.BLOCKED, MixedPlanExecutionMode.NO_ACTION -> false
    }

    val skillPlans = bundle.skillPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            isExecutable(operation.selectionKey(ArtifactType.SKILL))
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val mcpPlans = bundle.mcpPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            isExecutable(operation.selectionKey(ArtifactType.MCP))
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val rulePlans = bundle.rulePlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation ->
            isExecutable(operation.selectionKey(ArtifactType.RULE))
        }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    }
    val userPlans = bundle.userPlans.filter { plan -> isExecutable(plan.selectionKey()) }
    return PreparedMixedExecution(
        skillPlans = skillPlans,
        mcpPlans = mcpPlans,
        rulePlans = rulePlans,
        unmanagedSkillSubscriptionIds = skillPlans.flatMap(SyncPlan::operations)
            .filter { operation -> operation.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf()) { operation -> operation.subscriptionId },
        conflictOverwriteSkillSubscriptionIds = skillPlans.flatMap(SyncPlan::operations)
            .filter { operation ->
                operation.isEligibleConflictOverwrite() &&
                    operation.selectionKey(ArtifactType.SKILL) in approvedOverwriteItemKeys
            }
            .mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId),
        unmanagedMcpSubscriptionIds = mcpPlans.flatMap(McpSyncPlan::operations)
            .filter { operation -> operation.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf()) { operation -> operation.subscriptionId },
        unmanagedRuleSubscriptionIds = rulePlans.flatMap(RuleSyncPlan::operations)
            .filter { operation -> operation.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf()) { operation -> operation.subscriptionId },
        agentsAppendRuleSubscriptionIds = rulePlans.flatMap(RuleSyncPlan::operations)
            .filter { operation ->
                operation.auxiliaryAppendApprovalRequired &&
                    operation.selectionKey(ArtifactType.RULE) in approvedOverwriteItemKeys
            }
            .mapTo(linkedSetOf(), RuleSyncPlanOperation::subscriptionId),
        userPlans = userPlans,
        allowUserUnmanagedOverwrite = userPlans.any { plan -> plan.state == SyncState.UNMANAGED },
        confirmDeletes = true,
        validateMcpWithCli = validateMcpWithCli,
        displayedItemCount = capabilities.size,
        unapprovedOverwriteCount = capabilities.count { (key, capability) ->
            capability.mode == MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL && !isExecutable(key)
        },
        blockedItemCount = capabilities.values.count { capability -> capability.mode == MixedPlanExecutionMode.BLOCKED },
        noActionItemCount = capabilities.values.count { capability -> capability.mode == MixedPlanExecutionMode.NO_ACTION },
        unselectedDirectItemCount = capabilities.count { (key, capability) ->
            capability.mode == MixedPlanExecutionMode.DIRECT && key !in selectedItemKeys
        },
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
 * @param onViewDiff 当前协议用户级计划按需打开完整只读 Diff 的回调。
 */
@Composable
private fun UserTargetPlanPanel(
    plans: List<CentralUserSyncPlan>,
    capabilities: Map<MixedPlanItemKey, MixedPlanExecutionCapability>,
    selectedItemKeys: Set<MixedPlanItemKey>,
    approvedOverwriteItemKeys: Set<MixedPlanItemKey>,
    selectionEnabled: Boolean,
    onSelectionChange: (MixedPlanItemKey, Boolean) -> Unit,
    onOverwriteApprovalChange: (MixedPlanItemKey, Boolean) -> Unit,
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
                    capabilities,
                    selectedItemKeys,
                    approvedOverwriteItemKeys,
                    selectionEnabled,
                    onSelectionChange,
                    onOverwriteApprovalChange,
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
                        capabilities,
                        selectedItemKeys,
                        approvedOverwriteItemKeys,
                        selectionEnabled,
                        onSelectionChange,
                        onOverwriteApprovalChange,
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
    capabilities: Map<MixedPlanItemKey, MixedPlanExecutionCapability>,
    selectedItemKeys: Set<MixedPlanItemKey>,
    approvedOverwriteItemKeys: Set<MixedPlanItemKey>,
    selectionEnabled: Boolean,
    onSelectionChange: (MixedPlanItemKey, Boolean) -> Unit,
    onOverwriteApprovalChange: (MixedPlanItemKey, Boolean) -> Unit,
    onRemove: (MixedPlanItemKey) -> Unit,
    onViewDiff: ((CentralUserSyncPlan) -> Unit)?,
) {
    val itemKey = plan.selectionKey()
    UnifiedPlanOperationCard(
        presentation = plan.toUnifiedPresentation(capabilities.getValue(itemKey)),
        selected = itemKey in selectedItemKeys,
        overwriteApproved = itemKey in approvedOverwriteItemKeys,
        selectionEnabled = selectionEnabled,
        onSelectionChange = { checked -> onSelectionChange(itemKey, checked) },
        onOverwriteApprovalChange = { approved -> onOverwriteApprovalChange(itemKey, approved) },
        onRemove = { onRemove(itemKey) },
        onViewDiff = onViewDiff?.takeIf {
            plan.fileDiffs.isNotEmpty() ||
                plan.artifactType == ArtifactType.MCP ||
                (plan.artifactType == ArtifactType.RULE && plan.ruleFiles.isNotEmpty())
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
    /** 面向用户的整体 Bundle 状态；Codex 辅助文件待修复时覆盖正文自身的“已同步”。 */
    val stateLabel: String,
    val operationLabel: String,
    val centralHash: String,
    val targetHash: String?,
    val baselineHash: String?,
    val warnings: List<String>,
    val fileDiffs: List<FileDiff> = emptyList(),
    val differenceLines: List<String> = emptyList(),
    val userLevelExists: Boolean = false,
    /** 统一执行资格决定卡片颜色、控件和最终过滤，不能由原始状态在渲染时重新推断。 */
    val capability: MixedPlanExecutionCapability,
)

/** 把一次性用户级计划投影为统一卡片；真实执行仍保留 [CentralUserSyncPlan]。 */
private fun CentralUserSyncPlan.toUnifiedPresentation(
    capability: MixedPlanExecutionCapability,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "user:$artifactId:${targetTool.name}",
    scopeLabel = "当前用户",
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath?.toString() ?: "无可执行目标",
    state = state,
    stateLabel = state.displayName,
    operationLabel = operationType.mixedPlanDisplayName(),
    centralHash = centralContentHash,
    targetHash = targetContentHash,
    baselineHash = null,
    warnings = listOf(explanation),
    fileDiffs = fileDiffs,
    differenceLines = if (artifactType == ArtifactType.RULE) {
        ruleFiles.filter { file -> file.previousHash != file.desiredHash }.map { file ->
            "${file.role}：${file.previousHash?.take(12) ?: "不存在"} → ${file.desiredHash.take(12)}"
        }
    } else {
        mcpDifferences.map { difference ->
            "${difference.fieldPath}：${difference.beforeSummary ?: "不存在"} → ${difference.afterSummary ?: "不存在"}"
        }
    },
    capability = capability,
)

/** 把项目级 Skill 操作投影为统一卡片，保留文件差异和用户级重复提示。 */
private fun SyncPlanOperation.toUnifiedPresentation(
    scopeLabel: String,
    userLevelExists: Boolean,
    capability: MixedPlanExecutionCapability,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "project:$subscriptionId",
    scopeLabel = scopeLabel,
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath.toString(),
    state = state,
    stateLabel = state.displayName,
    operationLabel = operationType.mixedPlanDisplayName(),
    centralHash = centralHash,
    targetHash = targetHash,
    baselineHash = baselineHash,
    warnings = warnings,
    fileDiffs = fileDiffs,
    userLevelExists = userLevelExists,
    capability = capability,
)

/** 把项目级 MCP 操作投影为统一卡片，结构化差异使用与用户级相同的文本位置。 */
private fun McpSyncPlanOperation.toUnifiedPresentation(
    scopeLabel: String,
    userLevelExists: Boolean,
    summary: McpCentralArtifactSummary?,
    capability: MixedPlanExecutionCapability,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "project:$subscriptionId",
    scopeLabel = scopeLabel,
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath.toString(),
    state = state,
    stateLabel = state.displayName,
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
    capability = capability,
)

/** 把项目级 Rule 操作投影为统一卡片；正文与 AGENTS 辅助入口 Diff 仍由专用窗口分面展示。 */
private fun RuleSyncPlanOperation.toUnifiedPresentation(
    scopeLabel: String,
    userLevelExists: Boolean,
    capability: MixedPlanExecutionCapability,
): UnifiedPlanPresentation = UnifiedPlanPresentation(
    stableKey = "project:$subscriptionId",
    scopeLabel = scopeLabel,
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath.toString(),
    state = state,
    stateLabel = if (requiresReferencedBundleRepair()) "待更新" else state.displayName,
    operationLabel = if (requiresReferencedBundleRepair() && operationType == SyncOperationType.NO_CHANGE) {
        "更新辅助文件"
    } else {
        operationType.mixedPlanDisplayName()
    },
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
    capability = capability,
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
 * @param overwriteApproved 是否已经逐卡授权覆盖现有目标。
 * @param onOverwriteApprovalChange 覆盖授权回调；仅执行方式要求覆盖确认时使用。
 */
@Composable
private fun UnifiedPlanOperationCard(
    presentation: UnifiedPlanPresentation,
    selected: Boolean,
    overwriteApproved: Boolean,
    selectionEnabled: Boolean,
    onSelectionChange: (Boolean) -> Unit,
    onOverwriteApprovalChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onViewDiff: (() -> Unit)? = null,
) {
    var detailsExpanded by remember(presentation.stableKey, presentation.fileDiffs, presentation.differenceLines) {
        mutableStateOf(false)
    }
    val statusColor = when (presentation.capability.mode) {
        MixedPlanExecutionMode.NO_ACTION -> SyncSuccess
        MixedPlanExecutionMode.DIRECT, MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL -> SyncPending
        MixedPlanExecutionMode.BLOCKED -> SyncConflict
    }
    val cardColor = when (presentation.capability.mode) {
        MixedPlanExecutionMode.NO_ACTION -> Color(0xFFF3FAF6)
        MixedPlanExecutionMode.DIRECT, MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL -> Color(0xFFFFFBEB)
        MixedPlanExecutionMode.BLOCKED -> Color(0xFFFEF2F2)
    }
    val executionLabel = when (presentation.capability.mode) {
        MixedPlanExecutionMode.DIRECT -> "可执行"
        MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL ->
            if (overwriteApproved) "已确认执行" else "需逐卡确认"
        MixedPlanExecutionMode.BLOCKED -> "不可执行"
        MixedPlanExecutionMode.NO_ACTION -> "无需执行"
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
                when (presentation.capability.mode) {
                    MixedPlanExecutionMode.DIRECT -> Checkbox(
                        checked = selected,
                        enabled = selectionEnabled,
                        onCheckedChange = onSelectionChange,
                    )
                    MixedPlanExecutionMode.BLOCKED, MixedPlanExecutionMode.NO_ACTION -> Checkbox(
                        checked = false,
                        enabled = false,
                        onCheckedChange = null,
                    )
                    // 高风险卡只在正文显示带完整含义的授权控件，避免两个复选框表达相互矛盾的状态。
                    MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL -> Unit
                }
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
                    "${presentation.operationLabel} · ${presentation.stateLabel} · $executionLabel",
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
                presentation.capability.reason,
                color = statusColor,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
            )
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
            if (presentation.capability.mode == MixedPlanExecutionMode.REQUIRES_OVERWRITE_APPROVAL) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = overwriteApproved,
                        enabled = selectionEnabled,
                        onCheckedChange = onOverwriteApprovalChange,
                    )
                    Text(
                        requireNotNull(presentation.capability.approvalLabel),
                        color = SyncPending,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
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
