package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * AI Sync Tool 对三种宿主采用的用户级 Rule 文件协议。
 *
 * 枚举值是审计和 UI 的稳定协议身份，不能用目标扩展名反推：Codex 一次操作包含 Guidance、
 * AGENTS 入口和清单，Cursor 则是本地插件 manifest 与 MDC 的组合。
 */
enum class UserRuleProtocol {
    CODEX_USER_REFERENCED_GUIDANCE,
    CURSOR_LOCAL_PLUGIN_MDC,
    CLAUDE_USER_RULE_FILE,
}

/**
 * 用户级 Rule 的宿主加载状态，与文件内容 [com.ttxp.aisync.domain.SyncState] 分离。
 *
 * 文件 Hash 一致不必然代表正在运行的 Cursor 进程已重新加载插件，因此 Cursor 安装完成后使用
 * RESTART_REQUIRED；本枚举不通过进程探测猜测宿主内部缓存。
 */
enum class UserRuleActivationState {
    ACTIVE,
    RESTART_REQUIRED,
    /** Rule 正文已就位，但宿主入口仍需由一次安全更新补全或修复。 */
    ACTIVATION_REPAIR_REQUIRED,
    NOT_INSTALLED,
    UNAVAILABLE,
}

/** 用户级 Rule 审计状态；STARTED 必须先于任何用户文件变更落库。 */
enum class UserRuleSyncAuditStatus { STARTED, SUCCEEDED, FAILED }

/**
 * 用户级 Rule 一次隔离执行的安全审计记录。
 *
 * 记录只包含内容身份和恢复位置，不保存 Rule 正文。多文件协议的 [backupPath] 指向一次 Bundle 的
 * before 目录；单文件协议指向具体 before 文件。STARTED 残留只供人工核对，不能被项目恢复器领取。
 */
data class UserRuleSyncAuditRecord(
    val id: String,
    val batchId: String,
    val artifactId: String,
    val activeVersionId: String,
    val ruleName: String,
    val targetTool: ToolType,
    val protocol: UserRuleProtocol,
    val targetPath: Path,
    val operationType: SyncOperationType,
    val expectedCentralHash: String,
    val expectedTargetHash: String?,
    val actualTargetHash: String?,
    val status: UserRuleSyncAuditStatus,
    val createdAt: Instant,
    val completedAt: Instant?,
    val backupPath: Path?,
    val errorMessage: String?,
)
