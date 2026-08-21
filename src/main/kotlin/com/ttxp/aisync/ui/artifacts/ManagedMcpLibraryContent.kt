package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipAnchorPosition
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.CentralArtifactService
import com.ttxp.aisync.application.CentralUserConfigurationSyncService
import com.ttxp.aisync.application.CentralUserMcpSyncState
import com.ttxp.aisync.application.McpPreviewCliTestResult
import com.ttxp.aisync.application.McpPreviewCliTestService
import com.ttxp.aisync.application.McpPreviewCliTestStatus
import com.ttxp.aisync.application.McpPreviewServerProbeStatus
import com.ttxp.aisync.application.McpProjectScanCacheChange
import com.ttxp.aisync.domain.McpRemovalScope
import com.ttxp.aisync.application.McpScopedRemovalPlan
import com.ttxp.aisync.application.McpScopedRemovalService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.McpTestResultHistoryService
import com.ttxp.aisync.application.McpTestResultRecord
import com.ttxp.aisync.application.McpTestResultTarget
import com.ttxp.aisync.application.McpToolValidationStatus
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.ProjectScanCacheStaleException
import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactRemovalImpact
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.DiscoveredMcpGroup
import com.ttxp.aisync.domain.DiscoveredMcpLibraryState
import com.ttxp.aisync.domain.ManagedMcpLibraryItem
import com.ttxp.aisync.domain.McpCentralArtifactSummary
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpFileImportCandidate
import com.ttxp.aisync.domain.McpEnvFileImportPlan
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.McpDifference
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpServerOccurrence
import com.ttxp.aisync.domain.McpSourceFilePreview
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.SkillVariantLineDiff
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import com.ttxp.aisync.ui.components.AppContextMenuArea
import com.ttxp.aisync.ui.components.AppContextMenuItem
import com.ttxp.aisync.ui.components.AppContextMenuTone
import com.ttxp.aisync.ui.components.CollapseRightDetailButton
import com.ttxp.aisync.ui.components.DEFAULT_RIGHT_DETAIL_FRACTION
import com.ttxp.aisync.ui.components.ResizableHorizontalTable
import com.ttxp.aisync.ui.components.ResizableRightDetailLayout
import com.ttxp.aisync.ui.components.ResizableTableHeaderCell
import com.ttxp.aisync.ui.components.rememberResizableTableColumnState
import com.ttxp.aisync.ui.components.NativeFileChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val McpPanelBorder = Color(0xFFE2E8F0)
/** MCP 列表选中背景统一读取当前主题容器色。 */
private val McpSelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
private val McpSuccess = Color(0xFF166534)
private val McpWarning = Color(0xFFB45309)
private val McpMuted = Color(0xFF64748B)
/** MCP 主表行左右内边距，作为不可拖动宽度参与横向溢出计算。 */
private val McpTableHorizontalPadding = 12.dp
/** 本机测试时间按当前系统时区展示，持久层始终保存 UTC Instant。 */
private val MCP_TEST_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

/** MCP 详情页签；每个页签只展示当前中央 Server 的一个关注面。 */
private enum class McpDetailTab(val displayName: String) {
    CONFIGURATION("配置详情"),
    TEST_RESULTS("测试结果"),
    REVISIONS("版本"),
    PROJECTS("项目"),
}

/** MCP 停用和移除动作；真正执行前必须读取实时影响并二次确认。 */
private enum class McpManagementAction { DEACTIVATE, REMOVE }

/**
 * MCP 主列表“联通状态”列的稳定展示状态。
 *
 * 状态只依据本机保存的协议探测结果，不使用 CLI 配置检查，也不把结构兼容、订阅或部署状态冒充
 * 联通。记录必须绑定当前 ACTIVE Revision 才能显示通过；旧 Revision 结果统一标记过期。
 */
internal enum class McpConnectivityStatus(val displayName: String) {
    CONNECTED("已联通"),
    NOT_CONNECTED("未联通"),
    NOT_EXECUTED("未执行"),
    STALE("结果过期"),
    NOT_TESTED("未测试"),
    INACTIVE("已停用"),
}

/**
 * 计算 MCP 主列表的一行联通状态。
 *
 * 任一目标工具对当前 Revision 完成真实 initialize 即足以证明 Server 联通，因为 Codex、Cursor、
 * Claude 的 CLI 检查与协议探测是独立证据。当前 Revision 有多条结果时优先展示成功；全部协议失败
 * 才显示未联通。只有准备/兼容阶段结果而协议未执行时显示未执行。
 *
 * @param activeRevisionId 当前 ACTIVE Revision ID；制品停用时为空。
 * @param records 该中央 MCP 在当前电脑保存的各目标工具最近结果。
 * @return 可直接用于主列表展示的稳定状态，不执行 IO。
 */
internal fun mcpConnectivityStatus(
    activeRevisionId: String?,
    records: List<McpTestResultRecord>,
): McpConnectivityStatus {
    if (activeRevisionId == null) return McpConnectivityStatus.INACTIVE
    val currentRecords = records.filter { record -> record.revisionId == activeRevisionId }
    return when {
        currentRecords.any(McpTestResultRecord::protocolConnected) -> McpConnectivityStatus.CONNECTED
        currentRecords.any { record -> record.protocolProbeStatus != null } -> McpConnectivityStatus.NOT_CONNECTED
        currentRecords.isNotEmpty() -> McpConnectivityStatus.NOT_EXECUTED
        records.isNotEmpty() -> McpConnectivityStatus.STALE
        else -> McpConnectivityStatus.NOT_TESTED
    }
}

/** 页面一次刷新得到的不可变聚合，确保列表、发现关系与授权统计来自同一批读取。 */
private data class McpLibraryReloadSnapshot(
    val items: List<ManagedMcpLibraryItem>,
    val discoveries: List<DiscoveredMcpGroup>,
    val projectReferences: Map<String, List<McpProjectReference>>,
    val userSyncStates: Map<String, Map<ToolType, CentralUserMcpSyncState>>,
    val testResults: Map<String, List<McpTestResultRecord>>,
    val testResultWarning: String?,
    val userSyncWarning: String?,
)

/**
 * 一次保存前预览会话。
 *
 * 环境变量引用只保存变量名。CLI 测试启动子进程时从当前应用进程环境读取实际值，
 * 不接收编辑器明文，也不把值写入预览正文、测试结果、SQLite 或普通日志。
 */
private data class McpTargetPreviewSession(
    val server: McpServerDefinition,
    val previews: List<McpEditorTargetPreview>,
    /**
     * 从中央主页面打开预览时绑定 ACTIVE Revision；编辑草稿或新建草稿为空，避免把未保存配置的
     * 测试结论归档到中央制品。
     */
    val testResultTarget: McpTestResultTarget? = null,
)

/** 预览窗口的两个一级视图；CLI 测试独立占用整页，确保三个工具结果始终同屏。 */
private enum class McpTargetPreviewMode(val displayName: String) {
    GENERATED_CONFIG("生成预览"),
    CLI_TEST("CLI 测试"),
}

/**
 * 右侧“项目”页签使用的一条项目 MCP 引用。
 *
 * 该模型来自最新项目扫描缓存，不代表已经创建同步订阅或完成部署。保留 [state] 和 [contentHash]
 * 是为了在同一项目存在旧配置或内容变体时如实提示，而不是只凭名称宣称与中央 ACTIVE 一致。
 */
internal data class McpProjectReference(
    val projectId: String,
    val projectName: String,
    val tool: ToolType,
    val sourcePath: Path,
    val state: DiscoveredMcpLibraryState,
    val contentHash: String,
    /** 保留右键动作绑定的完整物理来源，禁止点击后再按项目名猜测或默认取同组第一项。 */
    val occurrence: McpServerOccurrence,
)

/** 区分过期缓存提示来自中央详情页还是“项目发现”弹窗，以便把失败反馈放回用户原来的操作位置。 */
private enum class McpProjectComparisonSurface {
    /** 中央 MCP 右侧“项目”详情页。 */
    DETAIL,

    /** MCP“项目发现”二级弹窗。 */
    DISCOVERY,
}

/**
 * 等待用户确认的单项目扫描刷新请求。
 *
 * 请求只保存重新定位所需的项目 MCP 强类型来源和中央稳定 ID，不保存配置正文或对比结果。确认后必须
 * 重新扫描项目、重新查找 Server 并重新生成 Diff，禁止继续复用确认前的过期 Hash 或解析结果。
 *
 * @property occurrence 触发过期检查的项目、工具、配置路径和 Server 身份。
 * @property centralArtifactId 用户原本要对比的中央 MCP 稳定 ID。
 * @property surface 发起操作的 UI 区域，用于将刷新失败提示返回原处。
 */
private data class PendingMcpProjectRefresh(
    val occurrence: McpServerOccurrence,
    val centralArtifactId: String,
    val surface: McpProjectComparisonSurface,
)

/**
 * 项目发现导入因扫描 Hash 过期而等待确认的单项目刷新请求。
 *
 * 只保存用户点击的强类型来源；确认后重新扫描项目并重新定位 Server，禁止直接复用旧 Hash 导入。
 */
private data class PendingMcpProjectImportRefresh(val occurrence: McpServerOccurrence)

/** 项目发现导入在 dotenv 决策窗口打开期间保存的只读来源与短生命周期值计划。 */
private data class PendingMcpEnvFileDiscoveryImport(
    val occurrence: McpServerOccurrence,
    val plan: McpEnvFileImportPlan,
)

/** 编辑器保存携带绝对 envFile 时，在最终保存前保留的 Server 与逐项决策计划。 */
private data class PendingMcpEnvFileEditorSave(
    val server: McpServerDefinition,
    val artifactId: String?,
    val plan: McpEnvFileImportPlan,
)

/**
 * 右侧项目页签的一次中央对比结果。
 *
 * 该对象只在当前窗口内存中存活；[differences] 已由应用服务重新校验现场后脱敏生成，不包含
 * SecretRef 真实值，也不会写入 SQLite 或日志。
 */
internal data class McpCentralComparisonPresentation(
    val sourceName: String,
    val sourceLabel: String,
    val sourcePath: Path,
    val centralName: String,
    val differences: List<McpDifference>,
    val sourceCanonicalText: String,
    val centralCanonicalText: String,
    /** 窗口与右侧面板文案允许复用同一 Diff 组件展示中央或用户级目标。 */
    val dialogTitle: String = "$sourceName MCP 中央对比",
    val heading: String = "与中央制品库对比",
    val rightScopeLabel: String = "中央：$centralName（ACTIVE）",
    val rightTitle: String = "中央 ACTIVE",
    val rightPath: String = "中央 canonical / mcp.json",
    val directionDescription: String = "来源当前值 → 中央 ACTIVE 值；Literal 可能包含敏感配置，请谨慎复制。",
    val leftTitle: String = "来源当前配置",
)

/**
 * 制品库 MCP 中央管理纵向切片。
 *
 * 页面以中央 Server 为主列表；项目扫描只在用户打开“项目发现”弹窗时展示。所有数据库和文件操作
 * 都在 IO 调度器执行，右侧“同步”只导航到同步中心，不在本页面创建订阅或写项目配置。
 *
 * @param isActive 制品库当前位于 MCP 页签且对用户可见时为 `true`；从其它页面或页签返回时重新查询。
 * @param projectScanCacheRevision 项目扫描缓存失效版本。项目刷新或同步后重扫成功时变化，用于使
 * MCP 页面自己的项目发现列表失效；页面不会直接扫描项目目录。
 * @param centralArtifactRefreshRevision 制品库根页面完成用户级 MCP 导入后递增的刷新版本；用于让
 * 当前保留的 MCP 页面立即看到新中央 Revision，不需要切换页签或重启应用。
 * @param centralUserSyncService 中央到用户级的只读规划服务；主表通过其批量检查 Codex、Cursor、
 * Claude 三个标准用户配置中的单 Server canonical 内容，不执行同步或覆盖。
 * @param userConfigurationCount 当前用户环境中已按逻辑名称聚合的 MCP 数量，仅用于入口提示。
 * @param onUserConfigurationsRequested 打开用户级 MCP 发现窗口；窗口由制品库根页面统一维护，
 * 本页面不会读取或写入用户配置文件。
 * @param onRefreshUserEnvironmentRequested 重新扫描用户级标准配置并更新制品库根页面共享快照；这是
 * 只读操作，不刷新项目文件，也不修改用户或中央配置。异常由本页与其它刷新来源合并展示。
 * @param userEnvironmentSnapshot 制品库根页面最近一次用户环境只读快照；项目右键“对比用户级配置”
 * 只用它绑定候选身份，应用服务仍会在点击时重新验证标准入口并解析实时 Server。
 * @param navigationRequest 项目详情发来的 MCP 定位请求；首次数据加载后会打开项目发现弹窗并预填名称。
 * @param onNavigationRequestConsumed 弹窗打开后回传已消费请求序号，避免保留页面重复触发。
 */
