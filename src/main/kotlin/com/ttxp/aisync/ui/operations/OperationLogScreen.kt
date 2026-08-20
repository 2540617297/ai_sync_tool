package com.ttxp.aisync.ui.operations

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.OperationsDashboardService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.OperationsDashboardSnapshot
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJobHistoryItem
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.awt.Cursor
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val OperationBorder = Color(0xFFDDE3EC)
private val OperationHeaderBackground = Color(0xFFF4F6F9)
/** 操作记录选中行的背景跟随全局主题容器色。 */
private val OperationSelectedBackground: Color
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
/** 操作记录选中指示条和主操作按钮跟随全局主题主色。 */
private val OperationSelectedIndicator: Color
    @Composable get() = MaterialTheme.colorScheme.primary
private val OperationSuccess = Color(0xFF238B57)
private val OperationSuccessBackground = Color(0xFFE9F7EF)
private val OperationWarning = Color(0xFFB76A16)
private val OperationWarningBackground = Color(0xFFFFF3E2)
private val OperationDanger = Color(0xFFC13C47)
private val OperationDangerBackground = Color(0xFFFDECEE)
private val OperationMuted = Color(0xFF6E7785)
/** 批次详情抽屉初始宽度比项目页详情更宽，为完整 Hash、计划 ID 和恢复路径留出可读空间。 */
private val OperationDrawerDefaultWidth = 440.dp
/** 首次打开占页面七成高度，在保留主列表上下文的同时减少审计字段的初始滚动距离。 */
private const val OperationDrawerDefaultHeightFraction = 0.70f
/** 抽屉最小宽度保证字段标签、关闭按钮和短 Hash 仍可正常阅读。 */
private val OperationDrawerMinimumWidth = 320.dp
/** 抽屉最大宽度限制覆盖范围，避免完全遮住左侧同步批次列表。 */
private val OperationDrawerMaximumWidth = 720.dp
/** 左边缘拖动命中区；视觉线保持 1dp，透明区域提高鼠标操作容错。 */
private val OperationDrawerResizeHandleWidth = 10.dp
/** 上边缘垂直拖动命中区；抽屉底边固定，行为与普通窗口上边框一致。 */
private val OperationDrawerResizeHandleHeight = 10.dp
/** 左上角同时调整宽高的命中区，略大于单轴手柄交叉区域以便准确抓取。 */
private val OperationDrawerCornerResizeHandleSize = 16.dp
/** 抽屉最小高度保证标题、关闭按钮和至少一组审计字段仍然可见。 */
private val OperationDrawerMinimumHeight = 320.dp
/** 页头“刷新”“详情”和右侧状态徽标统一采用 Material 按钮默认高度。 */
private val OperationHeaderActionHeight = 40.dp
/** 详情按钮与右侧终态徽标使用相同固定宽度，确保两个相邻控件的左右边界整齐。 */
private val OperationHeaderActionWidth = 64.dp
/** 左侧批次列表保留紧凑状态高度，避免批次记录因页头尺寸调整而被额外撑高。 */
private val OperationCompactStatusHeight = 32.dp

/**
 * 一级“操作日志”页面，把原来的逐条日志时间线和任务历史统一为作业批次视图。
 *
 * 一个左侧批次对应用户的一次确认操作，可以包含多个项目级 `sync_job`；右侧操作表合并展示这些
 * 作业关联的全部 `sync_execution`。`sync_job` 仍是安全执行与恢复边界，页面聚合不会改变其状态。
 * 页面只读取 [OperationsDashboardService] 快照，不直接访问 SQLite、项目文件或恢复目录；刷新也只
 * 重新加载审计数据，不触发同步、回滚或恢复。页面不会展示项目配置正文、CLI 原始输出或密钥值。
 *
 * @param operationsService 只读加载作业历史与安全审计字段的应用服务。
 * @param isActive 当前是否为侧栏可见页面；变为 false 时必须关闭抽屉，避免保留页面被压缩到
 * 0×0 后继续使用失效布局尺寸。
 */
