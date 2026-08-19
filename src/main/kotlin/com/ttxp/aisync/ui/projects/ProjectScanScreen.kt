package com.ttxp.aisync.ui.projects

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import com.ttxp.aisync.application.AiRecognitionSessionManager
import com.ttxp.aisync.application.EffectiveConfigurationComparisonService
import com.ttxp.aisync.application.EffectiveConfigurationGroupingService
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.UserConfigurationGroupingService
import com.ttxp.aisync.application.UserConfigurationSyncAction
import com.ttxp.aisync.application.UserConfigurationSyncService
import com.ttxp.aisync.application.UserEnvironmentDiscoveryService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.AiRecognitionSessionSnapshot
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.EffectiveArtifactGroup
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.RecognitionDraft
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import com.ttxp.aisync.domain.isEffectiveFromStandardScan
import com.ttxp.aisync.ui.components.AppContextMenuArea
import com.ttxp.aisync.ui.components.AppContextMenuItem
import com.ttxp.aisync.ui.components.ResizableHorizontalTable
import com.ttxp.aisync.ui.components.ResizableTableHeaderCell
import com.ttxp.aisync.ui.components.rememberResizableTableColumnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.ttxp.aisync.ui.components.NativeDirectoryChooser

private val CardBorder = Color(0xFFE2E8F0)
private val HeaderBackground = Color(0xFFF8FAFC)
/** 项目选中行使用当前主题容器色，避免颜色设置只影响按钮。 */
private val SelectedProjectBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
private val ErrorBackground = Color(0xFFFEF2F2)
private val ScanIndicatorSize = 20.dp
/** 能够转换为 [ProjectScanResult] 标准制品的增强识别类型；其它确认类型需单独追加展示。 */
private val STANDARD_SCAN_ASSET_KINDS = setOf(
    RecognizedAssetKind.SKILL,
    RecognizedAssetKind.MCP_CONFIG,
    RecognizedAssetKind.RULE,
)
/** 表格行末进入详情符号的固定宽度，其余空间由四个数据列按比例完整分配。 */
private val ArtifactTableActionWidth = 28.dp
/** 项目明细表每行左右内边距；计算横向溢出时必须计入固定宽度，避免末列被裁切。 */
private val ArtifactTableHorizontalPadding = 12.dp
private val DisplayDateTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/** 当前项目明细表四个数据列的初始宽度；用户拖动表头后由共享列宽状态接管实际宽度。 */
internal data class ArtifactTableColumns(
    val name: Dp,
    val type: Dp,
    val tool: Dp,
    val scope: Dp,
)

/**
 * 根据右侧现场区域的首次可用宽度分配表格初始列宽，不留下固定列宽造成的大块空白。
 *
 * 名称列承担长制品名称，获得 44%；类型、工具分别获得 16% 和 18%；作用域使用剩余宽度。
 * 最后一个详情箭头使用固定 [ArtifactTableActionWidth]，因此不同窗口尺寸下所有列仍严格落在表格内。
 *
 * @param availableWidth 表格父容器给出的非负最大宽度。
 * @return 四个数据列的初始宽度；极窄约束下允许为 0dp，随后由表格状态提升到各列最小宽度。
 */
internal fun calculateArtifactTableColumns(availableWidth: Dp): ArtifactTableColumns {
    val dataWidth = maxOf(availableWidth - ArtifactTableActionWidth, 0.dp)
    val name = dataWidth * 0.44f
    val type = dataWidth * 0.16f
    val tool = dataWidth * 0.18f
    return ArtifactTableColumns(
        name = name,
        type = type,
        tool = tool,
        scope = dataWidth - name - type - tool,
    )
}

/** 区分登记前确认弹窗最终要执行工作区发现还是单目录手动登记。 */
private enum class RegistrationMode {
    DISCOVER_WORKSPACE,
    REGISTER_MANUALLY,
}

/**
 * 待用户决定“新开工作区”还是“归集到已有工作区”的登记请求。
 *
 * @property mode 原始操作类型。
 * @property sourcePath 用户输入的扫描根或项目根，不会因归集选择而改变。
 * @property containingWorkspaces 能包含 [sourcePath] 的已有祖先工作区，按最近祖先优先。
 */
private data class PendingRegistration(
    val mode: RegistrationMode,
    val sourcePath: Path,
    val containingWorkspaces: List<Path>,
)

/** 表示右键迁移弹窗正在处理单项目还是整个工作区树节点。 */
private sealed interface WorkspaceMigrationSubject {
    /** 单项目迁移只更新指定项目的工作区归属。 */
    data class Project(val project: RegisteredProject) : WorkspaceMigrationSubject

    /** 整体迁移会原子更新来源节点内的全部项目。 */
    data class Workspace(val group: ProjectTreeGroup) : WorkspaceMigrationSubject
}

/**
 * 展示工作区发现、受管制品过滤、项目登记和扫描缓存管理界面。
 *
 * @param workspaceService 非空的项目工作区应用服务。文件扫描和数据库操作会切换到 IO 调度器，
 * Compose 状态只在主线程更新。页面只管理应用数据库，不直接修改用户选择的项目目录。
 * @param userEnvironmentService 用户级 Skill/MCP/Rule 只读发现服务；其快照只保存在页面运行期，
 * 不进入项目扫描缓存，也不会修改用户目录。
 * @param userConfigurationSyncService 用户级 Skill/MCP 单目标补齐执行器；不创建虚拟项目。
 * @param aiRecognitionSessionManager 应用级 AI 识别会话和单任务队列；页面只打开二级框并转发操作。
 * @param isActive 当前是否为侧栏正在展示的页面；页面重新激活时重读项目和扫描缓存摘要。
 * @param projectScanCacheRevision 应用级扫描缓存失效版本。同步中心在后台重扫项目后会推进该值，
 * 使常驻项目页重新读取 SQLite，而不是继续展示同步前的制品计数和明细。
 * @param onScanCacheChanged 项目扫描缓存成功写入、替换或删除后的通知。调用方应据此使依赖
 * `project_scan_cache` / `discovered_artifact_cache` 的常驻页面失效并重新查询；失败的操作不会通知。
 * @param onArtifactLibraryRequested 用户从制品详情请求进入制品库时调用；同时传递来源项目和扫描
 * 制品，使 MCP 发现弹窗可以按项目名预填查询。页面导航和定位由应用根组件负责，本页面不会
 * 直接导入或修改中央制品。
 */
