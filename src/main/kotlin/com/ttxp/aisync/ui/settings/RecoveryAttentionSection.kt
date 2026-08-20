package com.ttxp.aisync.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ttxp.aisync.application.OperationsDashboardService
import com.ttxp.aisync.domain.RecoveryAttentionSnapshot
import com.ttxp.aisync.domain.RecoveryRunSummary
import com.ttxp.aisync.domain.SyncJobStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val RecoverySuccess = Color(0xFF15803D)
private val RecoveryWarning = Color(0xFFB45309)
private val RecoveryDanger = Color(0xFFB91C1C)

/**
 * 设置页中的恢复关注区域。
 *
 * 组件仅从 [OperationsDashboardService] 读取持久化作业证据，并在用户二次确认后调用既有 Skill、
 * MCP、Rule 恢复器。无法证明现场 Hash 的作业仍保持 `RECOVERY_REQUIRED`，本组件不会提供强制覆盖、
 * 删除 staging/rollback 或直接修改项目文件的入口。
 *
 * @param operationsService 作业查询和三协议恢复编排服务。
 */
@Composable
internal fun RecoveryAttentionSection(
    operationsService: OperationsDashboardService,
) {
    var snapshot by remember { mutableStateOf<RecoveryAttentionSnapshot?>(null) }
    var recoverySummary by remember { mutableStateOf<RecoveryRunSummary?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var isRecovering by remember { mutableStateOf(false) }
    var showConfirmation by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    /** 重新读取关注项；失败时保留旧快照，避免排障过程中因短暂数据库错误丢失现场摘要。 */
    fun refresh() {
        if (isLoading || isRecovering) return
        scope.launch {
            isLoading = true
            errorMessage = null
            runCatching { withContext(Dispatchers.IO) { operationsService.loadRecoveryAttention() } }
                .onSuccess { snapshot = it }
                .onFailure { error -> errorMessage = error.message ?: "恢复关注项加载失败。" }
            isLoading = false
        }
    }

    /** 用户确认后串行调用原恢复器，并以恢复后的数据库状态替换旧关注项。 */
    fun runRecovery() {
        if (isRecovering || isLoading) return
        scope.launch {
            isRecovering = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    val summary = operationsService.runSafeRecovery()
                    summary to operationsService.loadRecoveryAttention()
                }
            }.onSuccess { (summary, loaded) ->
                recoverySummary = summary
                snapshot = loaded
            }.onFailure { error -> errorMessage = error.message ?: "安全恢复检查失败。" }
            isRecovering = false
        }
    }

    LaunchedEffect(Unit) {
        // 设置页由保留宿主持有；首次访问读取一次，之后由用户显式刷新，避免后台重复检查恢复现场。
        refresh()
    }

    SettingsSection(
        title = "恢复关注项",
        description = "显示处于中间态或需要人工恢复的项目作业与用户级操作。安全恢复只处理证据可证明的项目作业；用户级 STARTED 仅提示人工核对。",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "当前关注 ${snapshot?.attentionJobs?.size ?: 0} 个作业",
                    style = MaterialTheme.typography.titleSmall,
                )
                snapshot?.let { loaded ->
                    Text(
                        "读取于 ${formatRecoveryInstant(loaded.loadedAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = ::refresh, enabled = !isLoading && !isRecovering) {
                    Text(if (isLoading) "刷新中…" else "刷新")
                }
                Button(
                    onClick = { showConfirmation = true },
                    enabled = !isLoading && !isRecovering,
                ) {
                    Text(if (isRecovering) "检查中…" else "安全恢复检查")
                }
            }
        }

        snapshot?.attentionJobs.orEmpty().forEach { item ->
            val requiresManualRecovery = item.job.status == SyncJobStatus.RECOVERY_REQUIRED
            Surface(
                color = if (requiresManualRecovery) Color(0xFFFFF1F2) else Color(0xFFFFFBEB),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "${item.job.artifactType.displayName} · ${item.job.projectName} · ${item.job.status.displayName}",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        "${item.operations.size} 项操作 · ${formatRecoveryInstant(item.job.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    item.errorSummary?.let { message ->
                        Text(message, color = RecoveryDanger, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (!isLoading && snapshot?.attentionJobs.orEmpty().isEmpty()) {
            Text("当前没有需要恢复关注的作业。", color = RecoverySuccess, style = MaterialTheme.typography.bodySmall)
        }
        errorMessage?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        recoverySummary?.let { summary ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFF0FDF4),
                shape = RoundedCornerShape(8.dp),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("最近恢复检查", fontWeight = FontWeight.SemiBold)
                    Text(
                        "检查 ${summary.inspectedInterruptedJobs} 个 · 补齐成功 ${summary.recoveredSucceeded} 个 · " +
                            "已回滚 ${summary.recoveredRolledBack} 个 · 人工恢复 ${summary.stillRequiresManualRecovery} 个",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    summary.messages.forEach { message ->
                        Text("• $message", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Text(
            "安全边界：不会直接删除 staging/rollback，也不会对 RECOVERY_REQUIRED 强制重试。需要人工处理时，请先保留设置页列出的备份与 Revision 目录。",
            color = RecoveryWarning,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    if (showConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!isRecovering) showConfirmation = false },
            title = { Text("执行安全恢复检查") },
            text = {
                Text(
                    "将依次检查 Skill、MCP、Rule 的非终态作业。系统只在 Hash、订阅和恢复路径能够证明安全时完成日志或恢复旧目标；无法证明时保留现场并标记为需要人工恢复。请确保当前没有同步任务正在执行。",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmation = false
                        runRecovery()
                    },
                ) { Text("开始检查") }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmation = false }) { Text("取消") }
            },
        )
    }
}

private val RecoveryTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    .withZone(ZoneId.systemDefault())

/** 将持久化 UTC 时间转换为当前系统时区，仅用于排障展示。 */
private fun formatRecoveryInstant(value: Instant): String = RecoveryTimeFormatter.format(value)
