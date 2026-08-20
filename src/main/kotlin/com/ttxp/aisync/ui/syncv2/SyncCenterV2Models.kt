package com.ttxp.aisync.ui.syncv2

import com.ttxp.aisync.application.CentralUserSyncPlan
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.McpCentralArtifactSummary
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.SyncCenterTab
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import java.util.Locale

/*
 * 保留旧 UI 内部名称可避免同步中心大量业务代码与测试产生无意义改名；真实枚举定义位于领域层，
 * 供启动设置安全持久化，UI 别名不能再增加仅存在于页面实现中的模式。
 */
internal typealias SyncCenterV2Mode = SyncCenterTab

/**
 * 三类中央制品在新版同步中心中的统一只读摘要。
 *
 * @property id 中央制品稳定 ID，用于创建订阅和关联跨页面导航请求。
 * @property name 面向用户的中央制品名称。
 * @property type Skill、MCP 或 Rule；该字段决定必须调用哪一个专用规划/执行服务。
 * @property catalogRevision 当前 ACTIVE Revision 的内部序号，仅用于展示。
 * @property warning 中央快照读取或 SecretRef 检查产生的安全摘要；不包含配置正文或密钥明文。
 */
internal data class SyncCenterArtifactItem(
    val id: String,
    val name: String,
    val type: ArtifactType,
    val catalogRevision: Long?,
    val warning: String? = null,
)

/**
 * 订阅管理树中的一条逻辑挂载。
 *
 * 数据库按“项目 × 制品 × 工具 × 物理目标”保存绑定；Skill 规划服务会把 Codex 双目录折叠成一个
 * 逻辑工具订阅，界面再把同一项目、同一制品的多个工具订阅合并为一行。勾选逻辑 Codex ID 后，
 * 规划器会扩展其全部物理绑定，UI 不得自行猜测路径。
 *
 * @property project 所属项目。
 * @property artifact 中央制品摘要。
 * @property subscriptions 同一制品在该项目下的全部工具订阅，至少一条。
 * @property state 多工具状态按风险优先级合并后的展示状态；为空表示尚未完成状态检查。
 */
internal data class ProjectMountedArtifact(
    val project: RegisteredProject,
    val artifact: SyncCenterArtifactItem,
    val subscriptions: List<SubscriptionView>,
    val state: SyncState?,
) {
    /**
     * 判断当前制品是否已在指定工具上建立启用订阅。
     *
     * 项目树的工具按钮不能根据合并后的制品状态或工具名称文本推断勾选状态，必须回到持久订阅记录；
     * 这样在同一制品只订阅部分工具时，三个按钮仍能分别准确显示。
     *
     * @param tool 需要检查的 Codex、Cursor 或 Claude 目标工具。
     * @return 存在对应启用订阅时返回 `true`；不存在或仅有停用记录时返回 `false`。
     */
    fun isSubscribed(tool: ToolType): Boolean = subscriptions.any { view ->
        view.subscription.enabled && view.subscription.targetTool == tool
    }
}

/**
 * 新同步中心一次加载得到的只读快照。
 *
 * 项目、中央制品和订阅在同一个 IO 任务中顺序读取；启动统一刷新或显式实时刷新时，同一任务还会
 * 加入三类即时计划状态。仅加载元数据时状态映射为空，UI 必须显示“待检查”，不得拿数据库订阅
 * 猜测部署状态。该快照不包含任何项目文件正文。
 */