/*
 * Compose 新手提示：本页面所有 `var xxx by remember { mutableStateOf(...) }` 声明的变量都是
 * “可观察状态”——它们的值一旦被赋值，Compose 会自动重新执行读取过该状态的界面代码块（重组），
 * 从而更新屏幕显示，而不需要手动调用任何“刷新界面”的方法。[remember] 保证这些状态在页面
 * 因为父级重组而重新执行时不会被重置为初始值，只有整个 Composable 从界面上彻底移除后才会丢失。
 * [rememberCoroutineScope] 则提供一个绑定到本 Composable 生命周期的协程作用域：点击按钮等
 * 事件回调本身不能是 `suspend` 函数，因此凡是需要访问数据库/文件系统（IO 操作）的地方，
 * 都通过 `coroutineScope.launch { ... }` 启动一个协程来完成，页面销毁时协程也会自动取消。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectScanScreen(
    workspaceService: ProjectWorkspaceService,
    userEnvironmentService: UserEnvironmentDiscoveryService,
    userConfigurationSyncService: UserConfigurationSyncService,
    aiRecognitionSessionManager: AiRecognitionSessionManager,
    isActive: Boolean = true,
    projectScanCacheRevision: Long = 0L,
    onScanCacheChanged: () -> Unit,
    onArtifactLibraryRequested: (RegisteredProject, DiscoveredArtifact) -> Unit,
) {
    // 工具栏输入框中当前显示的路径文本（用户手输或从下拉历史/文件选择器回填）。
    var pathText by remember { mutableStateOf("") }
    // 当前数据库中的全部已登记项目快照；左侧项目树和详情面板都依赖这份数据渲染。
    var projects by remember { mutableStateOf<List<RegisteredProject>>(emptyList()) }
    // 当前详情面板展示的项目 ID；为 null 表示尚未选中任何项目（展示 EmptyProjectPanel）。
    var selectedProjectId by remember { mutableStateOf<String?>(null) }
    // 当前选中项目对应的扫描缓存结果；为 null 表示该项目还没有扫描过或缓存已被清空。
    var scanResult by remember { mutableStateOf<ProjectScanResult?>(null) }
    // 用户级 Skill/MCP/Rule 的独立内存快照；它不会写入 SQLite 或复制到每个项目扫描缓存。
    var userEnvironmentResult by remember { mutableStateOf<UserEnvironmentScanResult?>(null) }
    // 非 null 时打开用户级补齐确认框；它与详情抽屉共享同一逻辑分组，但执行时重新校验物理来源。
    var pendingUserSyncGroup by remember { mutableStateOf<com.ttxp.aisync.domain.UserConfigurationArtifactGroup?>(null) }
    var isUserConfigurationSyncing by remember { mutableStateOf(false) }
    var userConfigurationSyncError by remember { mutableStateOf<String?>(null) }
    // true 表示左树当前选中固定“当前用户环境”节点，而不是某个项目叶子。
    var userEnvironmentSelected by remember { mutableStateOf(false) }
    // 用户环境节点下选中的工具；null 表示查看三种工具共享的完整用户目录视图。
    var selectedUserTool by remember { mutableStateOf<ToolType?>(null) }
    /*
     * 项目详情默认聚焦项目现场，避免首次进入时被大量用户级继承项稀释；用户主动切换作用域后，
     * 项目切换仍保留当前选择，便于连续核对多个项目的同类配置。
     */
    var projectConfigurationView by remember { mutableStateOf(DefaultProjectConfigurationView) }
    // 当前项目明细的分类筛选。它只影响内存中的列表展示，不重新扫描，也不参与制品库跨项目聚合。
    var scanContentFilter by remember { mutableStateOf(ProjectScanContentFilter.ALL) }
    // 非 null 时打开统一用户/项目配置抽屉；切换项目、刷新快照或离开页面时必须关闭旧详情。
    var configurationDrawerTarget by remember { mutableStateOf<ProjectConfigurationDrawerTarget?>(null) }
    // 抽屉宽度在当前页面生命周期内记忆；窗口缩小时只限制实际显示值，不覆盖用户保存宽度。
    var configurationDrawerWidth by remember { mutableStateOf(ProjectConfigurationDrawerDefaultWidth) }
    // null 表示尚未人工调整高度，首次打开使用当前页面约 74% 的默认高度。
    var configurationDrawerHeight by remember { mutableStateOf<Dp?>(null) }
    // 非 null 时展示扫描问题详情弹窗；问题只来自脱敏扫描缓存，不读取或回显原始配置正文。
    var selectedScanIssue by remember { mutableStateOf<ScanIssue?>(null) }
    // 标签编辑框中的文本（逗号分隔），修改后需要点击“保存”才会真正写入数据库。
    var tagText by remember { mutableStateOf("") }
    // 是否有后台任务正在执行（扫描、登记、迁移等）；为 true 时禁用可能引发重复提交的按钮。
    var isBusy by remember { mutableStateOf(false) }
    // 用户目录刷新与项目写库操作相互独立；单独状态避免只读用户扫描误锁定项目登记按钮。
    var isUserEnvironmentRefreshing by remember { mutableStateOf(false) }
    // 上一次操作成功后展示的绿色提示文案；为 null 时不占用界面空间。
    var statusMessage by remember { mutableStateOf<String?>(null) }
    // 上一次操作失败后展示的红色错误文案；为 null 时不占用界面空间。
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // 是否展示“确认移除全部项目”弹窗；由“批量操作”菜单中的“移除全部”触发。
    var showRemoveAllConfirmation by remember { mutableStateOf(false) }
    // 非 null 时表示“迁移工作区”弹窗处于打开状态，并携带本次迁移的目标是单项目还是整棵子树。
    var migrationSubject by remember { mutableStateOf<WorkspaceMigrationSubject?>(null) }
    // 迁移弹窗下拉框中可选的合法目标工作区（服务层已过滤出真正能包含迁移范围的候选）。
    var migrationTargets by remember { mutableStateOf<List<Path>>(emptyList()) }
    // 迁移弹窗中用户当前选中的目标工作区。
    var selectedMigrationTarget by remember { mutableStateOf<Path?>(null) }
    // 迁移弹窗内部的错误提示（例如未选择目标就点击确认）。
    var migrationErrorMessage by remember { mutableStateOf<String?>(null) }
    // 非 null 时表示手动登记的独立前置确认弹窗已打开；确认前不得查询归集关系或开始登记。
    var pendingManualRegistrationPath by remember { mutableStateOf<Path?>(null) }
    // 非 null 时表示“检测到已有工作区，请选择归集方式”弹窗处于打开状态。
    var pendingRegistration by remember { mutableStateOf<PendingRegistration?>(null) }
    // 归集弹窗中用户当前选中的已有工作区。
    var selectedRegistrationWorkspace by remember { mutableStateOf<Path?>(null) }
    // 非空时打开该项目的 AI 识别二级框；对话框关闭只释放运行期原始输出，不修改项目文件。
    var aiRecognitionProject by remember { mutableStateOf<RegisteredProject?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val recognitionSessions by aiRecognitionSessionManager.sessions.collectAsState()
    // 对照服务是无状态纯内存计算器，页面生命周期内复用同一实例即可。
    val effectiveComparisonService = remember { EffectiveConfigurationComparisonService() }

    suspend fun reloadProjects(preferredProjectId: String? = selectedProjectId) {
        val loaded = withContext(Dispatchers.IO) { workspaceService.listProjects() }
        projects = loaded
        val selected = loaded.firstOrNull { it.id == preferredProjectId } ?: loaded.firstOrNull()
        selectedProjectId = selected?.id
        // 没有任何项目时默认展示仍然可用的用户环境，而不是留下一个无法操作的空白项目详情。
        if (selected == null) userEnvironmentSelected = true
        tagText = selected?.tags?.joinToString(", ").orEmpty()
        scanResult = selected?.let { project ->
            withContext(Dispatchers.IO) { workspaceService.getCachedScanResult(project.id) }
        }
    }

    /** 从 SQLite 重新加载目录历史；调用方必须位于协程中，数据库读取固定切换到 IO 调度器。 */
    suspend fun reloadRecentDirectories() {
        val loaded = withContext(Dispatchers.IO) { workspaceService.listRecentDirectories() }
        // 首次进入页面时用最近目录初始化输入框；用户已经输入内容后不得被后台加载结果覆盖。
        if (pathText.isBlank()) pathText = loaded.firstOrNull()?.toString().orEmpty()
    }

    fun selectProject(project: RegisteredProject) {
        userEnvironmentSelected = false
        selectedProjectId = project.id
        tagText = project.tags.joinToString(", ")
        // 项目切换后关闭旧项目的详情，但保留分类筛选，便于连续比较多个项目的同类制品。
        configurationDrawerTarget = null
        selectedScanIssue = null
        // 旧项目详情不能在新选择加载期间继续展示，否则虽然高亮已切到 A06，右侧仍可能短暂显示 A05。
        scanResult = null
        coroutineScope.launch {
            val loadedScanResult = withContext(Dispatchers.IO) {
                workspaceService.getCachedScanResult(project.id)
            }
            // 用户可能在 IO 返回前又选择了其它项目；只允许当前项目提交结果，避免较慢的旧请求覆盖新详情。
            if (selectedProjectId == project.id) scanResult = loadedScanResult
        }
    }

    /**
     * 选择左树固定用户环境节点或其工具子节点。
     *
     * @param tool 需要聚焦的工具；`null` 表示全部。该操作只切换 Compose 展示状态，不扫描目录；
     * 首次进入页面和用户点击“刷新”才会通过应用服务执行 IO。
     */
    fun selectUserEnvironment(tool: ToolType?) {
        userEnvironmentSelected = true
        selectedUserTool = tool
        configurationDrawerTarget = null
        selectedScanIssue = null
    }

    /** 重新构建用户级配置内存快照；失败保留旧快照，避免瞬时权限问题清空已展示内容。 */
    fun refreshUserEnvironment() {
        // 刷新会替换整个用户快照，先关闭旧抽屉以免继续操作刷新前路径。
        configurationDrawerTarget = null
        coroutineScope.launch {
            isUserEnvironmentRefreshing = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { userEnvironmentService.scan() }
            }.onSuccess { snapshot ->
                userEnvironmentResult = snapshot
                /*
                 * 状态提示必须与右侧主列表口径一致。扫描快照保存物理来源，而主列表会合并跨工具
                 * 同名 Skill/MCP；若直接报告物理数量，用户会看到提示数大于列表行数。
                 */
                val logicalCount = UserConfigurationGroupingService.group(snapshot.artifacts).size
                statusMessage = "已刷新用户环境：发现 $logicalCount 个用户级逻辑配置。"
            }.onFailure { error ->
                errorMessage = error.message ?: "刷新用户级配置失败。"
            }
            isUserEnvironmentRefreshing = false
        }
    }

    /**
     * 打开用户级配置文件或目录。
     *
     * UI 只传递扫描快照路径；应用服务会重新校验当前用户主目录边界、路径存在性与符号链接，
     * 因此无法借此打开用户目录之外的任意位置。
     */
    fun openUserConfigurationFolder(path: Path) {
        coroutineScope.launch {
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { userEnvironmentService.openConfigurationFolder(path) }
            }.onSuccess { folder ->
                statusMessage = "已打开用户级配置目录：$folder"
            }.onFailure { error ->
                errorMessage = error.message ?: "打开用户级配置目录失败。"
            }
        }
    }

    /** 在后台启动系统文件管理器，并把失败原因反馈到项目页面。 */
    fun openProjectFolder(project: RegisteredProject) {
        coroutineScope.launch {
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { workspaceService.openProjectFolder(project.id) }
            }.onSuccess { folder ->
                statusMessage = "已打开项目文件夹：$folder"
            }.onFailure { error ->
                errorMessage = error.message ?: "打开项目文件夹失败。"
            }
        }
    }

    /**
     * 在后台打开当前项目扫描条目所在目录，并将受控路径校验或系统启动错误反馈到页面。
     *
     * @param project 当前项目登记，不可为空；其 ID 决定服务层允许访问的项目根边界。
     * @param scannedPath 制品目录或问题文件的扫描缓存路径，不可为空。
     * 本方法只启动文件管理器，没有数据库或项目文件写入副作用；失败时保留当前详情供用户检查。
     */
    fun openScannedPathFolder(project: RegisteredProject, scannedPath: Path) {
        coroutineScope.launch {
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    workspaceService.openScannedPathFolder(project.id, scannedPath)
                }
            }.onSuccess { folder ->
                statusMessage = "已打开扫描条目所在文件夹：$folder"
            }.onFailure { error ->
                errorMessage = error.message ?: "打开扫描条目所在文件夹失败。"
            }
        }
    }

    /**
     * 执行已经确认归属方式的登记操作。
     *
     * [sourcePath] 始终用于扫描或作为项目根，[registrationWorkspace] 只决定树形分组。所有 IO
     * 均在后台完成；失败不会写入部分项目，成功后刷新目录历史和当前选择。
     */
    fun submitRegistration(
        mode: RegistrationMode,
        sourcePath: Path,
        registrationWorkspace: Path,
    ) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            when (mode) {
                RegistrationMode.DISCOVER_WORKSPACE -> runCatching {
                    withContext(Dispatchers.IO) {
                        workspaceService.registerWorkspace(
                            workspacePath = sourcePath,
                            refreshAfterRegistration = true,
                            registrationWorkspacePath = registrationWorkspace,
                        )
                    }
                }.onSuccess { result ->
                    reloadRecentDirectories()
                    reloadProjects(result.projects.firstOrNull()?.id)
                    // 登记流程已按 refreshAfterRegistration=true 生成扫描缓存；通知制品库重读项目副本。
                    onScanCacheChanged()
                    statusMessage = when {
                        result.discoveredDirectoryCount == 0 ->
                            "没有发现工程/IDE 标志或标准 Skill、MCP、Rule 配置入口。"
                        result.projects.isEmpty() ->
                            "发现 ${result.discoveredDirectoryCount} 个候选目录，但均不满足制品或独立配置目标条件，未登记。"
                        else ->
                            "发现 ${result.discoveredDirectoryCount} 个候选目录，登记 ${result.projects.size} 个，" +
                                "跳过无制品目录 ${result.skippedWithoutArtifactsCount} 个。"
                    }
                    if (result.issues.isNotEmpty()) {
                        errorMessage = result.issues.joinToString("；") { "${it.projectName}: ${it.message}" }
                    }
                }.onFailure { error ->
                    errorMessage = error.message ?: "发现工作区失败。"
                }

                RegistrationMode.REGISTER_MANUALLY -> runCatching {
                    withContext(Dispatchers.IO) {
                        workspaceService.registerDirectoryAsProject(
                            projectPath = sourcePath,
                            workspacePath = registrationWorkspace,
                        )
                    }
                }.onSuccess { project ->
                    reloadRecentDirectories()
                    reloadProjects(project.id)
                    // 手动登记同样会完成首次扫描，不能让已访问过的制品库继续保留旧项目副本。
                    onScanCacheChanged()
                    statusMessage = "已手动登记并刷新 ${project.name}。"
                }.onFailure { error ->
                    errorMessage = error.message ?: "手动登记失败。"
                }
            }
            isBusy = false
        }
    }

    /** 登记前识别严格包含输入路径的已有工作区；存在候选时暂停操作并交由用户明确选择。 */
    fun prepareRegistration(mode: RegistrationMode, sourcePath: Path) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) { workspaceService.findContainingWorkspaces(sourcePath) }
            }.onSuccess { containingWorkspaces ->
                if (containingWorkspaces.isEmpty()) {
                    isBusy = false
                    submitRegistration(mode, sourcePath, sourcePath)
                } else {
                    pendingRegistration = PendingRegistration(mode, sourcePath, containingWorkspaces)
                    selectedRegistrationWorkspace = containingWorkspaces.first()
                    isBusy = false
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "识别已有工作区失败。"
                isBusy = false
            }
        }
    }

    /**
     * 校验页头输入框中的登记目录。
     *
     * @return 合法路径对象；输入为空或路径语法无效时返回 `null` 并更新页面错误提示。
     * 本方法只解析文本，不检查目录是否存在，存在性和目录类型继续由应用服务统一校验。
     */
    fun registrationPathFromInput(): Path? {
        val input = pathText.trim()
        if (input.isEmpty()) {
            errorMessage = "请先输入或选择工作区/项目目录。"
            return null
        }
        return runCatching { Path.of(input) }
            .onFailure { error -> errorMessage = error.message ?: "目录格式不正确。" }
            .getOrNull()
    }

    /**
     * 打开系统目录选择器并把结果回填到页头输入框。
     *
     * 用户取消时不改变页面状态；选择成功后只记录目录历史，不自动执行登记或扫描，确保后续由
     * “手动登记”和“发现并扫描”两个按钮分别触发不同业务流程。
     */
    fun chooseRegistrationDirectory() {
        val selectedPath = chooseDirectory(pathText) ?: return
        pathText = selectedPath.toString()
        coroutineScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { workspaceService.rememberSelectedDirectory(selectedPath) }
                reloadRecentDirectories()
            }.onFailure { error ->
                errorMessage = error.message ?: "缓存所选目录失败。"
            }
        }
    }

    /** 查询单项目的合法已有工作区候选，候选为空时直接给出提示而不打开无内容弹窗。 */
    fun requestProjectMigration(project: RegisteredProject) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    workspaceService.findProjectWorkspaceMigrationTargets(project.id)
                }
            }.onSuccess { targets ->
                if (targets.isEmpty()) {
                    errorMessage = "没有能够包含项目 ${project.rootPath} 的其他已有工作区。"
                } else {
                    migrationSubject = WorkspaceMigrationSubject.Project(project)
                    migrationTargets = targets
                    selectedMigrationTarget = targets.first()
                    migrationErrorMessage = null
                }
            }.onFailure { error -> errorMessage = error.message ?: "读取可迁移工作区失败。" }
            isBusy = false
        }
    }

    /** 查询整个树节点的合法迁移候选；目标必须能够同时包含节点内的每个项目。 */
    fun requestWholeWorkspaceMigration(group: ProjectTreeGroup) {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    workspaceService.findWorkspaceMigrationTargets(group.workspacePath)
                }
            }.onSuccess { targets ->
                if (targets.isEmpty()) {
                    errorMessage = "没有能够包含工作区内全部 ${group.projects.size} 个项目的其他已有工作区。"
                } else {
                    migrationSubject = WorkspaceMigrationSubject.Workspace(group)
                    migrationTargets = targets
                    selectedMigrationTarget = targets.first()
                    migrationErrorMessage = null
                }
            }.onFailure { error -> errorMessage = error.message ?: "读取可迁移工作区失败。" }
            isBusy = false
        }
    }

    /**
     * 顺序刷新全部已登记项目并更新列表摘要。
     *
     * 该入口由“已登记项目”标题栏触发；扫描与数据库操作固定运行在 IO 调度器，单项目失败会汇总
     * 到错误提示且不阻断其他项目。方法不重新发现新项目，也不修改真实项目文件。
     */
    fun refreshAllProjects() {
        coroutineScope.launch {
            isBusy = true
            errorMessage = null
            val result = withContext(Dispatchers.IO) { workspaceService.refreshAll() }
            reloadProjects()
            // refreshAll 已完成全部可成功项目的事务写入，此时发布失效通知可确保消费者读取到新缓存。
            onScanCacheChanged()
            statusMessage = "已刷新 ${result.refreshedCount} 个项目。"
            if (result.issues.isNotEmpty()) {
                errorMessage = result.issues.joinToString("；") { "${it.projectName}: ${it.message}" }
            }
            isBusy = false
        }
    }

    LaunchedEffect(isActive, projectScanCacheRevision) {
        if (!isActive) {
            // 页面由 RetainedContentHost 以 0×0 保留；关闭覆盖层避免不可见页面继续计算抽屉尺寸。
            configurationDrawerTarget = null
            // 用户级补齐任务已经进入 IO 后允许继续完成，但确认框不能越过页面生命周期覆盖其它页面。
            pendingUserSyncGroup = null
            return@LaunchedEffect
        }
        // 外部同步可能在页面隐藏期间替换扫描缓存；关闭旧详情后再读取项目摘要和当前项目缓存。
        configurationDrawerTarget = null
        selectedScanIssue = null
        runCatching {
            reloadProjects()
            reloadRecentDirectories()
            // 用户目录快照不持久化；页面每次重新激活都重读已知位置，保证外部编辑能够及时反映。
            userEnvironmentResult = withContext(Dispatchers.IO) { userEnvironmentService.scan() }
        }
            .onFailure { errorMessage = it.message ?: "加载项目数据库失败。" }
    }

    LaunchedEffect(selectedProjectId) {
        selectedProjectId?.let(aiRecognitionSessionManager::loadLatest)
    }

    val selectedProject = projects.firstOrNull { it.id == selectedProjectId }
    val effectiveRelations = remember(userEnvironmentResult, scanResult) {
        effectiveComparisonService.compare(userEnvironmentResult, scanResult)
    }
    val effectiveGroups = remember(effectiveRelations) {
        EffectiveConfigurationGroupingService.group(effectiveRelations)
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                Text("项目", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "登记、归集并查看项目现场",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            ProjectPageHeader(
                pathText = pathText,
                onPathChanged = { pathText = it },
                isBusy = isBusy,
                onChooseDirectory = ::chooseRegistrationDirectory,
                onRegisterManually = {
                    registrationPathFromInput()?.let { path ->
                        // 点击只创建前置确认请求；确认前不查询已有工作区，也不扫描或写入登记数据。
                        pendingManualRegistrationPath = path
                    }
                },
                onDiscoverWorkspace = {
                    registrationPathFromInput()?.let { path ->
                        prepareRegistration(RegistrationMode.DISCOVER_WORKSPACE, path)
                    }
                },
            )
            statusMessage?.let { Text(it, color = Color(0xFF166534), fontSize = 12.sp) }
            errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }

            // 已登记项目和项目详情分别使用有边框的独立面板。面板间留出真实空隙，避免原先仅靠
            // 竖线分隔时三个操作区域在视觉上连成一整块，也与制品库的分区层级保持一致。
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProjectListPanel(
                    projects = projects,
                    selectedProjectId = selectedProjectId,
                    userEnvironment = userEnvironmentResult,
                    userEnvironmentSelected = userEnvironmentSelected,
                    selectedUserTool = selectedUserTool,
                    onUserEnvironmentSelected = ::selectUserEnvironment,
                    onProjectSelected = ::selectProject,
                    onOpenFolder = ::openProjectFolder,
                    onMigrateWorkspace = ::requestProjectMigration,
                    onMigrateWholeWorkspace = ::requestWholeWorkspaceMigration,
                    isBusy = isBusy,
                    onRefreshAll = ::refreshAllProjects,
                    onRemoveAll = { showRemoveAllConfirmation = true },
                    modifier = Modifier.width(310.dp).fillMaxHeight(),
                )

                if (userEnvironmentSelected) {
                    UserEnvironmentPanel(
                        result = userEnvironmentResult,
                        selectedTool = selectedUserTool,
                        onSelectedToolChanged = ::selectUserEnvironment,
                        isBusy = isUserEnvironmentRefreshing,
                        onRefresh = ::refreshUserEnvironment,
                        onOpenPath = ::openUserConfigurationFolder,
                        onArtifactSelected = { artifact ->
                            selectedScanIssue = null
                            configurationDrawerTarget = ProjectConfigurationDrawerTarget.UserArtifact(artifact)
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                } else if (selectedProject == null) {
                    EmptyProjectPanel(modifier = Modifier.weight(1f).fillMaxHeight())
                } else {
                    // 权重只作用在外层 Box，详情内部始终接收明确的剩余宽度，避免表格固有宽度撑出窗口。
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        ProjectDetailPanel(
                            project = selectedProject,
                            scanResult = scanResult,
                            effectiveGroups = effectiveGroups,
                            configurationView = projectConfigurationView,
                            onConfigurationViewChanged = { view ->
                                // 一级作用域变化后，旧对象可能已不属于当前列表，关闭抽屉可避免详情上下文错位。
                                configurationDrawerTarget = null
                                projectConfigurationView = view
                            },
                            recognitionSession = recognitionSessions[selectedProject.id],
                            scanContentFilter = scanContentFilter,
                            onScanContentFilterChanged = { filter ->
                                // 分类筛选和详情共用当前列表语义，切换分类时要求用户从新列表重新选择对象。
                                configurationDrawerTarget = null
                                scanContentFilter = filter
                            },
                            onGroupSelected = { group ->
                                selectedScanIssue = null
                                configurationDrawerTarget =
                                    ProjectConfigurationDrawerTarget.EffectiveGroup(group)
                            },
                            onIssueSelected = { issue ->
                                configurationDrawerTarget = null
                                selectedScanIssue = issue
                            },
                            tagText = tagText,
                            onTagTextChanged = { tagText = it },
                            isBusy = isBusy,
                            onAiRecognition = { aiRecognitionProject = selectedProject },
                            onOpenFolder = { openProjectFolder(selectedProject) },
                            onSaveTags = {
                                coroutineScope.launch {
                                    isBusy = true
                                    val tags = tagText.split(',', '，').map(String::trim).filter(String::isNotEmpty).toSet()
                                    runCatching {
                                        withContext(Dispatchers.IO) { workspaceService.updateTags(selectedProject.id, tags) }
                                    }.onSuccess {
                                        reloadProjects(selectedProject.id)
                                        statusMessage = "已保存 ${selectedProject.name} 的标签。"
                                    }.onFailure { error -> errorMessage = error.message ?: "保存标签失败。" }
                                    isBusy = false
                                }
                            },
                            onRefresh = {
                                coroutineScope.launch {
                                    isBusy = true
                                    errorMessage = null
                                    // 刷新前关闭旧快照详情，避免把刷新前 Hash 误认为实时结果。
                                    configurationDrawerTarget = null
                                    selectedScanIssue = null
                                    runCatching {
                                        withContext(Dispatchers.IO) { workspaceService.refreshProject(selectedProject.id) }
                                    }.onSuccess {
                                        reloadProjects(selectedProject.id)
                                        // 单项目扫描缓存已替换，制品库中的同名项目副本及 Hash 也必须同步失效。
                                        onScanCacheChanged()
                                        statusMessage = "已刷新 ${selectedProject.name}。"
                                    }.onFailure { error -> errorMessage = error.message ?: "刷新项目失败。" }
                                    isBusy = false
                                }
                            },
                            onRemove = {
                                coroutineScope.launch {
                                    isBusy = true
                                    if (aiRecognitionProject?.id == selectedProject.id) aiRecognitionProject = null
                                    withContext(Dispatchers.IO) { workspaceService.removeProject(selectedProject.id) }
                                    reloadProjects()
                                    // 移除登记会级联删除该项目的扫描缓存，通知制品库移除对应项目副本。
                                    onScanCacheChanged()
                                    statusMessage = "已移除 ${selectedProject.name} 的登记，真实目录未被修改。"
                                    isBusy = false
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        val drawerTarget = configurationDrawerTarget
        if (shouldComposeProjectConfigurationDrawer(isActive, maxWidth, maxHeight, drawerTarget != null)) {
            val target = drawerTarget ?: error("项目配置抽屉组合条件与选择状态不一致。")
            val density = LocalDensity.current
            val resolvedWidth = resolveProjectConfigurationDrawerWidth(configurationDrawerWidth, maxWidth)
            val resolvedHeight = configurationDrawerHeight
                ?.coerceAtMost(maxHeight)
                ?: defaultProjectConfigurationDrawerHeight(maxHeight)
            // 与操作日志一致，透明遮罩拦截抽屉外点击；关闭动作不会透传到底层项目树或筛选控件。
            Box(
                modifier = Modifier.fillMaxSize().pointerInput(target.stableKey()) {
                    detectTapGestures(onTap = { configurationDrawerTarget = null })
                },
            )
            ProjectConfigurationDetailDrawer(
                target = target,
                project = selectedProject,
                onDismiss = { configurationDrawerTarget = null },
                onOpenUserSource = { source -> openUserConfigurationFolder(source.path) },
                onOpenProjectSource = { source ->
                    selectedProject?.let { project -> openScannedPathFolder(project, source.path) }
                },
                onSyncUserArtifact = { group ->
                    userConfigurationSyncError = null
                    pendingUserSyncGroup = group
                },
                onSyncProjectSource = { source ->
                    // 导航前关闭抽屉，返回项目页时不会残留旧制品详情覆盖当前项目列表。
                    configurationDrawerTarget = null
                    // 抽屉正常情况下始终绑定选中项目；若项目在并发刷新中消失，则取消本次旧导航。
                    selectedProject?.let { project -> onArtifactLibraryRequested(project, source) }
                },
                onHorizontalDrag = { deltaPixels ->
                    val deltaDp = with(density) { deltaPixels.toDp().value }
                    configurationDrawerWidth = resizeProjectConfigurationDrawerWidth(
                        current = resolvedWidth,
                        horizontalDeltaDp = deltaDp,
                        availableWidth = maxWidth,
                    )
                },
                onVerticalDrag = { deltaPixels ->
                    val deltaDp = with(density) { deltaPixels.toDp().value }
                    configurationDrawerHeight = resizeProjectConfigurationDrawerHeight(
                        current = resolvedHeight,
                        verticalDeltaDp = deltaDp,
                        availableHeight = maxHeight,
                    )
                },
                onDiagonalDrag = { deltaX, deltaY ->
                    val deltaXDp = with(density) { deltaX.toDp().value }
                    val deltaYDp = with(density) { deltaY.toDp().value }
                    val resized = resizeProjectConfigurationDrawerFromTopLeft(
                        currentWidth = resolvedWidth,
                        currentHeight = resolvedHeight,
                        horizontalDeltaDp = deltaXDp,
                        verticalDeltaDp = deltaYDp,
                        availableWidth = maxWidth,
                        availableHeight = maxHeight,
                    )
                    configurationDrawerWidth = resized.first
                    configurationDrawerHeight = resized.second
                },
                modifier = Modifier.align(Alignment.BottomEnd).width(resolvedWidth).height(resolvedHeight),
            )
        }

        pendingUserSyncGroup?.let { group ->
            UserConfigurationSyncDialog(
                group = group,
                service = userConfigurationSyncService,
                isBusy = isUserConfigurationSyncing,
                errorMessage = userConfigurationSyncError,
                onDismiss = {
                    if (!isUserConfigurationSyncing) {
                        pendingUserSyncGroup = null
                        userConfigurationSyncError = null
                    }
                },
                onConfirm = { source, targetTool ->
                    coroutineScope.launch {
                        isUserConfigurationSyncing = true
                        userConfigurationSyncError = null
                        runCatching {
                            withContext(Dispatchers.IO) {
                                userConfigurationSyncService.synchronize(source, targetTool)
                            }
                        }.onSuccess { syncResult ->
                            val refreshed = withContext(Dispatchers.IO) { userEnvironmentService.scan() }
                            userEnvironmentResult = refreshed
                            pendingUserSyncGroup = null
                            configurationDrawerTarget = null
                            statusMessage = when (syncResult.action) {
                                UserConfigurationSyncAction.CREATED ->
                                    "已将 ${group.name} 补齐到 ${syncResult.targetTool.displayName} 用户级：${syncResult.targetPath}"
                                UserConfigurationSyncAction.ALREADY_CURRENT ->
                                    "${syncResult.targetTool.displayName} 用户级已存在相同内容：${syncResult.targetPath}"
                            }
                        }.onFailure { error ->
                            userConfigurationSyncError = error.message ?: "用户级补齐失败，请刷新后重试。"
                        }
                        isUserConfigurationSyncing = false
                    }
                },
            )
        }
    }

    if (showRemoveAllConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showRemoveAllConfirmation = false },
            title = { Text("确认移除全部项目？") },
            text = {
                Text(
                    "将移除 ${projects.size} 个项目登记及其扫描缓存、订阅和同步基线。" +
                        "真实项目目录、中央制品和最近目录历史不会被删除。",
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        showRemoveAllConfirmation = false
                        coroutineScope.launch {
                            isBusy = true
                            errorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) { workspaceService.removeAllProjects() }
                            }.onSuccess { removedCount ->
                                reloadProjects(preferredProjectId = null)
                                // 批量移除会清空相应扫描缓存，常驻制品库必须立即丢弃这些项目副本。
                                onScanCacheChanged()
                                statusMessage = "已移除 $removedCount 个项目登记，真实目录未被修改。"
                            }.onFailure { error ->
                                errorMessage = error.message ?: "移除全部项目失败。"
                            }
                            isBusy = false
                        }
                    },
                ) {
                    Text("移除全部", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveAllConfirmation = false }, enabled = !isBusy) {
                    Text("取消")
                }
            },
        )
    }

    selectedScanIssue?.let { issue ->
        ScanIssueDetailDialog(
            project = selectedProject,
            issue = issue,
            isBusy = isBusy,
            onDismiss = { selectedScanIssue = null },
            onOpenFolder = {
                selectedProject?.let { project -> openScannedPathFolder(project, issue.path) }
            },
            onRefreshProject = {
                val project = selectedProject ?: return@ScanIssueDetailDialog
                selectedScanIssue = null
                configurationDrawerTarget = null
                coroutineScope.launch {
                    isBusy = true
                    errorMessage = null
                    runCatching {
                        withContext(Dispatchers.IO) { workspaceService.refreshProject(project.id) }
                    }.onSuccess {
                        reloadProjects(project.id)
                        // 问题弹窗触发的刷新与详情页刷新语义一致，也需要发布同一缓存失效事件。
                        onScanCacheChanged()
                        statusMessage = "已刷新 ${project.name}。"
                    }.onFailure { error -> errorMessage = error.message ?: "刷新项目失败。" }
                    isBusy = false
                }
            },
        )
    }

    /*
     * “迁移工作区”弹窗的完整用户操作流：
     * 1. 用户在项目树上右键单个项目或某个工作区节点，触发 requestProjectMigration /
     *    requestWholeWorkspaceMigration，两者都会先调用 workspaceService 查询“合法迁移目标”
     *    （即能够同时包含迁移范围内全部项目的其它已有工作区），查询成功且非空才会打开本弹窗；
     * 2. 弹窗中用户从下拉框选择目标工作区（selectedMigrationTarget），点击“确认迁移”；
     * 3. 确认后调用 workspaceService.migrateProjectWorkspace 或 migrateWorkspace，
     *    该操作只更新数据库中的 workspace_path 归属字段，不会移动、复制或修改任何真实文件；
     * 4. 迁移成功后重新加载项目列表和目录历史，并关闭弹窗；失败则在弹窗内展示错误，不关闭弹窗，
     *    方便用户重新选择目标后再次尝试。
     */
    migrationSubject?.let { subject ->
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    migrationSubject = null
                    migrationTargets = emptyList()
                    selectedMigrationTarget = null
                    migrationErrorMessage = null
                }
            },
            title = {
                Text(
                    when (subject) {
                        is WorkspaceMigrationSubject.Project -> "迁移项目工作区"
                        is WorkspaceMigrationSubject.Workspace -> "迁移整个工作区"
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        when (subject) {
                            is WorkspaceMigrationSubject.Project -> "项目：${subject.project.rootPath}"
                            is WorkspaceMigrationSubject.Workspace ->
                                "来源：${subject.group.workspacePath}（${subject.group.projects.size} 个项目）"
                        },
                    )
                    Text(
                        "只修改树形归属，不移动真实文件。下拉框仅列出能够包含迁移范围内全部项目的已有工作区。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    ExistingWorkspaceDropdown(
                        selectedWorkspace = selectedMigrationTarget,
                        workspaces = migrationTargets,
                        onWorkspaceSelected = { selectedMigrationTarget = it },
                        label = { Text("目标工作区") },
                        enabled = !isBusy,
                    )
                    migrationErrorMessage?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        val targetPath = selectedMigrationTarget ?: run {
                            migrationErrorMessage = "请先选择目标工作区。"
                            return@TextButton
                        }
                        coroutineScope.launch {
                            isBusy = true
                            migrationErrorMessage = null
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    when (subject) {
                                        is WorkspaceMigrationSubject.Project -> {
                                            workspaceService.migrateProjectWorkspace(subject.project.id, targetPath)
                                            1
                                        }
                                        is WorkspaceMigrationSubject.Workspace ->
                                            workspaceService.migrateWorkspace(subject.group.workspacePath, targetPath)
                                    }
                                }
                            }.onSuccess { migratedCount ->
                                val preferredProjectId = when (subject) {
                                    is WorkspaceMigrationSubject.Project -> subject.project.id
                                    is WorkspaceMigrationSubject.Workspace -> selectedProjectId
                                }
                                reloadProjects(preferredProjectId)
                                reloadRecentDirectories()
                                statusMessage = "已将 $migratedCount 个项目归入已有工作区：$targetPath"
                                migrationSubject = null
                                migrationTargets = emptyList()
                                selectedMigrationTarget = null
                            }.onFailure { error ->
                                migrationErrorMessage = error.message ?: "迁移工作区失败。"
                            }
                            isBusy = false
                        }
                    },
                ) {
                    Text("确认迁移")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        migrationSubject = null
                        migrationTargets = emptyList()
                        selectedMigrationTarget = null
                        migrationErrorMessage = null
                    },
                ) {
                    Text("取消")
                }
            },
        )
    }

    /*
     * 手动登记的独立前置二次确认。用户确认后才进入原有 prepareRegistration 流程，因此后续
     * “检测已有工作区、选择归集方式、提交登记”的判断与行为保持不变；取消不会产生任何 IO。
     */
    pendingManualRegistrationPath?.let { projectPath ->
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) pendingManualRegistrationPath = null
            },
            title = { Text("确认手动登记") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("是否将以下输入目录增加为项目登记？")
                    Text("当前目录：${projectPath.toAbsolutePath().normalize()}")
                    Text(
                        "确认后将继续检查工作区归属并执行只读扫描，不会修改该目录中的项目文件。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        pendingManualRegistrationPath = null
                        prepareRegistration(RegistrationMode.REGISTER_MANUALLY, projectPath)
                    },
                ) {
                    Text("确认登记")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { pendingManualRegistrationPath = null },
                ) {
                    Text("取消")
                }
            },
        )
    }

    /*
     * “检测到已有工作区”弹窗的完整用户操作流（工作区归集）：
     * 1. “发现并扫描”直接触发 prepareRegistration；“手动登记”则在独立前置确认通过后触发；
     * 2. prepareRegistration 先调用 workspaceService.findContainingWorkspaces 查询是否存在
     *    严格包含该路径的已有工作区。若不存在，直接以该路径本身作为工作区提交注册（跳过弹窗）；
     *    若存在，则暂停操作并打开本弹窗，把候选工作区列表交给用户明确选择；
     * 3. 用户可以选择“归集到已有工作区”（沿用某个祖先工作区作为分组依据）或“新开工作区”
     *    （坚持以当前输入路径作为独立的工作区分组）；
     * 4. 无论哪种选择，最终都会调用 submitRegistration，按 DISCOVER_WORKSPACE 或
     *    REGISTER_MANUALLY 两种模式分别调用 workspaceService.registerWorkspace 或
     *    registerDirectoryAsProject——真正执行文件系统扫描和数据库登记的逻辑始终封装在
     *    应用服务内部，本文件只负责收集用户选择并转发参数。
     */
    pendingRegistration?.let { pending ->
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    pendingRegistration = null
                    selectedRegistrationWorkspace = null
                }
            },
            title = { Text("检测到已有工作区") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("当前目录：${pending.sourcePath.toAbsolutePath().normalize()}")
                    Text(
                        "该目录位于已有工作区中。请选择归集到已有工作区，或仍以当前目录新开工作区。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    ExistingWorkspaceDropdown(
                        selectedWorkspace = selectedRegistrationWorkspace,
                        workspaces = pending.containingWorkspaces,
                        onWorkspaceSelected = { selectedRegistrationWorkspace = it },
                        label = { Text("已有工作区") },
                        enabled = !isBusy,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy && selectedRegistrationWorkspace != null,
                    onClick = {
                        val target = selectedRegistrationWorkspace ?: return@TextButton
                        pendingRegistration = null
                        selectedRegistrationWorkspace = null
                        submitRegistration(pending.mode, pending.sourcePath, target)
                    },
                ) {
                    Text("归集到已有工作区")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !isBusy,
                        onClick = {
                            pendingRegistration = null
                            selectedRegistrationWorkspace = null
                        },
                    ) {
                        Text("取消")
                    }
                    TextButton(
                        enabled = !isBusy,
                        onClick = {
                            pendingRegistration = null
                            selectedRegistrationWorkspace = null
                            submitRegistration(pending.mode, pending.sourcePath, pending.sourcePath)
                        },
                    ) {
                        Text("新开工作区")
                    }
                }
            },
        )
    }

    aiRecognitionProject?.let { project ->
        ProjectAiRecognitionDialog(
            project = project,
            manager = aiRecognitionSessionManager,
            onConfirmed = {
                coroutineScope.launch {
                    // 确认服务已经写入扫描缓存；立即重读当前项目并广播失效版本，让项目页和常驻
                    // 制品库同时显示新归集结果，无需用户再点一次“进入制品库”。
                    scanResult = withContext(Dispatchers.IO) { workspaceService.getCachedScanResult(project.id) }
                    onScanCacheChanged()
                    statusMessage = "人工确认的 Skill/MCP/Rule 已自动进入项目归集与发现。"
                }
            },
            onDismiss = { aiRecognitionProject = null },
        )
    }
}

