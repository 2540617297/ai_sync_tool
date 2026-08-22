package com.ttxp.aisync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Settings
import com.ttxp.aisync.application.ApplicationStartupRefreshResult
import com.ttxp.aisync.application.ApplicationStartupRefreshService
import com.ttxp.aisync.application.ProjectWorkspaceService
import com.ttxp.aisync.application.CentralArtifactService
import com.ttxp.aisync.application.CentralUserConfigurationSyncService
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.application.SyncExecutionService
import com.ttxp.aisync.application.McpSyncExecutionService
import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.McpScopedRemovalService
import com.ttxp.aisync.application.SkillScopedRemovalService
import com.ttxp.aisync.application.SkillRepositoryService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.RuleSyncExecutionService
import com.ttxp.aisync.application.DeploymentStatusService
import com.ttxp.aisync.application.OperationsDashboardService
import com.ttxp.aisync.application.ApplicationSettingsService
import com.ttxp.aisync.application.ApplicationHistoryCleanupService
import com.ttxp.aisync.application.ApplicationUpdateService
import com.ttxp.aisync.application.AiRecognitionSessionManager
import com.ttxp.aisync.application.UserEnvironmentDiscoveryService
import com.ttxp.aisync.application.UserConfigurationSyncService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.AppPage
import com.ttxp.aisync.domain.SyncCenterTab
import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import com.ttxp.aisync.domain.ApplicationVersion
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.ui.components.CompactWorkPage
import com.ttxp.aisync.ui.projects.ProjectScanScreen
import com.ttxp.aisync.ui.artifacts.ArtifactLibraryScreen
import com.ttxp.aisync.ui.artifacts.ArtifactLibraryNavigationRequest
import com.ttxp.aisync.ui.operations.OperationLogScreen
import com.ttxp.aisync.ui.guide.GuideScreen
import com.ttxp.aisync.ui.guide.ChangelogDialog
import com.ttxp.aisync.ui.settings.ApplicationSettingsScreen
import com.ttxp.aisync.ui.update.ApplicationUpdateCheckGate
import com.ttxp.aisync.ui.update.shouldNotifyApplicationUpdate
import com.ttxp.aisync.ui.syncv2.SyncCenterV2Screen
import com.ttxp.aisync.ui.syncv2.SyncCenterV2Snapshot
import com.ttxp.aisync.ui.syncv2.loadSyncCenterV2Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SidebarBackground = Color(0xFFFFFFFF)
private val BorderColor = Color(0xFFE2E8F0)

/**
 * 应用启动后的会话级刷新状态。
 *
 * 状态只存在于当前进程的 Compose 内存中，不写入 SQLite。应用每次进入主窗口都自动执行一次
 * 统一刷新；页面在刷新完成前保持不可操作，避免页面加载与批量扫描竞争并展示不一致快照。
 */
private enum class SessionDataRefreshState {
    /** 正在 IO 调度器统一刷新项目、中央目录和同步状态；主窗口显示半透明阻断遮罩。 */
    RUNNING,

    /** 自动统一刷新已结束；即使存在隔离失败，也不自动循环重试。 */
    COMPLETED,
}

/**
 * 整个应用的根 Composable：负责“页面导航状态”和“应用服务实例”的持有与分发，
 * 是理解本项目 Compose 用法的最佳起点。
 *
 * ### 给 Compose 新手的说明
 * - `@Composable` 标记的函数是 Compose 的“UI 描述函数”：调用它不会立即产生像素，而是告诉
 *   Compose 运行时“这里应该长什么样”；当内部状态变化时，Compose 会自动重新执行受影响的部分
 *   （这个过程叫“重组”/recomposition），不需要像传统 UI 框架那样手动调用 `setText`、
 *   `invalidate` 等方法去刷新界面。
 * - [remember] 用于在多次“重组”之间保留一个值，使其不会在每次重新执行函数体时被重新创建。
 *   这里用它持有当前选中的页面，以及三个应用服务（数据库/文件访问的入口对象）——
 *   服务对象只需要创建一次，而不是每次界面刷新都重新连接数据库。
 * - [mutableStateOf] 创建的是 Compose 能够“观察”的状态容器：一旦它的值被修改，
 *   Compose 会自动重新执行读取过该状态的 Composable，从而更新界面（这就是“状态驱动 UI”）。
 *   配合顶层的 `by` 委托写法（`getValue`/`setValue`），可以像普通变量一样读写。
 *
 * ### 本函数与业务逻辑的边界
 * 本函数以及它调用的各个页面 Composable，全部通过 [projectWorkspaceService]、
 * [centralArtifactService]、[syncPlanningService] 和 [syncExecutionService] 等应用层服务来访问数据库和文件系统；
 * UI 层本身不直接读写 SQLite，也不会直接修改用户项目目录中的任何文件——所有“判断能不能做”
 * “具体怎么做”的逻辑都封装在 `application` 包的服务类中，UI 只负责收集用户输入、
 * 调用服务方法、展示返回结果。
 */