internal data class SyncCenterV2Snapshot(
    val projects: List<RegisteredProject>,
    val artifacts: List<SyncCenterArtifactItem>,
    val subscriptionsByType: Map<ArtifactType, List<SubscriptionView>>,
    val statesBySubscriptionId: Map<String, SyncState>,
    val mcpSummariesByArtifactId: Map<String, McpCentralArtifactSummary>,
    /**
     * 中央 Skill ID 对应的项目副本所在项目集合。
     *
     * 该关系来自项目最近一次只读扫描缓存，只按规范化 Skill 名称关联，不表示已经建立订阅或存在
     * 可信同步基线。
     */
    val skillCopyToolsByArtifactAndProject: Map<String, Map<String, Set<ToolType>>> = emptyMap(),
    /**
     * 中央 MCP ID 对应的项目级同名 Server 及其工具集合。
     *
     * 项目扫描器已经把共享配置拆成单 Server 发现项，因此这里可以按 Server 精确名称关联中央制品；
     * 该关系仍只是只读现场证据，不代表订阅或允许覆盖。快捷同步只有在同工具用户级 Server 也实际
     * 存在时才消费这份映射，避免把仅项目级存在的 MCP 自动扩大到新的编排范围。
     */
    val mcpCopyToolsByArtifactAndProject: Map<String, Map<String, Set<ToolType>>> = emptyMap(),
    /**
     * 中央 Rule ID 对应的项目级同名 Rule 及其工具集合。
     *
     * 该关系只用于制品库快捷同步恢复用户已经存在的“项目 × 工具”现场；订阅 ID 仍从
     * [subscriptionsByType] 单独合并，项目文件是否可接管继续由 Rule 专用规划器实时判断。
     */
    val ruleCopyToolsByArtifactAndProject: Map<String, Map<String, Set<ToolType>>> = emptyMap(),
    /**
     * 已存在成功同步基线的订阅 ID。
     *
     * 拖拽混合执行可能出现前序类型成功、后序类型失败；刷新后用该集合把已成功项从“临时订阅”
     * 转为长期订阅，避免用户清理失败草稿时误删已经完成同步的关系。
     */
    val baselineSubscriptionIds: Set<String> = emptySet(),
) {
    /** 所有制品类型的启用订阅平铺视图，用于精确拆分同步范围。 */
    val subscriptions: List<SubscriptionView>
        get() = ArtifactType.entries.flatMap { type -> subscriptionsByType[type].orEmpty() }

    /** 按订阅 ID 反查制品类型，执行时据此路由到三套隔离协议。 */
    val artifactTypeBySubscriptionId: Map<String, ArtifactType>
        get() = buildMap {
            subscriptionsByType.forEach { (type, views) ->
                views.forEach { view -> put(view.subscription.id, type) }
            }
        }
}

/**
 * 计算从制品库进入拖拽编排时需要自动选中的目标项目。
 *
 * Skill 项目副本代表用户已经在项目现场使用同名 Skill，即使尚未订阅也应成为候选；三类制品已有
 * 启用订阅的项目同样必须选中。返回值只包含当前快照仍然登记的项目，避免已移除项目的扫描缓存或
 * 孤立订阅污染右侧范围。本函数只处理内存快照，不创建订阅、不生成计划，也不访问项目文件。
 *
 * @param artifactId 制品库同步快捷入口携带的中央制品稳定 ID。
 * @return “同名 Skill 项目副本项目 ∪ 当前启用订阅项目”的稳定 ID 集合；制品不存在时返回空集合。
 */
internal fun suggestedProjectIdsForArtifactNavigation(
    snapshot: SyncCenterV2Snapshot,
    artifactId: String,
): Set<String> {
    if (snapshot.artifacts.none { artifact -> artifact.id == artifactId }) return emptySet()
    val validProjectIds = snapshot.projects.mapTo(hashSetOf(), RegisteredProject::id)
    val subscribedProjectIds = snapshot.subscriptions
        .asSequence()
        .filter { view -> view.subscription.artifactId == artifactId && view.subscription.enabled }
        .map { view -> view.subscription.projectId }
    return buildSet {
        addAll(snapshot.skillCopyToolsByArtifactAndProject[artifactId].orEmpty().keys)
        addAll(subscribedProjectIds)
    }.intersect(validProjectIds)
}

