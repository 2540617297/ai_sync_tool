package com.ttxp.aisync.ui.update

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ttxp.aisync.application.ApplicationUpdateService
import com.ttxp.aisync.domain.ApplicationRelease
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult

/**
 * 指南更新日志和设置页共享的更新检测面板。
 *
 * 面板展示根组件共享的启动/手动检查结果，自身不发起网络协程，也不下载、执行或静默安装 MSI。
 * 用户点击下载时交给操作系统默认浏览器处理，避免 UI 直接写安装目录。检查按钮只上报意图，由
 * 根组件负责去重并在 IO 调度器调用应用服务，因此指南与设置页始终观察同一份会话状态。
 *
 * @param service 应用级更新检测服务，指南与设置应共享同一个实例。
 * @param result 当前进程最近一次检查结果；`null` 表示启动后台检查尚未返回。
 * @param isChecking 是否已有启动或手动检查正在执行，用于禁用重复请求。
 * @param onCheckRequested 用户请求重新检查时的回调；调用方必须在后台执行并隔离失败。
 * @param modifier 面板外层布局修饰符。
 */
@Composable
fun ApplicationUpdatePanel(
    service: ApplicationUpdateService,
    result: ApplicationUpdateCheckResult?,
    isChecking: Boolean,
    onCheckRequested: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var openError by remember(service) { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val currentVersion = remember(service) { service.currentVersionOrNull() }

    /**
     * 只打开已经由基础设施层验证为 GitHub HTTPS 域名的 URL；桌面不支持浏览时给出就地错误。
     */
    fun openUrl(url: String) {
        runCatching { uriHandler.openUri(url) }
            .onFailure { error -> openError = error.message?.take(240) ?: "系统无法打开浏览器。" }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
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
                    Text("应用更新", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        currentVersion?.let { "当前版本 v$it" } ?: "当前版本信息不可用",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = {
                        openError = null
                        onCheckRequested()
                    },
                    enabled = !isChecking,
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(modifier = Modifier.width(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = null)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (isChecking) "检查中…" else "检查更新")
                }
            }

            when (val snapshot = result) {
                null -> Text(
                    "检查 GitHub 正式 Release；不会扫描项目、修改配置或自动安装。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                is ApplicationUpdateCheckResult.UpdateAvailable -> UpdateAvailableContent(
                    release = snapshot.release,
                    onOpenInstaller = { installerUrl -> openUrl(installerUrl) },
                    onOpenRelease = { openUrl(snapshot.release.releasePageUrl) },
                )

                is ApplicationUpdateCheckResult.UpToDate -> UpToDateContent(
                    release = snapshot.latestRelease,
                    onOpenRelease = { openUrl(snapshot.latestRelease.releasePageUrl) },
                )

                is ApplicationUpdateCheckResult.Failed -> Text(
                    "检查失败：${snapshot.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            openError?.let { message ->
                Text("打开链接失败：$message", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 新版可用时展示受限更新正文，并优先提供 GitHub MSI 附件下载按钮。 */
@Composable
private fun UpdateAvailableContent(
    release: ApplicationRelease,
    onOpenInstaller: (String) -> Unit,
    onOpenRelease: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "发现新版本 v${release.version}",
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
        )
        ReleaseNotes(release)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            release.installer?.let { installer ->
                Button(onClick = { onOpenInstaller(installer.downloadUrl) }) {
                    Icon(Icons.Outlined.CloudDownload, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("下载 MSI")
                }
            }
            TextButton(onClick = onOpenRelease) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                Spacer(Modifier.width(5.dp))
                Text("查看发布页")
            }
        }
        if (release.installer == null) {
            Text(
                "该 Release 没有 MSI 附件，请在发布页查看安装说明。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** 当前已是最新时仍允许查看线上发布页，方便核对随版本发布的完整说明。 */
@Composable
private fun UpToDateContent(release: ApplicationRelease, onOpenRelease: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("当前已是最新正式版。", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Text("GitHub 最新版本：v${release.version}", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onOpenRelease) {
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
            Spacer(Modifier.width(5.dp))
            Text("查看发布页")
        }
    }
}

/** Release 正文按普通文本只读展示；不执行远端 Markdown、HTML、链接或图片。 */
@Composable
private fun ReleaseNotes(release: ApplicationRelease) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(release.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        if (release.notes.isNotBlank()) {
            SelectionContainer {
                Text(
                    release.notes,
                    modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