@Composable
fun ManagedMcpLibraryContent(
    service: CentralArtifactService,
    centralUserSyncService: CentralUserConfigurationSyncService,
    removalService: McpScopedRemovalService,
    syncPlanningService: McpSyncPlanningService,
    projectWorkspaceService: ProjectWorkspaceService,
    isActive: Boolean = true,
    projectScanCacheRevision: Long = 0L,
    onProjectScanCacheChanged: () -> Unit,
    centralArtifactRefreshRevision: Long = 0L,
    userConfigurationCount: Int,
    onUserConfigurationsRequested: () -> Unit,
    onRefreshUserEnvironmentRequested: suspend () -> Unit,
    userEnvironmentSnapshot: UserEnvironmentScanResult?,
    navigationRequest: ArtifactLibraryNavigationRequest?,
    onNavigationRequestConsumed: (Long) -> Unit,
    onSyncRequested: (CentralArtifact) -> Unit,
    modifier: Modifier = Modifier,
) {
    var mcps by remember { mutableStateOf<List<ManagedMcpLibraryItem>>(emptyList()) }
    var discoveries by remember { mutableStateOf<List<DiscoveredMcpGroup>>(emptyList()) }
    var projectReferences by remember { mutableStateOf<Map<String, List<McpProjectReference>>>(emptyMap()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var revisions by remember { mutableStateOf<List<ArtifactRevision>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var transportFilter by remember { mutableStateOf<McpTransport?>(null) }
    var selectedTab by remember { mutableStateOf(McpDetailTab.CONFIGURATION) }
    // 详情栏尺寸与折叠只属于当前保留页面的运行期视图，不写设置或影响中央 MCP 选择。
    var detailPaneCollapsed by remember { mutableStateOf(false) }
    var detailPaneFraction by remember { mutableStateOf(DEFAULT_RIGHT_DETAIL_FRACTION) }
    var showDiscovery by remember { mutableStateOf(false) }
    // 弹窗查询与中央 MCP 列表查询相互独立；项目详情跳转只预填发现弹窗，不改变主列表筛选。
    var discoveryQuery by remember { mutableStateOf("") }
    var initialSnapshotLoaded by remember { mutableStateOf(false) }
    var importCandidates by remember { mutableStateOf<List<McpFileImportCandidate>?>(null) }
    var selectedImportNames by remember { mutableStateOf<Set<String>>(emptySet()) }
    var fileEnvChoices by remember {
        mutableStateOf<Map<String, Map<String, McpEnvFileValueChoice>>>(emptyMap())
    }
    var pendingFileEnvCandidate by remember { mutableStateOf<McpFileImportCandidate?>(null) }
    var pendingDiscoveryEnvImport by remember { mutableStateOf<PendingMcpEnvFileDiscoveryImport?>(null) }
    var pendingEditorEnvSave by remember { mutableStateOf<PendingMcpEnvFileEditorSave?>(null) }
    var editorInitial by remember { mutableStateOf<McpServerDefinition?>(null) }
    var editorArtifactId by remember { mutableStateOf<String?>(null) }
    var targetPreviewSession by remember { mutableStateOf<McpTargetPreviewSession?>(null) }
    // 项目发现“查看”只在当前窗口生命周期内保存有界正文；关闭后立即从 Compose 状态释放。
    var sourceFilePreview by remember { mutableStateOf<McpSourceFilePreview?>(null) }
    // 项目中央对比只保存脱敏字段摘要；关闭窗口即释放，不持久化项目配置值。
    var projectCentralComparison by remember { mutableStateOf<McpCentralComparisonPresentation?>(null) }
    var discoverySourceActionMessage by remember { mutableStateOf<String?>(null) }
    // 项目发现窗口拥有独立错误状态，避免导入失败穿透到被二级窗口遮挡的制品库父页面。
    var discoverySourceErrorMessage by remember { mutableStateOf<String?>(null) }
    val previewCliTestService = remember { McpPreviewCliTestService() }
    val testResultHistoryService = remember { McpTestResultHistoryService() }
    var testResultsByArtifact by remember { mutableStateOf<Map<String, List<McpTestResultRecord>>>(emptyMap()) }
    var userSyncStatesByArtifact by remember {
        mutableStateOf<Map<String, Map<ToolType, CentralUserMcpSyncState>>>(emptyMap())
    }
    var testResultWarning by remember { mutableStateOf<String?>(null) }
    var userSyncWarning by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    // 独立标记仅用于刷新按钮文案；其它保存、删除和测试操作虽然也会占用 isBusy，但不能显示为“刷新中”。
    var isRefreshing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingAction by remember { mutableStateOf<McpManagementAction?>(null) }
    var pendingImpact by remember { mutableStateOf<ArtifactRemovalImpact?>(null) }
    // 项目级/用户级物理配置删除与中央制品管理使用不同确认模型，禁止复用中央影响统计。
    var pendingScopedRemoval by remember { mutableStateOf<McpScopedRemovalPlan?>(null) }
    // 只有服务层用专用异常证明扫描 Hash 过期时才赋值；普通解析或中央错误不能诱导用户无意义重扫。
    var pendingProjectRefresh by remember { mutableStateOf<PendingMcpProjectRefresh?>(null) }
    // 导入与对比拥有不同续作，分别保存可避免确认刷新后执行错误动作。
    var pendingProjectImportRefresh by remember { mutableStateOf<PendingMcpProjectImportRefresh?>(null) }
    // MCP 主列表刷新只识别已知配置的 Hash 变化；用户确认前不替换任何项目扫描缓存。
    var pendingLibraryProjectRefreshChanges by remember {
        mutableStateOf<List<McpProjectScanCacheChange>>(emptyList())
    }
    val scope = rememberCoroutineScope()

    /** 重新读取中央列表与项目扫描关系，并尽量保持当前选择。 */
    suspend fun reload(preferredId: String? = selectedId) {
        val snapshot = withContext(Dispatchers.IO) {
            val managed = service.listManagedMcps()
            val discovered = service.listDiscoveredMcpGroups()
            val userSync = centralUserSyncService.inspectMcpUserSyncStates()
            /*
             * 测试历史是非权威本机状态。文件损坏或不可读不能阻止中央 MCP 列表加载，因此在同一 IO
             * 快照中独立捕获错误，并把安全提示交给页面展示。
             */
            val history = runCatching { testResultHistoryService.listAll() }
            McpLibraryReloadSnapshot(
                items = managed,
                discoveries = discovered,
                projectReferences = mcpProjectReferencesByArtifact(discovered),
                userSyncStates = userSync.statesByArtifact,
                testResults = history.getOrDefault(emptyList()).groupBy(McpTestResultRecord::artifactId),
                testResultWarning = history.exceptionOrNull()?.let {
                    "本机 MCP 测试结果暂时无法读取；中央配置不受影响。"
                },
                userSyncWarning = userSync.warnings.joinToString("；").ifBlank { null },
            )
        }
        mcps = snapshot.items
        discoveries = snapshot.discoveries
        projectReferences = snapshot.projectReferences
        userSyncStatesByArtifact = snapshot.userSyncStates
        testResultsByArtifact = snapshot.testResults
        testResultWarning = snapshot.testResultWarning
        userSyncWarning = snapshot.userSyncWarning
        val selected = mcps.firstOrNull { it.artifact.id == preferredId } ?: mcps.firstOrNull()
        selectedId = selected?.artifact?.id
        revisions = selected?.let { withContext(Dispatchers.IO) { service.listRevisions(it.artifact.id) } }.orEmpty()
    }

    /**
     * 执行 MCP 制品库的显式只读刷新。
     *
     * 用户级标准配置和页面自身快照属于两条独立读取链路，所以即使其中一条失败也继续刷新另一条。
     * 项目侧只对扫描缓存已知的 MCP 配置计算实时 Hash；发现变化时弹出确认，用户确认后才完整刷新
     * 受影响项目，不会在一次 MCP 刷新中隐式扫描全部项目。当前选择、查询和筛选均由 [reload] 保留。
     */
    fun refreshLibrary() {
        if (isBusy) return
        scope.launch {
            isBusy = true
            isRefreshing = true
            statusMessage = null
            errorMessage = null
            pendingLibraryProjectRefreshChanges = emptyList()
            try {
                val userEnvironmentFailure = runCatching {
                    onRefreshUserEnvironmentRequested()
                }.exceptionOrNull()
                val projectChangeInspection = runCatching {
                    withContext(Dispatchers.IO) { service.inspectMcpProjectScanCacheChanges() }
                }
                val libraryFailure = runCatching {
                    reload(selectedId)
                }.exceptionOrNull()
                val refreshFailure = listOfNotNull(
                    mcpLibraryRefreshFailureMessage(
                        userEnvironmentFailure = userEnvironmentFailure,
                        libraryFailure = libraryFailure,
                    ),
                    projectChangeInspection.exceptionOrNull()?.let { error ->
                        error.message?.takeIf(String::isNotBlank) ?: "识别项目 MCP 配置变化失败"
                    },
                ).joinToString("；").ifBlank { null }
                if (refreshFailure == null) {
                    val changes = projectChangeInspection.getOrThrow()
                    if (changes.isEmpty()) {
                        statusMessage = "MCP 制品库已刷新，项目 MCP 配置 Hash 未变化。"
                    } else {
                        pendingLibraryProjectRefreshChanges = changes
                    }
                } else {
                    errorMessage = refreshFailure
                }
            } finally {
                isRefreshing = false
                isBusy = false
            }
        }
    }

    /**
     * 确认刷新主列表检测到 Hash 变化的项目。
     *
     * 每个项目通过 [ProjectWorkspaceService.refreshProject] 完整扫描并原子替换缓存；单项目失败不会阻断
     * 其它已确认项目。完成后通知其它保留页面失效并重载 MCP 关系，仍不修改任何项目配置文件。
     */
    fun confirmLibraryProjectRefresh(changes: List<McpProjectScanCacheChange>) {
        if (isBusy || changes.isEmpty()) return
        pendingLibraryProjectRefreshChanges = emptyList()
        scope.launch {
            isBusy = true
            isRefreshing = true
            statusMessage = null
            errorMessage = null
            val failures = withContext(Dispatchers.IO) {
                changes.mapNotNull { change ->
                    runCatching { projectWorkspaceService.refreshProject(change.projectId) }
                        .exceptionOrNull()
                        ?.let { error -> change.projectName to error }
                }
            }
            val refreshedCount = changes.size - failures.size
            if (refreshedCount > 0) {
                onProjectScanCacheChanged()
            }
            val reloadFailure = runCatching { reload(selectedId) }.exceptionOrNull()
            if (failures.isEmpty() && reloadFailure == null) {
                statusMessage = "已确认刷新 $refreshedCount 个项目的 MCP 扫描缓存。"
            } else {
                errorMessage = buildList {
                    if (failures.isNotEmpty()) {
                        add("${failures.joinToString { (projectName, _) -> projectName }} 刷新失败")
                    }
                    if (reloadFailure != null) add("MCP 项目关系列表重载失败")
                }.joinToString("；")
            }
            isRefreshing = false
            isBusy = false
        }
    }

    /**
     * 执行项目页同款“全部刷新”，并按刷新后的扫描缓存重载 MCP 项目关系。
     *
     * 该入口仅由刷新按钮右侧下拉菜单触发；左侧主刷新仍保持原先的中央/用户级读取和 MCP Hash
     * 变化检测语义。全量项目刷新逐项目替换扫描缓存，不写项目 MCP 配置，也不会自动执行中央同步。
     */
    fun refreshAllProjectsFromMcpLibrary() {
        if (isBusy) return
        scope.launch {
            isBusy = true
            isRefreshing = true
            statusMessage = null
            errorMessage = null
            pendingLibraryProjectRefreshChanges = emptyList()
            runCatching {
                withContext(Dispatchers.IO) { projectWorkspaceService.refreshAll() }
            }.onSuccess { result ->
                if (result.refreshedCount > 0) {
                    onProjectScanCacheChanged()
                }
                val reloadFailure = runCatching { reload(selectedId) }.exceptionOrNull()
                if (reloadFailure == null) {
                    statusMessage = artifactProjectRefreshAllMessage(result, "MCP")
                } else {
                    errorMessage = "项目扫描缓存已刷新，但 MCP 项目关系列表重载失败：${reloadFailure.message ?: "未知错误"}"
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "项目-全部刷新失败。"
            }
            isRefreshing = false
            isBusy = false
        }
    }

    /**
     * 使用最新 SQLite 扫描缓存打开项目发现弹窗。
     *
     * 即使页面激活时已经加载过，也在用户点击按钮的时刻重新查询一次，覆盖“项目文件删除后刚完成
     * 刷新、但页签局部状态仍是旧列表”的竞态。失败时不打开弹窗，保留原列表仅供下次重试，
     * 且不会触发项目目录扫描或修改中央 MCP。
     *
     * @param initialQuery 弹窗预填查询；普通按钮传空字符串，可为空。
     */
    fun openFreshDiscovery(initialQuery: String = "") {
        scope.launch {
            isBusy = true
            errorMessage = null
            discoverySourceActionMessage = null
            discoverySourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.listDiscoveredMcpGroups() }
            }.onSuccess { loaded ->
                discoveries = loaded
                discoveryQuery = initialQuery
                showDiscovery = true
            }.onFailure { error ->
                errorMessage = error.message ?: "刷新 MCP 项目发现失败。"
            }
            isBusy = false
        }
    }

    /** 保存中央 MCP 配置；环境变量引用仅保存变量名，真实值不由应用接收或持久化。 */
    fun saveServer(
        server: McpServerDefinition,
        artifactId: String? = editorArtifactId,
        envFileChoices: Map<String, McpEnvFileValueChoice>? = null,
    ) {
        scope.launch {
            isBusy = true
            errorMessage = null
            try {
                val inspection = runCatching {
                    withContext(Dispatchers.IO) { service.inspectMcpEnvFile(server, null) }
                }.getOrElse { error ->
                    errorMessage = error.message ?: "读取 Cursor envFile 失败。"
                    return@launch
                }
                if (inspection != null && inspection.variables.isNotEmpty() && envFileChoices == null) {
                    pendingEditorEnvSave = PendingMcpEnvFileEditorSave(server, artifactId, inspection)
                    return@launch
                }
                runCatching {
                    withContext(Dispatchers.IO) {
                        service.saveManagedMcp(server, artifactId, envFileChoices = envFileChoices.orEmpty())
                    }
                }
                    .onSuccess { result ->
                        editorInitial = null
                        editorArtifactId = null
                        reload(result.artifact.id)
                        statusMessage = resultMessage(result.change, result.artifact.name, result.revision.catalogRevision)
                    }
                    .onFailure { error ->
                        errorMessage = error.message ?: "保存中央 MCP 失败。"
                    }
            } finally {
                isBusy = false
            }
        }
    }

    /** 打开中央 MCP 编辑器；表单只加载配置与环境变量名，不读取环境变量实际值。 */
    fun openEditor(item: ManagedMcpLibraryItem) {
        val server = item.server ?: return
        editorArtifactId = item.artifact.id
        editorInitial = server
    }

    /**
     * 打开指定中央 MCP 的目标预览测试。
     *
     * 右键菜单直接传入被点击行，不能依赖右侧详情可能尚未重组完成的 `selected`。测试结果仍绑定
     * 该行当前 ACTIVE Revision；已停用或缺少可解析 Server 的记录不会提供此动作。
     */
    fun openTargetPreview(item: ManagedMcpLibraryItem) {
        val server = item.server ?: return
        targetPreviewSession = McpTargetPreviewSession(
            server = server,
            previews = mcpEditorTargetPreviews(server),
            testResultTarget = item.activeRevision?.let { revision ->
                McpTestResultTarget(
                    artifactId = item.artifact.id,
                    revisionId = revision.id,
                    catalogRevision = revision.catalogRevision,
                )
            },
        )
    }

    /**
     * 导入用户在项目发现窗口中点击的具体 MCP 来源。
     *
     * 导入仍先由中央服务复核扫描缓存和实时整文件 Hash。若只因扫描缓存过期而失败，则在项目发现
     * 窗口内提示并等待用户确认，不自动改写缓存。所有反馈都留在二级窗口，避免被父页面遮挡。
     *
     * @param occurrence 用户点击行绑定的项目 MCP 物理来源，不得以分组第一项代替。
     */
    fun performDiscoveryImport(
        occurrence: McpServerOccurrence,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ) {
        if (isBusy) return
        scope.launch {
            isBusy = true
            errorMessage = null
            discoverySourceActionMessage = null
            discoverySourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.importLocalMcpServer(occurrence, envFileChoices) }
            }.onSuccess { result ->
                val reloadFailure = runCatching { reload(result.artifact.id) }.exceptionOrNull()
                if (reloadFailure == null) {
                    discoverySourceActionMessage =
                        resultMessage(result.change, result.artifact.name, result.revision.catalogRevision)
                } else {
                    discoverySourceErrorMessage =
                        "MCP 已导入，但项目发现列表刷新失败；请关闭窗口后重新打开。"
                }
            }.onFailure { error ->
                if (error is ProjectScanCacheStaleException) {
                    pendingProjectImportRefresh = PendingMcpProjectImportRefresh(occurrence)
                    discoverySourceErrorMessage = error.message
                } else {
                    discoverySourceErrorMessage = error.message ?: "从项目导入 MCP 失败。"
                }
            }
            isBusy = false
        }
    }

    /** 项目发现导入先只读加载 dotenv 计划；存在待选变量时暂停到统一决策窗口。 */
    fun importDiscovery(occurrence: McpServerOccurrence) {
        if (isBusy) return
        scope.launch {
            isBusy = true
            discoverySourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.inspectMcpEnvFile(occurrence.server, occurrence.sourcePath) }
            }.onSuccess { plan ->
                if (plan != null && plan.variables.isNotEmpty()) {
                    pendingDiscoveryEnvImport = PendingMcpEnvFileDiscoveryImport(occurrence, plan)
                } else {
                    performDiscoveryImport(occurrence)
                }
            }.onFailure { error ->
                discoverySourceErrorMessage = error.message ?: "读取 Cursor envFile 失败。"
            }
            isBusy = false
        }
    }

    /**
     * 用户确认后刷新导入来源所属项目并继续原导入。
     *
     * 刷新后按四重物理身份重新定位 Server，再由中央服务重新执行全部 Hash 与导入校验。任何失败只写入
     * 项目发现窗口；项目配置始终只读，副作用仅为项目扫描缓存和成功时的中央 Revision。
     */
    fun confirmProjectRefreshAndImport(request: PendingMcpProjectImportRefresh) {
        if (isBusy) return
        pendingProjectImportRefresh = null
        scope.launch {
            isBusy = true
            errorMessage = null
            discoverySourceActionMessage = null
            discoverySourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    projectWorkspaceService.refreshProject(request.occurrence.projectId)
                    val refreshedOccurrence = findRefreshedMcpOccurrence(
                        previous = request.occurrence,
                        candidates = service.listMcpServerOccurrences(),
                    ) ?: error(
                        "刷新后未找到 ${request.occurrence.projectName} 中的 MCP Server " +
                            request.occurrence.server.name + "，请检查项目配置。",
                    )
                    refreshedOccurrence to service.importLocalMcpServer(refreshedOccurrence)
                }
            }.onSuccess { (refreshedOccurrence, result) ->
                onProjectScanCacheChanged()
                val reloadFailure = runCatching { reload(result.artifact.id) }.exceptionOrNull()
                if (reloadFailure == null) {
                    discoverySourceActionMessage =
                        "已刷新 ${refreshedOccurrence.projectName}，" +
                        resultMessage(result.change, result.artifact.name, result.revision.catalogRevision)
                } else {
                    discoverySourceErrorMessage =
                        "MCP 已导入，但项目发现列表刷新失败；请关闭窗口后重新打开。"
                }
            }.onFailure { error ->
                discoverySourceErrorMessage = error.message ?: "刷新项目并继续 MCP 导入失败。"
            }
            isBusy = false
        }
    }

    /** 使用受约束应用服务打开项目 MCP 来源文件夹；失败只显示安全摘要，不关闭发现窗口。 */
    fun openDiscoverySourceFolder(occurrence: McpServerOccurrence) {
        scope.launch {
            isBusy = true
            errorMessage = null
            discoverySourceActionMessage = null
            discoverySourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.openProjectMcpSourceFolder(occurrence) }
            }.onSuccess { opened ->
                discoverySourceActionMessage = "已打开 MCP 来源文件夹：$opened"
            }.onFailure { error ->
                discoverySourceErrorMessage = error.message ?: "打开 MCP 来源文件夹失败。"
            }
            isBusy = false
        }
    }

    /** 加载项目 MCP 共享配置的有界只读正文；服务会重新校验扫描缓存和实时文件 Hash。 */
    fun viewDiscoverySource(occurrence: McpServerOccurrence) {
        scope.launch {
            isBusy = true
            errorMessage = null
            discoverySourceActionMessage = null
            discoverySourceErrorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { service.loadProjectMcpSourcePreview(occurrence) }
            }.onSuccess { preview ->
                sourceFilePreview = preview
            }.onFailure { error ->
                discoverySourceErrorMessage = error.message ?: "读取 MCP 来源失败。"
            }
            isBusy = false
        }
    }

    /**
     * 对比一个项目 MCP 来源与中央 ACTIVE，并把扫描缓存过期转换成可确认的单项目刷新请求。
     *
     * @param occurrence 用户明确选择的项目物理来源；不可按名称猜测其它工具或路径。
     * @param centralArtifactId 中央 MCP 稳定 ID；服务层仍会重新验证 ACTIVE Revision。
     * @param surface 发起动作的 UI 区域，用于选择错误消息承载位置。
     * 成功时仅写入当前窗口的脱敏 Diff；失败或弹出刷新确认均不修改项目文件。
     */
    fun compareProjectWithCentral(
        occurrence: McpServerOccurrence,
        centralArtifactId: String,
        surface: McpProjectComparisonSurface,
    ) {
        val central = mcps.firstOrNull { item -> item.artifact.id == centralArtifactId } ?: run {
            val message = "中央 MCP 已变化，请刷新制品库后重试。"
            if (surface == McpProjectComparisonSurface.DISCOVERY) discoverySourceErrorMessage = message
            else errorMessage = message
            return
        }
        scope.launch {
            isBusy = true
            errorMessage = null
            if (surface == McpProjectComparisonSurface.DISCOVERY) {
                discoverySourceActionMessage = null
                discoverySourceErrorMessage = null
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    service.compareProjectMcpWithCentral(occurrence, central.artifact.id)
                }
            }.onSuccess { comparison ->
                projectCentralComparison = McpCentralComparisonPresentation(
                    sourceName = occurrence.projectName,
                    sourceLabel = "项目：${occurrence.projectName} / ${occurrence.tool.displayName}",
                    sourcePath = occurrence.sourcePath,
                    centralName = central.artifact.name,
                    differences = comparison.differences,
                    sourceCanonicalText = comparison.sourceCanonicalText,
                    centralCanonicalText = comparison.centralCanonicalText,
                )
            }.onFailure { error ->
                if (error is ProjectScanCacheStaleException) {
                    // 专用异常已经证明“只需刷新该项目”是安全且有意义的恢复动作；等待用户明确确认。
                    pendingProjectRefresh = PendingMcpProjectRefresh(
                        occurrence = occurrence,
                        centralArtifactId = central.artifact.id,
                        surface = surface,
                    )
                } else {
                    val message = error.message ?: "对比项目 MCP 与中央制品库失败。"
                    if (surface == McpProjectComparisonSurface.DISCOVERY) discoverySourceErrorMessage = message
                    else errorMessage = message
                }
            }
            isBusy = false
        }
    }

    /** 从右侧项目页签对比具体物理来源与当前中央 ACTIVE Server。 */
    fun compareProjectReferenceWithCentral(reference: McpProjectReference) {
        val centralArtifactId = selectedId ?: return
        compareProjectWithCentral(reference.occurrence, centralArtifactId, McpProjectComparisonSurface.DETAIL)
    }

    /**
     * 从右侧项目页签对比同工具项目 Server 与用户级精确同名 Server。
     *
     * 页面快照只负责找到用户明确选择工具对应的强类型来源；应用服务会重新校验项目 Hash、用户根、
     * 标准入口、工具、名称和 transport。缺失或过期快照安全失败，不回退到中央内容推断差异。
     */
    fun compareProjectReferenceWithUser(reference: McpProjectReference) {
        val userSnapshot = userEnvironmentSnapshot
        if (userSnapshot == null) {
            errorMessage = "用户环境快照尚未加载，请先刷新制品库。"
            return
        }
        val userSource = userSnapshot.artifacts.firstOrNull { source ->
            source.type == ArtifactType.MCP &&
                source.name == reference.occurrence.server.name &&
                reference.tool in source.tools
        }
        if (userSource == null) {
            errorMessage = "${reference.tool.displayName} 用户级同名 MCP 已变化，请刷新制品库后重试。"
            return
        }
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.compareProjectMcpWithUser(
                        occurrence = reference.occurrence,
                        userSource = userSource,
                        userHome = userSnapshot.userHome,
                    )
                }
            }.onSuccess { comparison ->
                projectCentralComparison = McpCentralComparisonPresentation(
                    sourceName = reference.projectName,
                    sourceLabel = "项目：${reference.projectName} / ${reference.tool.displayName}",
                    sourcePath = reference.sourcePath,
                    centralName = userSource.name,
                    differences = comparison.differences,
                    sourceCanonicalText = comparison.projectCanonicalText,
                    centralCanonicalText = comparison.userCanonicalText,
                    dialogTitle = "${reference.projectName} MCP 用户级对比",
                    heading = "与用户级配置对比",
                    rightScopeLabel = "用户级：${reference.tool.displayName}",
                    rightTitle = "用户级当前配置",
                    rightPath = userSource.path.toString(),
                    directionDescription = "项目当前值 → 用户级当前值；Literal 可能包含敏感配置，请谨慎复制。",
                )
            }.onFailure { error ->
                errorMessage = error.message ?: "对比项目 MCP 与用户级配置失败。"
            }
            isBusy = false
        }
    }

    /**
     * 执行中央到用户级单工具比较。二级菜单已经绑定中央行和工具；这里重新从用户快照解析强类型
     * 来源，随后由应用服务实时复核并生成双栏 Diff。
     */
    fun compareCentralWithUser(item: ManagedMcpLibraryItem, tool: ToolType) {
        val snapshot = userEnvironmentSnapshot
        val source = snapshot?.let { loaded -> userMcpSourcesByTool(item, loaded)[tool] }
        if (snapshot == null || source == null) {
            errorMessage = "用户级 MCP 来源已变化，请刷新制品库后重试。"
            return
        }
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    service.compareCentralMcpWithUser(item.artifact.id, source, snapshot.userHome)
                }
            }.onSuccess { comparison ->
                val revisionPath = requireNotNull(item.activeRevision) {
                    "中央 MCP 已停用，请刷新制品库后重试。"
                }.storagePath.resolve("mcp.json")
                projectCentralComparison = McpCentralComparisonPresentation(
                    sourceName = item.artifact.name,
                    sourceLabel = "中央：${item.artifact.name}（ACTIVE）",
                    sourcePath = revisionPath,
                    centralName = source.name,
                    differences = comparison.differences,
                    sourceCanonicalText = comparison.centralCanonicalText,
                    centralCanonicalText = comparison.userCanonicalText,
                    dialogTitle = "${item.artifact.name} MCP 用户级对比",
                    heading = "中央制品库与用户级配置对比",
                    rightScopeLabel = "用户级：${tool.displayName}",
                    rightTitle = "用户级当前配置",
                    rightPath = source.path.toString(),
                    directionDescription = "中央 ACTIVE 值 → 用户级当前值；Literal 可能包含敏感配置，请谨慎复制。",
                    leftTitle = "中央 ACTIVE",
                )
            }.onFailure { error ->
                errorMessage = error.message ?: "对比中央 MCP 与用户级配置失败。"
            }
            isBusy = false
        }
    }

    /** 从项目发现二级框对比明确选择的 Server 来源；没有 ACTIVE 中央关联时由按钮保持禁用。 */
    fun compareDiscoverySourceWithCentral(occurrence: McpServerOccurrence, centralArtifactId: String) {
        compareProjectWithCentral(occurrence, centralArtifactId, McpProjectComparisonSurface.DISCOVERY)
    }

    /**
     * 执行用户已经确认的“刷新单个项目并继续中央对比”。
     *
     * 确认框由调用入口所属窗口承载，本函数只负责统一 IO 和结果投影。项目刷新会整体替换扫描缓存，
     * 因此必须重新定位同项目、工具、规范化路径和 Server 名，不能复用确认前的 occurrence 或 Hash。
     *
     * @param request 服务层确认扫描缓存过期后创建的稳定刷新请求。
     * 副作用仅为只读扫描项目并更新 SQLite 扫描缓存；不会写 MCP 项目配置或中央 Revision。
     */
    fun confirmProjectRefreshAndCompare(request: PendingMcpProjectRefresh) {
        if (isBusy) return
        // 关闭旧请求后才启动 IO，避免失败时同一个确认框携带已经失效的 occurrence 重试。
        pendingProjectRefresh = null
        scope.launch {
            isBusy = true
            errorMessage = null
            discoverySourceActionMessage = null
            discoverySourceErrorMessage = null
            val central = mcps.firstOrNull { item -> item.artifact.id == request.centralArtifactId }
            if (central == null) {
                val message = "中央 MCP 已变化，请刷新制品库后重试。"
                if (request.surface == McpProjectComparisonSurface.DISCOVERY) {
                    discoverySourceErrorMessage = message
                } else {
                    errorMessage = message
                }
                isBusy = false
                return@launch
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    projectWorkspaceService.refreshProject(request.occurrence.projectId)
                    val refreshedOccurrence = findRefreshedMcpOccurrence(
                        previous = request.occurrence,
                        candidates = service.listMcpServerOccurrences(),
                    ) ?: error(
                        "刷新后未找到 ${request.occurrence.projectName} 中的 MCP Server " +
                            request.occurrence.server.name + "，请检查项目配置。",
                    )
                    val comparison = service.compareProjectMcpWithCentral(
                        refreshedOccurrence,
                        central.artifact.id,
                    )
                    refreshedOccurrence to comparison
                }
            }.onSuccess { (refreshedOccurrence, comparison) ->
                // 先发布刷新后重新生成的对比；页面关系重载失败不能吞掉已经安全生成的 Diff。
                onProjectScanCacheChanged()
                projectCentralComparison = McpCentralComparisonPresentation(
                    sourceName = refreshedOccurrence.projectName,
                    sourceLabel = "项目：${refreshedOccurrence.projectName} / ${refreshedOccurrence.tool.displayName}",
                    sourcePath = refreshedOccurrence.sourcePath,
                    centralName = central.artifact.name,
                    differences = comparison.differences,
                    sourceCanonicalText = comparison.sourceCanonicalText,
                    centralCanonicalText = comparison.centralCanonicalText,
                )
                val reloadFailure = runCatching { reload(central.artifact.id) }.exceptionOrNull()
                if (reloadFailure == null) {
                    if (request.surface == McpProjectComparisonSurface.DISCOVERY) {
                        discoverySourceActionMessage =
                            "已刷新 ${refreshedOccurrence.projectName} 并重新生成 MCP 对比。"
                    } else {
                        statusMessage = "已刷新 ${refreshedOccurrence.projectName} 并重新生成 MCP 对比。"
                    }
                } else {
                    val message =
                        "已刷新 ${refreshedOccurrence.projectName} 并生成对比，但项目关系列表刷新失败。"
                    if (request.surface == McpProjectComparisonSurface.DISCOVERY) {
                        discoverySourceErrorMessage = message
                    } else {
                        errorMessage = message
                    }
                }
            }.onFailure { error ->
                val message = error.message ?: "刷新项目并继续 MCP 对比失败。"
                if (request.surface == McpProjectComparisonSurface.DISCOVERY) {
                    discoverySourceErrorMessage = message
                } else {
                    errorMessage = message
                }
            }
            isBusy = false
        }
    }

    /** 用户选中文件后先解析为候选，确认弹窗关闭前不会写中央库。 */
    fun prepareFileImport(path: Path) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { service.prepareMcpFileImport(path) } }
                .onSuccess { loaded ->
                    importCandidates = loaded
                    selectedImportNames = loaded.mapTo(linkedSetOf()) { it.server.name }
                    fileEnvChoices = emptyMap()
                }
                .onFailure { error -> errorMessage = error.message ?: "读取 MCP 配置失败。" }
            isBusy = false
        }
    }

    /** 确认后逐条导入所选候选；任何一条失败都会保留弹窗和失败提示，已成功项仍是有效 Revision。 */
    fun confirmFileImport(candidates: List<McpFileImportCandidate>) {
        val unresolved = candidates.firstOrNull { candidate ->
            candidate.envFilePlan?.variables?.isNotEmpty() == true && candidate.server.name !in fileEnvChoices
        }
        if (unresolved != null) {
            pendingFileEnvCandidate = unresolved
            return
        }
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    candidates.map { candidate ->
                        service.importMcpFileCandidate(candidate, fileEnvChoices[candidate.server.name].orEmpty())
                    }
                }
            }.onSuccess { imported ->
                importCandidates = null
                selectedImportNames = emptySet()
                fileEnvChoices = emptyMap()
                reload(imported.lastOrNull()?.artifact?.id)
                statusMessage = "已导入 ${imported.size} 个中央 MCP Server。"
            }.onFailure { error -> errorMessage = error.message ?: "导入 MCP 配置失败。" }
            isBusy = false
        }
    }

    /** 读取停用/移除影响后再展示确认弹窗，不允许凭页面旧统计直接执行。 */
    fun requestManagement(action: McpManagementAction, artifactId: String) {
        scope.launch {
            isBusy = true
            runCatching { withContext(Dispatchers.IO) { service.getRemovalImpact(artifactId) } }
                .onSuccess { impact -> pendingAction = action; pendingImpact = impact }
                .onFailure { error -> errorMessage = error.message ?: "读取 MCP 影响失败。" }
            isBusy = false
        }
    }

    /** 重新校验项目扫描来源并生成项目级单 Server 删除确认计划。 */
    fun requestProjectMcpRemoval(reference: McpProjectReference) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { removalService.planProjectRemoval(reference.occurrence) }
            }.onSuccess { plan ->
                pendingScopedRemoval = plan.copy(centralArtifactId = selectedId)
            }.onFailure { error ->
                errorMessage = error.message ?: "无法准备项目级 MCP 移除。"
            }
            isBusy = false
        }
    }

    /** 实时读取同工具用户级标准配置并生成单 Server 删除确认计划。 */
    fun requestUserMcpRemoval(tool: ToolType, serverName: String) {
        scope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { removalService.planUserRemoval(tool, serverName) }
            }.onSuccess { plan ->
                pendingScopedRemoval = plan
            }.onFailure { error ->
                errorMessage = error.message ?: "无法准备用户级 MCP 移除。"
            }
            isBusy = false
        }
    }

    /**
     * 把中央 ACTIVE Revision 的一次测试结果保存为本机安全摘要。
     *
     * 预览窗口仍保留完整的当前会话结果；这里异步持久化后仅回填状态、时间和工具名。写入失败不会
     * 改变协议测试结论，但会明确提示主页面尚未保存，防止用户误以为重启后仍可查看。
     */
    fun saveTestResult(target: McpTestResultTarget, result: McpPreviewCliTestResult) {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { testResultHistoryService.save(target, result) }
            }.onSuccess { record ->
                val existing = testResultsByArtifact[record.artifactId].orEmpty()
                testResultsByArtifact = testResultsByArtifact + (
                    record.artifactId to (
                        existing.filterNot { it.tool == record.tool } + record
                        ).sortedBy { it.tool.ordinal }
                    )
                selectedTab = McpDetailTab.TEST_RESULTS
                statusMessage = "${record.tool.displayName} 测试结果已保存到本机。"
            }.onFailure {
                errorMessage = "测试已完成，但本机结果保存失败；预览窗口关闭后本次结果不会保留。"
            }
        }
    }

    LaunchedEffect(isActive, projectScanCacheRevision, centralArtifactRefreshRevision) {
        if (!isActive) {
            // RetainedContentHost 会保留本页；隐藏时标记旧快照不可用于后续导航请求。
            initialSnapshotLoaded = false
            return@LaunchedEffect
        }
        initialSnapshotLoaded = false
        runCatching { reload() }
            .onSuccess { initialSnapshotLoaded = true }
            .onFailure { errorMessage = it.message ?: "加载中央 MCP 失败。" }
    }

    LaunchedEffect(navigationRequest?.sequence, initialSnapshotLoaded) {
        val request = navigationRequest ?: return@LaunchedEffect
        if (!initialSnapshotLoaded) return@LaunchedEffect
        // 项目详情进入 MCP 制品库时按项目名筛选，二级框会展示该项目发现的全部 Server。
        discoveryQuery = mcpDiscoveryQueryForNavigation(request)
        showDiscovery = true
        onNavigationRequestConsumed(request.sequence)
    }

    val selected = mcps.firstOrNull { it.artifact.id == selectedId }
    val visibleMcps = mcps.filter { item ->
        val haystack = buildString {
            append(item.artifact.name).append(' ')
            append(item.server?.command.orEmpty()).append(' ')
            append(item.server?.url.orEmpty()).append(' ')
            append(item.secretRefKeys.joinToString(" "))
        }
        haystack.contains(query.trim(), ignoreCase = true) &&
            (transportFilter == null || item.server?.transport == transportFilter)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // MCP 顶部工具栏与 Rule 使用相同的左右分组：管理入口靠左，筛选与搜索靠右。这里只调整
        // 视觉结构，原有新建、发现、导入和筛选回调保持不变。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        editorArtifactId = null
                        editorInitial = emptyMcpServer()
                    },
                    enabled = !isBusy,
                ) { Text("新建 MCP") }
                OutlinedButton(
                    onClick = { openFreshDiscovery() },
                    enabled = !isBusy,
                ) { Text(mcpProjectDiscoveryButtonLabel(discoveries.size)) }
                OutlinedButton(
                    onClick = onUserConfigurationsRequested,
                    enabled = !isBusy,
                ) {
                    Text(
                        if (userConfigurationCount > 0) {
                            "用户级发现 ($userConfigurationCount)"
                        } else {
                            "用户级发现"
                        },
                    )
                }
                OutlinedButton(onClick = { chooseMcpFile()?.let(::prepareFileImport) }, enabled = !isBusy) {
                    Text("导入 MCP")
                }
                ArtifactRefreshSplitButton(
                    isBusy = isBusy,
                    isRefreshing = isRefreshing,
                    onPrimaryRefresh = ::refreshLibrary,
                    onRefreshAllProjects = ::refreshAllProjectsFromMcpLibrary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterMenu(
                    label = transportFilter?.name ?: "全部类型",
                    options = listOf(null) + McpTransport.entries.filterNot { it == McpTransport.UNKNOWN },
                    optionText = { it?.name ?: "全部类型" },
                    onSelected = { transportFilter = it },
                )
                McpLibrarySearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索名称 / 命令 / URL / 环境变量",
                    modifier = Modifier.width(270.dp),
                )
            }
        }

        statusMessage?.let { Text(it, color = McpSuccess, fontSize = 12.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        testResultWarning?.let { Text(it, color = McpWarning, fontSize = 12.sp) }
        userSyncWarning?.let { Text(it, color = McpWarning, fontSize = 12.sp) }

        // 统计卡只属于中央 MCP 列表，因此与表格共同放在左栏；右侧详情从主区域顶部开始，
        // 不再被全宽统计区向下挤压。数据来源及详情惰性加载逻辑均未改变。
        ResizableRightDetailLayout(
            collapsed = detailPaneCollapsed,
            detailFraction = detailPaneFraction,
            onDetailFractionChanged = { detailPaneFraction = it },
            onExpand = { detailPaneCollapsed = false },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            mainContent = { paneModifier ->
                Column(
                modifier = paneModifier,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    McpSummaryCard("中央 MCP", mcps.size.toString(), Modifier.weight(1f))
                    McpSummaryCard(
                        "已启用",
                        mcps.count { it.artifact.activeVersionId != null }.toString(),
                        Modifier.weight(1f),
                    )
                    McpSummaryCard(
                        "关联项目",
                        projectReferences.values.flatten().distinctBy(McpProjectReference::projectId).size.toString(),
                        Modifier.weight(1f),
                    )
                }
                McpTable(
                    items = visibleMcps,
                    selectedId = selectedId,
                    projectCounts = projectReferences.mapValues { (_, references) ->
                        references.distinctBy(McpProjectReference::projectId).size
                    },
                    userSyncStatesByArtifact = userSyncStatesByArtifact,
                    testResultsByArtifact = testResultsByArtifact,
                    isBusy = isBusy,
                    onSelected = { selectedId = it },
                    onEditRequested = { item ->
                        selectedId = item.artifact.id
                        if (!isBusy) openEditor(item)
                    },
                    onPreviewRequested = ::openTargetPreview,
                    onDeactivateRequested = { item ->
                        requestManagement(McpManagementAction.DEACTIVATE, item.artifact.id)
                    },
                    onRemoveRequested = { item ->
                        requestManagement(McpManagementAction.REMOVE, item.artifact.id)
                    },
                    onRemoveUserMcpRequested = { item, tool ->
                        requestUserMcpRemoval(tool, item.artifact.name)
                    },
                    onCompareUserMcpRequested = ::compareCentralWithUser,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                }
            },
            detailContent = { paneModifier ->
                McpDetails(
                    selected = selected,
                    selectedTab = selectedTab,
                    revisions = revisions,
                    projectReferences = selectedId?.let { projectReferences[it] }.orEmpty(),
                    userSyncStates = selectedId?.let { userSyncStatesByArtifact[it] }.orEmpty(),
                    testResults = selectedId?.let { testResultsByArtifact[it] }.orEmpty(),
                    isBusy = isBusy,
                    onTabSelected = { selectedTab = it },
                    onCollapse = { detailPaneCollapsed = true },
                    onSync = { selected?.artifact?.let(onSyncRequested) },
                    onEdit = { selected?.let(::openEditor) },
                    onViewProjectSource = { reference -> viewDiscoverySource(reference.occurrence) },
                    onCompareProjectWithCentral = ::compareProjectReferenceWithCentral,
                    onCompareProjectWithUser = ::compareProjectReferenceWithUser,
                    onOpenProjectFolder = { reference -> openDiscoverySourceFolder(reference.occurrence) },
                    onRemoveProjectMcp = ::requestProjectMcpRemoval,
                    onRemoveUserMcp = { tool ->
                        selected?.artifact?.name?.let { serverName -> requestUserMcpRemoval(tool, serverName) }
                    },
                    modifier = paneModifier,
                )
            },
        )
    }

    if (showDiscovery) {
        McpDiscoveryDialog(
            groups = discoveries,
            initialQuery = discoveryQuery,
            isBusy = isBusy,
            actionMessage = discoverySourceActionMessage,
            errorMessage = discoverySourceErrorMessage,
            pendingRefresh = pendingProjectRefresh?.takeIf { request ->
                request.surface == McpProjectComparisonSurface.DISCOVERY
            },
            pendingImportRefresh = pendingProjectImportRefresh,
            pendingEnvFileImport = pendingDiscoveryEnvImport,
            onDismiss = {
                showDiscovery = false
                pendingProjectImportRefresh = null
                pendingDiscoveryEnvImport = null
                pendingProjectRefresh = pendingProjectRefresh?.takeIf { request ->
                    request.surface != McpProjectComparisonSurface.DISCOVERY
                }
            },
            onDismissRefresh = { pendingProjectRefresh = null },
            onConfirmRefresh = ::confirmProjectRefreshAndCompare,
            onDismissImportRefresh = { pendingProjectImportRefresh = null },
            onConfirmImportRefresh = ::confirmProjectRefreshAndImport,
            onDismissEnvFileImport = { pendingDiscoveryEnvImport = null },
            onConfirmEnvFileImport = { pending, choices ->
                pendingDiscoveryEnvImport = null
                performDiscoveryImport(pending.occurrence, choices)
            },
            onImport = ::importDiscovery,
            onOpenFolder = ::openDiscoverySourceFolder,
            onView = ::viewDiscoverySource,
            onCompareWithCentral = ::compareDiscoverySourceWithCentral,
        )
    }
    sourceFilePreview?.let { preview ->
        McpSourcePreviewDialog(preview = preview, onDismiss = { sourceFilePreview = null })
    }
    projectCentralComparison?.let { comparison ->
        McpCentralComparisonDialog(
            comparison = comparison,
            onDismiss = { projectCentralComparison = null },
        )
    }
    importCandidates?.let { candidates ->
        McpImportDialog(
            candidates = candidates,
            selectedNames = selectedImportNames,
            isBusy = isBusy,
            onSelectionChanged = { selectedImportNames = it },
            onDismiss = {
                importCandidates = null
                selectedImportNames = emptySet()
                fileEnvChoices = emptyMap()
                pendingFileEnvCandidate = null
            },
            onConfirm = { confirmFileImport(candidates.filter { it.server.name in selectedImportNames }) },
        )
    }
    pendingFileEnvCandidate?.let { candidate ->
        val plan = requireNotNull(candidate.envFilePlan)
        McpEnvFileDecisionDialog(
            plan = plan,
            isBusy = isBusy,
            onDismiss = {
                // “取消导入”取消整个文件导入，而不是只跳过当前 Server，避免半确认状态造成误解。
                pendingFileEnvCandidate = null
                importCandidates = null
                selectedImportNames = emptySet()
                fileEnvChoices = emptyMap()
            },
            onConfirm = { choices ->
                fileEnvChoices = fileEnvChoices + (candidate.server.name to choices)
                pendingFileEnvCandidate = null
                val selected = importCandidates.orEmpty().filter { it.server.name in selectedImportNames }
                confirmFileImport(selected)
            },
        )
    }
    pendingEditorEnvSave?.let { pending ->
        McpEnvFileDecisionDialog(
            plan = pending.plan,
            isBusy = isBusy,
            onDismiss = { pendingEditorEnvSave = null },
            onConfirm = { choices ->
                pendingEditorEnvSave = null
                saveServer(pending.server, pending.artifactId, choices)
            },
        )
    }
    editorInitial?.let { initial ->
        McpEditorDialog(
            initial = initial,
            editingExisting = editorArtifactId != null,
            isBusy = isBusy,
            onDismiss = {
                editorInitial = null
                editorArtifactId = null
            },
            onPreview = { server, previews ->
                targetPreviewSession = McpTargetPreviewSession(
                    server = server,
                    previews = previews,
                )
            },
            onSave = { server -> saveServer(server) },
        )
    }
    targetPreviewSession?.let { session ->
        McpTargetPreviewDialog(
            session = session,
            cliTestService = previewCliTestService,
            onTestCompleted = { result ->
                session.testResultTarget?.let { target -> saveTestResult(target, result) }
            },
            onDismiss = { targetPreviewSession = null },
        )
    }
    pendingLibraryProjectRefreshChanges.takeIf { changes -> changes.isNotEmpty() }?.let { changes ->
        val changedFileCount = changes.sumOf { change -> change.changedPaths.size }
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) pendingLibraryProjectRefreshChanges = emptyList()
            },
            title = { Text("检测到项目 MCP 配置变化") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "发现 ${changes.size} 个项目的 $changedFileCount 个 MCP 配置 Hash 已变化。" +
                            "是否刷新这些项目的扫描缓存？",
                    )
                    Text(
                        changes.joinToString("、") { change -> change.projectName },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    Text("确认只会重新扫描所列项目，不会修改项目 MCP 配置文件。", fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = { confirmLibraryProjectRefresh(changes) },
                ) { Text("确认刷新") }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { pendingLibraryProjectRefreshChanges = emptyList() },
                ) { Text("暂不刷新") }
            },
        )
    }
    pendingProjectRefresh
        ?.takeIf { request -> request.surface == McpProjectComparisonSurface.DETAIL }
        ?.let { request ->
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) pendingProjectRefresh = null
            },
            title = { Text("刷新项目并继续对比？") },
            text = {
                Text(
                    "${request.occurrence.projectName} 的 MCP 配置在最近一次项目扫描后发生了变化。" +
                        "确认后将只读刷新该项目的扫描缓存，并自动继续本次对比。",
                )
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    onClick = { confirmProjectRefreshAndCompare(request) },
                ) { Text("刷新并继续") }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { pendingProjectRefresh = null },
                ) { Text("取消") }
            },
        )
    }
    val action = pendingAction
    val impact = pendingImpact
    if (action != null && impact != null) {
        McpManagementDialog(action, impact, onDismiss = { pendingAction = null; pendingImpact = null }) {
            scope.launch {
                isBusy = true
                runCatching {
                    withContext(Dispatchers.IO) {
                        if (action == McpManagementAction.DEACTIVATE) {
                            service.deactivateLocalArtifact(impact.artifact.id)
                        } else {
                            service.removeLocalArtifact(impact.artifact.id)
                        }
                    }
                }.onSuccess {
                    pendingAction = null
                    pendingImpact = null
                    reload(null)
                    statusMessage = if (action == McpManagementAction.DEACTIVATE) "中央 MCP 已停用。" else "中央 MCP 已移入回收区。"
                }.onFailure { error -> errorMessage = error.message ?: "中央 MCP 管理操作失败。" }
                isBusy = false
            }
        }
    }
    pendingScopedRemoval?.let { plan ->
        McpScopedRemovalConfirmationDialog(
            plan = plan,
            isBusy = isBusy,
            onDismiss = { pendingScopedRemoval = null },
            onConfirm = {
                scope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val result = removalService.execute(plan)
                            val subscriptionCleanupError = if (plan.scope == McpRemovalScope.PROJECT) {
                                runCatching {
                                    syncPlanningService.unsubscribe(
                                        projectId = requireNotNull(plan.projectId),
                                        artifactId = requireNotNull(plan.centralArtifactId),
                                        targetTool = plan.tool,
                                    )
                                }.exceptionOrNull()
                            } else {
                                null
                            }
                            val refreshError = if (plan.scope == McpRemovalScope.PROJECT) {
                                // 文件删除已经提交后，扫描失败必须作为刷新问题单独报告，不能误称删除失败。
                                runCatching {
                                    projectWorkspaceService.refreshProject(requireNotNull(plan.projectId))
                                }.exceptionOrNull()
                            } else {
                                null
                            }
                            Triple(result, subscriptionCleanupError, refreshError)
                        }
                    }.onSuccess { (_, subscriptionCleanupError, refreshError) ->
                        pendingScopedRemoval = null
                        if (subscriptionCleanupError == null && refreshError == null) {
                            if (plan.scope == McpRemovalScope.PROJECT) onProjectScanCacheChanged()
                            reload(selectedId)
                            statusMessage = "已从${plan.scope.displayName} ${plan.tool.displayName} 配置移除 MCP ${plan.serverName}。"
                        } else {
                            if (refreshError == null) {
                                onProjectScanCacheChanged()
                                reload(selectedId)
                            }
                            errorMessage = when {
                                subscriptionCleanupError != null && refreshError != null ->
                                    "MCP 已移除，但订阅清理和项目扫描刷新失败；请取消对应订阅并刷新项目。"
                                subscriptionCleanupError != null ->
                                    "MCP 已移除，但对应同步订阅清理失败；请在同步中心取消该订阅。"
                                else ->
                                    "MCP 已移除且订阅已清理，但项目扫描缓存刷新失败，请点击刷新项目。"
                            }
                        }
                    }.onFailure { error ->
                        errorMessage = error.message ?: "移除 ${plan.scope.displayName} MCP 失败。"
                    }
                    isBusy = false
                }
            },
        )
    }
}