/**
 * 为制品库快捷同步构造可以直接显示在右侧投放区的编排草稿。
 *
 * 目标工具只来自两类可证明关系：最近扫描到的同名 Skill 副本工具，以及该中央制品已有的启用订阅
 * 工具。已有订阅同时带回精确订阅 ID；只有项目副本、尚无订阅的工具仍保持待订阅状态，直到用户
 * 点击“生成同步计划”后才由既有临时订阅协议处理。本函数不会写数据库或项目文件。
 *
 * @param snapshot 最新同步中心只读快照。
 * @param artifact 已通过 ID 和类型校验的 ACTIVE 中央制品。
 * @return 按项目稳定顺序排列的编排草稿；没有可证明工具关系时返回空列表。
 */
internal fun suggestedDragAssignmentsForArtifactNavigation(
    snapshot: SyncCenterV2Snapshot,
    artifact: SyncCenterArtifactItem,
    existingUserTools: Set<ToolType> = emptySet(),
): List<DragAssignment> {
    val validProjectIds = snapshot.projects.mapTo(hashSetOf(), RegisteredProject::id)
    val copyToolsByProject = when (artifact.type) {
        ArtifactType.SKILL -> snapshot.skillCopyToolsByArtifactAndProject[artifact.id].orEmpty()
        ArtifactType.MCP -> snapshot.mcpCopyToolsByArtifactAndProject[artifact.id]
            .orEmpty()
            .mapValues { (_, tools) -> tools.intersect(existingUserTools) }
            .filterValues(Set<ToolType>::isNotEmpty)
        ArtifactType.RULE -> snapshot.ruleCopyToolsByArtifactAndProject[artifact.id].orEmpty()
    }
    val subscriptionsByProject = snapshot.subscriptions
        .filter { view ->
            view.subscription.artifactId == artifact.id &&
                view.subscription.enabled &&
                view.subscription.projectId in validProjectIds
        }
        .groupBy { view -> view.subscription.projectId }
    return (copyToolsByProject.keys + subscriptionsByProject.keys)
        .asSequence()
        .filter(validProjectIds::contains)
        .mapNotNull { projectId ->
            val projectSubscriptions = subscriptionsByProject[projectId].orEmpty()
            val subscriptionIdsByTool = projectSubscriptions.associate { view ->
                view.subscription.targetTool to view.subscription.id
            }
            val targetTools = copyToolsByProject[projectId].orEmpty() + subscriptionIdsByTool.keys
            targetTools.takeIf(Set<ToolType>::isNotEmpty)?.let { tools ->
                DragAssignment(
                    projectId = projectId,
                    artifact = artifact,
                    targetTools = tools,
                    subscriptionIdsByTool = subscriptionIdsByTool,
                )
            }
        }
        .sortedBy(DragAssignment::projectId)
        .toList()
}

/**
 * 制品库快捷同步进入拖拽编排后的全新页面状态。
 *
 * 每次跨页面同步请求都代表一个新的编排会话，不能与 RetainedContentHost 保留的旧项目或旧制品草稿
 * 做并集。调用方应在撤销旧草稿的临时订阅后，用本结果完整替换项目选择和分配列表；没有相关项目
 * 时两个集合都为空，等待用户手动选择项目。
 *
 * @property selectedProjectIds 当前制品可证明相关的项目 ID，完整替换旧项目选择。
 * @property assignments 只包含当前制品的建议分配，完整替换旧拖拽草稿。
 */
internal data class ArtifactNavigationDraft(
    val selectedProjectIds: Set<String>,
    val assignments: List<DragAssignment>,
    /** 是否展示唯一的“当前用户”目标；仅 Skill/MCP 快捷同步可根据已存在目标自动选中。 */
    val userTargetSelected: Boolean = false,
    /** 把当前 Skill/MCP 同时放入已存在的用户级目标，便于编排区完整呈现实际作用域。 */
    val userAssignments: List<UserDragAssignment> = emptyList(),
)

