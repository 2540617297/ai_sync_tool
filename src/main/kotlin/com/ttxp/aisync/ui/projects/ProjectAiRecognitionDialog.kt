package com.ttxp.aisync.ui.projects

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.AiRecognitionSessionManager
import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiAssetDecisionState
import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.AiRecognitionSessionSnapshot
import com.ttxp.aisync.domain.AiScanScope
import com.ttxp.aisync.domain.ProjectAiAssetDecision
import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RecognitionPathEntry
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionRunStatus
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetPreview
import com.ttxp.aisync.domain.RecognizedAssetTextPreview
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillExternalDependency
import com.ttxp.aisync.domain.isEffectiveFromStandardScan
import com.ttxp.aisync.ui.components.AppContextMenuArea
import com.ttxp.aisync.ui.components.AppContextMenuItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.JFileChooser

private val RecognitionBorder = Color(0xFFE2E8F0)
private val RawConsoleBackground = Color(0xFF111827)
private val RawStdoutColor = Color(0xFFD1D5DB)
private val RawStderrColor = Color(0xFFFCA5A5)
/*
 * 主应用默认窗口为 1280×820。增强识别作为高信息密度二级窗口缩短至 760dp，在保留目录树
 * 可用空间的同时与主窗口形成更明确的层级边距；纵向溢出统一交给页面级滚动条。
 */
private val PreciseRecognitionDialogWidth = 1220.dp
private val PreciseRecognitionDialogHeight = 760.dp
/** 手动操作项是增强识别的三级管理窗口，需要继续比其父窗口小一档。 */
private val ManualOperationsDialogWidth = 820.dp
private val ManualOperationsDialogHeight = 540.dp
/** CLI 深色输出区专用滚动条轨道；即使内容无需滚动，也明确展示右侧可滚动区域。 */
private val CliScrollbarTrackColor = Color(0xFF374151)
/** CLI 滚动条常态滑块使用高对比浅灰，避免与深色控制台背景融在一起。 */
private val CliScrollbarThumbColor = Color(0xFF9CA3AF)
/** 鼠标悬停或拖动时进一步提亮滑块，为用户提供明确的可操作反馈。 */
private val CliScrollbarHoverColor = Color(0xFFE5E7EB)
/**
 * CLI 可读事件与原始流共用的高可见度桌面滚动条样式。
 *
 * 轨道宽度由调用处的 18dp 容器提供，滑块本身固定 11dp；32dp 最小高度保证长输出时仍容易抓取。
 */
private val CliOutputScrollbarStyle = ScrollbarStyle(
    minimalHeight = 32.dp,
    thickness = 11.dp,
    shape = RoundedCornerShape(6.dp),
    hoverDurationMillis = 180,
    unhoverColor = CliScrollbarThumbColor,
    hoverColor = CliScrollbarHoverColor,
)

/** 人工外部文件可以选择的业务角色；根、入口、本地状态和排除项不属于可发布依赖。 */
private val EXTERNAL_DEPENDENCY_ROLES = listOf(
    RecognitionPathRole.CONTENT,
    RecognitionPathRole.CONFIG,
    RecognitionPathRole.SCRIPT,
    RecognitionPathRole.REFERENCE,
    RecognitionPathRole.FIXTURE,
    RecognitionPathRole.RESOURCE,
)

/**
 * 项目“增强识别”的二级确认窗口。
 *
 * 窗口包含三个相互独立的交互区域：顶部负责 CLI/访问模式授权；“CLI 交互”页签同时提供可读
 * 事件时间线和逐字 stdout/stderr；“识别结果”页签展示可折叠物理目录树和逻辑资产组，并允许用户
 * 维护类型标签。所有修改通过应用服务自动保存到 SQLite，UI 不直接读取或写入项目文件。
 */