/**
 * 中央 MCP 主表格。
 *
 * 鼠标按下时立即更新右侧详情选中项；双击再通过 [onEditRequested] 打开同一条中央 MCP 的编辑
 * 窗口。选中态使用按下事件而不是单击事件，是因为同时监听双击时，Compose 会将单击延迟到系统
 * 双击判定窗口结束后派发，连续切换 MCP 会产生明显滞后。编辑入口仍由父组件检查忙碌状态、
 * ACTIVE Server 是否存在并检查环境变量名，本表格不直接保存 Revision、不访问项目配置，也不读取
 * 密钥明文。
 *
 * @param items 当前筛选后的中央 MCP 行。
 * @param selectedId 右侧详情正在展示的中央制品 ID，可为空。
 * @param projectCounts 每个中央 MCP 在项目扫描缓存中的关联项目数。
 * @param userSyncStatesByArtifact 每个中央 MCP 在 Codex、Cursor、Claude 用户级标准配置中的内容状态。
 * @param testResultsByArtifact 当前电脑保存的测试结果，按中央制品 ID 分组。
 * @param isBusy 中央管理操作正在执行时为 `true`；此时右键菜单不提供任何动作。
 * @param onSelected 鼠标按下行时立即更新选中项。
 * @param onEditRequested 双击行时请求打开编辑器；调用方负责执行安全读取和忙碌态约束。
 * @param onPreviewRequested 右键行后打开该行当前 ACTIVE Server 的目标预览测试。
 * @param onDeactivateRequested 右键行后请求取消该行 ACTIVE Revision；仅对生效行提供。
 * @param onRemoveRequested 右键行后请求读取实时影响并移除该中央制品。
 * @param onRemoveUserMcpRequested 右键行后移除明确存在的同工具用户级同名 Server。
 * @param onCompareUserMcpRequested 二级菜单选择用户级工具后执行只读比较。
 * @param modifier 表格在左侧布局中的尺寸约束。
 */