/**
 * 根据最新快照生成一次全新的制品库跳转编排，不读取或合并任何旧页面状态。
 *
 * @param existingUserTools 只允许传入已确认存在目标的用户级工具。Skill 由目标目录实时计划证明，
 * MCP 由精确同名 Server 检查证明；内容相同或不同均可，缺失、无法判断和停用状态不得自动带入。
 * @param requestedProjectId 右键具体项目副本发起时的精确项目 ID；非空时只保留该项目的
 * 编排卡，不把同名 Skill 的其它项目扩大进本次范围。项目不存在或与制品无可证明
 * 关系时返回空项目草稿，由上层显示过期提示。
 */
internal fun freshArtifactNavigationDraft(
    snapshot: SyncCenterV2Snapshot,
    artifact: SyncCenterArtifactItem,
    existingUserTools: Set<ToolType> = emptySet(),
    requestedProjectId: String? = null,
): ArtifactNavigationDraft {
    val supportedUserTools = existingUserTools
        .takeIf { artifact.type == ArtifactType.SKILL || artifact.type == ArtifactType.MCP }
        .orEmpty()
    val assignments = suggestedDragAssignmentsForArtifactNavigation(snapshot, artifact, supportedUserTools)
        .let { suggested ->
            // 具体项目副本的右键快捷入口只授权该项目；null 保留原有“中央制品快捷同步”语义。
            requestedProjectId?.let { projectId ->
                suggested.filter { assignment -> assignment.projectId == projectId }
            } ?: suggested
        }
    return ArtifactNavigationDraft(
        selectedProjectIds = assignments.mapTo(linkedSetOf(), DragAssignment::projectId),
        assignments = assignments,
        // 项目副本快捷入口明确只指向项目，不应附带用户级 Skill/MCP 目标。
        // 当前用户只是一个展示落点；真实深链同步工具范围由下面的 userAssignments 精确保存。
        userTargetSelected = requestedProjectId == null && supportedUserTools.isNotEmpty(),
        userAssignments = supportedUserTools.takeIf { requestedProjectId == null }.orEmpty()
            .sortedBy(ToolType::ordinal)
            .map { tool -> UserDragAssignment(artifact = artifact, targetTool = tool) },
    )
}

/**
 * 一次统一确认窗中承载的三类只读计划。
 *
 * 该模型只是 UI 聚合容器，不会把三类计划转换成通用写盘操作。确认执行时仍逐类调用既有
 * Skill、MCP、Rule 执行服务，从而保持目录替换、共享配置局部写和 Rule 受管区块协议隔离。
 */
internal data class MixedSyncPlanBundle(
    val scopeLabel: String,
    val skillPlans: List<SyncPlan>,
    val mcpPlans: List<McpSyncPlan>,
    val rulePlans: List<RuleSyncPlan>,
    /**
     * 用户级目标采用一次性安全计划，不属于项目订阅。它们仍放入同一确认窗口，便于用户一次查看
     * 项目与用户级影响范围，但执行时必须交回独立用户级服务，不能转换成项目计划。
     */
    val userPlans: List<CentralUserSyncPlan> = emptyList(),
    /**
     * 当前用户目录中已经存在同类型、同名称、同工具配置的项目订阅 ID。
     *
     * 该集合来自生成计划时的一次只读用户环境扫描，只影响二次确认窗口的默认勾选状态；它不改变
     * 项目订阅、不作为覆盖授权，也不能替代执行前的实时计划复核。
     */
    val userLevelExistingSubscriptionIds: Set<String> = emptySet(),
    /**
     * 用户环境扫描失败时的非阻断摘要。扫描失败不能伪装成“不存在用户级配置”，所以确认窗口必须
     * 明确告知用户本次无法自动预警；真正项目同步仍可由用户逐项确认后继续。
     */
    val userLevelDiscoveryWarning: String? = null,
) {
    /** 计划中实际包含的全部订阅 ID；用于判断空范围和审计展示。 */
    val subscriptionIds: Set<String>
        get() = buildSet {
            skillPlans.flatMap(SyncPlan::operations).forEach { add(it.subscriptionId) }
            mcpPlans.flatMap(McpSyncPlan::operations).forEach { add(it.subscriptionId) }
            rulePlans.flatMap(RuleSyncPlan::operations).forEach { add(it.subscriptionId) }
        }

    val isEmpty: Boolean
        get() = subscriptionIds.isEmpty() && userPlans.isEmpty()
}