@Composable
fun OperationLogScreen(
    operationsService: OperationsDashboardService,
    isActive: Boolean = true,
) {
    var snapshot by remember { mutableStateOf<OperationsDashboardSnapshot?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    // 非 null 时显示批次回滚二次确认；只有确认按钮才会进入 IO 恢复流程。
    var pendingRollbackBatchId by remember { mutableStateOf<String?>(null) }
    var selectedBatchId by remember { mutableStateOf<String?>(null) }
    // 当前打开技术详情抽屉的批次 ID；与列表选择分离，关闭抽屉不会丢失当前批次定位。
    var detailBatchId by remember { mutableStateOf<String?>(null) }
    // 用户拖动后的抽屉宽度在当前应用进程内保留，关闭再打开不会突然恢复默认尺寸。
    var detailDrawerWidth by remember { mutableStateOf(OperationDrawerDefaultWidth) }
    // null 表示使用约半页高的默认值；用户首次上下拖动后保存明确高度。
    var detailDrawerHeight by remember { mutableStateOf<Dp?>(null) }
    var query by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf<ArtifactType?>(null) }
    var selectedStatus by remember { mutableStateOf<SyncJobStatus?>(null) }
    // 每次成功刷新推进版本，驱动保留状态的 LazyColumn 主动回到首项；仅重组不能解除稳定 key 的旧行锚点。
    var batchListRefreshVersion by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()

    /**
     * 主动读取最新持久化快照；失败时保留旧数据，避免短暂数据库异常清空用户正在查看的批次。
     * 该函数必须从 UI 协程调用，实际数据库读取固定切换到 IO 调度器。
     */
    fun refresh() {
        if (isLoading) return
        // 刷新会替换整份持久化快照，先关闭旧抽屉，避免加载期间继续展示刷新前的作业阶段和 Hash。
        detailBatchId = null
        scope.launch {
            isLoading = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { operationsService.loadSnapshot() } }
                .onSuccess { loaded ->
                    snapshot = loaded
                    // 刷新语义是查看最新持久化事实；筛选继续保留，但选择必须切到筛选结果中的最新批次，
                    // 否则左侧即使出现新记录，右侧仍会停留在刷新前的旧作业。
                    selectedBatchId = latestVisibleOperationBatchId(
                        snapshot = loaded,
                        query = query,
                        artifactType = selectedType,
                        status = selectedStatus,
                    )
                    batchListRefreshVersion = if (batchListRefreshVersion == Long.MAX_VALUE) {
                        0L
                    } else {
                        batchListRefreshVersion + 1L
                    }
                }
                .onFailure { error -> errorMessage = error.message ?: "操作日志加载失败。" }
            isLoading = false
        }
    }

    /** 打开当前批次统一备份目录；失败保留现有日志快照供用户继续查看审计路径。 */
    fun openBatchBackup(batchId: String) {
        if (isLoading) return
        scope.launch {
            isLoading = true
            errorMessage = null
            statusMessage = null
            runCatching { withContext(Dispatchers.IO) { operationsService.openBatchBackupDirectory(batchId) } }
                .onSuccess { path -> statusMessage = "已打开本次操作备份：$path" }
                .onFailure { error -> errorMessage = error.message ?: "打开本次操作备份失败。" }
            isLoading = false
        }
    }

    /** 二次确认后的历史回滚；成功后立即重载持久化终态，避免旧按钮仍保持可点击。 */
    fun rollbackSelectedBatch(batchId: String) {
        if (isLoading) return
        pendingRollbackBatchId = null
        scope.launch {
            isLoading = true
            errorMessage = null
            statusMessage = null
            runCatching { withContext(Dispatchers.IO) { operationsService.rollbackBatch(batchId) } }
                .onSuccess { result ->
                    statusMessage = "已回滚 ${result.revertedJobIds.size} 个项目作业到本次同步前状态。"
                    snapshot = withContext(Dispatchers.IO) { operationsService.loadSnapshot() }
                    detailBatchId = null
                }
                .onFailure { error -> errorMessage = error.message ?: "历史回滚失败，请保留现场并查看详情。" }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        // 页面首次访问加载一次；根级 RetainedContentHost 会在后续侧栏往返时保留选择和筛选现场。
        refresh()
    }

    LaunchedEffect(isActive) {
        // RetainedContentHost 会保留页面 Composition，但非活动页面只有 0×0；先关闭抽屉可避免零高度计算。
        if (!isActive) detailBatchId = null
    }

    val visibleBatches = filterOperationBatches(
        batches = groupOperationBatches(snapshot?.recentJobs.orEmpty()),
        query = query,
        artifactType = selectedType,
        status = selectedStatus,
    )
    val selected = visibleBatches.firstOrNull { it.id == selectedBatchId } ?: visibleBatches.firstOrNull()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OperationLogHeader()
            OperationLogToolbar(
                query = query,
                selectedType = selectedType,
                selectedStatus = selectedStatus,
                onQueryChanged = {
                    query = it
                    detailBatchId = null
                },
                onTypeSelected = {
                    selectedType = it
                    detailBatchId = null
                },
                onStatusSelected = {
                    selectedStatus = it
                    detailBatchId = null
                },
            )
            errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            statusMessage?.let { Text(it, color = OperationSuccess, fontSize = 12.sp) }

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                OperationBatchList(
                    batches = visibleBatches,
                    selectedBatchId = selected?.id,
                    refreshVersion = batchListRefreshVersion,
                    isLoading = isLoading,
                    onRefresh = ::refresh,
                    onSelected = {
                        selectedBatchId = it.id
                        // 切换批次时关闭旧抽屉，避免抽屉内容与新的列表高亮指向不同批次。
                        detailBatchId = null
                    },
                    modifier = Modifier.weight(0.9f).fillMaxHeight(),
                )
                OperationBatchDetail(
                    item = selected,
                    onDetail = { selected?.let { detailBatchId = it.id } },
                    onOpenBackup = { selected?.let { openBatchBackup(it.id) } },
                    onRollback = { selected?.let { pendingRollbackBatchId = it.id } },
                    isBusy = isLoading,
                    modifier = Modifier.weight(1.9f).fillMaxHeight(),
                )
            }
            snapshot?.let {
                Text(
                    "日志加载于 ${formatOperationInstant(it.loadedAt)}；按操作批次聚合，不回显配置正文或环境变量密钥。",
                    color = OperationMuted,
                    fontSize = 10.sp,
                )
            }
        }

        val detailBatch = visibleBatches.firstOrNull { it.id == detailBatchId }
        // 非活动页面或窗口过渡期的零尺寸布局不组合抽屉，作为导航切换的同步安全兜底。
        if (shouldComposeOperationDrawer(isActive, maxWidth, maxHeight, detailBatch != null)) {
            val batch = detailBatch
                ?: error("抽屉组合条件与选中批次状态不一致。")
            val density = LocalDensity.current
            // 窗口缩小时实时限制旧高度，避免抽屉超出当前页面；窗口恢复后保留用户最近设置值。
            val resolvedDrawerHeight = detailDrawerHeight
                ?.coerceAtMost(maxHeight)
                ?: defaultOperationDrawerHeight(maxHeight)
            // 透明遮罩位于页面内容之上、抽屉之下；抽屉外点击只关闭，不再透传给底层列表和筛选器。
            Box(
                modifier = Modifier.fillMaxSize().pointerInput(batch.id) {
                    detectTapGestures(onTap = { detailBatchId = null })
                },
            )
            OperationAuditDrawer(
                item = batch,
                onDismiss = { detailBatchId = null },
                onHorizontalDrag = { deltaPixels ->
                    val deltaDp = with(density) { deltaPixels.toDp().value }
                    detailDrawerWidth = resizeOperationDrawer(detailDrawerWidth, deltaDp)
                },
                onVerticalDrag = { deltaPixels ->
                    val deltaDp = with(density) { deltaPixels.toDp().value }
                    detailDrawerHeight = resizeOperationDrawerHeight(
                        current = resolvedDrawerHeight,
                        verticalDeltaDp = deltaDp,
                        availableHeight = maxHeight,
                    )
                },
                onDiagonalDrag = { deltaX, deltaY ->
                    val deltaXDp = with(density) { deltaX.toDp().value }
                    val deltaYDp = with(density) { deltaY.toDp().value }
                    val resized = resizeOperationDrawerFromTopLeft(
                        currentWidth = detailDrawerWidth,
                        currentHeight = resolvedDrawerHeight,
                        horizontalDeltaDp = deltaXDp,
                        verticalDeltaDp = deltaYDp,
                        availableHeight = maxHeight,
                    )
                    detailDrawerWidth = resized.first
                    detailDrawerHeight = resized.second
                },
                modifier = Modifier.align(Alignment.BottomEnd).width(detailDrawerWidth).height(resolvedDrawerHeight),
            )
        }

        val rollbackBatch = visibleBatches.firstOrNull { it.id == pendingRollbackBatchId }
        if (rollbackBatch != null) {
            // FAILED/ROLLED_BACK 项目没有净写入，确认文案只统计真正需要逆向恢复的成功或续作作业。
            val rollbackJobCount = rollbackBatch.jobs.count {
                it.job.status in setOf(SyncJobStatus.SUCCEEDED, SyncJobStatus.REVERTING)
            }
            AlertDialog(
                onDismissRequest = { if (!isLoading) pendingRollbackBatchId = null },
                title = { Text("回滚本次同步？") },
                text = {
                    Text(
                        "将按备份恢复 $rollbackJobCount 个成功项目作业的文件和执行前同步基线。" +
                            "若目标在同步后被人工修改，回滚会安全失败且不会强制覆盖。",
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { rollbackSelectedBatch(rollbackBatch.id) },
                        enabled = !isLoading,
                    ) { Text("确认回滚") }
                },
                dismissButton = {
                    TextButton(
                        onClick = { pendingRollbackBatchId = null },
                        enabled = !isLoading,
                    ) { Text("取消") }
                },
            )
        }
    }
}