@Composable
private fun McpTable(
    items: List<ManagedMcpLibraryItem>,
    selectedId: String?,
    projectCounts: Map<String, Int>,
    userSyncStatesByArtifact: Map<String, Map<ToolType, CentralUserMcpSyncState>>,
    testResultsByArtifact: Map<String, List<McpTestResultRecord>>,
    isBusy: Boolean,
    onSelected: (String) -> Unit,
    onEditRequested: (ManagedMcpLibraryItem) -> Unit,
    onPreviewRequested: (ManagedMcpLibraryItem) -> Unit,
    onDeactivateRequested: (ManagedMcpLibraryItem) -> Unit,
    onRemoveRequested: (ManagedMcpLibraryItem) -> Unit,
    onRemoveUserMcpRequested: (ManagedMcpLibraryItem, ToolType) -> Unit,
    onCompareUserMcpRequested: (ManagedMcpLibraryItem, ToolType) -> Unit,
    modifier: Modifier,
) {
    Surface(modifier, shape = RoundedCornerShape(8.dp), color = Color.White, border = BorderStroke(1.dp, McpPanelBorder)) {
        val columnState = rememberResizableTableColumnState(
            // 初始宽度按字段典型内容设置；三个 Global 表头需要比状态正文更宽。右侧详情展开导致
            // 空间不足时直接出现横向滚动，避免压缩后让用户误读全局配置状态。
            initialWidths = listOf(168.dp, 88.dp, 112.dp, 112.dp, 112.dp, 106.dp, 86.dp, 82.dp),
            minimumWidths = listOf(120.dp, 72.dp, 98.dp, 98.dp, 98.dp, 88.dp, 72.dp, 68.dp),
        )
        ResizableHorizontalTable(
            state = columnState,
            nonResizableWidth = McpTableHorizontalPadding * 2,
            modifier = Modifier.fillMaxSize(),
            header = { rowModifier, widths ->
                Row(
                    rowModifier
                        .height(40.dp)
                        .background(Color(0xFFF8FAFC))
                        .padding(horizontal = McpTableHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    McpLibraryTableHeaders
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
            if (items.isEmpty()) {
                Box(bodyModifier, contentAlignment = Alignment.Center) {
                    Text("暂无匹配的中央 MCP", color = McpMuted)
                }
            } else {
                LazyColumn(bodyModifier) {
                    items(items, key = { it.artifact.id }) { item ->
                        val active = item.artifact.activeVersionId != null
                        val connectivity = mcpConnectivityStatus(
                            activeRevisionId = item.activeRevision?.id,
                            records = testResultsByArtifact[item.artifact.id].orEmpty(),
                        )
                        val userStates = userSyncStatesByArtifact[item.artifact.id].orEmpty()
                        val existingUserTools = ToolType.entries.filter { tool ->
                            userStates[tool] in USER_MCP_REMOVABLE_STATES
                        }
                        AppContextMenuArea(
                            key = item.artifact.id,
                            enabled = !isBusy,
                            onOpen = { onSelected(item.artifact.id) },
                            items = {
                                buildList {
                                    if (active && item.server != null) {
                                        add(AppContextMenuItem("preview", "预览测试", onClick = { onPreviewRequested(item) }))
                                    }
                                    if (existingUserTools.isNotEmpty()) {
                                        add(
                                            AppContextMenuItem(
                                                id = "compare-user",
                                                label = "对比用户级配置",
                                                children = existingUserTools.map { tool ->
                                                    AppContextMenuItem(
                                                        id = "compare-user-${tool.name}",
                                                        label = tool.displayName,
                                                        onClick = { onCompareUserMcpRequested(item, tool) },
                                                    )
                                                },
                                            ),
                                        )
                                    }
                                    if (active && item.server != null) {
                                        add(AppContextMenuItem("deactivate", "取消生效", onClick = { onDeactivateRequested(item) }))
                                    }
                                    if (existingUserTools.isNotEmpty()) {
                                        add(
                                            AppContextMenuItem(
                                                id = "remove-user",
                                                label = "移除 MCP（用户级）",
                                                tone = AppContextMenuTone.DANGER,
                                                children = existingUserTools.map { tool ->
                                                    AppContextMenuItem(
                                                        id = "remove-user-${tool.name}",
                                                        label = tool.displayName,
                                                        tone = AppContextMenuTone.DANGER,
                                                        onClick = { onRemoveUserMcpRequested(item, tool) },
                                                    )
                                                },
                                            ),
                                        )
                                    }
                                    add(
                                        AppContextMenuItem(
                                            "remove-central",
                                            "移除中央制品",
                                            tone = AppContextMenuTone.DANGER,
                                            onClick = { onRemoveRequested(item) },
                                        ),
                                    )
                                }
                            },
                        ) {
                            Row(
                                Modifier.fillMaxWidth()
                                .background(if (item.artifact.id == selectedId) McpSelectedBackground else Color.Transparent)
                                .pointerInput(item.artifact.id, item.server) {
                                    detectTapGestures(
                                        onPress = {
                                            // 单击和双击都会先触发按下；立即选中可避免等待双击超时，
                                            // 同时保证双击打开编辑器前，右侧详情已经指向当前行。
                                            onSelected(item.artifact.id)
                                        },
                                        onDoubleTap = {
                                            // 双击动作绑定被点击行本身，并复用详情面板同一编辑入口。
                                            onEditRequested(item)
                                        },
                                    )
                                }
                                .padding(horizontal = McpTableHorizontalPadding, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            McpCell(item.artifact.name, widths[0]); McpCell(item.server?.transport?.name ?: "—", widths[1])
                            val userStates = userSyncStatesByArtifact[item.artifact.id].orEmpty()
                            listOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE).forEachIndexed { index, tool ->
                                val state = userStates[tool] ?: CentralUserMcpSyncState.UNAVAILABLE
                                McpCell(
                                    state.displayName,
                                    widths[index + 2],
                                    color = mcpUserSyncStateColor(state),
                                )
                            }
                            McpCell(
                                connectivity.displayName,
                                widths[5],
                                color = when (connectivity) {
                                    McpConnectivityStatus.CONNECTED -> McpSuccess
                                    McpConnectivityStatus.NOT_CONNECTED,
                                    McpConnectivityStatus.INACTIVE,
                                    -> McpWarning
                                    else -> McpMuted
                                },
                            )
                            McpCell("${projectCounts[item.artifact.id] ?: 0} 项目", widths[6])
                            McpCell(if (active) "已启用" else "已停用", widths[7], color = if (active) McpSuccess else McpWarning)
                            }
                        }
                        HorizontalDivider(color = Color(0xFFF1F5F9))
                    }
                }
            }
            },
        )
    }
}

/**
 * MCP 中央主表的稳定列定义。
 *
 * 三个 `Global` 工具列明确表示当前用户全局配置中的内容状态，不表示项目配置、格式兼容性或联通
 * 结果。Revision 仅在右侧详情中展示，避免主列表把版本元数据混入用户级部署状态速查。
 */
internal val McpLibraryTableHeaders = listOf(
    "名称",
    "传输",
    "Codex Global",
    "Cursor Global",
    "Claude Global",
    "联通状态",
    "项目",
    "状态",
)

/** 同步状态颜色只用于扫描效率；文字始终保留完整语义，不能仅靠颜色区分。 */
@Composable
private fun mcpUserSyncStateColor(state: CentralUserMcpSyncState): Color = when (state) {
    CentralUserMcpSyncState.SYNCED -> McpSuccess
    CentralUserMcpSyncState.DIFFERENT -> McpWarning
    CentralUserMcpSyncState.UNAVAILABLE,
    CentralUserMcpSyncState.UNSUPPORTED,
    -> MaterialTheme.colorScheme.error
    CentralUserMcpSyncState.NOT_SYNCED,
    CentralUserMcpSyncState.INACTIVE,
    -> McpMuted
}

/** 表格单元格；宽度与可拖动表头一一对应，长文本只在单行内省略。 */
@Composable
private fun RowScope.McpCell(text: String, width: androidx.compose.ui.unit.Dp, color: Color = Color.Unspecified) {
    Text(
        text,
        modifier = Modifier.width(width).padding(end = 8.dp),
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * MCP 右侧详情面板。
 *
 * 面板宽度和是否组合由父级共享分栏控制；[onCollapse] 只收起布局，不清空 [selected]、当前页签、
 * 测试结果或 Revision 数据。“项目”页签展示扫描缓存关系，不把同步订阅冒充项目依赖。全部操作仍
 * 通过父级应用服务执行，本组件不直接写项目、中央 Revision 或本机测试结果文件。
 *
 * @param selected 当前中央 MCP；为空时展示可收起的选择提示。
 * @param selectedTab 当前详情页签，由父页面持有以跨折叠保留。
 * @param revisions 当前中央 MCP 的 Revision 历史。
 * @param projectReferences 项目扫描缓存中的同名 MCP 引用。
 * @param userSyncStates 当前中央 MCP 在三个工具用户级标准配置中的内容状态。
 * @param testResults 当前电脑保存的该中央 MCP 最近测试摘要。
 * @param isBusy 中央管理操作是否执行中；为 true 时禁止写操作。
 * @param onTabSelected 页签切换回调，无 IO 副作用。
 * @param onCollapse 收起到页面最右侧窄条的回调。
 * @param onSync 导航到同步流程的回调。
 * @param onEdit 打开中央 MCP 编辑器的回调。
 * @param onViewProjectSource 查看项目页签中被右击物理来源的共享配置正文。
 * @param onCompareProjectWithCentral 将被右击物理来源与当前中央 ACTIVE Server 做结构化对比。
 * @param onCompareProjectWithUser 将被右击物理来源与同工具用户级同名 Server 做结构化对比。
 * @param onOpenProjectFolder 打开被右击物理来源所在文件夹。
 * @param onRemoveProjectMcp 安全移除被右击的项目级单 Server。
 * @param onRemoveUserMcp 安全移除同工具用户级标准配置中的同名 Server。
 * @param modifier 共享分栏分配的详情尺寸。
 */
@Composable
private fun McpDetails(
    selected: ManagedMcpLibraryItem?,
    selectedTab: McpDetailTab,
    revisions: List<ArtifactRevision>,
    projectReferences: List<McpProjectReference>,
    userSyncStates: Map<ToolType, CentralUserMcpSyncState>,
    testResults: List<McpTestResultRecord>,
    isBusy: Boolean,
    onTabSelected: (McpDetailTab) -> Unit,
    onCollapse: () -> Unit,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onViewProjectSource: (McpProjectReference) -> Unit,
    onCompareProjectWithCentral: (McpProjectReference) -> Unit,
    onCompareProjectWithUser: (McpProjectReference) -> Unit,
    onOpenProjectFolder: (McpProjectReference) -> Unit,
    onRemoveProjectMcp: (McpProjectReference) -> Unit,
    onRemoveUserMcp: (ToolType) -> Unit,
    modifier: Modifier,
) {
    Surface(modifier, shape = RoundedCornerShape(8.dp), color = Color.White, border = BorderStroke(1.dp, McpPanelBorder)) {
        if (selected == null) {
            Box(Modifier.fillMaxSize()) {
                Text(
                    "选择一个中央 MCP 查看详情",
                    modifier = Modifier.align(Alignment.Center),
                    color = McpMuted,
                )
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    CollapseRightDetailButton(onCollapse)
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            selected.artifact.name,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${selected.server?.transport?.name ?: "已停用"} · ${selected.supportedTools.joinToString(" / ") { it.displayName }.ifBlank { "无可用目标" }}",
                            color = McpMuted,
                            fontSize = 11.sp,
                        )
                    }
                    CollapseRightDetailButton(onCollapse)
                }
                // 页签沿用 Rule 详情的文字按钮样式：选中态只通过主色和字重表达，避免 MCP 原有
                // 整块蓝色背景与同一制品库中的 Rule 产生两套交互视觉。
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    McpDetailTab.entries.forEach { tab ->
                        TextButton(
                            onClick = { onTabSelected(tab) },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    tab.displayName,
                                    color = if (tab == selectedTab) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    fontWeight = if (tab == selectedTab) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (
                                    tab == McpDetailTab.PROJECTS &&
                                    mcpProjectsTabHasDifferenceTip(projectReferences, userSyncStates)
                                ) {
                                    McpProjectDifferenceTip()
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = McpPanelBorder)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    when (selectedTab) {
                        McpDetailTab.CONFIGURATION -> McpConfigurationDetails(selected)
                        McpDetailTab.TEST_RESULTS -> McpTestResultDetails(
                            records = testResults,
                            activeRevision = selected.activeRevision,
                        )
                        McpDetailTab.REVISIONS -> McpRevisionDetails(revisions)
                        McpDetailTab.PROJECTS -> McpProjectDetails(
                            references = projectReferences,
                            userSyncStates = userSyncStates,
                            enabled = !isBusy,
                            onView = onViewProjectSource,
                            onCompareWithCentral = onCompareProjectWithCentral,
                            onCompareWithUser = onCompareProjectWithUser,
                            onOpenFolder = onOpenProjectFolder,
                            onRemoveProjectMcp = onRemoveProjectMcp,
                            onRemoveUserMcp = onRemoveUserMcp,
                        )
                    }
                }
                HorizontalDivider(color = McpPanelBorder)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onSync, enabled = selected.artifact.activeVersionId != null && !isBusy, modifier = Modifier.weight(1f)) {
                        Text("同步")
                    }
                    OutlinedButton(onClick = onEdit, enabled = selected.server != null && !isBusy) { Text("编辑") }
                }
            }
        }
    }
}

/**
 * 在中央 MCP 右侧展示当前电脑保存的最近测试结果。
 *
 * 每个目标工具最多一条记录。结果绑定测试时的 Revision；与当前 ACTIVE Revision 不同的历史记录
 * 仍用于排障，但必须显示“已过期”，其联通状态不能被理解为当前配置已经通过。
 */
@Composable
private fun McpTestResultDetails(
    records: List<McpTestResultRecord>,
    activeRevision: ArtifactRevision?,
) {
    if (records.isEmpty()) {
        Text(
            "尚无本机测试结果。可右键中央 MCP 列表行并选择“预览测试”执行测试。",
            color = McpMuted,
            fontSize = 11.sp,
        )
        return
    }
    val recordsByTool = records.associateBy(McpTestResultRecord::tool)
    ToolType.entries.forEach { tool ->
        val record = recordsByTool[tool] ?: return@forEach
        val isCurrentRevision = activeRevision?.id == record.revisionId
        val protocolLabel = when (record.protocolProbeStatus) {
            McpPreviewServerProbeStatus.CONNECTED -> "联通通过"
            null -> "协议未执行"
            else -> "联通失败"
        }
        val protocolColor = when {
            !isCurrentRevision -> McpMuted
            record.protocolConnected -> McpSuccess
            else -> McpWarning
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tool.displayName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    if (isCurrentRevision) protocolLabel else "已过期 · $protocolLabel",
                    color = protocolColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp,
                )
            }
            McpDetailLine(
                "测试配置",
                "r${record.catalogRevision}${if (isCurrentRevision) "（当前）" else "（非当前 Revision）"}",
            )
            McpDetailLine("测试时间", MCP_TEST_TIME_FORMATTER.format(record.testedAt))
            McpDetailLine(
                "CLI 检查",
                when (record.cliValidationStatus) {
                    McpToolValidationStatus.VALID -> "通过"
                    null -> "未执行"
                    else -> "需处理（${record.cliValidationStatus.name}）"
                },
            )
            record.protocolProbeMessage?.takeIf(String::isNotBlank)?.let { message ->
                Text(
                    "协议说明：$message",
                    color = if (record.protocolConnected && isCurrentRevision) McpSuccess else McpMuted,
                    fontSize = 10.sp,
                )
            }
            Text(
                when {
                    !record.protocolConnected -> "Tools：协议未连接，无法读取"
                    record.toolsCapabilityDeclared == false -> "Tools：Server 未声明 tools 能力"
                    record.toolNames.isEmpty() -> "Tools（0）：Server 返回空列表"
                    record.toolListTruncated -> "Tools（展示 ${record.toolNames.size} 个，列表未完全加载）"
                    else -> "Tools（${record.toolNames.size}）"
                },
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
            )
            if (record.protocolConnected && record.toolNames.isNotEmpty()) {
                Text(
                    record.toolNames.joinToString(separator = "\n"),
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                    color = if (isCurrentRevision) MaterialTheme.colorScheme.onSurface else McpMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                )
            }
        }
        HorizontalDivider(color = Color(0xFFF1F5F9))
    }
}