/**
 * 只读展示已有工作区的下拉选择框。
 *
 * @param selectedWorkspace 当前选项；候选为空时允许为 `null` 并显示空文本。
 * @param workspaces 服务层已经完成路径包含约束的已有工作区，不允许用户自由输入绕过校验。
 * @param onWorkspaceSelected 用户选择回调，不执行数据库或文件 IO。
 * @param label Material 输入框标签。
 * @param enabled 为 `false` 时禁止展开和选择，通常表示后台任务正在提交。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExistingWorkspaceDropdown(
    selectedWorkspace: Path?,
    workspaces: List<Path>,
    onWorkspaceSelected: (Path) -> Unit,
    label: @Composable () -> Unit,
    enabled: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { shouldExpand -> expanded = shouldExpand && enabled && workspaces.isNotEmpty() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedWorkspace?.toString().orEmpty(),
            onValueChange = {},
            readOnly = true,
            label = label,
            singleLine = true,
            enabled = enabled,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            workspaces.forEach { workspace ->
                DropdownMenuItem(
                    text = {
                        Text(workspace.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    onClick = {
                        onWorkspaceSelected(workspace)
                        expanded = false
                    },
                )
            }
        }
    }
}

/**
 * 渲染紧凑的项目登记操作栏，承载目录输入和两个主要登记命令。
 *
 * 目录选择只回填输入框，不自动触发业务；手动登记和发现扫描分别由独立回调处理同一输入路径。
 * 操作栏采用单行布局，不再长期占用标题和说明两行高度；字段标签已经完整表达用途。组件自身不
 * 访问文件系统或数据库；[isBusy] 为 `true` 时禁用重复提交，并在主按钮中展示处理状态。
 *
 * @param pathText 当前目录输入文本，可由用户输入或系统目录选择器回填。
 * @param onPathChanged 用户修改目录输入时的纯状态回调。
 * @param isBusy 页面是否正在登记、扫描或迁移。
 * @param onChooseDirectory 打开系统目录选择器并回填输入的回调。
 * @param onRegisterManually 用户点击“手动登记”后的回调。
 * @param onDiscoverWorkspace 用户点击“发现并扫描”后的回调。
 */