@Composable
fun AiSyncApp(
    applicationSettings: ApplicationSettings,
    settingsStore: ApplicationSettingsStore,
    onApplicationSettingsChanged: (ApplicationSettings) -> Unit,
    onSelectedPageChanged: (AppPage) -> Unit,
    onSelectedArtifactTypeChanged: (ArtifactType) -> Unit,
    onSelectedSyncCenterTabChanged: (SyncCenterTab) -> Unit,
    onExitRequested: () -> Unit,
) {
    /*
     * 一级页面由 RetainedContentHost 常驻保留，隐藏页面中的 TextField 不会像条件分支卸载那样自动
     * 失去焦点。导航前显式结束输入会话，避免 Windows 输入法或 Compose Desktop 文本选择层仍把
     * 后续指针事件交给已经缩成 0×0 的代理输入框，表现为侧栏第一次甚至持续点击无响应。
     */
    val focusManager = LocalFocusManager.current
    /*
     * 启动后立即组合上次正常退出的一级页面，并在该页面上叠加刷新遮罩。页面先只参与布局，等待
     * 根组件自动完成项目扫描、中央目录对账和同步目标 Hash 检查后再恢复自身数据加载。
     */
    /*
     * lastOpenedPage 只负责进程启动时选择首个页面，不能作为运行期 remember 的重置键。代理等设置
     * 保存完成后会替换根 ApplicationSettings；若此时用户正在快速点击侧栏，带键 remember 可能用
     * 保存结果再次初始化 selectedPage，覆盖或取消刚提交的导航状态，表现为点击没有反应。
     *
     * 当前页面后续只由 navigateTo 修改；Main 仍独立记录 lastOpenedPage，并在正常退出时持久化，
     * 因而移除重置键不会改变下次启动恢复语义。
     */
    var selectedPage by remember {
        mutableStateOf(applicationSettings.lastOpenedPage)
    }
    // 制品库右键“同步”产生的一次性导航参数。同步中心消费后会立即清空，避免用户以后通过侧栏
    // 再次进入同步中心时，旧请求覆盖其刚刚调整过的勾选状态。
    var requestedSyncArtifactId by remember { mutableStateOf<String?>(null) }
    // 与一次性制品 ID 一同保存类型，防止 MCP/Rule 请求误进入 Skill 目录同步模型。
    var requestedSyncArtifactType by remember { mutableStateOf<ArtifactType?>(null) }
    // 具体项目 Skill 副本右键快捷同步携带的精确项目；null 保留中央制品通用同步语义。
    var requestedSyncProjectId by remember { mutableStateOf<String?>(null) }
    // 项目详情发往制品库的一次性定位请求。序号让连续点击同名条目仍可重新打开对应发现弹窗。
    var artifactLibraryRequest by remember { mutableStateOf<ArtifactLibraryNavigationRequest?>(null) }
    var artifactLibraryRequestSequence by remember { mutableStateOf(0L) }
    /*
     * 项目扫描缓存的应用内失效版本。项目页在登记、刷新或移除项目并成功提交数据库后递增，
     * 常驻的制品库页面以它作为重新查询 SQLite 的触发键。这里只传递“缓存已变化”事件，
     * 不复制扫描正文或 Hash，避免应用根组件持有第二份业务快照。
     */
    var projectScanCacheRevision by remember { mutableStateOf(0L) }
    // 自动刷新是会话级状态：应用进入主界面后只统一执行一次，项目、制品库和同步中心不再各自扫描。
    var sessionDataRefreshState by remember {
        mutableStateOf(SessionDataRefreshState.RUNNING)
    }
    // 非空时在统一刷新结束后提示未完全刷新的区域，避免部分失败被遮罩结束动作静默隐藏。
    var sessionDataRefreshWarning by remember { mutableStateOf<String?>(null) }
    // 自动刷新会在遮罩内预先生成同步中心实时快照；首次进入同步中心直接消费，避免再次计算 Hash。
    var refreshedSyncCenterSnapshot by remember { mutableStateOf<SyncCenterV2Snapshot?>(null) }

    /**
     * 统一处理一级页面导航并报告给窗口生命周期。
     *
     * 导航只更新内存，不直接写设置文件；主窗口正常退出时才把最后页面与最新设置一起原子保存。
     */
    fun navigateTo(page: AppPage) {
        focusManager.clearFocus(force = true)
        selectedPage = page
        onSelectedPageChanged(page)
    }

    /**
     * 发布一次项目扫描缓存失效事件。
     *
     * 调用前置条件是扫描缓存写入或删除已经成功提交；该函数只推进内存版本，不访问数据库。
     * Long 溢出在实际运行期几乎不可达，回绕到 0 仍会形成不同的 Compose 键，不会丢失通知。
     */
    fun notifyProjectScanCacheChanged() {
        projectScanCacheRevision =
            if (projectScanCacheRevision == Long.MAX_VALUE) 0L else projectScanCacheRevision + 1L
    }
    // 以下三个服务对象只在应用生命周期内创建一次（remember 保证跨重组复用同一个实例），
    // 分别负责“项目工作区管理”“中央制品库管理”“订阅与同步计划”三块业务能力。
    val projectWorkspaceService = remember { ProjectWorkspaceService.createDefault() }
    // 用户环境扫描与项目扫描保持独立：它只读取已知用户级配置位置，不写 SQLite，也不把用户目录
    // 伪装成项目登记。项目页在展示时才把这份内存快照与当前项目缓存组合为生效关系。
    val userEnvironmentDiscoveryService = remember { UserEnvironmentDiscoveryService() }
    // 用户级补齐拥有独立执行边界，不把用户主目录注册为项目，也不绕过 Skill/MCP 的安全写入协议。
    val userConfigurationSyncService = remember { UserConfigurationSyncService.createDefault() }
    // AI 识别会话管理器必须是应用级单例，才能保证跨项目始终最多运行一个 CLI 并正确维护等待队列。
    val aiRecognitionSessionManager = remember { AiRecognitionSessionManager.createDefault() }
    val centralArtifactService = remember { CentralArtifactService.createDefault() }
    // Skill 仓库只负责公开 GitHub 来源的发现与下载；最终写入继续复用同一个中央服务，确保仓库
    // 安装不会绕过工作目录、不可变 Revision 和原子替换协议。
    val skillRepositoryService = remember(centralArtifactService, settingsStore) {
        SkillRepositoryService.createDefault(centralArtifactService, settingsStore)
    }
    // 根组件只负责选择触发时机；实际的项目缓存和中央目录刷新由应用层协调器隔离编排。
    val applicationStartupRefreshService = remember(projectWorkspaceService, centralArtifactService) {
        ApplicationStartupRefreshService(projectWorkspaceService, centralArtifactService)
    }
    // 中央到用户级同步复用同一中央服务读取 ACTIVE 快照，但保持独立的一次性规划/执行模型，
    // 不把用户主目录注册成项目或写入项目订阅表。
    val centralUserConfigurationSyncService = remember(centralArtifactService) {
        CentralUserConfigurationSyncService.createDefault(centralArtifactService)
    }
    // 规划服务保持只读；执行服务单独封装备份、原子替换和失败回滚，UI 不能绕过其安全检查。
    val syncPlanningService = remember { SyncPlanningService.createDefault() }
    val syncExecutionService = remember { SyncExecutionService.createDefault() }
    val mcpSyncPlanningService = remember { McpSyncPlanningService.createDefault() }
    val mcpSyncExecutionService = remember { McpSyncExecutionService.createDefault() }
    // 项目级/用户级 MCP 删除使用独立的单 Server 原子协议，不复用中央制品删除或 UI 文件操作。
    val mcpScopedRemovalService = remember { McpScopedRemovalService.createDefault() }
    // Skill 中部副本移除使用目录级备份、严格原子移动和独立审计；复用同一用户发现服务保证标准
    // 用户目录识别与页面展示一致，且不会把用户主目录注册为项目。
    val skillScopedRemovalService = remember(userEnvironmentDiscoveryService) {
        SkillScopedRemovalService.createDefault(userEnvironmentDiscoveryService)
    }
    // Rule 规划与执行分层：UI 只能经执行服务完成备份、原子替换、回滚和恢复，不能直接写项目文件。
    val ruleSyncPlanningService = remember { RuleSyncPlanningService.createDefault() }
    val ruleSyncExecutionService = remember { RuleSyncExecutionService.createDefault() }
    // 可视化服务只聚合现有规划/执行边界：部署状态不写项目，恢复检查只调用三类既有恢复器。
    val deploymentStatusService = remember {
        DeploymentStatusService.createDefault(
            skillPlanningService = syncPlanningService,
            mcpPlanningService = mcpSyncPlanningService,
            rulePlanningService = ruleSyncPlanningService,
        )
    }
    val operationsDashboardService = remember {
        OperationsDashboardService.createDefault(
            skillExecutionService = syncExecutionService,
            mcpExecutionService = mcpSyncExecutionService,
            ruleExecutionService = ruleSyncExecutionService,
        )
    }
    // 新版设置服务与根组件共用启动设置仓储；目录写入和 Skill 迁移不会散落到 Compose 页面。
    val applicationSettingsService = remember(settingsStore) {
        ApplicationSettingsService(store = settingsStore)
    }
    // 历史清理使用封闭范围独立服务：只处理终态日志及其独占备份，不把任意路径删除能力交给 UI。
    val applicationHistoryCleanupService = remember { ApplicationHistoryCleanupService() }
    // 指南、设置和侧栏复用同一个只读更新服务。根组件会在独立协程中检查固定 GitHub API；该请求
    // 不进入项目缓存和中央制品的启动刷新链路，网络故障也不会延长遮罩或阻断业务页面。
    val applicationUpdateService = remember(settingsStore) {
        ApplicationUpdateService.createDefault(settingsStore)
    }
    val applicationUpdateCheckGate = remember { ApplicationUpdateCheckGate() }
    val applicationUpdateScope = rememberCoroutineScope()
    var applicationUpdateResult by remember(applicationUpdateService) {
        mutableStateOf<ApplicationUpdateCheckResult?>(null)
    }
    var isApplicationUpdateChecking by remember(applicationUpdateService) { mutableStateOf(false) }
    var isIgnoringApplicationUpdate by remember(applicationUpdateService) { mutableStateOf(false) }
    var applicationUpdateIgnoreError by remember(applicationUpdateService) { mutableStateOf<String?>(null) }
    var applicationUpdateDialogVisible by remember(applicationUpdateService) { mutableStateOf(false) }

    /**
     * 请求一次会话级更新检查。
     *
     * 启动检查和两个页面入口都经过同一原子门闩，确保快速点击或组合时序不会并发访问 GitHub。
     * 结果只保存在当前进程内存中；失败结果供面板手动重试，不参与启动刷新告警或持久化。
     */
    fun requestApplicationUpdateCheck() {
        if (!applicationUpdateCheckGate.tryEnter()) return
        isApplicationUpdateChecking = true
        applicationUpdateScope.launch {
            try {
                applicationUpdateResult = withContext(Dispatchers.IO) {
                    applicationUpdateService.checkForUpdates()
                }
            } finally {
                // 即使根协程被取消也必须释放门闩，否则同一组合仍存活时将无法手动重试。
                applicationUpdateCheckGate.leave()
                isApplicationUpdateChecking = false
            }
        }
    }

    /**
     * 持久化用户明确忽略的远端版本。
     *
     * 执行前重新核对当前检查结果，避免用户点击后结果已经切换却忽略错误版本。保存时先读取最新完整
     * 设置并只替换忽略字段，防止携带根组件旧快照覆盖刚保存的代理、外观或目录配置。失败时保留提示
     * 和按钮，并把受限错误交给设置区块展示；本操作不修改 Release 数据或下载安装文件。
     */
    fun ignoreApplicationUpdate(version: ApplicationVersion) {
        val available = applicationUpdateResult as? ApplicationUpdateCheckResult.UpdateAvailable ?: return
        if (available.release.version != version || isIgnoringApplicationUpdate) return
        isIgnoringApplicationUpdate = true
        applicationUpdateIgnoreError = null
        applicationUpdateScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val latestSettings = applicationSettingsService.load()
                    applicationSettingsService.save(
                        latestSettings.copy(ignoredApplicationUpdateVersion = version),
                    ).settings
                }
            }.onSuccess { savedSettings ->
                onApplicationSettingsChanged(savedSettings)
            }.onFailure { error ->
                applicationUpdateIgnoreError = error.message?.take(300) ?: "忽略版本保存失败。"
            }
            isIgnoringApplicationUpdate = false
        }
    }

    /** 打开全局共享的更新日志弹窗；指南和两处感叹号都使用这一入口。 */
    fun showApplicationUpdateDialog() {
        applicationUpdateIgnoreError = null
        applicationUpdateDialogVisible = true
    }

    // 每次进入主窗口只触发一次后台检查。独立协程不会等待或修改项目/制品统一刷新状态。
    LaunchedEffect(applicationUpdateService) {
        requestApplicationUpdateCheck()
    }
    // 数据密集型工作页和横向流程较多的指南使用更小外边距及统一紧凑密度。指南保持与效果图一致
    // 的四节点单行关系；设置页仍保留普通密度，避免说明表单过度收缩。
    val isCompactWorkPage = selectedPage in setOf(
        AppPage.GUIDE,
        AppPage.PROJECTS,
        AppPage.ARTIFACTS,
        AppPage.SYNC,
        AppPage.OPERATIONS,
    )
    /*
     * 上次页面从首帧起就参与布局，但在自动统一刷新完成前不允许页面自己启动数据库或用户环境
     * 加载，从而避免后台页面旧请求与统一刷新竞争并覆盖新快照。刷新结束后页面原地激活，不发生
     * 二次导航或可见切换。
     */
    val pageContentActive = sessionDataRefreshState == SessionDataRefreshState.COMPLETED

    LaunchedEffect(sessionDataRefreshState) {
        if (sessionDataRefreshState != SessionDataRefreshState.RUNNING) {
            return@LaunchedEffect
        }
        /*
         * 应用进入主窗口时状态即为 RUNNING；主窗口级遮罩会拦截输入，并保持上次页面作为半透明
         * 背景。项目缓存、中央目录和同步状态在同一个 IO 协程中顺序完成。
         */
        val (result, syncSnapshotResult) = withContext(Dispatchers.IO) {
            val refreshResult = applicationStartupRefreshService.refresh()
            val snapshotResult = runCatching {
                loadSyncCenterV2Snapshot(
                    skillPlanningService = syncPlanningService,
                    mcpPlanningService = mcpSyncPlanningService,
                    rulePlanningService = ruleSyncPlanningService,
                    projectWorkspaceService = projectWorkspaceService,
                    inspectLiveState = true,
                )
            }
            refreshResult to snapshotResult
        }
        if (result.projectRefresh != null) {
            // 已有项目缓存完成了一轮批量替换（允许部分项目失败），通知所有常驻消费者放弃旧快照。
            notifyProjectScanCacheChanged()
        }
        refreshedSyncCenterSnapshot = syncSnapshotResult.getOrNull()
        sessionDataRefreshWarning = startupRefreshWarningMessage(
            result = result,
            syncCenterFailure = syncSnapshotResult.exceptionOrNull()?.message,
        )
        sessionDataRefreshState = SessionDataRefreshState.COMPLETED
        // 页面从启动起就没有切换；状态和快照提交后只需移除遮罩，保持当前滚动与选择上下文。
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            Sidebar(
                selectedPage = selectedPage,
                hasUpdateAvailable = shouldNotifyApplicationUpdate(
                    result = applicationUpdateResult,
                    ignoredVersion = applicationSettings.ignoredApplicationUpdateVersion,
                ),
                onUpdateIndicatorClicked = ::showApplicationUpdateDialog,
                onPageSelected = ::navigateTo,
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (isCompactWorkPage) 24.dp else 28.dp),
            ) {
                // 项目页和操作日志页都在自身内容中放置页面级操作按钮，因此由页面自己渲染页头；
                // 其它页面继续共用标题和产品能力摘要页头。
                if (selectedPage !in setOf(AppPage.PROJECTS, AppPage.OPERATIONS)) {
                    if (isCompactWorkPage) {
                        CompactWorkPage {
                            Header(selectedPage)
                            Spacer(Modifier.height(24.dp))
                        }
                    } else {
                        Header(selectedPage)
                        Spacer(Modifier.height(24.dp))
                    }
                }

                // 已访问页面保持在 Composition 中但以 0×0 隐藏；这样侧栏切换不会释放页面局部 remember
                // 状态。宿主仍是惰性的，尚未访问的页面不会提前读取数据库或启动恢复任务。
                RetainedContentHost(
                    selectedKey = selectedPage,
                    modifier = Modifier.fillMaxSize(),
                ) { retainedPage ->
                    when (retainedPage) {
                        AppPage.GUIDE -> CompactWorkPage {
                            GuideScreen(onShowChangelog = ::showApplicationUpdateDialog)
                        }

                        AppPage.PROJECTS -> CompactWorkPage {
                            ProjectScanScreen(
                                workspaceService = projectWorkspaceService,
                                userEnvironmentService = userEnvironmentDiscoveryService,
                                userConfigurationSyncService = userConfigurationSyncService,
                                aiRecognitionSessionManager = aiRecognitionSessionManager,
                                isActive = selectedPage == AppPage.PROJECTS && pageContentActive,
                                projectScanCacheRevision = projectScanCacheRevision,
                                onScanCacheChanged = ::notifyProjectScanCacheChanged,
                                onArtifactLibraryRequested = { project, artifact ->
                                    artifactLibraryRequestSequence += 1
                                    artifactLibraryRequest = ArtifactLibraryNavigationRequest(
                                        sequence = artifactLibraryRequestSequence,
                                        artifactType = artifact.type,
                                        artifactName = artifact.name,
                                        // MCP 项目发现弹窗按来源项目过滤；Skill/Rule 仍使用 artifactName。
                                        projectName = project.name,
                                    )
                                    navigateTo(AppPage.ARTIFACTS)
                                },
                            )
                        }

                        AppPage.ARTIFACTS -> CompactWorkPage {
                            ArtifactLibraryScreen(
                                service = centralArtifactService,
                                skillRepositoryService = skillRepositoryService,
                                // 制品库主表和用户级导入窗口复用同步中心的单 Server canonical 比较，
                                // 三处必须对“已同步”得出同一结论，且这里只执行只读检查。
                                centralUserSyncService = centralUserConfigurationSyncService,
                                mcpScopedRemovalService = mcpScopedRemovalService,
                                skillScopedRemovalService = skillScopedRemovalService,
                                mcpSyncPlanningService = mcpSyncPlanningService,
                                ruleSyncPlanningService = ruleSyncPlanningService,
                                ruleSyncExecutionService = ruleSyncExecutionService,
                                projectWorkspaceService = projectWorkspaceService,
                                // 制品库与项目页复用同一用户环境发现约定，但各自保留页面运行期快照；
                                // 用户目录不会因此进入项目缓存、中央制品表或订阅模型。
                                userEnvironmentService = userEnvironmentDiscoveryService,
                                // 制品库常驻期间也要感知重新激活；重新进入页面时必须重读 SQLite，
                                // 防止展示其它入口在后台更新前留下的项目副本快照。
                                isActive = selectedPage == AppPage.ARTIFACTS && pageContentActive,
                                projectScanCacheRevision = projectScanCacheRevision,
                                onProjectScanCacheChanged = ::notifyProjectScanCacheChanged,
                                navigationRequest = artifactLibraryRequest,
                                initialSelectedType = applicationSettings.lastOpenedArtifactType,
                                onSelectedTypeChanged = onSelectedArtifactTypeChanged,
                                onNavigationRequestConsumed = { consumedSequence ->
                                    // 只清除调用方确认过的请求，避免较慢页面误删随后到达的新导航意图。
                                    if (artifactLibraryRequest?.sequence == consumedSequence) {
                                        artifactLibraryRequest = null
                                    }
                                },
                                onSyncRequested = { artifact ->
                                    requestedSyncArtifactId = artifact.id
                                    requestedSyncArtifactType = artifact.type
                                    requestedSyncProjectId = null
                                    navigateTo(AppPage.SYNC)
                                },
                                onProjectSkillSyncRequested = { artifact, projectId ->
                                    requestedSyncArtifactId = artifact.id
                                    requestedSyncArtifactType = ArtifactType.SKILL
                                    requestedSyncProjectId = projectId
                                    navigateTo(AppPage.SYNC)
                                },
                            )
                        }

                        AppPage.SYNC -> CompactWorkPage {
                            SyncCenterV2Screen(
                                skillPlanningService = syncPlanningService,
                                skillExecutionService = syncExecutionService,
                                mcpPlanningService = mcpSyncPlanningService,
                                mcpExecutionService = mcpSyncExecutionService,
                                rulePlanningService = ruleSyncPlanningService,
                                ruleExecutionService = ruleSyncExecutionService,
                                projectWorkspaceService = projectWorkspaceService,
                                centralUserSyncService = centralUserConfigurationSyncService,
                                // 项目计划确认前只读扫描用户配置，用于默认取消重复项目级目标的勾选；
                                // 扫描服务不写用户目录，也不会替代三类执行器的实时安全复核。
                                userEnvironmentDiscoveryService = userEnvironmentDiscoveryService,
                                deploymentStatusService = deploymentStatusService,
                                onProjectScanCacheChanged = ::notifyProjectScanCacheChanged,
                                initialSnapshot = refreshedSyncCenterSnapshot,
                                // 同步中心由保留宿主常驻；显式传入激活状态，确保从制品库或其它页面返回时
                                // 重新读取最新中央制品，而不是继续展示首次进入时的快照。
                                isActive = selectedPage == AppPage.SYNC && pageContentActive,
                                requestedArtifactId = requestedSyncArtifactId,
                                requestedArtifactType = requestedSyncArtifactType,
                                requestedProjectId = requestedSyncProjectId,
                                initialSelectedTab = applicationSettings.lastOpenedSyncCenterTab,
                                onSelectedTabChanged = onSelectedSyncCenterTabChanged,
                                onArtifactRequestConsumed = {
                                    requestedSyncArtifactId = null
                                    requestedSyncArtifactType = null
                                    requestedSyncProjectId = null
                                },
                            )
                        }

                        AppPage.OPERATIONS -> CompactWorkPage {
                            OperationLogScreen(
                                operationsService = operationsDashboardService,
                                // 页面虽由 RetainedContentHost 保留，但离开时必须关闭覆盖抽屉并跳过零尺寸布局。
                                isActive = selectedPage == AppPage.OPERATIONS && pageContentActive,
                            )
                        }

                        AppPage.SETTINGS -> ApplicationSettingsScreen(
                            settings = applicationSettings,
                            service = applicationSettingsService,
                            historyCleanupService = applicationHistoryCleanupService,
                            operationsService = operationsDashboardService,
                            updateService = applicationUpdateService,
                            updateResult = applicationUpdateResult,
                            isUpdateChecking = isApplicationUpdateChecking,
                            onUpdateCheckRequested = ::requestApplicationUpdateCheck,
                            isIgnoringUpdate = isIgnoringApplicationUpdate,
                            onUpdateIndicatorClicked = ::showApplicationUpdateDialog,
                            isActive = selectedPage == AppPage.SETTINGS,
                            onSettingsChanged = onApplicationSettingsChanged,
                            onExitRequested = onExitRequested,
                        )
                    }
                }
            }
        }

        if (sessionDataRefreshState == SessionDataRefreshState.RUNNING) {
            SessionRefreshOverlay()
        }

        sessionDataRefreshWarning?.let { warning ->
            AlertDialog(
                onDismissRequest = { sessionDataRefreshWarning = null },
                title = { Text("数据刷新未完全完成") },
                text = { Text(warning) },
                confirmButton = {
                    TextButton(onClick = { sessionDataRefreshWarning = null }) { Text("知道了") }
                },
            )
        }

        if (applicationUpdateDialogVisible) {
            ChangelogDialog(
                updateService = applicationUpdateService,
                updateResult = applicationUpdateResult,
                isUpdateChecking = isApplicationUpdateChecking,
                onUpdateCheckRequested = ::requestApplicationUpdateCheck,
                ignoredVersion = applicationSettings.ignoredApplicationUpdateVersion,
                isIgnoringUpdate = isIgnoringApplicationUpdate,
                ignoreUpdateError = applicationUpdateIgnoreError,
                onIgnoreUpdateRequested = ::ignoreApplicationUpdate,
                onDismiss = { applicationUpdateDialogVisible = false },
            )
        }
    }
}