/** 配置详情只展示脱敏统一字段；Secret 值固定显示引用键。 */
@Composable
private fun McpConfigurationDetails(item: ManagedMcpLibraryItem) {
    val server = item.server
    if (server == null) {
        Text(item.warnings.firstOrNull() ?: "当前没有 ACTIVE Revision。", color = McpWarning)
        return
    }
    McpDetailLine("名称", server.name)
    McpDetailLine("传输", server.transport.name)
    McpDetailLine("命令", server.command ?: "—")
    McpDetailLine("参数", server.arguments.joinToString(" ").ifBlank { "—" })
    McpDetailLine("URL", server.url ?: "—")
    McpDetailLine("工作目录", server.workingDirectory ?: "—")
    Text("环境变量", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
    if (server.environment.isEmpty()) Text("无", color = McpMuted, fontSize = 11.sp)
    server.environment.forEach { (key, value) -> McpDetailLine(key, value.safeText()) }
    Text("Headers", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
    if (server.headers.isEmpty()) Text("无", color = McpMuted, fontSize = 11.sp)
    server.headers.forEach { (key, value) -> McpDetailLine(key, value.safeText()) }
}

/** Revision 历史按仓储倒序展示，Hash 只显示摘要以保持详情宽度稳定。 */
@Composable
private fun McpRevisionDetails(revisions: List<ArtifactRevision>) {
    if (revisions.isEmpty()) Text("暂无 Revision", color = McpMuted)
    revisions.forEach { revision ->
        Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("r${revision.catalogRevision}", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text(revision.status.displayName, fontSize = 11.sp, color = McpMuted)
            }
            Text(revision.contentHash.take(18), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = McpMuted)
        }
        HorizontalDivider(color = Color(0xFFF1F5F9))
    }
}

/**
 * 展示项目扫描中对当前中央 MCP 的引用。
 *
 * 相同项目的不同工具配置合并到一个项目块；每个物理来源仍单独展示连接关系和路径。这里不读取
 * 同步订阅，不声称已经部署，只回答“项目扫描缓存中哪些项目配置正在声明同名 MCP”。每条物理来源
 * 同时按工具展示中央到用户级的只读内容状态；只有项目内容与中央一致且同工具用户级也已同步时，
 * 才提示“项目级可移除”，避免在两端内容不一致时给出破坏性建议。项目内任一
 * 来源与中央 ACTIVE 内容不同时，由上方“项目”页签统一显示红色 Tips 图标；项目标题保持纯名称。
 * 右键项目块按具体物理来源提供查看、中央对比和打开文件夹，多个工具来源会在菜单文字中标明工具，
 * 禁止默认操作第一项。
 */
@Composable
private fun McpProjectDetails(
    references: List<McpProjectReference>,
    userSyncStates: Map<ToolType, CentralUserMcpSyncState>,
    enabled: Boolean,
    onView: (McpProjectReference) -> Unit,
    onCompareWithCentral: (McpProjectReference) -> Unit,
    onCompareWithUser: (McpProjectReference) -> Unit,
    onOpenFolder: (McpProjectReference) -> Unit,
    onRemoveProjectMcp: (McpProjectReference) -> Unit,
    onRemoveUserMcp: (ToolType) -> Unit,
) {
    if (references.isEmpty()) {
        Text(
            "项目扫描中尚未发现引用此 MCP 的项目；用户级或手工导入的 MCP 可能没有项目来源。",
            color = McpMuted,
        )
        return
    }
    // 右键与左键共用稳定项目 ID 选择。菜单关闭后仍保留高亮，用户可以确认后再重新打开操作。
    var selectedProjectId by remember(references) { mutableStateOf<String?>(null) }
    references.groupBy(McpProjectReference::projectId).values.forEach { projectReferences ->
        val project = projectReferences.first()
        val referencesByTool = remember(projectReferences) { mcpProjectReferencesByTool(projectReferences) }
        AppContextMenuArea(
            key = project.projectId,
            enabled = enabled,
            onOpen = { selectedProjectId = project.projectId },
            items = {
                McpProjectContextAction.entries.mapNotNull { action ->
                    val tools = mcpProjectContextTools(action, referencesByTool, userSyncStates)
                    if (tools.isEmpty()) return@mapNotNull null
                    val danger = action in setOf(
                        McpProjectContextAction.REMOVE_PROJECT,
                        McpProjectContextAction.REMOVE_USER,
                    )
                    AppContextMenuItem(
                        id = action.name,
                        label = action.displayName,
                        tone = if (danger) AppContextMenuTone.DANGER else AppContextMenuTone.NORMAL,
                        children = tools.map { tool ->
                            val reference = referencesByTool.getValue(tool)
                            AppContextMenuItem(
                                id = "${action.name}-${tool.name}",
                                label = tool.displayName,
                                tone = if (danger) AppContextMenuTone.DANGER else AppContextMenuTone.NORMAL,
                                onClick = {
                                    when (action) {
                                        McpProjectContextAction.VIEW -> onView(reference)
                                        McpProjectContextAction.COMPARE -> onCompareWithCentral(reference)
                                        McpProjectContextAction.COMPARE_USER -> onCompareWithUser(reference)
                                        McpProjectContextAction.OPEN_FOLDER -> onOpenFolder(reference)
                                        McpProjectContextAction.REMOVE_PROJECT -> onRemoveProjectMcp(reference)
                                        McpProjectContextAction.REMOVE_USER -> onRemoveUserMcp(tool)
                                    }
                                },
                            )
                        },
                    )
                }
            },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(
                        color = if (selectedProjectId == project.projectId) {
                            McpSelectedBackground
                        } else {
                            Color.Transparent
                        },
                        shape = RoundedCornerShape(6.dp),
                    )
                    .clickable { selectedProjectId = project.projectId }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(project.projectName, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                projectReferences.forEach { reference ->
                    val userLevelHint = mcpProjectUserLevelHint(
                        projectState = reference.state,
                        userState = userSyncStates[reference.tool] ?: CentralUserMcpSyncState.UNAVAILABLE,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(reference.tool.displayName, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp)
                        Text(
                            mcpProjectRelationLabel(reference.state),
                            color = relationColor(reference.state),
                            fontSize = 11.sp,
                        )
                    }
                    McpProjectUserLevelBadge(userLevelHint)
                    Text(
                        reference.sourcePath.toString(),
                        color = McpMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        HorizontalDivider(color = Color(0xFFF1F5F9))
    }
}

/** MCP 项目右键菜单的一级操作；工具只在悬停或点击一级项后作为二级选项展示。 */
internal enum class McpProjectContextAction(val displayName: String) {
    VIEW("查看"),
    COMPARE("对比中央制品库"),
    COMPARE_USER("对比用户级配置"),
    OPEN_FOLDER("打开文件夹"),
    REMOVE_PROJECT("移除 MCP（项目级）"),
    REMOVE_USER("移除 MCP（用户级）"),
}

/**
 * 把同一项目的物理来源归一为“工具 → 来源”。
 *
 * 标准 MCP 入口在一个项目和工具内只有一个共享配置文件；若旧扫描缓存意外包含重复项，按输入稳定
 * 顺序保留第一项，避免右键菜单再次为同一工具生成重复按钮。真实查看、对比和删除仍携带完整强类型
 * [McpProjectReference] 进入服务层复核，不能从展示文本猜测路径。
 */
internal fun mcpProjectReferencesByTool(
    references: List<McpProjectReference>,
): Map<ToolType, McpProjectReference> = references
    .sortedBy { reference -> reference.tool.ordinal }
    .distinctBy(McpProjectReference::tool)
    .associateBy(McpProjectReference::tool)

/**
 * 返回一级操作可展示的工具集合。
 *
 * 项目级查看、对比、打开和移除均来自项目物理来源；用户级移除只允许已明确存在同名 Server 的
 * 工具。无法判断状态必须隐藏，避免把菜单可见性误当成删除授权。
 */
internal fun mcpProjectContextTools(
    action: McpProjectContextAction,
    referencesByTool: Map<ToolType, McpProjectReference>,
    userSyncStates: Map<ToolType, CentralUserMcpSyncState>,
): List<ToolType> = referencesByTool.keys
    .asSequence()
    .filter { tool ->
        action !in setOf(McpProjectContextAction.COMPARE_USER, McpProjectContextAction.REMOVE_USER) ||
            userSyncStates[tool] in USER_MCP_REMOVABLE_STATES
    }
    .sortedBy(ToolType::ordinal)
    .toList()

/**
 * 按中央 MCP 的精确 Server 名从用户环境快照绑定各工具物理来源。
 *
 * 同一工具异常出现多个来源时按规范化路径稳定保留第一项；该选择仅用于工具弹窗身份，点击后服务层
 * 仍会验证唯一标准入口和实时 Server。中央无 ACTIVE Server 时返回空，禁止比较停用内容。
 */
internal fun userMcpSourcesByTool(
    item: ManagedMcpLibraryItem,
    snapshot: UserEnvironmentScanResult,
): Map<ToolType, UserConfigurationArtifact> {
    val serverName = item.server?.name ?: return emptyMap()
    val result = linkedMapOf<ToolType, UserConfigurationArtifact>()
    snapshot.artifacts
        .asSequence()
        .filter { source -> source.type == ArtifactType.MCP && source.name == serverName }
        .sortedBy { source -> source.path.toAbsolutePath().normalize().toString().lowercase(Locale.ROOT) }
        .forEach { source ->
            source.tools.sortedBy(ToolType::ordinal).forEach { tool -> result.putIfAbsent(tool, source) }
        }
    return result
}

/**
 * 项目 MCP 物理来源对应的用户级提示。
 *
 * [REMOVABLE] 是唯一带删除建议的状态，要求项目内容与中央 ACTIVE 一致且同工具用户级内容也与
 * 中央一致。其它状态只陈述事实，不能暗示删除项目配置是安全的。
 */
internal enum class McpProjectUserLevelHint(val displayName: String) {
    REMOVABLE("已同步至用户级，项目级可移除"),
    SYNCED_PROJECT_DIFFERENT("用户级已同步，项目级内容需核对"),
    DIFFERENT("用户级存在不同配置"),
    UNSUPPORTED("用户级配置需转换"),
    NOT_SYNCED("用户级未同步"),
    UNAVAILABLE("用户级状态无法判断"),
    INACTIVE("中央已停用，无法判断用户级同步"),
}

/** 只有明确证明同名用户级 Server 存在的状态才提供移除入口；无法判断时必须安全隐藏。 */
private val USER_MCP_REMOVABLE_STATES = setOf(
    CentralUserMcpSyncState.SYNCED,
    CentralUserMcpSyncState.DIFFERENT,
)

/**
 * 合并项目与用户级两个独立事实，生成项目页签可展示的安全建议。
 *
 * @param projectState 项目物理来源相对中央 ACTIVE 的内容关系。
 * @param userState 同一工具用户级标准配置相对中央 ACTIVE 的内容关系。
 * @return 不包含路径、配置正文或环境变量值的稳定提示枚举。
 */
internal fun mcpProjectUserLevelHint(
    projectState: DiscoveredMcpLibraryState,
    userState: CentralUserMcpSyncState,
): McpProjectUserLevelHint = when (userState) {
    CentralUserMcpSyncState.SYNCED -> if (projectState == DiscoveredMcpLibraryState.SAME_AS_CENTRAL) {
        McpProjectUserLevelHint.REMOVABLE
    } else {
        McpProjectUserLevelHint.SYNCED_PROJECT_DIFFERENT
    }
    CentralUserMcpSyncState.DIFFERENT -> McpProjectUserLevelHint.DIFFERENT
    CentralUserMcpSyncState.UNSUPPORTED -> McpProjectUserLevelHint.UNSUPPORTED
    CentralUserMcpSyncState.NOT_SYNCED -> McpProjectUserLevelHint.NOT_SYNCED
    CentralUserMcpSyncState.UNAVAILABLE -> McpProjectUserLevelHint.UNAVAILABLE
    CentralUserMcpSyncState.INACTIVE -> McpProjectUserLevelHint.INACTIVE
}

/** 展示项目物理来源的用户级状态标签；颜色仅辅助区分，完整语义始终由文字提供。 */
@Composable
private fun McpProjectUserLevelBadge(hint: McpProjectUserLevelHint) {
    val (background, foreground) = when (hint) {
        McpProjectUserLevelHint.REMOVABLE -> Color(0xFFDCFCE7) to McpSuccess
        McpProjectUserLevelHint.SYNCED_PROJECT_DIFFERENT,
        McpProjectUserLevelHint.DIFFERENT,
        McpProjectUserLevelHint.INACTIVE,
        McpProjectUserLevelHint.UNSUPPORTED,
        -> Color(0xFFFEF3C7) to McpWarning
        McpProjectUserLevelHint.NOT_SYNCED,
        McpProjectUserLevelHint.UNAVAILABLE,
        -> Color(0xFFF1F5F9) to McpMuted
    }
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = background,
    ) {
        Text(
            hint.displayName,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            color = foreground,
            fontSize = 9.sp,
        )
    }
}

/**
 * 判断项目标题是否需要显示内容差异感叹号。
 *
 * 项目来源与中央 ACTIVE 不同，或项目对应工具的用户级同名 Server 与中央不同，都会提示用户展开
 * 核对。未入库、中央停用、用户级缺失或无法判断都不是已证明的“内容不同”，不能混用同一标记。
 * 用户级状态只检查当前项目引用实际涉及的工具，避免其它无关工具的差异污染项目页签。
 *
 * @param references 当前中央 MCP 在项目扫描缓存中的全部物理来源；允许为空。
 * @param userSyncStates 当前中央 MCP 按工具比较用户级配置得到的状态；缺项按无法判断处理。
 * @return 任一项目来源或其对应用户级配置已证明与中央内容不同则返回 `true`。
 */
internal fun mcpProjectsTabHasDifferenceTip(
    references: List<McpProjectReference>,
    userSyncStates: Map<ToolType, CentralUserMcpSyncState>,
): Boolean = references.any { reference ->
    reference.state == DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL ||
        userSyncStates[reference.tool] == CentralUserMcpSyncState.DIFFERENT
}

/**
 * “项目”页签旁的红色 Tips 图标。
 *
 * 图标只承担注意力提示，悬停文案补充其具体含义；项目关系行仍保留“内容不同”文字，不能只依赖
 * 颜色或图形传达状态。14dp 圆形与页签文字同基线，不扩大详情顶部高度。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun McpProjectDifferenceTip() {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text("存在内容不同的项目或用户级配置", fontSize = 11.sp) } },
        state = rememberTooltipState(),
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
 * 展示一个具体 MCP Server 来源与中央 ACTIVE 或用户级 Server 的脱敏结构化差异。
 *
 * 左侧固定为发起操作的来源，右侧身份由 [McpCentralComparisonPresentation] 显式提供，避免中央与
 * 用户级两类对比共用窗口时方向含糊。环境变量引用只显示来源键；用户明确保留为 Literal 的值属于
 * MCP 正文语义，可能出现在窗口中，因此提示用户谨慎复制。组件不读取文件、不执行命令，也不保存
 * 或记录差异正文。
 */
@Composable
internal fun McpCentralComparisonDialog(
    comparison: McpCentralComparisonPresentation,
    onDismiss: () -> Unit,
) {
    DialogWindow(
        onCloseRequest = onDismiss,
        title = comparison.dialogTitle,
        state = rememberDialogState(width = 980.dp, height = 700.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(comparison.heading, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    comparison.sourceLabel,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    comparison.rightScopeLabel,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    comparison.sourcePath.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = McpMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    comparison.directionDescription,
                    color = McpWarning,
                    fontSize = 11.sp,
                )
                val differencePresentations = comparison.differences.map(::mcpDifferencePresentation)
                val canonicalDiff = remember(comparison.sourceCanonicalText, comparison.centralCanonicalText) {
                    buildMcpCanonicalFileDiff(
                        sourceText = comparison.sourceCanonicalText,
                        centralText = comparison.centralCanonicalText,
                    )
                }
                if (differencePresentations.isNotEmpty()) {
                    val actualCount = differencePresentations.count { presentation -> !presentation.usuallyEquivalent }
                    val equivalentCount = differencePresentations.size - actualCount
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(6.dp),
                        color = if (actualCount > 0) Color(0xFFFEF2F2) else Color(0xFFFFFBEB),
                        border = BorderStroke(
                            1.dp,
                            if (actualCount > 0) Color(0xFFFECACA) else Color(0xFFFDE68A),
                        ),
                    ) {
                        Text(
                            text = buildString {
                                if (actualCount > 0) {
                                    val actualLabels = differencePresentations
                                        .filterNot(McpDifferencePresentation::usuallyEquivalent)
                                        .take(3)
                                        .joinToString("、", transform = McpDifferencePresentation::label)
                                    append("内容不同的主要原因：$actualLabels")
                                    if (actualCount > 3) append("等 $actualCount 项实际配置差异")
                                    append("。")
                                } else {
                                    append("只发现宿主默认值的表达差异，通常不会改变运行行为。")
                                }
                                if (equivalentCount > 0 && actualCount > 0) {
                                    append(" 另有 $equivalentCount 项通常等效的默认值差异。")
                                }
                            },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            color = if (actualCount > 0) Color(0xFFB91C1C) else Color(0xFF92400E),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SkillSideBySideFileDiffPanel(
                    file = canonicalDiff,
                    left = SkillDiffSideDescriptor(
                        title = comparison.leftTitle,
                        metadata = comparison.sourceLabel,
                        path = comparison.sourcePath.toString(),
                    ),
                    right = SkillDiffSideDescriptor(
                        title = comparison.rightTitle,
                        metadata = comparison.centralName,
                        path = comparison.rightPath,
                    ),
                    applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

/** 把内部差异枚举转换为用户可理解的短标签；字段路径继续保留以便排障。 */
private fun mcpDifferenceTypeLabel(difference: McpDifference): String = when (difference.type) {
    com.ttxp.aisync.domain.McpDifferenceType.SERVER_ADDED -> "中央新增"
    com.ttxp.aisync.domain.McpDifferenceType.SERVER_REMOVED -> "中央移除"
    com.ttxp.aisync.domain.McpDifferenceType.FIELD_CHANGED -> "字段变化"
}

/** MCP 对比行的用户可读说明；[usuallyEquivalent] 只标记协议已证明等效的默认表达。 */
internal data class McpDifferencePresentation(
    val label: String,
    val explanation: String,
    val usuallyEquivalent: Boolean,
)

/**
 * 把内部字段路径解释为用户能判断影响的中文说明。
 *
 * `enabled` 未配置与显式 `true` 已由语义指纹规则证明等效，因此单独降级提示；未知扩展字段仍会
 * 原样写回且参与语义指纹，必须显示具体键名并明确它是“内容不同”的实际原因。
 */
internal fun mcpDifferencePresentation(difference: McpDifference): McpDifferencePresentation {
    val enabledDefaultEquivalent = difference.fieldPath == "enabled" &&
        setOf(difference.beforeSummary, difference.afterSummary) == setOf(null, "true")
    if (enabledDefaultEquivalent) {
        return McpDifferencePresentation(
            label = "启用状态（enabled）",
            explanation = "一侧未显式配置，另一侧明确为 true；三种宿主默认都启用，这通常不会改变运行行为，也不是本次“内容不同”的主要原因。",
            usuallyEquivalent = true,
        )
    }

    val unknownFieldPrefix = when {
        difference.fieldPath.startsWith("unknownFields.") -> "unknownFields."
        difference.fieldPath.startsWith("unknownTopLevelFields.") -> "unknownTopLevelFields."
        else -> null
    }
    if (unknownFieldPrefix != null) {
        val fieldName = difference.fieldPath.removePrefix(unknownFieldPrefix)
        val scope = if (unknownFieldPrefix == "unknownFields.") "Server 扩展字段" else "配置文件顶层扩展字段"
        val direction = when {
            difference.beforeSummary == null -> "来源未配置，中央包含该字段"
            difference.afterSummary == null -> "来源包含该字段，中央未配置"
            else -> "来源与中央的字段值不同"
        }
        return McpDifferencePresentation(
            label = "$scope「$fieldName」",
            explanation = "$direction。应用当前不理解它的业务含义，但会原样保留并纳入内容判定；这是“内容不同”的实际原因之一。",
            usuallyEquivalent = false,
        )
    }

    val friendlyName = when (difference.fieldPath) {
        "transport" -> "连接方式（transport）"
        "command" -> "启动命令（command）"
        "arguments" -> "命令参数（arguments）"
        "url" -> "服务地址（url）"
        "workingDirectory" -> "工作目录（workingDirectory）"
        "enabled" -> "启用状态（enabled）"
        "required" -> "强制可用（required）"
        "forwardedEnvironmentVariables" -> "转发环境变量"
        "enabledTools" -> "工具白名单"
        "disabledTools" -> "工具黑名单"
        "bearerToken" -> "Bearer Token 引用"
        else -> difference.fieldPath
    }
    val direction = when {
        difference.beforeSummary == null -> "来源未配置，中央新增了该项。"
        difference.afterSummary == null -> "来源配置了该项，中央没有该项。"
        else -> "来源与中央的值不同。"
    }
    return McpDifferencePresentation(
        label = "$friendlyName · ${mcpDifferenceTypeLabel(difference)}",
        explanation = "$direction 此项会参与 MCP 内容判定，请根据期望配置决定是否导入或同步。",
        usuallyEquivalent = false,
    )
}

/** LCS 行对齐允许的最大矩阵单元；超过时改用线性逐行对齐，仍完整展示两侧配置。 */
private const val MAX_MCP_CANONICAL_DIFF_MATRIX_CELLS = 1_000_000L

/**
 * 把两份完整 MCP canonical JSON 转换成现有 IDEA 风格双栏 Diff 所需的只读文件模型。
 *
 * 正常配置使用 LCS 对齐新增/删除行；异常巨大的扩展配置若超过矩阵上限，采用线性逐行配对，避免
 * 二次方内存占用。两种路径都保留全部配置行，不折叠上下文，也不读取或写入任何文件。
 */
internal fun buildMcpCanonicalFileDiff(
    sourceText: String,
    centralText: String,
): SkillVariantFileDiff {
    val sourceLines = splitMcpCanonicalLines(sourceText)
    val centralLines = splitMcpCanonicalLines(centralText)
    val matrixCells = (sourceLines.size.toLong() + 1L) * (centralLines.size.toLong() + 1L)
    val previewLines = if (matrixCells <= MAX_MCP_CANONICAL_DIFF_MATRIX_CELLS) {
        buildMcpCanonicalLcsLines(sourceLines, centralLines)
    } else {
        buildMcpCanonicalLinearLines(sourceLines, centralLines)
    }
    return SkillVariantFileDiff(
        relativePath = "mcp.json",
        changeType = SkillVariantFileChangeType.MODIFIED,
        leftHash = sha256Text(sourceText),
        rightHash = sha256Text(centralText),
        previewLines = previewLines,
        previewMessage = if (matrixCells > MAX_MCP_CANONICAL_DIFF_MATRIX_CELLS) {
            "配置规模较大，已使用逐行对齐；全部规范化配置仍完整展示。"
        } else {
            null
        },
    )
}

/** 统一 canonical 换行并去掉格式化 JSON 末尾的结构性空行。 */
private fun splitMcpCanonicalLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    return if (normalized.endsWith('\n')) lines.dropLast(1) else lines
}

/** 使用最长公共子序列生成完整且稳定的左右变化行。 */
private fun buildMcpCanonicalLcsLines(
    source: List<String>,
    central: List<String>,
): List<SkillVariantLineDiff> {
    val lcs = Array(source.size + 1) { IntArray(central.size + 1) }
    for (sourceIndex in source.indices.reversed()) {
        for (centralIndex in central.indices.reversed()) {
            lcs[sourceIndex][centralIndex] = if (source[sourceIndex] == central[centralIndex]) {
                lcs[sourceIndex + 1][centralIndex + 1] + 1
            } else {
                maxOf(lcs[sourceIndex + 1][centralIndex], lcs[sourceIndex][centralIndex + 1])
            }
        }
    }
    return buildList {
        var sourceIndex = 0
        var centralIndex = 0
        while (sourceIndex < source.size || centralIndex < central.size) {
            when {
                sourceIndex < source.size && centralIndex < central.size &&
                    source[sourceIndex] == central[centralIndex] -> {
                    add(
                        SkillVariantLineDiff(
                            SkillVariantLineChangeType.CONTEXT,
                            sourceIndex + 1,
                            centralIndex + 1,
                            source[sourceIndex],
                        ),
                    )
                    sourceIndex++
                    centralIndex++
                }
                centralIndex >= central.size ||
                    (sourceIndex < source.size &&
                        lcs[sourceIndex + 1][centralIndex] >= lcs[sourceIndex][centralIndex + 1]) -> {
                    add(
                        SkillVariantLineDiff(
                            SkillVariantLineChangeType.LEFT_ONLY,
                            sourceIndex + 1,
                            null,
                            source[sourceIndex],
                        ),
                    )
                    sourceIndex++
                }
                else -> {
                    add(
                        SkillVariantLineDiff(
                            SkillVariantLineChangeType.RIGHT_ONLY,
                            null,
                            centralIndex + 1,
                            central[centralIndex],
                        ),
                    )
                    centralIndex++
                }
            }
        }
    }
}

/** 超大配置的线性降级：相同行保留上下文，不同行成对标记为来源删除和中央新增。 */
private fun buildMcpCanonicalLinearLines(
    source: List<String>,
    central: List<String>,
): List<SkillVariantLineDiff> = buildList {
    repeat(maxOf(source.size, central.size)) { index ->
        val sourceLine = source.getOrNull(index)
        val centralLine = central.getOrNull(index)
        if (sourceLine != null && sourceLine == centralLine) {
            add(SkillVariantLineDiff(SkillVariantLineChangeType.CONTEXT, index + 1, index + 1, sourceLine))
        } else {
            sourceLine?.let { line ->
                add(SkillVariantLineDiff(SkillVariantLineChangeType.LEFT_ONLY, index + 1, null, line))
            }
            centralLine?.let { line ->
                add(SkillVariantLineDiff(SkillVariantLineChangeType.RIGHT_ONLY, null, index + 1, line))
            }
        }
    }
}

/** 对窗口内 canonical 文本计算展示 Hash；不写入日志或数据库。 */
private fun sha256Text(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(StandardCharsets.UTF_8))
    .joinToString("") { byte -> "%02x".format(byte) }

/**
 * 项目发现弹窗把相同 Server 的多个项目副本聚合展示，并支持按名称、传输类型、工具或项目查询。
 *
 * @param initialQuery 打开弹窗时的查询条件；项目详情跳转传 MCP 名称，手动打开传空字符串。
 * @param actionMessage 当前窗口内的成功或普通操作反馈；为空时不展示。
 * @param errorMessage 当前窗口内的失败反馈；必须在二级窗口中展示，不能穿透到父页面。
 * @param pendingRefresh 当前项目发现来源触发的扫描缓存刷新确认；为空时不显示二级确认框。
 * @param onDismissRefresh 取消刷新确认，仅清理该请求，不关闭项目发现窗口。
 * @param onConfirmRefresh 确认刷新指定项目并自动继续原中央对比。
 * @param pendingImportRefresh 项目导入因 Hash 过期等待确认的单项目刷新请求。
 * @param pendingEnvFileImport 项目导入等待用户逐项处理 Cursor envFile 的短生命周期计划。
 * @param onDismissImportRefresh 取消导入刷新，只清理请求并保留项目发现窗口。
 * @param onConfirmImportRefresh 确认刷新指定项目并继续原 MCP 导入。
 * @param onOpenFolder 打开某个具体项目物理来源所在文件夹；不能在组级默认选择第一项。
 * @param onView 查看某个具体项目物理来源的有界只读共享配置正文。
 * @param onCompareWithCentral 对比具体来源与该分组关联的中央 ACTIVE Server。
 */
@Composable
private fun McpDiscoveryDialog(
    groups: List<DiscoveredMcpGroup>,
    initialQuery: String,
    isBusy: Boolean,
    actionMessage: String?,
    errorMessage: String?,
    pendingRefresh: PendingMcpProjectRefresh?,
    pendingImportRefresh: PendingMcpProjectImportRefresh?,
    pendingEnvFileImport: PendingMcpEnvFileDiscoveryImport?,
    onDismiss: () -> Unit,
    onDismissRefresh: () -> Unit,
    onConfirmRefresh: (PendingMcpProjectRefresh) -> Unit,
    onDismissImportRefresh: () -> Unit,
    onConfirmImportRefresh: (PendingMcpProjectImportRefresh) -> Unit,
    onDismissEnvFileImport: () -> Unit,
    onConfirmEnvFileImport: (PendingMcpEnvFileDiscoveryImport, Map<String, McpEnvFileValueChoice>) -> Unit,
    onImport: (McpServerOccurrence) -> Unit,
    onOpenFolder: (McpServerOccurrence) -> Unit,
    onView: (McpServerOccurrence) -> Unit,
    onCompareWithCentral: (McpServerOccurrence, String) -> Unit,
) {
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    val visibleGroups = remember(groups, query) { filterDiscoveredMcps(groups, query) }
    DialogWindow(onCloseRequest = onDismiss, title = "项目发现 MCP", state = rememberDialogState(width = 1180.dp, height = 700.dp)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("项目发现", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("这里只展示已登记项目扫描到的 Server；导入会再次核对实时文件，不会修改项目配置。", color = McpMuted, fontSize = 11.sp)
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("搜索名称、类型、工具或项目") },
                        singleLine = true,
                        modifier = Modifier.width(300.dp),
                    )
                }
                actionMessage?.let { message ->
                    Text(message, color = McpSuccess, fontSize = 11.sp)
                }
                errorMessage?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(visibleGroups, key = { "${it.name}:${it.contentHash}" }) { group ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(group.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${group.transport.name} · ${group.contentHash.take(18)}",
                                        fontFamily = FontFamily.Monospace,
                                        color = McpMuted,
                                        fontSize = 10.sp,
                                    )
                                }
                                Text(
                                    group.state.displayName,
                                    color = relationColor(group.state),
                                    fontSize = 11.sp,
                                )
                            }
                            group.occurrences.forEach { occurrence ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            "${occurrence.projectName} / ${occurrence.tool.displayName}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            occurrence.sourcePath.toString(),
                                            color = McpMuted,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.width(380.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        OutlinedButton(
                                            onClick = { onOpenFolder(occurrence) },
                                            enabled = !isBusy,
                                            modifier = Modifier.width(96.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp),
                                        ) { Text("打开文件夹", fontSize = 10.sp) }
                                        OutlinedButton(
                                            onClick = { onView(occurrence) },
                                            enabled = !isBusy,
                                            modifier = Modifier.width(62.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp),
                                        ) { Text("查看", fontSize = 10.sp) }
                                        OutlinedButton(
                                            onClick = {
                                                group.centralArtifactId?.let { artifactId ->
                                                    onCompareWithCentral(occurrence, artifactId)
                                                }
                                            },
                                            enabled = !isBusy && mcpDiscoveryCanCompareWithCentral(group),
                                            modifier = Modifier.width(62.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp),
                                        ) { Text("对比", fontSize = 10.sp) }
                                        Button(
                                            // 每个按钮必须绑定当前物理来源；同组第一项可能属于其它项目或工具。
                                            onClick = { onImport(occurrence) },
                                            enabled = !isBusy && group.state != DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                                            modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(horizontal = 6.dp),
                                        ) {
                                            Text(
                                                if (group.state == DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL) {
                                                    "导入新版本"
                                                } else {
                                                    "导入"
                                                },
                                                fontSize = 10.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = Color(0xFFF1F5F9))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { OutlinedButton(onClick = onDismiss) { Text("关闭") } }
            }
        }
        pendingRefresh?.let { request ->
            /*
             * 该 AlertDialog 必须在项目发现 DialogWindow 的组合树内创建，Compose Desktop 才会把
             * 项目发现窗口作为 owner；否则确认框会错误挂到应用主窗口并可能被当前二级窗口遮挡。
             */
            AlertDialog(
                onDismissRequest = {
                    if (!isBusy) onDismissRefresh()
                },
                title = { Text("刷新项目并继续对比？") },
                text = {
                    Text(
                        "${request.occurrence.projectName} 的 MCP 配置在最近一次项目扫描后发生了变化。" +
                            "确认后将只读刷新该项目的扫描缓存，并自动继续本次对比。",
                    )
                },
                confirmButton = {
                    Button(
                        enabled = !isBusy,
                        onClick = { onConfirmRefresh(request) },
                    ) { Text("刷新并继续") }
                },
                dismissButton = {
                    TextButton(
                        enabled = !isBusy,
                        onClick = onDismissRefresh,
                    ) { Text("取消") }
                },
            )
        }
        pendingImportRefresh?.let { request ->
            /*
             * 导入刷新确认必须属于项目发现 DialogWindow；这样错误提示、确认和续作始终处于同一二级
             * 操作上下文，不会再次落到被窗口遮挡的制品库父页面。
             */
            AlertDialog(
                onDismissRequest = {
                    if (!isBusy) onDismissImportRefresh()
                },
                title = { Text("检测到项目 MCP 配置已变化") },
                text = {
                    Text(
                        "${request.occurrence.projectName} 的 MCP 配置 Hash 与最近一次扫描缓存不一致。" +
                            "确认后将只读刷新该项目，并继续导入 ${request.occurrence.server.name}。",
                    )
                },
                confirmButton = {
                    Button(
                        enabled = !isBusy,
                        onClick = { onConfirmImportRefresh(request) },
                    ) { Text("确认刷新并导入") }
                },
                dismissButton = {
                    TextButton(
                        enabled = !isBusy,
                        onClick = onDismissImportRefresh,
                    ) { Text("取消") }
                },
            )
        }
        pendingEnvFileImport?.let { pending ->
            /*
             * envFile 决策必须在项目发现 DialogWindow 的组合树内创建。这样 Compose Desktop 会把
             * 当前项目发现窗口设为原生 owner，决策框不会错误挂到制品库主窗口或落到二级框背后。
             */
            McpEnvFileDecisionDialog(
                plan = pending.plan,
                isBusy = isBusy,
                onDismiss = onDismissEnvFileImport,
                onConfirm = { choices -> onConfirmEnvFileImport(pending, choices) },
            )
        }
    }
}

/**
 * 生成“项目发现”入口文字，与用户级发现保持相同的计数规则。
 *
 * @param count 当前项目扫描按名称、transport 和 canonical Hash 聚合后的逻辑 MCP 数量。
 * @return 无发现时保持短标签；存在结果时追加括号数量。
 */
internal fun mcpProjectDiscoveryButtonLabel(count: Int): String {
    require(count >= 0) { "MCP 项目发现数量不能为负数。" }
    return if (count > 0) "项目发现 ($count)" else "项目发现"
}

/**
 * 在单项目扫描刷新后重新定位用户原先选择的 MCP 物理来源。
 *
 * 匹配必须同时保留项目、工具、规范化共享配置路径和 Server 名四重身份；新的整文件 Hash 只从刷新后
 * 候选取得，禁止继续使用 [previous] 的旧 Hash。若 Server 被删除、改名、移到其它配置或切换工具，
 * 返回 `null` 让调用方安全失败，不能回退到同名分组的第一项。
 *
 * @param previous 刷新前用户明确点击的来源，只用作稳定身份定位。
 * @param candidates 刷新后从最新 SQLite 扫描缓存解析出的全部 MCP Server 来源。
 * @return 唯一匹配的刷新后来源；不存在或出现重复身份时返回 `null`，不执行任何 IO。
 */
internal fun findRefreshedMcpOccurrence(
    previous: McpServerOccurrence,
    candidates: List<McpServerOccurrence>,
): McpServerOccurrence? = candidates.filter { candidate ->
    candidate.projectId == previous.projectId &&
        candidate.tool == previous.tool &&
        candidate.sourcePath.toAbsolutePath().normalize() == previous.sourcePath.toAbsolutePath().normalize() &&
        candidate.server.name == previous.server.name
}.singleOrNull()

/** 只有已关联且中央 ACTIVE 可用的项目发现结果才能进入中央对比。 */
internal fun mcpDiscoveryCanCompareWithCentral(group: DiscoveredMcpGroup): Boolean =
    group.centralArtifactId != null && group.state in setOf(
        DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
        DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL,
    )

/**
 * 把项目发现分组转换为“中央 MCP → 项目物理引用”关系。
 *
 * [DiscoveredMcpGroup.centralArtifactId] 已由应用服务按同名或 canonical 历史关系确定；本函数只做
 * 展示层扁平化和去重，不重新推断中央身份。一个项目可在多个工具配置中引用同一 Server，因此只对
 * 完全相同的“项目 + 工具 + 路径 + 内容 Hash”去重，项目计数再由调用方按 projectId 聚合。
 *
 * @param groups 最新项目扫描缓存形成的 MCP 逻辑分组。
 * @return 以中央制品稳定 ID 为键、项目名和工具稳定排序的引用列表。
 */
internal fun mcpProjectReferencesByArtifact(
    groups: List<DiscoveredMcpGroup>,
): Map<String, List<McpProjectReference>> = groups
    .mapNotNull { group ->
        val artifactId = group.centralArtifactId ?: return@mapNotNull null
        artifactId to group.occurrences.map { occurrence ->
            McpProjectReference(
                projectId = occurrence.projectId,
                projectName = occurrence.projectName,
                tool = occurrence.tool,
                sourcePath = occurrence.sourcePath,
                state = group.state,
                contentHash = group.contentHash,
                occurrence = occurrence,
            )
        }
    }
    .groupBy({ (artifactId, _) -> artifactId }, { (_, references) -> references })
    .mapValues { (_, groupedReferences) ->
        groupedReferences
            .flatten()
            .distinctBy { reference ->
                listOf(
                    reference.projectId,
                    reference.tool.name,
                    reference.sourcePath.toAbsolutePath().normalize().toString(),
                    reference.contentHash,
                )
            }
            .sortedWith(
                compareBy<McpProjectReference> { reference -> reference.projectName.lowercase(Locale.ROOT) }
                    .thenBy(McpProjectReference::tool)
                    .thenBy { reference -> reference.sourcePath.toString().lowercase(Locale.ROOT) },
            )
    }

/** 项目引用关系只描述扫描内容与中央 Revision 的关系，不使用“部署成功”等订阅术语。 */
private fun mcpProjectRelationLabel(state: DiscoveredMcpLibraryState): String = when (state) {
    DiscoveredMcpLibraryState.SAME_AS_CENTRAL -> "与中央一致"
    DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL -> "内容不同"
    DiscoveredMcpLibraryState.CENTRAL_INACTIVE -> "中央已停用"
    DiscoveredMcpLibraryState.NOT_IMPORTED -> "尚未关联"
}

/**
 * 过滤 MCP 项目发现分组，查询不区分大小写且不会修改原列表顺序。
 *
 * @param groups 当前项目扫描得到的 MCP 分组，允许为空。
 * @param query 用户查询文本；空白时返回原列表。
 * @return 名称、传输类型、来源项目或工具任一命中的分组。
 */
internal fun filterDiscoveredMcps(
    groups: List<DiscoveredMcpGroup>,
    query: String,
): List<DiscoveredMcpGroup> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    if (normalizedQuery.isEmpty()) return groups
    return groups.filter { group ->
        group.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            group.transport.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            group.occurrences.any { occurrence ->
                occurrence.projectName.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    occurrence.tool.displayName.lowercase(Locale.ROOT).contains(normalizedQuery)
            }
    }
}

/** 文件导入确认弹窗允许一个配置文件中的多个 Server 独立勾选。 */
@Composable
private fun McpImportDialog(
    candidates: List<McpFileImportCandidate>,
    selectedNames: Set<String>,
    isBusy: Boolean,
    onSelectionChanged: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认导入 MCP") },
        text = {
            Column(Modifier.fillMaxWidth().height(360.dp)) {
                Text(
                    "文件中的 Header 和环境变量值会按原配置导入；已有环境变量占位符继续保持引用方式。",
                    color = McpMuted,
                    fontSize = 11.sp,
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    items(candidates, key = { it.server.name }) { candidate ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = candidate.server.name in selectedNames,
                                onCheckedChange = { checked ->
                                    onSelectionChanged(if (checked) selectedNames + candidate.server.name else selectedNames - candidate.server.name)
                                },
                            )
                            Column {
                                Text(candidate.server.name, fontWeight = FontWeight.SemiBold)
                                Text("${candidate.server.transport.name} · ${candidate.sourcePath.fileName}", fontSize = 10.sp, color = McpMuted)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onConfirm, enabled = selectedNames.isNotEmpty() && !isBusy) { Text("导入所选") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isBusy) { Text("取消") } },
    )
}

/**
 * MCP 新建/编辑窗口。
 *
 * 配置项采用紧凑结构化行：用户分别选择环境变量/Header 与普通值/环境变量引用，避免记忆
 * `env.KEY=value` 文本协议。引用行只填写来源环境变量名，实际值由目标工具运行时环境提供。
 * 编辑既有 Server 时保留当前版本未暴露的高级字段和未知字段，避免创建新 Revision 时静默丢数据。
 */
@Composable
private fun McpEditorDialog(
    initial: McpServerDefinition,
    editingExisting: Boolean,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onPreview: (McpServerDefinition, List<McpEditorTargetPreview>) -> Unit,
    onSave: (McpServerDefinition) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial.name) }
    var transport by remember(initial) { mutableStateOf(initial.transport) }
    var command by remember(initial) { mutableStateOf(initial.command.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial.url.orEmpty()) }
    var arguments by remember(initial) { mutableStateOf(initial.arguments.joinToString("\n")) }
    var workingDirectory by remember(initial) { mutableStateOf(initial.workingDirectory.orEmpty()) }
    val initialCursorEnvironmentFile = remember(initial) { mcpEditorCursorEnvFile(initial) }
    var cursorEnvironmentFile by remember(initial) { mutableStateOf(initialCursorEnvironmentFile) }
    val initialAuthentication = remember(initial) { mcpEditorAuthentication(initial) }
    var authentication by remember(initial) { mutableStateOf(initialAuthentication) }
    val initialRows = remember(initial) { mcpEditorRows(initial) }
    var configRows by remember(initial) { mutableStateOf(initialRows) }
    val initialBaselineServer = remember(initial, initialAuthentication, initialRows) {
        runCatching {
            buildEditedMcpServer(
                original = initial,
                rawName = initial.name,
                transport = initial.transport,
                command = initial.command.orEmpty(),
                url = initial.url.orEmpty(),
                arguments = initial.arguments.joinToString("\n"),
                workingDirectory = initial.workingDirectory.orEmpty(),
                cursorEnvironmentFile = initialCursorEnvironmentFile,
                authentication = initialAuthentication,
                rows = initialRows,
            )
        }.getOrNull()
    }
    val currentServerForSave = remember(
        name,
        transport,
        command,
        url,
        arguments,
        workingDirectory,
        cursorEnvironmentFile,
        authentication,
        configRows,
    ) {
        runCatching {
            buildEditedMcpServer(
                original = initial,
                rawName = name,
                transport = transport,
                command = command,
                url = url,
                arguments = arguments,
                workingDirectory = workingDirectory,
                cursorEnvironmentFile = cursorEnvironmentFile,
                authentication = authentication,
                rows = configRows,
            )
        }.getOrNull()
    }
    val rawFormChanged = name != initial.name ||
        transport != initial.transport ||
        command != initial.command.orEmpty() ||
        url != initial.url.orEmpty() ||
        arguments != initial.arguments.joinToString("\n") ||
        workingDirectory != initial.workingDirectory.orEmpty() ||
        cursorEnvironmentFile != initialCursorEnvironmentFile ||
        authentication != initialAuthentication ||
        configRows != initialRows
    val hasPendingSaveChanges = hasMcpEditorSaveChanges(
        initialServer = initial,
        baselineServer = initialBaselineServer,
        currentServer = currentServerForSave,
        rawFormChanged = rawFormChanged,
    )
    // 配置说明默认收起，用户通过标题右侧 Tips 主动展开，避免新手说明长期占用主表单空间。
    var showConfigurationTips by remember(initial) { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    DialogWindow(onCloseRequest = onDismiss, title = if (editingExisting) "编辑 MCP" else "新建 MCP", state = rememberDialogState(width = 880.dp, height = 800.dp)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (editingExisting) "编辑 MCP" else "连接至自定义 MCP",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    McpConfigurationTipsButton(
                        expanded = showConfigurationTips,
                        onClick = { showConfigurationTips = !showConfigurationTips },
                    )
                }
                Text(
                    if (editingExisting) "保存后创建新的中央 Revision，不会直接修改项目配置。" else
                        "配置一个可同步到 Codex、Cursor、Claude 的中央 MCP Server。",
                    fontSize = 11.sp,
                    color = McpMuted,
                )
                if (showConfigurationTips) {
                    McpConfigurationTipsPanel()
                }

                McpEditorSectionCard {
                    McpEditorFieldLabel("名称")
                    McpCompactEditorField(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = "MCP server name",
                        enabled = !editingExisting && !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HorizontalDivider(color = McpPanelBorder)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        McpEditorFieldLabel("类型")
                        McpTransportSelector(
                            selected = transport,
                            enabled = !isBusy,
                            onSelected = {
                                transport = it
                                localError = null
                            },
                        )
                    }
                }

                McpEditorSectionCard {
                    if (transport == McpTransport.STDIO) {
                        McpEditorFieldLabel("启动命令")
                        McpCompactEditorField(
                            value = command,
                            onValueChange = { command = it },
                            placeholder = "例如 npx、node 或本地可执行文件",
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HorizontalDivider(color = McpPanelBorder)
                        McpEditorFieldLabel("参数")
                        OutlinedTextField(
                            value = arguments,
                            onValueChange = { arguments = it },
                            placeholder = { Text("每行一个参数", fontSize = 11.sp) },
                            enabled = !isBusy,
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HorizontalDivider(color = McpPanelBorder)
                        McpEditorFieldLabel("工作目录（可选）")
                        McpCompactEditorField(
                            value = workingDirectory,
                            onValueChange = { workingDirectory = it },
                            placeholder = "仅相对路径、.env 或本地文件定位需要",
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HorizontalDivider(color = McpPanelBorder)
                        McpEditorFieldLabel("Cursor envFile（仅 Cursor，可选）")
                        McpCompactEditorField(
                            value = cursorEnvironmentFile,
                            onValueChange = {
                                cursorEnvironmentFile = it
                                localError = null
                            },
                            placeholder = "例如 E:\\mcp-tools\\server\\.env",
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            if (cursorEnvironmentFile.isBlank()) {
                                "留空表示不使用；需要跨端同步时，请在下方显式添加变量引用。"
                            } else {
                                "保存时会自动提取 dotenv 变量名并移除该路径；变量值不会进入中央库、Hash 或目标配置。"
                            },
                            color = if (cursorEnvironmentFile.isBlank()) McpMuted else McpWarning,
                            fontSize = 9.sp,
                        )
                    } else {
                        McpEditorFieldLabel("URL")
                        McpCompactEditorField(
                            value = url,
                            onValueChange = { url = it },
                            placeholder = if (transport == McpTransport.SSE) {
                                "https://mcp.example.com/sse"
                            } else {
                                "https://mcp.example.com/mcp"
                            },
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HorizontalDivider(color = McpPanelBorder)
                        McpBearerConfigurationEditor(
                            authentication = authentication,
                            enabled = !isBusy,
                            onAuthenticationChange = {
                                authentication = it
                                localError = null
                            },
                        )
                    }

                    HorizontalDivider(color = McpPanelBorder)
                    McpStructuredConfigurationEditor(
                        rows = configRows,
                        transport = transport,
                        enabled = !isBusy,
                        onRowsChange = {
                            configRows = it
                            localError = null
                        },
                    )
                }
                Text(
                    "直接填写的 Header / 环境变量值会原样进入中央 Revision；只有“来自环境变量”的配置保存变量名称。",
                    color = McpMuted,
                    fontSize = 10.sp,
                )
                localError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, enabled = !isBusy) { Text("取消") }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val server = buildEditedMcpServer(
                                    original = initial,
                                    rawName = name,
                                    transport = transport,
                                    command = command,
                                    url = url,
                                    arguments = arguments,
                                    workingDirectory = workingDirectory,
                                    cursorEnvironmentFile = cursorEnvironmentFile,
                                    authentication = authentication,
                                    rows = configRows,
                                )
                                server to mcpEditorTargetPreviews(server)
                            }
                                .onSuccess { (server, previews) ->
                                    localError = null
                                    onPreview(server, previews)
                                }
                                .onFailure { localError = it.message ?: "配置格式不正确" }
                        },
                        enabled = !isBusy,
                    ) { Text("预览测试") }
                    Button(onClick = {
                        runCatching {
                            val server = buildEditedMcpServer(
                                original = initial,
                                rawName = name,
                                transport = transport,
                                command = command,
                                url = url,
                                arguments = arguments,
                                workingDirectory = workingDirectory,
                                cursorEnvironmentFile = cursorEnvironmentFile,
                                authentication = authentication,
                                rows = configRows,
                            )
                            server
                        }
                        .onSuccess(onSave)
                        .onFailure { localError = it.message ?: "配置格式不正确" }
                    }, enabled = !isBusy && hasPendingSaveChanges) { Text(if (editingExisting) "保存新 Revision" else "保存到中央库") }
                }
            }
        }
    }
}

/**
 * 展示 MCP 草稿的目标配置与 CLI 实测结果。
 *
 * 生成预览只显示 [mcpEditorTargetPreviews] 返回的脱敏字符串。CLI 测试必须由用户在独立页主动触发：
 * 用户先从下拉框选择一个工具，再主动触发该工具的独立测试；未被选择的 CLI 不会启动。测试完成后
 * Application Service 清理临时目录，真实项目和用户配置不会被修改。各工具结果按工具保留在当前
 * 会话内，但主体区域一次只展示选中工具，避免三列结果压缩命令和错误说明。从中央 ACTIVE Revision
 * 打开的会话还会通过 [onTestCompleted] 把安全摘要回传主页面；草稿会话传入空操作，不持久化结果。
 */
@Composable
private fun McpTargetPreviewDialog(
    session: McpTargetPreviewSession,
    cliTestService: McpPreviewCliTestService,
    onTestCompleted: (McpPreviewCliTestResult) -> Unit,
    onDismiss: () -> Unit,
) {
    val previews = session.previews
    var selectedMode by remember(session) { mutableStateOf(McpTargetPreviewMode.GENERATED_CONFIG) }
    var selectedTool by remember(session) { mutableStateOf(previews.first().tool) }
    var testResults by remember(session) { mutableStateOf<Map<ToolType, McpPreviewCliTestResult>>(emptyMap()) }
    var testingTools by remember(session) { mutableStateOf<Set<ToolType>>(emptySet()) }
    val scope = rememberCoroutineScope()
    val selectedPreview = previews.first { it.tool == selectedTool }
    val previewTitle = "${session.server.name} MCP 目标预览"

    DialogWindow(
        onCloseRequest = onDismiss,
        title = previewTitle,
        state = rememberDialogState(width = 1040.dp, height = 720.dp),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        previewTitle,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "先核对三种目标格式，再按需使用本机 CLI 验证工具是否能加载当前草稿。",
                        color = McpMuted,
                        fontSize = 11.sp,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McpTargetPreviewMode.entries.forEach { mode ->
                        OutlinedButton(
                            onClick = { selectedMode = mode },
                            enabled = mode != selectedMode,
                        ) {
                            Text(mode.displayName)
                        }
                    }
                }

                when (selectedMode) {
                    McpTargetPreviewMode.GENERATED_CONFIG -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            previews.forEach { preview ->
                                TextButton(onClick = { selectedTool = preview.tool }) {
                                    Text(
                                        if (preview.compatibilityIssues.isEmpty()) {
                                            preview.tool.displayName
                                        } else {
                                            "${preview.tool.displayName} · 需转换"
                                        },
                                        color = if (preview.tool == selectedTool) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        fontWeight = if (preview.tool == selectedTool) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Normal
                                        },
                                    )
                                }
                            }
                        }
                        Text(
                            selectedPreview.fileName,
                            color = McpMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        if (selectedPreview.compatibilityIssues.isEmpty()) {
                            Surface(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF0F172A),
                                border = BorderStroke(1.dp, Color(0xFF1E293B)),
                            ) {
                                Box(Modifier.fillMaxSize().padding(12.dp)) {
                                    Text(
                                        selectedPreview.content,
                                        color = Color(0xFFE2E8F0),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                                    )
                                }
                            }
                        } else {
                            Surface(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFFFFBEB),
                                border = BorderStroke(1.dp, Color(0xFFFDE68A)),
                            ) {
                                Column(
                                    Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "当前草稿需转换后才能同步到 ${selectedPreview.tool.displayName}",
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    selectedPreview.compatibilityIssues.forEach { issue ->
                                        Text("• $issue", color = McpWarning, fontSize = 11.sp)
                                    }
                                    Text(
                                        "未生成目标配置，避免把不受支持的字段误认为可直接写入。",
                                        color = McpMuted,
                                        fontSize = 10.sp,
                                    )
                                }
                            }
                        }
                    }

                    McpTargetPreviewMode.CLI_TEST -> {
                        McpCliTestExplanation()
                        McpCliTestToolSelector(
                            selectedTool = selectedTool,
                            testResults = testResults,
                            testingTools = testingTools,
                            onSelected = { selectedTool = it },
                        )
                        val cliTool = selectedTool
                        McpCliTestResultCard(
                            tool = cliTool,
                            server = session.server,
                            result = testResults[cliTool],
                            isTesting = cliTool in testingTools,
                            onTest = {
                                if (cliTool !in testingTools) {
                                    testingTools = testingTools + cliTool
                                    scope.launch {
                                        val result = runCatching {
                                            withContext(Dispatchers.IO) {
                                                cliTestService.test(
                                                    tool = cliTool,
                                                    server = session.server,
                                                )
                                            }
                                        }.getOrElse {
                                            McpPreviewCliTestResult(
                                                tool = cliTool,
                                                status = McpPreviewCliTestStatus.PREPARATION_FAILED,
                                                message = "CLI 测试未能完成；真实项目未被修改。",
                                            )
                                        }
                                        testResults = testResults + (cliTool to result)
                                        /*
                                         * 先更新预览窗口，再通知父页面持久化安全摘要。即使本机结果文件
                                         * 写入失败，用户仍能在当前窗口看到真实测试结论和诊断。
                                         */
                                        onTestCompleted(result)
                                        testingTools = testingTools - cliTool
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

/**
 * CLI 测试工具下拉选择器。
 *
 * 主区域一次只展示一个工具，但菜单会用安全状态摘要提示本会话中其它工具是否已经测试。选择动作
 * 只切换内存视图，不启动 CLI，也不清除已完成结果；运行中的其它工具仍按原协程完成并保存结果。
 */
@Composable
private fun McpCliTestToolSelector(
    selectedTool: ToolType,
    testResults: Map<ToolType, McpPreviewCliTestResult>,
    testingTools: Set<ToolType>,
    onSelected: (ToolType) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("测试工具", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.width(260.dp),
            ) {
                Text(
                    "${selectedTool.displayName}  ·  ${
                        mcpCliTestStatusLabel(testResults[selectedTool], selectedTool in testingTools)
                    }  ▾",
                    fontSize = 11.sp,
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.width(260.dp),
            ) {
                ToolType.entries.forEach { tool ->
                    DropdownMenuItem(
                        text = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    tool.displayName,
                                    fontSize = 11.sp,
                                    fontWeight = if (tool == selectedTool) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(
                                    mcpCliTestStatusLabel(testResults[tool], tool in testingTools),
                                    color = if (testResults[tool]?.passed == true) McpSuccess else McpMuted,
                                    fontSize = 10.sp,
                                )
                            }
                        },
                        onClick = {
                            expanded = false
                            onSelected(tool)
                        },
                    )
                }
            }
        }
        Text(
            "仅运行当前选择的 CLI",
            color = McpMuted,
            fontSize = 10.sp,
        )
    }
}

/**
 * 返回下拉菜单使用的短状态，不复述测试错误或外部进程输出。
 *
 * @param result 该工具在当前预览会话中的最近一次脱敏结果；为空表示尚未测试。
 * @param isTesting 该工具的独立测试协程是否仍在运行。
 */
private fun mcpCliTestStatusLabel(
    result: McpPreviewCliTestResult?,
    isTesting: Boolean,
): String = when {
    isTesting -> "测试中"
    result == null -> "未测试"
    result.passed -> "已通过"
    result.status == McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING -> "已连接/CLI 警告"
    result.status == McpPreviewCliTestStatus.CLI_UNAVAILABLE -> "CLI 不可用"
    result.status == McpPreviewCliTestStatus.INCOMPATIBLE -> "需转换"
    result.status == McpPreviewCliTestStatus.CONNECTION_FAILED -> "连接失败"
    result.status == McpPreviewCliTestStatus.PROBE_UNSUPPORTED -> "暂不支持"
    else -> "需处理"
}

/**
 * CLI 测试页的固定说明区。
 *
 * 说明同时覆盖配置检查、协议探测、副作用边界和两个结论的独立性，避免用户把 CLI 能列出
 * Server 误解为真实连通，也避免把 CLI 自身故障误报成 MCP Server 不可用。
 */
@Composable
private fun McpCliTestExplanation() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFFF8FAFC),
        border = BorderStroke(1.dp, McpPanelBorder),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("测试说明", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "测试包含两项独立检查：目标 CLI 读取一次性配置；按 STDIO、Streamable HTTP 或 SSE 执行 initialize 并读取 tools/list。",
                fontSize = 10.sp,
                color = McpMuted,
            )
            Text(
                "HTTP/SSE 会携带当前 Bearer 和 Header，但不会展示认证值、响应正文或工具 Schema；Windows .cmd/.bat 启动入口仍会明确标为暂不支持。",
                fontSize = 10.sp,
                color = McpWarning,
            )
            Text(
                "CLI 缺失、超时或版本不兼容不会阻止协议检查；此时会显示“协议已连接 / CLI 需处理”，并保留真实工具列表。",
                fontSize = 10.sp,
                color = McpMuted,
            )
        }
    }
}

