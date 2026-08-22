package com.ttxp.aisync.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ToolType

/**
 * 同步中心共享主色。
 *
 * 三类协议页签、主按钮和选中态均动态读取全局主题，避免用户选择非蓝色主题后仍残留固定蓝色。
 */
internal val SyncPrimary: Color
    @Composable get() = MaterialTheme.colorScheme.primary

/** 同步中心共享的浅色描边，避免各页签出现不同灰度。 */
internal val SyncBorder = Color(0xFFE2E8F0)

/** 安全、可执行和成功状态使用的绿色。 */
internal val SyncSuccess = Color(0xFF15803D)

/** 待创建、需关注但不立即阻断的状态使用的橙色。 */
internal val SyncPending = Color(0xFFEA580C)

/** 冲突、兼容性阻断和执行失败使用的红色。 */
internal val SyncConflict = Color(0xFFDC2626)

/**
 * 项目目标已存在对应用户级配置时使用的强调色。
 *
 * 该状态不是执行失败，不能使用冲突红色；但它会改变默认勾选并可能造成两级配置同时生效，所以
 * 使用比普通待处理状态更完整的琥珀色卡片、徽标和说明条，保证用户在二次确认时不会略过。
 */
internal val UserLevelExistingBorder = Color(0xFFF59E0B)
internal val UserLevelExistingCardBackground = Color(0xFFFFFBEB)
private val UserLevelExistingNoticeBackground = Color(0xFFFFF7ED)
private val UserLevelExistingText = Color(0xFFB45309)

