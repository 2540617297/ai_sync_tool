package com.ttxp.aisync.ui.syncv2

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.DeploymentStatusService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DeploymentStatusItem
import com.ttxp.aisync.domain.DeploymentStatusSnapshot
import com.ttxp.aisync.domain.SyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DeploymentBorder = Color(0xFFE2E8F0)
private val DeploymentSuccess = Color(0xFF15803D)
private val DeploymentWarning = Color(0xFFB45309)
private val DeploymentDanger = Color(0xFFB91C1C)

/**
 * 同步中心的“部署状态”模式。
 *
 * 该模式复用三类协议各自的规划器做实时只读检查，只展示订阅授权、中央 Revision、成功基线和
 * 当前目标状态。点击“同步”只把精确制品 ID/类型交回同步中心重新定位到拖拽编排；本组件不创建
 * 订阅、不生成执行授权，也不直接读写项目文件。
 *
 * @param deploymentService 三协议只读部署状态聚合服务；不得替换为直接数据库或文件访问。
 * @param isActive 当前同步中心及本模式是否可见；隐藏期间禁止后台扫描项目目标。
 * @param onSyncRequested 用户选择某个制品后的页内导航回调，参数分别为制品 ID 和制品类型。
 * @param modifier 调用方提供的同步中心剩余内容区域。
 */
@Composable
internal fun DeploymentStatusMode(
    deploymentService: DeploymentStatusService,
    isActive: Boolean,
    onSyncRequested: (String, ArtifactType) -> Unit,
    modifier: Modifier = Modifier,
) {
    var snapshot by remember { mutableStateOf<DeploymentStatusSnapshot?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    /**
     * 在 IO 调度器生成新的实时快照。失败时保留旧快照，让短暂的单项目读取错误不会清空排障现场。
     */
    fun refresh() {
        if (isLoading) return
        scope.launch {
            isLoading = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { deploymentService.inspectAll() } }
                .onSuccess { loaded ->
                    snapshot = loaded
                    statusMessage = "部署状态已刷新：${loaded.items.size} 条启用订阅。"
                }
                .onFailure { error -> errorMessage = error.message ?: "部署状态检查失败。" }
            isLoading = false
        }
    }

    LaunchedEffect(isActive) {
        // 只在用户真正进入该模式时读取项目目标；从其它同步模式返回会重新检查实时 Hash 与基线。
        if (isActive) refresh()
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        statusMessage?.let { Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp) }
        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        DeploymentStatusContent(
            snapshot = snapshot,
            isLoading = isLoading,
            onRefresh = ::refresh,
            onSyncRequested = onSyncRequested,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 部署状态主体：保留名称/路径搜索、类型筛选、摘要统计和精确同步入口。 */
@Composable
private fun DeploymentStatusContent(
    snapshot: DeploymentStatusSnapshot?,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onSyncRequested: (String, ArtifactType) -> Unit,
    modifier: Modifier = Modifier,
) {
    var search by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf<ArtifactType?>(null) }
    val items = snapshot?.items.orEmpty().filter { item ->
        (selectedType == null || item.artifactType == selectedType) &&
            (search.isBlank() || listOf(item.artifactName, item.projectName, item.targetPath.toString())
                .any { candidate -> candidate.contains(search.trim(), ignoreCase = true) })
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("搜索制品、项目或目标路径") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = selectedType == null,
                onClick = { selectedType = null },
                label = { Text("全部") },
            )
            ArtifactType.entries.forEach { type ->
                FilterChip(
                    selected = selectedType == type,
                    onClick = { selectedType = type },
                    label = { Text(type.displayName) },
                )
            }
            OutlinedButton(onClick = onRefresh, enabled = !isLoading) {
                Text(if (isLoading) "检查中…" else "刷新状态")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DeploymentSummaryCard("启用订阅", snapshot?.items?.size ?: 0, Modifier.weight(1f))
            DeploymentSummaryCard(
                "已同步",
                snapshot?.items?.count { item -> item.state == SyncState.IN_SYNC } ?: 0,
                Modifier.weight(1f),
            )
            DeploymentSummaryCard(
                "待处理",
                snapshot?.items?.count { item -> item.state != null && item.state != SyncState.IN_SYNC } ?: 0,
                Modifier.weight(1f),
            )
            DeploymentSummaryCard(
                "检查失败",
                snapshot?.items?.count { item -> item.inspectionError != null } ?: 0,
                Modifier.weight(1f),
            )
        }
        snapshot?.errors.orEmpty().forEach { message ->
            Text(message, color = DeploymentDanger, fontSize = 11.sp)
        }
        Surface(
            Modifier.weight(1f).fillMaxWidth(),
            border = BorderStroke(1.dp, DeploymentBorder),
            shape = RoundedCornerShape(8.dp),
        ) {
            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (isLoading) "正在检查项目目标…" else "没有符合条件的启用订阅。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(items, key = DeploymentStatusItem::subscriptionId) { item ->
                        DeploymentStatusRow(item, onSyncRequested)
                        HorizontalDivider(color = DeploymentBorder)
                    }
                }
            }
        }
        snapshot?.let { current ->
            Text(
                "状态生成于 ${formatDeploymentInstant(current.generatedAt)}；重新进入或点击刷新会再次检查现场。",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 单行同时表达授权、成功基线与实时目标状态，避免把“已订阅”误写成“已部署”。 */
@Composable
private fun DeploymentStatusRow(
    item: DeploymentStatusItem,
    onSyncRequested: (String, ArtifactType) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1.25f)) {
            Text(
                item.artifactName,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(item.artifactType.displayName, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1.05f)) {
            Text(item.projectName, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.targetTool.displayName, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1.75f)) {
            Text(
                item.targetPath.toString(),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "中央 r${item.centralCatalogRevision.takeIf { revision -> revision > 0 } ?: "?"} · " +
                    "已部署 ${item.deployedCatalogRevision?.let { revision -> "r$revision" } ?: "—"}",
                fontSize = 10.sp,
            )
        }
        Column(Modifier.weight(0.9f)) {
            val label = item.inspectionError?.let { "检查失败" } ?: item.state?.displayName ?: "未知"
            Text(
                label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = deploymentStateColor(item),
            )
            Text(
                item.lastSyncedAt?.let(::formatDeploymentInstant) ?: "尚无成功基线",
                fontSize = 9.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = { onSyncRequested(item.artifactId, item.artifactType) }) {
            Text("同步", fontSize = 10.sp)
        }
    }
}

/** 摘要卡只展示当前快照计数，不参与部署状态计算。 */
@Composable
private fun DeploymentSummaryCard(label: String, value: Int, modifier: Modifier) {
    Surface(
        modifier.height(66.dp),
        border = BorderStroke(1.dp, DeploymentBorder),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value.toString(), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** 状态颜色只表达风险，不作为计划或执行放行条件。 */
private fun deploymentStateColor(item: DeploymentStatusItem): Color = when {
    item.inspectionError != null -> DeploymentDanger
    item.state == SyncState.IN_SYNC -> DeploymentSuccess
    item.state == SyncState.OUTDATED || item.state == SyncState.MISSING -> DeploymentWarning
    else -> DeploymentDanger
}

private val DeploymentTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    .withZone(ZoneId.systemDefault())

/** 将持久化 UTC 时间转换为当前系统时区，仅用于展示。 */
private fun formatDeploymentInstant(value: Instant): String = DeploymentTimeFormatter.format(value)