/**
 * 当前所选工具的测试结果面板。
 *
 * 面板占用测试页剩余空间，只展示下拉框当前选择的工具。每个工具仍拥有独立执行状态和最近结果，
 * 切换选择不会自动调用 CLI，也不会让某个 CLI 的安装状态影响其它工具。
 */
@Composable
private fun McpCliTestResultCard(
    tool: ToolType,
    server: McpServerDefinition,
    result: McpPreviewCliTestResult?,
    isTesting: Boolean,
    onTest: () -> Unit,
    modifier: Modifier,
) {
    var showDiagnosticLog by remember(tool, result?.diagnosticLog) { mutableStateOf(false) }
    val passed = result?.passed == true
    val background = when {
        result == null -> Color(0xFFF8FAFC)
        passed -> Color(0xFFF0FDF4)
        else -> Color(0xFFFFFBEB)
    }
    val border = when {
        result == null -> McpPanelBorder
        passed -> Color(0xFFBBF7D0)
        else -> Color(0xFFFDE68A)
    }
    val statusText = when {
        isTesting -> "测试中"
        result == null -> "尚未测试"
        passed -> "通过"
        result.status == McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING -> "协议已连接 / CLI 需处理"
        result.status == McpPreviewCliTestStatus.CLI_UNAVAILABLE -> "CLI 不可用"
        result.status == McpPreviewCliTestStatus.INCOMPATIBLE -> "需转换"
        result.status == McpPreviewCliTestStatus.CONNECTION_FAILED -> "连接失败"
        result.status == McpPreviewCliTestStatus.PROBE_UNSUPPORTED -> "暂不支持"
        else -> "需处理"
    }
    // CLI 命令只展示稳定逻辑形式；协议探测命令来自当前草稿，但敏感参数会在展示层脱敏。
    val cliCommand = when (tool) {
        ToolType.CODEX -> "codex mcp list"
        ToolType.CURSOR -> "agent mcp list"
        ToolType.CLAUDE -> "claude mcp list"
    }
    val probeCommand = mcpProbeCommandPreview(server)
    Surface(modifier = modifier, shape = RoundedCornerShape(8.dp), color = background, border = BorderStroke(1.dp, border)) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tool.displayName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    statusText,
                    color = if (passed) McpSuccess else if (result == null) McpMuted else McpWarning,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (isTesting || result != null) {
                Text(
                    if (isTesting) "正在执行命令" else "本次执行命令",
                    color = McpMuted,
                    fontSize = 9.sp,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(5.dp),
                    color = Color(0xFF0F172A),
                ) {
                    Text(
                        "配置检查: $cliCommand\n协议检查: $probeCommand",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        color = Color(0xFFE2E8F0),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                    )
                }
            } else {
                Text("点击测试后显示本次执行命令", color = McpMuted, fontSize = 9.sp)
            }
            HorizontalDivider(color = border)
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when {
                    isTesting -> {
                        Text("正在执行 MCP initialize 并读取可用工具……", color = McpMuted, fontSize = 10.sp)
                    }
                    result == null -> {
                        Text("尚未调用此工具；其它工具的安装状态不会影响本项。", color = McpMuted, fontSize = 10.sp)
                    }
                    else -> {
                        result.cliValidationMessage?.let { cliMessage ->
                            Text(
                                "CLI 配置检查：$cliMessage",
                                color = if (result.cliValidationStatus == McpToolValidationStatus.VALID) {
                                    McpSuccess
                                } else {
                                    McpWarning
                                },
                                fontSize = 10.sp,
                            )
                        }
                        result.protocolProbeMessage?.let { protocolMessage ->
                            Text(
                                "协议连通性：$protocolMessage",
                                color = if (result.protocolConnected) McpSuccess else McpWarning,
                                fontSize = 10.sp,
                            )
                        }
                        if (result.cliValidationMessage == null && result.protocolProbeMessage == null) {
                            Text(
                                result.message,
                                color = if (passed) McpSuccess else McpWarning,
                                fontSize = 10.sp,
                            )
                        }
                        result.diagnosticLog?.takeIf(String::isNotBlank)?.let { diagnosticLog ->
                            TextButton(
                                onClick = { showDiagnosticLog = true },
                            ) {
                                Text("查看完整诊断日志")
                            }
                        }
                    }
                }
                if (!isTesting && result?.protocolConnected == true) {
                    HorizontalDivider(color = border)
                    Text(
                        when {
                            result.toolsCapabilityDeclared == false -> "可用工具：Server 未声明 tools 能力"
                            result.toolNames.isEmpty() -> "可用工具（0）：Server 返回空列表"
                            result.toolListTruncated -> "可用工具（已展示 ${result.toolNames.size} 个，列表未完全加载）"
                            else -> "可用工具（${result.toolNames.size}）"
                        },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (result.toolNames.isNotEmpty()) {
                        Text(
                            result.toolNames.joinToString("  ·  "),
                            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onTest,
                enabled = !isTesting,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    when {
                        isTesting -> "测试中..."
                        result == null -> "测试此工具"
                        else -> "重新测试"
                    },
                )
            }
        }
    }
    if (showDiagnosticLog) {
        result?.diagnosticLog?.let { diagnosticLog ->
            McpCliDiagnosticLogDialog(
                tool = tool,
                diagnosticLog = diagnosticLog,
                onDismiss = { showDiagnosticLog = false },
            )
        }
    }
}

