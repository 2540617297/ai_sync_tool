package com.ttxp.aisync.ui.syncv2

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType

/**
 * 拖拽编排中的一条临时分配。
 *
 * 拖拽确认只记录目标工具，不立即创建订阅。生成计划时，已有订阅直接复用；缺失工具会建立计划器
 * 所需的临时订阅，并记录在 [provisionalTools] 中。点击卡片上的 `×` 或“清空编排”时，调用方只
 * 撤销这些临时订阅，绝不能删除拖拽前已经存在的长期订阅。
 *
 * @property projectId 目标项目稳定 ID。
 * @property artifact 用户拖入的 ACTIVE 中央制品。
 * @property targetTools 本次明确选择的全部目标工具；可以包含已有订阅和待创建订阅。
 * @property subscriptionIdsByTool 生成计划可使用的“工具 → 精确订阅 ID”；拖入后、生成计划前允许为空。
 * @property provisionalTools 本次编排新建且尚未通过同步确认保留的工具订阅。
 */
internal data class DragAssignment(
    val projectId: String,
    val artifact: SyncCenterArtifactItem,
    val targetTools: Set<ToolType>,
    val subscriptionIdsByTool: Map<ToolType, String> = emptyMap(),
    val provisionalTools: Set<ToolType> = emptySet(),
) {
    /** 当前已取得的精确订阅 ID；待订阅工具在生成计划前不会出现在这里。 */
    val subscriptionIds: Set<String>
        get() = subscriptionIdsByTool.values.toSet()

    /** 仍未建立计划器临时订阅的工具，用于界面明确展示草稿状态。 */
    val pendingTools: Set<ToolType>
        get() = targetTools - subscriptionIdsByTool.keys
}

/**
 * 中央制品到用户级工具的一次性拖拽分配。
 *
 * 用户主目录不是项目，不创建订阅、项目 ID 或扫描缓存。界面只展示一个“当前用户”落点，用户在
 * 制品拖入后的二级框中再选择 Codex、Cursor、Claude；一条分配仍只对应一个工具，确保后续一次性
 * 计划保持精确的“制品 + 工具”身份。
 *
 * @property artifact 用户拖入的 ACTIVE 中央制品。
 * @property targetTool 固定用户级目标工具。
 */
internal data class UserDragAssignment(
    val artifact: SyncCenterArtifactItem,
    val targetTool: ToolType,
)

/**
 * 合并用户级拖拽分配并保持稳定顺序。
 *
 * @param existing 当前草稿。
 * @param incoming 本次拖入的分配。
 * @return 按工具、制品类型、名称排序且无重复项的新列表。
 */
internal fun mergeUserDragAssignments(
    existing: List<UserDragAssignment>,
    incoming: List<UserDragAssignment>,
): List<UserDragAssignment> =
    (existing + incoming)
        .associateBy { assignment -> assignment.targetTool to assignment.artifact.id }
        .values
        .sortedWith(
            compareBy<UserDragAssignment> { assignment -> assignment.targetTool.ordinal }
                .thenBy { assignment -> assignment.artifact.type.ordinal }
                .thenBy { assignment -> assignment.artifact.name.lowercase() },
        )

/**
 * 完整替换一个用户级制品的目标工具集合。
 *
 * 用户级草稿没有订阅或文件副作用，因此编辑无需像项目临时订阅那样执行撤销流程；但必须一次性
 * 发布完整新列表，避免逐工具更新 Compose 状态时遗留已取消条目。
 *
 * @param existing 当前全部用户级草稿。
 * @param artifactId 要编辑的中央制品稳定 ID。
 * @param selectedTools 用户确认后的非空完整工具集合。
 * @return 保留其它制品，并用新工具集合替换目标制品后的稳定排序列表。
 * @throws IllegalArgumentException 制品不存在或工具集合为空时抛出。
 */
internal fun replaceUserDragAssignmentTools(
    existing: List<UserDragAssignment>,
    artifactId: String,
    selectedTools: Set<ToolType>,
): List<UserDragAssignment> {
    require(selectedTools.isNotEmpty()) { "用户级制品至少需要一个目标工具" }
    val artifact = existing.firstOrNull { assignment -> assignment.artifact.id == artifactId }?.artifact
        ?: throw IllegalArgumentException("用户级编排草稿中不存在制品：$artifactId")
    return mergeUserDragAssignments(
        existing = existing.filterNot { assignment -> assignment.artifact.id == artifactId },
        incoming = selectedTools.map { tool -> UserDragAssignment(artifact = artifact, targetTool = tool) },
    )
}

/**
 * 合并同一项目、同一制品的多次拖入选择。
 *
 * 后一次拖入可以补充目标工具，但不能丢失前一次已经建立的临时订阅标记，否则后续移除将无法安全
 * 撤销草稿。调用方必须保证两条分配具有相同项目和制品 ID。
 */
internal fun mergeDragAssignments(
    existing: DragAssignment,
    incoming: DragAssignment,
): DragAssignment {
    require(existing.projectId == incoming.projectId && existing.artifact.id == incoming.artifact.id) {
        "只能合并同一项目和同一中央制品的拖拽分配"
    }
    return existing.copy(
        targetTools = existing.targetTools + incoming.targetTools,
        subscriptionIdsByTool = existing.subscriptionIdsByTool + incoming.subscriptionIdsByTool,
        provisionalTools = existing.provisionalTools + incoming.provisionalTools,
    )
}

/**
 * 使用二级工具选择框的完整结果替换项目制品编排范围。
 *
 * 该函数只计算运行期状态，不创建或删除订阅。新选工具可复用页面最新快照中的长期订阅 ID；取消
 * 工具时同步裁剪订阅 ID 和临时订阅标记，避免后续计划继续包含已取消目标。调用方若发现被取消
 * 集合包含临时订阅，必须先通过对应规划服务安全撤销，再发布返回结果。
 *
 * @param assignment 当前项目与中央制品的编排分配。
 * @param selectedTools 二级框确认后的完整工具集合，必须至少包含一个工具。
 * @param existingSubscriptionIdsByTool 页面最新快照中可复用的“工具 → 启用订阅 ID”。
 * @return 已按用户选择完整替换工具范围的新分配。
 */
internal fun replaceDragAssignmentTools(
    assignment: DragAssignment,
    selectedTools: Set<ToolType>,
    existingSubscriptionIdsByTool: Map<ToolType, String> = emptyMap(),
): DragAssignment {
    require(selectedTools.isNotEmpty()) { "项目制品编排至少需要一个目标工具" }
    val retainedSubscriptionIds = assignment.subscriptionIdsByTool.filterKeys { tool -> tool in selectedTools }
    val reusableSubscriptionIds = existingSubscriptionIdsByTool.filterKeys { tool -> tool in selectedTools }
    return assignment.copy(
        targetTools = selectedTools,
        // 页面最新快照放在右侧覆盖旧卡片 ID，避免其它入口重建订阅后继续引用失效身份。
        subscriptionIdsByTool = retainedSubscriptionIds + reusableSubscriptionIds,
        provisionalTools = assignment.provisionalTools.intersect(selectedTools),
    )
}

