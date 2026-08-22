package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.CentralArtifactService
import com.ttxp.aisync.application.CentralUserConfigurationSyncService
import com.ttxp.aisync.application.CentralUserRuleSyncState
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.RuleSyncExecutionService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.RuleDeploymentRemovalApproval
import com.ttxp.aisync.application.RuleProjectAgentsEditDraft
import com.ttxp.aisync.application.RuleProjectAgentsEditSnapshot
import com.ttxp.aisync.application.RuleProjectAgentsEditorService
import com.ttxp.aisync.application.RuleTargetPathPolicy
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactRemovalImpact
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.CursorRuleApplicationMode
import com.ttxp.aisync.domain.DiscoveredRuleGroup
import com.ttxp.aisync.domain.DiscoveredRuleLibraryState
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.ManagedClaudeSettings
import com.ttxp.aisync.domain.ManagedRuleLibraryItem
import com.ttxp.aisync.domain.RevisionStatus
import com.ttxp.aisync.domain.RuleCentralComparison
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import com.ttxp.aisync.domain.RuleOccurrence
import com.ttxp.aisync.domain.RuleSourceFilePreview
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import com.ttxp.aisync.ui.components.CollapseRightDetailButton
import com.ttxp.aisync.ui.components.AppContextMenuArea
import com.ttxp.aisync.ui.components.AppContextMenuItem
import com.ttxp.aisync.ui.components.AppContextMenuTone
import com.ttxp.aisync.ui.components.DEFAULT_RIGHT_DETAIL_FRACTION
import com.ttxp.aisync.ui.components.ResizableHorizontalTable
import com.ttxp.aisync.ui.sync.ruleRemovalBlockingMessage
import com.ttxp.aisync.ui.sync.canEditAgentsForRuleRemoval
import com.ttxp.aisync.ui.sync.RuleProjectAgentsEditorDialog
import com.ttxp.aisync.ui.components.ResizableRightDetailLayout
import com.ttxp.aisync.ui.components.ResizableTableHeaderCell
import com.ttxp.aisync.ui.components.rememberResizableTableColumnState
import com.ttxp.aisync.ui.components.NativeFileChooser
import com.ttxp.aisync.ui.theme.AppTextSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.Locale
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

private val RulePanelBorder = Color(0xFFE2E8F0)
/** Rule 左侧单行输入区的受控高度；标签外置后，38dp 可完整展示正文且不会继承 Material 默认留白。 */
private val RuleCompactSingleInputHeight = 38.dp
/** Rule 左侧多行输入区的受控高度；56dp 可展示两行正文，避免协议参数形成突兀的大文本框。 */
private val RuleCompactMultilineInputHeight = 56.dp
/** Codex 预览上方 AGENTS 引用片段只占剩余高度的 35%，为下方长 Guidance 正文让出主要空间。 */
private const val RuleCodexAgentsPreviewWeight = 0.35f
/** Codex 预览下方 Guidance 正文占剩余高度的 65%，便于连续阅读和核对较长规则内容。 */
private const val RuleCodexGuidancePreviewWeight = 0.65f
// Rule 制品库与 Skill、MCP 制品库统一使用纯白面板。这里显式指定颜色，避免未传 `color` 的
// Material3 Surface 继承主题中带紫色调的默认 surface，导致同一页面的不同制品类型观感不一致。
private val RulePanelBackground = Color.White
/** Rule 列表选中背景统一读取当前主题容器色。 */
private val RuleSelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
private val RuleSuccess = Color(0xFF166534)
private val RuleWarning = Color(0xFFB45309)
/** Rule 主表行左右内边距，作为不可拖动宽度参与横向溢出计算。 */
private val RuleTableHorizontalPadding = 12.dp

/** Rule 制品库管理动作；两者都必须先读取实时影响并二次确认。 */
private enum class RuleManagementAction {
    DEACTIVATE,
    REMOVE,
}

/** Rule 编辑器右侧工作区模式；预览只读取当前内存草稿，不触发保存或项目写入。 */
private enum class RuleEditorWorkspaceMode(val displayName: String) {
    EDIT("编辑"),
    PREVIEW("预览"),
}

/**
 * Rule 详情“项目”页签中的一个真实物理来源。
 *
 * @property occurrence 最新项目扫描缓存解析出的来源引用；查看、对比和打开动作仍须由服务层复核。
 * @property state 该来源内容相对关联中央 Rule 的关系，不代表订阅或已经部署。
 */
internal data class RuleProjectReference(
    val occurrence: RuleOccurrence,
    val state: DiscoveredRuleLibraryState,
)

/**
 * 新版 Rule 中央管理纵向切片。
 *
 * 页面只展示中央逻辑制品，不平铺各项目中的相同副本；项目数量来自最近项目扫描缓存。所有文件和数据库
 * 操作都切换到 IO 调度器，文件选择器只负责返回用户明确选择的路径。同步按钮仍只导航到同步中心，
 * 不在本页面修改项目文件。
 *
 * @param centralUserSyncService 中央到用户级的只读规划服务；主表通过它检查三端 Rule 正文、加载入口
 * 和所有权清单，刷新期间不会创建审计或写入用户文件。
 * @param userConfigurationCount 当前用户环境中保持物理路径隔离的 Rule 数量，仅用于入口提示。
 * @param onUserConfigurationsRequested 打开用户级 Rule 发现窗口；由制品库根页面提供运行期快照。
 * @param isActive Rule 页签当前是否可见。隐藏页签只标记快照失效，重新显示后再读取数据库，避免
 * 在保留页面不可见时执行无意义 IO，也避免切回后展示刷新前的项目发现关系。
 * @param projectScanCacheRevision 项目扫描缓存的应用级失效版本。项目页刷新、同步后重扫或启动统一
 * 刷新成功提交缓存后都会推进该值；Rule 页据此重新查询中央列表及项目发现分组。
 * @param navigationRequest 项目详情发来的 Rule 定位请求；首次数据加载后打开项目发现弹窗并预填名称。
 * @param onNavigationRequestConsumed 弹窗打开后回传请求序号，避免保留页面重复触发。
 */