/** 页面专属标题栏；批次相关操作跟随右侧当前批次标题展示，不放在页面总标题中。 */
@Composable
private fun OperationLogHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("操作日志", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("按同步批次查看任务历史和执行明细", color = OperationMuted, fontSize = 13.sp)
    }
}

/**
 * 顶部查询区；三个条件只过滤内存快照，不触发数据库查询。
 * 搜索框与两个筛选器按确认稿保持 2.5:1:1 的稳定比例，避免宽窗口下搜索框吞占全部空间，
 * 也避免窗口缩窄时筛选按钮仅剩文字宽度而破坏工具栏的视觉层级。
 */
@Composable
private fun OperationLogToolbar(
    query: String,
    selectedType: ArtifactType?,
    selectedStatus: SyncJobStatus?,
    onQueryChanged: (String) -> Unit,
    onTypeSelected: (ArtifactType?) -> Unit,
    onStatusSelected: (SyncJobStatus?) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OperationSearchField(
            value = query,
            onValueChange = onQueryChanged,
            modifier = Modifier.weight(2.5f),
        )
        OperationFilterMenu(
            label = selectedType?.displayName ?: "全部类型",
            options = listOf(null to "全部类型") + ArtifactType.entries.map { it to it.displayName },
            onSelected = onTypeSelected,
            modifier = Modifier.weight(1f),
        )
        OperationFilterMenu(
            label = selectedStatus?.displayName ?: "全部结果",
            options = listOf(null to "全部结果") + SyncJobStatus.entries.map { it to it.displayName },
            onSelected = onStatusSelected,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 紧凑搜索框使用 BasicTextField 明确控制 48dp 高度和垂直居中，避免 Material 表单默认内边距
 * 在工作台工具栏中产生裁切。输入值允许为空，不做持久化。
 */
@Composable
private fun OperationSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier.height(48.dp),
        color = Color.White,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, OperationBorder),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxSize(),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text("搜索项目、制品、路径或错误", fontSize = 11.sp, color = OperationMuted)
                    }
                    innerTextField()
                }
            },
        )
    }
}

/** 通用紧凑筛选菜单；null 选项表示不限制对应维度。 */
@Composable
private fun <T> OperationFilterMenu(
    label: String,
    options: List<Pair<T?, String>>,
    onSelected: (T?) -> Unit,
    modifier: Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("$label  ▾", fontSize = 11.sp)
        }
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

/** 左侧 Git 提交式批次列表；选择行只切换右侧详情，不执行任何管理动作。 */
@Composable
private fun OperationBatchList(
    batches: List<OperationLogBatch>,
    selectedBatchId: String?,
    refreshVersion: Long,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onSelected: (OperationLogBatch) -> Unit,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(refreshVersion) {
        // 稳定 key 会在首部插入新批次时保留旧行的视觉位置；成功刷新后显式归零，确保“最新记录在前”
        // 不只是数据顺序正确，而是用户无需向上滚动即可看到并核对最新批次。
        if (batches.isNotEmpty()) listState.scrollToItem(0)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("同步批次", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(
                onClick = onRefresh,
                enabled = !isLoading,
                modifier = Modifier.height(OperationHeaderActionHeight),
            ) {
                Text(if (isLoading) "刷新中…" else "刷新", fontSize = 10.sp)
            }
        }
        Text("一个批次对应一次同步任务，最新记录在前", fontSize = 10.sp, color = OperationMuted)
        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color.White,
            border = BorderStroke(1.dp, OperationBorder),
            shape = RoundedCornerShape(8.dp),
        ) {
            if (batches.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (isLoading) "正在加载同步批次…" else "没有符合条件的同步记录。", color = OperationMuted)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(batches, key = OperationLogBatch::id) { item ->
                        OperationBatchRow(
                            item = item,
                            selected = item.id == selectedBatchId,
                            onSelected = { onSelected(item) },
                        )
                        HorizontalDivider(color = OperationBorder)
                    }
                }
            }
        }
    }
}