/**
 * 返回二级框相对当前卡片真正移除的临时工具。
 *
 * 长期订阅不属于返回集合，因为从本次编排移除长期工具只缩小计划范围，不取消数据库订阅。
 */
internal fun removedProvisionalTools(
    assignment: DragAssignment,
    selectedTools: Set<ToolType>,
): Set<ToolType> {
    require(selectedTools.isNotEmpty()) { "项目制品编排至少需要一个目标工具" }
    return assignment.provisionalTools - selectedTools
}

/** “应用到所有”确认后得到的精确项目与当前用户范围。 */
internal data class DragTargetScope(
    val projects: List<RegisteredProject>,
    val includeCurrentUser: Boolean,
)

/**
 * 解析一次拖拽工具弹窗最终应用到哪些目标。
 *
 * @param primaryProjectId 制品实际释放到的项目 ID；释放到当前用户时为 `null`。
 * @param selectedProjects 当前目标选择框中的有序项目列表。
 * @param userTargetSelected 当前用户是否也在本轮目标范围内。
 * @param applyToAllTargets 是否勾选“应用到所有已选目标”。
 * @return 未批量应用时只包含实际释放目标；批量应用时包含所有项目及可选当前用户。
 * @throws IllegalArgumentException 实际释放目标已不在当前选择中时抛出，防止扩大到陈旧目标。
 */
internal fun resolveDragTargetScope(
    primaryProjectId: String?,
    selectedProjects: List<RegisteredProject>,
    userTargetSelected: Boolean,
    applyToAllTargets: Boolean,
): DragTargetScope {
    if (primaryProjectId == null) {
        require(userTargetSelected) { "当前用户未被选择，不能作为拖拽主目标" }
    } else {
        require(selectedProjects.any { project -> project.id == primaryProjectId }) {
            "拖拽主项目已不在当前选择中：$primaryProjectId"
        }
    }
    if (applyToAllTargets) {
        return DragTargetScope(selectedProjects, includeCurrentUser = userTargetSelected)
    }
    return DragTargetScope(
        projects = primaryProjectId?.let { id ->
            listOf(selectedProjects.first { project -> project.id == id })
        }.orEmpty(),
        includeCurrentUser = primaryProjectId == null,
    )
}

/**
 * 生成用户点击中央制品卡时的操作提示。
 *
 * 点击只解释当前状态，不改变订阅或编排；真正加入范围仍需拖入项目。已有订阅无论是 `IN_SYNC`
 * 还是 `OUTDATED` 都允许拖入，规划器会分别生成无变化或更新操作；本地修改和冲突仍由计划阻断。
 */
internal fun dragArtifactGuidance(
    artifact: SyncCenterArtifactItem,
    selectedProjects: List<RegisteredProject>,
    snapshot: SyncCenterV2Snapshot,
): String {
    if (selectedProjects.isEmpty()) {
        return "请先选择目标项目，再将 ${artifact.name} 拖入右侧项目区域。"
    }
    val projectIds = selectedProjects.mapTo(hashSetOf()) { project -> project.id }
    val related = snapshot.subscriptions.filter { view ->
        view.subscription.projectId in projectIds && view.subscription.artifactId == artifact.id
    }
    if (related.isEmpty()) {
        return "按住 ${artifact.name} 并拖入右侧项目；拖入阶段只保存编排草稿，不会立即订阅。"
    }
    val relatedProjectNames = selectedProjects.filter { project ->
        related.any { view -> view.subscription.projectId == project.id }
    }.joinToString("、") { project -> project.name }
    val relatedStates = related.mapNotNull { view -> snapshot.statesBySubscriptionId[view.subscription.id] }
    val stateHint = when {
        relatedStates.any { state -> state in setOf(SyncState.CONFLICT, SyncState.LOCAL_MODIFIED, SyncState.UNMANAGED) } ->
            "检测到本地修改或冲突，计划会展示并阻断不安全覆盖"

        SyncState.OUTDATED in relatedStates -> "检测到中央版本较新，计划会生成更新操作"
        relatedStates.isNotEmpty() && relatedStates.all { state -> state == SyncState.IN_SYNC } ->
            "当前已是最新版本，计划会显示无变化"

        else -> "生成计划时会重新比较中央、目标和同步基线"
    }
    return "${artifact.name} 已在 $relatedProjectNames 存在订阅，仍允许继续拖入；$stateHint。"
}

/**
 * 根据最新项目选择和投放区域边界解析一次拖拽目标。
 *
 * [dropBounds] 可能暂时保留已移除项目的旧坐标，因此只能遍历 [selectedProjects]；这条约束保证用户
 * 移除第一个项目并选择第二个项目后，鼠标释放不会再次返回旧项目。
 *
 * @param pointerInWindow 鼠标释放时的窗口坐标。
 * @param selectedProjects 当前最新选择的项目，顺序与右侧展示一致。
 * @param dropBounds 已完成布局的项目投放区窗口坐标。
 * @return 包含释放点的当前项目；没有有效命中时返回 `null`。
 */
internal fun resolveCurrentDropTarget(
    pointerInWindow: Offset,
    selectedProjects: List<RegisteredProject>,
    dropBounds: Map<String, Rect>,
): RegisteredProject? = selectedProjects.firstOrNull { project ->
    dropBounds[project.id]?.contains(pointerInWindow) == true
}

/**
 * 左侧中央制品列表的一次桌面多选结果。
 *
 * @property selectedIds 更新后的稳定制品 ID 集合；集合为空表示没有选择。
 * @property anchorId Shift 连续选择的锚点；锚点即使被 Ctrl 取消勾选也保留，符合桌面列表习惯。
 */
internal data class ArtifactMultiSelection(
    val selectedIds: Set<String>,
    val anchorId: String?,
)

/**
 * 按普通点击、Ctrl 切换、Shift 连续选择规则更新左侧中央制品选择。
 *
 * @param visibleArtifactIds 当前筛选结果的有序 ID；Shift 只选择用户此刻可见的连续范围。
 * @param selectedIds 筛选前后持续保留的已选 ID；搜索和类型切换不会隐式清空选择。
 * @param anchorId 上一次非 Shift 点击建立的锚点；不在当前可见列表时无法形成连续范围。
 * @param clickedId 本次点击的制品 ID，必须属于 [visibleArtifactIds]。
 * @param ctrlPressed 是否按住 Ctrl；单独使用时切换一项，与 Shift 同时使用时把连续范围追加到原选择。
 * @param shiftPressed 是否按住 Shift；有有效锚点时选择锚点到当前项的闭区间。
 * @return 新的选择和锚点。该函数无副作用，可由 Compose 事件和单元测试共同调用。
 */