/**
 * 独立展示完整 CLI 诊断日志。
 *
 * 结果卡的剩余高度不足以可靠显示多行日志，因此日志使用固定尺寸窗口承载。正文支持横向、纵向
 * 滚动及系统文本选择，用户可以复制给维护人员；窗口只接收已经由应用层脱敏和截断的字符串。
 */
@Composable
private fun McpCliDiagnosticLogDialog(
    tool: ToolType,
    diagnosticLog: String,
    onDismiss: () -> Unit,
) {
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "${tool.displayName} CLI 诊断日志",
        state = rememberDialogState(width = 820.dp, height = 560.dp),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "${tool.displayName} CLI 诊断日志",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "日志已遮盖密钥、认证值、用户/项目目录和 URL 查询参数；可选中正文后复制。",
                    color = McpMuted,
                    fontSize = 10.sp,
                )
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF0F172A),
                    border = BorderStroke(1.dp, Color(0xFF334155)),
                ) {
                    val verticalState = rememberScrollState()
                    val horizontalState = rememberScrollState()
                    SelectionContainer {
                        Text(
                            diagnosticLog,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(14.dp)
                                .verticalScroll(verticalState)
                                .horizontalScroll(horizontalState),
                            color = Color(0xFFE2E8F0),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

/**
 * 生成人可读的协议探测命令预览。
 *
 * 预览只说明将启动哪个程序及参数，不展示环境变量。常见认证参数的值会替换为 `<redacted>`，
 * 避免用户把 Token 放入 args 时因点击测试而在结果卡中重复暴露；实际探测仍按原始参数数组执行。
 */
private fun mcpProbeCommandPreview(server: McpServerDefinition): String {
    if (server.transport == McpTransport.HTTP) {
        return "POST ${mcpRemoteEndpointPreview(server.url)}  initialize → initialized → tools/list"
    }
    if (server.transport == McpTransport.SSE) {
        return "GET ${mcpRemoteEndpointPreview(server.url)}  endpoint → POST initialize → initialized → tools/list"
    }
    if (server.transport != McpTransport.STDIO) return "未知传输（暂不支持）"
    val command = server.command?.takeIf(String::isNotBlank) ?: "<未填写启动命令>"
    val rendered = mutableListOf(renderCommandArgument(command))
    var redactNext = false
    server.arguments.forEach { argument ->
        val optionName = argument.substringBefore('=').lowercase()
        val sensitiveOption = SENSITIVE_COMMAND_OPTIONS.any { fragment -> optionName.contains(fragment) }
        rendered += when {
            redactNext -> "<redacted>"
            sensitiveOption && argument.contains('=') -> "${argument.substringBefore('=')}=<redacted>"
            else -> renderCommandArgument(argument)
        }
        redactNext = sensitiveOption && !argument.contains('=')
    }
    return rendered.joinToString(" ")
}

/**
 * 生成远程测试步骤使用的安全 URL。
 *
 * 查询参数可能被用户用于临时凭据，因此只展示 scheme、host、port 和 path；存在 query 时固定显示
 * `<redacted>`。该字符串仅用于说明请求目标，不参与真实 HTTP 连接。
 */
private fun mcpRemoteEndpointPreview(rawUrl: String?): String {
    val uri = rawUrl?.let { value -> runCatching { java.net.URI.create(value) }.getOrNull() }
        ?: return "<无效 URL>"
    val scheme = uri.scheme ?: return "<无效 URL>"
    val rawHost = uri.host ?: return "<无效 URL>"
    val host = if (':' in rawHost) "[$rawHost]" else rawHost
    val port = if (uri.port >= 0) ":${uri.port}" else ""
    val path = uri.rawPath?.takeIf(String::isNotEmpty) ?: "/"
    val query = if (uri.rawQuery != null) "?<redacted>" else ""
    return "$scheme://$host$port$path$query"
}

/** 对仅用于展示的命令参数加双引号；不参与实际进程启动或 shell 解析。 */
private fun renderCommandArgument(value: String): String =
    if (value.any(Char::isWhitespace) || value.contains('"')) {
        "\"${value.replace("\"", "\\\"")}\""
    } else {
        value
    }

/**
 * 参数名包含这些片段时隐藏其值。
 *
 * 这是展示层的纵深防护，不改变 MCP 统一模型对 arguments 原样保留的语义。
 */
private val SENSITIVE_COMMAND_OPTIONS = listOf(
    "token",
    "password",
    "passwd",
    "secret",
    "credential",
    "api-key",
    "apikey",
    "authorization",
)

/**
 * 返回面向用户的连接方式名称。
 *
 * 内部仍保留稳定枚举值，界面名称只解释使用场景和协议代际，不把某个目标工具的 `type` 或
 * `transport` 字段名冒充跨工具统一配置。
 */
private fun mcpEditorTransportLabel(transport: McpTransport): String = when (transport) {
    McpTransport.STDIO -> "STDIO"
    McpTransport.HTTP -> "Streamable HTTP"
    McpTransport.SSE -> "SSE"
    McpTransport.UNKNOWN -> "未知"
}

/**
 * Codex 风格的表单分组卡片。
 *
 * 卡片只提供视觉分组，不持有状态，也不改变保存边界。统一圆角、边框和内边距让基础信息、
 * 连接字段与可重复配置形成稳定层级，避免旧表格式布局同时出现过多边框。
 *
 * @param content 卡片内的纵向表单内容。
 */
@Composable
private fun McpEditorSectionCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, McpPanelBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            content = content,
        )
    }
}