/**
 * 计算项目计划中哪些订阅已经有对应用户级配置。
 *
 * 身份规则为“协议类型 + 规范化名称 + 工具”。Skill 的共享用户目录会在扫描模型中同时声明多个
 * 工具，因此 Codex/Cursor 会分别命中；MCP 按 Server 名称命中；Rule 只做同名同工具提示，不据此
 * 推断两个规则正文等价。结果只用于默认取消勾选，用户仍可显式勾选以强制增加项目级配置。
 *
 * @param bundle 已由三类规划器产生的项目计划；其 [MixedSyncPlanBundle.userPlans] 不参与判断。
 * @param userArtifacts 当前用户环境只读扫描得到的物理配置摘要，不得包含 MCP Header/Token 明文。
 * @return 命中用户级对应项的项目订阅 ID 集合；输入为空时返回空集合。
 */
internal fun findSubscriptionsWithUserLevelCounterpart(
    bundle: MixedSyncPlanBundle,
    userArtifacts: List<UserConfigurationArtifact>,
): Set<String> {
    val userIdentities = buildSet {
        userArtifacts.forEach { artifact ->
            artifact.tools.forEach { tool ->
                add(UserLevelArtifactIdentity(artifact.type, normalizeArtifactName(artifact.name), tool))
            }
        }
    }
    return buildSet {
        bundle.skillPlans.flatMap(SyncPlan::operations).forEach { operation ->
            if (operation.toUserLevelIdentity(ArtifactType.SKILL) in userIdentities) add(operation.subscriptionId)
        }
        bundle.mcpPlans.flatMap(McpSyncPlan::operations).forEach { operation ->
            if (operation.toUserLevelIdentity(ArtifactType.MCP) in userIdentities) add(operation.subscriptionId)
        }
        bundle.rulePlans.flatMap(RuleSyncPlan::operations).forEach { operation ->
            if (operation.toUserLevelIdentity(ArtifactType.RULE) in userIdentities) add(operation.subscriptionId)
        }
    }
}

/** 用户级存在性判断使用的运行期逻辑身份；不会持久化到 SQLite。 */
private data class UserLevelArtifactIdentity(
    val artifactType: ArtifactType,
    val normalizedName: String,
    val targetTool: ToolType,
)

/** 将三类项目操作的共同身份字段转换为用户级逻辑身份。 */
private fun SyncPlanOperation.toUserLevelIdentity(type: ArtifactType): UserLevelArtifactIdentity =
    UserLevelArtifactIdentity(type, normalizeArtifactName(artifactName), targetTool)

/** 将 MCP 项目操作转换为用户级逻辑身份，不读取结构化配置或密钥。 */
private fun McpSyncPlanOperation.toUserLevelIdentity(type: ArtifactType): UserLevelArtifactIdentity =
    UserLevelArtifactIdentity(type, normalizeArtifactName(artifactName), targetTool)

/** 将 Rule 项目操作转换为用户级逻辑身份；名称只用于风险提示，不表示正文等价。 */
private fun RuleSyncPlanOperation.toUserLevelIdentity(type: ArtifactType): UserLevelArtifactIdentity =
    UserLevelArtifactIdentity(type, normalizeArtifactName(artifactName), targetTool)

/** 使用固定 Locale 规范化跨平台配置名称，避免土耳其语等系统区域设置影响匹配。 */
private fun normalizeArtifactName(value: String): String = value.trim().lowercase(Locale.ROOT)