internal fun updateArtifactMultiSelection(
    visibleArtifactIds: List<String>,
    selectedIds: Set<String>,
    anchorId: String?,
    clickedId: String,
    ctrlPressed: Boolean,
    shiftPressed: Boolean,
): ArtifactMultiSelection {
    require(clickedId in visibleArtifactIds) { "点击制品必须位于当前可见列表：$clickedId" }
    val anchorIndex = anchorId?.let(visibleArtifactIds::indexOf)?.takeIf { index -> index >= 0 }
    val clickedIndex = visibleArtifactIds.indexOf(clickedId)
    val rangeIds = if (shiftPressed && anchorIndex != null) {
        val range = if (anchorIndex <= clickedIndex) anchorIndex..clickedIndex else clickedIndex..anchorIndex
        range.mapTo(linkedSetOf()) { index -> visibleArtifactIds[index] }
    } else {
        null
    }
    val updatedIds = when {
        rangeIds != null && ctrlPressed -> selectedIds + rangeIds
        rangeIds != null -> rangeIds
        ctrlPressed && clickedId in selectedIds -> selectedIds - clickedId
        ctrlPressed -> selectedIds + clickedId
        else -> setOf(clickedId)
    }
    return ArtifactMultiSelection(
        selectedIds = updatedIds,
        // Shift 延续既有锚点；锚点失效时本次点击成为新锚点，防止跨筛选选择意外扩大范围。
        anchorId = if (rangeIds != null) anchorId else clickedId,
    )
}

/**
 * 解析一次拖拽实际携带的制品集合。
 *
 * 若起拖项已被选中，则携带所有已选 ACTIVE 制品并沿中央列表顺序返回；从未选中项起拖时只携带
 * 当前项，避免用户误把之前残留的选择拖入项目。函数只组装内存列表，不创建订阅或写项目文件。
 */
internal fun resolveArtifactDragPayload(
    draggedArtifact: SyncCenterArtifactItem,
    allArtifacts: List<SyncCenterArtifactItem>,
    selectedArtifactIds: Set<String>,
): List<SyncCenterArtifactItem> = if (draggedArtifact.id in selectedArtifactIds) {
    allArtifacts.filter { artifact -> artifact.id in selectedArtifactIds }
} else {
    listOf(draggedArtifact)
}