@Composable
internal fun ProjectAiRecognitionDialog(
    project: RegisteredProject,
    manager: AiRecognitionSessionManager,
    onConfirmed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sessions by manager.sessions.collectAsState()
    val session = sessions[project.id] ?: AiRecognitionSessionSnapshot(projectId = project.id)
    // 二级框的默认能力是无需 AI 的增强识别；AI 只在用户主动选择后作为当前草稿的增强步骤。
    var accessMode by remember(project.id) { mutableStateOf(AiAccessMode.AI_DISABLED) }
    var selectedTool by remember(project.id) { mutableStateOf<ToolType?>(null) }
    var toolMenuExpanded by remember { mutableStateOf(false) }
    var useCustomModel by remember(project.id) { mutableStateOf(false) }
    var customModelId by remember(project.id) { mutableStateOf("") }
    var selectedModelId by remember(project.id) { mutableStateOf<String?>(null) }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var scanScope by remember(project.id) { mutableStateOf(AiScanScope.STANDARD) }
    var reasoningEffort by remember(project.id) { mutableStateOf<AiReasoningEffort?>(null) }
    var aiSettingsExpanded by remember(project.id) { mutableStateOf(false) }
    var authorizationChecked by remember(project.id) { mutableStateOf(false) }
    var authorizationAlreadySaved by remember(project.id) { mutableStateOf(false) }
    var showRawOutput by remember(project.id) { mutableStateOf(false) }
    var showCloseConfirmation by remember { mutableStateOf(false) }
    var showExportConfirmation by remember { mutableStateOf(false) }
    var showManualOperations by remember(project.id) { mutableStateOf(false) }
    var previewAsset by remember(project.id) { mutableStateOf<RecognizedAsset?>(null) }
    var previewTreeFile by remember(project.id) { mutableStateOf<RecognitionPathEntry?>(null) }
    var clipboardMessage by remember(project.id) { mutableStateOf<String?>(null) }
    var notifiedConfirmationMarker by remember(project.id) { mutableStateOf<String?>(null) }
    /*
     * 二级框使用统一的页面级滚动位置。AI 设置展开后增加页面总高度，而不是重新分配并压缩
     * 下方识别工作区；用户通过窗口最右侧滚动条在配置区和目录/资产区之间移动。
     */
    val dialogScrollState = rememberScrollState()
    val running = session.status in RUNNING_RECOGNITION_STATES
    val aiModeSelected = accessMode != AiAccessMode.AI_DISABLED
    /*
     * 默认增强识别以及“AI 设置已收起”的状态都必须在一个视口内完整展示顶部、工作区和底部操作。
     * 只有 AI 设置实际展开、页面确实增加配置内容时才启用整页滚动；选择 AI 本身或查看 CLI 页签
     * 不能成为显示外层滚动条的理由。
     */
    val pageScrollEnabled = aiModeSelected && aiSettingsExpanded
    val cliTabVisible = aiModeSelected ||
        session.rawOutput.receivedBytes > 0L ||
        session.status in AI_RECOGNITION_STATES

    LaunchedEffect(project.id) {
        // 打开即建立物理树和资产组，不要求用户先点 AI，也不会访问任何远端模型。
        manager.openPreciseRecognition(project.id)
    }
    LaunchedEffect(session.draft?.id, session.draft?.assets?.count(RecognizedAsset::userConfirmed)) {
        val confirmedCount = session.draft?.assets?.count(RecognizedAsset::userConfirmed) ?: 0
        val marker = session.draft?.id?.takeIf { confirmedCount > 0 }?.let { "$it:$confirmedCount" }
        if (marker != null && marker != notifiedConfirmationMarker) {
            // 每次单条确认都会重建项目发现缓存；通知父页面立即刷新，而不等待整批资产全部完成。
            notifiedConfirmationMarker = marker
            onConfirmed()
        }
    }
    LaunchedEffect(project.id, selectedTool, accessMode) {
        authorizationAlreadySaved = if (accessMode == AiAccessMode.AI_DISABLED) {
            false
        } else selectedTool?.let { tool ->
            withContext(Dispatchers.IO) { manager.isAuthorized(project.id, tool, accessMode) }
        } ?: false
        authorizationChecked = authorizationAlreadySaved
    }

    fun requestClose() {
        if (running) {
            // 关闭请求优先展示停止确认，不能让仍打开的导出确认层遮住更重要的进程终止提示。
            showExportConfirmation = false
            showCloseConfirmation = true
        } else {
            manager.release(project.id)
            onDismiss()
        }
    }

    DialogWindow(
        onCloseRequest = ::requestClose,
        title = "增强识别 - ${project.name}",
        state = rememberDialogState(
            width = PreciseRecognitionDialogWidth,
            height = PreciseRecognitionDialogHeight,
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                val pageModifier = if (pageScrollEnabled) {
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(dialogScrollState)
                        .padding(start = 18.dp, top = 18.dp, end = 34.dp, bottom = 18.dp)
                } else {
                    /*
                     * 非滚动 Column 使用窗口的有限高度，目录工作区随后通过 weight 消费剩余空间；
                     * 底部统计和操作行因此始终位于当前视口，不需要用户滚动查找。
                     */
                    Modifier.fillMaxSize().padding(18.dp)
                }
                Column(
                    pageModifier,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                RecognitionHeader(project, session)
                RecognitionControls(
                    accessMode = accessMode,
                    onAccessModeChanged = { mode ->
                        if (!running) {
                            accessMode = mode
                            /*
                             * 第一次主动启用 AI 时展开设置，确保用户能完成必要配置；之后可以手工收起，
                             * 下方目录树不会因为设置项持续占高而被压缩。
                             */
                            if (mode != AiAccessMode.AI_DISABLED) aiSettingsExpanded = true
                        }
                    },
                    aiSettingsExpanded = aiSettingsExpanded,
                    onAiSettingsExpandedChanged = { expanded ->
                        /*
                         * 这是纯展示状态，不参与 CLI 请求参数和会话状态机；运行期间也允许折叠，
                         * 便于用户立即把空间让给 CLI 输出或识别结果。
                         */
                        aiSettingsExpanded = expanded
                    },
                    selectedTool = selectedTool,
                    toolMenuExpanded = toolMenuExpanded,
                    onToolMenuExpandedChanged = { toolMenuExpanded = it },
                    onToolChanged = { tool ->
                        if (!running) {
                            selectedTool = tool
                            // 模型目录和 effort 都属于具体 CLI；切换供应商时不能沿用上一工具的参数。
                            selectedModelId = null
                            useCustomModel = false
                            customModelId = ""
                            reasoningEffort = null
                        }
                    },
                    useCustomModel = useCustomModel,
                    customModelId = customModelId,
                    selectedModelId = selectedModelId,
                    modelMenuExpanded = modelMenuExpanded,
                    onModelMenuExpandedChanged = { modelMenuExpanded = it },
                    onUseCustomModelChanged = { custom -> if (!running) useCustomModel = custom },
                    onCustomModelIdChanged = { value -> if (!running) customModelId = value },
                    onSelectedModelChanged = { modelId ->
                        if (!running) {
                            selectedModelId = modelId
                            useCustomModel = false
                            reasoningEffort = null
                        }
                    },
                    scanScope = scanScope,
                    onScanScopeChanged = { scope -> if (!running) scanScope = scope },
                    reasoningEffort = reasoningEffort,
                    onReasoningEffortChanged = { effort -> if (!running) reasoningEffort = effort },
                    authorizationChecked = authorizationChecked,
                    authorizationAlreadySaved = authorizationAlreadySaved,
                    onAuthorizationChanged = { authorizationChecked = it },
                    capability = session.capability,
                    capabilityChecking = session.capabilityChecking,
                    running = running,
                    onValidate = {
                        selectedTool?.let { tool -> manager.validateCapability(project.id, tool) }
                    },
                    onRefreshPrecise = {
                        manager.openPreciseRecognition(project.id)
                        showRawOutput = false
                    },
                    onStart = {
                        manager.start(
                            projectId = project.id,
                            accessMode = accessMode,
                            requestedTool = selectedTool,
                            authorizationConfirmed = authorizationChecked,
                            modelId = if (useCustomModel) customModelId else selectedModelId,
                            scanScope = scanScope,
                            reasoningEffort = reasoningEffort,
                        )
                        showRawOutput = true
                    },
                    onStop = { manager.cancel(project.id) },
                )

                session.message?.let { message ->
                    Text(
                        message,
                        fontSize = 12.sp,
                        color = if (session.status == RecognitionRunStatus.FAILED || session.status == RecognitionRunStatus.CANCEL_FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                if (cliTabVisible) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !showRawOutput, onClick = { showRawOutput = false }, label = { Text("识别结果") })
                        FilterChip(selected = showRawOutput, onClick = { showRawOutput = true }, label = { Text("CLI 交互") })
                    }
                }
                if (cliTabVisible && showRawOutput) {
                    RawOutputPanel(
                        session = session,
                        onCopy = {
                            // 复制由用户显式触发，只进入操作系统剪贴板，不写数据库或普通日志。
                            val text = session.rawOutput.chunks.joinToString(separator = "") { chunk ->
                                "[${chunk.channel.name.lowercase()}] ${chunk.text}" + if (chunk.text.endsWith('\n')) "" else "\n"
                            }
                            clipboardMessage = runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
                            }.fold(
                                onSuccess = { "已复制当前内存中保留的全部原始输出。" },
                                onFailure = { error -> "复制失败：${error.message ?: error::class.simpleName}" },
                            )
                        },
                        onExport = {
                            // 两个窗口内确认层互斥，避免标题栏关闭与导出按钮的极端并发点击产生叠层。
                            showCloseConfirmation = false
                            showExportConfirmation = true
                        },
                        modifier = if (pageScrollEnabled) {
                            /*
                             * AI 模式位于页面级滚动容器中，滚动方向约束是无限的，必须使用固定高度。
                             */
                            Modifier.fillMaxWidth().height(560.dp)
                        } else {
                            // 增强识别或 AI 设置收起时，用剩余高度完整容纳工作区和底部操作。
                            Modifier.weight(1f).fillMaxWidth()
                        },
                    )
                } else {
                    RecognitionReviewPanel(
                        session = session,
                        onAssetKindChanged = { asset, kind ->
                            session.draft?.let { draft -> manager.updateAssetKind(project.id, draft.id, asset.id, kind) }
                        },
                        onPathKindChanged = { entry, kind ->
                            session.draft?.let { draft -> manager.setPathKind(project.id, draft.id, entry.relativePath, kind) }
                        },
                        onMergeAssets = { assetIds ->
                            session.draft?.let { draft -> manager.mergeAssets(project.id, draft.id, assetIds) }
                        },
                        onSplitAsset = { asset ->
                            session.draft?.let { draft -> manager.splitAsset(project.id, draft.id, asset.id) }
                        },
                        onRemoveAsset = { asset ->
                            session.draft?.let { draft -> manager.removeAsset(project.id, draft.id, asset.id) }
                        },
                        onUpsertExternalDependency = { assetId, sourcePath, role, mode, targetPath ->
                            session.draft?.let { draft ->
                                manager.upsertSkillExternalDependency(
                                    projectId = project.id,
                                    runId = draft.id,
                                    assetId = assetId,
                                    sourceRelativePath = sourcePath,
                                    role = role,
                                    inclusionMode = mode,
                                    targetRelativePath = targetPath,
                                )
                            }
                        },
                        onRemoveExternalDependency = { assetId, sourcePath ->
                            session.draft?.let { draft ->
                                manager.removeSkillExternalDependency(project.id, draft.id, assetId, sourcePath)
                            }
                        },
                        onConfirmAsset = { asset ->
                            session.draft?.let { draft -> manager.confirmAsset(project.id, draft.id, asset.id) }
                        },
                        onRevokeAsset = { asset ->
                            session.draft?.let { draft -> manager.revokeAsset(project.id, draft.id, asset.id) }
                        },
                        onOpenAssetFolder = { asset ->
                            session.draft?.let { draft -> manager.openAssetFolder(project.id, draft.id, asset.id) }
                        },
                        onPreviewAsset = { asset -> previewAsset = asset },
                        onPreviewTreeFile = { entry -> previewTreeFile = entry },
                        onOpenTreeFolder = { entry ->
                            session.draft?.let { draft ->
                                manager.openRecognitionFolder(project.id, draft.id, entry.relativePath)
                            }
                        },
                        modifier = if (pageScrollEnabled) {
                            /*
                             * AI 设置展开增加整个页面高度；目录树和逻辑资产组继续保持稳定基准高度。
                             */
                            Modifier.fillMaxWidth().height(560.dp)
                        } else {
                            /*
                             * AI 设置未展开时没有外层滚动，目录树按剩余空间伸缩；两侧各自已有列表
                             * 滚动，因此底部按钮始终可见且大量目录仍可在工作区内部浏览。
                             */
                            Modifier.weight(1f).fillMaxWidth()
                        },
                    )
                }
                clipboardMessage?.let { message ->
                    Text(message, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val confirmedCount = session.draft?.assets?.count(RecognizedAsset::userConfirmed) ?: 0
                    val standardEffectiveCount = session.draft?.assets?.count { asset ->
                        !asset.userConfirmed && asset.isEffectiveFromStandardScan()
                    } ?: 0
                    val totalCount = session.draft?.assets?.size ?: 0
                    val pendingCount = (totalCount - confirmedCount - standardEffectiveCount).coerceAtLeast(0)
                    Text(
                        "人工确认 $confirmedCount · 标准扫描已生效 $standardEffectiveCount · 待确认 $pendingCount",
                        modifier = Modifier.weight(1f),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = { showManualOperations = true }) {
                        Text("手动操作项 ${session.suppressingDecisions.size}")
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = ::requestClose) { Text("关闭") }
                }
                }
                if (pageScrollEnabled) {
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(dialogScrollState),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .width(12.dp)
                            .padding(vertical = 8.dp),
                    )
                }
                if (showCloseConfirmation) {
                    /*
                     * 确认层是当前 DialogWindow 内容的一部分，因此天然位于增强识别窗口之上，
                     * 不会再被二级窗口遮挡，也不会错误归属主应用窗口。
                     */
                    RecognitionConfirmationOverlay(
                        title = "停止 CLI 并关闭？",
                        message = "关闭运行中的识别窗口会终止本轮 CLI 及其进程树。" +
                            "已收到的原始输出不会写入数据库，本轮 AI 结构化结果将被丢弃。",
                        confirmLabel = "停止 CLI",
                        dismissLabel = "继续分析",
                        destructive = true,
                        onConfirm = {
                            showCloseConfirmation = false
                            manager.cancel(project.id)
                            // 窗口保持打开直到用户看到取消终态，避免把仍在终止的 CLI 隐藏到后台。
                        },
                        onDismiss = { showCloseConfirmation = false },
                    )
                }
                if (showExportConfirmation) {
                    /*
                     * 导出确认同样属于当前二级窗口；确认后 JFileChooser 还会把当前 DialogWindow
                     * 作为 Swing owner，保证系统文件选择器始终可点击且关闭后焦点回到正确窗口。
                     */
                    RecognitionConfirmationOverlay(
                        title = "导出 CLI 原始输出？",
                        message = "原始输出可能包含项目源码、绝对路径或敏感配置。" +
                            "导出文件将由你自行保管，应用不会将其纳入数据库、日志或项目 Hash。",
                        confirmLabel = "选择导出文件",
                        dismissLabel = "取消",
                        onConfirm = {
                            showExportConfirmation = false
                            chooseRawOutputTarget(project.name, window)?.let { target ->
                                manager.exportRawOutput(project.id, target.toPath())
                            }
                        },
                        onDismiss = { showExportConfirmation = false },
                    )
                }

                /*
                 * 下列窗口都由“增强识别”直接触发，必须在当前 DialogWindow 的组合层级内创建。
                 * 若放到 DialogWindow 代码块之外，Compose Desktop 会把主应用窗口当作 owner；
                 * 在 Windows 上可能出现子窗口被增强识别窗口遮挡、焦点无法切换或关闭后焦点回错窗口。
                 */
                if (showManualOperations) {
                    ManualOperationsDialog(
                        projectName = project.name,
                        decisions = session.suppressingDecisions,
                        pathEntries = session.pathEntries,
                        restorationEnabled = !running,
                        onRestore = { decision ->
                            manager.restoreSuppressingDecision(project.id, decision.identityKey)
                        },
                        onRestoreDefault = { manager.restoreDefaultSuppressingDecisions(project.id) },
                        onDismiss = { showManualOperations = false },
                    )
                }

                previewAsset?.let { asset ->
                    val runId = session.draft?.id
                    if (runId != null) {
                        AssetContentPreviewDialog(
                            asset = asset,
                            runId = runId,
                            manager = manager,
                            onOpenFolder = { manager.openAssetFolder(project.id, runId, asset.id) },
                            onDismiss = { previewAsset = null },
                        )
                    }
                }
                previewTreeFile?.let { entry ->
                    val runId = session.draft?.id
                    if (runId != null) {
                        TreeFileContentPreviewDialog(
                            entry = entry,
                            runId = runId,
                            manager = manager,
                            onOpenFolder = {
                                manager.openRecognitionFolder(project.id, runId, entry.relativePath)
                            },
                            onDismiss = { previewTreeFile = null },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 增强识别二级窗口内部的模态确认层。
 *
 * Compose Desktop 的顶层 [androidx.compose.material3.AlertDialog] 会由主应用组合树创建原生窗口，
 * 当调用位置本身处于 [DialogWindow] 时可能拥有错误的 owner，并被二级窗口遮挡。本组件不创建
 * 新窗口，而是在当前窗口的根 [Box] 上绘制遮罩和确认卡片，从而保证 Z-order、焦点和点击事件都
 * 留在增强识别窗口内。
 *
 * @param title 确认标题，不能为空。
 * @param message 风险或影响说明，不包含 CLI 原始输出正文。
 * @param confirmLabel 主操作按钮文案。
 * @param dismissLabel 取消操作按钮文案。
 * @param destructive `true` 时用错误色提示不可逆或中断型操作；这里只影响视觉，不改变回调语义。
 * @param onConfirm 用户明确确认后的回调；组件不会自动关闭，调用方必须同步更新自己的可见状态。
 * @param onDismiss 用户点击遮罩或取消按钮时的回调。
 */
@Composable
private fun RecognitionConfirmationOverlay(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        /*
         * 空 clickable 专门消费卡片区域点击，避免点击正文或按钮间隙穿透到遮罩并意外关闭确认层。
         */
        Surface(
            modifier = Modifier.widthIn(min = 500.dp, max = 640.dp)
                .clickable(onClick = {}),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 14.dp,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    message,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text(dismissLabel) }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onConfirm) {
                        Text(
                            confirmLabel,
                            color = if (destructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 当前项目人工抑制决策的可恢复清单。
 *
 * 列表只展示 `IGNORED / REVOKED`，相当于增强识别的项目级回收站。单条“恢复”删除对应决策并
 * 重新扫描；“恢复默认”的二次确认使用本窗口内遮罩，避免额外原生对话框被当前子窗口遮挡。
 * 窗口只消费会话快照，不直接查询或修改 SQLite。
 */
@Composable
private fun ManualOperationsDialog(
    projectName: String,
    decisions: List<ProjectAiAssetDecision>,
    pathEntries: List<RecognitionPathEntry>,
    restorationEnabled: Boolean,
    onRestore: (ProjectAiAssetDecision) -> Unit,
    onRestoreDefault: () -> Unit,
    onDismiss: () -> Unit,
) {
    val listState = rememberLazyListState()
    val pathByRelative = remember(pathEntries) { pathEntries.associateBy(RecognitionPathEntry::relativePath) }
    var restoreDefaultConfirmationVisible by remember(projectName) { mutableStateOf(false) }
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "手动操作项 - $projectName",
        state = rememberDialogState(
            width = ManualOperationsDialogWidth,
            height = ManualOperationsDialogHeight,
        ),
    ) {
        Box(Modifier.fillMaxSize()) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("手动操作项", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "这里展示当前项目中会阻止后续识别的手动移除、已忽略和已取消确认记录。" +
                        "恢复只修改应用决策并重新扫描，不会修改或创建项目文件。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    border = BorderStroke(1.dp, RecognitionBorder),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        if (decisions.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    "当前没有已忽略或手动移除的识别项。",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize()
                                    .padding(start = 0.dp, top = 6.dp, end = 14.dp, bottom = 6.dp),
                            ) {
                                items(decisions, key = ProjectAiAssetDecision::identityKey) { decision ->
                                    val pathEntry = pathByRelative[decision.relativePath]
                                    Column(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    decision.relativePath,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    buildString {
                                                        append(
                                                            when (decision.state) {
                                                                AiAssetDecisionState.IGNORED -> "已忽略 / 手动移除"
                                                                AiAssetDecisionState.REVOKED -> "已取消确认"
                                                                AiAssetDecisionState.CONFIRMED -> "已确认"
                                                            },
                                                        )
                                                        append(" · ").append(decision.assetKind.displayName)
                                                        append(" · ")
                                                        append(
                                                            when {
                                                                pathEntry == null -> "当前目录树未找到"
                                                                pathEntry.directory -> "目录"
                                                                else -> "文件"
                                                            },
                                                        )
                                                    },
                                                    fontSize = 10.sp,
                                                    color = if (pathEntry == null) {
                                                        Color(0xFFB45309)
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                )
                                            }
                                            Text(
                                                decision.updatedAt.atZone(ZoneId.systemDefault())
                                                    .format(MANUAL_OPERATION_TIME_FORMAT),
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            OutlinedButton(
                                                onClick = { onRestore(decision) },
                                                enabled = restorationEnabled,
                                            ) {
                                                Text("恢复", fontSize = 10.sp)
                                            }
                                        }
                                        if (pathEntry == null) {
                                            Text(
                                                "路径可能已经删除，或目录树达到展示上限；恢复会清除抑制记录，但不会凭空创建文件。",
                                                fontSize = 9.sp,
                                                color = Color(0xFFB45309),
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = RecognitionBorder)
                                }
                            }
                            VerticalScrollbar(
                                adapter = rememberScrollbarAdapter(listState),
                                modifier = Modifier.align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .width(12.dp)
                                    .padding(vertical = 6.dp),
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "共 ${decisions.size} 项",
                        modifier = Modifier.weight(1f),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { restoreDefaultConfirmationVisible = true },
                        enabled = decisions.isNotEmpty() && restorationEnabled,
                    ) {
                        Text("恢复默认")
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
            }
            if (restoreDefaultConfirmationVisible) {
                /*
                 * 遮罩与确认卡片都属于“手动操作项”窗口自身，不再创建第三个原生窗口。背景点击只
                 * 取消确认；卡片消费自身点击，避免事件穿透到下方列表或“恢复默认”按钮。
                 */
                Box(
                    Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.38f))
                        .clickable { restoreDefaultConfirmationVisible = false },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.widthIn(min = 520.dp, max = 640.dp)
                            .clickable(onClick = {}),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 12.dp,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text("恢复当前项目默认识别？", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "将清除当前项目全部“已忽略 / 手动移除 / 已取消确认”记录并立即重新扫描。" +
                                    "正式确认事实、项目文件、中央制品、订阅和同步历史不会删除。" +
                                    "历史普通路径标签不会批量重放；如只需恢复一项，请使用该行的“恢复”。",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = { restoreDefaultConfirmationVisible = false }) {
                                    Text("取消")
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        restoreDefaultConfirmationVisible = false
                                        onRestoreDefault()
                                    },
                                    enabled = restorationEnabled,
                                ) {
                                    Text("恢复默认")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 顶部展示项目、CLI、访问模式、队列和输出大小，便于用户始终确认当前分析对象。 */
@Composable
private fun RecognitionHeader(project: RegisteredProject, session: AiRecognitionSessionSnapshot) {
    val draft = session.draft
    val effectiveAssetCount = draft?.assets?.count { asset ->
        asset.userConfirmed || asset.isEffectiveFromStandardScan()
    } ?: 0
    val pendingAssetCount = ((draft?.assets?.size ?: 0) - effectiveAssetCount).coerceAtLeast(0)
    /*
     * 运行批次可能仍保存为 REVIEW_REQUIRED，但如果所有资产都已由标准扫描生效或已人工确认，
     * 继续展示“待确认”会误导用户再次操作。这里仅修正展示语义，不篡改持久化的 CLI 运行终态。
     */
    val displayStatus = if (
        draft != null &&
        draft.assets.isNotEmpty() &&
        pendingAssetCount == 0 &&
        session.status == RecognitionRunStatus.REVIEW_REQUIRED
    ) {
        "资产均已生效"
    } else {
        session.status?.displayName ?: "尚未识别"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("增强识别", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "${project.name} · ${project.rootPath}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(displayStatus, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(
                buildString {
                    session.capability?.let { append("${it.tool.displayName} ${it.version.orEmpty()} · ") }
                    session.queuePosition?.let { append("排队第 $it 位 · ") }
                    append("输出 ${session.rawOutput.receivedBytes / 1024} KiB")
                    if (session.rawOutput.truncated) append(" · 已截断")
                },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 增强识别与可选 AI 增强的统一控制区。
 *
 * 默认只展示增强识别刷新；用户主动切换到 AI 后，才显示源码访问方式、明确 CLI、模型目录、
 * 扫描范围、供应商推理强度、连接校验和源码授权。AI 设置可以独立折叠；展开后由二级框统一增加
 * 页面高度并通过窗口级纵向滚动条访问，不能压缩下方目录树与资产组，也不能在配置区内再嵌套
 * 一个局部滚动容器。应用不自动挑选 CLI，也不默认指定高级模型。
 */
@Composable
private fun RecognitionControls(
    accessMode: AiAccessMode,
    onAccessModeChanged: (AiAccessMode) -> Unit,
    aiSettingsExpanded: Boolean,
    onAiSettingsExpandedChanged: (Boolean) -> Unit,
    selectedTool: ToolType?,
    toolMenuExpanded: Boolean,
    onToolMenuExpandedChanged: (Boolean) -> Unit,
    onToolChanged: (ToolType?) -> Unit,
    useCustomModel: Boolean,
    customModelId: String,
    selectedModelId: String?,
    modelMenuExpanded: Boolean,
    onModelMenuExpandedChanged: (Boolean) -> Unit,
    onUseCustomModelChanged: (Boolean) -> Unit,
    onCustomModelIdChanged: (String) -> Unit,
    onSelectedModelChanged: (String?) -> Unit,
    scanScope: AiScanScope,
    onScanScopeChanged: (AiScanScope) -> Unit,
    reasoningEffort: AiReasoningEffort?,
    onReasoningEffortChanged: (AiReasoningEffort?) -> Unit,
    authorizationChecked: Boolean,
    authorizationAlreadySaved: Boolean,
    onAuthorizationChanged: (Boolean) -> Unit,
    capability: com.ttxp.aisync.domain.AiCliCapability?,
    capabilityChecking: Boolean,
    running: Boolean,
    onValidate: () -> Unit,
    onRefreshPrecise: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val checkedCapability = capability?.takeIf { checked -> checked.tool == selectedTool }
    val catalog = checkedCapability?.modelCatalog
    val catalogModels = catalog?.models.orEmpty()
    val defaultModel = catalogModels.firstOrNull { model -> model.isDefault }
    val selectedCatalogModel = catalogModels.firstOrNull { model -> model.id == selectedModelId }
    val effectiveCatalogModel = when {
        useCustomModel -> catalogModels.firstOrNull { model -> model.id == customModelId.trim() }
        selectedCatalogModel != null -> selectedCatalogModel
        else -> defaultModel
    }
    /*
     * Codex 的 effort 属于具体模型能力，Claude 的 effort 属于 CLI 公开参数，Cursor 当前两者均为空。
     * 人工输入但不在目录中的 Codex 模型无法证明能力，因此不展示推理强度，交给 CLI 正式校验。
     */
    val supportedReasoningEfforts = when (selectedTool) {
        ToolType.CODEX -> effectiveCatalogModel?.supportedReasoningEfforts.orEmpty()
        ToolType.CLAUDE -> catalog?.supportedReasoningEfforts.orEmpty()
        ToolType.CURSOR, null -> emptyList()
    }
    val modelButtonText = when {
        useCustomModel -> "指定模型 ID"
        selectedCatalogModel != null -> selectedCatalogModel.displayName
        defaultModel != null -> "CLI 默认 · ${defaultModel.displayName}"
        else -> "CLI 默认模型"
    }
    Surface(border = BorderStroke(1.dp, RecognitionBorder), shape = RoundedCornerShape(8.dp)) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("识别方式", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FilterChip(
                    selected = accessMode == AiAccessMode.AI_DISABLED,
                    onClick = { onAccessModeChanged(AiAccessMode.AI_DISABLED) },
                    enabled = !running,
                    label = { Text("增强识别", fontSize = 11.sp) },
                )
                FilterChip(
                    selected = accessMode != AiAccessMode.AI_DISABLED,
                    onClick = {
                        if (accessMode == AiAccessMode.AI_DISABLED) {
                            onAccessModeChanged(AiAccessMode.DIRECT_SOURCE_READ)
                        }
                    },
                    enabled = !running,
                    label = { Text("AI 辅助识别", fontSize = 11.sp) },
                )
                if (accessMode != AiAccessMode.AI_DISABLED) {
                    /*
                     * 折叠只影响布局展示，不改变 AI 配置或运行状态，因此即使 CLI 正在运行，
                     * 用户也可以收起设置，把有限的纵向空间让给目录树或原始输出。
                     */
                    TextButton(onClick = { onAiSettingsExpandedChanged(!aiSettingsExpanded) }) {
                        Text(
                            if (aiSettingsExpanded) "收起 AI 设置 ▲" else "展开 AI 设置 ▼",
                            fontSize = 11.sp,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (running) {
                    Button(onClick = onStop) { Text("停止分析") }
                } else if (accessMode == AiAccessMode.AI_DISABLED) {
                    Button(onClick = onRefreshPrecise) { Text("刷新结构") }
                } else {
                    Button(
                        onClick = onStart,
                        enabled = selectedTool != null &&
                            authorizationChecked &&
                            (!useCustomModel || customModelId.isNotBlank()),
                    ) { Text("开始 AI 识别") }
                }
            }
            if (accessMode != AiAccessMode.AI_DISABLED && aiSettingsExpanded) {
                /*
                 * AI 设置完整参与页面自然高度，由二级框最外层统一滚动。这里刻意不设置最大高度、
                 * weight 或局部滚动，以免出现配置区滚动、下方工作区却仍被压缩的双重滚动体验。
                 */
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("源码访问", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    listOf(AiAccessMode.DIRECT_SOURCE_READ, AiAccessMode.SNAPSHOT_ONLY).forEach { mode ->
                        FilterChip(
                            selected = accessMode == mode,
                            onClick = { onAccessModeChanged(mode) },
                            enabled = !running,
                            label = { Text(mode.displayName, fontSize = 11.sp) },
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("CLI", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Box {
                        OutlinedButton(onClick = { onToolMenuExpandedChanged(true) }, enabled = !running) {
                            Text(selectedTool?.displayName ?: "请选择 CLI", fontSize = 11.sp)
                        }
                        DropdownMenu(expanded = toolMenuExpanded, onDismissRequest = { onToolMenuExpandedChanged(false) }) {
                            ToolType.entries.forEach { tool ->
                                DropdownMenuItem(
                                    text = { Text(tool.displayName) },
                                    onClick = { onToolChanged(tool); onToolMenuExpandedChanged(false) },
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onValidate,
                        enabled = !running && !capabilityChecking && selectedTool != null,
                    ) {
                        Text(if (capabilityChecking) "校验中…" else "校验并读取模型", fontSize = 11.sp)
                    }
                    checkedCapability?.let { checked ->
                        Text(
                            "${checked.status.displayName}${checked.version?.let { " · $it" }.orEmpty()}",
                            color = if (checked.status == com.ttxp.aisync.domain.AiCliCapabilityStatus.READY) {
                                Color(0xFF15803D)
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            fontSize = 10.sp,
                        )
                        if (checked.status == com.ttxp.aisync.domain.AiCliCapabilityStatus.READY) {
                            Text(
                                when (catalog?.status) {
                                    com.ttxp.aisync.domain.AiModelCatalogStatus.AVAILABLE ->
                                        "模型 ${catalogModels.size} 个"
                                    com.ttxp.aisync.domain.AiModelCatalogStatus.UNSUPPORTED -> "模型需默认/手填"
                                    com.ttxp.aisync.domain.AiModelCatalogStatus.FAILED -> "模型列表读取失败"
                                    else -> "模型未读取"
                                },
                                color = if (catalog?.status == com.ttxp.aisync.domain.AiModelCatalogStatus.FAILED) {
                                    Color(0xFFB45309)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("模型", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Box {
                        OutlinedButton(onClick = { onModelMenuExpandedChanged(true) }, enabled = !running) {
                            Text(modelButtonText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(
                            expanded = modelMenuExpanded,
                            onDismissRequest = { onModelMenuExpandedChanged(false) },
                            modifier = Modifier.widthIn(min = 420.dp).heightIn(max = 360.dp),
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        defaultModel?.let { "CLI 默认模型 · ${it.displayName}" }
                                            ?: "CLI 默认模型（推荐）",
                                    )
                                },
                                onClick = {
                                    onSelectedModelChanged(null)
                                    onUseCustomModelChanged(false)
                                    onModelMenuExpandedChanged(false)
                                },
                            )
                            catalogModels.forEach { model ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            buildString {
                                                append(model.displayName).append(" · ").append(model.id)
                                                if (model.isDefault) append("（默认）")
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    onClick = {
                                        onSelectedModelChanged(model.id)
                                        onModelMenuExpandedChanged(false)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("手动输入模型 ID") },
                                onClick = {
                                    onSelectedModelChanged(null)
                                    onUseCustomModelChanged(true)
                                    onModelMenuExpandedChanged(false)
                                },
                            )
                        }
                    }
                    if (useCustomModel) {
                        OutlinedTextField(
                            value = customModelId,
                            onValueChange = onCustomModelIdChanged,
                            enabled = !running,
                            singleLine = true,
                            label = { Text("模型 ID") },
                            modifier = Modifier.width(220.dp),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("扫描范围", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    AiScanScope.entries.forEach { scope ->
                        FilterChip(
                            selected = scanScope == scope,
                            onClick = { onScanScopeChanged(scope) },
                            enabled = !running,
                            label = { Text(scope.displayName, fontSize = 11.sp) },
                        )
                    }
                }
                if (supportedReasoningEfforts.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("推理强度", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        FilterChip(
                            selected = reasoningEffort == null,
                            onClick = { onReasoningEffortChanged(null) },
                            enabled = !running,
                            label = {
                                Text(
                                    effectiveCatalogModel?.defaultReasoningEffort?.let {
                                        "模型默认 · ${it.displayName}"
                                    } ?: "CLI 默认",
                                    fontSize = 11.sp,
                                )
                            },
                        )
                        supportedReasoningEfforts.forEach { effort ->
                            FilterChip(
                                selected = reasoningEffort == effort,
                                onClick = { onReasoningEffortChanged(effort) },
                                enabled = !running,
                                label = { Text(effort.displayName, fontSize = 11.sp) },
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = authorizationChecked, onCheckedChange = onAuthorizationChanged, enabled = !running)
                    Text(
                        if (authorizationAlreadySaved) {
                            "该项目根与所选 CLI 已授权；源码和原始输出可能包含业务代码、路径或配置。"
                        } else {
                            "我确认允许所选 CLI 按当前模式分析该项目；源码可能按对应 AI 服务规则发送到服务端。"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "校验会检查 CLI、版本与登录状态，并尽量读取当前账号模型目录；它不读取项目源码、不会发起模型推理。扫描范围由应用控制，推理强度只在 CLI/模型明确支持时显示。",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                }
            } else if (accessMode != AiAccessMode.AI_DISABLED) {
                /*
                 * 收起后保留一行关键配置摘要，避免用户误以为折叠操作重置了 CLI、模型或扫描范围。
                 */
                Text(
                    "AI 设置已收起 · ${accessMode.displayName} · " +
                        "${selectedTool?.displayName ?: "未选择 CLI"} · $modelButtonText · ${scanScope.displayName}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * CLI 输出默认以公开事件时间线展示，并保留逐字原始流作为审计证据。
 *
 * 时间线不会推测隐藏思维链；“原始流”仍按 Chunk 虚拟化渲染，不执行 ANSI、Markdown、链接或命令。
 */
@Composable
private fun RawOutputPanel(
    session: AiRecognitionSessionSnapshot,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier,
) {
    var showInteraction by remember(session.requestId) { mutableStateOf(true) }
    // 两种视图各自保留滚动位置；切换“交互过程/原始流”时不会把另一侧强制跳回顶部。
    // LazyListState 同时交给 LazyColumn 和桌面滚动条，确保拖动滑块与鼠标滚轮始终双向同步。
    val interactionListState = rememberLazyListState()
    val rawListState = rememberLazyListState()
    val interactionRows = remember(session.rawOutput.chunks) {
        CliInteractionPresenter.present(session.rawOutput)
    }
    Surface(modifier, color = RawConsoleBackground, shape = RoundedCornerShape(8.dp)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF1F2937)).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (showInteraction) "完整公开事件 · 不包含模型隐藏思维链" else "只读纯文本 · 不执行 ANSI / Markdown / 链接",
                    modifier = Modifier.weight(1f),
                    color = RawStdoutColor,
                    fontSize = 10.sp,
                )
                FilterChip(
                    selected = showInteraction,
                    onClick = { showInteraction = true },
                    label = { Text("交互过程", fontSize = 10.sp) },
                )
                Spacer(Modifier.width(4.dp))
                FilterChip(
                    selected = !showInteraction,
                    onClick = { showInteraction = false },
                    label = { Text("原始流", fontSize = 10.sp) },
                )
                TextButton(onClick = onCopy, enabled = session.rawOutput.chunks.isNotEmpty()) {
                    Text("复制原始流", color = RawStdoutColor, fontSize = 10.sp)
                }
                TextButton(onClick = onExport, enabled = session.rawOutput.chunks.isNotEmpty()) {
                    Text("导出原始输出", color = RawStdoutColor, fontSize = 10.sp)
                }
            }
            if (session.rawOutput.chunks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("启动分析后，这里会实时显示 CLI 公开交互事件。", color = RawStdoutColor, fontSize = 12.sp)
                }
            } else if (showInteraction) {
                Column(Modifier.fillMaxSize()) {
                    if (!CliInteractionPresenter.hasActionEvents(interactionRows)) {
                        Text(
                            "本轮 CLI 未公开文件读取、命令、MCP 或搜索事件；识别结果可能直接依据应用提供的目录索引生成。",
                            modifier = Modifier.fillMaxWidth().background(Color(0xFF374151)).padding(8.dp),
                            color = Color(0xFFFDE68A),
                            fontSize = 10.sp,
                        )
                    }
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = interactionListState,
                            // 为滚动条预留右侧空间，避免长事件内容被滑块覆盖。
                            modifier = Modifier.fillMaxSize().padding(start = 10.dp, end = 26.dp, top = 6.dp, bottom = 6.dp),
                        ) {
                            items(interactionRows, key = { "${it.sequence}:${it.title}:${it.receivedAt}" }) { row ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            row.receivedAt.atZone(ZoneId.systemDefault()).format(CLI_TIME_FORMAT),
                                            modifier = Modifier.width(72.dp),
                                            color = Color(0xFF9CA3AF),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                        )
                                        Text(
                                            row.title,
                                            color = if (row.error) RawStderrColor else Color(0xFF93C5FD),
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 11.sp,
                                        )
                                    }
                                    row.detail?.let { detail ->
                                        Text(
                                            detail,
                                            modifier = Modifier.fillMaxWidth().padding(start = 72.dp, top = 2.dp),
                                            color = if (row.error) RawStderrColor else RawStdoutColor,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                        )
                                    }
                                }
                                HorizontalDivider(color = Color(0xFF374151))
                            }
                        }
                        VerticalScrollbar(
                            adapter = rememberScrollbarAdapter(interactionListState),
                            modifier = Modifier.align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .width(18.dp)
                                .padding(vertical = 6.dp, horizontal = 3.dp)
                                .background(CliScrollbarTrackColor, RoundedCornerShape(7.dp)),
                            style = CliOutputScrollbarStyle,
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = rawListState,
                        modifier = Modifier.fillMaxSize().padding(start = 10.dp, end = 26.dp, top = 10.dp, bottom = 10.dp),
                    ) {
                        items(session.rawOutput.chunks, key = { "${it.sequence}:${it.channel}:${it.receivedAt}" }) { chunk ->
                            Text(
                                text = "[${chunk.channel.name.lowercase()}] ${chunk.text}",
                                color = if (chunk.channel == RawCliOutputChannel.STDERR) RawStderrColor else RawStdoutColor,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(rawListState),
                        modifier = Modifier.align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .width(18.dp)
                            .padding(vertical = 6.dp, horizontal = 3.dp)
                            .background(CliScrollbarTrackColor, RoundedCornerShape(7.dp)),
                        style = CliOutputScrollbarStyle,
                    )
                }
            }
        }
    }
}

/** 物理目录树与逻辑资产组并排展示；两侧类型菜单都会自动保存到同一草稿。 */
@Composable
private fun RecognitionReviewPanel(
    session: AiRecognitionSessionSnapshot,
    onAssetKindChanged: (RecognizedAsset, RecognizedAssetKind) -> Unit,
    onPathKindChanged: (RecognitionPathEntry, RecognizedAssetKind) -> Unit,
    onMergeAssets: (Set<String>) -> Unit,
    onSplitAsset: (RecognizedAsset) -> Unit,
    onRemoveAsset: (RecognizedAsset) -> Unit,
    onUpsertExternalDependency: (String, String, RecognitionPathRole, SkillDependencyInclusionMode, String?) -> Unit,
    onRemoveExternalDependency: (String, String) -> Unit,
    onConfirmAsset: (RecognizedAsset) -> Unit,
    onRevokeAsset: (RecognizedAsset) -> Unit,
    onOpenAssetFolder: (RecognizedAsset) -> Unit,
    onPreviewAsset: (RecognizedAsset) -> Unit,
    onPreviewTreeFile: (RecognitionPathEntry) -> Unit,
    onOpenTreeFolder: (RecognitionPathEntry) -> Unit,
    modifier: Modifier,
) {
    if (session.draft == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("尚无识别草稿，请先开始识别。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    var selectedAssetIds by remember(session.draft.id) { mutableStateOf<Set<String>>(emptySet()) }
    /** 非空时在当前二级框内展示外部文件/目录依赖编辑卡片，不创建新的原生窗口。 */
    var dependencyEditorSource by remember(session.draft.id) { mutableStateOf<RecognitionPathEntry?>(null) }
    var focusedAssetId by remember(session.draft.id) { mutableStateOf<String?>(null) }
    /*
     * 物理路径选择独立于右侧资产组焦点：左键或右键目录/文件后持续保留高亮，确保上下文菜单
     * 明确作用于当前可见选择。路径只保存于窗口内存；真正标识或添加 Skill 依赖仍调用应用服务。
     */
    var selectedPath by remember(session.projectId) { mutableStateOf<String?>(null) }
    /*
     * 首次进入保持明确的“未展开”状态，让根节点显示 ▸ 且第一次点击一定是展开。展开集合按项目
     * 保留而不是按草稿 ID 重置，刷新结构后仍保留现场中继续存在的目录。
     */
    var expandedDirectories by remember(session.projectId) { mutableStateOf<Set<String>>(emptySet()) }
    var focusRequest by remember(session.draft.id) { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(session.draft.assets) {
        // 单条确认后立即从批量合并选择中移除该项，避免锁定资产仍以旧选中状态参与编辑动作。
        val mutableIds = session.draft.assets.filterNot(RecognizedAsset::userConfirmed).mapTo(hashSetOf(), RecognizedAsset::id)
        selectedAssetIds = selectedAssetIds.filterTo(linkedSetOf()) { it in mutableIds }
    }
    val directoriesWithChildren = remember(session.pathEntries) { recognitionDirectoriesWithChildren(session.pathEntries) }
    LaunchedEffect(session.pathEntries) {
        val existingDirectories = session.pathEntries
            .filter(RecognitionPathEntry::directory)
            .mapTo(hashSetOf(), RecognitionPathEntry::relativePath)
        // 刷新只移除已经不存在的路径；不能因为新草稿 ID 擅自折叠用户仍在查看的目录。
        expandedDirectories = expandedDirectories.filterTo(linkedSetOf()) { path -> path in existingDirectories }
        if (selectedPath != null && session.pathEntries.none { entry -> entry.relativePath == selectedPath }) {
            // 文件刷新后已不存在时清理旧选择，避免快速标识误作用于另一个同名或移动后的路径。
            selectedPath = null
        }
    }
    val visiblePathEntries = remember(session.pathEntries, expandedDirectories) {
        visibleRecognitionPathEntries(session.pathEntries, expandedDirectories)
    }
    val treeListState = rememberLazyListState()
    LaunchedEffect(focusRequest) {
        val targetPath = focusRequest?.first ?: return@LaunchedEffect
        val targetIndex = visiblePathEntries.indexOfFirst { it.relativePath == targetPath }
        if (targetIndex >= 0) {
            // 目录祖先已经在同一次点击中展开；动画滚动只改变界面视口，不触发磁盘访问或草稿写入。
            treeListState.animateScrollToItem(targetIndex)
        }
    }
    val directoryCount = session.pathEntries.count(RecognitionPathEntry::directory)
    val fileCount = session.pathEntries.size - directoryCount
    val hasSkill = remember(session.draft.assets) {
        session.draft.assets.any { asset -> asset.kind == RecognizedAssetKind.SKILL }
    }
    Box(modifier) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            Modifier.weight(1.25f).fillMaxHeight(),
            border = BorderStroke(1.dp, RecognitionBorder),
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("项目目录", fontWeight = FontWeight.SemiBold)
                        Text(
                            "$directoryCount 个目录 · $fileCount 个文件 · ${session.draft.assets.size} 个资产组",
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = {
                            expandedDirectories = session.pathEntries.filter(RecognitionPathEntry::directory)
                                .mapTo(linkedSetOf(), RecognitionPathEntry::relativePath)
                        },
                    ) { Text("全部展开", fontSize = 10.sp) }
                    TextButton(onClick = { expandedDirectories = emptySet() }) {
                        Text("全部折叠", fontSize = 10.sp)
                    }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "▸ 点击目录展开或折叠",
                        modifier = Modifier.weight(1f),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "点击右侧资产组自动展开并定位",
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = RecognitionBorder)
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f))) {
                    LazyColumn(
                        state = treeListState,
                        modifier = Modifier.fillMaxSize().padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
                    ) {
                        items(visiblePathEntries, key = RecognitionPathEntry::relativePath) { entry ->
                            /*
                             * 一个物理路径可能同时属于多个逻辑资产组。目录树当前展示的是置信度最高
                             * 资产的标签，因此“置空”也只移除这一个当前可见标签；若仍有其它资产组，
                             * 下一标签会自然显现，避免一次点击误删所有跨目录关系。
                             */
                            val displayedAsset = session.draft.assets
                                .filter { asset -> asset.id in entry.assetIds }
                                .maxByOrNull(RecognizedAsset::confidence)
                            PhysicalPathRow(
                                entry = entry,
                                displayName = recognitionTreeDisplayName(entry),
                                branchPrefix = recognitionTreeBranchPrefix(entry, session.pathEntries),
                                selected = entry.relativePath == selectedPath,
                                highlighted = focusedAssetId != null && focusedAssetId in entry.assetIds,
                                hasChildren = entry.relativePath in directoriesWithChildren,
                                expanded = entry.relativePath in expandedDirectories,
                                onSelected = {
                                    selectedPath = entry.relativePath
                                    // 用户主动选择物理路径后结束右侧资产定位态，避免同一树中出现两种高亮。
                                    focusedAssetId = null
                                },
                                onToggleExpanded = {
                                    expandedDirectories = if (entry.relativePath in expandedDirectories) {
                                        expandedDirectories - entry.relativePath
                                    } else {
                                        expandedDirectories + entry.relativePath
                                    }
                                },
                                onKindChanged = onPathKindChanged,
                                /*
                                 * 标准扫描 Skill/MCP/Rule 已经是项目事实，不属于可忽略的增强识别
                                 * 候选；目录树不能再提供“置空”入口，避免用户执行一个不会影响项目
                                 * 扫描结果、却会让整理视图暂时缺项的伪删除操作。
                                 */
                                onKindCleared = displayedAsset
                                    ?.takeUnless { asset -> asset.isEffectiveFromStandardScan() }
                                    ?.let { asset -> { onRemoveAsset(asset) } },
                                onViewContent = { onPreviewTreeFile(entry) },
                                onOpenFolder = { onOpenTreeFolder(entry) },
                                onAddToSkill = if (hasSkill) {
                                    { dependencyEditorSource = entry }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(treeListState),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp).width(10.dp),
                    )
                }
            }
        }
        Surface(
            Modifier.weight(0.9f).fillMaxHeight(),
            border = BorderStroke(1.dp, RecognitionBorder),
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("逻辑资产组（${session.draft.assets.size}）", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    OutlinedButton(
                        onClick = {
                            onMergeAssets(selectedAssetIds)
                            selectedAssetIds = emptySet()
                            focusedAssetId = null
                        },
                        enabled = selectedAssetIds.size >= 2,
                    ) { Text("合并所选", fontSize = 10.sp) }
                }
                HorizontalDivider(color = RecognitionBorder)
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(session.draft.assets, key = RecognizedAsset::id) { asset ->
                        LogicalAssetRow(
                            asset = asset,
                            selected = asset.id in selectedAssetIds,
                            focused = asset.id == focusedAssetId,
                            onSelectedChanged = { selected ->
                                selectedAssetIds = if (selected) selectedAssetIds + asset.id else selectedAssetIds - asset.id
                            },
                            onFocused = {
                                val targetPath = recognitionAssetFocusPath(asset, session.pathEntries)
                                focusedAssetId = asset.id
                                if (targetPath != null) {
                                    // 右侧资产定位同时选中对应物理路径，使定位结果和快速标识入口立即可见。
                                    selectedPath = targetPath
                                    expandedDirectories = expandedDirectories +
                                        recognitionDirectoriesToExpandForFocus(targetPath, session.pathEntries)
                                    // 递增请求序号保证连续点击同一资产时仍会重新定位，而不是被状态去重。
                                    focusRequest = targetPath to ((focusRequest?.second ?: 0) + 1)
                                }
                            },
                            onKindChanged = onAssetKindChanged,
                            onSplit = { onSplitAsset(asset) },
                            onRemove = { onRemoveAsset(asset) },
                            onConfirm = { onConfirmAsset(asset) },
                            onRevoke = { onRevokeAsset(asset) },
                            onOpenFolder = { onOpenAssetFolder(asset) },
                            onPreview = { onPreviewAsset(asset) },
                            onRemoveExternalDependency = { sourcePath ->
                                onRemoveExternalDependency(asset.id, sourcePath)
                            },
                        )
                        HorizontalDivider(color = RecognitionBorder)
                    }
                }
            }
        }
    }
        dependencyEditorSource?.let { sourceEntry ->
            SkillExternalDependencyEditor(
                sourceEntry = sourceEntry,
                skills = session.draft.assets.filter { it.kind == RecognizedAssetKind.SKILL },
                onConfirm = { skillId, role, mode, targetPath ->
                    onUpsertExternalDependency(
                        skillId,
                        sourceEntry.relativePath,
                        role,
                        mode,
                        targetPath,
                    )
                    dependencyEditorSource = null
                },
                onDismiss = { dependencyEditorSource = null },
            )
        }
    }
}

/**
 * 在增强识别二级框内编辑“普通文件/目录快照 → Skill”的外部依赖映射。
 *
 * UI 只收集用户意图，不读取文件、不计算 Hash；项目边界、链接、实时 Hash、目标碰撞和持久化事务
 * 全部交给应用服务。使用当前窗口内遮罩卡片，避免再创建容易被父子窗口层级遮挡的原生对话框。
 */
@Composable
private fun SkillExternalDependencyEditor(
    sourceEntry: RecognitionPathEntry,
    skills: List<RecognizedAsset>,
    onConfirm: (String, RecognitionPathRole, SkillDependencyInclusionMode, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    /*
     * Desktop clickable 默认会在 hover/press 时绘制状态色。遮罩和卡片这里的 clickable 只负责
     * “背景点击关闭 / 卡片点击不穿透”，不属于可操作按钮，因此必须关闭 indication；否则鼠标
     * 移入卡片后整张不透明 surface 会被状态层染成与半透明遮罩接近的颜色。
     */
    val scrimInteractionSource = remember { MutableInteractionSource() }
    val cardInteractionSource = remember { MutableInteractionSource() }
    var selectedSkillId by remember(sourceEntry.relativePath, skills) {
        mutableStateOf(skills.firstOrNull()?.id)
    }
    var skillMenuExpanded by remember { mutableStateOf(false) }
    var roleMenuExpanded by remember { mutableStateOf(false) }
    var selectedRole by remember(sourceEntry.relativePath) { mutableStateOf(RecognitionPathRole.RESOURCE) }
    var inclusionMode by remember(sourceEntry.relativePath) {
        mutableStateOf(SkillDependencyInclusionMode.VENDOR_INTO_SKILL)
    }
    var targetPath by remember(sourceEntry.relativePath) {
        mutableStateOf(defaultExternalDependencyTarget(RecognitionPathRole.RESOURCE, sourceEntry.relativePath))
    }
    val selectedSkill = skills.firstOrNull { skill -> skill.id == selectedSkillId }
    val existing: SkillExternalDependency? = selectedSkill?.externalDependencies?.firstOrNull { dependency ->
        dependency.sourceRelativePath.equals(sourceEntry.relativePath, ignoreCase = true)
    }
    LaunchedEffect(selectedSkillId, sourceEntry.relativePath) {
        val current = skills.firstOrNull { skill -> skill.id == selectedSkillId }
            ?.externalDependencies
            ?.firstOrNull { dependency ->
                dependency.sourceRelativePath.equals(sourceEntry.relativePath, ignoreCase = true)
            }
        selectedRole = current?.role ?: RecognitionPathRole.RESOURCE
        inclusionMode = current?.inclusionMode ?: SkillDependencyInclusionMode.VENDOR_INTO_SKILL
        targetPath = current?.targetRelativePath
            ?: defaultExternalDependencyTarget(selectedRole, sourceEntry.relativePath)
    }

    Box(
        Modifier.fillMaxSize()
            /*
             * 遮罩使用与窗口内其它确认层一致的对比度。原来的 28% 浅遮罩叠加默认 tonalElevation
             * 会让卡片和下层内容混成一片灰；这里让背景明确后退，卡片再使用不透明 surface。
            */
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable(
                interactionSource = scrimInteractionSource,
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            Modifier.widthIn(min = 500.dp, max = 620.dp)
                // 卡片自身消费点击，防止确认字段操作穿透到遮罩并关闭编辑器。
                .clickable(
                    interactionSource = cardInteractionSource,
                    indication = null,
                    onClick = {},
                ),
            shape = RoundedCornerShape(12.dp),
            // 显式不透明表面且不叠加主题色调，避免弹窗在浅色主题下呈现灰蒙半透明效果。
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 0.dp,
            shadowElevation = 14.dp,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    when {
                        existing != null -> "编辑 Skill 外部依赖"
                        sourceEntry.directory -> "添加外部文件夹到 Skill"
                        else -> "添加外部文件到 Skill"
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                )
                Text(
                    sourceEntry.relativePath,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "确认只保存识别关系并刷新项目发现，不修改来源；选择“随 Skill 发布”后，" +
                        if (sourceEntry.directory) {
                            "文件夹按受限递归快照在中央导入 staging 中物化。"
                        } else {
                            "文件只在中央导入 staging 中物化。"
                        },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Box {
                    OutlinedButton(onClick = { skillMenuExpanded = true }, enabled = skills.isNotEmpty()) {
                        Text("所属 Skill：${selectedSkill?.name ?: "没有可选 Skill"}")
                    }
                    DropdownMenu(expanded = skillMenuExpanded, onDismissRequest = { skillMenuExpanded = false }) {
                        skills.forEach { skill ->
                            DropdownMenuItem(
                                text = { Text(skill.name) },
                                onClick = {
                                    selectedSkillId = skill.id
                                    skillMenuExpanded = false
                                },
                            )
                        }
                    }
                }

                Box {
                    OutlinedButton(onClick = { roleMenuExpanded = true }) {
                        Text("${if (sourceEntry.directory) "文件夹" else "文件"}用途：${selectedRole.displayName}")
                    }
                    DropdownMenu(expanded = roleMenuExpanded, onDismissRequest = { roleMenuExpanded = false }) {
                        EXTERNAL_DEPENDENCY_ROLES.forEach { role ->
                            DropdownMenuItem(
                                text = { Text(role.displayName) },
                                onClick = {
                                    selectedRole = role
                                    if (inclusionMode == SkillDependencyInclusionMode.VENDOR_INTO_SKILL) {
                                        targetPath = defaultExternalDependencyTarget(role, sourceEntry.relativePath)
                                    }
                                    roleMenuExpanded = false
                                },
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkillDependencyInclusionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = inclusionMode == mode,
                            onClick = {
                                inclusionMode = mode
                                if (mode == SkillDependencyInclusionMode.REFERENCE_ONLY) {
                                    targetPath = ""
                                } else if (targetPath.isBlank()) {
                                    targetPath = defaultExternalDependencyTarget(selectedRole, sourceEntry.relativePath)
                                }
                            },
                            label = { Text(mode.displayName) },
                        )
                    }
                }

                if (inclusionMode == SkillDependencyInclusionMode.VENDOR_INTO_SKILL) {
                    OutlinedTextField(
                        value = targetPath,
                        onValueChange = { targetPath = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(if (sourceEntry.directory) "Skill 内目标文件夹路径" else "Skill 内目标相对路径")
                        },
                        supportingText = {
                            Text("必须位于 Skill 根内；禁止绝对路径、..、目标重叠和覆盖已有内容。")
                        },
                        singleLine = true,
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            selectedSkillId?.let { skillId ->
                                onConfirm(
                                    skillId,
                                    selectedRole,
                                    inclusionMode,
                                    targetPath.takeIf {
                                        inclusionMode == SkillDependencyInclusionMode.VENDOR_INTO_SKILL
                                    },
                                )
                            }
                        },
                        enabled = selectedSkillId != null &&
                            (inclusionMode == SkillDependencyInclusionMode.REFERENCE_ONLY || targetPath.isNotBlank()),
                    ) {
                        Text(if (existing == null) "确认添加" else "保存修改")
                    }
                }
            }
        }
    }
}

/** 根据用户选择的用途给出可修改的 Skill 根内默认位置；扩展名不决定发布权限。 */
private fun defaultExternalDependencyTarget(role: RecognitionPathRole, sourceRelativePath: String): String {
    val fileName = sourceRelativePath.substringAfterLast('/').substringAfterLast('\\')
    val directory = when (role) {
        RecognitionPathRole.SCRIPT -> "scripts"
        RecognitionPathRole.FIXTURE -> "evals"
        RecognitionPathRole.RESOURCE -> "assets"
        RecognitionPathRole.REFERENCE,
        RecognitionPathRole.CONFIG,
        RecognitionPathRole.CONTENT,
        -> "references"
        else -> "assets"
    }
    return "$directory/$fileName"
}

/**
 * 保证物理目录树右键菜单打开前先切换当前选中路径。
 *
 * 右键菜单动作、蓝色选中高亮和随后打开的“添加到 Skill”编辑器必须始终指向同一行。选择回调
 * 同步更新 Compose 状态，不访问磁盘；只有选择成功后才允许打开菜单，避免异常时显示错误对象菜单。
 *
 * @param onSelected 把本次右键行设为当前路径并清理旧资产定位高亮的同步回调。
 * @param openMenu 在当前指针位置打开菜单的回调，只能在选择完成后调用一次。
 */
internal fun selectRecognitionPathBeforeOpeningContextMenu(
    onSelected: () -> Unit,
    openMenu: () -> Unit,
) {
    onSelected()
    openMenu()
}

@Composable
private fun PhysicalPathRow(
    entry: RecognitionPathEntry,
    displayName: String,
    branchPrefix: String,
    selected: Boolean,
    highlighted: Boolean,
    hasChildren: Boolean,
    expanded: Boolean,
    onSelected: () -> Unit,
    onToggleExpanded: () -> Unit,
    onKindChanged: (RecognitionPathEntry, RecognizedAssetKind) -> Unit,
    onKindCleared: (() -> Unit)?,
    onViewContent: () -> Unit,
    onOpenFolder: () -> Unit,
    onAddToSkill: (() -> Unit)?,
) {
    var menuExpanded by remember(entry.relativePath) { mutableStateOf(false) }
    val hoverInteractionSource = remember(entry.relativePath) { MutableInteractionSource() }
    val hovered by hoverInteractionSource.collectIsHoveredAsState()
    val rowBackground = when {
        selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f)
        highlighted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f)
        hovered -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f)
        else -> Color.Transparent
    }
    AppContextMenuArea(
        key = entry.relativePath,
        items = {
            buildList {
                if (!entry.directory) add(AppContextMenuItem("view", "查看内容", onClick = onViewContent))
                add(
                    AppContextMenuItem(
                        "open-folder",
                        if (entry.directory) "打开文件夹" else "打开所在文件夹",
                        onClick = onOpenFolder,
                    ),
                )
                onAddToSkill?.let { addToSkill ->
                    add(
                        AppContextMenuItem(
                            id = "add-to-skill",
                            label = if (entry.directory) "添加文件夹到 Skill" else "添加文件到 Skill",
                            onClick = addToSkill,
                        ),
                    )
                }
            }
        },
        onOpen = {
            selectRecognitionPathBeforeOpeningContextMenu(
                onSelected = onSelected,
                openMenu = {},
            )
        },
    ) {
        Row(
            Modifier.fillMaxWidth()
                /*
                 * Desktop 的目录树必须提供鼠标经过反馈；稳定的 InteractionSource 只收集当前行
                 * Hover 状态，不触发磁盘读取、草稿保存或目录展开。
                 */
                .hoverable(hoverInteractionSource)
                .background(rowBackground, RoundedCornerShape(5.dp))
                .padding(vertical = 4.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        // 树形前缀使用等宽字符明确表达兄弟节点是否延续，比单纯增加空白缩进更容易追踪深层目录。
        Text(
            branchPrefix,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.72f),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
        )
        Row(
            modifier = Modifier.weight(1f)
                .clickable {
                    onSelected()
                    if (entry.directory) onToggleExpanded()
                }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    !entry.directory -> " "
                    !hasChildren -> "·"
                    expanded -> "▾"
                    else -> "▸"
                },
                modifier = Modifier.width(18.dp),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Box(
                modifier = Modifier.width(34.dp).height(20.dp).background(
                    color = if (entry.directory) Color(0xFFFFE7A3) else Color(0xFFE2E8F0),
                    shape = RoundedCornerShape(4.dp),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (entry.directory) "DIR" else entry.relativePath.substringAfterLast('.', "FILE").uppercase().take(4),
                    color = if (entry.directory) Color(0xFF854D0E) else Color(0xFF475569),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.sp,
                )
            }
            Spacer(Modifier.width(7.dp))
            Text(
                displayName,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 11.sp,
                fontWeight = if (entry.directory) FontWeight.SemiBold else FontWeight.Normal,
            )
            if (entry.assetIds.size > 1) {
                Text(
                    "${entry.assetIds.size} 组",
                    modifier = Modifier.background(
                        MaterialTheme.colorScheme.tertiaryContainer,
                        RoundedCornerShape(10.dp),
                    ).padding(horizontal = 6.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    fontSize = 8.sp,
                )
                Spacer(Modifier.width(5.dp))
            }
        }
            Box {
                val hasKind = entry.suggestedKind != null
                Surface(
                    modifier = Modifier.clickable {
                        // 从标签按钮进入也同步选中路径，关闭菜单后仍能看到明确的点击反馈。
                        onSelected()
                        menuExpanded = true
                    },
                    color = if (hasKind) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    contentColor = if (hasKind) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    border = BorderStroke(
                        1.dp,
                        if (hasKind) MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f) else RecognitionBorder,
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        entry.suggestedKind?.displayName ?: "+ 标签",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        fontSize = 9.sp,
                        fontWeight = if (hasKind) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
                KindMenu(
                    expanded = menuExpanded,
                    onDismiss = { menuExpanded = false },
                    onSelected = { kind ->
                        menuExpanded = false
                        onKindChanged(entry, kind)
                    },
                    onCleared = onKindCleared?.let { clear ->
                        {
                            menuExpanded = false
                            clear()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun LogicalAssetRow(
    asset: RecognizedAsset,
    selected: Boolean,
    focused: Boolean,
    onSelectedChanged: (Boolean) -> Unit,
    onFocused: () -> Unit,
    onKindChanged: (RecognizedAsset, RecognizedAssetKind) -> Unit,
    onSplit: () -> Unit,
    onRemove: () -> Unit,
    onConfirm: () -> Unit,
    onRevoke: () -> Unit,
    onOpenFolder: () -> Unit,
    onPreview: () -> Unit,
    onRemoveExternalDependency: (String) -> Unit,
) {
    var menuExpanded by remember(asset.id) { mutableStateOf(false) }
    val standardEffective = asset.isEffectiveFromStandardScan()
    Column(
        Modifier.fillMaxWidth()
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent)
            .clickable(onClick = onFocused)
            .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = selected, onCheckedChange = onSelectedChanged, enabled = !asset.userConfirmed)
            Column(Modifier.weight(1f)) {
                Text(asset.name, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text(
                    asset.rootRelativePath ?: "跨目录资产",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                OutlinedButton(onClick = { menuExpanded = true }, enabled = !asset.userConfirmed) {
                    Text(asset.kind.displayName, fontSize = 10.sp)
                }
                KindMenu(
                    expanded = menuExpanded,
                    onDismiss = { menuExpanded = false },
                    onSelected = { kind ->
                        menuExpanded = false
                        onKindChanged(asset, kind)
                    },
                )
            }
        }
        Text(
            "${asset.source.name} · 置信度 ${(asset.confidence * 100).toInt()}% · ${asset.members.size} 个成员",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        asset.warnings.firstOrNull()?.let { Text(it, fontSize = 10.sp, color = Color(0xFFB45309)) }
        asset.externalDependencies.forEach { dependency ->
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${dependency.sourceKind.displayName} · ${dependency.role.displayName} · " +
                        "${dependency.sourceRelativePath} → " +
                        (dependency.targetRelativePath ?: "仅引用"),
                    modifier = Modifier.weight(1f),
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { onRemoveExternalDependency(dependency.sourceRelativePath) }) {
                    Text("移除引用", fontSize = 9.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = onPreview) { Text("查看内容", fontSize = 10.sp) }
            OutlinedButton(onClick = onOpenFolder) { Text("打开文件夹", fontSize = 10.sp) }
            if (asset.userConfirmed) {
                // 取消确认只撤销应用内事实并持久记录 REVOKED，不删除资产对应的本地目录或文件。
                OutlinedButton(onClick = onRevoke) {
                    Text("取消确认", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                }
            } else if (standardEffective) {
                // 普通扫描已经形成项目制品；这里展示事实状态，不再制造第二次“必须确认”的错觉。
                OutlinedButton(onClick = {}, enabled = false) {
                    Text("标准扫描已生效", fontSize = 10.sp)
                }
            } else {
                Button(onClick = onConfirm, enabled = asset.kind != RecognizedAssetKind.OTHER) {
                    Text(if (asset.kind == RecognizedAssetKind.IGNORE) "确认忽略" else "确认此项", fontSize = 10.sp)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onSplit, enabled = !asset.userConfirmed && asset.members.size > 1) {
                Text("拆分成员", fontSize = 10.sp)
            }
            /*
             * 标准扫描项不展示移除操作：它并不是 AI 标签，而且从增强识别中隐藏也不会改变项目
             * 扫描事实。普通候选仍允许持久忽略，已确认候选继续显示禁用状态并要求先取消确认。
             */
            if (!standardEffective) {
                TextButton(onClick = onRemove, enabled = !asset.userConfirmed) {
                    Text(
                        "移除标签",
                        fontSize = 10.sp,
                        color = if (asset.userConfirmed) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
            }
            if (asset.kind in CENTRAL_SUPPORTED_KINDS) {
                val effective = asset.userConfirmed || standardEffective
                Text(
                    when {
                        asset.userConfirmed -> confirmedDiscoveryLabel(asset.kind)
                        standardEffective -> standardDiscoveryLabel(asset.kind)
                        else -> "单项确认后自动归集"
                    },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    color = if (effective) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontWeight = if (effective) FontWeight.SemiBold else FontWeight.Normal,
                )
            } else if (asset.userConfirmed) {
                Text(
                    "已进入项目资产明细",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    color = Color(0xFF15803D),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * 资产内容只读预览窗口。
 *
 * 左侧清单和右侧正文都通过 [AiRecognitionSessionManager] 进入应用服务读取，Compose 不直接访问项目
 * 文件。文件正文只保存在当前窗口状态中，关闭后释放，不进入识别会话、SQLite 或普通日志。
 */
@Composable
private fun AssetContentPreviewDialog(
    asset: RecognizedAsset,
    runId: String,
    manager: AiRecognitionSessionManager,
    onOpenFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    var inspection by remember(runId, asset.id) { mutableStateOf<RecognizedAssetPreview?>(null) }
    var inspectionError by remember(runId, asset.id) { mutableStateOf<String?>(null) }
    var selectedPath by remember(runId, asset.id) { mutableStateOf<String?>(null) }
    var textPreview by remember(runId, asset.id) { mutableStateOf<RecognizedAssetTextPreview?>(null) }
    var textError by remember(runId, asset.id) { mutableStateOf<String?>(null) }
    val fileListState = rememberLazyListState()

    LaunchedEffect(runId, asset.id) {
        inspection = null
        inspectionError = null
        runCatching { manager.inspectAsset(runId, asset.id) }
            .onSuccess { result ->
                inspection = result
                // 优先展示最能解释 Skill/Rule 用途的标准入口，其次才选择清单中的第一个普通文件。
                selectedPath = result.entries.firstOrNull { entry ->
                    !entry.directory && entry.relativePath.substringAfterLast('/').equals("SKILL.md", ignoreCase = true)
                }?.relativePath ?: result.entries.firstOrNull { !it.directory }?.relativePath
            }
            .onFailure { error -> inspectionError = error.message ?: error::class.simpleName }
    }

    LaunchedEffect(runId, asset.id, selectedPath) {
        val path = selectedPath ?: return@LaunchedEffect
        textPreview = null
        textError = null
        runCatching { manager.readAssetText(runId, asset.id, path) }
            .onSuccess { textPreview = it }
            .onFailure { error -> textError = error.message ?: error::class.simpleName }
    }

    DialogWindow(
        onCloseRequest = onDismiss,
        title = "查看资产内容 - ${asset.name}",
        state = rememberDialogState(width = 1120.dp, height = 720.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(asset.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Text(
                            "${asset.kind.displayName} · 只读预览 · 文件正文不会保存到应用数据库",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onOpenFolder) { Text("打开本地文件夹") }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = RecognitionBorder)
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        modifier = Modifier.weight(0.42f).fillMaxHeight(),
                        border = BorderStroke(1.dp, RecognitionBorder),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            Text(
                                "资产文件（${inspection?.entries?.size ?: 0}）",
                                modifier = Modifier.padding(10.dp),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                            )
                            HorizontalDivider(color = RecognitionBorder)
                            Box(Modifier.fillMaxSize()) {
                                when {
                                    inspectionError != null -> Text(
                                        "读取失败：$inspectionError",
                                        modifier = Modifier.padding(12.dp),
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 11.sp,
                                    )
                                    inspection == null -> Text(
                                        "正在读取资产清单……",
                                        modifier = Modifier.padding(12.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 11.sp,
                                    )
                                    else -> LazyColumn(
                                        state = fileListState,
                                        modifier = Modifier.fillMaxSize().padding(end = 12.dp, bottom = 28.dp),
                                    ) {
                                        items(inspection!!.entries, key = { it.relativePath }) { entry ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth()
                                                    .background(
                                                        if (selectedPath == entry.relativePath) {
                                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                                        } else {
                                                            Color.Transparent
                                                        },
                                                    )
                                                    .then(
                                                        if (!entry.directory) Modifier.clickable { selectedPath = entry.relativePath }
                                                        else Modifier,
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(if (entry.directory) "DIR" else "FILE", fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    entry.relativePath,
                                                    modifier = Modifier.weight(1f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontSize = 10.sp,
                                                )
                                                entry.sizeBytes?.let { size ->
                                                    Text(formatPreviewSize(size), fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                        }
                                    }
                                }
                                if (inspection != null) {
                                    VerticalScrollbar(
                                        adapter = rememberScrollbarAdapter(fileListState),
                                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp).width(10.dp),
                                    )
                                    if (inspection!!.truncated) {
                                        Text(
                                            "清单超过 500 项，已截断；可打开本地文件夹查看完整内容。",
                                            modifier = Modifier.align(Alignment.BottomStart)
                                                .fillMaxWidth()
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                                .padding(7.dp),
                                            fontSize = 9.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Surface(
                        modifier = Modifier.weight(0.58f).fillMaxHeight(),
                        border = BorderStroke(1.dp, RecognitionBorder),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            Text(
                                selectedPath ?: "选择左侧文件查看正文",
                                modifier = Modifier.padding(10.dp),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            HorizontalDivider(color = RecognitionBorder)
                            Box(Modifier.fillMaxSize().background(RawConsoleBackground).padding(12.dp)) {
                                when {
                                    selectedPath == null -> Text("资产中没有可预览的普通文件。", color = RawStdoutColor, fontSize = 11.sp)
                                    textError != null -> Text("无法预览：$textError", color = RawStderrColor, fontSize = 11.sp)
                                    textPreview == null -> Text("正在读取文件……", color = RawStdoutColor, fontSize = 11.sp)
                                    else -> {
                                        val verticalState = rememberScrollState()
                                        val horizontalState = rememberScrollState()
                                        SelectionContainer {
                                            Text(
                                                buildString {
                                                    if (textPreview!!.truncated) append("[文件超过 512 KiB，以下仅显示开头内容]\n\n")
                                                    append(textPreview!!.content)
                                                },
                                                modifier = Modifier.fillMaxSize()
                                                    .verticalScroll(verticalState)
                                                    .horizontalScroll(horizontalState),
                                                color = RawStdoutColor,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                softWrap = false,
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
    }
}

/**
 * 左侧目录树单文件只读预览窗口。
 *
 * 与资产预览使用相同的 512 KiB、二进制检测、项目边界和链接限制，但不要求文件已经属于某个逻辑
 * 资产组。正文只保存在该窗口的 Compose 状态中，关闭窗口后释放。
 */
@Composable
private fun TreeFileContentPreviewDialog(
    entry: RecognitionPathEntry,
    runId: String,
    manager: AiRecognitionSessionManager,
    onOpenFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    var textPreview by remember(runId, entry.relativePath) { mutableStateOf<RecognizedAssetTextPreview?>(null) }
    var textError by remember(runId, entry.relativePath) { mutableStateOf<String?>(null) }

    LaunchedEffect(runId, entry.relativePath) {
        textPreview = null
        textError = null
        runCatching { manager.readRecognitionText(runId, entry.relativePath) }
            .onSuccess { textPreview = it }
            .onFailure { error -> textError = error.message ?: error::class.simpleName }
    }

    DialogWindow(
        onCloseRequest = onDismiss,
        title = "查看文件内容 - ${entry.relativePath.substringAfterLast('/')}",
        state = rememberDialogState(width = 980.dp, height = 700.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            entry.relativePath.substringAfterLast('/'),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 17.sp,
                        )
                        Text(
                            "${entry.relativePath} · 只读预览 · 正文不会保存到应用数据库",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(onClick = onOpenFolder) { Text("打开所在文件夹") }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = RecognitionBorder)
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    border = BorderStroke(1.dp, RecognitionBorder),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Box(Modifier.fillMaxSize().background(RawConsoleBackground).padding(12.dp)) {
                        when {
                            textError != null -> Text("无法预览：$textError", color = RawStderrColor, fontSize = 11.sp)
                            textPreview == null -> Text("正在读取文件……", color = RawStdoutColor, fontSize = 11.sp)
                            else -> {
                                val verticalState = rememberScrollState()
                                val horizontalState = rememberScrollState()
                                SelectionContainer {
                                    Text(
                                        buildString {
                                            if (textPreview!!.truncated) {
                                                append("[文件超过 512 KiB，以下仅显示开头内容]\n\n")
                                            }
                                            append(textPreview!!.content)
                                        },
                                        modifier = Modifier.fillMaxSize()
                                            .verticalScroll(verticalState)
                                            .horizontalScroll(horizontalState),
                                        color = RawStdoutColor,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        softWrap = false,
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

/** 把文件字节数压缩成预览清单中的短文本；这里只影响展示，不参与 Hash 或协议判定。 */
private fun formatPreviewSize(sizeBytes: Long): String = when {
    sizeBytes < 1024 -> "$sizeBytes B"
    sizeBytes < 1024 * 1024 -> "${sizeBytes / 1024} KiB"
    else -> "${sizeBytes / (1024 * 1024)} MiB"
}

/**
 * 资产类型选择菜单。
 *
 * [onCleared] 只在物理目录树已经存在可见标签时传入；右侧资产组继续使用独立的“移除标签”操作。
 * “置空”复用资产移除服务，因此会记录项目级忽略决策，而不是仅在 Compose 内存中隐藏标签。
 */
@Composable
private fun KindMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onSelected: (RecognizedAssetKind) -> Unit,
    onCleared: (() -> Unit)? = null,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        onCleared?.let { clear ->
            DropdownMenuItem(
                text = { Text("置空", color = MaterialTheme.colorScheme.error) },
                onClick = clear,
            )
            HorizontalDivider(color = RecognitionBorder)
        }
        /*
         * RUNTIME_STATE 是旧草稿兼容枚举，新版不再把运行参数文件作为独立资产，因此人工标签菜单
         * 也不能重新创建该类型；旧记录会由服务层在读取或重新扫描时归并/清理。
         */
        RecognizedAssetKind.entries
            .filterNot { kind -> kind == RecognizedAssetKind.RUNTIME_STATE }
            .forEach { kind ->
            DropdownMenuItem(text = { Text(kind.displayName) }, onClick = { onSelected(kind) })
        }
    }
}

private val RUNNING_RECOGNITION_STATES = setOf(
    RecognitionRunStatus.SCANNING,
    RecognitionRunStatus.QUEUED,
    RecognitionRunStatus.AI_ANALYZING,
    RecognitionRunStatus.CANCEL_REQUESTED,
    RecognitionRunStatus.CANCELLING,
)

/** 已经真正进入 CLI 生命周期的状态；用于决定增强识别窗口是否展示 CLI 页签。 */
private val AI_RECOGNITION_STATES = setOf(
    RecognitionRunStatus.QUEUED,
    RecognitionRunStatus.AI_ANALYZING,
    RecognitionRunStatus.CANCEL_REQUESTED,
    RecognitionRunStatus.CANCELLING,
    RecognitionRunStatus.CANCELLED,
    RecognitionRunStatus.CANCEL_FAILED,
    RecognitionRunStatus.SOURCE_CHANGED_DURING_RUN,
)

/** CLI 事件时间只展示到秒；完整时区和纳秒仍保留在内存模型及原始导出中。 */
private val CLI_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

/** 手动操作项使用本地时间展示，包含日期以便用户判断一条长期忽略记录是否仍然有效。 */
private val MANUAL_OPERATION_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** 第一版只有这三种确认资产会自动进入既有项目归集/发现缓存。 */
private val CENTRAL_SUPPORTED_KINDS = setOf(
    RecognizedAssetKind.SKILL,
    RecognizedAssetKind.MCP_CONFIG,
    RecognizedAssetKind.RULE,
)

/** 根据制品库现有产品用语说明确认后的自动去向。 */
private fun confirmedDiscoveryLabel(kind: RecognizedAssetKind): String = when (kind) {
    RecognizedAssetKind.SKILL -> "已进入项目 Skill 归集"
    RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.RULE -> "已进入项目发现"
    else -> "仅项目资产"
}

/** 说明该制品已由普通扫描直接进入项目发现，不需要把 AI 候选再确认为第二份资产。 */
private fun standardDiscoveryLabel(kind: RecognizedAssetKind): String = when (kind) {
    RecognizedAssetKind.SKILL -> "标准扫描已进入项目 Skill 归集"
    RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.RULE -> "标准扫描已进入项目发现"
    else -> "标准扫描已生效"
}

/**
 * 打开绑定增强识别窗口的 Swing 保存文件选择器。
 *
 * @param projectName 仅用于生成不含路径信息的默认文件名。
 * @param owner 当前增强识别 [DialogWindow] 对应的 AWT 组件；禁止传 `null`，否则文件选择器可能
 * 被二级窗口遮挡并把焦点错误归还给主应用。
 * @return 用户确认的目标文件；取消选择时返回 `null`。本方法不创建文件、不写入输出。
 */
private fun chooseRawOutputTarget(projectName: String, owner: Component): File? {
    val safeName = projectName.replace(Regex("[^A-Za-z0-9._-]"), "-").ifBlank { "project" }
    val chooser = JFileChooser().apply {
        dialogTitle = "导出 CLI 原始输出"
        selectedFile = File("$safeName-ai-recognition-output.txt")
    }
    return if (chooser.showSaveDialog(owner) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}