/**
 * 把 Skill 项目计划拆成“一条订阅操作一个计划”的安全执行单元。
 *
 * 原计划 ID 在追加订阅 ID 后保持可追踪且避免同一项目多条作业重名；项目级警告继续保留，执行器
 * 仍会对每个单元重新规划、备份、原子替换并独立回滚。
 */
internal fun splitSkillPlansByOperation(plans: List<SyncPlan>): List<SyncPlan> =
    plans.flatMap { plan ->
        plan.operations.map { operation ->
            plan.copy(
                id = "${plan.id}:${operation.subscriptionId}",
                operations = listOf(operation),
            )
        }
    }

/**
 * 把 MCP 项目计划拆成单 Server、单工具执行单元。
 *
 * 多个 Server 可能共享同一配置文件，因此调用方必须在每个前序单元结束后重新规划下一单元，刷新
 * 共享文件 Hash；本函数只划分事务边界，不修改预览 Hash。
 */
internal fun splitMcpPlansByOperation(plans: List<McpSyncPlan>): List<McpSyncPlan> =
    plans.flatMap { plan ->
        plan.operations.map { operation -> plan.copy(operations = listOf(operation)) }
    }

/**
 * 把 Rule 项目计划拆成单规则、单工具执行单元。
 *
 * 受管区块 Rule 可能共享入口文件和 manifest；与 MCP 相同，调用方执行下一单元前必须重新规划，
 * 但每个单元仍由 Rule 专用双文件补偿协议独立提交或回滚。
 */
internal fun splitRulePlansByOperation(plans: List<RuleSyncPlan>): List<RuleSyncPlan> =
    plans.flatMap { plan ->
        plan.operations.map { operation -> plan.copy(operations = listOf(operation)) }
    }

/**
 * 执行失败后保留确认窗时，只留下真正失败的项目订阅和用户级目标。
 *
 * 混合同步允许同一次确认中“部分成功、部分失败”。成功项已经写入基线或用户配置，继续放在旧计划
 * 弹窗里会展示过期 Hash，也可能让用户误以为还需要重复执行；失败项则需要保留在弹窗中供用户查看
 * 错误摘要、调整接管/删除/CLI 验收选项后再次生成或重试。本函数只裁剪内存计划，不修改订阅、
 * 项目文件、用户配置或任何基线。
 *
 * @param failedProjectSubscriptionIds 本轮项目级失败操作的订阅 ID；空集合会移除全部项目级计划。
 * @param failedUserTargets 本轮用户级失败目标，以“中央制品 ID + 目标工具”定位；空集合会移除全部
 * 用户级计划。
 * @return 只包含失败项的新确认窗计划；若没有失败项，返回的计划为空。
 */
internal fun retainFailedMixedPlanItems(
    bundle: MixedSyncPlanBundle,
    failedProjectSubscriptionIds: Set<String>,
    failedUserTargets: Set<Pair<String, ToolType>>,
): MixedSyncPlanBundle = bundle.copy(
    skillPlans = bundle.skillPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation -> operation.subscriptionId in failedProjectSubscriptionIds }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    },
    mcpPlans = bundle.mcpPlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation -> operation.subscriptionId in failedProjectSubscriptionIds }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    },
    rulePlans = bundle.rulePlans.mapNotNull { plan ->
        val operations = plan.operations.filter { operation -> operation.subscriptionId in failedProjectSubscriptionIds }
        plan.copy(operations = operations).takeIf { operations.isNotEmpty() }
    },
    userPlans = bundle.userPlans.filter { plan -> plan.artifactId to plan.targetTool in failedUserTargets },
    userLevelExistingSubscriptionIds = bundle.userLevelExistingSubscriptionIds.intersect(failedProjectSubscriptionIds),
)

/**
 * 将中央数据库模型转换为新版页面摘要。
 *
 * @param artifact 必须是具有 ACTIVE Revision 的中央制品；调用方通过规划服务的 ACTIVE 查询取得。
 * @param warning 可选安全摘要，不得传入配置正文或 SecretRef 解析值。
 */