/** 单个同步批次摘要；状态、操作统计与错误摘要都来自同一作业快照。 */
@Composable
private fun OperationBatchRow(
    item: OperationLogBatch,
    selected: Boolean,
    onSelected: () -> Unit,
) {
    val statusColors = operationStatusColors(item.status)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 以内容的最小固有高度约束整行，使选中指示条能随时间、摘要等内容完整延伸。
            .height(IntrinsicSize.Min)
            .background(if (selected) OperationSelectedBackground else Color.Transparent)
            .clickable(onClick = onSelected),
    ) {
        if (selected) {
            Box(
                Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(OperationSelectedIndicator),
            )
        }
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(operationBatchTitle(item), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                OperationStatusBadge(item.status.displayName, statusColors)
            }
            Text(
                "${item.projectSummary} · ${item.artifactTypeSummary} · ${shortBatchId(item.id)}",
                fontSize = 10.sp,
                color = OperationMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                // 时间紧跟操作完成统计，用户扫读一行即可同时识别同步内容、完成度和发生时间。
                "${item.errorSummary ?: summarizeOperationBatch(item)} · 时间 ${formatOperationInstant(item.createdAt)}",
                fontSize = 10.sp,
                color = if (item.errorSummary == null) OperationMuted else OperationDanger,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 右侧批次内容页；展示本次同步或受审计移除操作，技术字段由页头“详情”按钮打开独立抽屉。 */
@Composable
private fun OperationBatchDetail(
    item: OperationLogBatch?,
    onDetail: () -> Unit,
    onOpenBackup: () -> Unit,
    onRollback: () -> Unit,
    isBusy: Boolean,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        color = Color.White,
        border = BorderStroke(1.dp, OperationBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        if (item == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("请选择一个操作批次查看详情。", color = OperationMuted)
            }
        } else {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OperationBatchDetailHeader(item, onDetail, onOpenBackup, onRollback, isBusy)
                HorizontalDivider(color = OperationBorder)
                Text("本次操作内容", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                OperationTable(item.operations, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

/** 详情页头展示项目、制品类型、作业 ID、时间、耗时和终态。 */
@Composable
private fun OperationBatchDetailHeader(
    item: OperationLogBatch,
    onDetail: () -> Unit,
    onOpenBackup: () -> Unit,
    onRollback: () -> Unit,
    isBusy: Boolean,
) {
    val colors = operationStatusColors(item.status)
    Row(
        modifier = Modifier.fillMaxWidth(),
        // 标题区域占据剩余宽度，固定间距会把详情按钮向左收，并与状态徽标形成清晰分组。
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${item.projectSummary} · ${operationBatchActionLabel(item)}",
                    modifier = Modifier.weight(1f),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = onDetail,
                    modifier = Modifier
                        .width(OperationHeaderActionWidth)
                        .height(OperationHeaderActionHeight),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OperationSelectedIndicator,
                        contentColor = Color.White,
                    ),
                    // 64dp 固定宽度需缩小 Material 默认横向留白，确保两个汉字完整居中而不被裁切。
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text("详情", fontSize = 10.sp)
                }
                OutlinedButton(
                    onClick = onOpenBackup,
                    // 独立 MCP 移除没有同步基线回滚元数据，但只要审计保存了受验证 before 路径，仍应
                    // 允许打开统一批次备份目录；应用服务会再次限制路径边界和文件存在性。
                    enabled = !isBusy && item.operations.any { operation ->
                        operation.backupPath != null || operation.rollbackMetadataCaptured
                    },
                    modifier = Modifier.height(OperationHeaderActionHeight),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) { Text("备份文件夹", fontSize = 10.sp) }
                OutlinedButton(
                    onClick = onRollback,
                    enabled = !isBusy && item.canRollback,
                    modifier = Modifier.height(OperationHeaderActionHeight),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) { Text("回滚", fontSize = 10.sp) }
            }
            Text(
                "${shortBatchId(item.id)}   ${formatOperationInstant(item.createdAt)}   ${formatBatchDuration(item)}",
                color = OperationMuted,
                fontSize = 10.sp,
            )
        }
        OperationStatusBadge(
            label = item.status.displayName,
            colors = colors,
            modifier = Modifier.width(OperationHeaderActionWidth),
            height = OperationHeaderActionHeight,
        )
    }
}

/** 操作明细表；固定权重防止长路径挤压阶段和结果列。 */
@Composable
private fun OperationTable(operations: List<SyncExecutionRecord>, modifier: Modifier) {
    // 主下发列表与抽屉各自维护展开状态；切换批次时操作集合变化，自动收起旧批次记录。
    var expandedOperationId by remember(operations) { mutableStateOf<String?>(null) }
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().background(OperationHeaderBackground).padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OperationCell("制品 / Version", 1.15f, header = true)
            OperationCell("工具", 0.58f, header = true)
            OperationCell("动作", 0.55f, header = true)
            OperationCell("目标路径", 1.55f, header = true)
            OperationCell("结果", 0.62f, header = true)
        }
        if (operations.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("该批次没有操作明细。", color = OperationMuted)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(operations, key = SyncExecutionRecord::id) { operation ->
                    val expanded = operation.id == expandedOperationId
                    OperationTableRow(
                        operation = operation,
                        expanded = expanded,
                        onToggle = {
                            expandedOperationId = toggleExpandedOperation(expandedOperationId, operation.id)
                        },
                    )
                    if (expanded) {
                        Column(
                            modifier = Modifier.fillMaxWidth().background(OperationHeaderBackground)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text("操作 Hash", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            OperationHashDetails(operation)
                        }
                    }
                    HorizontalDivider(color = OperationBorder)
                }
            }
        }
    }
}

/**
 * 单条制品操作展示安全摘要，并作为行内 Hash 详情的点击入口。
 * 整行只切换运行期展开状态，不执行同步、文件访问或数据库查询。
 */
@Composable
private fun OperationTableRow(
    operation: SyncExecutionRecord,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val result = operationResult(operation)
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1.15f).padding(end = 8.dp)) {
            Text(operation.artifactName, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("v ${operation.activeVersionId.take(8)}", fontSize = 9.sp, color = OperationMuted)
        }
        OperationCell(inferTargetTool(operation.targetPath), 0.58f)
        OperationCell(operationTypeLabel(operation.operationType), 0.55f)
        OperationCell(operation.targetPath.toString(), 1.55f, monospace = true)
        Row(
            modifier = Modifier.weight(0.62f).padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(result.label, fontSize = 10.sp, color = result.color, fontWeight = FontWeight.SemiBold)
            Text(if (expanded) "⌃" else "⌄", fontSize = 11.sp, color = OperationMuted)
        }
    }
}

