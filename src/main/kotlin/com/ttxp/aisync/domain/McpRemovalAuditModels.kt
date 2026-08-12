package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * MCP 单 Server 移除的明确作用域。
 *
 * 项目级和用户级配置具有不同的路径信任边界、订阅清理与刷新语义，因此审计记录必须保存作用域，
 * 不能仅凭目标路径在展示阶段猜测。该枚举不表示同步目标，也不会创建项目订阅或同步基线。
 */
enum class McpRemovalScope(val displayName: String) {
    PROJECT("项目级"),
    USER("用户级"),
}

/**
 * MCP 移除审计的持久化状态。
 *
 * [STARTED] 在文件写入前落库；[SUCCEEDED] 和 [FAILED] 是正常终态。若进程在安全 writer 执行期间
 * 异常退出，记录会保持 STARTED，操作日志将其显示为需要人工核对，但不会交给项目同步恢复器处理。
 */
enum class McpRemovalAuditStatus {
    STARTED,
    SUCCEEDED,
    FAILED,
}

/**
 * 一次项目级或用户级 MCP 单 Server 移除的安全审计快照。
 *
 * 记录只包含稳定身份、路径、Hash 与备份位置，不保存共享配置正文、Literal 值、环境变量值或 CLI
 * 输出。项目字段仅在 [scope] 为 [McpRemovalScope.PROJECT] 时存在；用户级记录使用“当前用户环境”
 * 展示，不伪造项目或订阅。
 */
data class McpRemovalAuditRecord(
    val id: String,
    val scope: McpRemovalScope,
    val tool: ToolType,
    val serverName: String,
    val targetPath: Path,
    val projectId: String?,
    val projectName: String?,
    val expectedFileHash: String,
    val expectedServerHash: String,
    val status: McpRemovalAuditStatus,
    val createdAt: Instant,
    val completedAt: Instant?,
    val installedFileHash: String?,
    val backupPath: Path?,
    val errorMessage: String?,
)
