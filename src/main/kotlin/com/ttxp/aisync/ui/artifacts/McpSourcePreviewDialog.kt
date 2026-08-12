package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.McpSourceFilePreview

/**
 * 展示项目级或用户级 MCP 共享配置文件的有界只读正文。
 *
 * 预览内容由应用服务完成路径、扫描身份、文件类型和严格 UTF-8 校验后传入；本组件不直接读取文件，
 * 不解析或执行其中命令，也不把正文写入日志、数据库、中央 Revision 或剪贴板。用户仍可通过系统
 * 文字选择手动复制当前窗口中明确可见的内容。
 *
 * @param preview 已校验的来源预览，可能包含共享文件中的其它 Server 和用户配置敏感值。
 * @param onDismiss 关闭窗口并由父级丢弃内存正文。
 */
@Composable
internal fun McpSourcePreviewDialog(
    preview: McpSourceFilePreview,
    onDismiss: () -> Unit,
) {
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "${preview.serverName} MCP 来源查看",
        state = rememberDialogState(width = 980.dp, height = 720.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "${preview.serverName} MCP 来源查看",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(preview.sourceLabel, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    preview.sourcePath.toString(),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "共享配置原文可能包含密钥，请谨慎复制。",
                    fontSize = 11.sp,
                    color = Color(0xFFB45309),
                )
                if (preview.truncated) {
                    Text(
                        "文件超过 512 KiB，当前只展示开头部分。",
                        fontSize = 11.sp,
                        color = Color(0xFFB45309),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF0F172A),
                    border = BorderStroke(1.dp, Color(0xFF334155)),
                ) {
                    val verticalScroll = rememberScrollState()
                    val horizontalScroll = rememberScrollState()
                    SelectionContainer {
                        Text(
                            text = preview.content,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(verticalScroll)
                                .horizontalScroll(horizontalScroll)
                                .padding(14.dp),
                            color = Color(0xFFE2E8F0),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}