/** 表格通用单元格；所有内容保持单行并在空间不足时省略。 */
@Composable
private fun RowScope.OperationCell(
    text: String,
    weight: Float,
    header: Boolean = false,
    monospace: Boolean = false,
    color: Color = Color.Unspecified,
    bold: Boolean = false,
) {
    Text(
        text = text,
        modifier = Modifier.weight(weight).padding(end = 8.dp),
        fontSize = if (header) 10.sp else 10.sp,
        fontWeight = if (header || bold) FontWeight.SemiBold else FontWeight.Normal,
        fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * 按项目页制品详情的交互方式，从页面右侧覆盖展示当前操作批次的技术审计信息。
 *
 * 抽屉只读取已加载的持久化快照，不访问项目文件，不提供恢复、打开目录或复制密钥等动作。
 * Hash、计划 ID、作业 ID 和恢复路径允许文本选择，便于排障时准确引用；关闭仅清理 UI 状态。
 *
 * @param item 当前用户操作批次，至少包含一个项目作业。
 * @param onDismiss 关闭抽屉回调，无 IO 和持久化副作用。
 * @param onHorizontalDrag 左边缘每次拖动的水平物理像素位移；向右为正，由页面换算并限幅宽度。
 * @param onVerticalDrag 上边缘每次拖动的垂直物理像素位移；向下为正，由页面换算并限幅高度。
 * @param onDiagonalDrag 左上角每次拖动的水平和垂直物理像素位移，用于同时调整宽高。
 * @param modifier 抽屉在页面右侧的尺寸与对齐约束。
 */
@Composable
private fun OperationAuditDrawer(
    item: OperationLogBatch,
    onDismiss: () -> Unit,
    onHorizontalDrag: (Float) -> Unit,
    onVerticalDrag: (Float) -> Unit,
    onDiagonalDrag: (Float, Float) -> Unit,
    modifier: Modifier,
) {
    // 操作 Hash 默认全部收起；同一时刻只展开一项，避免多条完整 Hash 和路径把其它 Skill 推得过远。
    var expandedOperationId by remember(item.id) { mutableStateOf<String?>(null) }
    Box(modifier) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.White,
            border = BorderStroke(1.dp, OperationBorder),
            shadowElevation = 10.dp,
        ) {
            Column(Modifier.padding(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("批次详情", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${shortBatchId(item.id)} · ${item.status.displayName}",
                        fontSize = 11.sp,
                        color = OperationMuted,
                    )
                }
                TextButton(onClick = onDismiss) { Text("×", fontSize = 20.sp) }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = OperationBorder)
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item { OperationAuditField("批次 ID", item.id, monospace = true) }
                item { OperationAuditField("开始时间", formatOperationInstant(item.createdAt)) }
                item { OperationAuditField("完成时间", item.completedAt?.let(::formatOperationInstant) ?: "执行中") }
                item { OperationAuditField("批次耗时", formatBatchDuration(item)) }
                item { OperationAuditField("项目作业", "${item.jobs.size} 个") }
                item.errorSummary?.let { error ->
                    item { OperationAuditField("错误摘要", error, color = OperationDanger) }
                }
                firstRecoveryPath(item.operations)?.let { recoveryPath ->
                    item { OperationAuditField("恢复路径", recoveryPath, monospace = true) }
                }

                item {
                    Text("作业记录", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                items(item.jobs, key = { "job:${it.job.id}" }) { history ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "${history.job.projectName} · ${history.job.status.displayName}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OperationAuditField("计划 ID", history.job.planId, monospace = true)
                        OperationAuditField("作业 ID", history.job.id, monospace = true)
                    }
                    HorizontalDivider(modifier = Modifier.padding(top = 10.dp), color = OperationBorder)
                }

                item {
                    Text("操作 Hash", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                items(item.operations, key = { "operation:${it.id}" }) { operation ->
                    OperationAuditRecord(
                        operation = operation,
                        expanded = operation.id == expandedOperationId,
                        onToggle = {
                            expandedOperationId = toggleExpandedOperation(expandedOperationId, operation.id)
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(top = 10.dp), color = OperationBorder)
                }
            }
            }
        }
        OperationDrawerResizeHandle(
            onHorizontalDrag = onHorizontalDrag,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        OperationDrawerVerticalResizeHandle(
            onVerticalDrag = onVerticalDrag,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        OperationDrawerCornerResizeHandle(
            onDiagonalDrag = onDiagonalDrag,
            modifier = Modifier.align(Alignment.TopStart),
        )
    }
}

/**
 * 批次详情抽屉左边缘的水平拖动手柄。
 *
 * 手柄使用系统水平缩放指针；拖动只回传像素位移，不访问业务数据。最新回调通过
 * [rememberUpdatedState] 保持，避免抽屉宽度重组时中断正在进行的拖动。
 */
@Composable
private fun OperationDrawerResizeHandle(
    onHorizontalDrag: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnHorizontalDrag by rememberUpdatedState(onHorizontalDrag)
    Box(
        modifier = modifier
            .width(OperationDrawerResizeHandleWidth)
            .fillMaxHeight()
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    currentOnHorizontalDrag(dragAmount.x)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(OperationBorder))
    }
}

/**
 * 批次详情抽屉上边缘的垂直拖动手柄。
 *
 * 抽屉使用右下角锚定：向下拖动上边缘会收短，向上拖动会扩展，底边位置保持稳定。实际高度约束
 * 由父页面根据当前可用空间统一处理，手柄本身不持有业务或尺寸状态。
 */
@Composable
private fun OperationDrawerVerticalResizeHandle(
    onVerticalDrag: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnVerticalDrag by rememberUpdatedState(onVerticalDrag)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(OperationDrawerResizeHandleHeight)
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    currentOnVerticalDrag(dragAmount.y)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(OperationBorder))
    }
}

/**
 * 抽屉左上角的双轴缩放手柄，行为与普通窗口左上角缩放区域一致。
 *
 * 每次拖动同时回传 X/Y 像素位移；父页面在同一次状态更新中计算宽度和高度，避免先后更新造成
 * 抽屉抖动。左上角手柄最后绘制，因此会覆盖单轴手柄的交叉区域并接管该区域的指针事件。
 */
@Composable
private fun OperationDrawerCornerResizeHandle(
    onDiagonalDrag: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDiagonalDrag by rememberUpdatedState(onDiagonalDrag)
    Box(
        modifier = modifier
            .width(OperationDrawerCornerResizeHandleSize)
            .height(OperationDrawerCornerResizeHandleSize)
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.NW_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    currentOnDiagonalDrag(dragAmount.x, dragAmount.y)
                }
            },
    )
}

/** 展示抽屉中的单个审计字段；长 ID、Hash 和路径允许换行且可选择。 */
@Composable
private fun OperationAuditField(
    label: String,
    value: String,
    monospace: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 10.sp, color = OperationMuted)
        SelectionContainer {
            Text(
                value,
                fontSize = 11.sp,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                color = color,
            )
        }
    }
}

/**
 * 单条同步操作的行内可展开技术记录。
 *
 * 收起时只展示 Skill 名称、目标工具、动作和结果，便于快速扫描；点击后在当前行正下方插入阶段、
 * 路径和完整 Hash，LazyColumn 会重新测量该项并把后续行整体下移，不使用覆盖层。展开内容不展示
 * 配置正文、CLI 原始输出或 SecretRef 值。
 */
@Composable
private fun OperationAuditRecord(
    operation: SyncExecutionRecord,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val result = operationResult(operation)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    operation.artifactName,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${inferTargetTool(operation.targetPath)} · ${operationTypeLabel(operation.operationType)}",
                    fontSize = 10.sp,
                    color = OperationMuted,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(result.label, fontSize = 10.sp, color = result.color, fontWeight = FontWeight.SemiBold)
                Text(if (expanded) "⌃" else "⌄", fontSize = 12.sp, color = OperationMuted)
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().background(OperationHeaderBackground).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                OperationHashDetails(operation)
            }
        }
    }
}

/**
 * 主下发列表和详情抽屉共用的操作 Hash 内容。
 *
 * 字段全部来自持久化 [SyncExecutionRecord]，只读展示执行阶段、目标及恢复证据；不展示配置正文、
 * CLI 原始输出或 SecretRef 值。共用组件确保两个入口的审计内容和脱敏边界始终一致。
 */
@Composable
private fun OperationHashDetails(operation: SyncExecutionRecord) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        OperationAuditField("阶段", operation.stage.name, monospace = true)
        OperationAuditField("目标路径", operation.targetPath.toString(), monospace = true)
        if (operation.isMcpRemovalAudit()) {
            OperationAuditField("执行前 Server Hash", operation.expectedServerHashForRemoval(), monospace = true)
            operation.expectedContainerHash?.let { OperationAuditField("执行前共享文件 Hash", it, monospace = true) }
            operation.actualContainerHash?.let { OperationAuditField("执行后共享文件 Hash", it, monospace = true) }
        } else if (operation.isSkillRemovalAudit()) {
            OperationAuditField("移除前目录 Hash", operation.expectedTargetHash ?: operation.expectedCentralHash, monospace = true)
        } else {
            OperationAuditField("中央 Hash", operation.expectedCentralHash, monospace = true)
            operation.expectedTargetHash?.let { OperationAuditField("执行前目标 Hash", it, monospace = true) }
        }
        operation.actualTargetHash?.let { OperationAuditField("执行后目标 Hash", it, monospace = true) }
        operation.backupPath?.let { OperationAuditField("备份路径", it.toString(), monospace = true) }
        operation.rollbackPath?.let { OperationAuditField("Rollback 路径", it.toString(), monospace = true) }
        operation.stagingPath?.let { OperationAuditField("Staging 路径", it.toString(), monospace = true) }
        operation.errorMessage?.let { OperationAuditField("操作错误", it, color = OperationDanger) }
    }
}