@Composable
fun ManagedRuleLibraryContent(
    service: CentralArtifactService,
    centralUserSyncService: CentralUserConfigurationSyncService,
    syncPlanningService: RuleSyncPlanningService,
    syncExecutionService: RuleSyncExecutionService,
    projectWorkspaceService: ProjectWorkspaceService,
    onProjectScanCacheChanged: () -> Unit,
    userConfigurationCount: Int,
    onUserConfigurationsRequested: () -> Unit,
    onRefreshUserEnvironmentRequested: suspend () -> Unit,
    userEnvironmentSnapshot: UserEnvironmentScanResult?,
    isActive: Boolean,
    projectScanCacheRevision: Long,
    navigationRequest: ArtifactLibraryNavigationRequest?,
    onNavigationRequestConsumed: (Long) -> Unit,
    onSyncRequested: (CentralArtifact) -> Unit,
    modifier: Modifier = Modifier,
) {
    var rules by remember { mutableStateOf<List<ManagedRuleLibraryItem>>(emptyList()) }
    var userSyncStatesByArtifact by remember {
        mutableStateOf<Map<String, Map<ToolType, CentralUserRuleSyncState>>>(emptyMap())
    }
    var userSyncWarning by remember { mutableStateOf<String?>(null) }
    var discoveredRules by remember { mutableStateOf<List<DiscoveredRuleGroup>>(emptyList()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var revisions by remember { mutableStateOf<List<ArtifactRevision>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var kindFilter by remember { mutableStateOf<ManagedRuleKind?>(null) }
    // 折叠和拖拽宽度仅改变当前保留页面布局，不关闭选中 Rule，也不持久化为产品设置。
    var detailPaneCollapsed by remember { mutableStateOf(false) }
    var detailPaneFraction by remember { mutableStateOf(DEFAULT_RIGHT_DETAIL_FRACTION) }
    var selectedDetailTab by remember { mutableStateOf(RuleDetailTab.CONTENT) }
    var showDiscoveredRules by remember { mutableStateOf(false) }
    // 项目发现弹窗拥有独立查询；详情跳转预填名称时不会覆盖中央 Rule 主列表的查询条件。
    var discoveryQuery by remember { mutableStateOf("") }
    var initialSnapshotLoaded by remember { mutableStateOf(false) }
    var editorDraft by remember { mutableStateOf<ManagedRuleDraft?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    // 刷新按钮单独标记文案，避免保存、删除等后台动作被误显示成“刷新中”。
    var isRefreshing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // 项目来源正文与对比只在显式窗口中存活；关闭即释放，不进入中央列表或持久化状态。
    var sourcePreview by remember { mutableStateOf<RuleSourceFilePreview?>(null) }
    var centralComparison by remember { mutableStateOf<RuleCentralComparison?>(null) }
    // 用户级物理来源删除必须经过明确路径确认；确认对象来自最近一次只读用户环境快照。
    var pendingUserRuleRemoval by remember { mutableStateOf<UserConfigurationArtifact?>(null) }
    // 项目级删除计划绑定被右击的物理来源；执行器会按订阅 ID 重新规划并只删除可信协议目标。
    var pendingProjectRuleRemoval by remember { mutableStateOf<Pair<RuleProjectReference, RuleSyncPlan>?>(null) }
    // AGENTS 编辑快照与草稿只在当前删除会话内存中存活；最终确认前不修改项目文件。
    var projectAgentsEditSnapshot by remember { mutableStateOf<RuleProjectAgentsEditSnapshot?>(null) }
    var projectAgentsEditDraft by remember { mutableStateOf<RuleProjectAgentsEditDraft?>(null) }
    var pendingAction by remember { mutableStateOf<RuleManagementAction?>(null) }
    var pendingImpact by remember { mutableStateOf<ArtifactRemovalImpact?>(null) }
    val scope = rememberCoroutineScope()
    val projectAgentsEditorService = remember(syncPlanningService) {
        RuleProjectAgentsEditorService(syncPlanningService)
    }

    /** 重新读取 Rule 列表并尽量保持选择；Revision 单独读取，避免列表模型携带完整历史。 */
    suspend fun reload(preferredId: String? = selectedId) {
        val (loaded, discovered, userSync) = withContext(Dispatchers.IO) {
            Triple(
                service.listManagedRules(),
                service.listDiscoveredRuleGroups(),
                centralUserSyncService.inspectRuleUserSyncStates(),
            )
        }
        rules = loaded
        discoveredRules = discovered
        userSyncStatesByArtifact = userSync.statesByArtifact
        userSyncWarning = userSync.warnings.joinToString("；").ifBlank { null }
        val selected = loaded.firstOrNull { it.artifact.id == preferredId } ?: loaded.firstOrNull()
        selectedId = selected?.artifact?.id
        revisions = selected?.let { item ->
            withContext(Dispatchers.IO) { service.listRevisions(item.artifact.id) }
        }.orEmpty()
    }

    /**
     * 显式刷新 Rule 制品库和用户级标准位置。
     *
     * 用户环境与中央/项目扫描缓存是两条独立只读链路；任一失败仍继续另一条，并保留当前查询、筛选
     * 和尽可能有效的中央选择。该动作不会扫描项目目录，也不会写用户或项目文件。
     */
    fun refreshLibrary() {
        if (isBusy) return
        scope.launch {
            isBusy = true
            isRefreshing = true
            statusMessage = null
            errorMessage = null
            val userFailure = runCatching { onRefreshUserEnvironmentRequested() }.exceptionOrNull()
            val libraryFailure = runCatching { reload(selectedId) }.exceptionOrNull()
            errorMessage = listOfNotNull(
                userFailure?.let { "用户级 Rule 刷新失败" },
                libraryFailure?.let { "中央 Rule 刷新失败：${it.message ?: "未知错误"}" },
            ).joinToString("；").ifBlank { null }
            if (errorMessage == null) {
                statusMessage = "Rule 制品库已刷新；项目关系来自最近一次项目扫描缓存。"
            }
            isRefreshing = false
            isBusy = false
        }
    }

    /**
     * 执行项目页同款“全部刷新”，并按最新扫描缓存重载 Rule 项目关系。
     *
     * 该入口仅由刷新按钮右侧下拉菜单触发；左侧主刷新仍保持只刷新 Rule 制品库和用户级标准位置的
     * 现有语义。项目全量刷新不会写项目 Rule 文件，只替换只读扫描缓存并通知其它保留页面失效。
     */
    fun refreshAllProjectsFromRuleLibrary() {
        if (isBusy) return
        scope.launch {
            isBusy = true
            isRefreshing = true
            statusMessage = null
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { projectWorkspaceService.refreshAll() }
            }.onSuccess { result ->
                if (result.refreshedCount > 0) {
                    onProjectScanCacheChanged()
                }
                val reloadFailure = runCatching { reload(selectedId) }.exceptionOrNull()
                if (reloadFailure == null) {
                    statusMessage = artifactProjectRefreshAllMessage(result, "Rule")
                } else {
                    errorMessage = "项目扫描缓存已刷新，但 Rule 项目关系列表重载失败：${reloadFailure.message ?: "未知错误"}"
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "项目-全部刷新失败。"
            }
            isRefreshing = false
            isBusy = false
        }
    }

    /** 把一个可能失败的保存操作包装成统一忙碌、消息和刷新流程。 */
    fun saveDraft(draft: ManagedRuleDraft) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.saveManagedRule(draft) } }
                .onSuccess { result ->
                    editorDraft = null
                    reload(result.artifact.id)
                    statusMessage = when (result.change) {
                        ArtifactImportChange.CREATED_REVISION ->
                            "${draft.title.trim()} 已保存为 r${result.revision.catalogRevision} 并生效。"
                        ArtifactImportChange.REACTIVATED_REVISION ->
                            "${draft.title.trim()} 已重新激活 r${result.revision.catalogRevision}。"
                        ArtifactImportChange.NO_CHANGE ->
                            "${draft.title.trim()} 的内容和配置均未变化。"
                    }
                }
                .onFailure { error -> errorMessage = error.message ?: "保存 Rule 失败。" }
            isBusy = false
        }
    }

    /** 读取导入文件并打开编辑器；解析失败只反馈错误，不创建中央快照。 */
    fun prepareImport(path: Path, cursorMdc: Boolean) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    if (cursorMdc) service.prepareCursorMdcImport(path) else service.prepareStandardRuleImport(path)
                }
            }.onSuccess { draft ->
                editorDraft = draft
            }.onFailure { error ->
                errorMessage = error.message ?: "读取 Rule 文件失败。"
            }
            isBusy = false
        }
    }

    /**
     * 合并导入入口按扩展名选择解析器。.mdc 保留 Cursor frontmatter 原文，.md 作为标准 Markdown；
     * 未知扩展名不会猜测内容格式，避免把普通文件错误写入中央库。
     */
    fun prepareAutomaticImport(path: Path) {
        when (path.fileName.toString().substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mdc" -> prepareImport(path, cursorMdc = true)
            "md" -> prepareImport(path, cursorMdc = false)
            else -> errorMessage = "仅支持导入 .md 或 .mdc Rule 文件。"
        }
    }

    /** 加载 ACTIVE 内容进入编辑器；保存时创建新 Revision，不直接修改历史目录。 */
    fun editRule(item: ManagedRuleLibraryItem) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.loadManagedRuleDraft(item.artifact.id) } }
                .onSuccess { draft -> editorDraft = draft }
                .onFailure { error -> errorMessage = error.message ?: "加载 Rule 编辑内容失败。" }
            isBusy = false
        }
    }

    /**
     * 从项目发现面板导入用户点击的明确物理来源。分组只提供中央关系和按钮文案，不能默认选择第一条
     * 项目路径；服务层仍会复核该来源的扫描缓存与实时文件 Hash。同名不同内容形成新 Revision，相同
     * 内容复用已有 Revision，成功后同时刷新中央列表和项目发现状态。
     */
    fun importDiscoveredRule(group: DiscoveredRuleGroup, occurrence: RuleOccurrence) {
        require(occurrence in group.occurrences) { "待导入 Rule 来源不属于当前项目发现分组。" }
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.importLocalRule(occurrence) } }
                .onSuccess { result ->
                    reload(result.artifact.id)
                    statusMessage = when (result.change) {
                        ArtifactImportChange.CREATED_REVISION ->
                            "${group.name} 已从项目导入为 r${result.revision.catalogRevision}。"
                        ArtifactImportChange.REACTIVATED_REVISION ->
                            "${group.name} 已重新激活中央 r${result.revision.catalogRevision}。"
                        ArtifactImportChange.NO_CHANGE -> "${group.name} 与中央库一致，无需新增版本。"
                    }
                }
                .onFailure { error -> errorMessage = error.message ?: "从项目导入 Rule 失败。" }
            isBusy = false
        }
    }

    /** 对明确项目物理来源执行打开动作；服务层会重新绑定扫描缓存并复核实时 Hash。 */
    fun openDiscoveredRuleFolder(occurrence: RuleOccurrence) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.openProjectRuleSourceFolder(occurrence) } }
                .onSuccess { path -> statusMessage = "已打开 Rule 来源文件夹：$path" }
                .onFailure { error -> errorMessage = error.message ?: "打开项目 Rule 文件夹失败。" }
            isBusy = false
        }
    }

    /** 加载项目 Rule 的严格 UTF-8 有界正文；Compose 不直接读取项目文件。 */
    fun viewDiscoveredRule(occurrence: RuleOccurrence) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.loadProjectRuleSourcePreview(occurrence) } }
                .onSuccess { preview -> sourcePreview = preview }
                .onFailure { error -> errorMessage = error.message ?: "查看项目 Rule 失败。" }
            isBusy = false
        }
    }

    /** 生成固定“项目当前值 → 中央 ACTIVE”的完整双栏比较。 */
    fun compareDiscoveredRule(occurrence: RuleOccurrence, centralArtifactId: String) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.compareProjectRuleWithCentral(occurrence, centralArtifactId) }
            }.onSuccess { comparison -> centralComparison = comparison }
                .onFailure { error -> errorMessage = error.message ?: "对比项目 Rule 与中央制品库失败。" }
            isBusy = false
        }
    }

    /** 对比明确用户级物理 Rule 与同名中央 ACTIVE；服务层会重新扫描并复核实时指纹。 */
    fun compareUserRule(source: UserConfigurationArtifact) {
        val userHome = userEnvironmentSnapshot?.userHome
        if (userHome == null) {
            errorMessage = "用户环境快照尚未加载，请先刷新 Rule 制品库。"
            return
        }
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.compareUserRuleWithCentral(source, userHome) } }
                .onSuccess { comparison -> centralComparison = comparison }
                .onFailure { error -> errorMessage = error.message ?: "对比用户级 Rule 失败。" }
            isBusy = false
        }
    }

    /** 为右击项目来源生成 Rule 专用删除计划；独立文件、Guidance Bundle 与旧协议使用各自安全门。 */
    fun requestProjectRuleRemoval(reference: RuleProjectReference, artifactId: String) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    syncPlanningService.buildRemovalPlan(
                        projectId = reference.occurrence.projectId,
                        artifactId = artifactId,
                        targetTool = reference.occurrence.tool,
                    )
                }
            }.onSuccess { plan ->
                projectAgentsEditDraft = null
                pendingProjectRuleRemoval = reference to plan
            }.onFailure { error ->
                errorMessage = error.message ?: "无法准备项目级 Rule 移除。"
            }
            isBusy = false
        }
    }

    /** 管理操作先查询最新影响，避免用列表加载时的旧订阅数量做确认。 */
    fun requestManagement(action: RuleManagementAction, item: ManagedRuleLibraryItem) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.getRemovalImpact(item.artifact.id) } }
                .onSuccess { impact ->
                    pendingAction = action
                    pendingImpact = impact
                }
                .onFailure { error -> errorMessage = error.message ?: "读取 Rule 影响失败。" }
            isBusy = false
        }
    }

    LaunchedEffect(isActive, projectScanCacheRevision) {
        if (!isActive) {
            /*
             * RetainedContentHost 会让隐藏页签继续留在 Composition 中。缓存版本在隐藏期间变化时，
             * 必须撤销“初始快照已就绪”标记，使导航请求不能消费旧列表；真实查询延迟到页签可见时。
             */
            initialSnapshotLoaded = false
            return@LaunchedEffect
        }
        // 版本变化代表项目扫描事务已经提交；重新读取后，详情“项目”和“项目发现”弹窗共享新快照。
        runCatching { reload() }.onFailure { errorMessage = it.message ?: "加载 Rule 制品库失败。" }
        initialSnapshotLoaded = true
    }

    LaunchedEffect(navigationRequest?.sequence, initialSnapshotLoaded) {
        val request = navigationRequest ?: return@LaunchedEffect
        if (!initialSnapshotLoaded) return@LaunchedEffect
        discoveryQuery = request.artifactName
        showDiscoveredRules = true
        onNavigationRequestConsumed(request.sequence)
    }

    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    val filteredRules = rules.filter { item ->
        (kindFilter == null || item.metadata.kind == kindFilter) &&
            (normalizedQuery.isEmpty() ||
                item.metadata.title.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                item.activeContent?.content?.lowercase(Locale.ROOT)?.contains(normalizedQuery) == true)
    }
    val selected = rules.firstOrNull { it.artifact.id == selectedId }
    val selectedProjectReferences = ruleProjectReferences(discoveredRules, selected?.artifact?.id)
    // 项目发现按钮按逻辑 Rule 计数，不能因为同一中央 Rule 在三端具有不同目标 Hash 而显示为三项。
    // 每个工具目标的真实状态仍保留在弹窗第二层，不参与这里的数量膨胀。
    val pendingDiscoveredCount = remember(discoveredRules) {
        groupRuleDiscoveries(discoveredRules).count { logicalGroup ->
            logicalGroup.state != DiscoveredRuleLibraryState.SAME_AS_CENTRAL
        }
    }

    LaunchedEffect(selected?.artifact?.id) {
        // 切换中央 Rule 时回到内容页；详情收起/展开仍保留当前页签。
        selectedDetailTab = RuleDetailTab.CONTENT
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 页面上层已经展示“制品库”标题和 Skill/Rule 类型导航，这里直接从操作栏开始，避免重复标题
        // 占用垂直空间，让统计表格和右侧内容预览在常见窗口高度下显示更多有效信息。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = !isBusy,
                    onClick = {
                        editorDraft = ManagedRuleDraft(
                            title = "",
                            kind = ManagedRuleKind.STANDARD_TEXT,
                            content = "# 新建 Rule\n\n",
                            supportedTools = setOf(ToolType.CODEX, ToolType.CLAUDE),
                            claudeSettings = ManagedClaudeSettings("custom-rule.md", emptyList()),
                            targetFileStem = "custom-rule",
                            // AGENTS 标题留空时由快照编解码器统一回退为 Rule 文件名主体，避免 UI、
                            // 预览与执行器各自生成不同默认值。
                            routingTitle = "",
                            routingSummary = "",
                        )
                    },
                ) { Text("新建 Rule") }
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = {
                        discoveryQuery = ""
                        showDiscoveredRules = true
                    },
                ) {
                    Text(if (pendingDiscoveredCount > 0) "项目发现 ($pendingDiscoveredCount)" else "项目发现")
                }
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = onUserConfigurationsRequested,
                ) {
                    Text(
                        if (userConfigurationCount > 0) {
                            "用户级发现 ($userConfigurationCount)"
                        } else {
                            "用户级发现"
                        },
                    )
                }
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = {
                        // 单入口同时允许 .md 与 .mdc；选择完成后按扩展名进入对应解析器，不要求用户
                        // 预先理解 Cursor MDC 与普通 Markdown 的内部维护差异。
                        chooseRuleFile("导入 Rule")?.let(::prepareAutomaticImport)
                    },
                ) {
                    Text("导入 Rule")
                }
                ArtifactRefreshSplitButton(
                    isBusy = isBusy,
                    isRefreshing = isRefreshing,
                    onPrimaryRefresh = ::refreshLibrary,
                    onRefreshAllProjects = ::refreshAllProjectsFromRuleLibrary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RuleFilterMenu(
                    label = kindFilter?.displayName ?: "全部类型",
                    options = listOf(null to "全部类型") + ManagedRuleKind.entries.map { it to it.displayName },
                    onSelected = { kindFilter = it },
                )
                RuleLibrarySearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索标题或内容",
                    modifier = Modifier.width(270.dp),
                )
            }
        }

        statusMessage?.let { Text(it, color = RuleSuccess, fontSize = 12.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        userSyncWarning?.let { Text(it, color = RuleWarning, fontSize = 12.sp) }

        ResizableRightDetailLayout(
            collapsed = detailPaneCollapsed,
            detailFraction = detailPaneFraction,
            onDetailFractionChanged = { detailPaneFraction = it },
            onExpand = { detailPaneCollapsed = false },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            mainContent = { paneModifier ->
                Column(modifier = paneModifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RuleSummaryCard("Rule 总数", rules.size.toString(), Modifier.weight(1f))
                        RuleSummaryCard(
                            "Cursor MDC",
                            rules.count { it.metadata.kind == ManagedRuleKind.CURSOR_MDC }.toString(),
                            Modifier.weight(1f),
                        )
                        RuleSummaryCard(
                            "标准 Rule",
                            rules.count { it.metadata.kind == ManagedRuleKind.STANDARD_TEXT }.toString(),
                            Modifier.weight(1f),
                        )
                    }
                    RuleTable(
                        rules = filteredRules,
                        selectedId = selectedId,
                        projectCountsByArtifactId = filteredRules.associate { item ->
                            item.artifact.id to ruleProjectReferences(discoveredRules, item.artifact.id)
                                .distinctBy { reference -> reference.occurrence.projectId }
                                .size
                        },
                        userSourcesByArtifactId = filteredRules.associate { item ->
                            item.artifact.id to userRuleSourcesForItem(item, userEnvironmentSnapshot)
                        },
                        userSyncStatesByArtifact = userSyncStatesByArtifact,
                        isBusy = isBusy,
                        onSelected = { item ->
                            selectedId = item.artifact.id
                            scope.launch {
                                revisions = withContext(Dispatchers.IO) { service.listRevisions(item.artifact.id) }
                            }
                        },
                        onEditRequested = { item ->
                            // 双击主列表与右侧详情“编辑”按钮共用同一个安全入口；停用或忙碌时不打开编辑器，
                            // 避免把不可编辑状态变成一次失败的加载请求。
                            if (!isBusy && item.activeContent != null) editRule(item)
                        },
                        onCompareUserRule = ::compareUserRule,
                        onRemoveUserRule = { source -> pendingUserRuleRemoval = source },
                        onDeactivate = { item -> requestManagement(RuleManagementAction.DEACTIVATE, item) },
                        onRemove = { item -> requestManagement(RuleManagementAction.REMOVE, item) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            },
            detailContent = { paneModifier ->
                RuleDetailPanel(
                    item = selected,
                    selectedTab = selectedDetailTab,
                    onTabSelected = { selectedDetailTab = it },
                    revisions = revisions,
                    projectReferences = selectedProjectReferences,
                    isBusy = isBusy,
                    onEdit = ::editRule,
                    onSync = { item -> onSyncRequested(item.artifact) },
                    onOpenProjectFolder = ::openDiscoveredRuleFolder,
                    onViewProjectSource = ::viewDiscoveredRule,
                    onCompareProjectWithCentral = { occurrence ->
                        selected?.artifact?.id?.let { artifactId -> compareDiscoveredRule(occurrence, artifactId) }
                    },
                    onRemoveProjectRule = { reference ->
                        selected?.artifact?.id?.let { artifactId -> requestProjectRuleRemoval(reference, artifactId) }
                    },
                    onCollapse = { detailPaneCollapsed = true },
                    modifier = paneModifier,
                )
            },
        )
    }

    if (showDiscoveredRules) {
        DiscoveredRuleDialog(
            groups = discoveredRules,
            initialQuery = discoveryQuery,
            isBusy = isBusy,
            onDismiss = { if (!isBusy) showDiscoveredRules = false },
            onImport = ::importDiscoveredRule,
            onOpenFolder = ::openDiscoveredRuleFolder,
            onView = ::viewDiscoveredRule,
            onCompareWithCentral = ::compareDiscoveredRule,
        )
    }

    sourcePreview?.let { preview ->
        RuleSourcePreviewDialog(preview = preview, onDismiss = { sourcePreview = null })
    }

    centralComparison?.let { comparison ->
        RuleCentralComparisonDialog(comparison = comparison, onDismiss = { centralComparison = null })
    }

    editorDraft?.let { draft ->
        ManagedRuleEditorDialog(
            initial = draft,
            isBusy = isBusy,
            onDismiss = { if (!isBusy) editorDraft = null },
            onSave = ::saveDraft,
        )
    }

    if (pendingAction != null && pendingImpact != null) {
        RuleManagementConfirmationDialog(
            action = pendingAction!!,
            impact = pendingImpact!!,
            onDismiss = {
                pendingAction = null
                pendingImpact = null
            },
            onConfirm = {
                val action = pendingAction!!
                val impact = pendingImpact!!
                pendingAction = null
                pendingImpact = null
                scope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            if (action == RuleManagementAction.DEACTIVATE) {
                                service.deactivateLocalArtifact(impact.artifact.id)
                            } else {
                                service.removeLocalArtifact(impact.artifact.id)
                            }
                        }
                    }.onSuccess {
                        reload(null)
                        statusMessage = if (action == RuleManagementAction.DEACTIVATE) {
                            "${impact.artifact.name} 已取消生效；历史 Revision 保留。"
                        } else {
                            "${impact.artifact.name} 已移入中央回收区；项目文件未修改。"
                        }
                    }.onFailure { error -> errorMessage = error.message ?: "Rule 管理操作失败。" }
                    isBusy = false
                }
            },
        )
    }

    pendingProjectRuleRemoval?.takeIf { projectAgentsEditSnapshot == null }?.let { (reference, plan) ->
        val operation = plan.operations.singleOrNull()
        val canRemove = operation?.executionSupported == true &&
            operation.state !in setOf(SyncState.LOCAL_MODIFIED, SyncState.CONFLICT, SyncState.UNMANAGED)
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    pendingProjectRuleRemoval = null
                    projectAgentsEditDraft = null
                }
            },
            title = { Text("移除 Rule（项目级）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        "${reference.occurrence.name} → ${reference.occurrence.projectName}" +
                            "（${reference.occurrence.tool.displayName}）",
                    )
                    Text(
                        "将按目标协议删除该 Rule 的可信项目内容并取消对应订阅；中央制品、其它项目和用户级 Rule 不受影响。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    operation?.let { preview ->
                        Text("操作：${preview.operationType} / ${preview.state.displayName}", fontSize = 11.sp)
                        Text(
                            preview.targetPath.toString(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = AppTextSize.micro,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        preview.warnings.take(4).forEach { warning ->
                            Text("• $warning", fontSize = AppTextSize.micro, color = RuleWarning)
                        }
                    }
                    if (!canRemove) {
                        Text(
                            ruleRemovalBlockingMessage(operation),
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 11.sp,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && canRemove,
                    onClick = {
                        scope.launch {
                            isBusy = true
                            errorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    syncExecutionService.executeRemoval(
                                        plan,
                                        RuleDeploymentRemovalApproval(projectAgentsEditDraft),
                                    )
                                    runCatching {
                                        projectWorkspaceService.refreshProject(reference.occurrence.projectId)
                                    }.exceptionOrNull()
                                }
                            }.onSuccess { refreshError ->
                                pendingProjectRuleRemoval = null
                                projectAgentsEditDraft = null
                                if (refreshError == null) {
                                    onProjectScanCacheChanged()
                                    reload(selectedId)
                                    statusMessage = "已移除项目级 Rule 内容并取消订阅。"
                                } else {
                                    errorMessage = "Rule 已从项目移除，但项目扫描缓存刷新失败，请在项目页刷新。"
                                }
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
                                scope.launch {
                                    isBusy = true
                                    errorMessage = null
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            projectAgentsEditorService.open(
                                                reference.occurrence.projectId,
                                                requireNotNull(operation).artifactId,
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
                            pendingProjectRuleRemoval = null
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
                scope.launch {
                    isBusy = true
                    errorMessage = null
                    val reference = pendingProjectRuleRemoval?.first
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val draft = projectAgentsEditorService.stage(snapshot, editedContent)
                            val refreshedPlan = syncPlanningService.buildRemovalPlan(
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
                        if (reference != null) pendingProjectRuleRemoval = reference to refreshedPlan
                        statusMessage = "AGENTS.md 修改已暂存并重新检查；确认移除前项目文件未修改。"
                    }.onFailure { error ->
                        errorMessage = error.message ?: "暂存项目 AGENTS.md 修改失败。"
                    }
                    isBusy = false
                }
            },
        )
    }

    pendingUserRuleRemoval?.let { source ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) pendingUserRuleRemoval = null },
            title = { Text("移除用户级 Rule") },
            text = {
                Text(
                    "将从用户级标准位置移除 ${source.name}：\n${source.path}\n\n" +
                        "原文件会严格原子移动到应用备份目录，不会修改任何项目文件。",
                )
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = {
                        val userHome = userEnvironmentSnapshot?.userHome
                        if (userHome == null) {
                            pendingUserRuleRemoval = null
                            errorMessage = "用户环境快照已失效，请先刷新 Rule 制品库。"
                            return@Button
                        }
                        pendingUserRuleRemoval = null
                        scope.launch {
                            isBusy = true
                            errorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) { service.removeUserRuleSource(source, userHome) }
                            }.onSuccess { backupPath ->
                                runCatching { onRefreshUserEnvironmentRequested() }
                                reload(selectedId)
                                statusMessage = "已移除用户级 Rule；备份位于 $backupPath。项目文件未修改。"
                            }.onFailure { error ->
                                errorMessage = error.message ?: "移除用户级 Rule 失败。"
                            }
                            isBusy = false
                        }
                    },
                ) { Text("确认移除") }
            },
            dismissButton = { TextButton(onClick = { pendingUserRuleRemoval = null }) { Text("取消") } },
        )
    }
}

