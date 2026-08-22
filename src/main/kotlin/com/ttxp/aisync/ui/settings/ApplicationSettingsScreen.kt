package com.ttxp.aisync.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.ApplicationSettingsService
import com.ttxp.aisync.application.ApplicationHistoryCleanupPreview
import com.ttxp.aisync.application.ApplicationHistoryCleanupMode
import com.ttxp.aisync.application.ApplicationHistoryCleanupRequest
import com.ttxp.aisync.application.ApplicationHistoryCleanupService
import com.ttxp.aisync.application.DEFAULT_HISTORY_RETENTION_DAYS
import com.ttxp.aisync.application.MAX_HISTORY_RETENTION_DAYS
import com.ttxp.aisync.application.MIN_HISTORY_RETENTION_DAYS
import com.ttxp.aisync.application.ApplicationUpdateService
import com.ttxp.aisync.application.DiagnosticStorageLocation
import com.ttxp.aisync.application.OperationsDashboardService
import com.ttxp.aisync.domain.AppColorPreset
import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.ApplicationSettingsUpdateResult
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.TextScalePolicy
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.ui.theme.AppTextSize
import com.ttxp.aisync.ui.update.ApplicationUpdatePanel
import com.ttxp.aisync.ui.update.shouldNotifyApplicationUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import com.ttxp.aisync.ui.components.NativeDirectoryChooser
import kotlin.math.roundToInt

private val SettingsBorder = Color(0xFFE2E8F0)
private val SettingsSuccess = Color(0xFF15803D)
private val SettingsWarningBackground = Color(0xFFFFF7E6)
private val SettingsWarningText = Color(0xFF9A5B0A)

/**
 * 新版设置页。
 *
 * 页面展示当前进程实际使用的全部排障目录，并允许选择下次启动使用的应用数据根。数据根切换只
 * 保存启动定位指针，不迁移或删除 SQLite、Revision、备份等旧数据；中央 Skill 工作目录及其它
 * 派生位置仍保持只读。设置页还承接旧备份页的恢复关注项，但恢复仍只经
 * [OperationsDashboardService] 调用三类既有恢复器。
 *
 * @param settings 当前已持久化且正在显示的设置。
 * @param service 设置读取、校验和保存应用服务。
 * @param historyCleanupService 只清理稳定终态操作日志及其独占备份的封闭应用服务。
 * @param operationsService 恢复关注项查询和受约束恢复编排服务。
 * @param updateService 只读检查公开 GitHub 正式 Release 的应用服务，不下载或安装 MSI。
 * @param updateResult 当前进程共享的最近一次启动或手动更新检查结果。
 * @param isUpdateChecking 是否已有更新检查正在执行，用于禁用重复请求。
 * @param onUpdateCheckRequested 用户主动重新检查时的根组件回调。
 * @param isIgnoringUpdate 是否正在原子保存被忽略版本，用于防止重复操作。
 * @param onUpdateIndicatorClicked 用户点击标题感叹号时打开共享更新日志弹窗的回调。
 * @param isActive 设置页当前是否为可见一级页面。页面被保留但隐藏时必须释放非业务浮层状态，避免
 * 窗口级 Popup 在 0×0 页面之外继续参与命中测试。
 * @param onSettingsChanged 外观、数据根或 Skill 目标策略保存成功后的根状态回调。
 * @param onExitRequested 数据根或 Skill 目标策略变更成功后由不可取消确认框触发的应用退出回调。
 */