/**
 * 终态徽标只表达持久化作业状态，不参与恢复或重试决策。
 *
 * @param label 持久化作业状态的显示名称，不可为空。
 * @param colors 当前状态对应的前景色与背景色。
 * @param modifier 调整徽标外部尺寸或布局位置；调用方不得借此改变状态语义。
 * @param height 徽标高度；列表默认使用紧凑高度，详情页头传入操作按钮高度以保持对齐。
 */
@Composable
private fun OperationStatusBadge(
    label: String,
    colors: OperationStatusColors,
    modifier: Modifier = Modifier,
    height: Dp = OperationCompactStatusHeight,
) {
    Surface(
        modifier = modifier.height(height),
        color = colors.background,
        shape = RoundedCornerShape(7.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = colors.foreground,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * 把项目级作业按持久化批次 ID 聚合为用户操作批次。
 *
 * 同一批次的作业按创建时间排序，批次整体按最早作业时间倒序。批次 ID 由执行入口明确写入；旧记录
 * batch_id 是唯一聚合依据，因此本函数不会使用时间间隔或项目名称猜测合并关系。
 */
internal fun groupOperationBatches(jobs: List<SyncJobHistoryItem>): List<OperationLogBatch> = jobs
    .groupBy { it.job.batchId }
    .map { (batchId, batchJobs) ->
        OperationLogBatch(batchId, batchJobs.sortedBy { it.job.createdAt })
    }
    .sortedByDescending(OperationLogBatch::createdAt)

/**
 * 返回一次刷新完成后应默认选中的最新可见批次。
 *
 * 查询和类型/状态筛选属于用户当前页面上下文，刷新不能擅自清空；因此先按既有规则过滤，再选择已经
 * 按创建时间倒序排列的首项。没有匹配批次时返回 null，右侧详情随之进入空状态。
 */
internal fun latestVisibleOperationBatchId(
    snapshot: OperationsDashboardSnapshot,
    query: String,
    artifactType: ArtifactType?,
    status: SyncJobStatus?,
): String? = filterOperationBatches(
    batches = groupOperationBatches(snapshot.recentJobs),
    query = query,
    artifactType = artifactType,
    status = status,
).firstOrNull()?.id

/**
 * 根据抽屉左边缘的水平拖动距离计算新宽度。
 *
 * 左边缘向右拖动时可用内容变窄，因此从当前宽度减去正位移；向左拖动则扩展。结果固定限制在
 * 320–720dp，既保证技术字段可读，也避免覆盖整个同步批次列表。函数无 UI 和 IO 副作用。
 *
 * @param current 当前抽屉宽度。
 * @param horizontalDeltaDp 本次拖动的水平 dp 位移，向右为正。
 * @return 完成方向换算和上下限约束后的新宽度。
 */
internal fun resizeOperationDrawer(current: Dp, horizontalDeltaDp: Float): Dp =
    (current.value - horizontalDeltaDp)
        .coerceIn(OperationDrawerMinimumWidth.value, OperationDrawerMaximumWidth.value)
        .dp

/**
 * 计算详情抽屉首次打开时的默认高度。
 *
 * 常规窗口取页面可用高度的一半；窗口较矮时仍尽量满足 320dp 最小可读高度，但绝不超过页面本身。
 * 该值只用于用户尚未手动调整高度的首次状态，后续打开优先恢复用户设置。
 */
internal fun defaultOperationDrawerHeight(availableHeight: Dp): Dp {
    require(availableHeight > 0.dp) { "操作日志抽屉的可用高度必须大于 0dp。" }
    val minimumHeight = minOf(OperationDrawerMinimumHeight, availableHeight)
    return (availableHeight * OperationDrawerDefaultHeightFraction).coerceAtLeast(minimumHeight)
}

/**
 * 判断当前布局是否允许组合详情抽屉。
 *
 * RetainedContentHost 会把非活动页面约束为 0×0 但继续组合。抽屉高度计算要求正尺寸，因此必须同时
 * 验证页面活动状态、宽高和有效批次选择；该判断是防止侧栏切换时闪退的同步兜底。
 */
internal fun shouldComposeOperationDrawer(
    isActive: Boolean,
    availableWidth: Dp,
    availableHeight: Dp,
    hasSelectedBatch: Boolean,
): Boolean = isActive && availableWidth > 0.dp && availableHeight > 0.dp && hasSelectedBatch

/**
 * 根据抽屉上边缘的垂直拖动距离计算新高度。
 *
 * 抽屉底边固定，因此向下拖动上边缘会减少高度，向上拖动会增加高度。最大值使用当前页面实时可用高度；当窗口本身低于
 * 320dp 时，最小值同步降到可用高度，避免 `coerceIn` 产生无效区间或抽屉溢出页面。
 *
 * @param current 当前抽屉高度。
 * @param verticalDeltaDp 上边缘本次垂直 dp 位移，向下为正。
 * @param availableHeight 当前操作日志页面可供抽屉使用的总高度，必须大于 0dp。
 * @return 完成方向换算和页面边界约束后的新高度。
 * @throws IllegalArgumentException [availableHeight] 不大于 0dp 时抛出，调用方不得创建不可见抽屉。
 */
internal fun resizeOperationDrawerHeight(
    current: Dp,
    verticalDeltaDp: Float,
    availableHeight: Dp,
): Dp {
    require(availableHeight > 0.dp) { "操作日志抽屉的可用高度必须大于 0dp。" }
    val minimumHeight = minOf(OperationDrawerMinimumHeight, availableHeight)
    return (current.value - verticalDeltaDp)
        .coerceIn(minimumHeight.value, availableHeight.value)
        .dp
}

/**
 * 计算左上角双轴拖动后的抽屉尺寸。
 *
 * 抽屉右下角保持固定：X 向右会缩窄、向左会加宽；Y 向下会收短、向上会增高。宽高分别复用
 * 单轴约束函数，并在同一次调用中返回，供 UI 原子更新两个尺寸状态。
 *
 * @return `first` 为新宽度，`second` 为新高度。
 */
internal fun resizeOperationDrawerFromTopLeft(
    currentWidth: Dp,
    currentHeight: Dp,
    horizontalDeltaDp: Float,
    verticalDeltaDp: Float,
    availableHeight: Dp,
): Pair<Dp, Dp> =
    resizeOperationDrawer(currentWidth, horizontalDeltaDp) to
        resizeOperationDrawerHeight(currentHeight, verticalDeltaDp, availableHeight)

/**
 * 计算“操作 Hash”手风琴下一次展开项。
 *
 * 点击当前项会收起，点击其它项会直接切换，确保最多只有一条完整技术记录展开。ID 仅用于运行期
 * UI 状态，不参与作业查询、执行、Hash 判断或恢复。
 */
internal fun toggleExpandedOperation(currentOperationId: String?, clickedOperationId: String): String? {
    require(clickedOperationId.isNotBlank()) { "待展开的同步操作 ID 不能为空。" }
    return if (currentOperationId == clickedOperationId) null else clickedOperationId
}

/**
 * 在已经聚合的操作批次上执行组合筛选。
 *
 * 搜索覆盖批次、项目、作业/计划 ID、制品名、目标路径、阶段和错误摘要；函数纯内存、无副作用，
 * 可供单元测试验证过滤语义。空查询匹配全部，类型或状态为 null 表示不限制对应维度。
 */
internal fun filterOperationBatches(
    batches: List<OperationLogBatch>,
    query: String,
    artifactType: ArtifactType?,
    status: SyncJobStatus?,
): List<OperationLogBatch> {
    val keyword = query.trim()
    return batches.filter { item ->
        (artifactType == null || item.jobs.any { it.job.artifactType == artifactType }) &&
            (status == null || item.status == status) &&
            (keyword.isBlank() || buildList {
                add(item.id)
                item.jobs.forEach { history ->
                    add(history.job.projectName)
                    add(history.job.id)
                    add(history.job.planId)
                    history.job.errorMessage?.let(::add)
                }
                item.operations.forEach { operation ->
                    add(operation.artifactName)
                    add(operation.targetPath.toString())
                    add(operation.stage.name)
                    operation.errorMessage?.let(::add)
                }
            }.any { it.contains(keyword, ignoreCase = true) })
    }
}

/** 返回左侧批次的紧凑操作汇总，例如“新增 1 · 更新 3 · 4/4 完成”。 */
internal fun summarizeOperationBatch(item: OperationLogBatch): String {
    val counts = item.operations.groupingBy(SyncExecutionRecord::operationType).eachCount()
    val operationParts = listOf(
        SyncOperationType.CREATE to "新增",
        SyncOperationType.UPDATE to "更新",
        SyncOperationType.DELETE to "删除",
        SyncOperationType.NO_CHANGE to "无变化",
        SyncOperationType.CONFLICT to "冲突",
    ).mapNotNull { (type, label) -> counts[type]?.takeIf { it > 0 }?.let { "$label $it" } }
    val completed = item.operations.count {
        it.stage in setOf(SyncExecutionStage.SUCCEEDED, SyncExecutionStage.TOOL_VALIDATED, SyncExecutionStage.SKIPPED)
    }
    return (operationParts + "$completed/${item.operations.size} 完成").joinToString(" · ")
}

/** 批次标题只概括操作数量，具体制品名称在右侧表格完整列出。 */
internal fun operationBatchTitle(item: OperationLogBatch): String =
    when {
        item.operations.all(SyncExecutionRecord::isMcpRemovalAudit) -> "移除 ${item.operations.size} 项 MCP"
        item.operations.all(SyncExecutionRecord::isSkillRemovalAudit) -> "移除 ${item.operations.size} 项 Skill"
        else -> "同步 ${item.operations.size} 项 ${item.artifactTypeSummary}"
    }

/** 批次详情标题区分独立 Skill/MCP 移除审计与普通同步，不把物理删除表述成项目同步。 */
internal fun operationBatchActionLabel(item: OperationLogBatch): String =
    when {
        item.operations.all(SyncExecutionRecord::isMcpRemovalAudit) -> "MCP 移除"
        item.operations.all(SyncExecutionRecord::isSkillRemovalAudit) -> "Skill 移除"
        else -> "${item.artifactTypeSummary} 同步"
    }

/** 独立审计投影使用受控 Version 标记；只用于 UI 文案，不能据此参与恢复或文件操作。 */
private fun SyncExecutionRecord.isMcpRemovalAudit(): Boolean =
    operationType == SyncOperationType.DELETE && activeVersionId.startsWith("mcp-removal:")

/** Skill 目录移除使用独立受控 Version 标记；仅用于展示，不能据此恢复文件。 */
private fun SyncExecutionRecord.isSkillRemovalAudit(): Boolean =
    operationType == SyncOperationType.DELETE && activeVersionId.startsWith("skill-removal:")

/** 删除审计兼容投影同时填充两个 Server Hash 字段；优先使用目标字段避免误称中央 Revision。 */
private fun SyncExecutionRecord.expectedServerHashForRemoval(): String = expectedTargetHash ?: expectedCentralHash

/** 将内部操作枚举转换为用户可扫描的短动作标签。 */
private fun operationTypeLabel(type: SyncOperationType): String = when (type) {
    SyncOperationType.CREATE -> "新增"
    SyncOperationType.UPDATE -> "更新"
    SyncOperationType.DELETE -> "删除"
    SyncOperationType.NO_CHANGE -> "无变化"
    SyncOperationType.CONFLICT -> "冲突"
}

/**
 * 从受控目标路径推断展示工具；该结果只用于日志表格，不可用于订阅、规划、执行或恢复。
 * 无法从标准路径证明工具时返回破折号，禁止猜测。
 */
internal fun inferTargetTool(path: Path): String {
    val normalized = path.toString().replace('\\', '/').lowercase(Locale.ROOT)
    return when {
        "/.cursor/" in normalized -> "Cursor"
        "/.claude/" in normalized || normalized.endsWith("/claude.md") -> "Claude"
        "/.codex/" in normalized || "/.agents/" in normalized || normalized.endsWith("/agents.md") -> "Codex"
        else -> "—"
    }
}

/** 返回操作当前阶段对应的结果标签和语义色。 */
private fun operationResult(operation: SyncExecutionRecord): OperationResult = when {
    operation.errorMessage != null || operation.stage == SyncExecutionStage.FAILED ->
        OperationResult("失败", OperationDanger)
    operation.stage == SyncExecutionStage.RECOVERY_REQUIRED -> OperationResult("需恢复", OperationDanger)
    operation.stage == SyncExecutionStage.ROLLED_BACK -> OperationResult("已回滚", OperationWarning)
    operation.stage == SyncExecutionStage.SKIPPED -> OperationResult("已跳过", OperationMuted)
    operation.stage in setOf(SyncExecutionStage.SUCCEEDED, SyncExecutionStage.TOOL_VALIDATED) ->
        OperationResult("成功", OperationSuccess)
    else -> OperationResult("进行中", MaterialThemeFallbackBlue)
}

/** 从备份、rollback、staging、manifest 路径中选取首个可诊断现场；不会访问文件系统。 */
private fun firstRecoveryPath(operations: List<SyncExecutionRecord>): String? = operations.firstNotNullOfOrNull { operation ->
    operation.backupPath ?: operation.rollbackPath ?: operation.stagingPath ?:
        operation.manifestRollbackPath ?: operation.manifestStagingPath
}?.toString()

/** 批次 ID 只在列表展示前缀；详情审计仍提供完整值。 */
private fun shortBatchId(value: String): String = "BATCH-${value.take(8)}"

/** 计算整个批次从首个项目开始到最后项目完成的耗时；未完成批次显示明确占位。 */
private fun formatBatchDuration(item: OperationLogBatch): String {
    val completedAt = item.completedAt ?: return "执行中"
    val millis = Duration.between(item.createdAt, completedAt).toMillis().coerceAtLeast(0L)
    return if (millis < 1_000L) "耗时 ${millis}ms" else "耗时 ${"%.1f".format(Locale.ROOT, millis / 1_000.0)} 秒"
}

/** 作业状态到徽标前景、背景色的稳定映射。 */
private fun operationStatusColors(status: SyncJobStatus): OperationStatusColors = when (status) {
    SyncJobStatus.SUCCEEDED -> OperationStatusColors(OperationSuccess, OperationSuccessBackground)
    SyncJobStatus.ROLLED_BACK, SyncJobStatus.ROLLING_BACK, SyncJobStatus.REVERTED, SyncJobStatus.REVERTING ->
        OperationStatusColors(OperationWarning, OperationWarningBackground)
    SyncJobStatus.FAILED, SyncJobStatus.RECOVERY_REQUIRED ->
        OperationStatusColors(OperationDanger, OperationDangerBackground)
    SyncJobStatus.PREPARING, SyncJobStatus.APPLYING ->
        OperationStatusColors(MaterialThemeFallbackBlue, Color(0xFFEFF6FF))
}

private val MaterialThemeFallbackBlue = Color(0xFF2563EB)

/** 一条操作在表格中的短结果语义。 */
private data class OperationResult(val label: String, val color: Color)

/** 状态徽标的一组可读前景与柔和背景色。 */
private data class OperationStatusColors(val foreground: Color, val background: Color)

/**
 * 操作日志的用户级批次视图。
 *
 * @property id 一次确认执行的持久化批次 ID。
 * @property jobs 该次确认真正启动的项目级作业，至少包含一项；每项仍独立承担预检、回滚和恢复。
 * 聚合属性只服务于展示和筛选，不得反馈给执行器作为授权或恢复依据。
 */
internal data class OperationLogBatch(
    val id: String,
    val jobs: List<SyncJobHistoryItem>,
) {
    init {
        require(jobs.isNotEmpty()) { "操作日志批次至少需要一个项目作业。" }
        require(jobs.all { it.job.batchId == id }) { "操作日志批次包含不属于该批次的作业。" }
    }

    /** 批次中的全部操作，保持项目启动顺序和项目内操作顺序。 */
    val operations: List<SyncExecutionRecord> = jobs.flatMap(SyncJobHistoryItem::operations)

    /** 批次开始时间取首个项目作业创建时间。 */
    val createdAt: Instant = jobs.minOf { it.job.createdAt }

    /** 所有项目均完成后取最后完成时间；任一项目仍运行时为空。 */
    val completedAt: Instant? = jobs.map { it.job.completedAt }.takeIf { values -> values.all { it != null } }
        ?.filterNotNull()
        ?.maxOrNull()

    /** 批次结果按最严重状态归纳，确保失败或恢复告警不会被成功项目掩盖。 */
    val status: SyncJobStatus = when {
        jobs.any { it.job.status == SyncJobStatus.RECOVERY_REQUIRED } -> SyncJobStatus.RECOVERY_REQUIRED
        jobs.any { it.job.status == SyncJobStatus.REVERTING } -> SyncJobStatus.REVERTING
        jobs.any { it.job.status == SyncJobStatus.ROLLING_BACK } -> SyncJobStatus.ROLLING_BACK
        jobs.any { it.job.status == SyncJobStatus.REVERTED } -> SyncJobStatus.REVERTED
        jobs.any { it.job.status == SyncJobStatus.ROLLED_BACK } -> SyncJobStatus.ROLLED_BACK
        jobs.any { it.job.status == SyncJobStatus.FAILED } -> SyncJobStatus.FAILED
        jobs.all { it.job.status == SyncJobStatus.SUCCEEDED } -> SyncJobStatus.SUCCEEDED
        jobs.any { it.job.status == SyncJobStatus.APPLYING } -> SyncJobStatus.APPLYING
        else -> SyncJobStatus.PREPARING
    }

    /** 错误摘要按项目启动顺序选择首条，避免一个批次在列表中堆叠多段长错误。 */
    val errorSummary: String? = jobs.firstNotNullOfOrNull(SyncJobHistoryItem::errorSummary)

    /** 单项目显示项目名，多项目显示数量；完整项目名仍可通过搜索和技术审计定位。 */
    val projectSummary: String = jobs.map { it.job.projectName }.distinct().let { names ->
        if (names.size == 1) names.single() else "${names.size} 个项目"
    }

    /** 一种制品显示其名称，混合批次以斜线连接；当前执行入口通常只产生单类型批次。 */
    val artifactTypeSummary: String = jobs.map { it.job.artifactType }.distinct()
        .joinToString("/") { it.displayName }

    /**
     * 存在成功净写入、且其它作业均已安全终结的批次允许点击回滚；混合批次后序失败时，
     * FAILED/ROLLED_BACK 作业没有净写入，可只撤销成功前序。这里仅控制交互可见性，应用服务仍会
     * 在写盘前重新读取基线、备份和实时目标 Hash，不能把该布尔值当成恢复授权。
     */
    val canRollback: Boolean = jobs
        .filter { item -> item.job.status in setOf(SyncJobStatus.SUCCEEDED, SyncJobStatus.REVERTING) }
        .takeIf { candidates -> candidates.isNotEmpty() }
        ?.all { candidate ->
            candidate.operations.isNotEmpty() && candidate.operations.all(SyncExecutionRecord::rollbackMetadataCaptured)
        } == true && jobs.all { item ->
        item.job.status in setOf(
            SyncJobStatus.SUCCEEDED,
            SyncJobStatus.REVERTING,
            SyncJobStatus.REVERTED,
            SyncJobStatus.FAILED,
            SyncJobStatus.ROLLED_BACK,
        )
    }
}

private val OperationTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    .withZone(ZoneId.systemDefault())

/** 将持久化 UTC 时间转换到当前系统时区。 */
private fun formatOperationInstant(value: Instant): String = OperationTimeFormatter.format(value)