/**
 * 应用启动统一刷新时覆盖主窗口的半透明阻断层。
 *
 * 遮罩保留上次打开页面的空间上下文，同时消费全部点击，避免项目缓存和同步状态只完成一部分时继续
 * 操作。中央卡片使用不透明 Surface 保证进度文案可读；刷新由根组件协程驱动，本组件不执行 IO。
 */
@Composable
private fun SessionRefreshOverlay() {
    val blockingInteractionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.24f))
            // 空点击处理器专门消费遮罩事件；刷新期间不允许点击半透明背景中的导航或业务按钮。
            .clickable(
                interactionSource = blockingInteractionSource,
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.width(420.dp),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BorderColor),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 10.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                Text("正在刷新，请稍后。。。", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(
                    "正在扫描项目、对账中央制品并检查同步状态，完成后当前界面将自动恢复操作。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

/**
 * 汇总首次刷新中的非致命问题和区域级失败。
 *
 * @param result 应用层两个隔离刷新区域的结果，不包含文件正文或密钥。
 * @param syncCenterFailure 三类同步状态预检查的可选安全错误；失败时同步中心仍可加载元数据并显示
 * “待检查”，不会阻止当前页面恢复操作。
 * @return 全部成功时为 `null`；否则返回适合确认框展示的简短风险提示。失败部分继续保留刷新前
 * 数据，避免在无法证明现场状态时清空缓存或猜测删除中央制品。
 */
internal fun startupRefreshWarningMessage(
    result: ApplicationStartupRefreshResult,
    syncCenterFailure: String? = null,
): String? {
    val summaries = buildList {
        result.projectRefresh?.issues?.takeIf { issues -> issues.isNotEmpty() }?.let { issues ->
            add("${issues.size} 个项目刷新失败")
        }
        result.centralSkillRefresh?.issues?.takeIf { issues -> issues.isNotEmpty() }?.let { issues ->
            add("中央 Skill 目录有 ${issues.size} 个问题")
        }
        result.failures.forEach { failure ->
            add("${failure.area.displayName}：${failure.message}")
        }
        syncCenterFailure?.let { message ->
            // 规划器错误已经脱敏；仍限制长度，避免损坏配置把确认框撑成无界文本。
            add("同步中心状态检查：${message.take(512)}")
        }
    }
    return summaries.takeIf { problems -> problems.isNotEmpty() }?.let { problems ->
        "${problems.joinToString("；")}。未能刷新的部分已保留原数据，请在对应页面修复后手动重试。"
    }
}

/**
 * 左侧导航栏：纯展示 + 点击回调，本身不持有任何业务状态。
 *
 * @param selectedPage 当前选中页面，用于高亮对应导航项。
 * @param hasUpdateAvailable 是否已确认存在更高的 GitHub 正式版；仅用于“设置”项右侧感叹号。
 * @param onUpdateIndicatorClicked 用户点击感叹号时打开共享更新日志弹窗的回调。
 * @param onPageSelected 用户点击某个导航项时的回调；具体“切换页面”的状态变更由调用方
 * （[AiSyncApp]）负责，Sidebar 只负责上报“用户点了哪个页面”。
 */
@Composable
private fun Sidebar(
    selectedPage: AppPage,
    hasUpdateAvailable: Boolean,
    onUpdateIndicatorClicked: () -> Unit,
    onPageSelected: (AppPage) -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(220.dp)
            .fillMaxHeight()
            .border(width = 1.dp, color = BorderColor),
        color = SidebarBackground,
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "AI Sync Tool",
                // 品牌标题与目录选中项共用当前主题主色，用户在新版设置保存后可即时切换。
                color = MaterialTheme.colorScheme.primary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            )

            Spacer(Modifier.height(18.dp))

            AppPage.entries.forEach { page ->
                val selected = page == selectedPage
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .background(
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            shape = RoundedCornerShape(8.dp),
                        )
                        .clickable { onPageSelected(page) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = sidebarIcon(page),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Text(
                        text = page.title,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    if (page == AppPage.SETTINGS && hasUpdateAvailable) {
                        Spacer(Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .semantics {
                                    contentDescription = "发现新版本，点击查看更新日志"
                                }
                                .clickable(onClick = onUpdateIndicatorClicked),
                            contentAlignment = Alignment.Center,
                        ) {
                            Badge(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ) {
                                Text("!", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 返回一级页面在侧栏中使用的稳定线性图标。
 *
 * 图标只辅助识别，页面中文标题仍是无障碍与导航语义的权威来源，因此 [Icon] 不重复朗读
 * contentDescription。新增一级页面时必须在此显式选择图标，避免默认图标误导功能含义。
 *
 * @param page 需要展示在侧栏中的一级页面。
 * @return 与页面职责对应的 Material 线性图标。
 */
private fun sidebarIcon(page: AppPage): ImageVector = when (page) {
    AppPage.GUIDE -> Icons.AutoMirrored.Outlined.MenuBook
    AppPage.PROJECTS -> Icons.Outlined.Folder
    AppPage.ARTIFACTS -> Icons.Outlined.Inventory2
    AppPage.SYNC -> Icons.AutoMirrored.Outlined.CompareArrows
    AppPage.OPERATIONS -> Icons.AutoMirrored.Outlined.ListAlt
    AppPage.SETTINGS -> Icons.Outlined.Settings
}

/**
 * 展示当前页面标题和产品能力摘要。
 *
 * 页头不展示 CLI 连接占位状态；真实的 CLI 可用性、登录与模型目录只在用户显式进入“增强识别”
 * 并启用 AI 辅助后检测，避免把尚未执行的检测误报成 Codex/Cursor/Claude 异常。
 *
 * @param selectedPage 当前导航页面，用于渲染标题。
 */
@Composable
private fun Header(selectedPage: AppPage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(
                text = selectedPage.title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (selectedPage == AppPage.GUIDE) {
                    "了解核心概念，掌握安全同步流程"
                } else {
                    "Skill、MCP、Rule 多项目配置管理"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

    }
}
