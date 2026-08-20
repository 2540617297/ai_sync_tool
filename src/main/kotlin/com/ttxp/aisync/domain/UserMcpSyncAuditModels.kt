package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/** 用户级 MCP 审计来源；中央下发和用户工具间补齐共享展示模型，但不共享写盘协议。 */
enum class UserMcpSyncSourceKind {
    /** 中央 ACTIVE MCP Revision 下发到当前用户的一个工具。 */
    CENTRAL,

    /** 从一个已发现的用户工具配置补齐到另一个用户工具。 */
    USER_TOOL,
}

/**
 * 用户级 MCP 单 Server 同步审计状态。
 *
 * STARTED 必须在共享配置发生变化前提交；终态提交失败时保留 STARTED，操作日志只提示人工核对，
 * 不允许项目 MCP 恢复器领取该记录。
 */
enum class UserMcpSyncAuditStatus {
    STARTED,
    SUCCEEDED,
    FAILED,
}

/**
 * 一次用户级 MCP Server 局部同步的安全审计快照。
 *
 * 模型只保存 Server 名称、工具、目标路径和执行状态，不保存配置正文、Literal/SecretRef 值，也不保存
 * 可能把密钥明文编码进去的文件或 Server Hash。[artifactId] 与 [activeVersionId] 仅在中央来源时存在，
 * [sourceTool] 仅在用户工具间补齐时存在。
 */
data class UserMcpSyncAuditRecord(
    val id: String,
    val batchId: String,
    val sourceKind: UserMcpSyncSourceKind,
    val artifactId: String?,
    val activeVersionId: String?,
    val serverName: String,
    val sourceTool: ToolType?,
    val targetTool: ToolType,
    val targetPath: Path,
    val operationType: SyncOperationType,
    val status: UserMcpSyncAuditStatus,
    val createdAt: Instant,
    val completedAt: Instant?,
    val backupPath: Path?,
    val errorMessage: String?,
)