/**
 * 新同步中心的“拖拽编排”模式。
 *
 * 用户先通过“选择目标”二级框混合选择项目和用户级工具，确认结果回填到只读展示框；左侧中央
 * 制品支持复选框、Ctrl 切换和 Shift 连续选择。拖入项目后弹出目标工具确认，生成计划时才为缺失
 * 工具建立可撤销临时订阅；拖入用户级工具后直接形成一次性草稿，不创建订阅。两者都要等统一计划
 * 窗口二次确认后才会写入。
 *
 * @param onRefresh 用户主动刷新中央制品、项目、订阅及状态快照的回调；有效项目选择和编排草稿
 * 由上层在刷新完成后按稳定 ID 裁剪保留。
 * @param onClearAssignments 清空本轮项目/用户级编排草稿的回调；项目和当前用户目标选择也由上层
 * 在临时订阅撤销成功后统一清空，确保按钮语义覆盖“同步目标”中的全部落点。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DragOrchestrationMode(
    snapshot: SyncCenterV2Snapshot,
    selectedProjectIds: Set<String>,
    userTargetSelected: Boolean,
    assignments: List<DragAssignment>,
    userAssignments: List<UserDragAssignment>,
    focusedArtifactId: String?,
    isBusy: Boolean,
    onSelectedProjectIdsChange: (Set<String>) -> Unit,
    onUserTargetSelectedChange: (Boolean) -> Unit,
    onAssignmentsAdded: (List<DragAssignment>) -> Unit,
    onUserAssignmentsAdded: (List<UserDragAssignment>) -> Unit,
    onAssignmentRemoved: (projectId: String, artifactId: String) -> Unit,
    onAssignmentToolsChange: (projectId: String, artifactId: String, tools: Set<ToolType>) -> Unit,
    onUserAssignmentRemoved: (artifactId: String) -> Unit,
    onUserAssignmentToolsChange: (artifactId: String, tools: Set<ToolType>) -> Unit,
    onClearAssignments: () -> Unit,
    onRefresh: () -> Unit,
    onGeneratePlan: () -> Unit,
    onStatus: (String) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val centralListState = rememberLazyListState()
    var query by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf<ArtifactType?>(null) }
    var showTargetSelector by remember { mutableStateOf(false) }
    var selectedArtifactIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectionAnchorId by remember { mutableStateOf<String?>(null) }
    var draggedArtifacts by remember { mutableStateOf<List<SyncCenterArtifactItem>>(emptyList()) }
    var dragPointerInWindow by remember { mutableStateOf<Offset?>(null) }
    var mountRequest by remember { mutableStateOf<MountArtifactsRequest?>(null) }
    var userMountRequest by remember { mutableStateOf<UserMountArtifactsRequest?>(null) }
    val projectDropBounds = remember { mutableStateMapOf<String, Rect>() }
    var userDropBounds by remember { mutableStateOf<Rect?>(null) }
    val selectedProjects = snapshot.projects.filter { project -> project.id in selectedProjectIds }
    // finishDrag 可能由一个早于当前组合创建的手势协程调用。这里保存最新项目列表的稳定 State，
    // 即使回调函数对象没有随重组替换，也会在释放鼠标的瞬间读取当前选择，绝不读取首次进入页面时
    // 的空列表。该状态专门解决“界面已显示项目，但拖拽仍提示先选择项目”的闭包时序问题。
    val latestSelectedProjects by rememberUpdatedState(selectedProjects)
    val latestUserTargetSelected by rememberUpdatedState(userTargetSelected)
    val visibleArtifacts = snapshot.artifacts.filter { artifact ->
        (selectedType == null || artifact.type == selectedType) &&
            (query.isBlank() || artifact.name.contains(query.trim(), ignoreCase = true))
    }
    val visibleArtifactIds = visibleArtifacts.map(SyncCenterArtifactItem::id)

    // 中央刷新可能移除或停用制品。选择集合必须按最新 ACTIVE 列表裁剪，避免把已失效对象继续拖入；
    // 搜索和类型筛选不参与裁剪，因此用户切换筛选后仍能保留主动勾选的多项。
    LaunchedEffect(snapshot.artifacts.map(SyncCenterArtifactItem::id)) {
        val activeIds = snapshot.artifacts.mapTo(hashSetOf(), SyncCenterArtifactItem::id)
        selectedArtifactIds = selectedArtifactIds.intersect(activeIds)
        if (selectionAnchorId !in activeIds) selectionAnchorId = null
    }

    // 从制品库跳转时用中央制品名称预填搜索并限定正确类型，再滚动到唯一匹配项。名称来自刷新后的
    // ACTIVE 快照，不能使用制品库旧页面传来的显示文本，否则改名或重新激活后可能搜索不到目标。
    LaunchedEffect(focusedArtifactId, snapshot.artifacts) {
        val target = snapshot.artifacts.firstOrNull { artifact -> artifact.id == focusedArtifactId }
        if (target != null) {
            selectedType = target.type
            query = target.name
            val index = snapshot.artifacts
                .asSequence()
                .filter { artifact -> artifact.type == target.type }
                .filter { artifact -> artifact.name.contains(target.name, ignoreCase = true) }
                .indexOfFirst { artifact -> artifact.id == target.id }
            if (index >= 0) centralListState.animateScrollToItem(index)
        }
    }

    // 项目选择变化会让 LazyColumn 重新创建投放区。立即删除旧项目边界并终止未完成拖拽，避免手势结束
    // 时把旧矩形误认为当前项目；新项目边界会由 onGloballyPositioned 在布局完成后重新写入。
    LaunchedEffect(selectedProjectIds, userTargetSelected) {
        projectDropBounds.keys.toList()
            .filterNot(selectedProjectIds::contains)
            .forEach { projectId -> projectDropBounds.remove(projectId) }
        if (!userTargetSelected) userDropBounds = null
        draggedArtifacts = emptyList()
        dragPointerInWindow = null
    }

    /**
     * 为指定项目批量构造纯内存编排，并复用当前快照中的长期订阅 ID。
     *
     * “应用到所有”不能在弹窗确认时创建数据库订阅；缺失订阅仍由生成计划阶段统一创建并可撤销。
     * 这里仅把相同的制品与工具选择展开到每个明确选中的项目。
     */
    fun buildProjectAssignments(
        projects: List<RegisteredProject>,
        artifacts: List<SyncCenterArtifactItem>,
        tools: Set<ToolType>,
    ): List<DragAssignment> = projects.flatMap { project ->
        artifacts.map { artifact ->
            val existingByTool = snapshot.subscriptions
                .filter { view ->
                    view.subscription.projectId == project.id &&
                        view.subscription.artifactId == artifact.id &&
                        view.subscription.enabled &&
                        view.subscription.targetTool in tools
                }
                .associate { view -> view.subscription.targetTool to view.subscription.id }
            DragAssignment(
                projectId = project.id,
                artifact = artifact,
                targetTools = tools,
                subscriptionIdsByTool = existingByTool,
            )
        }
    }

    fun finishDrag() {
        val artifacts = draggedArtifacts
        val pointer = dragPointerInWindow
        // 不得直接使用组合阶段的 selectedProjects 局部值；旧 pointerInput 协程可能在项目选择之前
        // 已经创建。rememberUpdatedState 保证这里始终取得界面当前展示的项目。
        val currentSelectedProjects = latestSelectedProjects
        val currentUserTargetSelected = latestUserTargetSelected
        val targetProject = if (artifacts.isNotEmpty() && pointer != null) {
            resolveCurrentDropTarget(pointer, currentSelectedProjects, projectDropBounds)
        } else {
            null
        }
        val targetsCurrentUser = if (targetProject == null && artifacts.isNotEmpty() && pointer != null) {
            currentUserTargetSelected && userDropBounds?.contains(pointer) == true
        } else {
            false
        }
        draggedArtifacts = emptyList()
        dragPointerInWindow = null
        if (artifacts.isEmpty()) return
        if (targetProject == null && !targetsCurrentUser) {
            onError(
                if (currentSelectedProjects.isEmpty() && !currentUserTargetSelected) {
                    "请先点击“选择目标”，确认项目或用户级工具。"
                } else if (
                    currentSelectedProjects.none { project -> project.id in projectDropBounds } &&
                    (!currentUserTargetSelected || userDropBounds == null)
                ) {
                    "目标区域正在加载，请稍候片刻后重新拖入。"
                } else {
                    "未放入有效目标区域，请把制品拖到右侧虚线框内。"
                },
            )
        } else if (targetProject != null) {
            mountRequest = MountArtifactsRequest(
                project = targetProject,
                lockedArtifacts = artifacts,
                availableTargetCount = currentSelectedProjects.size + if (currentUserTargetSelected) 1 else 0,
            )
        } else {
            // 用户级工具在释放后明确选择，与项目拖入流程一致；这里仍只创建内存请求，不写用户目录。
            userMountRequest = UserMountArtifactsRequest(
                lockedArtifacts = artifacts,
                availableTargetCount = currentSelectedProjects.size + 1,
            )
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.weight(0.34f).fillMaxHeight(),
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                border = BorderStroke(1.dp, SyncCenterV2Border),
            ) {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("中央制品库", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        OutlinedButton(
                            enabled = !isBusy,
                            border = BorderStroke(1.dp, SyncCenterV2Purple),
                            onClick = onRefresh,
                        ) {
                            Text("刷新", color = SyncCenterV2Purple, fontSize = 10.sp)
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        // 左栏空间有限，搜索框使用 46dp 紧凑高度；改用框内提示避免浮动标签在
                        // 受限高度中与边框重叠。该尺寸只作用于拖拽编排中央制品搜索。
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                        placeholder = {
                            Text(
                                "搜索 Skill / MCP / Rule",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp,
                            )
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        (listOf<ArtifactType?>(null) + ArtifactType.entries).forEach { type ->
                            val selected = selectedType == type
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = if (selected) SyncCenterV2PurpleSoft else Color.White,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) SyncCenterV2Purple else SyncCenterV2Border,
                                ),
                                onClick = { selectedType = type },
                            ) {
                                Text(
                                    type?.displayName ?: "全部",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    color = if (selected) SyncCenterV2Purple else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 10.sp,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (selectedArtifactIds.isEmpty()) {
                                "可用复选框、Ctrl 或 Shift 多选"
                            } else {
                                "已选择 ${selectedArtifactIds.size} 个 · 拖动任一已选项可整组投放"
                            },
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 9.sp,
                        )
                        if (selectedArtifactIds.isNotEmpty()) {
                            OutlinedButton(
                                enabled = !isBusy,
                                border = BorderStroke(1.dp, SyncCenterV2Purple),
                                onClick = {
                                    selectedArtifactIds = emptySet()
                                    selectionAnchorId = null
                                },
                            ) {
                                Text("清除选择", color = SyncCenterV2Purple, fontSize = 9.sp)
                            }
                        }
                    }
                    if (visibleArtifacts.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("没有符合条件的中央制品。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(
                            state = centralListState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            items(visibleArtifacts, key = SyncCenterArtifactItem::id) { artifact ->
                                DraggableArtifactCard(
                                    artifact = artifact,
                                    focused = artifact.id == focusedArtifactId,
                                    selected = artifact.id in selectedArtifactIds,
                                    dragging = draggedArtifacts.any { dragged -> dragged.id == artifact.id },
                                    enabled = !isBusy,
                                    dragContextKey = selectedProjectIds to userTargetSelected,
                                    onClick = { ctrlPressed, shiftPressed ->
                                        val update = updateArtifactMultiSelection(
                                            visibleArtifactIds = visibleArtifactIds,
                                            selectedIds = selectedArtifactIds,
                                            anchorId = selectionAnchorId,
                                            clickedId = artifact.id,
                                            ctrlPressed = ctrlPressed,
                                            shiftPressed = shiftPressed,
                                        )
                                        selectedArtifactIds = update.selectedIds
                                        selectionAnchorId = update.anchorId
                                        onStatus(
                                            if (update.selectedIds.size > 1) {
                                                "已选择 ${update.selectedIds.size} 个中央制品；拖动任一已选项可整组加入项目编排。"
                                            } else if (selectedProjects.isEmpty() && userTargetSelected) {
                                                "按住 ${artifact.name} 并拖入右侧用户级目标；确认计划前不会写入用户配置。"
                                            } else {
                                                dragArtifactGuidance(artifact, selectedProjects, snapshot)
                                            },
                                        )
                                    },
                                    onCheckedChange = { checked ->
                                        val update = updateArtifactMultiSelection(
                                            visibleArtifactIds = visibleArtifactIds,
                                            selectedIds = selectedArtifactIds,
                                            anchorId = selectionAnchorId,
                                            clickedId = artifact.id,
                                            // 复选框始终只切换当前项，不清空其它选择。
                                            ctrlPressed = true,
                                            shiftPressed = false,
                                        )
                                        selectedArtifactIds = if (checked) {
                                            update.selectedIds + artifact.id
                                        } else {
                                            update.selectedIds - artifact.id
                                        }
                                        selectionAnchorId = artifact.id
                                    },
                                    onDragStart = { pointer ->
                                        val payload = resolveArtifactDragPayload(
                                            draggedArtifact = artifact,
                                            allArtifacts = snapshot.artifacts,
                                            selectedArtifactIds = selectedArtifactIds,
                                        )
                                        // 从未选中卡片起拖表示用户改为拖这一项；已选卡片则保留整组选择。
                                        if (artifact.id !in selectedArtifactIds) {
                                            selectedArtifactIds = setOf(artifact.id)
                                            selectionAnchorId = artifact.id
                                        }
                                        draggedArtifacts = payload
                                        dragPointerInWindow = pointer
                                    },
                                    onDragMove = { pointer ->
                                        dragPointerInWindow = pointer
                                    },
                                    onDragEnd = ::finishDrag,
                                    onDragCancel = {
                                        draggedArtifacts = emptyList()
                                        dragPointerInWindow = null
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier.weight(0.66f).fillMaxHeight(),
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                border = BorderStroke(1.dp, SyncCenterV2Border),
            ) {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("同步目标", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                            shape = RoundedCornerShape(8.dp),
                            color = SyncCenterV2PanelBackground,
                            border = BorderStroke(1.dp, SyncCenterV2Border),
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(
                                    "已选择目标",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 9.sp,
                                )
                                if (selectedProjects.isEmpty() && !userTargetSelected) {
                                    Text("尚未选择目标", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                } else {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (userTargetSelected) {
                                            UserTargetSelectionChip(
                                                onRemove = {
                                                    onUserTargetSelectedChange(false)
                                                },
                                            )
                                        }
                                        selectedProjects.take(4).forEach { project ->
                                            ProjectSelectionChip(
                                                project = project,
                                                onRemove = {
                                                    onSelectedProjectIdsChange(selectedProjectIds - project.id)
                                                },
                                            )
                                        }
                                        if (selectedProjects.size > 4) {
                                            Text(
                                                "另有 ${selectedProjects.size - 4} 个",
                                                modifier = Modifier.padding(top = 5.dp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 9.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Button(
                            enabled = !isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                            onClick = { showTargetSelector = true },
                        ) {
                            Text("选择目标")
                        }
                    }

                    if (selectedProjects.isEmpty() && !userTargetSelected) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(
                                SyncCenterV2PanelBackground,
                                RoundedCornerShape(10.dp),
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "点击“选择目标”添加项目或当前用户，然后拖入中央制品。",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            if (userTargetSelected) {
                                item(key = "current-user") {
                                UserDropZone(
                                    assignments = userAssignments,
                                    dragActive = draggedArtifacts.isNotEmpty(),
                                    onBoundsChanged = { bounds -> userDropBounds = bounds },
                                    onRemoveTarget = {
                                        onUserTargetSelectedChange(false)
                                    },
                                    onRemoveAssignment = { artifactId ->
                                        onUserAssignmentRemoved(artifactId)
                                    },
                                    onEditTools = { artifact, tools ->
                                        userMountRequest = UserMountArtifactsRequest(
                                            lockedArtifacts = listOf(artifact),
                                            initialTools = tools,
                                        )
                                    },
                                )
                                }
                            }
                            items(selectedProjects, key = RegisteredProject::id) { project ->
                                ProjectDropZone(
                                    project = project,
                                    assignments = assignments.filter { assignment -> assignment.projectId == project.id },
                                    dragActive = draggedArtifacts.isNotEmpty(),
                                    onBoundsChanged = { bounds -> projectDropBounds[project.id] = bounds },
                                    onRemoveProject = {
                                        // 与顶部“已选择项目”标签共用同一状态入口。父级会统一撤销该项目
                                        // 本轮新增的临时订阅，同时保留拖拽前已有订阅和全部项目文件。
                                        onSelectedProjectIdsChange(selectedProjectIds - project.id)
                                    },
                                    onEditTools = { assignment ->
                                        mountRequest = MountArtifactsRequest(
                                            project = project,
                                            lockedArtifacts = listOf(assignment.artifact),
                                            initialTools = assignment.targetTools,
                                        )
                                    },
                                    onRemoveAssignment = { artifactId ->
                                        onAssignmentRemoved(project.id, artifactId)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(9.dp),
            color = SyncCenterV2PurpleSoft,
            border = BorderStroke(1.dp, SyncCenterV2Purple.copy(alpha = 0.25f)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val artifactCount = (assignments.map { assignment -> assignment.artifact.id } +
                    userAssignments.map { assignment -> assignment.artifact.id }).distinct().size
                // 生成计划前新工具尚无订阅 ID，因此同步项必须按“项目 × 制品 × 目标工具”草稿计数，
                // 不能沿用订阅 ID 数量，否则用户刚拖入时会错误显示为 0 个同步项。
                val syncItemCount = assignments.sumOf { assignment -> assignment.targetTools.size } +
                    userAssignments.size
                Text(
                    "已选择 ${selectedProjects.size} 个项目、${if (userTargetSelected) 1 else 0} 个用户目标 · " +
                        "$artifactCount 个制品 · $syncItemCount 个同步项",
                    modifier = Modifier.weight(1f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedButton(
                    // 即使尚未拖入制品，只要同步目标中还有项目或当前用户，“清空编排”也必须可用。
                    enabled = !isBusy && (
                        selectedProjects.isNotEmpty() || userTargetSelected ||
                            assignments.isNotEmpty() || userAssignments.isNotEmpty()
                    ),
                    border = BorderStroke(1.dp, SyncCenterV2Purple),
                    onClick = onClearAssignments,
                ) {
                    Text("清空编排", color = SyncCenterV2Purple, fontSize = 10.sp)
                }
                Button(
                    enabled = !isBusy && (assignments.isNotEmpty() || userAssignments.isNotEmpty()),
                    colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                    onClick = onGeneratePlan,
                ) {
                    Text("生成同步计划", fontSize = 10.sp)
                }
            }
        }
    }

    if (showTargetSelector) {
        TargetSelectionDialog(
            projects = snapshot.projects,
            initialSelectedIds = selectedProjectIds,
            initialUserTargetSelected = userTargetSelected,
            onConfirm = { selected, includeCurrentUser ->
                onSelectedProjectIdsChange(selected)
                onUserTargetSelectedChange(includeCurrentUser)
                showTargetSelector = false
            },
            onDismiss = { showTargetSelector = false },
        )
    }

    mountRequest?.let { request ->
        MountArtifactsDialog(
            request = request,
            artifacts = snapshot.artifacts,
            isBusy = isBusy,
            onDismiss = { if (!isBusy) mountRequest = null },
            onConfirm = { artifacts, tools, applyToAllTargets ->
                val lockedIds = request.lockedArtifacts.mapTo(linkedSetOf(), SyncCenterArtifactItem::id)
                val selectedIds = artifacts.mapTo(linkedSetOf(), SyncCenterArtifactItem::id)
                if (artifacts.isEmpty() || selectedIds != lockedIds || tools.isEmpty()) {
                    onError("请选择至少一个目标工具后加入编排。")
                } else if (request.isToolEditing) {
                    val artifact = request.lockedArtifacts.single()
                    onAssignmentToolsChange(request.project.id, artifact.id, tools)
                } else {
                    val targetScope = resolveDragTargetScope(
                        primaryProjectId = request.project.id,
                        selectedProjects = selectedProjects,
                        userTargetSelected = userTargetSelected,
                        applyToAllTargets = applyToAllTargets,
                    )
                    val newAssignments = buildProjectAssignments(targetScope.projects, artifacts, tools)
                    // 整批交给父级一次性合并，避免同一帧连续写 Compose 状态时遗漏前面的制品。
                    onAssignmentsAdded(newAssignments)
                    if (targetScope.includeCurrentUser) {
                        onUserAssignmentsAdded(
                            artifacts.flatMap { artifact ->
                                tools.map { tool -> UserDragAssignment(artifact = artifact, targetTool = tool) }
                            },
                        )
                    }
                    val appliedTargetCount = targetScope.projects.size + if (targetScope.includeCurrentUser) 1 else 0
                    onStatus(
                        "${artifacts.size} 个中央制品已加入 $appliedTargetCount 个目标的编排草稿；" +
                            "可点击制品卡片继续调整目标工具，生成计划前不会创建新订阅。",
                    )
                }
                mountRequest = null
            },
        )
    }

    userMountRequest?.let { request ->
        UserMountArtifactsDialog(
            request = request,
            isBusy = isBusy,
            onDismiss = { if (!isBusy) userMountRequest = null },
            onConfirm = { artifacts, tools, applyToAllTargets ->
                if (request.isToolEditing) {
                    onUserAssignmentToolsChange(request.lockedArtifacts.single().id, tools)
                } else {
                    val targetScope = resolveDragTargetScope(
                        primaryProjectId = null,
                        selectedProjects = selectedProjects,
                        userTargetSelected = userTargetSelected,
                        applyToAllTargets = applyToAllTargets,
                    )
                    onUserAssignmentsAdded(
                        artifacts.flatMap { artifact ->
                            tools.map { tool -> UserDragAssignment(artifact = artifact, targetTool = tool) }
                        },
                    )
                    if (targetScope.projects.isNotEmpty()) {
                        onAssignmentsAdded(buildProjectAssignments(targetScope.projects, artifacts, tools))
                    }
                    val appliedTargetCount = targetScope.projects.size + 1
                    onStatus(
                        "已将 ${artifacts.size} 个中央制品加入 $appliedTargetCount 个目标，" +
                            "每个目标选择 ${tools.size} 个工具。",
                    )
                }
                userMountRequest = null
            },
        )
    }
}

/**
 * 左侧可真实拖动的中央制品卡。
 *
 * [dragContextKey] 表示会改变投放语义的外部上下文，当前同时包含项目 ID 和用户级工具。目标选择变化时必须
 * 重启 `pointerInput` 手势协程；同时所有回调都通过 [rememberUpdatedState] 在事件发生时读取最新值，
 * 避免协程持有首次组合时“尚未选择项目”的旧闭包。
 *
 * @param artifact 当前中央制品；ID 同时作为卡片和手势识别的稳定键。
 * @param focused 是否由制品库跳转定位并高亮。
 * @param selected 是否属于当前多选集合；选中项通过复选框和边框同时反馈。
 * @param dragging 当前制品是否正在拖动。
 * @param enabled 是否允许响应点击和拖动；同步任务执行期间为 `false`。
 * @param dragContextKey 当前项目与用户级目标的稳定组合键；变化时取消旧手势并按最新目标重新监听。
 * @param onClick 卡片点击回调，依次传入 Ctrl、Shift 状态；调用方据此更新桌面多选。
 * @param onCheckedChange 复选框切换回调；只改变当前项，不清空其它选择。
 * @param onDragStart 拖动开始回调，参数为鼠标在窗口中的绝对坐标。
 * @param onDragMove 拖动位置回调，参数为本次指针事件换算后的绝对窗口坐标。不能让调用方累加
 * `dragAmount`，因为桌面系统可能合并高速移动事件，累计结果会落后于鼠标实际释放位置。
 * @param onDragEnd 正常释放回调；由调用方按最新项目区域解析投放目标。
 * @param onDragCancel 手势取消回调；必须清理未完成的拖拽状态。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DraggableArtifactCard(
    artifact: SyncCenterArtifactItem,
    focused: Boolean,
    selected: Boolean,
    dragging: Boolean,
    enabled: Boolean,
    dragContextKey: Any,
    onClick: (ctrlPressed: Boolean, shiftPressed: Boolean) -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    onDragStart: (Offset) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    var coordinates by remember(artifact.id) { mutableStateOf<LayoutCoordinates?>(null) }
    var clickCtrlPressed by remember(artifact.id) { mutableStateOf(false) }
    var clickShiftPressed by remember(artifact.id) { mutableStateOf(false) }
    // pointerInput 协程的生命周期可能跨越多次重组。通过 rememberUpdatedState 在手势结束时读取最新
    // 回调，避免项目选择已变化但仍调用第一次组合时捕获的 finishDrag。
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragMove by rememberUpdatedState(onDragMove)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)
    val latestOnDragCancel by rememberUpdatedState(onDragCancel)
    Surface(
        modifier = Modifier.fillMaxWidth()
            .onGloballyPositioned { layoutCoordinates -> coordinates = layoutCoordinates }
            .onPointerEvent(PointerEventType.Press) { event ->
                // Surface.onClick 不暴露键盘修饰键；在同一次按压阶段记录桌面键盘状态，随后由点击
                // 回调消费。拖拽手势不会触发 onClick，因此不会在起拖时重复改变选择。
                clickCtrlPressed = event.keyboardModifiers.isCtrlPressed
                clickShiftPressed = event.keyboardModifiers.isShiftPressed
            }
            .pointerInput(artifact.id, enabled, dragContextKey) {
                if (enabled) {
                    detectDragGestures(
                        onDragStart = { localOffset ->
                            coordinates?.localToWindow(localOffset)?.let { pointerInWindow ->
                                latestOnDragStart(pointerInWindow)
                            }
                        },
                        onDrag = { change, _ ->
                            // 直接把当前指针位置转换为窗口坐标，避免依赖可能被桌面事件合并的增量。
                            // change.position 即使超出原卡片边界也仍以该卡片为局部坐标系，可安全转换。
                            coordinates?.localToWindow(change.position)?.let { pointerInWindow ->
                                latestOnDragMove(pointerInWindow)
                            }
                            change.consume()
                        },
                        // 这里必须保留一层 lambda，不能直接传 latestOnDragEnd。直接传值会在手势协程
                        // 启动时把首次组合的回调固化下来，之后即使选择了项目仍会误报“请先选择项目”。
                        onDragEnd = { latestOnDragEnd() },
                        onDragCancel = { latestOnDragCancel() },
                    )
                }
            },
        shape = RoundedCornerShape(9.dp),
        color = if (focused || selected || dragging) SyncCenterV2PurpleSoft else SyncCenterV2PanelBackground,
        border = BorderStroke(
            if (focused || selected || dragging) 2.dp else 1.dp,
            if (focused || selected || dragging) SyncCenterV2Purple else SyncCenterV2Border,
        ),
        onClick = { onClick(clickCtrlPressed, clickShiftPressed) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("⠿", color = SyncCenterV2Purple, fontSize = 16.sp)
            Checkbox(
                checked = selected,
                enabled = enabled,
                colors = CheckboxDefaults.colors(
                    checkedColor = SyncCenterV2Purple,
                    uncheckedColor = SyncCenterV2Purple,
                ),
                onCheckedChange = onCheckedChange,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    artifact.name,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${artifact.type.displayName} · r${artifact.catalogRevision ?: "-"}",
                    fontSize = 9.sp,
                    color = artifactTypeColor(artifact.type),
                )
                artifact.warning?.let { warning ->
                    Text(
                        warning,
                        fontSize = 8.sp,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 目标项目虚线落点；边界使用窗口坐标供拖拽结束时命中测试。
 *
 * 每种制品的标签区域使用 [FlowRow] 自动换行。标签数量增加时项目卡片向下自然增长，再由外层
 * `LazyColumn` 提供页面滚动；不得用固定高度或单行裁剪隐藏已加入编排的制品。
 * 卡片右上角的 `×` 与顶部项目标签使用相同移除语义，让用户无需滚回项目选择区即可删除当前项目。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectDropZone(
    project: RegisteredProject,
    assignments: List<DragAssignment>,
    dragActive: Boolean,
    onBoundsChanged: (Rect) -> Unit,
    onRemoveProject: () -> Unit,
    onEditTools: (DragAssignment) -> Unit,
    onRemoveAssignment: (String) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth()
            .onGloballyPositioned { coordinates -> onBoundsChanged(coordinates.boundsInWindow()) },
        shape = RoundedCornerShape(10.dp),
        color = if (dragActive) SyncCenterV2PurpleSoft.copy(alpha = 0.55f) else Color.White,
        border = BorderStroke(
            if (dragActive) 2.dp else 1.dp,
            SyncCenterV2Purple.copy(alpha = if (dragActive) 0.75f else 0.45f),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    project.name,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                )
                Text(
                    if (dragActive) "释放鼠标加入此项目编排" else "拖入制品到此项目",
                    color = SyncCenterV2Purple,
                    fontSize = 9.sp,
                )
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = SyncCenterV2PurpleSoft,
                        border = BorderStroke(1.dp, SyncCenterV2Purple.copy(alpha = 0.35f)),
                        onClick = onRemoveProject,
                    ) {
                        Text(
                            "×",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            color = SyncCenterV2Purple,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            ArtifactType.entries.forEach { type ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        type.displayName,
                        modifier = Modifier.width(48.dp).padding(top = 4.dp),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    )
                    val typeAssignments = assignments.filter { assignment -> assignment.artifact.type == type }
                    if (typeAssignments.isEmpty()) {
                        Text(
                            "尚未选择",
                            modifier = Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 9.sp,
                        )
                    } else {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            typeAssignments.forEach { assignment ->
                                AssignmentChip(
                                    assignment = assignment,
                                    onEditTools = { onEditTools(assignment) },
                                    onRemove = { onRemoveAssignment(assignment.artifact.id) },
                                )
                            }
                        }
                    }
                }
            }
            Text(
                "＋ 继续拖入中央制品",
                modifier = Modifier.align(Alignment.End),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
            )
        }
    }
}

/**
 * 拖拽区中的制品标签。
 *
 * 点击卡片主体打开二级工具选择框，在其中新增或移除 Codex、Cursor、Claude；卡片本身只摘要当前
 * 工具集合，不堆叠独立工具按钮。“×”仍用于移除整条编排，并与卡片主体点击保持独立操作语义。
 *
 * Material 可点击组件默认至少占用 48dp 高度，这会让 [FlowRow] 的换行间距远大于标签视觉高度。
 * 此处只在项目卡片标签内部关闭额外最小尺寸，并通过更大的文字和内边距保留清晰、稳定的点击区域。
 */
@Composable
private fun AssignmentChip(
    assignment: DragAssignment,
    onEditTools: () -> Unit,
    onRemove: () -> Unit,
) {
    val statusSuffix = when {
        assignment.pendingTools.isNotEmpty() -> "草稿"
        assignment.provisionalTools.isNotEmpty() -> "待同步确认"
        else -> null
    }
    ArtifactToolAssignmentChip(
        artifact = assignment.artifact,
        targetTools = assignment.targetTools,
        statusSuffix = statusSuffix,
        onEditTools = onEditTools,
        onRemove = onRemove,
    )
}

/**
 * 项目级和用户级落点共用的制品工具标签。
 *
 * 两种作用域只允许在业务状态后缀上存在差异：项目草稿可能提示临时订阅状态，用户级没有订阅。
 * 制品名称、工具摘要、类型色、边框、点击编辑和整项移除交互必须保持一致。
 */
@Composable
private fun ArtifactToolAssignmentChip(
    artifact: SyncCenterArtifactItem,
    targetTools: Set<ToolType>,
    statusSuffix: String?,
    onEditTools: () -> Unit,
    onRemove: () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Surface(
            shape = RoundedCornerShape(7.dp),
            color = artifactTypeColor(artifact.type).copy(alpha = 0.10f),
            border = BorderStroke(1.dp, artifactTypeColor(artifact.type).copy(alpha = 0.28f)),
            onClick = onEditTools,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        append(artifact.name)
                        append(" · ")
                        append(
                            targetTools.sortedBy(ToolType::ordinal)
                                .joinToString("/") { tool -> tool.displayName },
                        )
                        statusSuffix?.let { suffix -> append(" · $suffix") }
                    },
                    modifier = Modifier.padding(start = 10.dp, top = 5.dp, bottom = 5.dp),
                    color = artifactTypeColor(artifact.type),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    color = Color.Transparent,
                    onClick = onRemove,
                ) {
                    Text(
                        "×",
                        modifier = Modifier.padding(start = 5.dp, end = 9.dp, top = 5.dp, bottom = 5.dp),
                        color = artifactTypeColor(artifact.type),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/**
 * 当前用户统一落点。
 *
 * 与项目落点保持相同的卡片交互，但不把 Codex、Cursor、Claude 拆成三张用户卡。用户释放制品后
 * 再选择工具，也不会创建项目订阅。Rule 可以进入草稿，后续统一计划会明确展示协议支持状态。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserDropZone(
    assignments: List<UserDragAssignment>,
    dragActive: Boolean,
    onBoundsChanged: (Rect) -> Unit,
    onRemoveTarget: () -> Unit,
    onRemoveAssignment: (String) -> Unit,
    onEditTools: (SyncCenterArtifactItem, Set<ToolType>) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth()
            .onGloballyPositioned { coordinates -> onBoundsChanged(coordinates.boundsInWindow()) },
        shape = RoundedCornerShape(10.dp),
        color = if (dragActive) SyncCenterV2PurpleSoft.copy(alpha = 0.55f) else Color.White,
        border = BorderStroke(
            if (dragActive) 2.dp else 1.dp,
            SyncCenterV2Purple.copy(alpha = if (dragActive) 0.75f else 0.45f),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "当前用户",
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                )
                Text(
                    if (dragActive) "释放鼠标加入当前用户编排" else "拖入制品到当前用户",
                    color = SyncCenterV2Purple,
                    fontSize = 9.sp,
                )
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = SyncCenterV2PurpleSoft,
                        border = BorderStroke(1.dp, SyncCenterV2Purple.copy(alpha = 0.35f)),
                        onClick = onRemoveTarget,
                    ) {
                        Text(
                            "×",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            color = SyncCenterV2Purple,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            ArtifactType.entries.forEach { type ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        type.displayName,
                        modifier = Modifier.width(48.dp).padding(top = 4.dp),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    )
                    val groupedAssignments = assignments
                        .filter { assignment -> assignment.artifact.type == type }
                        .groupBy { assignment -> assignment.artifact.id }
                        .values
                        .sortedBy { grouped -> grouped.first().artifact.name.lowercase() }
                    if (groupedAssignments.isEmpty()) {
                        Text(
                            "尚未选择",
                            modifier = Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 9.sp,
                        )
                    } else {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            groupedAssignments.forEach { grouped ->
                                val artifact = grouped.first().artifact
                                val tools = grouped.mapTo(linkedSetOf()) { assignment -> assignment.targetTool }
                                ArtifactToolAssignmentChip(
                                    artifact = artifact,
                                    targetTools = tools,
                                    statusSuffix = null,
                                    onEditTools = { onEditTools(artifact, tools) },
                                    onRemove = { onRemoveAssignment(artifact.id) },
                                )
                            }
                        }
                    }
                }
            }
            Text(
                "＋ 继续拖入中央制品",
                modifier = Modifier.align(Alignment.End),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
            )
        }
    }
}

/** 顶部只读展示框中的统一用户级目标标签；工具范围由各制品拖入后的二级框决定。 */
@Composable
private fun UserTargetSelectionChip(onRemove: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = SyncCenterV2PurpleSoft,
        onClick = onRemove,
    ) {
        Text(
            "当前用户 ×",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            color = SyncCenterV2Purple,
            fontSize = 9.sp,
        )
    }
}

/** 顶部只读展示框中的项目标签；点击 `×` 从展示和本次编排中移除项目。 */
@Composable
private fun ProjectSelectionChip(project: RegisteredProject, onRemove: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = SyncCenterV2PurpleSoft,
        onClick = onRemove,
    ) {
        Text(
            "${project.name} ×",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            color = SyncCenterV2Purple,
            fontSize = 9.sp,
        )
    }
}

/**
 * “选择目标”二级框：当前用户与项目并列为两类目标，避免把三种工具伪装成三个用户环境。
 *
 * 用户级工具不在这里提前选择；制品拖入统一用户落点后再按制品选择工具。当前弹窗只返回是否
 * 包含当前用户，真实同步工具始终来自 [UserDragAssignment]。
 */
@Composable
private fun TargetSelectionDialog(
    projects: List<RegisteredProject>,
    initialSelectedIds: Set<String>,
    initialUserTargetSelected: Boolean,
    onConfirm: (Set<String>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedIds by remember(initialSelectedIds) { mutableStateOf(initialSelectedIds) }
    var currentUserSelected by remember(initialUserTargetSelected) {
        mutableStateOf(initialUserTargetSelected)
    }
    val visibleProjects = projects.filter { project ->
        query.isBlank() ||
            project.name.contains(query.trim(), ignoreCase = true) ||
            project.rootPath.toString().contains(query.trim(), ignoreCase = true) ||
            project.workspacePath.toString().contains(query.trim(), ignoreCase = true)
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 720.dp, max = 820.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 18.dp,
        ) {
            Column {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(SyncCenterV2PurpleSoft.copy(alpha = 0.55f))
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("选择同步目标", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "选择接收中央制品的位置。目标工具会在拖入 Skill、MCP 或 Rule 后单独确认。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("查询项目目标（名称或路径）", fontSize = 10.sp) },
                    )
                    /*
                     * 用户级和项目级都属于同步目标，放入同一个外框后再按作用域分区。查询仅过滤
                     * 项目列表，当前用户始终可见，避免搜索关键字意外隐藏固定的用户级入口。
                     */
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, SyncCenterV2Border),
                    ) {
                        Column {
                            Text(
                                "用户级",
                                modifier = Modifier.padding(start = 14.dp, top = 11.dp, bottom = 5.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(8.dp),
                                color = if (currentUserSelected) SyncCenterV2PurpleSoft else Color.Transparent,
                                onClick = { currentUserSelected = !currentUserSelected },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Checkbox(
                                        checked = currentUserSelected,
                                        colors = CheckboxDefaults.colors(checkedColor = SyncCenterV2Purple),
                                        onCheckedChange = null,
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("当前用户", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "拖入制品后再选择目标工具",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 9.sp,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        ToolType.entries.forEach { tool ->
                                            Text(
                                                tool.displayName,
                                                modifier = Modifier.background(Color.White, RoundedCornerShape(5.dp))
                                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                                                color = SyncCenterV2Purple,
                                                fontSize = 9.sp,
                                            )
                                        }
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                                    .height(1.dp).background(SyncCenterV2Border),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "项目级",
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text("已选 ${selectedIds.size}", color = SyncCenterV2Purple, fontSize = 9.sp)
                            }
                            if (visibleProjects.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(120.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (projects.isEmpty()) "暂无可选项目" else "没有符合查询条件的项目",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 10.sp,
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 250.dp, max = 370.dp)
                                        .padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(visibleProjects, key = RegisteredProject::id) { project ->
                                        val checked = project.id in selectedIds
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (checked) SyncCenterV2PurpleSoft else Color.Transparent,
                                            onClick = {
                                                selectedIds = if (checked) selectedIds - project.id else selectedIds + project.id
                                            },
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth()
                                                    .padding(horizontal = 6.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    colors = CheckboxDefaults.colors(
                                                        checkedColor = SyncCenterV2Purple,
                                                        uncheckedColor = SyncCenterV2Purple,
                                                    ),
                                                    onCheckedChange = null,
                                                )
                                                Column(Modifier.weight(1f)) {
                                                    Text(project.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                    Text(
                                                        project.rootPath.toString(),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        fontSize = 8.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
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
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(SyncCenterV2PanelBackground)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "${if (currentUserSelected) "当前用户 + " else ""}${selectedIds.size} 个项目",
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                    OutlinedButton(onClick = onDismiss) { Text("取消") }
                    Button(
                        enabled = selectedIds.isNotEmpty() || currentUserSelected,
                        colors = ButtonDefaults.buttonColors(containerColor = SyncCenterV2Purple),
                        onClick = { onConfirm(selectedIds, currentUserSelected) },
                    ) {
                        Text("应用选择")
                    }
                }
            }
        }
    }
}

/** Skill/MCP/Rule 标签颜色只表达类型，不参与版本或风险判断。 */
private fun artifactTypeColor(type: ArtifactType): Color = when (type) {
    ArtifactType.SKILL -> Color(0xFF6750A4)
    ArtifactType.MCP -> Color(0xFF15803D)
    ArtifactType.RULE -> Color(0xFFB45309)
}