/** 表单字段的外置标签；与 Codex 配置界面一致，不把标签嵌入输入框边框。 */
@Composable
private fun McpEditorFieldLabel(text: String) {
    Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

/**
 * 紧凑的连接方式选择器。
 *
 * 选项采用文字胶囊而非三个大按钮，减少视觉重量。SSE 保留为兼容选项，协议说明由 Tips 面板承担。
 */
@Composable
private fun McpTransportSelector(
    selected: McpTransport,
    enabled: Boolean,
    onSelected: (McpTransport) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        McpTransport.entries.filterNot { it == McpTransport.UNKNOWN }.forEach { option ->
            val isSelected = selected == option
            Surface(
                modifier = Modifier
                    .height(32.dp)
                    .clickable(enabled = enabled) { onSelected(option) },
                shape = RoundedCornerShape(16.dp),
                color = if (isSelected) Color(0xFFF1F5F9) else Color.Transparent,
                border = if (isSelected) BorderStroke(1.dp, McpPanelBorder) else null,
            ) {
                Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(
                        mcpEditorTransportLabel(option),
                        fontSize = 11.sp,
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else McpMuted,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/**
 * 标题右侧的配置说明入口。
 *
 * 悬停只显示短提示，点击由父组件切换独立说明框。问号按钮没有保存或同步副作用。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun McpConfigurationTipsButton(expanded: Boolean, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text("配置说明", fontSize = 11.sp) } },
        state = rememberTooltipState(isPersistent = true),
    ) {
        Surface(
            modifier = Modifier.width(24.dp).height(24.dp).clickable(onClick = onClick),
            shape = RoundedCornerShape(12.dp),
            color = if (expanded) MaterialTheme.colorScheme.primaryContainer else Color(0xFFF1F5F9),
            border = BorderStroke(1.dp, McpPanelBorder),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "?",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (expanded) MaterialTheme.colorScheme.primary else McpMuted,
                )
            }
        }
    }
}

/**
 * 从 MCP 新手配置手册压缩出的独立说明框。
 *
 * 只解释完成当前表单所需的连接、认证、引用和本地存储语义，不复述客户端配置文件全文，
 * 避免说明再次挤占主流程。内容不包含任何当前 Server 的真实密钥。
 */
@Composable
private fun McpConfigurationTipsPanel() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFFF8FAFC),
        border = BorderStroke(1.dp, McpPanelBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text("配置说明", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            McpConfigurationTipLine(
                "连接方式",
                "STDIO 启动本地命令；Streamable HTTP 连接远程 MCP；SSE 仅用于兼容旧服务。",
            )
            McpConfigurationTipLine(
                "Bearer",
                "填写来源键后自动生成 Authorization: Bearer <token>，不要在附加 Header 中重复配置 Authorization。",
            )
            McpConfigurationTipLine(
                "标头",
                "按 Key / Value 原样保存，可直接填写 X-Auth-token、X-API-Key、租户等字段，并且可以与 Bearer 同时存在。",
            )
            McpConfigurationTipLine(
                "来自环境变量的标头",
                "这是可选方式：仅在希望由系统环境变量提供值时填写 Header 名称和环境变量名称。",
            )
            McpConfigurationTipLine(
                "环境变量引用",
                "应用只保存变量名；实际值由启动 Codex、Cursor 或 Claude 的运行环境提供。",
            )
            McpConfigurationTipLine(
                "Cursor envFile",
                "保存时自动提取变量名并转换为三端引用；变量值不保留，仍由各工具启动环境提供。",
            )
            Text(
                "跨工具占位符由应用自动转换：Codex 使用原生环境变量字段，Cursor 使用 \${env:VAR}，Claude 使用 \${VAR}。",
                fontSize = 9.sp,
                color = McpMuted,
            )
        }
    }
}

/** 配置说明中的紧凑“概念—解释”行。 */
@Composable
private fun McpConfigurationTipLine(label: String, description: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, modifier = Modifier.width(104.dp), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Text(description, modifier = Modifier.weight(1f), fontSize = 10.sp, color = McpMuted)
    }
}

/**
 * HTTP/SSE 的可选 Bearer 配置。
 *
 * 来源键为空即表示不启用 Bearer，减少额外的“无认证 / Bearer”开关。自定义认证字段属于可多条
 * 声明的附加 Header，可在下方分组中与 Bearer 同时配置。应用只保存 Token 环境变量名。
 */
@Composable
private fun McpBearerConfigurationEditor(
    authentication: McpEditorAuthentication,
    enabled: Boolean,
    onAuthenticationChange: (McpEditorAuthentication) -> Unit,
) {
    McpEditorFieldLabel("Bearer 令牌（可选）")
    Text(
        "来源键为空表示不启用；应用会为 Cursor/Claude 自动补全 Bearer 前缀。",
        fontSize = 9.sp,
        color = McpMuted,
    )
    McpLabeledCompactField(
        label = "Token 环境变量",
        value = authentication.sourceKey,
        onValueChange = { value ->
            // 清空来源键即关闭 Bearer；重新填写时恢复标准 Bearer 模式。
            onAuthenticationChange(
                McpEditorAuthentication(
                    mode = if (value.isBlank()) {
                        McpEditorAuthenticationMode.NONE
                    } else {
                        McpEditorAuthenticationMode.BEARER_TOKEN
                    },
                    sourceKey = value,
                ),
            )
        },
        placeholder = "例如 MCP_BEARER_TOKEN",
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
    if (authentication.mode == McpEditorAuthenticationMode.BEARER_TOKEN) {
        Text("运行时读取环境变量 ${authentication.sourceKey.trim()}。", fontSize = 9.sp, color = McpMuted)
    }
}

/**
 * 带顶部短标签的紧凑输入框，用于认证区横向字段。
 *
 * @param label 输入含义。
 * @param value 当前窗口文本。
 * @param placeholder 空值提示，不得包含真实密钥。
 */
@Composable
private fun McpLabeledCompactField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 9.sp, color = McpMuted)
        McpCompactEditorField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * MCP 环境变量与 Header 的结构化配置区域。
 *
 * @param rows 当前编辑行；允许为空。
 * @param transport 当前传输方式，用于决定新增行默认作用域；主要远程认证由独立区域维护。
 * @param enabled 保存期间为 false，防止用户修改正在提交的数据。
 * @param onRowsChange 任一行新增、删除或字段变化后的完整不可变快照回调。
 */
@Composable
private fun McpStructuredConfigurationEditor(
    rows: List<McpEditorConfigRow>,
    transport: McpTransport,
    enabled: Boolean,
    onRowsChange: (List<McpEditorConfigRow>) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (transport == McpTransport.STDIO) {
            McpConfigurationGroup(
                title = "环境变量",
                addLabel = "添加环境变量",
                scope = McpEditorConfigScope.ENVIRONMENT,
                valueKind = McpEditorValueKind.LITERAL,
                rows = rows,
                enabled = enabled,
                onRowsChange = onRowsChange,
            )
            McpConfigurationGroup(
                title = "来自系统环境的变量",
                addLabel = "添加变量引用",
                scope = McpEditorConfigScope.ENVIRONMENT,
                valueKind = McpEditorValueKind.SECRET_REF,
                rows = rows,
                enabled = enabled,
                onRowsChange = onRowsChange,
            )
        } else {
            McpConfigurationGroup(
                title = "标头",
                addLabel = "添加标头",
                scope = McpEditorConfigScope.HEADER,
                valueKind = McpEditorValueKind.LITERAL,
                rows = rows,
                enabled = enabled,
                onRowsChange = onRowsChange,
            )
            McpConfigurationGroup(
                title = "来自环境变量的标头",
                addLabel = "添加变量标头",
                scope = McpEditorConfigScope.HEADER,
                valueKind = McpEditorValueKind.SECRET_REF,
                rows = rows,
                enabled = enabled,
                onRowsChange = onRowsChange,
            )
        }

        // 跨传输编辑时保留当前连接方式通常不会创建的配置行，防止用户切换 transport 后看不见
        // 既有内容。只有确实存在时才显示，避免普通表单出现无关分组。
        val secondaryScope = if (transport == McpTransport.STDIO) {
            McpEditorConfigScope.HEADER
        } else {
            McpEditorConfigScope.ENVIRONMENT
        }
        McpEditorValueKind.entries.forEach { kind ->
            if (rows.any { it.scope == secondaryScope && it.valueKind == kind }) {
                McpConfigurationGroup(
                    title = if (secondaryScope == McpEditorConfigScope.HEADER) {
                        if (kind == McpEditorValueKind.LITERAL) "附加标头（高级）" else "变量标头（高级）"
                    } else {
                        if (kind == McpEditorValueKind.LITERAL) "环境变量（高级）" else "变量传递（高级）"
                    },
                    addLabel = if (secondaryScope == McpEditorConfigScope.HEADER) "添加标头" else "添加环境变量",
                    scope = secondaryScope,
                    valueKind = kind,
                    rows = rows,
                    enabled = enabled,
                    onRowsChange = onRowsChange,
                )
            }
        }
    }
}

/**
 * Codex 风格的一类可重复配置。
 *
 * 每个分组隐含固定的作用域和值类型，因此行内只保留 Codex 同类表单所需的“键/值”两列。直接值
 * 与来自环境变量的值由分组区分，不再额外要求用户理解兼容层类型名称。
 */
@Composable
private fun McpConfigurationGroup(
    title: String,
    addLabel: String,
    scope: McpEditorConfigScope,
    valueKind: McpEditorValueKind,
    rows: List<McpEditorConfigRow>,
    enabled: Boolean,
    onRowsChange: (List<McpEditorConfigRow>) -> Unit,
) {
    val groupRows = rows.filter { it.scope == scope && it.valueKind == valueKind }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        McpEditorFieldLabel(title)
        groupRows.forEach { row ->
            McpSimpleConfigurationRow(
                row = row,
                enabled = enabled,
                onChange = { changed -> onRowsChange(rows.map { if (it.id == row.id) changed else it }) },
                onRemove = { onRowsChange(rows.filterNot { it.id == row.id }) },
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth().height(34.dp).clickable(enabled = enabled) {
                onRowsChange(
                    rows + McpEditorConfigRow(
                        id = rows.nextEditorRowId(),
                        scope = scope,
                        key = "",
                        valueKind = valueKind,
                        value = "",
                    ),
                )
            },
            shape = RoundedCornerShape(7.dp),
            color = Color(0xFFF1F5F9),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("+ $addLabel", fontSize = 11.sp, color = McpMuted)
            }
        }
    }
}

/**
 * 简化配置行。
 *
 * 两种分组都只显示“键/值”两列：直接保存分组的第二列是最终值，来自环境变量分组的第二列是变量名。
 * 环境变量引用在第二列下方明确提示运行时读取，不提供实际值输入。
 */
@Composable
private fun McpSimpleConfigurationRow(
    row: McpEditorConfigRow,
    enabled: Boolean,
    onChange: (McpEditorConfigRow) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        McpCompactEditorField(
            value = row.key,
            onValueChange = { onChange(row.copy(key = it)) },
            placeholder = if (row.scope == McpEditorConfigScope.HEADER) {
                "例如 X-Auth-token"
            } else {
                "例如 MCP_MODE"
            },
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
        if (row.valueKind == McpEditorValueKind.LITERAL) {
            McpCompactEditorField(
                value = row.value,
                onValueChange = { onChange(row.copy(value = it)) },
                placeholder = "值",
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                McpCompactEditorField(
                    value = row.value,
                    onValueChange = { onChange(row.copy(value = it)) },
                    placeholder = "环境变量名称，例如 FLUX_MCP_TOKEN",
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (row.value.isNotBlank()) {
                    Text("运行时读取环境变量 ${row.value.trim()}。", fontSize = 9.sp, color = McpMuted)
                }
            }
        }
        Box(
            modifier = Modifier.width(32.dp).height(36.dp).clickable(enabled = enabled, onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Text("×", color = MaterialTheme.colorScheme.error, fontSize = 16.sp)
        }
    }
}

/**
 * MCP 配置表的 36dp 单行输入框。
 *
 * 该组件只回传当前字符，不自行保存配置或读取环境变量实际值。
 */
@Composable
private fun McpCompactEditorField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(36.dp),
        shape = RoundedCornerShape(6.dp),
        color = if (enabled) Color.White else Color(0xFFF8FAFC),
        border = BorderStroke(1.dp, McpPanelBorder),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxSize(),
            decorationBox = { innerTextField ->
                Box(Modifier.fillMaxSize().padding(horizontal = 9.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, fontSize = 9.sp, color = McpMuted)
                    innerTextField()
                }
            },
        )
    }
}

/** 为新增配置行生成当前窗口内不重复的递增 ID；空列表从 0 开始。 */
private fun List<McpEditorConfigRow>.nextEditorRowId(): Long = (maxOfOrNull(McpEditorConfigRow::id) ?: -1L) + 1L

/**
 * MCP 停用/移除确认明确声明中央快照、订阅和项目配置的处理结果。
 */
@Composable
private fun McpManagementDialog(
    action: McpManagementAction,
    impact: ArtifactRemovalImpact,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val removal = action == McpManagementAction.REMOVE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (removal) "确认移除中央 MCP？" else "确认取消 MCP 生效？") },
        text = {
            Text(
                if (removal) {
                    "${impact.artifact.name} 包含 ${impact.revisionCount} 个 Revision，关联 ${impact.subscriptionCount} 个订阅。" +
                        "中央快照会移入回收区；Cursor、Codex、Claude 项目配置不会被删除。"
                } else {
                    "将取消 ACTIVE Revision 并停用 ${impact.subscriptionCount} 个订阅；历史 Revision 和项目配置会继续保留。"
                },
            )
        },
        confirmButton = { Button(onClick = onConfirm) { Text(if (removal) "确认移除" else "确认取消生效") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

/**
 * 项目级/用户级 MCP 单 Server 移除确认。
 *
 * 文案明确共享文件和其它 Server 会保留，并展示精确作用域、工具与路径。确认后执行层仍复核文件和
 * Server 双 Hash；本弹窗不授予覆盖确认后外部修改的权限。
 */
@Composable
private fun McpScopedRemovalConfirmationDialog(
    plan: McpScopedRemovalPlan,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    // Diff 窗口状态绑定本次不可变计划；切换目标后必须关闭，避免继续显示上一文件的删除结果。
    var previewVisible by remember(plan.scope, plan.tool, plan.serverName, plan.expectedServerHash) {
        mutableStateOf(false)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认移除${plan.scope.displayName} MCP？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("将从 ${plan.tool.displayName} ${plan.scope.displayName}配置中移除 Server：${plan.serverName}。")
                plan.projectName?.let { projectName -> Text("项目：$projectName", fontSize = 11.sp, color = McpMuted) }
                Text(
                    plan.targetPath.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = McpMuted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (plan.scope == McpRemovalScope.PROJECT) {
                        "共享配置文件、其它 MCP Server 和中央制品都会保留；对应项目同步订阅会一并取消。执行前若现场变化，本次操作会安全失败。"
                    } else {
                        "共享配置文件、其它 MCP Server、项目配置和中央制品都会保留。执行前若现场变化，本次操作会安全失败。"
                    },
                )
                val preservedSummary = when {
                    plan.preservedServerNames.isEmpty() -> "删除后共享配置中没有其它 MCP Server；共享配置文件本身仍会保留。"
                    plan.preservedServerNames.size <= 6 ->
                        "仍会保留 ${plan.preservedServerNames.size} 个 Server：${plan.preservedServerNames.joinToString("、")}。"
                    else ->
                        "仍会保留 ${plan.preservedServerNames.size} 个 Server：${plan.preservedServerNames.take(6).joinToString("、")} 等。"
                }
                Text(preservedSummary, fontSize = 11.sp, color = McpMuted)
                OutlinedButton(
                    onClick = { previewVisible = true },
                    enabled = !isBusy,
                ) {
                    Text("预览目标文件 Diff")
                }
            }
        },
        confirmButton = { Button(onClick = onConfirm, enabled = !isBusy) { Text("确认移除 MCP") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isBusy) { Text("返回") } },
    )
    if (previewVisible) {
        McpScopedRemovalFileDiffDialog(plan = plan, onDismiss = { previewVisible = false })
    }
}

/**
 * MCP 单 Server 移除前后的完整目标文件 Diff。
 *
 * 左侧是确认时重新读取的当前共享配置，右侧是安全 writer 使用真实删除渲染器在内存中生成的结果；
 * 因而用户既能看到目标 Server 的删除行，也能确认其它 Server 和顶层字段仍保留。窗口只读，不提供
 * 应用方向按钮；关闭后回到原确认框，真正执行仍重新验证整文件与单 Server 双 Hash。
 */
@Composable
private fun McpScopedRemovalFileDiffDialog(
    plan: McpScopedRemovalPlan,
    onDismiss: () -> Unit,
) {
    val fileDiff = remember(plan.targetFileBeforeText, plan.targetFileAfterText) {
        buildMcpCanonicalFileDiff(plan.targetFileBeforeText, plan.targetFileAfterText)
    }
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "预览 MCP 移除目标文件 Diff",
        state = rememberDialogState(width = 1100.dp, height = 720.dp),
    ) {
        MaterialTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("移除 ${plan.serverName} · ${plan.scope.displayName} ${plan.tool.displayName}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        plan.targetPath.toString(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = McpMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "左侧为当前目标文件，右侧为移除单个 Server 后的完整目标文件。红色行将被删除；其它 Server 和顶层配置应继续保留。",
                        color = Color(0xFFB91C1C),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SkillSideBySideFileDiffPanel(
                        file = fileDiff,
                        left = SkillDiffSideDescriptor(
                            title = "当前目标文件",
                            metadata = "删除前",
                            path = plan.targetPath.toString(),
                        ),
                        right = SkillDiffSideDescriptor(
                            title = "移除后目标文件",
                            metadata = "删除 ${plan.serverName} 后",
                            path = plan.targetPath.toString(),
                        ),
                        applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        OutlinedButton(onClick = onDismiss) { Text("关闭预览") }
                    }
                }
            }
        }
    }
}

/** MCP 页面通用下拉筛选；调用方传入的选项已经包含恢复默认状态的“全部”项。 */
@Composable
private fun <T> FilterMenu(label: String, options: List<T>, optionText: (T) -> String, onSelected: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("$label  ▾", fontSize = 11.sp) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionText(option), fontSize = 11.sp) },
                    onClick = {
                        expanded = false
                        onSelected(option)
                    },
                )
            }
        }
    }
}

/**
 * MCP 制品库工具栏使用的紧凑搜索框。
 *
 * 该组件与 Rule 搜索框保持相同的 40dp 高度、8dp 圆角和字体层级。使用 BasicTextField 是为了
 * 避免 Material3 表单输入框的默认最小高度撑大工具栏；查询仍通过 [onValueChange] 回传父组件，
 * 不读取 MCP 配置、SecretRef 明文或项目文件。
 *
 * @param value 当前查询文字，允许为空。
 * @param placeholder 查询为空时显示的说明文字。
 * @param onValueChange 用户输入变化回调，只更新页面筛选状态。
 * @param modifier 调用方提供的宽度约束；组件高度固定为 40dp。
 */
@Composable
private fun McpLibrarySearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(8.dp),
        color = Color.White,
        border = BorderStroke(1.dp, McpPanelBorder),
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
                        Text(placeholder, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    innerTextField()
                }
            },
        )
    }
}

/** 统计卡片保持与 Rule 制品库一致的白底、固定高度和紧凑字体层级。 */
@Composable
private fun McpSummaryCard(label: String, value: String, modifier: Modifier) {
    Surface(
        modifier = modifier.height(68.dp),
        shape = RoundedCornerShape(8.dp),
        color = Color.White,
        border = BorderStroke(1.dp, McpPanelBorder),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 11.sp, color = McpMuted)
            Text(value, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** 详情字段统一左右排版，值可换行但不使用输入控件，避免误导为即时编辑。 */
@Composable
private fun McpDetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, modifier = Modifier.width(90.dp), color = McpMuted, fontSize = 11.sp)
        Text(value, modifier = Modifier.weight(1f), fontSize = 11.sp, fontFamily = if (label in setOf("命令", "URL")) FontFamily.Monospace else FontFamily.Default)
    }
}

/** 创建不含任何密钥或工具专属字段的空 STDIO Server，供新建窗口初始化。 */
private fun emptyMcpServer(): McpServerDefinition = McpServerDefinition(
    name = "", transport = McpTransport.STDIO, command = "", arguments = emptyList(), url = null,
    workingDirectory = null, environment = emptyMap(), forwardedEnvironmentVariables = emptyList(),
    headers = emptyMap(), environmentHeaders = emptyMap(), bearerToken = null, enabled = null, required = null,
    enabledTools = emptyList(), disabledTools = emptyList(), unknownFields = emptyMap(),
)

/** 配置值的安全展示：Literal 原样显示，环境变量来源只显示变量名。 */
private fun McpConfigValue.safeText(): String = when (this) {
    is McpConfigValue.Literal -> value
    is McpConfigValue.Secret -> "环境变量(${reference.sourceKey})"
}

/** 把中央管理项转换成 Secret 管理服务需要的只读摘要。 */
internal fun ManagedMcpLibraryItem.toCentralSummary(): McpCentralArtifactSummary = McpCentralArtifactSummary(
    artifact = artifact,
    transport = server?.transport ?: McpTransport.UNKNOWN,
    secretRefKeys = secretRefKeys,
    missingSecretRefKeys = missingSecretRefKeys,
    warnings = warnings,
)

/**
 * 汇总 MCP 显式刷新的两条独立失败来源。
 *
 * @param userEnvironmentFailure 用户级 Codex/Cursor/Claude 标准配置扫描异常，可为空。
 * @param libraryFailure 中央列表、Revision、项目缓存关系或本机测试记录读取异常，可为空。
 * @return 无失败时返回 `null`；否则返回可直接展示的中文摘要。异常正文仅用于当前 UI，不写日志。
 */
internal fun mcpLibraryRefreshFailureMessage(
    userEnvironmentFailure: Throwable?,
    libraryFailure: Throwable?,
): String? = buildList {
    if (userEnvironmentFailure != null) {
        add(userEnvironmentFailure.message?.takeIf(String::isNotBlank) ?: "扫描用户级 MCP 配置失败")
    }
    if (libraryFailure != null) {
        add(libraryFailure.message?.takeIf(String::isNotBlank) ?: "读取 MCP 制品库失败")
    }
}.takeIf { failures -> failures.isNotEmpty() }?.joinToString("；")

/** 统一创建/激活结果消息，避免三个导入入口使用不同 Revision 术语。 */
private fun resultMessage(change: ArtifactImportChange, name: String, revision: Long): String = when (change) {
    ArtifactImportChange.CREATED_REVISION -> "$name 已保存为 r$revision 并生效。"
    ArtifactImportChange.REACTIVATED_REVISION -> "$name 已重新激活 r$revision。"
    ArtifactImportChange.NO_CHANGE -> "$name 与当前生效 Revision 一致，无需新增版本。"
}

/**
 * 使用 Windows/macOS 原生“所有文件”窗口选择 MCP 配置。
 *
 * 选择器负责面包屑、地址栏和文件确认，不按扩展名隐藏文件；JSON/TOML 格式、结构与敏感字段约束
 * 仍由 `prepareFileImport` 对应的应用服务解析器统一校验。取消时返回 `null` 且不产生错误提示。
 */
private fun chooseMcpFile(): Path? = NativeFileChooser.chooseFile(title = "选择 MCP 配置文件")

/** 项目发现关系使用安全且一致的语义色。 */
private fun relationColor(state: DiscoveredMcpLibraryState): Color = when (state) {
    DiscoveredMcpLibraryState.SAME_AS_CENTRAL -> McpSuccess
    DiscoveredMcpLibraryState.NOT_IMPORTED -> McpMuted
    DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL,
    DiscoveredMcpLibraryState.CENTRAL_INACTIVE,
    -> McpWarning
}