@Composable
private fun ProjectPageHeader(
    pathText: String,
    onPathChanged: (String) -> Unit,
    isBusy: Boolean,
    onChooseDirectory: () -> Unit,
    onRegisterManually: () -> Unit,
    onDiscoverWorkspace: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = pathText,
                onValueChange = onPathChanged,
                label = { Text("工作区或项目目录") },
                singleLine = true,
                enabled = !isBusy,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = onChooseDirectory, enabled = !isBusy) { Text("选择目录") }
            OutlinedButton(onClick = onRegisterManually, enabled = !isBusy) { Text("手动登记") }
            Button(onClick = onDiscoverWorkspace, enabled = !isBusy) {
                BusyButtonContent(isBusy, "发现并扫描")
            }
        }
    }
}

@Composable
private fun BusyButtonContent(isBusy: Boolean, text: String) {
    if (isBusy) {
        CircularProgressIndicator(
            modifier = Modifier.size(ScanIndicatorSize),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onPrimary,
        )
        Spacer(Modifier.width(8.dp))
    }
    Text(if (isBusy) "处理中" else text)
}

/**
 * 以“来源工作区 → 项目”两级树展示全部登记，并提供节点级管理入口。
 *
 * @param projects 当前数据库项目快照，允许为空。
 * @param selectedProjectId 详情面板当前项目 ID，允许为 `null`。
 * @param userEnvironment 当前用户级只读扫描快照，加载中时为 `null`。
 * @param userEnvironmentSelected 是否选中固定用户环境根节点或其工具子节点。
 * @param selectedUserTool 用户环境当前聚焦工具；`null` 表示全部。
 * @param onUserEnvironmentSelected 点击用户环境根或工具子节点后的纯状态回调。
 * @param onProjectSelected 点击项目叶子的纯状态回调。
 * @param onOpenFolder 项目右键打开真实目录回调。
 * @param onMigrateWorkspace 单项目迁移回调，由父组件读取合法已有工作区。
 * @param onMigrateWholeWorkspace 一级工作区节点整体迁移回调。
 * @param isBusy 后台任务状态，用于禁用批量移除。
 * @param onRefreshAll 重新扫描全部已登记项目的回调，不执行工作区候选发现。
 * @param onRemoveAll 移除全部登记确认入口。
 * @param modifier 调用方提供的布局约束。
 */