/** Rule 页面紧凑统计卡。 */
@Composable
private fun RuleSummaryCard(label: String, value: String, modifier: Modifier) {
    Surface(
        modifier = modifier.height(68.dp),
        color = RulePanelBackground,
        border = BorderStroke(1.dp, RulePanelBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** 参考界面中的紧凑下拉筛选；null 选项用于“全部”。 */
@Composable
private fun <T> RuleFilterMenu(label: String, options: List<Pair<T?, String>>, onSelected: (T?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("$label  ⌄", fontSize = 11.sp) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontSize = 11.sp) },
                    onClick = {
                        expanded = false
                        onSelected(value)
                    },
                )
            }
        }
    }
}

/**
 * Rule 制品库工具栏使用的紧凑搜索框。
 *
 * Material3 `OutlinedTextField` 具有面向表单的默认内容高度，强制缩小时会裁切中文文字。这里沿用
 * Skill 制品库的轻量输入结构，由外层 Surface 提供白色圆角边框，内部 Box 明确负责垂直居中；
 * 组件只回传查询文字，不读取数据库，也不会改变当前 Rule 选择。
 *
 * @param value 当前搜索文字，允许为空。
 * @param placeholder 空搜索条件下展示的提示文字。
 * @param onValueChange 用户输入变化回调，无持久化副作用。
 * @param modifier 调用方提供的宽度约束；组件高度固定为适合工具栏的 40dp。
 */
@Composable
private fun RuleLibrarySearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(8.dp),
        color = RulePanelBackground,
        border = BorderStroke(1.dp, RulePanelBorder),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxSize(),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

/**
 * 中央 Rule 表格。
 *
 * “项目”列来自最近项目扫描缓存中与中央稳定 ID 关联的去重项目数，不使用订阅数量，也不把项目
 * 关系冒充为已经部署。订阅和实时部署状态分别由同步中心的订阅管理与部署状态页面负责。
 * 鼠标按下立即更新右侧详情，双击再通过 [onEditRequested] 打开同一条 Rule 的编辑器；这样与
 * MCP 主列表保持一致，也避免 Compose 双击判定延迟导致普通单击选中滞后。
 */