@Composable
fun ApplicationSettingsScreen(
    settings: ApplicationSettings,
    service: ApplicationSettingsService,
    historyCleanupService: ApplicationHistoryCleanupService,
    operationsService: OperationsDashboardService,
    updateService: ApplicationUpdateService,
    updateResult: ApplicationUpdateCheckResult?,
    isUpdateChecking: Boolean,
    onUpdateCheckRequested: () -> Unit,
    isIgnoringUpdate: Boolean,
    onUpdateIndicatorClicked: () -> Unit,
    isActive: Boolean = true,
    onSettingsChanged: (ApplicationSettings) -> Unit,
    onExitRequested: () -> Unit,
) {
    // 数据根和工具项目 Skill 根都属于显式保存草稿；选择时不立即修改启动指针、数据库或项目文件。
    var dataDirectory by remember { mutableStateOf(settings.dataDirectory ?: AppPaths.dataDirectory()) }
    var codexSkillDirectory by remember { mutableStateOf(settings.codexSkillDirectory) }
    var cursorSkillDirectory by remember { mutableStateOf(settings.cursorSkillDirectory) }
    // 项目级 Rule 只有 Codex Guidance 根可修改；Cursor 另开放用户级插件末级名称而非任意路径。
    var codexRuleDirectory by remember { mutableStateOf(settings.codexRuleDirectory) }
    // Cursor 用户级 Rule 允许修改固定父目录下的插件名；实际路径仍由应用层协议安全拼接。
    var cursorUserRulePluginName by remember { mutableStateOf(settings.cursorUserRulePluginName) }
    // 代理地址属于显式保存草稿；空白表示不强制代理，后续请求自动尝试环境变量和系统代理。
    var proxyUrl by remember { mutableStateOf(settings.proxyUrl.orEmpty()) }
    var proxyTipsExpanded by remember { mutableStateOf(false) }
    // 三类协议分别维护展开状态，用户可就近查看跨工具兼容关系，不把大段说明常驻在设置页。
    var skillTipsExpanded by remember { mutableStateOf(false) }
    var ruleTipsExpanded by remember { mutableStateOf(false) }
    var mcpTipsExpanded by remember { mutableStateOf(false) }
    var textScalePercent by remember { mutableStateOf(settings.textScalePercent) }
    /*
     * Slider 的手势回调可能跨越一次根主题重组：拖动会立即更新根主题，而松手事件仍可能来自
     * 重组前的控件实例。单独保留稳定的最终值容器，确保松手保存的是刚刚预览的百分比，
     * 而不是手势开始时闭包捕获的旧值。
     */
    val pendingTextScalePercent = remember { mutableIntStateOf(settings.textScalePercent) }
    var colorPreset by remember { mutableStateOf(settings.colorPreset) }
    var isSaving by remember { mutableStateOf(false) }
    var appearanceSaveRevision by remember { mutableStateOf(0L) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<ApplicationSettings?>(null) }
    var restartResult by remember { mutableStateOf<ApplicationSettingsUpdateResult?>(null) }
    // 默认只展示最常用的数据根；其它诊断位置由用户显式展开，减少设置页首屏信息密度。
    var storageLocationsExpanded by remember { mutableStateOf(false) }
    var openingStorageLocation by remember { mutableStateOf<DiagnosticStorageLocation?>(null) }
    var isChoosingDataDirectory by remember { mutableStateOf(false) }
    // 清理必须先实时预览再二次确认；执行期间禁用入口，防止两次清理竞争移动同一批次目录。
    var isInspectingHistory by remember { mutableStateOf(false) }
    var isClearingHistory by remember { mutableStateOf(false) }
    var historyCleanupPreview by remember { mutableStateOf<ApplicationHistoryCleanupPreview?>(null) }
    var historyCleanupMode by remember { mutableStateOf(ApplicationHistoryCleanupMode.BEFORE_DAYS) }
    var historyRetentionDays by remember { mutableStateOf(DEFAULT_HISTORY_RETENTION_DAYS.toString()) }
    val scope = rememberCoroutineScope()
    /*
     * 外观自动保存和“保存设置”最终都写同一个启动设置文件，必须共享同一把互斥锁。若分别串行化，
     * 用户快速调整颜色后立即保存代理时，两份完整 ApplicationSettings 可能按相反顺序落盘，使后
     * 完成的旧快照覆盖新代理或新外观。
     */
    val settingsSaveMutex = remember { Mutex() }

    LaunchedEffect(isActive) {
        if (!isActive) {
            /*
             * RetainedContentHost 只移除隐藏页面的布局和普通命中区域，Tooltip/Popup 属于独立窗口层；
             * 离开设置页时主动收起纯说明状态，防止其生命周期越过页面导航。保存结果和必须重启的
             * 业务状态不能在这里清除，否则会掩盖已经成功提交的设置变更。
             */
            proxyTipsExpanded = false
            skillTipsExpanded = false
            ruleTipsExpanded = false
            mcpTipsExpanded = false
        }
    }

    /**
     * 即时预览并按点击顺序持久化外观。
     *
     * 滑杆拖动过程由调用方只更新预览，松开时调用本方法保存最终整数百分比。根主题先接收乐观状态，
         * 后台保存与显式设置保存共用 Mutex。进入锁后重新读取最新持久化设置并只替换外观字段，避免
         * 这个自动保存任务携带旧代理或旧目录覆盖其它设置。只有最新 revision 才允许真正写入、更新
         * 提示或在失败时回退，过期任务不会把磁盘和界面改回旧值。
     */
    fun applyAppearance(nextTextScalePercent: Int, nextColorPreset: AppColorPreset) {
        require(TextScalePolicy.isSupported(nextTextScalePercent)) {
            "文字大小超出滑杆范围：$nextTextScalePercent%"
        }
        pendingTextScalePercent.intValue = nextTextScalePercent
        textScalePercent = nextTextScalePercent
        colorPreset = nextColorPreset
        val optimistic = settings.copy(
            textScalePercent = nextTextScalePercent,
            colorPreset = nextColorPreset,
        )
        appearanceSaveRevision += 1
        val revision = appearanceSaveRevision
        onSettingsChanged(optimistic)
        scope.launch {
            runCatching {
                settingsSaveMutex.withLock {
                    if (revision != appearanceSaveRevision) {
                        // 用户已产生更新的外观选择时跳过本次旧快照，禁止它排队后反向覆盖磁盘。
                        return@withLock null
                    }
                    withContext(Dispatchers.IO) {
                        val latestPersisted = service.load()
                        service.save(
                            latestPersisted.copy(
                                textScalePercent = nextTextScalePercent,
                                colorPreset = nextColorPreset,
                            ),
                        )
                    }
                }
            }.onSuccess { result ->
                if (revision == appearanceSaveRevision && result != null) {
                    /*
                     * 使用应用服务返回的合并后完整设置回填根状态；若显式代理保存先完成，这里仍会
                     * 保留其最新值，正常退出时不会再用外观任务启动前的旧代理覆盖设置文件。
                     */
                    onSettingsChanged(result.settings)
                    statusMessage = "外观设置已自动保存并立即生效。"
                    errorMessage = null
                }
            }.onFailure { error ->
                if (revision == appearanceSaveRevision) {
                    val persisted = runCatching { withContext(Dispatchers.IO) { service.load() } }
                        .getOrElse { settings }
                    textScalePercent = persisted.textScalePercent
                    colorPreset = persisted.colorPreset
                    onSettingsChanged(persisted)
                    errorMessage = error.message ?: "外观设置保存失败，已恢复上次设置。"
                }
            }
        }
    }

    /**
     * 构建可保存设置。
     *
     * 用户没有切换当前数据根时保留原始 `null` 默认语义，避免仅保存外观或 Skill 目标便把默认路径
     * 固化成某台机器的绝对路径；选择其它目录时才写入规范化绝对路径。中央 Skill 根仍保持原值。
     */
    fun buildRequestedSettings(): ApplicationSettings = settings.copy(
        dataDirectory = if (dataDirectory == AppPaths.dataDirectory()) settings.dataDirectory else dataDirectory,
        codexSkillDirectory = codexSkillDirectory,
        cursorSkillDirectory = cursorSkillDirectory,
        codexRuleDirectory = codexRuleDirectory,
        cursorUserRulePluginName = cursorUserRulePluginName,
        proxyUrl = proxyUrl.trim().ifEmpty { null },
        textScalePercent = textScalePercent,
        colorPreset = colorPreset,
    )

    /** 真正保存动作在 IO 调度器执行；订阅目标协调和原子设置写入不得阻塞 Compose 事件线程。 */
    fun save(requested: ApplicationSettings) {
        if (isSaving) return
        /*
         * 点击回调内立即置忙，不能等 launch 获得 UI 调度机会后再禁用外观控件；这样快速双击或紧接
         * 着调整颜色/字号也不会在显式保存快照之后插入未协调的写入。
         */
        isSaving = true
        scope.launch {
            errorMessage = null
            statusMessage = null
            runCatching {
                settingsSaveMutex.withLock {
                    withContext(Dispatchers.IO) { service.save(requested) }
                }
            }
                .onSuccess { result ->
                    onSettingsChanged(result.settings)
                    if (result.restartRequired) {
                        restartResult = result
                    } else {
                        statusMessage = "设置已保存；代理配置对后续网络请求立即生效。"
                    }
                }
                .onFailure { error ->
                    errorMessage = error.message ?: "设置保存失败。"
                }
            isSaving = false
        }
    }

    /**
     * 在 IO 调度器打开封闭枚举对应的文件夹。精确目标尚未创建时，服务只打开最近的已存在祖先，
     * 页面会明确提示这一差异，禁止为了“打开”按钮静默创建目录。
     */
    fun openStorageLocation(location: DiagnosticStorageLocation, label: String) {
        if (openingStorageLocation != null) return
        scope.launch {
            openingStorageLocation = location
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    operationsService.openDiagnosticStorageLocation(location)
                }
            }.onSuccess { result ->
                statusMessage = if (result.requestedPathExists) {
                    "已打开$label：${result.openedDirectory}"
                } else {
                    "${label}尚未创建，已打开最近的上级目录：${result.openedDirectory}"
                }
            }.onFailure { error ->
                errorMessage = error.message ?: "打开${label}失败。"
            }
            openingStorageLocation = null
        }
    }

    /**
     * 在 IO 线程读取当前终态历史范围，成功后才显示不可逆确认框。
     *
     * 预览不缓存到 SQLite；用户确认时服务会重新固定候选 ID，因此预览期间新完成的作业不会被本次
     * 清理意外带走，只会留到下一次操作。
     */
    fun inspectHistoryCleanup() {
        if (isInspectingHistory || isClearingHistory) return
        val days = historyRetentionDays.toIntOrNull()
        if (historyCleanupMode == ApplicationHistoryCleanupMode.BEFORE_DAYS &&
            (days == null || days !in MIN_HISTORY_RETENTION_DAYS..MAX_HISTORY_RETENTION_DAYS)
        ) {
            errorMessage = "请输入 $MIN_HISTORY_RETENTION_DAYS 到 $MAX_HISTORY_RETENTION_DAYS 之间的保留天数。"
            return
        }
        val request = ApplicationHistoryCleanupRequest(
            mode = historyCleanupMode,
            retentionDays = days ?: DEFAULT_HISTORY_RETENTION_DAYS,
        )
        isInspectingHistory = true
        scope.launch {
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { historyCleanupService.preview(request) } }
                .onSuccess { historyCleanupPreview = it }
                .onFailure { error -> errorMessage = error.message ?: "无法读取可清理的历史信息。" }
            isInspectingHistory = false
        }
    }

    /** 用户已阅读精确范围后执行清理，并用实际结果而不是旧预览生成反馈。 */
    fun clearHistory() {
        if (isClearingHistory) return
        val request = requireNotNull(historyCleanupPreview) { "清理历史前必须先完成实时预览" }.request
        historyCleanupPreview = null
        isClearingHistory = true
        scope.launch {
            errorMessage = null
            statusMessage = null
            runCatching { withContext(Dispatchers.IO) { historyCleanupService.clear(request) } }
                .onSuccess { result ->
                    val removalAuditCount = result.mcpRemovalAuditCount + result.skillRemovalAuditCount
                    val userConfigurationSyncAuditCount =
                        result.userSkillSyncAuditCount + result.userMcpSyncAuditCount + result.userRuleSyncAuditCount
                    statusMessage = buildString {
                        if (result.request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                            append("已清空 ${result.backupBatchCount} 个可安全删除的备份批次；")
                            append(
                                "保留 ${result.syncJobCount} 个项目同步作业、$userConfigurationSyncAuditCount 条用户级 Skill/MCP/Rule 同步审计" +
                                    "和 $removalAuditCount 条移除审计，",
                            )
                            append("并撤销其备份文件夹及历史回滚资格；")
                        } else {
                            append("已清空 ${result.syncJobCount} 个同步作业、${result.syncExecutionCount} 条逐项操作日志、")
                            append(
                                "$userConfigurationSyncAuditCount 条用户级 Skill/MCP/Rule 同步审计、$removalAuditCount 条移除审计" +
                                    "和 ${result.backupBatchCount} 个备份批次；",
                            )
                        }
                        append("实际释放 ${formatStorageSize(result.backupBytesReclaimed + result.databaseBytesReclaimed)}。")
                        if (result.protectedRecordCount > 0) {
                            append(" 已保留 ${result.protectedRecordCount} 条处理中或待恢复记录。")
                        }
                        if (result.dateRetainedRecordCount > 0) {
                            append(" 已按日期保留 ${result.dateRetainedRecordCount} 条较新记录。")
                        }
                    }
                    if (result.warnings.isNotEmpty()) errorMessage = result.warnings.joinToString("\n")
                }
                .onFailure { error -> errorMessage = error.message ?: "历史信息清理失败。" }
            isClearingHistory = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val shouldNotifyUpdate = shouldNotifyApplicationUpdate(
            result = updateResult,
            ignoredVersion = settings.ignoredApplicationUpdateVersion,
        )
        SettingsSection(
            title = "应用更新",
            description = "应用启动时后台检查公开 GitHub 仓库的最新正式版本；也可手动重试并打开 MSI 下载或发布页。",
            titleAction = if (shouldNotifyUpdate) {
                {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .semantics {
                                contentDescription = "发现新版本，点击查看更新日志"
                            }
                            .clickable(onClick = onUpdateIndicatorClicked),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            modifier = Modifier.size(18.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ) {
                            // 图标按自身几何中心绘制，避免文本“!”的字体基线让圆点看起来偏离标题中线。
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.PriorityHigh,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                null
            },
        ) {
            ApplicationUpdatePanel(
                service = updateService,
                result = updateResult,
                isChecking = isUpdateChecking,
                onCheckRequested = onUpdateCheckRequested,
            )
        }

        SettingsSection(
            title = "存储位置",
            description = "应用数据目录可选择下次启动使用的文件夹；其它位置展示当前进程实际使用的路径。切换不会迁移或删除旧数据。",
        ) {
            StoragePathRow(
                label = "应用数据目录",
                supportingText = "SQLite、Revision 历史和同步备份的统一根目录。选择后需保存并重启；旧目录完整保留。",
                // “打开文件夹”解析的是当前进程位置，因此主值必须继续展示当前路径，不能冒充待生效草稿。
                value = AppPaths.dataDirectory().toString(),
                isOpening = openingStorageLocation == DiagnosticStorageLocation.DATA_DIRECTORY,
                onOpen = {
                    openStorageLocation(DiagnosticStorageLocation.DATA_DIRECTORY, "应用数据目录")
                },
                isChoosing = isChoosingDataDirectory,
                onChoose = {
                    if (!isSaving && !isChoosingDataDirectory) {
                        isChoosingDataDirectory = true
                        try {
                            chooseApplicationDataDirectory(dataDirectory)?.let { selected ->
                                dataDirectory = selected
                                statusMessage = if (selected == AppPaths.dataDirectory()) {
                                    "已选择当前应用数据目录。"
                                } else {
                                    "已选择新的应用数据目录；保存并重启后生效。"
                                }
                                errorMessage = null
                            }
                        } finally {
                            isChoosingDataDirectory = false
                        }
                    }
                },
            )
            if (dataDirectory != AppPaths.dataDirectory()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            "待保存的新目录：$dataDirectory",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "更多存储位置（8）",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { storageLocationsExpanded = !storageLocationsExpanded }) {
                    Text(if (storageLocationsExpanded) "收起" else "展开")
                }
            }
            if (storageLocationsExpanded) {
                StoragePathRow(
                    label = "启动设置文件",
                    supportingText = "记录应用数据根、Skill 目标策略和外观；固定在当前用户主目录，排查“启动后使用了哪套数据”时优先查看。",
                    value = ApplicationSettingsStore.defaultSettingsFile().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.STARTUP_SETTINGS_FILE,
                    onOpen = {
                        openStorageLocation(DiagnosticStorageLocation.STARTUP_SETTINGS_FILE, "启动设置文件")
                    },
                )
                StoragePathRow(
                    label = "SQLite 数据库",
                    supportingText = "项目登记、中央元数据、订阅、基线和同步作业日志。",
                    value = AppPaths.databasePath().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.DATABASE_FILE,
                    onOpen = { openStorageLocation(DiagnosticStorageLocation.DATABASE_FILE, "SQLite 数据库") },
                )
                StoragePathRow(
                    label = "用户级 Rule 状态",
                    supportingText = "Codex 用户清单与 Cursor ownership；不包含宿主实际加载的 Rule 正文。",
                    value = AppPaths.userRuleStateDirectory().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.USER_RULE_STATE_DIRECTORY,
                    onOpen = {
                        openStorageLocation(DiagnosticStorageLocation.USER_RULE_STATE_DIRECTORY, "用户级 Rule 状态")
                    },
                )
                StoragePathRow(
                    label = "项目级 Rule 状态",
                    supportingText = "按稳定项目 ID 隔离 manifest；项目 Rule、Guidance 和 AGENTS.md 正文仍位于项目目录。",
                    value = AppPaths.projectRuleStateDirectory().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.PROJECT_RULE_STATE_DIRECTORY,
                    onOpen = {
                        openStorageLocation(DiagnosticStorageLocation.PROJECT_RULE_STATE_DIRECTORY, "项目级 Rule 状态")
                    },
                )
                StoragePathRow(
                    label = "中央 Skill 目录",
                    supportingText = "允许人工投放 <skill-name>/SKILL.md 的中央平铺工作目录；可能独立于应用数据根。",
                    value = AppPaths.skillWorkingDirectory().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.SKILL_WORKING_DIRECTORY,
                    onOpen = {
                        openStorageLocation(DiagnosticStorageLocation.SKILL_WORKING_DIRECTORY, "中央 Skill 目录")
                    },
                )
                StoragePathRow(
                    label = "Revision 历史",
                    supportingText = "Skill、MCP、Rule 的不可变中央 Revision 根；排查中央版本或工作目录漂移时使用。",
                    value = AppPaths.registryHistoryDirectory().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.REGISTRY_HISTORY_DIRECTORY,
                    onOpen = {
                        openStorageLocation(DiagnosticStorageLocation.REGISTRY_HISTORY_DIRECTORY, "Revision 历史")
                    },
                )
                StoragePathRow(
                    label = "中央回收区",
                    supportingText = "中央制品移除及补偿流程保留的快照位置；界面不会自动恢复或清理其中内容。",
                    value = AppPaths.registryTrashDirectory().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.REGISTRY_TRASH_DIRECTORY,
                    onOpen = {
                        openStorageLocation(DiagnosticStorageLocation.REGISTRY_TRASH_DIRECTORY, "中央回收区")
                    },
                )
                StoragePathRow(
                    label = "同步备份",
                    supportingText = "执行前备份及恢复证据，内部继续按批次、作业和订阅分层。",
                    value = AppPaths.backupsDirectory().toString(),
                    isOpening = openingStorageLocation == DiagnosticStorageLocation.BACKUPS_DIRECTORY,
                    onOpen = { openStorageLocation(DiagnosticStorageLocation.BACKUPS_DIRECTORY, "同步备份") },
                )
                Surface(
                    color = SettingsWarningBackground,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "只有应用数据目录允许切换。切换只修改下次启动使用的定位指针，不会搬迁旧目录；不要手工混合复制 sync.db、Revision 或备份，以免破坏基线与恢复证据。",
                        color = SettingsWarningText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        RecoveryAttentionSection(operationsService = operationsService)

        SettingsSection(
            title = "历史信息",
            description = "可按保留天数清理历史、清空全部已完成历史，或只释放全部可安全删除的备份。",
        ) {
            Text("清理范围", style = MaterialTheme.typography.titleSmall)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ApplicationHistoryCleanupMode.entries.forEach { mode ->
                    HistoryCleanupModeOption(
                        mode = mode,
                        selected = historyCleanupMode == mode,
                        onClick = {
                            historyCleanupMode = mode
                            historyCleanupPreview = null
                            errorMessage = null
                        },
                        enabled = !isInspectingHistory && !isClearingHistory,
                    )
                }
            }
            if (historyCleanupMode == ApplicationHistoryCleanupMode.BEFORE_DAYS) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("保留期限", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "只清理早于该期限的已完成记录",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    "最近 ${historyRetentionDays.ifBlank { "—" }} 天",
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            HistoryRetentionDayPresets.forEach { days ->
                                FilterChip(
                                    selected = historyRetentionDays == days.toString(),
                                    onClick = {
                                        historyRetentionDays = days.toString()
                                        historyCleanupPreview = null
                                        errorMessage = null
                                    },
                                    label = { Text("$days 天") },
                                    enabled = !isInspectingHistory && !isClearingHistory,
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("自定义", style = MaterialTheme.typography.bodyMedium)
                            OutlinedTextField(
                                value = historyRetentionDays,
                                onValueChange = { value ->
                                    if (value.length <= 4 && value.all(Char::isDigit)) {
                                        historyRetentionDays = value
                                        historyCleanupPreview = null
                                        errorMessage = null
                                    }
                                },
                                modifier = Modifier.width(104.dp),
                                singleLine = true,
                                suffix = { Text("天") },
                                enabled = !isInspectingHistory && !isClearingHistory,
                            )
                            Text(
                                "可输入 1–3650",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                "处理中或待人工恢复的数据始终保留；中央 Revision、项目、订阅、同步基线和设置不会改变。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = ::inspectHistoryCleanup,
                    enabled = !isInspectingHistory && !isClearingHistory && !isSaving,
                ) {
                    Text(
                        when {
                            isInspectingHistory -> "正在统计…"
                            isClearingHistory -> "正在清空…"
                            else -> "预览清理范围"
                        },
                    )
                }
            }
        }

        SettingsSection(
            title = "网络代理",
            description = "为应用主动发出的 GitHub Skill 仓库和更新检查请求配置 HTTP 代理；留空时自动尝试其它代理来源。",
            // 隐藏页面不继续组合窗口级 Tooltip；返回设置页后重新创建干净的浮层状态。
            titleAction = if (isActive) {
                {
                    SettingsTipsButton(
                        tooltipText = "代理使用说明",
                        expanded = proxyTipsExpanded,
                        onClick = { proxyTipsExpanded = !proxyTipsExpanded },
                    )
                }
            } else {
                null
            },
        ) {
            OutlinedTextField(
                value = proxyUrl,
                onValueChange = { value ->
                    proxyUrl = value
                    statusMessage = null
                    errorMessage = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("HTTP 代理地址") },
                placeholder = { Text("http://127.0.0.1:7890", fontFamily = FontFamily.Monospace) },
                supportingText = {
                    Text("仅支持不含用户名和密码的 http://主机:端口；HTTPS 目标通过 CONNECT 隧道访问。")
                },
                singleLine = true,
                enabled = !isSaving && !isIgnoringUpdate,
            )
            if (proxyTipsExpanded) ProxyTipsPanel()
        }

        SettingsSection(
            title = "Skill 目标目录",
            description = "三种工具均展示完整项目级目标约定；Codex 和 Cursor 可选择主目录，Claude Code 固定使用官方标准目录。",
            titleAction = if (isActive) {
                {
                    SettingsTipsButton(
                        tooltipText = "Skill 跨工具兼容说明",
                        expanded = skillTipsExpanded,
                        onClick = { skillTipsExpanded = !skillTipsExpanded },
                    )
                }
            } else {
                null
            },
        ) {
            if (skillTipsExpanded) SkillCompatibilityTipsPanel()
            Text("Codex", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CodexSkillDirectory.entries.forEach { directory ->
                    FilterChip(
                        selected = codexSkillDirectory == directory,
                        onClick = {
                            codexSkillDirectory = directory
                            statusMessage = null
                        },
                        label = { Text(directory.displayName, fontFamily = FontFamily.Monospace) },
                        enabled = !isSaving,
                    )
                }
            }
            Text(
                "默认使用 .codex/skills。项目同步目标是“设置目录 + 项目中已存在的另一目录”；用户级补齐只创建设置目录中的缺失 Skill。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Cursor", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CursorSkillDirectory.entries.forEach { directory ->
                    FilterChip(
                        selected = cursorSkillDirectory == directory,
                        onClick = {
                            cursorSkillDirectory = directory
                            statusMessage = null
                        },
                        label = { Text(directory.displayName, fontFamily = FontFamily.Monospace) },
                        enabled = !isSaving,
                    )
                }
            }
            Text(
                "默认使用 .cursor/skills，也可选择共享的 .agents/skills。切换只影响后续目标，不移动或删除项目及用户目录中的现有 Skill。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ConfigurationPathRow(
                label = "Claude Code",
                value = ".claude/skills/<skill-name>",
                supportingText = "固定标准目录；Claude Code 当前不提供可由本工具安全切换的其它 Skill 主目录。",
            )
        }

        SettingsSection(
            title = "Rule 目标目录",
            description = "项目级目标与当前用户目标相互独立；可编辑项保存后按提示重启生效。",
            titleAction = if (isActive) {
                {
                    SettingsTipsButton(
                        tooltipText = "Rule 跨工具兼容说明",
                        expanded = ruleTipsExpanded,
                        onClick = { ruleTipsExpanded = !ruleTipsExpanded },
                    )
                }
            } else {
                null
            },
        ) {
            if (ruleTipsExpanded) RuleCompatibilityTipsPanel()
            RuleTargetGroupHeader(
                title = "项目级目标",
                description = "中央 Rule 同步到具体项目时使用的路径。",
            )
            RuleTargetConfigurationRow(
                tool = "Codex",
                value = codexRuleDirectory,
                targetDescription = "<目录>/<rule-name>.md；同时在项目 AGENTS.md 中维护受管引用。既有订阅保持原路径。",
                editable = true,
                inputLabel = "Guidance 项目相对目录",
                enabled = !isSaving && !isIgnoringUpdate,
                onValueChange = { value ->
                    codexRuleDirectory = value
                    statusMessage = null
                    errorMessage = null
                },
            )
            RuleTargetConfigurationRow(
                tool = "Cursor",
                value = ".cursor/rules/<rule-name>.mdc",
                targetDescription = "固定项目级 MDC 目录。",
            )
            RuleTargetConfigurationRow(
                tool = "Claude Code",
                value = ".claude/rules/<rule-name>.md",
                targetDescription = "固定模块化 Rule 目录；Claude Code 会递归发现 Markdown。",
            )
            HorizontalDivider(color = SettingsBorder.copy(alpha = 0.8f))
            RuleTargetGroupHeader(
                title = "当前用户目标",
                description = "同步中心选择“当前用户”时使用；这是一次性投放，不创建长期订阅。",
            )
            RuleTargetConfigurationRow(
                tool = "Cursor 插件",
                value = cursorUserRulePluginName,
                targetDescription = "固定父目录 ~/.cursor/plugins/local/；只允许小写字母、数字和单个短横线。旧插件不会迁移或删除。",
                editable = true,
                inputLabel = "插件名称",
                valuePrefix = "~/.cursor/plugins/local/",
                valueSuffix = "/",
                enabled = !isSaving && !isIgnoringUpdate,
                onValueChange = { value ->
                    cursorUserRulePluginName = value
                    statusMessage = null
                    errorMessage = null
                },
            )
            UserRuleSyncExplanationPanel(cursorUserRulePluginName)
        }

        SettingsSection(
            title = "MCP 配置文件",
            description = "记录三种工具进行项目级 MCP 局部同步时使用的共享配置文件。当前协议均为固定入口，只读展示。",
            titleAction = if (isActive) {
                {
                    SettingsTipsButton(
                        tooltipText = "MCP 跨工具格式说明",
                        expanded = mcpTipsExpanded,
                        onClick = { mcpTipsExpanded = !mcpTipsExpanded },
                    )
                }
            } else {
                null
            },
        ) {
            if (mcpTipsExpanded) McpCompatibilityTipsPanel()
            ConfigurationPathRow(
                label = "Codex",
                value = ".codex/config.toml",
                supportingText = "仅局部维护 [mcp_servers.<name>]，保留文件中的其它 Codex 设置。",
            )
            ConfigurationPathRow(
                label = "Cursor",
                value = ".cursor/mcp.json",
                supportingText = "仅局部维护 mcpServers 中的目标 Server。",
            )
            ConfigurationPathRow(
                label = "Claude Code",
                value = ".mcp.json",
                supportingText = "固定为项目根共享配置；不修改包含本机状态和认证信息的 ~/.claude.json。",
            )
        }

        SettingsSection(
            title = "文字与颜色",
            description = "字号拖动时立即预览、松开后自动保存；颜色点击后立即生效。所有页面统一应用同一比例，系统无障碍字号仍会叠加保留。",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("文字大小", style = MaterialTheme.typography.titleSmall)
                Text(
                    "$textScalePercent%",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                /*
                 * 80%–120% 围绕标准值对称，因此直接使用百分比作为 Slider 值即可让 100%
                 * 严格位于轨道中央；拖动产生的浮点值统一四舍五入为 1% 整数。
                 */
                value = textScalePercent.toFloat(),
                onValueChange = { rawPercent ->
                    val nextPercent = rawPercent.roundToInt()
                        .coerceIn(TextScalePolicy.MIN_PERCENT, TextScalePolicy.MAX_PERCENT)
                    if (nextPercent != textScalePercent) {
                        pendingTextScalePercent.intValue = nextPercent
                        textScalePercent = nextPercent
                        statusMessage = null
                        /*
                         * 拖动期间只更新根主题，不触发磁盘写入；否则一次拖动可能排队几十次原子保存。
                         * 目录草稿仍保存在本页面 remember 状态，不会被根设置对象重组覆盖。
                         */
                        onSettingsChanged(
                            settings.copy(
                                textScalePercent = nextPercent,
                                colorPreset = colorPreset,
                            ),
                        )
                    }
                },
                onValueChangeFinished = {
                    applyAppearance(pendingTextScalePercent.intValue, colorPreset)
                },
                valueRange = TextScalePolicy.MIN_PERCENT.toFloat()..TextScalePolicy.MAX_PERCENT.toFloat(),
                enabled = !isSaving,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${TextScalePolicy.MIN_PERCENT}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${TextScalePolicy.DEFAULT_PERCENT}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${TextScalePolicy.MAX_PERCENT}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
            Text("主题主色", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppColorPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = colorPreset == preset,
                        onClick = { applyAppearance(textScalePercent, preset) },
                        label = { Text(preset.displayName) },
                        enabled = !isSaving,
                    )
                }
            }
            TypographyPreview()
            Text(
                "字号规范：辅助信息 10sp、标签 11sp、正文 12sp、强调正文 14sp、区域标题 16sp、页面标题 24sp、展示数字 32sp。新增页面必须使用这些层级。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        statusMessage?.let { Text(it, color = SettingsSuccess, style = MaterialTheme.typography.bodyMedium) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Button(
                onClick = {
                    val requested = buildRequestedSettings()
                    val dataDirectoryChanged =
                        AppPaths.resolveDataDirectory(requested) != AppPaths.dataDirectory()
                    val targetStrategyChanged =
                        requested.codexSkillDirectory != AppPaths.codexSkillDirectory() ||
                            requested.cursorSkillDirectory != AppPaths.cursorSkillDirectory() ||
                            requested.codexRuleDirectory != AppPaths.codexRuleDirectory() ||
                            requested.cursorUserRulePluginName != AppPaths.cursorUserRulePluginName()
                    if (dataDirectoryChanged || targetStrategyChanged) pendingSave = requested else save(requested)
                },
                enabled = !isSaving && !isIgnoringUpdate,
            ) {
                Text(if (isSaving) "保存中…" else "保存设置")
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    pendingSave?.let { requested ->
        val changesDataDirectory = AppPaths.resolveDataDirectory(requested) != AppPaths.dataDirectory()
        val changesSkillTarget =
            requested.codexSkillDirectory != AppPaths.codexSkillDirectory() ||
                requested.cursorSkillDirectory != AppPaths.cursorSkillDirectory()
        val changesCodexRuleTarget = requested.codexRuleDirectory != AppPaths.codexRuleDirectory()
        val changesCursorUserRulePlugin =
            requested.cursorUserRulePluginName != AppPaths.cursorUserRulePluginName()
        AlertDialog(
            onDismissRequest = { if (!isSaving && !isIgnoringUpdate) pendingSave = null },
            title = { Text("确认保存并重启") },
            text = {
                Text(
                    buildString {
                        if (changesDataDirectory) {
                            append("应用数据目录将切换为 ${AppPaths.resolveDataDirectory(requested)}。")
                            append("旧目录中的 SQLite、Revision 和备份不会迁移或删除；新目录为空时会按全新数据目录初始化。")
                        }
                        if (changesSkillTarget) {
                            append("Codex 或 Cursor Skill 项目目录变化时会协调订阅绑定，但不会移动或删除项目文件。")
                        }
                        if (changesCodexRuleTarget) {
                            append("Codex Rule 目录将改为 ${requested.codexRuleDirectory}；只影响新建目标，既有订阅保持原路径。")
                        }
                        if (changesCursorUserRulePlugin) {
                            append("Cursor 用户级 Rule 插件将改为 ~/.cursor/plugins/local/${requested.cursorUserRulePluginName}/。")
                            append("旧插件目录不会迁移或删除；重启后的发现和同步只使用新名称。")
                        }
                        append("保存成功后应用必须关闭。请确认当前没有同步、刷新或导入任务正在执行。")
                    },
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingSave = null
                        save(requested)
                    },
                    enabled = !isSaving && !isIgnoringUpdate,
                ) { Text("保存并准备重启") }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingSave = null },
                    enabled = !isSaving && !isIgnoringUpdate,
                ) { Text("取消") }
            },
        )
    }

    historyCleanupPreview?.let { preview ->
        val removalAuditCount = preview.mcpRemovalAuditCount + preview.skillRemovalAuditCount
        val userConfigurationSyncAuditCount =
            preview.userSkillSyncAuditCount + preview.userMcpSyncAuditCount + preview.userRuleSyncAuditCount
        val cleanupScopeLabel = when (preview.request.mode) {
            ApplicationHistoryCleanupMode.BEFORE_DAYS -> "${preview.request.retentionDays} 天前"
            ApplicationHistoryCleanupMode.ALL_HISTORY -> "全部已完成历史"
            ApplicationHistoryCleanupMode.ALL_BACKUPS -> "全部可安全删除的备份"
        }
        AlertDialog(
            onDismissRequest = { if (!isClearingHistory) historyCleanupPreview = null },
            title = { Text(if (preview.hasClearableData) "确认清理" else "没有可清理的数据") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(cleanupScopeLabel, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "预计释放 ${formatStorageSize(preview.reclaimableBytes)}，完成后同时压缩 SQLite",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    CleanupPreviewGroup(
                        title = if (preview.request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) "将清除的备份" else "将永久删除",
                        lines = if (preview.request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                            listOf(
                                "${preview.backupBatchCount} 个备份批次",
                                "${preview.syncJobCount} 个项目同步作业、$userConfigurationSyncAuditCount 条用户级 Skill/MCP/Rule 同步审计、" +
                                    "$removalAuditCount 条移除审计的恢复入口",
                            )
                        } else {
                            listOf(
                                "${preview.syncJobCount} 个同步作业 · ${preview.syncExecutionCount} 条逐项日志",
                                "$userConfigurationSyncAuditCount 条用户级 Skill/MCP/Rule 同步审计",
                                "$removalAuditCount 条 Skill/MCP 移除审计",
                                "${preview.backupBatchCount} 个独占备份批次",
                            )
                        },
                        color = MaterialTheme.colorScheme.errorContainer,
                    )
                    CleanupPreviewGroup(
                        title = "将保留",
                        lines = buildList {
                            if (preview.request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                                add("操作日志正文仍可查看，但不能再打开备份或回滚")
                            }
                            if (preview.dateRetainedRecordCount > 0) {
                                add("最近 ${preview.request.retentionDays} 天内的 ${preview.dateRetainedRecordCount} 条终态记录")
                            }
                            if (preview.protectedRecordCount > 0) {
                                add("${preview.protectedRecordCount} 条处理中或待恢复记录及其备份")
                            }
                            add("中央 Revision、项目、订阅、同步基线和设置")
                        },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    if (preview.hasClearableData) {
                        Text(
                            "此操作不可撤销。",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                if (preview.hasClearableData) {
                    Button(onClick = ::clearHistory, enabled = !isClearingHistory) {
                        Text(if (isClearingHistory) "正在清空…" else "确认清空")
                    }
                } else {
                    Button(onClick = { historyCleanupPreview = null }) { Text("知道了") }
                }
            },
            dismissButton = if (preview.hasClearableData) {
                { TextButton(onClick = { historyCleanupPreview = null }) { Text("取消") } }
            } else {
                null
            },
        )
    }

    restartResult?.let { result ->
        val dataDirectoryChanged =
            AppPaths.resolveDataDirectory(result.settings) != AppPaths.dataDirectory()
        AlertDialog(
            // 路径与当前服务实例已经不再属于同一配置，禁止关闭弹窗继续操作。
            onDismissRequest = {},
            title = { Text("设置已保存") },
            text = {
                Text(
                    buildString {
                        if (dataDirectoryChanged) {
                            append("重新启动后将使用 ${AppPaths.resolveDataDirectory(result.settings)}。旧应用数据目录未迁移或删除。")
                        }
                        if (result.retargetedCodexSkillSubscriptionCount > 0) {
                            append("已协调 ${result.retargetedCodexSkillSubscriptionCount} 条 Codex Skill 物理目标绑定，项目目录未修改。")
                        }
                        if (result.retargetedCursorSkillSubscriptionCount > 0) {
                            append("已协调 ${result.retargetedCursorSkillSubscriptionCount} 条 Cursor Skill 物理目标绑定，项目目录未修改。")
                        }
                        if (result.settings.codexRuleDirectory != AppPaths.codexRuleDirectory()) {
                            append("新建 Codex Rule 将使用 ${result.settings.codexRuleDirectory}；既有订阅路径保持不变。")
                        }
                        if (result.settings.cursorUserRulePluginName != AppPaths.cursorUserRulePluginName()) {
                            append("Cursor 用户级 Rule 将使用 ~/.cursor/plugins/local/${result.settings.cursorUserRulePluginName}/；旧插件目录保持不变。")
                        }
                        append("应用现在需要关闭；请重新打开以使用新设置。")
                    },
                )
            },
            confirmButton = {
                Button(onClick = onExitRequested) { Text("退出应用") }
            },
        )
    }
}

/** 常用历史保留期限；按短期到长期排列，仍允许通过自定义输入覆盖。 */
private val HistoryRetentionDayPresets = listOf(7, 30, 90, 180, 365)

/**
 * 历史清理模式使用整行选择卡，避免三个长度差异明显的 FilterChip 挤在同一行。
 *
 * @param mode 封闭清理模式。
 * @param selected 当前是否选中，用于同步背景、边框和单选圆点。
 * @param onClick 用户选择回调，不执行预览或清理。
 * @param enabled 后台预览/清理期间为 false，防止界面选择与请求范围不一致。
 */
@Composable
private fun HistoryCleanupModeOption(
    mode: ApplicationHistoryCleanupMode,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
) {
    val description = when (mode) {
        ApplicationHistoryCleanupMode.BEFORE_DAYS -> "保留近期记录，只删除超过期限的日志和对应备份"
        ApplicationHistoryCleanupMode.ALL_HISTORY -> "删除全部已完成日志及其对应备份"
        ApplicationHistoryCleanupMode.ALL_BACKUPS -> "保留日志正文，只释放备份并关闭历史回滚"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.58f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else SettingsBorder,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(mode.displayName, style = MaterialTheme.typography.titleSmall)
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 确认窗口中的紧凑信息组，使用同色底板区分永久删除与安全保留。 */
@Composable
private fun CleanupPreviewGroup(title: String, lines: List<String>, color: Color) {
    Surface(color = color.copy(alpha = 0.52f), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            lines.forEach { line ->
                Text("• $line", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** 将字节数格式化为设置页易读空间值；始终保留原始整数以下的真实数量级，不宣称精确磁盘簇收益。 */
internal fun formatStorageSize(bytes: Long): String {
    require(bytes >= 0L) { "存储大小不能为负数" }
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unitIndex = -1
    do {
        value /= 1024.0
        unitIndex += 1
    } while (value >= 1024.0 && unitIndex < units.lastIndex)
    return "%.1f %s".format(java.util.Locale.ROOT, value, units[unitIndex])
}

/**
 * 设置卡片统一标题、说明、边框和内容间距，避免新版设置再次出现各区域字号不一致。
 */
@Composable
internal fun SettingsSection(
    title: String,
    description: String,
    titleAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, SettingsBorder),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                titleAction?.invoke()
            }
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

/**
 * 设置页三端协议路径的统一展示行。
 *
 * 固定标准路径使用等宽只读文本，避免“少一个配置”或误以为可以切换；只有产品明确支持的 Codex
 * Guidance 目录传入 [editable] 和 [onValueChange] 后才出现输入框。组件只维护草稿文本，不解析项目、
 * 不创建目录也不写文件；最终的相对路径安全校验统一由设置应用服务执行。
 *
 * @param label 工具展示名。
 * @param value 当前标准路径或可编辑目录草稿。
 * @param supportingText 路径能力、写入粒度和不可修改原因。
 * @param editable 是否允许编辑；默认只读。
 * @param enabled 可编辑时是否接受输入，保存过程中应为 `false`。
 * @param onValueChange 草稿更新回调；只读行必须保持 `null`。
 */
@Composable
private fun ConfigurationPathRow(
    label: String,
    value: String,
    supportingText: String,
    editable: Boolean = false,
    enabled: Boolean = true,
    onValueChange: ((String) -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        if (editable) {
            requireNotNull(onValueChange) { "可编辑配置路径必须提供更新回调" }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("项目相对目录") },
                placeholder = { Text(".codex/guidance", fontFamily = FontFamily.Monospace) },
                supportingText = { Text(supportingText) },
                singleLine = true,
                enabled = enabled,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            )
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(6.dp),
            ) {
                SelectionContainer {
                    Text(
                        value,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
            Text(
                supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 设置分区标题旁的统一 Tips 入口。
 *
 * 悬停文本由调用方说明当前 Tips 主题，点击只切换对应分区的内存展开状态；组件不读取配置文件、
 * 环境变量或项目内容，也不触发同步与网络请求。隐藏页面不组合该窗口级 Tooltip。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTipsButton(
    tooltipText: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(tooltipText, fontSize = 11.sp) } },
        state = rememberTooltipState(isPersistent = true),
    ) {
        Surface(
            modifier = Modifier.width(24.dp).height(24.dp).clickable(onClick = onClick),
            shape = RoundedCornerShape(12.dp),
            color = if (expanded) MaterialTheme.colorScheme.primaryContainer else Color(0xFFF1F5F9),
            border = BorderStroke(1.dp, SettingsBorder),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "?",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 代理优先级与安全边界说明。
 *
 * 内容只展示固定规则，不回显环境变量或系统代理的真实地址，避免代理凭据被界面截图或日志泄露。
 */
@Composable
private fun ProxyTipsPanel() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, SettingsBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text("代理选择优先级", style = MaterialTheme.typography.titleSmall)
            Text("1. 设置页保存的代理地址。", style = MaterialTheme.typography.bodySmall)
            Text("2. HTTPS_PROXY / HTTP_PROXY 环境变量；NO_PROXY 可按目标主机绕过。", style = MaterialTheme.typography.bodySmall)
            Text("3. JVM 启动时发现的 Windows 或其它操作系统代理。", style = MaterialTheme.typography.bodySmall)
            Text("4. 前三项均未配置时直连。", style = MaterialTheme.typography.bodySmall)
            Text(
                "更高优先级只要已配置就不会因连接失败而静默降级，避免请求在用户不知情时绕过代理。当前应用内代理用于 GitHub Skill 仓库下载；代理认证信息不支持保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 单条跨工具兼容关系。
 *
 * @property path 物理目录、指令文件或配置文件。
 * @property consumers 实际原生读取或兼容读取该路径的工具摘要。
 * @property detail 必须保留的限制、转换边界或产品当前行为。
 */
private data class CompatibilityTip(
    val path: String,
    val consumers: String,
    val detail: String,
)

/** Skill 设置区的跨工具路径说明；内容与项目/用户级三端对照文档保持一致。 */
@Composable
private fun SkillCompatibilityTipsPanel() {
    CompatibilityTipsPanel(
        title = "哪些 Skill 目录可以共用？",
        summary = "Cursor 的兼容范围最广：除自身目录外，也会读取 Codex 和 Claude Code 的常见 Skill 目录。",
        tips = listOf(
            CompatibilityTip(
                path = ".agents/skills",
                consumers = "Codex 原生 · Cursor 原生",
                detail = "当前最适合 Codex 与 Cursor 共用的物理目录；Claude Code 不把它作为原生项目 Skill 路径。",
            ),
            CompatibilityTip(
                path = ".cursor/skills",
                consumers = "Cursor 原生",
                detail = "Cursor 专属主目录，Codex 与 Claude Code 不会按各自标准自动读取。",
            ),
            CompatibilityTip(
                path = ".claude/skills",
                consumers = "Claude Code 原生 · Cursor 兼容",
                detail = "一个物理 Skill 可同时被 Claude Code 与 Cursor 发现，但 Claude 专属 frontmatter 不保证能在 Cursor 无损表达。",
            ),
            CompatibilityTip(
                path = ".codex/skills",
                consumers = "AI Sync Tool 兼容 Codex · Cursor 兼容",
                detail = "这是本工具现有 Codex 兼容路径；Codex 当前官方主路径是 .agents/skills，Claude Code 不原生读取。",
            ),
        ),
        notes = listOf(
            "“兼容读取”是目标工具的运行时能力，不代表设置切换时会复制、合并或删除其它目录。",
            "当前项目扫描仍按单工具物理归属建模；Cursor 能读取其它工具目录，不会自动产生第二条同步绑定。",
        ),
    )
}

/** Rule 目标设置内部的分组标题，把项目级配置与当前用户协议从视觉和语义上分开。 */
@Composable
private fun RuleTargetGroupHeader(title: String, description: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Rule 目标的统一横向配置行。
 *
 * 工具、目标和协议说明分别占用稳定列，避免旧版“工具在左、长路径漂到最右、说明另起一行”造成
 * 视线往返。可编辑行只维护 Compose 草稿，保存、路径校验和重启语义仍由设置应用服务负责。
 *
 * @param tool 工具或配置对象名称。
 * @param value 只读目标路径或可编辑名称草稿。
 * @param targetDescription 写入形态、固定边界或兼容说明。
 * @param editable 是否展示输入框；只读目标显示等宽路径表面。
 * @param inputLabel 可编辑输入框的准确字段标签，不复用项目目录文案。
 * @param valuePrefix 可编辑值在最终路径中的固定前缀，只用于预览，不进入草稿。
 * @param valueSuffix 可编辑值在最终路径中的固定后缀，只用于预览，不进入草稿。
 * @param enabled 保存或其它设置写入期间是否允许编辑。
 * @param onValueChange 草稿更新回调；可编辑行必须提供。
 */
@Composable
private fun RuleTargetConfigurationRow(
    tool: String,
    value: String,
    targetDescription: String,
    editable: Boolean = false,
    inputLabel: String = "目标",
    valuePrefix: String = "",
    valueSuffix: String = "",
    enabled: Boolean = true,
    onValueChange: ((String) -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.24f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, SettingsBorder.copy(alpha = 0.85f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.width(112.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(tool, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Surface(
                    color = if (editable) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        if (editable) "可编辑" else "固定协议",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (editable) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            Column(
                modifier = Modifier.weight(0.9f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (editable) {
                    requireNotNull(onValueChange) { "可编辑 Rule 目标必须提供更新回调" }
                    OutlinedTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(inputLabel) },
                        singleLine = true,
                        enabled = enabled,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    )
                    if (valuePrefix.isNotEmpty() || valueSuffix.isNotEmpty()) {
                        SelectionContainer {
                            Text(
                                "$valuePrefix$value$valueSuffix",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                } else {
                    SelectionContainer {
                        Text(
                            value,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Text(
                targetDescription,
                modifier = Modifier.weight(1.25f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Rule 设置区默认可见的用户级同步说明。
 *
 * 面板只展示固定产品语义，不读取用户目录，也不根据 CLI 是否安装猜测加载状态。三端使用对齐表格，
 * 便于横向比较真实路径与生效条件；Cursor 路径实时反映上方插件名称草稿。
 *
 * @param cursorUserRulePluginName 当前设置草稿中的插件名；仅用于展示固定父目录下的最终目标预览。
 */
@Composable
private fun UserRuleSyncExplanationPanel(cursorUserRulePluginName: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, SettingsBorder.copy(alpha = 0.8f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                "中央 ACTIVE Rule 按目标工具独立渲染；确认执行后才会备份、安全写入并记录操作日志。" +
                    "Codex 用户清单与 Cursor ownership 统一保存在 <应用数据目录>/state/user-rules/，" +
                    "项目 manifest 按项目 ID 保存在 <应用数据目录>/state/project-rules/；" +
                    "宿主和项目目录不再生成应用私有的 .ai-sync-tool 文件夹。",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = SettingsBorder.copy(alpha = 0.8f))
            UserRuleProtocolTipRow(
                tool = "Codex",
                path = "~/.codex/guidance/<rule-name>.md",
                detail = "维护当前生效的 AGENTS 引用；通常从新任务开始使用最新规则。",
            )
            HorizontalDivider(color = SettingsBorder.copy(alpha = 0.65f))
            UserRuleProtocolTipRow(
                tool = "Cursor",
                path = "~/.cursor/plugins/local/$cursorUserRulePluginName/",
                detail = "本地插件 rules/*.mdc；不修改云端 User Rules，更新后可能需要 Reload Window。",
            )
            HorizontalDivider(color = SettingsBorder.copy(alpha = 0.65f))
            UserRuleProtocolTipRow(
                tool = "Claude Code",
                path = "~/.claude/rules/<rule-name>.md",
                detail = "模块化用户规则目录；不会整体覆盖 ~/.claude/CLAUDE.md。",
            )
            Surface(color = SettingsWarningBackground, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "中央 Rule 更新后，需要回到同步中心重新选择“当前用户”并确认执行。",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = SettingsWarningText,
                )
            }
        }
    }
}

/** 用户级 Rule 单个宿主的对齐协议行。 */
@Composable
private fun UserRuleProtocolTipRow(tool: String, path: String, detail: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            tool,
            modifier = Modifier.width(112.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        SelectionContainer {
            Text(
                path,
                modifier = Modifier.width(380.dp),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            detail,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Rule 设置区的项目级共享入口、工具专属格式和用户级边界说明。 */
@Composable
private fun RuleCompatibilityTipsPanel() {
    CompatibilityTipsPanel(
        title = "项目级与用户级 Rule 如何区分？",
        summary = "中央 Rule 可以投放到三端，但每个宿主使用自己的物理协议；路径相似不代表可以直接复制或共享加载状态。",
        tips = listOf(
            CompatibilityTip(
                path = "AGENTS.md",
                consumers = "Codex 原生 · Cursor 原生",
                detail = "两者都会按项目目录层级读取；Claude Code 只有在 CLAUDE.md 中使用 @AGENTS.md 显式导入后才会读取。",
            ),
            CompatibilityTip(
                path = ".cursor/rules/*.mdc",
                consumers = "Cursor 原生",
                detail = "包含 description、globs、alwaysApply 等 Cursor 语义，不能只改扩展名后交给其它工具。",
            ),
            CompatibilityTip(
                path = ".claude/rules/*.md",
                consumers = "Claude Code 原生",
                detail = "可使用 paths frontmatter；Codex 与 Cursor 不把它作为各自标准模块 Rule。",
            ),
            CompatibilityTip(
                path = ".codex/rules/*.rules",
                consumers = "Codex Execution Policy",
                detail = "这是命令执行审批策略，不是 Guidance Rule，也不能与 AGENTS.md 或 Markdown Rule 混用。",
            ),
        ),
        notes = listOf(
            "本工具的 Codex Guidance 正文通过 AGENTS.md 受管引用加载；自定义 Guidance 目录本身不是新的跨工具标准。",
            "中央可组合 Rule 会按目标工具分别渲染，原始工具专属字段无法无损转换时必须提示或阻断。",
            "Cursor 用户级目标是固定父目录下由设置选名的专属本地插件，不是云端 Customize User Rules；应用不会访问 Cursor 内部数据库或未公开云端接口。",
            "同步中心的“当前用户”是一次性安全投放，不等同于项目订阅；后续中央 Revision 变化需要重新生成并确认计划。",
        ),
    )
}

/** MCP 设置区的逻辑复用与物理文件隔离说明。 */
@Composable
private fun McpCompatibilityTipsPanel() {
    CompatibilityTipsPanel(
        title = "MCP Server 可共用，配置文件不可直接复制",
        summary = "同一个中央 MCP Server 可以投影到三种工具，但 TOML/JSON 宿主格式、作用域和信任机制不同。",
        tips = listOf(
            CompatibilityTip(
                path = ".codex/config.toml",
                consumers = "Codex 项目配置",
                detail = "MCP 与其它 Codex 设置共存；项目未受信任时项目 .codex 配置可能被忽略。",
            ),
            CompatibilityTip(
                path = ".cursor/mcp.json",
                consumers = "Cursor 项目配置",
                detail = "使用 Cursor JSON 方言；当前公开资料不足以安全推断用户级与项目级同名 Server 的合并规则。",
            ),
            CompatibilityTip(
                path = ".mcp.json",
                consumers = "Claude Code Project 作用域",
                detail = "项目共享但需要信任/Server 审批；Local 与 User 作用域位于 ~/.claude.json，不能整文件同步。",
            ),
        ),
        notes = listOf(
            "AI Sync Tool 始终按单个 Server 局部修改目标文件，保留其它 Server、宿主设置和未知字段。",
            "环境变量引用可跨工具投影，真实密钥值仍不得进入中央正文、Hash、项目配置或普通日志。",
        ),
    )
}

/**
 * 统一渲染一组三端路径兼容关系。
 *
 * 每行将物理路径与消费工具、限制并列展示，便于用户区分“同一路径被多个工具读取”和“中央制品可
 * 转换到多个专属文件”。该面板只使用固定说明文本，不探测本机安装或读取真实配置。
 */
@Composable
private fun CompatibilityTipsPanel(
    title: String,
    summary: String,
    tips: List<CompatibilityTip>,
    notes: List<String>,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, SettingsBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodySmall)
            tips.forEach { tip ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        tip.path,
                        modifier = Modifier.width(180.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(tip.consumers, style = MaterialTheme.typography.labelMedium)
                        Text(
                            tip.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            notes.forEach { note ->
                Text(
                    "• $note",
                    style = MaterialTheme.typography.bodySmall,
                    color = SettingsWarningText,
                )
            }
        }
    }
}

/**
 * 单个存储路径行。
 *
 * 路径使用等宽字体并允许文本选择；“打开文件夹”只上报用户意图，精确路径解析与存在性处理交给
 * 应用服务。只有应用数据根传入 [onChoose] 开放目录选择，其它派生路径保持只读；组件本身不会因
 * 渲染或选择创建缺失目录，也不会读取环境变量实际值。
 *
 * @param isOpening 当前行是否正在请求系统文件管理器，用于防止重复点击并展示进行中状态。
 * @param onOpen 用户点击打开文件夹后的回调；调用方必须经封闭诊断位置服务处理。
 * @param isChoosing 是否正在显示目录选择器；仅用于禁用重复选择并显示进行中状态。
 * @param onChoose 可选目录选择回调；为空时该行不展示修改入口。
 */
@Composable
private fun StoragePathRow(
    label: String,
    supportingText: String,
    value: String,
    isOpening: Boolean,
    onOpen: () -> Unit,
    isChoosing: Boolean = false,
    onChoose: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        Text(supportingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(6.dp),
            ) {
                SelectionContainer {
                    Text(
                        value,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
            OutlinedButton(onClick = onOpen, enabled = !isOpening) {
                Text(if (isOpening) "打开中…" else "打开文件夹")
            }
            onChoose?.let { choose ->
                OutlinedButton(onClick = choose, enabled = !isChoosing) {
                    Text(if (isChoosing) "选择中…" else "选择文件夹")
                }
            }
        }
    }
}

/**
 * 打开绑定当前主窗口的单目录选择器。
 *
 * 选择器只返回用户确认的既有目录，不创建、复制或删除任何内容。初始位置优先使用当前草稿；若草稿
 * 尚不存在，则回退到最近的既有父目录。通过当前活动 AWT 窗口建立 owner，避免系统选择器被主窗口
 * 遮挡或关闭后把焦点交给其它窗口。
 *
 * @param currentDirectory 当前设置页草稿中的应用数据目录，必须是规范化绝对路径。
 * @return 用户确认的规范化绝对目录；取消选择时返回 `null`。
 */
private fun chooseApplicationDataDirectory(currentDirectory: Path): Path? {
    val initialDirectory = generateSequence(currentDirectory.toAbsolutePath().normalize()) { path -> path.parent }
        .firstOrNull(Files::isDirectory)
    return NativeDirectoryChooser.chooseDirectory(
        title = "选择应用数据目录",
        initialDirectory = initialDirectory,
    )
}

/** 在设置页直接展示标准文字层级和当前主题主色，便于用户保存前判断可读性。 */
@Composable
private fun TypographyPreview() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text("页面标题", fontSize = AppTextSize.pageTitle, fontWeight = FontWeight.Bold)
            Text("区域标题", fontSize = AppTextSize.sectionTitle, fontWeight = FontWeight.SemiBold)
            Text("普通正文", fontSize = AppTextSize.body)
            Text("辅助信息", fontSize = AppTextSize.micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