internal fun CentralArtifact.toSyncCenterItem(warning: String? = null): SyncCenterArtifactItem =
    SyncCenterArtifactItem(
        id = id,
        name = name,
        type = type,
        catalogRevision = activeCatalogRevision,
        warning = warning,
    )

/**
 * 按保守风险优先级合并同一制品的多个工具状态。
 *
 * 例如同一 Skill 同时订阅 Codex 与 Cursor，其中一个目标冲突时，项目树必须显示“冲突”，不能被另一个
 * `IN_SYNC` 订阅掩盖。输入为空表示状态尚未取得，返回 `null`。
 */
internal fun mergeSyncStates(states: List<SyncState>): SyncState? {
    if (states.isEmpty()) return null
    val riskOrder = listOf(
        SyncState.CONFLICT,
        SyncState.LOCAL_MODIFIED,
        SyncState.UNMANAGED,
        SyncState.MISSING,
        SyncState.OUTDATED,
        SyncState.IN_SYNC,
    )
    return riskOrder.first { candidate -> candidate in states }
}

/**
 * 把一个项目下的工具级订阅合并成制品级树节点。
 *
 * @param project 当前项目。
 * @param snapshot 页面只读快照。
 * @return 按制品类型、名称和 ID 稳定排序的挂载列表；找不到中央摘要的孤立订阅会被忽略，因为
 * 该情况表示数据库关系异常，不能由 UI 猜测制品身份。
 */
internal fun mountedArtifactsForProject(
    project: RegisteredProject,
    snapshot: SyncCenterV2Snapshot,
): List<ProjectMountedArtifact> {
    val artifactsById = snapshot.artifacts.associateBy(SyncCenterArtifactItem::id)
    return snapshot.subscriptions
        .filter { view -> view.subscription.projectId == project.id && view.subscription.enabled }
        .groupBy { view -> view.subscription.artifactId }
        .mapNotNull { (artifactId, views) ->
            val artifact = artifactsById[artifactId] ?: return@mapNotNull null
            ProjectMountedArtifact(
                project = project,
                artifact = artifact,
                subscriptions = views.sortedBy { view -> view.subscription.targetTool.ordinal },
                state = mergeSyncStates(
                    views.mapNotNull { view -> snapshot.statesBySubscriptionId[view.subscription.id] },
                ),
            )
        }
        .sortedWith(
            compareBy<ProjectMountedArtifact> { item -> item.artifact.type.ordinal }
                .thenBy { item -> item.artifact.name.lowercase() }
                .thenBy { item -> item.artifact.id },
        )
}

/**
 * 从只读快照中隐藏尚未通过同步确认的拖拽临时订阅。
 *
 * 临时订阅因计划器和执行前复核需要精确 ID 而短暂存在数据库，但不能提前出现在“订阅管理”，也不能
 * 被“同步全部订阅”扩大范围。该函数只创建过滤后的内存快照，不删除数据库记录；同步成功后调用方
 * 清空临时标记，下一次刷新自然恢复为长期订阅。
 *
 * @param hiddenSubscriptionIds 当前拖拽草稿中的临时订阅 ID。
 * @return 不包含这些订阅、状态和基线标记的新快照；空集合直接返回当前实例。
 */
internal fun SyncCenterV2Snapshot.withoutSubscriptions(
    hiddenSubscriptionIds: Set<String>,
): SyncCenterV2Snapshot {
    if (hiddenSubscriptionIds.isEmpty()) return this
    return copy(
        subscriptionsByType = subscriptionsByType.mapValues { (_, views) ->
            views.filterNot { view -> view.subscription.id in hiddenSubscriptionIds }
        },
        statesBySubscriptionId = statesBySubscriptionId - hiddenSubscriptionIds,
        baselineSubscriptionIds = baselineSubscriptionIds - hiddenSubscriptionIds,
    )
}