@Composable
private fun RuleTable(
    rules: List<ManagedRuleLibraryItem>,
    selectedId: String?,
    projectCountsByArtifactId: Map<String, Int>,
    userSourcesByArtifactId: Map<String, List<UserConfigurationArtifact>>,
    userSyncStatesByArtifact: Map<String, Map<ToolType, CentralUserRuleSyncState>>,
    isBusy: Boolean,
    onSelected: (ManagedRuleLibraryItem) -> Unit,
    onEditRequested: (ManagedRuleLibraryItem) -> Unit,
    onCompareUserRule: (UserConfigurationArtifact) -> Unit,
    onRemoveUserRule: (UserConfigurationArtifact) -> Unit,
    onDeactivate: (ManagedRuleLibraryItem) -> Unit,
    onRemove: (ManagedRuleLibraryItem) -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        color = RulePanelBackground,
        border = BorderStroke(1.dp, RulePanelBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        val columnState = rememberResizableTableColumnState(
            // 三个 Global 列与 MCP 主表保持同一语义和宽度下限；详情展开时允许横向滚动，避免
            // 压缩后把“待更新”和“内容不同”等关键用户级状态截成不可辨识的短文本。
            initialWidths = listOf(178.dp, 112.dp, 132.dp, 112.dp, 112.dp, 112.dp, 92.dp, 82.dp),
            minimumWidths = listOf(128.dp, 92.dp, 108.dp, 98.dp, 98.dp, 98.dp, 76.dp, 68.dp),
        )
        ResizableHorizontalTable(
            state = columnState,
            nonResizableWidth = RuleTableHorizontalPadding * 2,
            modifier = Modifier.fillMaxSize(),
            header = { rowModifier, widths ->
                Row(
                    rowModifier
                        .height(40.dp)
                        .background(Color(0xFFF8FAFC))
                        .padding(horizontal = RuleTableHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RuleLibraryTableHeaders
                        .forEachIndexed { index, title ->
                            ResizableTableHeaderCell(
                                text = title,
                                width = widths[index],
                                onResize = { delta -> columnState.resizeColumn(index, delta) },
                            )
                        }
                }
            },
            body = { bodyModifier, widths ->
            if (rules.isEmpty()) {
                Box(bodyModifier, contentAlignment = Alignment.Center) {
                    Text("没有符合条件的 Rule。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(bodyModifier) {
                    items(rules, key = { it.artifact.id }) { item ->
                        val selected = item.artifact.id == selectedId
                        val userSources = userSourcesByArtifactId[item.artifact.id].orEmpty()
                        AppContextMenuArea(
                            key = item.artifact.id,
                            enabled = !isBusy,
                            onOpen = { onSelected(item) },
                            items = {
                                buildList {
                                    if (userSources.isNotEmpty() && item.artifact.activeVersionId != null) {
                                        add(
                                            AppContextMenuItem(
                                                id = "compare-user",
                                                label = "对比用户级 Rule",
                                                children = ruleUserSourceMenuItems(userSources, "compare-user", onCompareUserRule),
                                            ),
                                        )
                                    }
                                    if (item.artifact.activeVersionId != null) {
                                        add(AppContextMenuItem("deactivate", "取消生效", onClick = { onDeactivate(item) }))
                                    }
                                    if (userSources.isNotEmpty()) {
                                        add(
                                            AppContextMenuItem(
                                                id = "remove-user",
                                                label = "移除 Rule（用户级）",
                                                tone = AppContextMenuTone.DANGER,
                                                children = ruleUserSourceMenuItems(
                                                    userSources,
                                                    "remove-user",
                                                    onRemoveUserRule,
                                                    danger = true,
                                                ),
                                            ),
                                        )
                                    }
                                    add(
                                        AppContextMenuItem(
                                            id = "remove-central",
                                            label = "移除中央制品",
                                            tone = AppContextMenuTone.DANGER,
                                            onClick = { onRemove(item) },
                                        ),
                                    )
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (selected) RuleSelectedBackground else Color.Transparent)
                                    .pointerInput(item.artifact.id, item.activeContentHash) {
                                        detectTapGestures(
                                            onPress = {
                                                // 单击和双击都会先触发按下；立即选中可让详情面板、右键菜单和
                                                // 随后的双击编辑始终绑定同一条 Rule。
                                                onSelected(item)
                                            },
                                            onDoubleTap = {
                                                // 编辑权限由父组件按忙碌态和 ACTIVE 内容统一判断，表格只负责
                                                // 把被双击行的稳定对象传出去。
                                                onEditRequested(item)
                                            },
                                        )
                                    }
                                    .padding(horizontal = RuleTableHorizontalPadding, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RuleCell(item.metadata.title, widths[0], if (selected) FontWeight.SemiBold else FontWeight.Normal)
                                RuleCell(item.metadata.kind.displayName, widths[1])
                                RuleCell(item.activeContentHash?.let(::summarizeSha256) ?: "—", widths[2], fontFamily = FontFamily.Monospace)
                                val userStates = userSyncStatesByArtifact[item.artifact.id].orEmpty()
                                listOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE).forEachIndexed { index, tool ->
                                    val state = userStates[tool] ?: CentralUserRuleSyncState.UNAVAILABLE
                                    RuleCell(
                                        state.displayName,
                                        widths[index + 3],
                                        color = ruleUserSyncStateColor(state),
                                    )
                                }
                                RuleCell(
                                    "${projectCountsByArtifactId[item.artifact.id] ?: 0} 个项目",
                                    widths[6],
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                RuleCell(
                                    if (item.artifact.activeVersionId == null) "已停用" else "生效中",
                                    widths[7],
                                    color = if (item.artifact.activeVersionId == null) RuleWarning else RuleSuccess,
                                )
                            }
                        }
                        HorizontalDivider(color = RulePanelBorder)
                    }
                }
            }
            },
        )
    }
}

/**
 * Rule 中央主表的稳定列定义。
 *
 * 三个 `Global` 列与 MCP 列表一致，表示当前用户协议目标的实际内容/激活状态；它们不表示项目部署、
 * 订阅或宿主进程已经重载。SHA 继续只表达中央 ACTIVE Revision 身份。
 */
internal val RuleLibraryTableHeaders = listOf(
    "Rule 名称",
    "类型",
    "SHA-256",
    "Codex Global",
    "Cursor Global",
    "Claude Global",
    "项目",
    "状态",
)

/** 用户级 Rule 状态颜色仅辅助扫读，表格始终同时显示完整文字语义。 */
@Composable
private fun ruleUserSyncStateColor(state: CentralUserRuleSyncState): Color = when (state) {
    CentralUserRuleSyncState.SYNCED -> RuleSuccess
    CentralUserRuleSyncState.PENDING_CREATE,
    CentralUserRuleSyncState.PENDING_UPDATE,
    -> RuleWarning
    CentralUserRuleSyncState.DIFFERENT,
    CentralUserRuleSyncState.UNSUPPORTED,
    CentralUserRuleSyncState.UNAVAILABLE,
    -> MaterialTheme.colorScheme.error
    CentralUserRuleSyncState.INACTIVE -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 表格单元格按用户调整后的固定宽度截断，防止长标题或 Hash 挤压相邻状态列。 */
@Composable
private fun RowScope.RuleCell(
    text: String,
    width: androidx.compose.ui.unit.Dp,
    fontWeight: FontWeight = FontWeight.Normal,
    color: Color = Color.Unspecified,
    fontFamily: FontFamily? = null,
) {
    Text(
        text = text,
        modifier = Modifier.width(width).padding(end = 6.dp),
        fontSize = 11.sp,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Rule 右侧详情面板，展示管理元数据、正文、Revision 与项目发现关系。
 *
 * [selectedTab] 由父页面持有，因此收起再展开仍停留在原页签；[onCollapse] 只改变运行期布局，
 * 不会清空当前 Rule。编辑和同步继续通过父级应用服务执行，本组件
 * 不直接写中央快照或项目文件。
 *
 * @param item 当前中央 Rule；为空时展示可收起的选择提示。
 * @param selectedTab 当前详情页签。
 * @param onTabSelected 页签切换回调，无 IO 副作用。
 * @param revisions 当前 Rule 的 Revision 历史。
 * @param projectReferences 项目扫描缓存中与当前中央 Rule 关联的真实物理来源。
 * @param isBusy 中央管理操作是否执行中。
 * @param onEdit 打开 Rule 编辑器的回调。
 * @param onSync 导航到同步流程的回调。
 * @param onOpenProjectFolder 打开项目页签中明确物理来源所在文件夹的回调。
 * @param onViewProjectSource 查看项目物理来源正文的回调。
 * @param onCompareProjectWithCentral 对比项目来源与当前中央 ACTIVE Rule 的回调。
 * @param onCollapse 把详情收起到页面右侧窄条，但保留选择。
 * @param modifier 共享分栏分配的详情尺寸。
 */
@Composable
private fun RuleDetailPanel(
    item: ManagedRuleLibraryItem?,
    selectedTab: RuleDetailTab,
    onTabSelected: (RuleDetailTab) -> Unit,
    revisions: List<ArtifactRevision>,
    projectReferences: List<RuleProjectReference>,
    isBusy: Boolean,
    onEdit: (ManagedRuleLibraryItem) -> Unit,
    onSync: (ManagedRuleLibraryItem) -> Unit,
    onOpenProjectFolder: (RuleOccurrence) -> Unit,
    onViewProjectSource: (RuleOccurrence) -> Unit,
    onCompareProjectWithCentral: (RuleOccurrence) -> Unit,
    onRemoveProjectRule: (RuleProjectReference) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        color = RulePanelBackground,
        border = BorderStroke(1.dp, RulePanelBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        if (item == null) {
            Box(Modifier.fillMaxSize()) {
                Text(
                    "请选择一条 Rule 查看详情。",
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    CollapseRightDetailButton(onCollapse)
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.metadata.title,
                        modifier = Modifier.weight(1f),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            color = if (item.artifact.activeVersionId == null) Color(0xFFFFF1E8) else Color(0xFFE8F7EC),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                if (item.artifact.activeVersionId == null) "● 已停用" else "● 生效中",
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                fontSize = 11.sp,
                                color = if (item.artifact.activeVersionId == null) RuleWarning else RuleSuccess,
                            )
                        }
                        CollapseRightDetailButton(onCollapse)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    RuleMetadataLine("Rule 类型", item.metadata.kind.displayName)
                    RuleMetadataLine(
                        "适用工具",
                        item.activeContent?.supportedTools?.sortedBy(ToolType::ordinal)?.joinToString("、") { it.displayName } ?: "—",
                    )
                    RuleShaMetadataLine(item.activeContentHash)
                }
                item.warnings.forEach { Text("• $it", fontSize = 10.sp, color = RuleWarning) }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RuleDetailTab.entries.forEach { tab ->
                        TextButton(onClick = { onTabSelected(tab) }, modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    tab.displayName,
                                    color = if (selectedTab == tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (selectedTab == tab) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (tab == RuleDetailTab.PROJECTS && ruleProjectsTabHasWarningTip(projectReferences)) {
                                    RuleProjectWarningTip()
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = RulePanelBorder)

                when (selectedTab) {
                    RuleDetailTab.CONTENT -> Surface(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        border = BorderStroke(1.dp, RulePanelBorder),
                        color = Color(0xFFFAFAFA),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        val scroll = rememberScrollState()
                        Text(
                            item.activeContent?.content ?: "当前没有可读取的 ACTIVE 内容。",
                            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(14.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                    RuleDetailTab.VERSIONS -> Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        revisions.forEach { revision ->
                            Surface(
                                color = RulePanelBackground,
                                border = BorderStroke(1.dp, RulePanelBorder),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("r${revision.catalogRevision}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Text(revision.status.displayName, fontSize = 11.sp, color = revisionStatusColor(revision.status))
                                    Text(revision.contentHash.take(12), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                    RuleDetailTab.PROJECTS -> RuleProjectDetails(
                        references = projectReferences,
                        centralActive = item.artifact.activeVersionId != null,
                        enabled = !isBusy,
                        onOpenFolder = onOpenProjectFolder,
                        onView = onViewProjectSource,
                        onCompareWithCentral = onCompareProjectWithCentral,
                        onRemoveProjectRule = onRemoveProjectRule,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }

                HorizontalDivider(color = RulePanelBorder)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 与 MCP 详情保持同一操作层级：同步是主操作并占据剩余宽度；编辑只打开统一
                    // Rule 编辑器，是否产生新 Revision 仍由保存后的内容 Hash 自动判断。
                    Button(
                        onClick = { onSync(item) },
                        enabled = item.artifact.activeVersionId != null && !isBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("同步")
                    }
                    OutlinedButton(onClick = { onEdit(item) }, enabled = item.activeContent != null && !isBusy) { Text("编辑") }
                }
            }
        }
    }
}

/**
 * 把项目发现分组转换为当前中央 Rule 的项目物理引用。
 *
 * 只接受服务层已经通过 [DiscoveredRuleGroup.centralArtifactId] 建立的稳定关联；同名但未入库的来源
 * 不会被猜测挂到当前详情。输出按项目、工具和路径稳定排序，便于详情页和测试复用。
 */
internal fun ruleProjectReferences(
    groups: List<DiscoveredRuleGroup>,
    centralArtifactId: String?,
): List<RuleProjectReference> {
    if (centralArtifactId == null) return emptyList()
    return groups.asSequence()
        .filter { group -> group.centralArtifactId == centralArtifactId }
        .flatMap { group -> group.occurrences.asSequence().map { occurrence -> RuleProjectReference(occurrence, group.state) } }
        .sortedWith(
            compareBy<RuleProjectReference> { it.occurrence.projectName.lowercase(Locale.ROOT) }
                .thenBy { it.occurrence.tool.ordinal }
                .thenBy { it.occurrence.sourcePath.toString().lowercase(Locale.ROOT) },
        )
        .toList()
}

/**
 * 判断 Rule “项目”页签是否需要红色警告 Tips。
 *
 * 内容不同和中央停用都需要用户展开核对；内容一致不提示。未入库来源不会与中央 ID 建立关系，因而
 * 正常不会进入此列表。该判断只表达发现关系风险，不把订阅或部署状态混入提示。
 */
internal fun ruleProjectsTabHasWarningTip(references: List<RuleProjectReference>): Boolean = references.any {
    it.state == DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL ||
        it.state == DiscoveredRuleLibraryState.CENTRAL_INACTIVE
}

/** “项目”页签旁的红色 Tips；文字关系仍在项目行展示，不能仅依赖颜色传达风险。 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun RuleProjectWarningTip() {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text("存在内容不同的项目来源，或关联中央 Rule 已停用", fontSize = 11.sp) } },
        // 风险说明需要给用户足够时间阅读；鼠标仍停留在 Tips 上时不应因默认超时自动消失。
        state = rememberTooltipState(isPersistent = true),
    ) {
        Surface(
            modifier = Modifier.size(14.dp),
            shape = RoundedCornerShape(7.dp),
            color = Color(0xFFDC2626),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("!", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Rule 详情中的项目发现关系。
 *
 * 相同项目的多工具/多路径来源合并为一个项目块，但每个物理来源仍逐项展示工具、关系和路径。右键
 * 菜单绑定具体来源，提供与项目发现弹窗一致的查看、中央对比和打开文件夹动作；对比仅在中央 ACTIVE
 * 可用时启用。这里不读取订阅，不能把“项目发现”表述为已经部署。
 */
@Composable
private fun RuleProjectDetails(
    references: List<RuleProjectReference>,
    centralActive: Boolean,
    enabled: Boolean,
    onOpenFolder: (RuleOccurrence) -> Unit,
    onView: (RuleOccurrence) -> Unit,
    onCompareWithCentral: (RuleOccurrence) -> Unit,
    onRemoveProjectRule: (RuleProjectReference) -> Unit,
    modifier: Modifier,
) {
    if (references.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                "项目扫描中尚未发现与此中央 Rule 关联的来源。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
        }
        return
    }
    var selectedProjectId by remember(references) { mutableStateOf<String?>(null) }
    LazyColumn(modifier) {
        references.groupBy { it.occurrence.projectId }.values.forEach { projectReferences ->
            val first = projectReferences.first().occurrence
            item(key = first.projectId) {
                AppContextMenuArea(
                    key = first.projectId,
                    enabled = enabled,
                    onOpen = { selectedProjectId = first.projectId },
                    items = {
                        buildList {
                            add(
                            AppContextMenuItem(
                                id = "view",
                                label = "查看",
                                children = ruleProjectSourceMenuItems(projectReferences, "view", onView),
                            ))
                            add(
                            AppContextMenuItem(
                                id = "compare",
                                label = "对比中央制品库",
                                enabled = centralActive,
                                children = ruleProjectSourceMenuItems(projectReferences, "compare", onCompareWithCentral),
                            ))
                            add(
                            AppContextMenuItem(
                                id = "open-folder",
                                label = "打开文件夹",
                                children = ruleProjectSourceMenuItems(projectReferences, "open", onOpenFolder),
                            ))
                            add(
                                AppContextMenuItem(
                                    id = "remove-project",
                                    label = "移除 Rule（项目级）",
                                    tone = AppContextMenuTone.DANGER,
                                    children = projectReferences.mapIndexed { index, reference ->
                                        AppContextMenuItem(
                                            id = "remove-project-${reference.occurrence.tool.name}-$index",
                                            label = "${reference.occurrence.tool.displayName} · ${reference.occurrence.sourcePath.fileName}",
                                            tone = AppContextMenuTone.DANGER,
                                            onClick = { onRemoveProjectRule(reference) },
                                        )
                                    },
                                ),
                            )
                        }
                    },
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                if (selectedProjectId == first.projectId) RuleSelectedBackground else Color.Transparent,
                                RoundedCornerShape(6.dp),
                            )
                            .clickable { selectedProjectId = first.projectId }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(first.projectName, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        projectReferences.forEach { reference ->
                            val occurrence = reference.occurrence
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(occurrence.tool.displayName, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp)
                                Text(
                                    ruleProjectRelationLabel(reference.state),
                                    color = ruleProjectRelationColor(reference.state),
                                    fontSize = 11.sp,
                                )
                            }
                            Text(
                                occurrence.sourcePath.toString(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            reference.occurrence.warnings.forEach { warning ->
                                Text("• $warning", color = RuleWarning, fontSize = AppTextSize.micro)
                            }
                        }
                    }
                }
                HorizontalDivider(color = Color(0xFFF1F5F9))
            }
        }
    }
}

/** 为右键二级菜单生成稳定且可辨识的物理来源标签；点击仍传递完整强类型引用。 */
private fun ruleProjectSourceMenuItems(
    references: List<RuleProjectReference>,
    actionId: String,
    onClick: (RuleOccurrence) -> Unit,
): List<AppContextMenuItem> = references.mapIndexed { index, reference ->
    val occurrence = reference.occurrence
    AppContextMenuItem(
        id = "$actionId-${occurrence.tool.name}-$index",
        label = "${occurrence.tool.displayName} · ${occurrence.sourcePath.fileName}",
        onClick = { onClick(occurrence) },
    )
}

/**
 * 返回与中央 Rule 同名的用户级物理来源。
 *
 * 用户级 Rule 不跨工具猜测正文等价性；这里只建立右键候选，实际对比或移除仍由应用服务重新扫描并
 * 复核完整路径、工具集合和内容指纹。空快照或中央名称不匹配时返回空列表。
 */
internal fun userRuleSourcesForItem(
    item: ManagedRuleLibraryItem,
    snapshot: UserEnvironmentScanResult?,
): List<UserConfigurationArtifact> = snapshot?.artifacts.orEmpty()
    .asSequence()
    .filter { source ->
        source.type == ArtifactType.RULE &&
            source.name.trim().lowercase(Locale.ROOT) == item.artifact.normalizedName
    }
    .sortedWith(
        compareBy<UserConfigurationArtifact> { source -> source.tools.minOfOrNull(ToolType::ordinal) ?: Int.MAX_VALUE }
            .thenBy { source -> source.path.toString().lowercase(Locale.ROOT) },
    )
    .toList()

/** 为用户级 Rule 右键二级菜单生成可辨识标签；点击始终携带完整扫描来源。 */
private fun ruleUserSourceMenuItems(
    sources: List<UserConfigurationArtifact>,
    actionId: String,
    onClick: (UserConfigurationArtifact) -> Unit,
    danger: Boolean = false,
): List<AppContextMenuItem> = sources.mapIndexed { index, source ->
    AppContextMenuItem(
        id = "$actionId-$index",
        label = "${source.tools.sortedBy(ToolType::ordinal).joinToString(" / ") { it.displayName }} · ${source.path.fileName}",
        tone = if (danger) AppContextMenuTone.DANGER else AppContextMenuTone.NORMAL,
        onClick = { onClick(source) },
    )
}

/** 项目来源相对中央 Rule 的用户可读关系。 */
private fun ruleProjectRelationLabel(state: DiscoveredRuleLibraryState): String = when (state) {
    DiscoveredRuleLibraryState.SAME_AS_CENTRAL -> "与中央一致"
    DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL -> "内容不同"
    DiscoveredRuleLibraryState.CENTRAL_INACTIVE -> "中央已停用"
    DiscoveredRuleLibraryState.NOT_IMPORTED -> "未关联中央"
}

/** Rule 项目关系颜色只用于快速扫描，文字始终保留完整状态。 */
@Composable
private fun ruleProjectRelationColor(state: DiscoveredRuleLibraryState): Color = when (state) {
    DiscoveredRuleLibraryState.SAME_AS_CENTRAL -> RuleSuccess
    DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL,
    DiscoveredRuleLibraryState.CENTRAL_INACTIVE,
    -> RuleWarning
    DiscoveredRuleLibraryState.NOT_IMPORTED -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 右侧详情页签；部署状态统一在同步中心查看，避免制品详情重复维护实时规划视图。 */
private enum class RuleDetailTab(val displayName: String) {
    CONTENT("内容"),
    VERSIONS("版本"),
    PROJECTS("项目"),
}

/** 两列元数据行；值允许换行但保持标签列固定宽度。 */
@Composable
private fun RuleMetadataLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.width(76.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.weight(1f), fontSize = 11.sp)
    }
}

/**
 * SHA-256 与其它 Rule 元数据使用同一紧凑行，不再额外创建提示卡片占用内容预览空间。
 * Hash 在可用宽度内省略显示，但“复制”始终写入完整 64 位值。
 */
@Composable
private fun RuleShaMetadataLine(hash: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "当前 SHA-256",
            modifier = Modifier.width(76.dp),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            hash ?: "—",
            modifier = Modifier.weight(1f),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // TextButton 带有较大的默认最小触控高度，会单独撑高 SHA 行；这里使用与元数据文字同高的
        // 紧凑文字操作，让 Rule 类型、适用工具和 SHA-256 保持完全一致的行距。
        Text(
            text = "复制",
            modifier = Modifier
                .padding(start = 8.dp)
                .clickable(enabled = hash != null) { hash?.let(::copyToClipboard) },
            fontSize = 10.sp,
            color = if (hash == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * Rule 新建/导入/编辑对话框。
 *
 * 对话框采用“左侧目标配置、右侧正文”的双栏工作区，避免 Cursor 条件字段挤占正文编辑空间；左栏可
 * 独立滚动，关键概念通过不占布局高度的悬停说明按需展示。原始 MDC 把 Cursor 作为不可取消的权威来源目标，
 * 但允许额外投影到 Codex/Claude；其 frontmatter 仍直接编辑源码。对话框不直接访问文件或数据库，
 * 保存由父页面统一执行。
 */
@Composable
private fun ManagedRuleEditorDialog(
    initial: ManagedRuleDraft,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onSave: (ManagedRuleDraft) -> Unit,
) {
    // 空字符串是用户明确选择“使用 Rule 文件名”的有效状态，不能在 UI 初始化时提前填成默认值；
    // 真正的回退由生产快照编解码器统一完成，预览、规划和执行因此共享同一结果。
    var routingTitle by remember(initial) { mutableStateOf(initial.routingTitle) }
    var routingHeadingLevel by remember(initial) { mutableStateOf(initial.routingHeadingLevel) }
    var routingSummary by remember(initial) { mutableStateOf(initial.routingSummary) }
    var applicationScope by remember(initial) { mutableStateOf(initial.applicationScope) }
    var content by remember(initial) { mutableStateOf(initial.content) }
    var supportedTools by remember(initial) { mutableStateOf(initial.supportedTools) }
    var targetFileStem by remember(initial) {
        mutableStateOf(
            initial.targetFileStem
                ?: initial.cursorSettings?.fileName?.substringBeforeLast('.')
                ?: initial.claudeSettings?.fileName?.substringBeforeLast('.')
                ?: "custom-rule",
        )
    }
    var cursorDescription by remember(initial) { mutableStateOf(initial.cursorSettings?.description ?: "") }
    var cursorGlobs by remember(initial) { mutableStateOf(initial.cursorSettings?.globs?.joinToString("\n") ?: "") }
    var claudePaths by remember(initial) { mutableStateOf(initial.claudeSettings?.paths?.joinToString("\n") ?: "") }
    var cursorApplicationMode by remember(initial) {
        mutableStateOf(initial.cursorSettings?.applicationMode ?: CursorRuleApplicationMode.MANUAL)
    }
    var workspaceMode by remember(initial) { mutableStateOf(RuleEditorWorkspaceMode.EDIT) }
    var selectedConfigTool by remember(initial) {
        mutableStateOf(ToolType.entries.firstOrNull(initial.supportedTools::contains) ?: ToolType.CODEX)
    }
    var selectedPreviewTool by remember(initial) {
        mutableStateOf(ToolType.entries.firstOrNull(initial.supportedTools::contains) ?: ToolType.CODEX)
    }
    // 使用说明属于当前编辑会话的纯 UI 状态；关闭说明框或主编辑框都不会修改草稿、Revision 或项目文件。
    var showRuleGuide by remember(initial) { mutableStateOf(false) }
    val rawMdc = initial.kind == ManagedRuleKind.CURSOR_MDC
    val inheritedMdcSummary = remember(rawMdc, content) {
        if (rawMdc) cursorMdcIntelligentDescription(content) else null
    }
    // 原始 MDC 处于智能应用模式时，description 是 Cursor 与 Codex 可以共享的同一条路由说明。
    // 这里实时派生，确保用户编辑 frontmatter 后预览、保存和最终同步不会继续使用旧导入值。
    val effectiveRoutingSummary = inheritedMdcSummary ?: routingSummary
    val cursorTargetError = if (!rawMdc && ToolType.CURSOR in supportedTools) {
        when {
            else -> when (cursorApplicationMode) {
            CursorRuleApplicationMode.INTELLIGENT -> "请填写 Cursor description".takeIf { cursorDescription.isBlank() }
            CursorRuleApplicationMode.SPECIFIC_FILES -> "请至少填写一个 Cursor glob".takeIf {
                parseCursorGlobInput(cursorGlobs).isEmpty()
            }
            CursorRuleApplicationMode.ALWAYS,
            CursorRuleApplicationMode.MANUAL,
            -> null
                }
        }
    } else null
    val saveError = when {
        targetFileStem.isBlank() -> "请填写 Rule 名称"
        !Regex("[a-z0-9][a-z0-9._-]*").matches(targetFileStem) -> "Rule 名称只能包含小写字母、数字、点、短横线和下划线"
        supportedTools.isEmpty() -> "请至少选择一个目标工具"
        routingTitle.isNotBlank() && (routingTitle.contains('\n') || routingTitle.contains('\r')) ->
            "AGENTS 引用标题不能换行"
        routingTitle.trim().length > 120 -> "AGENTS 引用标题不能超过 120 个字符"
        effectiveRoutingSummary.length > 500 -> "适用场景概要不能超过 500 个字符"
        content.isBlank() -> "请填写 Rule 内容"
        else -> cursorTargetError
    }
    val draftCursorSettings = if (!rawMdc && ToolType.CURSOR in supportedTools && cursorTargetError == null) {
        cursorApplicationMode.createSettings(
            fileName = "$targetFileStem.mdc",
            description = cursorDescription,
            globs = parseCursorGlobInput(cursorGlobs),
        )
    } else null
    val currentDraft = initial.copy(
        // 用户界面只暴露“Rule 名称”作为 Rule 的稳定身份；内部 title 仍用于既有数据库元数据、
        // 搜索排序和操作提示，因此保存草稿时直接镜像 Rule 名称，避免出现两套可漂移的名称。
        title = targetFileStem,
        content = content,
        // 原始 MDC 的 Cursor 来源目标不可取消；其它目标完全采用用户当前选择。
        supportedTools = if (rawMdc) supportedTools + ToolType.CURSOR else supportedTools,
        cursorSettings = draftCursorSettings,
        claudeSettings = if (!rawMdc && ToolType.CLAUDE in supportedTools) {
            ManagedClaudeSettings(
                fileName = "$targetFileStem.md",
                paths = parseCursorGlobInput(claudePaths),
            )
        } else null,
        targetFileStem = targetFileStem,
        routingTitle = routingTitle,
        routingHeadingLevel = routingHeadingLevel,
        routingSummary = effectiveRoutingSummary,
        applicationScope = applicationScope,
    )
    val previews = remember(currentDraft, saveError) {
        if (saveError == null) runCatching { ruleEditorTargetPreviews(currentDraft) }.getOrElse { emptyList() }
        else emptyList()
    }
    LaunchedEffect(supportedTools) {
        // 关闭当前预览工具后切到第一个仍启用目标，避免右侧停留在已不再生成的过期结果。
        if (selectedPreviewTool !in supportedTools) {
            selectedPreviewTool = ToolType.entries.firstOrNull(supportedTools::contains) ?: ToolType.CODEX
        }
        if (selectedConfigTool !in supportedTools) {
            selectedConfigTool = ToolType.entries.firstOrNull(supportedTools::contains) ?: ToolType.CODEX
        }
    }

    DialogWindow(
        onCloseRequest = onDismiss,
        title = if (initial.artifactId == null) "新增 Rule" else "编辑 Rule 并创建版本",
        state = rememberDialogState(width = 1120.dp, height = 760.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (initial.artifactId == null) "新增 Rule" else "编辑 Rule",
                                fontSize = AppTextSize.sectionTitle,
                                fontWeight = FontWeight.Bold,
                            )
                            RuleEditorGuideButton(
                                opened = showRuleGuide,
                                onClick = { showRuleGuide = true },
                                modifier = Modifier.padding(start = 7.dp),
                            )
                        }
                        Text(
                            if (initial.artifactId == null) {
                                "配置适用目标并维护规则内容"
                            } else {
                                "保存后创建新 Revision；内容未变化时复用现有版本"
                            },
                            fontSize = AppTextSize.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        initial.kind.displayName,
                        fontSize = AppTextSize.body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = RulePanelBorder)

                // 配置与正文分栏后各自拥有稳定空间：左侧复杂设置可以独立滚动，右侧编辑器不会再被
                // Cursor 条件字段挤压。分隔线只是工作区边界，不额外制造嵌套卡片。
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight()
                            .padding(end = 8.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        RuleEditorSectionHeader(
                            title = "Rule 名称",
                            helpText = "Rule 名称是中央 Rule 的稳定身份，也是三端目标文件的共同主体；Codex AGENTS 中面向人的标题可在 Codex 配置中独立填写。",
                        )
                        RuleCompactTextField(
                            value = targetFileStem,
                            onValueChange = { targetFileStem = it.trim().lowercase(Locale.ROOT) },
                            label = "Rule 名称",
                            singleLine = true,
                            isError = saveError?.startsWith("Rule 名称") == true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "输出：$targetFileStem.md / $targetFileStem.mdc",
                            fontSize = AppTextSize.micro,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider(color = RulePanelBorder)
                        RuleEditorSectionHeader(
                            title = "输出目标",
                            helpText = "勾选要生成的工具格式，点击工具行切换下方配置。每个目标拥有独立协议参数；以后增加其它 AI Agent 时也会作为新的目标页出现。",
                        )
                        RuleEditorToolHeader(
                            toolName = "Codex",
                            targetSummary =
                                "${RuleTargetPathPolicy.codexGuidanceRelativePath(targetFileStem)} + AGENTS.md 引用",
                            selected = ToolType.CODEX in supportedTools,
                            active = selectedConfigTool == ToolType.CODEX,
                            onActivate = { selectedConfigTool = ToolType.CODEX },
                            onSelectedChanged = { checked ->
                                supportedTools = if (checked) supportedTools + ToolType.CODEX else supportedTools - ToolType.CODEX
                                if (checked) selectedConfigTool = ToolType.CODEX
                            },
                            helpText = "Codex 正文保存为独立 Guidance 文件，AGENTS.md 只维护标题、概要和引用。下方应用范围决定是否额外要求相关任务必须读取该 Guidance。",
                        )
                        if (ToolType.CODEX in supportedTools && selectedConfigTool == ToolType.CODEX) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                RuleHeadingLevelMenu(
                                    selected = routingHeadingLevel,
                                    onSelected = { routingHeadingLevel = it },
                                    modifier = Modifier.width(104.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    RuleCompactTextField(
                                        value = routingTitle,
                                        onValueChange = { routingTitle = it },
                                        label = "AGENTS 引用标题（可选）",
                                        placeholder = targetFileStem,
                                        isError = routingTitle.trim().length > 120 ||
                                            (routingTitle.isNotBlank() &&
                                                (routingTitle.contains('\n') || routingTitle.contains('\r'))),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        if (routingTitle.isBlank()) {
                                            "留空时使用 Rule 文件名：$targetFileStem"
                                        } else {
                                            "${routingHeadingLevel.displayName} · ${routingTitle.length}/120"
                                        },
                                        fontSize = AppTextSize.micro,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            RuleCompactTextField(
                                value = effectiveRoutingSummary,
                                onValueChange = { if (inheritedMdcSummary == null) routingSummary = it },
                                readOnly = inheritedMdcSummary != null,
                                label = if (inheritedMdcSummary != null) {
                                    "AGENTS 引用说明（来自 MDC）"
                                } else {
                                    "AGENTS 引用说明（可选）"
                                },
                                isError = effectiveRoutingSummary.length > 500,
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                if (inheritedMdcSummary != null) {
                                    "复用 Cursor 智能应用 description；请在右侧 MDC 源码中修改"
                                } else {
                                    "仅用于 Codex 判断何时读取该 Guidance · ${effectiveRoutingSummary.length}/500"
                                },
                                fontSize = AppTextSize.micro,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "应用范围",
                                    modifier = Modifier.weight(1f),
                                    fontSize = AppTextSize.micro,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                RuleApplicationScope.entries.forEach { scope ->
                                    RuleEditorSegmentedChoice(
                                        label = scope.displayName,
                                        selected = applicationScope == scope,
                                        onClick = { applicationScope = scope },
                                    )
                                }
                            }
                            Text(
                                if (applicationScope == RuleApplicationScope.REQUIRED) {
                                    "处理相关任务前必须读取 Guidance"
                                } else {
                                    "登记引用，由上下文按需使用"
                                },
                                fontSize = AppTextSize.micro,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        HorizontalDivider(color = RulePanelBorder)
                        RuleEditorToolHeader(
                            toolName = "Cursor",
                            targetSummary = if (rawMdc) "来源 MDC · 原文写回" else ".cursor/rules/$targetFileStem.mdc",
                            selected = ToolType.CURSOR in supportedTools,
                            active = selectedConfigTool == ToolType.CURSOR,
                            onActivate = { selectedConfigTool = ToolType.CURSOR },
                            enabled = !rawMdc,
                            onSelectedChanged = { checked ->
                                supportedTools = if (checked) supportedTools + ToolType.CURSOR else supportedTools - ToolType.CURSOR
                                if (checked) selectedConfigTool = ToolType.CURSOR
                            },
                            helpText = if (rawMdc) {
                                "Cursor 是该原始 MDC 的来源目标，不能取消；同工具写回保持原文，投影到其它工具时才转换正文和可兼容作用域。"
                            } else {
                                "Cursor 使用项目 `.cursor/rules` 下的 MDC。需要配置文件名和一种加载模式；这里不写 Cursor 用户级 Rules。"
                            },
                        )
                        if (!rawMdc && ToolType.CURSOR in supportedTools && selectedConfigTool == ToolType.CURSOR) {
                            RuleCursorApplicationModeMenu(
                                selected = cursorApplicationMode,
                                onSelected = { cursorApplicationMode = it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "${cursorApplicationMode.explanation}；四种模式互斥。",
                                fontSize = AppTextSize.micro,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (cursorApplicationMode == CursorRuleApplicationMode.INTELLIGENT) {
                                RuleCompactTextField(
                                    value = cursorDescription,
                                    onValueChange = { cursorDescription = it },
                                    label = "触发说明（description）",
                                    isError = cursorDescription.isBlank(),
                                    maxLines = 3,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    "说明何时应加载这条 Rule",
                                    fontSize = AppTextSize.micro,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (cursorApplicationMode == CursorRuleApplicationMode.SPECIFIC_FILES) {
                                RuleCompactTextField(
                                    value = cursorGlobs,
                                    onValueChange = { cursorGlobs = it },
                                    label = "文件范围（globs）",
                                    isError = parseCursorGlobInput(cursorGlobs).isEmpty(),
                                    maxLines = 3,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    "逗号或换行分隔，例如 **/*.kt",
                                    fontSize = AppTextSize.micro,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        HorizontalDivider(color = RulePanelBorder)
                        RuleEditorToolHeader(
                            toolName = "Claude Code",
                            targetSummary = if (rawMdc) ".claude/rules/$targetFileStem.md" else ".claude/rules/$targetFileStem.md",
                            selected = ToolType.CLAUDE in supportedTools,
                            active = selectedConfigTool == ToolType.CLAUDE,
                            onActivate = { selectedConfigTool = ToolType.CLAUDE },
                            onSelectedChanged = { checked ->
                                supportedTools = if (checked) supportedTools + ToolType.CLAUDE else supportedTools - ToolType.CLAUDE
                                if (checked) selectedConfigTool = ToolType.CLAUDE
                            },
                            helpText = if (rawMdc) {
                                "原始 Cursor MDC 会转换成 Claude 独立规则文件，文件名根据中央制品标题安全生成，globs 会近似映射为 paths。"
                            } else {
                                "Claude Code 会递归发现 `.claude/rules/**/*.md`，无需在 CLAUDE.md 中声明。paths 为空时启动即加载，填写后只在读取匹配文件时加载。"
                            },
                        )
                        if (!rawMdc && ToolType.CLAUDE in supportedTools && selectedConfigTool == ToolType.CLAUDE) {
                            RuleCompactTextField(
                                value = claudePaths,
                                onValueChange = { claudePaths = it },
                                label = "文件范围（paths，可选）",
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "逗号或换行分隔；留空表示始终加载",
                                fontSize = AppTextSize.micro,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (supportedTools.isEmpty()) {
                            Text(
                                "至少启用一个目标工具",
                                fontSize = AppTextSize.micro,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    Box(Modifier.width(1.dp).fillMaxHeight().background(RulePanelBorder))

                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (workspaceMode == RuleEditorWorkspaceMode.EDIT) {
                                    if (rawMdc) "MDC 完整源码" else "规则内容"
                                } else {
                                    "目标文件预览"
                                },
                                modifier = Modifier.weight(1f),
                                fontSize = AppTextSize.body,
                                fontWeight = FontWeight.SemiBold,
                            )
                            RuleEditorWorkspaceMode.entries.forEach { mode ->
                                RuleEditorSegmentedChoice(
                                    label = mode.displayName,
                                    selected = workspaceMode == mode,
                                    onClick = { workspaceMode = mode },
                                )
                            }
                        }
                        if (workspaceMode == RuleEditorWorkspaceMode.EDIT) {
                            Text(
                                if (rawMdc) {
                                    "包含 YAML frontmatter 与 Markdown 正文，按 UTF-8 原样保存"
                                } else {
                                    "跨工具共享的 Markdown 正文；各工具专属包装由左侧配置生成"
                                },
                                fontSize = AppTextSize.micro,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = content,
                                onValueChange = { content = it },
                                label = { Text(if (rawMdc) "MDC 源码" else "Markdown 正文") },
                                isError = content.isBlank(),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                        } else {
                            val selectedPreview = previews.firstOrNull { it.tool == selectedPreviewTool }
                                ?: previews.firstOrNull()
                            if (saveError != null) {
                                Text(
                                    "完善左侧配置和规则内容后即可生成预览：$saveError",
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = AppTextSize.caption,
                                )
                            } else if (selectedPreview == null) {
                                Text(
                                    "当前草稿无法生成预览，请检查 Rule 源码或目标配置。",
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = AppTextSize.caption,
                                )
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    previews.forEach { preview ->
                                        RuleEditorSegmentedChoice(
                                            label = preview.tool.displayName,
                                            selected = selectedPreview.tool == preview.tool,
                                            onClick = { selectedPreviewTool = preview.tool },
                                        )
                                    }
                                }
                                if (selectedPreview.tool == ToolType.CODEX) {
                                    // Codex 的两个协议文件同时可见：AGENTS 引用在上、真实 Guidance 正文在下。
                                    // 引用片段通常很短，因此只分配 35%；正文获得 65%，两块仍保持独立滚动。
                                    Column(
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        RuleEditorPreviewFilePane(
                                            file = selectedPreview.files.first(),
                                            modifier = Modifier.weight(RuleCodexAgentsPreviewWeight),
                                        )
                                        RuleEditorPreviewFilePane(
                                            file = selectedPreview.files.last(),
                                            modifier = Modifier.weight(RuleCodexGuidancePreviewWeight),
                                        )
                                    }
                                } else {
                                    RuleEditorPreviewFilePane(
                                        file = selectedPreview.files.single(),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = RulePanelBorder)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        saveError.orEmpty(),
                        modifier = Modifier.weight(1f),
                        fontSize = AppTextSize.caption,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = onDismiss, enabled = !isBusy) { Text("取消") }
                    Button(
                        enabled = !isBusy && saveError == null,
                        onClick = {
                            onSave(currentDraft)
                        },
                    ) { Text("保存并生效") }
                }
            }
        }
    }
    if (showRuleGuide) {
        RuleEditorGuideDialog(onDismiss = { showRuleGuide = false })
    }
}

/**
 * Rule 新增/编辑标题右侧的操作手册入口。
 *
 * 按钮使用持久悬停提示帮助用户识别用途；点击只打开只读说明窗口，不触发草稿校验、保存、规划或
 * 文件访问。`opened` 仅用于在说明窗口显示期间保留清晰的选中反馈。
 *
 * @param opened 使用说明窗口当前是否打开。
 * @param onClick 用户点击入口时的无副作用回调。
 * @param modifier 调用方用于把入口紧邻标题放置的布局约束。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorGuideButton(
    opened: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text("Rule 使用说明", fontSize = AppTextSize.caption) } },
        state = rememberTooltipState(isPersistent = true),
        modifier = modifier,
    ) {
        Surface(
            modifier = Modifier.size(24.dp).clickable(onClick = onClick),
            shape = CircleShape,
            color = if (opened) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "?",
                    fontSize = AppTextSize.body,
                    fontWeight = FontWeight.Bold,
                    color = if (opened) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Rule 新增、编辑操作手册与三端 Guidance Rule 说明窗口。
 *
 * 文案依据项目的 Cursor/Codex/Claude 协议对照基线，并结合当前 Rule 编辑器的真实操作顺序编写。
 * 窗口只呈现固定说明，不读取当前草稿正文、项目文件或用户目录，也不提供保存和同步入口。
 *
 * @param onDismiss 关闭说明窗口的回调，不改变父编辑窗口中的任何字段。
 */
@Composable
private fun RuleEditorGuideDialog(onDismiss: () -> Unit) {
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "Rule 使用说明",
        state = rememberDialogState(width = 760.dp, height = 620.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Rule 使用说明", fontSize = AppTextSize.sectionTitle, fontWeight = FontWeight.Bold)
                        Text(
                            "3 步完成配置 · 三端官方加载方式",
                            fontSize = AppTextSize.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            "Rule 是持续提供给 AI 的项目指令。保存只更新中央 Revision；同步中心执行后才写入项目。",
                            modifier = Modifier.padding(10.dp),
                            fontSize = AppTextSize.body,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    RuleGuideStepSection(
                        title = "操作流程",
                        steps = listOf(
                            "配置：填写名称和正文，选择目标工具及加载方式。编辑 MDC 导入项时可直接修改完整源码。",
                            "预览：逐工具核对目标路径和生成内容；Codex 上方为 AGENTS.md 引用，下方为 Guidance 正文。",
                            "保存与同步：保存创建或复用 Revision，不写项目；再到同步中心检查计划并执行。",
                        ),
                    )
                    RuleGuideToolSection(
                        toolName = "Cursor",
                        target = ".cursor/rules/<rule-name>.mdc",
                        descriptions = listOf(
                            "官方：Project Rule 使用 `.mdc`，内容生效时加入 Agent 上下文。",
                            "官方：四种互斥模式为始终加载、按 description 智能加载、按 globs 匹配文件加载、通过 `@ruleName` 手动加载。",
                            "本工具：管理项目级 MDC；不伪造 Cursor User Rule 文件路径。",
                        ),
                        officialUrl = "https://cursor.com/docs/rules",
                    )
                    RuleGuideToolSection(
                        toolName = "Codex",
                        target =
                            "${RuleTargetPathPolicy.codexGuidanceRelativePath("<rule-name>")} + AGENTS.md 受管引用",
                        descriptions = listOf(
                            "官方：Codex 启动时加载 AGENTS.md 指令链；先用户级，再从项目根到当前目录，越近的指令越具体。修改后需新会话生效。",
                            "本工具：正文保存为 Guidance，AGENTS.md 只维护标题、说明和引用。",
                            "注意：`.codex/rules/*.rules` 是命令执行策略，不是这里的 Guidance Rule。",
                        ),
                        officialUrl = "https://learn.chatgpt.com/docs/agent-configuration/agents-md",
                    )
                    RuleGuideToolSection(
                        toolName = "Claude Code Rule",
                        target = ".claude/rules/<rule-name>.md",
                        descriptions = listOf(
                            "官方：`.claude/rules/**/*.md` 会递归发现；无 `paths` 时启动即加载，有 `paths` 时读取匹配文件后加载。",
                            "官方：Claude Code 原生读取 CLAUDE.md；要共用 AGENTS.md，需在 CLAUDE.md 中显式导入。",
                            "本工具：生成项目级独立 Rule 文件，不整体覆盖 CLAUDE.md。",
                        ),
                        officialUrl = "https://code.claude.com/docs/en/memory#organize-rules-with-claude-rules",
                    )
                }
            }
        }
    }
}

/**
 * 使用说明中的编号操作流程。
 *
 * @param title 流程标题，例如新增或编辑。
 * @param steps 已按真实界面顺序排列的操作步骤；调用方必须提供至少一项。
 */
@Composable
private fun RuleGuideStepSection(title: String, steps: List<String>) {
    require(steps.isNotEmpty()) { "Rule 操作手册步骤不能为空" }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, fontSize = AppTextSize.bodyEmphasis, fontWeight = FontWeight.SemiBold)
        steps.forEachIndexed { index, step ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(
                    "${index + 1}.",
                    modifier = Modifier.width(26.dp),
                    fontSize = AppTextSize.body,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    step,
                    modifier = Modifier.weight(1f),
                    fontSize = AppTextSize.body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 使用说明中的单工具 Guidance Rule 卡片。
 *
 * @param toolName 工具及 Rule 类型名称。
 * @param target 当前产品实际生成或局部维护的项目目标。
 * @param descriptions 精简后的官方加载语义与本工具边界；调用方必须提供至少一项。
 * @param officialUrl 对应厂商的官方 Rule 文档；只在用户明确点击时交给系统浏览器。
 */
@Composable
private fun RuleGuideToolSection(
    toolName: String,
    target: String,
    descriptions: List<String>,
    officialUrl: String,
) {
    require(descriptions.isNotEmpty()) { "Rule 工具说明不能为空" }
    require(officialUrl.startsWith("https://")) { "Rule 官方文档必须使用 HTTPS" }
    val uriHandler = LocalUriHandler.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    toolName,
                    modifier = Modifier.weight(1f),
                    fontSize = AppTextSize.bodyEmphasis,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(
                    // 打开外部浏览器是唯一副作用，且仅发生在用户明确点击官方链接后；失败不影响编辑草稿。
                    onClick = { runCatching { uriHandler.openUri(officialUrl) } },
                ) {
                    Text("官方文档 ↗", fontSize = AppTextSize.caption)
                }
            }
            Text(
                target,
                fontSize = AppTextSize.micro,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
            )
            descriptions.forEach { description ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text("•", modifier = Modifier.width(18.dp), fontSize = AppTextSize.body)
                    Text(
                        description,
                        modifier = Modifier.weight(1f),
                        fontSize = AppTextSize.body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Rule 编辑器中的单文件只读预览块。
 *
 * Codex 上下预览与 Cursor/Claude 单文件预览共用该组件，确保目标路径、协议说明和等宽正文的字号、
 * 边框及滚动行为一致。正文只来自当前内存草稿，不读取或伪造项目现场文件。
 *
 * @param file 当前协议生成的文件或共享容器片段。
 * @param modifier 调用方分配的剩余高度；Codex 为上下两个块各分配一半。
 */
@Composable
private fun RuleEditorPreviewFilePane(file: RuleEditorPreviewFile, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                file.relativePath,
                modifier = Modifier.weight(1f),
                fontSize = AppTextSize.micro,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                file.note,
                modifier = Modifier.weight(1.6f),
                fontSize = AppTextSize.micro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedTextField(
            value = file.content,
            onValueChange = {},
            readOnly = true,
            label = { Text("生成内容") },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
    }
}

/**
 * 单个目标工具的紧凑配置标题。
 *
 * 复选框、目标路径摘要和工具说明保持在同一视觉分区，用户无需先在通用列表启用工具，再到其它位置
 * 寻找对应参数。禁用状态用于原始 MDC 的 Cursor 来源目标，此时仍展示说明但不允许取消。
 *
 * @param toolName 工具展示名。
 * @param targetSummary 该工具当前采用的项目目标路径或容器协议。
 * @param selected 是否生成该工具目标。
 * @param active 当前是否正在编辑该工具配置；与是否生成目标相互独立。
 * @param enabled 是否允许用户切换；false 表示来源协议强制启用。
 * @param onActivate 用户点击工具行时切换配置页，不改变是否生成目标。
 * @param onSelectedChanged 用户切换后的新状态。
 * @param helpText 该工具同步语义的按需说明。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorToolHeader(
    toolName: String,
    targetSummary: String,
    selected: Boolean,
    active: Boolean,
    enabled: Boolean = true,
    onActivate: () -> Unit,
    onSelectedChanged: (Boolean) -> Unit,
    helpText: String,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(
                if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                RoundedCornerShape(4.dp),
            )
            .clickable(onClick = onActivate)
            .padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = selected,
            enabled = enabled,
            onCheckedChange = onSelectedChanged,
            modifier = Modifier.size(24.dp),
        )
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(toolName, fontSize = AppTextSize.caption, fontWeight = FontWeight.SemiBold)
            Text(
                targetSummary,
                fontSize = AppTextSize.micro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        RuleEditorHelpTip(helpText)
    }
}

/** 编辑/预览和目标工具切换使用同一组紧凑分段按钮，避免大号按钮挤压源码工作区。 */
@Composable
private fun RuleEditorSegmentedChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .padding(start = 4.dp)
            .height(26.dp)
            .clickable(onClick = onClick),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else RulePanelBorder),
        shape = RoundedCornerShape(4.dp),
    ) {
        Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = AppTextSize.micro,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Rule 左侧配置栏专用的紧凑描边输入框。
 *
 * Material `OutlinedTextField` 会为浮动标签和辅助区保留固定高度，直接压缩外层高度会裁切输入文字。
 * 本组件把标签和辅助说明移到输入框外，并使用 [BasicTextField] 控制真实输入区内边距，因此能在不
 * 缩小全局字号的前提下稳定展示完整文字。它只服务左侧协议参数；右侧正文编辑器继续使用标准组件。
 *
 * @param value 当前内存草稿值，可为空。
 * @param onValueChange 输入变更回调；调用方负责业务格式归一化与校验。
 * @param label 显示在边框上方的字段标签。
 * @param modifier 整个“标签 + 输入区”的布局约束。
 * @param placeholder 空值时显示的非持久化占位文字。
 * @param readOnly 是否只读；只读状态仍允许选择文本，不触发文件或数据库写入。
 * @param isError 是否使用主题错误色描边。
 * @param singleLine 是否限制为单行；false 时使用受控多行高度。
 * @param maxLines 多行输入最多参与排版的行数，超过后由输入组件内部滚动。
 */
@Composable
private fun RuleCompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    readOnly: Boolean = false,
    isError: Boolean = false,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else 3,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            fontSize = AppTextSize.micro,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (singleLine) RuleCompactSingleInputHeight else RuleCompactMultilineInputHeight),
            shape = RoundedCornerShape(4.dp),
            color = if (readOnly) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp,
                if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
            ),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                readOnly = readOnly,
                singleLine = singleLine,
                maxLines = maxLines,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurface),
                modifier = Modifier.fillMaxSize(),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = if (singleLine) 0.dp else 6.dp),
                        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
                    ) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                placeholder,
                                fontSize = AppTextSize.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = maxLines,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
            )
        }
    }
}

/**
 * Codex AGENTS 引用标题级别下拉框。
 *
 * 下拉框固定放在可选标题输入左侧，默认值由草稿领域模型提供。选择只修改当前内存草稿；保存后级别
 * 才进入 Rule Revision、AGENTS 条目 Hash 与后续同步计划。
 *
 * @param selected 当前一级、二级或三级标题。
 * @param onSelected 用户选择回调，无文件或数据库副作用。
 * @param modifier 调用方提供的紧凑宽度约束。
 */
@Composable
private fun RuleHeadingLevelMenu(
    selected: RuleRoutingHeadingLevel,
    onSelected: (RuleRoutingHeadingLevel) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("标题级别", fontSize = AppTextSize.micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.fillMaxWidth()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(RuleCompactSingleInputHeight)
                    .clickable { expanded = true },
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(selected.displayName, modifier = Modifier.weight(1f), fontSize = AppTextSize.caption)
                    Text("▾", fontSize = AppTextSize.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                RuleRoutingHeadingLevel.entries.forEach { level ->
                    DropdownMenuItem(
                        text = { Text(level.displayName, fontSize = AppTextSize.caption) },
                        onClick = {
                            expanded = false
                            onSelected(level)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Cursor Rule 加载模式下拉框。
 *
 * 四种官方模式是互斥的单值协议，使用下拉框既准确表达领域约束，也避免四行单选项长期占用左侧
 * 配置高度。该组件只修改内存草稿，不读取或写入项目中的 `.cursor/rules` 文件。
 *
 * @param selected 当前加载模式。
 * @param onSelected 用户确认新模式后的回调，无持久化副作用。
 * @param modifier 调用方提供的宽度约束。
 */
@Composable
private fun RuleCursorApplicationModeMenu(
    selected: CursorRuleApplicationMode,
    onSelected: (CursorRuleApplicationMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Cursor 加载模式", fontSize = AppTextSize.micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.fillMaxWidth()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(RuleCompactSingleInputHeight)
                    .clickable { expanded = true },
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(selected.displayName, modifier = Modifier.weight(1f), fontSize = AppTextSize.caption)
                    Text("▾", fontSize = AppTextSize.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                CursorRuleApplicationMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = { Text(mode.displayName, fontSize = AppTextSize.caption) },
                        onClick = {
                            expanded = false
                            onSelected(mode)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Rule 编辑器分区标题及按需说明按钮。
 *
 * 默认只展示紧凑的问号锚点，完整说明通过悬停浮层显示，不进入测量高度。这样即使用户依次查看多个
 * 工具说明，左栏也不会累积展开块并挤掉真正需要编辑的输入项。
 *
 * @param title 分区标题。
 * @param helpText 面向用户的概念说明，不包含项目内容或敏感信息。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorSectionHeader(title: String, helpText: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            fontSize = AppTextSize.caption,
            fontWeight = FontWeight.SemiBold,
        )
        RuleEditorHelpTip(helpText)
    }
}

/**
 * Rule 编辑器统一的无布局占用帮助提示。
 *
 * 只使用悬停语义，不把说明正文插入左侧滚动列；提示内容是固定产品文案，不读取或展示项目文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorHelpTip(helpText: String) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip {
                Text(
                    helpText,
                    modifier = Modifier.widthIn(max = 320.dp),
                    fontSize = AppTextSize.micro,
                )
            }
        },
        // 帮助正文可能包含多句协议说明，使用持久悬停状态保证鼠标停留期间始终可见。
        state = rememberTooltipState(isPersistent = true),
    ) {
        Surface(
            modifier = Modifier.size(20.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "?",
                    fontSize = AppTextSize.micro,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 解析 Cursor 官方界面接受的逗号分隔 globs，同时兼容本应用旧版“每行一个”的输入习惯。
 *
 * 空白项会被忽略，重复项按首次出现顺序去重；该函数只做界面输入归一化，glob 语法仍交由 Cursor
 * 解释，应用不会自行猜测或扩展匹配表达式。
 */
internal fun parseCursorGlobInput(value: String): List<String> = value
    .split(',', '\n', '\r')
    .map(String::trim)
    .filter(String::isNotEmpty)
    .distinct()

/** Rule 停用/移除确认；明确声明不会删除项目规则文件。 */
@Composable
private fun RuleManagementConfirmationDialog(
    action: RuleManagementAction,
    impact: ArtifactRemovalImpact,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val removal = action == RuleManagementAction.REMOVE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (removal) "确认移除中央 Rule？" else "确认取消 Rule 生效？") },
        text = {
            Text(
                if (removal) {
                    "${impact.artifact.name} 包含 ${impact.revisionCount} 个 Revision、关联 ${impact.subscriptionCount} 个订阅。" +
                        "中央快照将移入回收区，订阅和基线会删除；任何项目中的 MDC、AGENTS.md 或 CLAUDE.md 都不会删除。"
                } else {
                    "将取消 ${impact.artifact.name} 的 ACTIVE Revision 并停用 ${impact.subscriptionCount} 个订阅；" +
                        "历史 Revision 和项目文件继续保留。"
                },
            )
        },
        confirmButton = { Button(onClick = onConfirm) { Text(if (removal) "确认移除" else "确认取消生效") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

/**
 * 使用 Windows/macOS 原生“所有文件”窗口选择单个 Rule 文件。
 *
 * 选择器不按扩展名隐藏文件，从而保留面包屑、地址栏输入和与网页上传一致的可见性；选择后的
 * `prepareAutomaticImport` 仍只接受 `.md`/`.mdc`，未知格式会显示明确错误且不写中央库。
 * 取消选择返回 `null`，不产生错误提示或文件副作用。
 */
private fun chooseRuleFile(title: String): Path? = NativeFileChooser.chooseFile(title = title)

/** 表格只展示便于扫描的 Hash 摘要；右侧详情保留并可复制完整 64 位 SHA-256。 */
private fun summarizeSha256(hash: String): String =
    if (hash.length <= 18) hash else "${hash.take(12)}…${hash.takeLast(4)}"

/**
 * 把完整 SHA-256 写入桌面系统剪贴板。该动作只在用户点击“复制”时发生，不记录 Hash、不访问网络；
 * 桌面环境暂时不可用时由 AWT 抛出的异常被安全忽略，避免破坏详情面板重组。
 */
private fun copyToClipboard(value: String) {
    runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(value), null)
    }
}

/** Revision 状态使用与现有制品库一致的语义色。 */
private fun revisionStatusColor(status: RevisionStatus): Color = when (status) {
    RevisionStatus.ACTIVE -> RuleSuccess
    RevisionStatus.INACTIVE -> RuleWarning
    RevisionStatus.CANDIDATE, RevisionStatus.SUPERSEDED -> Color(0xFF64748B)
}