@Composable
private fun ProjectListPanel(
    projects: List<RegisteredProject>,
    selectedProjectId: String?,
    userEnvironment: UserEnvironmentScanResult?,
    userEnvironmentSelected: Boolean,
    selectedUserTool: ToolType?,
    onUserEnvironmentSelected: (ToolType?) -> Unit,
    onProjectSelected: (RegisteredProject) -> Unit,
    onOpenFolder: (RegisteredProject) -> Unit,
    onMigrateWorkspace: (RegisteredProject) -> Unit,
    onMigrateWholeWorkspace: (ProjectTreeGroup) -> Unit,
    isBusy: Boolean,
    onRefreshAll: () -> Unit,
    onRemoveAll: () -> Unit,
    modifier: Modifier,
) {
    val groups = remember(projects) { groupProjectsByWorkspace(projects) }
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }
    // 用户环境是固定根节点，但展开状态与工作区一样由当前页面运行期记忆，折叠不会清空右侧选择。
    var userEnvironmentExpanded by remember { mutableStateOf(true) }
    var batchActionsExpanded by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    val visibleGroups = remember(groups, searchText) { filterProjectTree(groups, searchText) }
    // 左树计数与右侧主列表复用同一逻辑分组，避免同名 Skill/MCP 在树上仍按物理副本重复计数。
    val userArtifactGroups = remember(userEnvironment?.artifacts) {
        UserConfigurationGroupingService.group(userEnvironment?.artifacts.orEmpty())
    }

    LaunchedEffect(groups.map { it.workspaceKey }) {
        val currentKeys = groups.mapTo(mutableSetOf(), ProjectTreeGroup::workspaceKey)
        expandedGroups.keys.retainAll(currentKeys)
        groups.forEach { group -> expandedGroups.putIfAbsent(group.workspaceKey, true) }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("环境与项目", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                // “批量操作”下拉菜单：全部刷新会依次重新扫描每个已登记项目（不发现新项目、
                // 不修改真实文件）；移除全部只删除数据库中的登记记录及关联缓存/订阅，
                // 由 showRemoveAllConfirmation 弹窗二次确认后才真正调用服务方法。
                Box {
                    TextButton(
                        onClick = { batchActionsExpanded = true },
                        enabled = projects.isNotEmpty() && !isBusy,
                    ) {
                        Text("...")
                    }
                    DropdownMenu(
                        expanded = batchActionsExpanded,
                        onDismissRequest = { batchActionsExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("全部刷新") },
                            onClick = {
                                batchActionsExpanded = false
                                onRefreshAll()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("移除全部", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                batchActionsExpanded = false
                                onRemoveAll()
                            },
                        )
                    }
                }
            }
            CompactProjectSearchField(
                value = searchText,
                onValueChange = { searchText = it },
                placeholder = "查询工作区 / 项目 / 路径",
                modifier = Modifier.fillMaxWidth().padding(end = 10.dp, bottom = 6.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxSize().padding(end = 10.dp)) {
                item(key = "current-user-environment") {
                    UserEnvironmentTreeRoot(
                        result = userEnvironment,
                        artifactCount = userArtifactGroups.size,
                        selected = userEnvironmentSelected && selectedUserTool == null,
                        expanded = userEnvironmentExpanded,
                        onClick = {
                            // 与普通工作区根节点保持一致：整行都是折叠触发区，不再要求精确点击小箭头。
                            // 用户环境同时承担“进入全部用户配置视图”的职责，因此同一次点击也更新右侧选择。
                            userEnvironmentExpanded = toggleProjectTreeNodeExpanded(userEnvironmentExpanded)
                            onUserEnvironmentSelected(null)
                        },
                    )
                }
                if (userEnvironmentExpanded) {
                    items(ToolType.entries, key = { tool -> "current-user-environment:${tool.name}" }) { tool ->
                        UserEnvironmentToolItem(
                            tool = tool,
                            artifactCount = userArtifactGroups.count { group -> tool in group.tools },
                            selected = userEnvironmentSelected && selectedUserTool == tool,
                            onClick = { onUserEnvironmentSelected(tool) },
                        )
                    }
                }
                item(key = "environment-project-divider") {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = CardBorder,
                    )
                }
                if (visibleGroups.isEmpty()) {
                    item(key = "empty-search") {
                        Text(
                            if (searchText.isBlank()) "尚未登记项目" else "没有匹配的工作区或项目",
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                visibleGroups.forEach { group ->
                    item(key = "workspace:${group.workspaceKey}") {
                        AppContextMenuArea(
                            key = "workspace:${group.workspaceKey}",
                            items = {
                                listOf(
                                    AppContextMenuItem(
                                        id = "migrate-workspace",
                                        label = "迁移整个工作区",
                                        onClick = { onMigrateWholeWorkspace(group) },
                                    ),
                                )
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedGroups[group.workspaceKey] =
                                            toggleProjectTreeNodeExpanded(
                                                expandedGroups[group.workspaceKey] ?: true,
                                            )
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Text(
                                    if (expandedGroups[group.workspaceKey] != false) "▼" else "▶",
                                    fontSize = 11.sp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        workspaceDisplayName(group.workspacePath),
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        group.workspacePath.toString(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text("${group.projects.size}", fontSize = 11.sp, color = Color(0xFF64748B))
                            }
                        }
                    }

                    if (expandedGroups[group.workspaceKey] != false) {
                        items(group.projects, key = RegisteredProject::id) { project ->
                            ProjectTreeItem(
                                project = project,
                                selected = project.id == selectedProjectId,
                                onProjectSelected = onProjectSelected,
                                onOpenFolder = onOpenFolder,
                                onMigrateWorkspace = onMigrateWorkspace,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 左树固定的“当前用户环境”根节点。
 *
 * 该节点不是项目登记，不参与项目数量、迁移、移除或批量刷新。整行点击语义与普通工作区根节点
 * 保持一致，都会切换展开状态；用户环境还会同时切换右侧到用户级只读视图。用户配置总数与
 * 读取问题数来自独立内存快照，扫描尚未完成时显示“读取中”。
 *
 * @param result 用户环境扫描结果，加载中为 `null`。
 * @param artifactCount 经过 Skill/MCP 逻辑聚合后的用户级配置数量。
 * @param selected 是否选中全部工具用户环境。
 * @param expanded 是否展示 Codex、Cursor、Claude 三个工具子节点。
 * @param onClick 整行点击回调，由父组件同时处理展开状态和右侧用户环境选择，无 IO 副作用。
 */
@Composable
private fun UserEnvironmentTreeRoot(
    result: UserEnvironmentScanResult?,
    artifactCount: Int,
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (selected) SelectedProjectBackground else Color.Transparent,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            if (expanded) "▼" else "▶",
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
            fontSize = 11.sp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "当前用户环境",
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            Text(
                result?.userHome?.toString() ?: "正在读取用户级配置…",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val issueCount = result?.issues?.size ?: 0
        Text(
            when {
                result == null -> "…"
                issueCount > 0 -> "$artifactCount / !$issueCount"
                else -> artifactCount.toString()
            },
            color = if (issueCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
    }
}

/**
 * 返回任意项目树根节点的下一展开状态。
 *
 * 当前用户环境与普通工作区必须复用该状态转换和整行点击语义，避免两类一级节点出现不同的
 * 折叠手感。该函数只计算状态，不改变选择、不触发扫描，也没有文件或数据库副作用。
 *
 * @param current 点击前是否展开。
 * @return 点击后的展开状态。
 */
internal fun toggleProjectTreeNodeExpanded(current: Boolean): Boolean = !current

/**
 * 用户环境根下的单工具子节点。
 *
 * @param tool Codex、Cursor 或 Claude。
 * @param artifactCount 当前工具可读取的去重物理配置数；共享 `.agents/skills` 会同时计入对应工具，
 * 但在右侧用户制品表仍只显示一个物理路径。
 * @param selected 是否为当前用户环境工具筛选。
 * @param onClick 切换筛选的无 IO 回调。
 */
@Composable
private fun UserEnvironmentToolItem(
    tool: ToolType,
    artifactCount: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (selected) SelectedProjectBackground else Color.Transparent,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(start = 28.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape),
        )
        Text(
            tool.displayName,
            modifier = Modifier.weight(1f),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 12.sp,
        )
        Text(
            artifactCount.toString(),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 展示项目树专用的紧凑查询框。
 *
 * Material [OutlinedTextField] 会按标准输入框高度计算文本基线，直接把外层高度压缩到 48dp 会在
 * Windows 高 DPI 下裁切占位文字。这里使用 [BasicTextField] 明确控制 42dp 容器，并在装饰层中
 * 垂直居中文本，从而在比标准输入框小一档的同时保持提示文字和用户输入完整可见。
 *
 * @param value 当前查询文本，不可为 `null`。
 * @param onValueChange 用户输入变化后的纯状态回调；组件不执行数据库查询。
 * @param placeholder 空查询时显示的单行提示文字。
 * @param modifier 调用方提供的宽度与外边距约束。
 */
@Composable
private fun CompactProjectSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(8.dp),
        color = Color.White,
        border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxSize(),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 11.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

/**
 * 渲染工作区树下的单个项目叶子节点，并保留项目右键打开目录能力。
 *
 * @param project 非空的已登记项目快照。
 * @param selected 是否为详情面板当前项目，仅影响背景和字重。
 * @param onProjectSelected 左键或右键选择回调；右键必须先选中项目，再展示与该项目绑定的菜单。
 * @param onOpenFolder 右键“打开本地文件夹”回调，由父组件负责后台打开目录和错误反馈。
 * @param onMigrateWorkspace 右键“迁移工作区”回调，只打开元数据迁移弹窗，不移动项目文件。
 */
@Composable
private fun ProjectTreeItem(
    project: RegisteredProject,
    selected: Boolean,
    onProjectSelected: (RegisteredProject) -> Unit,
    onOpenFolder: (RegisteredProject) -> Unit,
    onMigrateWorkspace: (RegisteredProject) -> Unit,
) {
    AppContextMenuArea(
        key = project.id,
        items = {
            listOf(
                AppContextMenuItem("open-folder", "打开本地文件夹", onClick = { onOpenFolder(project) }),
                AppContextMenuItem("migrate", "迁移工作区", onClick = { onMigrateWorkspace(project) }),
            )
        },
        onOpen = {
            selectProjectBeforeOpeningContextMenu(
                project = project,
                onProjectSelected = onProjectSelected,
                openMenu = {},
            )
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    color = if (selected) SelectedProjectBackground else Color.Transparent,
                    shape = RoundedCornerShape(6.dp),
                )
                .clickable { onProjectSelected(project) }
                .padding(start = 28.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    project.name,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    project.rootPath.toString(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 行末只保留制品/问题计数；名称和完整路径固定分两行展示，便于搜索后确认目标位置。
            Text(
                if (project.issueCount > 0) "${project.artifactCount} / !${project.issueCount}" else project.artifactCount.toString(),
                fontSize = 11.sp,
                color = if (project.issueCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 保证项目右键菜单打开前先完成项目选择。
 *
 * 该顺序是项目树的交互约束：菜单动作、蓝色高亮和右侧详情必须始终指向同一个项目。选择回调会
 * 同步更新项目 ID 与标签文本，并异步加载扫描缓存；菜单无需等待缓存 IO 完成即可打开。若选择回调
 * 抛出异常，则不会打开菜单，避免展示一个与当前选中状态不一致的操作入口。
 *
 * @param project 用户本次右键点击的已登记项目快照，不能为空。
 * @param onProjectSelected 同步更新当前项目选择的回调；允许在内部异步刷新详情。
 * @param openMenu 在指针位置打开上下文菜单的回调，只能在选择成功后执行一次。
 */
internal fun selectProjectBeforeOpeningContextMenu(
    project: RegisteredProject,
    onProjectSelected: (RegisteredProject) -> Unit,
    openMenu: () -> Unit,
) {
    onProjectSelected(project)
    openMenu()
}

/**
 * 项目树的一级工作区节点。
 *
 * @property workspaceKey 规范化绝对路径字符串，用作展开状态和 LazyColumn 的稳定键。
 * @property workspacePath 工作区展示路径。
 * @property projects 属于该工作区的项目叶子，按名称和根路径稳定排序。
 */
internal data class ProjectTreeGroup(
    val workspaceKey: String,
    val workspacePath: Path,
    val projects: List<RegisteredProject>,
)

/**
 * 按登记时保存的来源工作区构建两级项目树。
 *
 * @param projects 全部已登记项目；输入为空时返回空列表。
 * @return 工作区按路径排序、项目按名称排序的不可变分组。路径先规范化，避免等价路径形成两个节点；
 * Windows 路径使用小写分组键，从而兼容盘符或目录名大小写差异。
 */
internal fun groupProjectsByWorkspace(projects: List<RegisteredProject>): List<ProjectTreeGroup> =
    projects.groupBy { project ->
        project.workspacePath.toAbsolutePath().normalize().toString().lowercase(Locale.ROOT)
    }.map { (workspaceKey, groupedProjects) ->
        val workspacePath = groupedProjects.first().workspacePath.toAbsolutePath().normalize()
        ProjectTreeGroup(
            workspaceKey = workspaceKey,
            workspacePath = workspacePath,
            projects = groupedProjects.sortedWith(
                compareBy<RegisteredProject> { it.name.lowercase(Locale.ROOT) }
                    .thenBy { it.rootPath.toString().lowercase(Locale.ROOT) },
            ),
        )
    }.sortedBy { it.workspaceKey }

/**
 * 生成工作区树节点第一行使用的显示名称。
 *
 * @param workspacePath 已规范化的工作区路径。
 * @return 优先返回末级目录名；根路径没有末级目录名时回退为完整路径，结果始终非空。
 */
internal fun workspaceDisplayName(workspacePath: Path): String =
    workspacePath.fileName?.toString()?.takeIf(String::isNotBlank) ?: workspacePath.toString()

/**
 * 按工作区名称/路径和项目名称/路径过滤已登记项目树。
 *
 * 查询不区分大小写。工作区自身命中时保留该工作区的全部项目；只命中项目时保留工作区父节点并
 * 仅返回匹配项目，从而维持“工作区 → 项目”的树语义。该函数只创建展示快照，不修改原分组。
 *
 * @param groups 完整项目树分组。
 * @param query 用户查询文本；空白表示不筛选。
 * @return 保持原工作区和项目顺序的过滤结果，无匹配时为空列表。
 */
internal fun filterProjectTree(groups: List<ProjectTreeGroup>, query: String): List<ProjectTreeGroup> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    if (normalizedQuery.isEmpty()) return groups

    return groups.mapNotNull { group ->
        val workspaceMatches = sequenceOf(
            workspaceDisplayName(group.workspacePath),
            group.workspacePath.toString(),
        ).any { value -> value.lowercase(Locale.ROOT).contains(normalizedQuery) }

        if (workspaceMatches) {
            group
        } else {
            val matchingProjects = group.projects.filter { project ->
                project.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    project.rootPath.toString().lowercase(Locale.ROOT).contains(normalizedQuery)
            }
            matchingProjects.takeIf { it.isNotEmpty() }?.let { matches ->
                group.copy(projects = matches)
            }
        }
    }
}

/**
 * 展示尚未选择项目时的独立详情面板。
 *
 * 空状态仍保留与真实详情相同的圆角、边框和标题，使第三个区域在没有项目或尚未选择时也不会与
 * “已登记项目”区域混在一起。该组件只展示提示，不触发选择、扫描或文件操作。
 *
 * @param modifier 调用方提供的剩余宽度和高度约束。
 */
@Composable
private fun EmptyProjectPanel(modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Text("项目详情", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "选择一个项目查看现场内容",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 展示右侧独立的当前项目详情面板：项目身份、紧凑扫描摘要、分类筛选和明细表。
 *
 * 面板使用与选择区域、项目树一致的白色圆角边框，并通过面板间距建立清晰层级。标签编辑与移除
 * 登记收进更多菜单，避免稀释“打开目录”和“刷新”两个现场高频命令；所有写数据库或启动文件管理器
 * 的动作仍由上层回调执行。
 *
 * @param project 当前选中的登记项目快照。
 * @param scanResult 当前项目扫描缓存，允许为空。
 * @param effectiveGroups 用户级快照与项目缓存关系汇总后的逻辑配置；同名 Skill 跨工具一行。
 * @param configurationView 当前一级作用域视图。
 * @param onConfigurationViewChanged 一级作用域筛选变化回调，无 IO 副作用。
 * @param recognitionSession 当前项目最近识别摘要；尚未识别时为空。
 * @param scanContentFilter 当前明细分类筛选。
 * @param onScanContentFilterChanged 切换分类的无 IO 回调。
 * @param onGroupSelected 点击逻辑配置行时打开统一可伸缩抽屉。
 * @param onIssueSelected 点击问题行时打开问题弹窗。
 * @param tagText 标签编辑草稿，多个标签以逗号分隔。
 * @param onTagTextChanged 标签草稿变化回调。
 * @param isBusy 页面后台操作状态。
 * @param onAiRecognition 打开当前项目 AI 识别二级框；识别只读项目并保存应用草稿。
 * @param onOpenFolder 打开当前项目根目录的受控回调。
 * @param onSaveTags 保存标签回调。
 * @param onRefresh 重新扫描当前项目的回调。
 * @param onRemove 移除项目登记的回调，不删除真实目录。
 * @param modifier 外部布局约束。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ProjectDetailPanel(
    project: RegisteredProject,
    scanResult: ProjectScanResult?,
    effectiveGroups: List<EffectiveArtifactGroup>,
    configurationView: ProjectConfigurationView,
    onConfigurationViewChanged: (ProjectConfigurationView) -> Unit,
    recognitionSession: AiRecognitionSessionSnapshot?,
    scanContentFilter: ProjectScanContentFilter,
    onScanContentFilterChanged: (ProjectScanContentFilter) -> Unit,
    onGroupSelected: (EffectiveArtifactGroup) -> Unit,
    onIssueSelected: (ScanIssue) -> Unit,
    tagText: String,
    onTagTextChanged: (String) -> Unit,
    isBusy: Boolean,
    onAiRecognition: () -> Unit,
    onOpenFolder: () -> Unit,
    onSaveTags: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier,
) {
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showTagEditor by remember { mutableStateOf(false) }
    // 待确认项属于增强识别流程，不与四个配置作用域互斥建模；用独立布尔值表示第五个页签，
    // 点击任一配置作用域时关闭它，避免把“待确认”误当作一种用户/项目来源层级。
    var showingPendingRecognition by remember(project.id) { mutableStateOf(false) }
    var expandedConfirmedAssetId by remember(project.id) { mutableStateOf<String?>(null) }
    val recognitionDraft = recognitionSession?.draft
    val pendingRecognitionAssets = recognitionDraft?.assets?.filter { asset ->
        !asset.userConfirmed && !asset.isEffectiveFromStandardScan()
    }.orEmpty()
    /*
     * Skill/MCP/Rule 确认后已经转换为扫描缓存制品；其余扩展类型没有对应的 ProjectScanResult 协议，
     * 仍需在“扫描资产”下追加展示，避免从“待确认项”移出后在项目详情中完全消失。
     */
    val confirmedExtendedAssets = recognitionDraft?.assets?.filter { asset ->
        asset.userConfirmed && asset.kind !in STANDARD_SCAN_ASSET_KINDS
    }.orEmpty()
    val effectiveScanAssetCount = (scanResult?.artifacts?.size ?: 0) + confirmedExtendedAssets.size

    LaunchedEffect(
        project.id,
        recognitionDraft?.id,
        recognitionDraft?.assets?.count(RecognizedAsset::userConfirmed),
        pendingRecognitionAssets.size,
    ) {
        // 单条确认后项目扫描缓存已经重建，默认回到全部配置视图展示正式结果。
        if (recognitionDraft?.assets?.any(RecognizedAsset::userConfirmed) == true) {
            showingPendingRecognition = false
        } else if (pendingRecognitionAssets.isEmpty() && showingPendingRecognition) {
            showingPendingRecognition = false
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(project.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        project.rootPath.toString(),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "最近扫描：${project.lastScannedAt?.let(::formatInstant) ?: "尚未扫描"} · " +
                            "$effectiveScanAssetCount 个资产 · ${scanResult?.issues?.size ?: 0} 个问题",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // 桌面端右侧工具栏使用 34dp 紧凑高度，释放纵向空间但仍保持独立、清晰的点击目标。
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Button(onClick = onAiRecognition, enabled = !isBusy, modifier = Modifier.height(34.dp)) {
                            Text("增强识别", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = onOpenFolder, enabled = !isBusy, modifier = Modifier.height(34.dp)) {
                            Text("打开目录", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = onRefresh, enabled = !isBusy, modifier = Modifier.height(34.dp)) {
                            Text("刷新", fontSize = 11.sp)
                        }
                        Box {
                            TextButton(
                                onClick = { moreMenuExpanded = true },
                                enabled = !isBusy,
                                modifier = Modifier.height(34.dp),
                            ) { Text("...", fontSize = 11.sp) }
                            DropdownMenu(
                                expanded = moreMenuExpanded,
                                onDismissRequest = { moreMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("编辑标签") },
                                    onClick = {
                                        moreMenuExpanded = false
                                        showTagEditor = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("移除登记", color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onRemove()
                                    },
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 7.dp), color = CardBorder)
            // 一级筛选是高频但低信息密度控件，限制到 30dp，避免两级筛选共同挤压数据表高度。
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    ProjectConfigurationView.entries.forEach { view ->
                        val count = when (view) {
                            ProjectConfigurationView.ALL -> effectiveGroups.size
                            ProjectConfigurationView.PROJECT ->
                                effectiveGroups.count { group -> group.projectSources.isNotEmpty() }
                            ProjectConfigurationView.USER_INHERITED ->
                                effectiveGroups.count { group -> group.userSources.isNotEmpty() }
                            ProjectConfigurationView.ATTENTION ->
                                effectiveGroups.count(EffectiveArtifactGroup::requiresAttention)
                        }
                        FilterChip(
                            selected = !showingPendingRecognition && configurationView == view,
                            onClick = {
                                showingPendingRecognition = false
                                onConfigurationViewChanged(view)
                            },
                            label = { Text("${view.displayName} $count", fontSize = 11.sp) },
                            modifier = Modifier.height(30.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                    }
                    FilterChip(
                        selected = showingPendingRecognition,
                        onClick = { showingPendingRecognition = true },
                        enabled = pendingRecognitionAssets.isNotEmpty(),
                        label = { Text("待确认项 ${pendingRecognitionAssets.size}", fontSize = 11.sp) },
                        modifier = Modifier.height(30.dp),
                    )
                }
            }
            HorizontalDivider(color = CardBorder)
            Spacer(Modifier.height(6.dp))

            if (!showingPendingRecognition) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EffectiveConfigurationContent(
                        groups = effectiveGroups,
                        view = configurationView,
                        selectedFilter = scanContentFilter,
                        onFilterChanged = onScanContentFilterChanged,
                        issues = scanResult?.issues.orEmpty(),
                        onGroupSelected = onGroupSelected,
                        onIssueSelected = onIssueSelected,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                    if (scanResult == null && configurationView == ProjectConfigurationView.PROJECT) {
                        Text(
                            "该项目还没有扫描缓存，点击“刷新”后才能确认项目级配置。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                    if (
                        confirmedExtendedAssets.isNotEmpty() &&
                        configurationView in setOf(ProjectConfigurationView.ALL, ProjectConfigurationView.PROJECT)
                    ) {
                        HorizontalDivider(color = CardBorder)
                        Text(
                            "人工确认的扩展资产 ${confirmedExtendedAssets.size}",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(confirmedExtendedAssets, key = RecognizedAsset::id) { asset ->
                                AiRecognizedAssetRow(
                                    asset = asset,
                                    confirmed = true,
                                    expanded = expandedConfirmedAssetId == asset.id,
                                    onToggleExpanded = {
                                        expandedConfirmedAssetId =
                                            if (expandedConfirmedAssetId == asset.id) null else asset.id
                                    },
                                )
                            }
                        }
                    }
                }
            } else {
                recognitionDraft?.let { draft ->
                    AiRecognizedAssetContent(draft = draft, modifier = Modifier.fillMaxSize())
                } ?: Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("当前没有待确认项。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    if (showTagEditor) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showTagEditor = false },
            title = { Text("编辑项目标签") },
            text = {
                OutlinedTextField(
                    value = tagText,
                    onValueChange = onTagTextChanged,
                    label = { Text("标签") },
                    placeholder = { Text("多个标签使用逗号分隔") },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveTags()
                        showTagEditor = false
                    },
                    enabled = !isBusy,
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showTagEditor = false }, enabled = !isBusy) { Text("取消") }
            },
        )
    }
}

/**
 * 在项目详情中只展示增强识别草稿中尚未生效的待确认资产组。
 *
 * @param draft 从 SQLite 恢复或刚刚确认的结构化识别批次；允许处于草稿、失败或已确认状态。
 * @param modifier 外部布局约束。
 *
 * 该组件只展示不可变草稿，不写数据库、不重新扫描项目，也不会自动发布任何资产。人工确认的
 * Skill/MCP/Rule 与标准扫描命中项都进入“扫描资产”，因此不能继续留在本页造成重复或误导。
 */
@Composable
private fun AiRecognizedAssetContent(
    draft: RecognitionDraft,
    modifier: Modifier,
) {
    var expandedAssetId by remember(draft.id) { mutableStateOf<String?>(null) }
    val pendingAssets = draft.assets.filter { asset ->
        !asset.userConfirmed && !asset.isEffectiveFromStandardScan()
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color(0xFFFFFBEB),
            border = BorderStroke(1.dp, Color(0xFFFDE68A)),
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "待确认 ${pendingAssets.size} 项",
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF92400E),
                    fontSize = 12.sp,
                )
                Text(
                    "这些候选来自目录规则、人工标识或 AI 辅助，确认后会从本页移出；Skill/MCP/Rule 将进入扫描资产。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
        }

        if (pendingAssets.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("当前没有待确认项。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    pendingAssets.sortedWith(compareBy<RecognizedAsset>({ it.kind.ordinal }, { it.name.lowercase(Locale.ROOT) })),
                    key = RecognizedAsset::id,
                ) { asset ->
                    AiRecognizedAssetRow(
                        asset = asset,
                        confirmed = asset.userConfirmed,
                        expanded = expandedAssetId == asset.id,
                        onToggleExpanded = {
                            expandedAssetId = if (expandedAssetId == asset.id) null else asset.id
                        },
                    )
                }
            }
        }
    }
}

/**
 * 单个 AI 项目资产组的摘要和按需展开详情。
 *
 * 展开后展示成员职责、所有权、证据和警告，确保用户在项目页无需重新打开识别窗口即可理解确认
 * 结果。三类标准协议资产在确认时已经自动归入项目缓存，本行只显示归集状态。
 */
@Composable
private fun AiRecognizedAssetRow(
    asset: RecognizedAsset,
    confirmed: Boolean,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
) {
    val standardEffective = !confirmed && asset.isEffectiveFromStandardScan()
    val supportsCentralLibrary = asset.kind in setOf(
        RecognizedAssetKind.SKILL,
        RecognizedAssetKind.MCP_CONFIG,
        RecognizedAssetKind.RULE,
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, CardBorder),
        shape = RoundedCornerShape(8.dp),
        color = Color.White,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Box(
                    Modifier.size(9.dp).background(recognizedAssetKindColor(asset.kind), androidx.compose.foundation.shape.CircleShape),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(asset.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        asset.rootRelativePath ?: "跨目录资产组",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(asset.kind.displayName, fontSize = 11.sp, color = recognizedAssetKindColor(asset.kind))
                Text("${asset.members.size} 个成员", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onToggleExpanded) { Text(if (expanded) "收起" else "详情", fontSize = 11.sp) }
                if (supportsCentralLibrary) {
                    Text(
                        when {
                            confirmed -> recognizedAssetDiscoveryStatus(asset.kind)
                            standardEffective -> standardAssetDiscoveryStatus(asset.kind)
                            else -> "待单项确认"
                        },
                        color = if (confirmed || standardEffective) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        fontWeight = if (confirmed || standardEffective) FontWeight.SemiBold else FontWeight.Normal,
                    )
                } else {
                    Text(
                        if (confirmed) "已进入项目资产明细" else "待单项确认",
                        fontSize = 10.sp,
                        color = if (confirmed) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (expanded) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = CardBorder)
                Text(
                    "来源：${asset.source.name} · 置信度 ${(asset.confidence * 100).toInt()}%",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text("成员", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                asset.members.forEach { member ->
                    SelectionContainer {
                        Text(
                            "• ${member.relativePath} · ${member.role.displayName} · ${member.ownership.displayName}" +
                                if (member.entryPoint) " · 入口" else "",
                            fontSize = 10.sp,
                        )
                    }
                }
                if (asset.evidence.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("识别证据", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    asset.evidence.take(5).forEach { evidence -> Text("• $evidence", fontSize = 10.sp) }
                    if (asset.evidence.size > 5) Text("另有 ${asset.evidence.size - 5} 条证据", fontSize = 10.sp)
                }
                if (asset.warnings.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    asset.warnings.forEach { warning -> Text("⚠ $warning", fontSize = 10.sp, color = Color(0xFFB45309)) }
                }
            }
        }
    }
}

/** AI 项目资产类型色只用于快速识别；类型文本始终同时展示，避免仅依赖颜色。 */
private fun recognizedAssetKindColor(kind: RecognizedAssetKind): Color = when (kind) {
    RecognizedAssetKind.SKILL -> Color(0xFF2563EB)
    RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.MCP_RUNTIME -> Color(0xFF16A34A)
    RecognizedAssetKind.RULE -> Color(0xFFD97706)
    RecognizedAssetKind.KNOWLEDGE -> Color(0xFF7C3AED)
    RecognizedAssetKind.PROMPT, RecognizedAssetKind.AGENT -> Color(0xFFDB2777)
    RecognizedAssetKind.TOOL_BUNDLE -> Color(0xFF0891B2)
    RecognizedAssetKind.RUNTIME_STATE, RecognizedAssetKind.IGNORE -> Color(0xFF64748B)
    RecognizedAssetKind.OTHER -> Color(0xFF475569)
}

/** 已确认制品根据现有制品库页签名称展示自动归集去向。 */
private fun recognizedAssetDiscoveryStatus(kind: RecognizedAssetKind): String = when (kind) {
    RecognizedAssetKind.SKILL -> "已进入项目 Skill 归集"
    RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.RULE -> "已进入项目发现"
    else -> "仅项目资产"
}

/** 标准扫描候选已经存在于项目发现中；AI 视图只说明来源，不要求用户再次确认。 */
private fun standardAssetDiscoveryStatus(kind: RecognizedAssetKind): String = when (kind) {
    RecognizedAssetKind.SKILL -> "标准扫描已进入项目 Skill 归集"
    RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.RULE -> "标准扫描已进入项目发现"
    else -> "标准扫描已生效"
}

/**
 * 展示当前选中项目的扫描摘要、分类明细和按需制品详情。
 *
 * 本组件只消费数据库中的不可变 [ProjectScanResult] 缓存。分类切换和行选择均为展示状态，
 * 不会重新扫描或写入项目；真正的目录打开由上层 [onOpenScannedPath] 交给应用服务执行边界校验。
 *
 * @param result 当前项目最近一次成功扫描缓存，不可为空。
 * @param selectedFilter 当前分类筛选，决定明细区展示哪些制品或问题。
 * @param onFilterChanged 用户切换分类时调用；无 IO 副作用。
 * @param onArtifactSelected 点击 Skill、MCP 或 Rule 行时调用。
 * @param onIssueSelected 点击扫描问题行时调用，问题详情由页面级弹窗展示。
 * @param modifier 外部布局约束。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ScanResultContent(
    result: ProjectScanResult,
    selectedFilter: ProjectScanContentFilter,
    onFilterChanged: (ProjectScanContentFilter) -> Unit,
    onArtifactSelected: (DiscoveredArtifact) -> Unit,
    onIssueSelected: (ScanIssue) -> Unit,
    modifier: Modifier,
) {
    val visibleArtifacts = result.artifactsFor(selectedFilter)
    val visibleIssues = result.issuesFor(selectedFilter)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ProjectScanContentFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { onFilterChanged(filter) },
                        label = { Text("${filter.displayName} ${result.itemCount(filter)}") },
                        modifier = Modifier.height(36.dp),
                        shape = RoundedCornerShape(6.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            // 与页头“发现并扫描”按钮共享主题主色，避免同一页面出现两套选中色。
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                }
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val initialColumns = calculateArtifactTableColumns(
                maxOf(maxWidth - ArtifactTableHorizontalPadding * 2, 0.dp),
            )
            val columnState = rememberResizableTableColumnState(
                initialWidths = listOf(
                    initialColumns.name,
                    initialColumns.type,
                    initialColumns.tool,
                    initialColumns.scope,
                ),
                // 最小宽度保证窄窗口仍可辨识标题；总宽超出右侧区域后由共享横向滚动承载。
                minimumWidths = listOf(180.dp, 72.dp, 82.dp, 96.dp),
            )
            ResizableHorizontalTable(
                state = columnState,
                nonResizableWidth = ArtifactTableHorizontalPadding * 2 + ArtifactTableActionWidth,
                modifier = Modifier.fillMaxSize(),
                header = { rowModifier, widths ->
                Row(
                    modifier = rowModifier
                        .height(40.dp)
                        .background(HeaderBackground)
                        .padding(horizontal = ArtifactTableHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("名称", "类型", "工具", "作用域").forEachIndexed { index, title ->
                        ResizableTableHeaderCell(
                            text = title,
                            width = widths[index],
                            onResize = { delta -> columnState.resizeColumn(index, delta) },
                            fontSize = 12.sp,
                        )
                    }
                    Text("", modifier = Modifier.width(ArtifactTableActionWidth))
                }
                },
                body = { bodyModifier, widths ->
                    val columns = ArtifactTableColumns(
                        name = widths[0],
                        type = widths[1],
                        tool = widths[2],
                        scope = widths[3],
                    )
                if (visibleArtifacts.isEmpty() && visibleIssues.isEmpty()) {
                    Box(
                        modifier = bodyModifier,
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (selectedFilter == ProjectScanContentFilter.ISSUES) {
                                "当前项目没有扫描问题"
                            } else {
                                "当前分类没有已识别内容"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = bodyModifier) {
                        items(
                            visibleArtifacts,
                            key = { artifact -> "artifact:${artifact.tool}:${artifact.type}:${artifact.path}" },
                        ) { artifact ->
                            ArtifactRow(
                                artifact = artifact,
                                columns = columns,
                                onClick = { onArtifactSelected(artifact) },
                            )
                            HorizontalDivider(color = CardBorder)
                        }
                        items(
                            visibleIssues,
                            key = { issue -> "issue:${issue.path}:${issue.message}" },
                        ) { issue ->
                            ScanIssueRow(
                                issue = issue,
                                columns = columns,
                                onClick = { onIssueSelected(issue) },
                            )
                            HorizontalDivider(color = CardBorder)
                        }
                    }
                }
                },
            )
        }
    }
}

/**
 * 当前项目扫描明细中的可点击制品行。
 *
 * @param artifact 只读扫描制品快照。
 * @param columns 根据当前右侧可用宽度计算出的四个数据列宽度。
 * @param onClick 点击整行或行末进入符号时打开详情，无文件和数据库副作用。
 */
@Composable
private fun ArtifactRow(
    artifact: DiscoveredArtifact,
    columns: ArtifactTableColumns,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ArtifactTableHorizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.width(columns.name),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(artifactTypeColor(artifact.type), androidx.compose.foundation.shape.CircleShape),
            )
            Text(artifact.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TableCell(artifact.type.displayName, columns.type)
        TableCell(artifact.tool.displayName, columns.tool)
        TableCell(artifact.scope.displayName, columns.scope)
        Text("›", modifier = Modifier.width(ArtifactTableActionWidth), fontSize = 18.sp)
    }
}

/**
 * 返回项目明细中用于快速区分制品类型的圆点颜色。
 *
 * 颜色只承担类型识别，不承担状态表达；文本列始终同时展示类型名称，避免仅依赖颜色传递信息。
 *
 * @param type 扫描器识别出的制品类型。
 * @return Skill 为蓝色、MCP 为绿色、Rule 为琥珀色的稳定界面颜色。
 */
private fun artifactTypeColor(type: ArtifactType): Color = when (type) {
    ArtifactType.SKILL -> Color(0xFF2563EB)
    ArtifactType.MCP -> Color(0xFF16A34A)
    ArtifactType.RULE -> Color(0xFFD97706)
}

/**
 * 当前项目扫描明细中的可点击问题行。
 *
 * @param issue 扫描器生成的脱敏非致命问题，不包含原始配置正文。
 * @param columns 根据当前右侧可用宽度计算出的四个数据列宽度。
 * @param onClick 打开页面级问题详情弹窗；本行自身无 IO 副作用。
 */
@Composable
private fun ScanIssueRow(
    issue: ScanIssue,
    columns: ArtifactTableColumns,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ErrorBackground)
            .clickable(onClick = onClick)
            .padding(horizontal = ArtifactTableHorizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.width(columns.name),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(MaterialTheme.colorScheme.error, androidx.compose.foundation.shape.CircleShape),
            )
            Text(
                issue.path.fileName?.toString() ?: issue.path.toString(),
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TableCell("问题", columns.type)
        TableCell("—", columns.tool)
        TableCell("扫描失败", columns.scope)
        Text("›", modifier = Modifier.width(ArtifactTableActionWidth), fontSize = 18.sp)
    }
}

/**
 * 展示详情字段的标签和正文，统一长路径、Hash 与元数据的垂直节奏。
 *
 * @param label 非空中文字段名。
 * @param content 字段正文；只负责展示，不应在组合期间执行 IO 或修改外部状态。
 */
@Composable
private fun DetailField(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/**
 * 展示当前项目的一条扫描问题及其安全影响。
 *
 * @param project 当前仍被选中的项目；项目在弹窗打开期间被移除时允许为 `null`，此时禁用操作。
 * @param issue 扫描器持久化的脱敏问题摘要。
 * @param isBusy 页面是否正在执行登记、扫描或迁移，忙碌时禁止重复提交。
 * @param onDismiss 关闭弹窗回调。
 * @param onOpenFolder 打开问题文件所在目录的受控回调。
 * @param onRefreshProject 用户修复文件后刷新当前项目的回调；刷新仍由应用服务只读扫描。
 */
@Composable
private fun ScanIssueDetailDialog(
    project: RegisteredProject?,
    issue: ScanIssue,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onOpenFolder: () -> Unit,
    onRefreshProject: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("扫描问题详情") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailField("项目") { Text(project?.name ?: "项目已移除", fontSize = 12.sp) }
                DetailField("来源文件") {
                    SelectionContainer {
                        Text(
                            project?.let { relativeScanPath(it.rootPath, issue.path) } ?: issue.path.toString(),
                            fontSize = 12.sp,
                        )
                    }
                }
                DetailField("失败原因") { Text(issue.message, fontSize = 12.sp) }
                DetailField("安全影响") {
                    Text(
                        "该条目不会进入发现结果或同步计划；当前项目的其它制品仍可正常展示。",
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRefreshProject, enabled = !isBusy && project != null) {
                Text("修复后刷新项目")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onOpenFolder, enabled = !isBusy && project != null) { Text("打开文件位置") }
                TextButton(onClick = onDismiss, enabled = !isBusy) { Text("关闭") }
            }
        },
    )
}

/**
 * 将扫描路径转换为项目内相对路径，路径不属于同一根时安全回退为原始绝对路径文本。
 *
 * @param projectRoot 当前项目根目录。
 * @param scannedPath 扫描缓存记录的文件或目录路径。
 * @return 用于界面展示的路径字符串；本方法不访问文件系统，也不抛出路径不相关异常。
 */
private fun relativeScanPath(projectRoot: Path, scannedPath: Path): String =
    runCatching { projectRoot.toAbsolutePath().normalize().relativize(scannedPath.toAbsolutePath().normalize()).toString() }
        .getOrDefault(scannedPath.toString())

@Composable
private fun RowScope.TableCell(text: String, width: Dp, fontWeight: FontWeight = FontWeight.Normal) {
    Text(
        text = text,
        modifier = Modifier.width(width).padding(end = 6.dp),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontSize = 12.sp,
        fontWeight = fontWeight,
    )
}

private fun formatInstant(instant: java.time.Instant): String =
    DisplayDateTimeFormatter.format(instant.atZone(ZoneId.systemDefault()))

private fun chooseDirectory(currentPath: String): Path? {
    val initialDirectory = runCatching { Path.of(currentPath) }.getOrNull()
        ?.toAbsolutePath()
        ?.normalize()
        ?.let { candidate ->
            generateSequence(candidate) { path -> path.parent }.firstOrNull(Files::isDirectory)
        }
    return NativeDirectoryChooser.chooseDirectory(
        title = "选择工作区或项目目录",
        initialDirectory = initialDirectory,
    )
}