/** 标题旁的紧凑状态徽标；只表达“用户级已存在”，具体操作影响由下方说明条完整解释。 */
@Composable
internal fun UserLevelExistingBadge() {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = UserLevelExistingNoticeBackground,
        border = BorderStroke(1.dp, UserLevelExistingBorder),
    ) {
        Text(
            text = "用户级已存在",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            color = UserLevelExistingText,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 在计划卡片中明确说明默认不勾选以及强制勾选的后果。
 *
 * @param targetTool 已发现对应用户级配置的工具；只用于显示工具名，不读取配置内容。
 */
@Composable
internal fun UserLevelExistingNotice(targetTool: ToolType) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(7.dp),
        color = UserLevelExistingNoticeBackground,
        border = BorderStroke(1.dp, UserLevelExistingBorder.copy(alpha = 0.75f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text("!", color = UserLevelExistingText, fontWeight = FontWeight.Black, fontSize = 12.sp)
            Text(
                text = "已存在 ${targetTool.displayName} 用户级配置，项目级默认不勾选。" +
                    "手动勾选后仍会写入项目，形成用户级与项目级两份配置。",
                modifier = Modifier.weight(1f),
                color = UserLevelExistingText,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** “订阅关系 / 本次范围”面板支持的四种只读过滤方式。 */
private enum class ScopeRelationFilter(val displayName: String) {
    ALL("全部"),
    CURRENT("仅本次"),
    SHARED("共同项目"),
    DIFFERENT("差异项目"),
}

/**
 * 三类同步页签共享的订阅关系与临时执行范围面板。
 *
 * @param artifactLabel 当前制品类型中文名，用于空状态和范围摘要。
 * @param subscriptions 左侧勾选制品对应的订阅关系；列表本身不包含其它制品。
 * @param selectedSubscriptionIds 本次计划范围内的订阅 ID，改变它不会写数据库。
 * @param onSelectedSubscriptionIdsChange 用户勾选本次范围后的完整集合回调。
 * @param onCancelSubscription 取消当前管理行的持久订阅；允许为空以隐藏管理动作。
 * @param onRemoveFromProject Rule 专用“从项目移除”动作；Skill/MCP 传空。
 * @param onMigrateLegacy Rule 专用旧协议迁移动作；Skill/MCP 传空。
 * @param onGenerateAll 生成所有启用订阅的只读计划并打开确认窗。
 * @param onGenerateCurrent 只生成 [selectedSubscriptionIds] 对应计划并打开确认窗。
 * @param canGenerateAll 是否存在任意可规划订阅；忙碌时组件会额外禁用。
 * @param isBusy 数据库、规划或执行任务是否正在进行。
 * @param modifier 父级传入的稳定宽高约束。
 *
 * 本组件的复选框只表示一次性范围，和取消订阅、从项目移除等持久操作严格分离。
 */
@Composable
internal fun SubscriptionScopePanel(
    artifactLabel: String,
    subscriptions: List<SubscriptionView>,
    selectedSubscriptionIds: Set<String>,
    onSelectedSubscriptionIdsChange: (Set<String>) -> Unit,
    onCancelSubscription: ((SubscriptionView) -> Unit)?,
    onRemoveFromProject: ((SubscriptionView) -> Unit)? = null,
    onMigrateLegacy: ((SubscriptionView) -> Unit)? = null,
    onGenerateAll: () -> Unit,
    onGenerateCurrent: () -> Unit,
    canGenerateAll: Boolean,
    isBusy: Boolean,
    modifier: Modifier,
) {
    var filter by remember { mutableStateOf(ScopeRelationFilter.ALL) }
    var focusedSubscriptionId by remember { mutableStateOf<String?>(null) }
    val artifactIds = subscriptions.mapTo(linkedSetOf()) { it.subscription.artifactId }
    val projectArtifactIds = subscriptions.groupBy { it.subscription.projectId }
        .mapValues { (_, views) -> views.mapTo(hashSetOf()) { it.subscription.artifactId } }
    val sharedProjectIds = projectArtifactIds.filterValues { subscribed ->
        artifactIds.isNotEmpty() && subscribed.containsAll(artifactIds)
    }.keys
    val filteredSubscriptions = subscriptions.filter { view ->
        when (filter) {
            ScopeRelationFilter.ALL -> true
            ScopeRelationFilter.CURRENT -> view.subscription.id in selectedSubscriptionIds
            ScopeRelationFilter.SHARED -> view.subscription.projectId in sharedProjectIds
            ScopeRelationFilter.DIFFERENT -> view.subscription.projectId !in sharedProjectIds
        }
    }
    val focused = subscriptions.firstOrNull { it.subscription.id == focusedSubscriptionId }
        ?: subscriptions.firstOrNull()
    val selectedViews = subscriptions.filter { it.subscription.id in selectedSubscriptionIds }
    val selectedArtifactCount = selectedViews.map { it.subscription.artifactId }.distinct().size
    val selectedProjectCount = selectedViews.map { it.subscription.projectId }.distinct().size

    SharedSyncPanel(modifier) {
        Text(
            "$artifactLabel 订阅关系 / 本次范围",
            modifier = Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 8.dp),
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            ScopeRelationFilter.entries.forEach { option ->
                val selected = option == filter
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    // 过滤器属于交互选中态，必须与主题容器色一致，不能保留旧版固定蓝色。
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.White,
                    border = BorderStroke(1.dp, if (selected) SyncPrimary else SyncBorder),
                    onClick = { filter = option },
                ) {
                    Text(
                        option.displayName,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        color = if (selected) SyncPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().background(Color(0xFFF8FAFC)).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(artifactLabel, modifier = Modifier.weight(1.2f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Text("项目", modifier = Modifier.weight(0.8f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Text("工具", modifier = Modifier.weight(0.75f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Text("本次", modifier = Modifier.width(48.dp), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        }
        if (filteredSubscriptions.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("当前过滤范围没有 $artifactLabel 订阅。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(filteredSubscriptions, key = { it.subscription.id }) { view ->
                    val inScope = view.subscription.id in selectedSubscriptionIds
                    val focusedRow = view.subscription.id == focused?.subscription?.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (focusedRow) Color(0xFFF8FAFC) else Color.White)
                            .clickable { focusedSubscriptionId = view.subscription.id }
                            .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(view.artifactName, modifier = Modifier.weight(1.2f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 10.sp)
                        Text(view.projectName, modifier = Modifier.weight(0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 10.sp)
                        Text(view.subscription.targetTool.displayName, modifier = Modifier.weight(0.75f), fontSize = 10.sp)
                        Checkbox(
                            checked = inScope,
                            onCheckedChange = { checked ->
                                onSelectedSubscriptionIdsChange(
                                    if (checked) selectedSubscriptionIds + view.subscription.id
                                    else selectedSubscriptionIds - view.subscription.id,
                                )
                            },
                            enabled = !isBusy,
                            modifier = Modifier.width(48.dp),
                        )
                    }
                    HorizontalDivider(color = Color(0xFFF1F5F9))
                }
            }
        }

        if (focused != null && onCancelSubscription != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(enabled = !isBusy, onClick = { onCancelSubscription(focused) }) {
                    Text("仅取消订阅", fontSize = 10.sp)
                }
                onRemoveFromProject?.let { action ->
                    TextButton(enabled = !isBusy, onClick = { action(focused) }) {
                        Text("从项目移除", fontSize = 10.sp)
                    }
                }
                onMigrateLegacy?.let { action ->
                    TextButton(enabled = !isBusy, onClick = { action(focused) }) {
                        Text("协议迁移", fontSize = 10.sp)
                    }
                }
            }
        }
        HorizontalDivider(color = SyncBorder)
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "本次范围：$selectedArtifactCount 个 $artifactLabel · ${selectedViews.size} 条订阅 · $selectedProjectCount 个项目",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedButton(
                    onClick = onGenerateAll,
                    enabled = !isBusy && canGenerateAll,
                    modifier = Modifier.weight(1f),
                ) { Text("生成全部同步计划", fontSize = 10.sp) }
                Button(
                    onClick = onGenerateCurrent,
                    enabled = !isBusy && selectedSubscriptionIds.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) { Text(if (isBusy) "生成中" else "生成本次同步计划", fontSize = 10.sp) }
            }
        }
    }
}

/** 只读计划确认窗顶部的统计项。 */
internal data class SyncPlanMetric(
    val label: String,
    val value: Int,
    val color: Color,
)

/**
 * 三类计划共用的大尺寸二次确认窗口。
 *
 * 窗口只展示调用方已经生成的不可变计划；[onConfirm] 才进入执行服务。窗口生命周期由调用方决定：
 * 旧单类型页面可在失败时保留原计划，新版逐项执行页面会关闭已经过期的预览并在主界面汇总每条
 * 结果。本组件不接触数据库或项目文件，也不自行推断一次执行是否属于整体成功。
 *
 * @param artifactLabel Skill、MCP 或 Rule。
 * @param scopeLabel “本次范围”或“全部订阅”。
 * @param artifactCount 计划涉及的中央制品数量。
 * @param subscriptionCount 计划涉及的唯一订阅数量。
 * @param projectCount 计划涉及的项目数量。
 * @param toolNames 计划涉及的工具名，已由调用方去重并排序。
 * @param metrics 风险统计，通常包含可执行、冲突、待创建和本地修改。
 * @param warning 风险摘要；为空时不展示警告条。
 * @param windowTitle 可选窗口标题；混合计划使用简洁标题，单协议旧页面继续沿用制品类型标题。
 * @param showScopeFacts 是否显示范围、制品、订阅、项目和工具事实卡；明细已经按页签与项目分组时可
 * 关闭，避免重复占用纵向空间。
 * 点击主执行按钮只打开当前窗口内的“是否执行”遮罩；只有用户再次确认才调用 [onConfirm]。遮罩
 * 消费全部点击，不创建无 owner 的额外原生窗口，也不会在用户取消时改变计划或文件。
 * @param footerConfirmation 底部额外授权控件，例如删除确认或 UNMANAGED 接管确认。
 * @param content 各制品类型的计划明细列表。
 */
@Composable
internal fun SyncPlanConfirmationWindow(
    artifactLabel: String,
    scopeLabel: String,
    artifactCount: Int,
    subscriptionCount: Int,
    projectCount: Int,
    toolNames: String,
    metrics: List<SyncPlanMetric>,
    warning: String?,
    isBusy: Boolean,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    windowTitle: String = "只读 $artifactLabel 同步计划",
    showScopeFacts: Boolean = true,
    /** 底部主按钮文案；混合计划用它展示真正会进入执行器的项目数量。 */
    confirmButtonLabel: String = "执行本次计划",
    /** 最终确认遮罩说明；调用方可明确列出不会执行的计划类别。 */
    finalConfirmationText: String =
        "确认后将按当前勾选范围执行同步。执行器仍会重新规划、校验 Hash、备份并在失败时回滚。",
    footerConfirmation: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val dialogState = rememberDialogState(width = 1240.dp, height = 800.dp)
    var showFinalExecutionConfirmation by remember { mutableStateOf(false) }
    DialogWindow(
        onCloseRequest = {
            if (!isBusy) {
                if (showFinalExecutionConfirmation) showFinalExecutionConfirmation = false else onDismiss()
            }
        },
        state = dialogState,
        title = windowTitle,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Surface(modifier = Modifier.fillMaxSize(), color = Color.White) {
                Column(modifier = Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(windowTitle, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Surface(
                        modifier = Modifier.padding(start = 10.dp),
                        color = Color(0xFFFFF7ED),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text("执行前预览", modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = SyncPending, fontSize = 10.sp)
                    }
                    Box(Modifier.weight(1f))
                    TextButton(enabled = !isBusy, onClick = onDismiss) { Text("关闭") }
                }
                Text(
                    "本窗口只预览计划；最终确认后执行器会重新校验 Hash、备份并安全写入。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
                if (showScopeFacts) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "范围" to scopeLabel,
                            artifactLabel to "$artifactCount 个",
                            "订阅" to "$subscriptionCount 条",
                            "项目" to "$projectCount 个",
                            "工具" to toolNames.ifBlank { "-" },
                        ).forEach { (label, value) -> ScopeFact(label, value, Modifier.weight(1f)) }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, SyncBorder),
                    color = Color.White,
                ) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            metrics.forEach { metric ->
                                Column(
                                    modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(metric.label, color = metric.color, fontSize = 10.sp)
                                    Text(metric.value.toString(), color = metric.color, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        warning?.let {
                            HorizontalDivider(color = SyncBorder)
                            Text(it, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = SyncPending, fontSize = 11.sp)
                        }
                    }
                }
                SharedSyncPanel(Modifier.weight(1f).fillMaxWidth()) { content() }
                HorizontalDivider(color = SyncBorder)
                Row(
                    // 底部现在只有单行操作控件，使用紧凑高度为计划正文保留更多纵向空间。
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("计划为只读，执行时重新校验 Hash", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box(Modifier.weight(1f))
                    footerConfirmation()
                    OutlinedButton(enabled = !isBusy, onClick = onDismiss) { Text("取消") }
                    Button(
                        enabled = !isBusy && confirmEnabled,
                        onClick = { showFinalExecutionConfirmation = true },
                    ) {
                        Text(if (isBusy) "执行中" else confirmButtonLabel)
                    }
                }
            }
            }
            if (showFinalExecutionConfirmation) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.38f))
                        // 空点击处理器负责消费遮罩区域点击，避免动作穿透到底层计划、取消或执行按钮。
                        .clickable(enabled = !isBusy, onClick = {}),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.width(420.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, SyncBorder),
                        shadowElevation = 10.dp,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text("是否执行", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(
                                finalConfirmationText,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    enabled = !isBusy,
                                    onClick = { showFinalExecutionConfirmation = false },
                                ) { Text("取消") }
                                Button(
                                    modifier = Modifier.padding(start = 10.dp),
                                    enabled = !isBusy && confirmEnabled,
                                    onClick = {
                                        // 先关闭遮罩再触发执行，避免调用方同步切换 busy 状态时留下旧遮罩。
                                        showFinalExecutionConfirmation = false
                                        onConfirm()
                                    },
                                ) { Text("确认") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 计划窗口中的紧凑范围事实块。 */
@Composable
private fun ScopeFact(label: String, value: String, modifier: Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(6.dp), border = BorderStroke(1.dp, SyncBorder), color = Color.White) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 10.sp, color = SyncPrimary, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 共享白色面板；圆角限制为 6dp，与最终效果图的紧凑桌面风格一致。 */
@Composable
internal fun SharedSyncPanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = Color.White,
        border = BorderStroke(1.dp, SyncBorder),
    ) {
        Column(content = content)
    }
}

/**
 * 高 DPI 桌面窗口使用的紧凑搜索框。
 *
 * Material OutlinedTextField 自带约 280dp 最小宽度，会在 1440px、150% 缩放环境中迫使三栏
 * 超出可视区；这里保留相同的边框和占位反馈，但允许按父面板宽度收缩。
 *
 * @param value 当前查询文本。
 * @param placeholder 空查询时展示的提示。
 * @param onValueChange 输入变化回调；组件不自行过滤数据。
 * @param modifier 调用方尺寸和间距。
 */
@Composable
internal fun SyncSearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(6.dp),
        color = Color.White,
        border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxSize(),
            decorationBox = { innerTextField ->
                Box(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(placeholder, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    innerTextField()
                }
            },
        )
    }
}

/**
 * 项目订阅面板的双视图切换器。
 *
 * @param matrixMode `false` 展示工作区项目树，`true` 展示项目与工具的平铺矩阵。
 * @param onModeChange 用户切换后的模式回调；切换视图不改变任何订阅。
 */
@Composable
internal fun ProjectSubscriptionViewToggle(
    matrixMode: Boolean,
    onModeChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        listOf(false to "项目树", true to "订阅矩阵").forEach { (mode, label) ->
            val selected = matrixMode == mode
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (selected) SyncPrimary else Color.White,
                border = BorderStroke(1.dp, if (selected) SyncPrimary else SyncBorder),
                onClick = { onModeChange(mode) },
            ) {
                Text(
                    label,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }
        }
    }
}

/**
 * 按项目平铺的三工具订阅矩阵，供 Skill、MCP、Rule 中间面板复用。
 *
 * @param projects 当前全部登记项目。
 * @param subscribedKeys 已订阅的“项目 ID + 工具”组合。
 * @param disabledTools 当前制品类型不允许写入的工具；按钮显示“只读”并禁用。
 * @param isBusy 后台任务进行中时禁止重复切换。
 * @param onToggle 订阅按钮回调，第三个参数表示点击前是否已订阅。
 * @param modifier 父级剩余内容区约束。
 */
@Composable
internal fun ProjectSubscriptionMatrix(
    projects: List<RegisteredProject>,
    subscribedKeys: Set<Pair<String, ToolType>>,
    disabledTools: Set<ToolType>,
    isBusy: Boolean,
    onToggle: (RegisteredProject, ToolType, Boolean) -> Unit,
    modifier: Modifier,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().background(Color(0xFFF8FAFC)).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("项目", modifier = Modifier.weight(1f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            ToolType.entries.forEach { tool ->
                Text(tool.displayName, modifier = Modifier.width(68.dp), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(projects, key = RegisteredProject::id) { project ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(project.name, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(project.rootPath.toString(), fontSize = 8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ToolType.entries.forEach { tool ->
                        val subscribed = (project.id to tool) in subscribedKeys
                        val disabled = tool in disabledTools
                        OutlinedButton(
                            enabled = !isBusy && !disabled,
                            onClick = { onToggle(project, tool, subscribed) },
                            modifier = Modifier.width(68.dp),
                        ) {
                            Text(
                                when {
                                    disabled -> "只读"
                                    subscribed -> "已订阅"
                                    else -> "-"
                                },
                                fontSize = 8.sp,
                                color = if (subscribed) SyncSuccess else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                        }
                    }
                }
                HorizontalDivider(color = Color(0xFFF1F5F9))
            }
        }
    }
}
