package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 用户级 Skill 同步审计状态。
 *
 * [STARTED] 必须在目标目录发生变化前提交；[SUCCEEDED] 和 [FAILED] 是稳定终态。进程若在文件写入后、
 * 终态提交前退出，记录会保持 STARTED，操作日志据此提示人工核对，而不会被项目同步恢复器领取。
 */
enum class UserSkillSyncAuditStatus {
    STARTED,
    SUCCEEDED,
    FAILED,
}

/**
 * 一次中央 Skill 到用户级物理目标的最小审计快照。
 *
 * 记录不保存 Skill 正文、项目或订阅身份；[batchId] 只负责把同一次界面确认中的项目作业和用户级
 * 操作聚合展示。[backupPath] 只在覆盖已有目标且完整 before 备份已验证时存在。
 */
data class UserSkillSyncAuditRecord(
    val id: String,
    val batchId: String,
    val artifactId: String,
    val activeVersionId: String,
    val skillName: String,
    val targetTool: ToolType,
    val targetPath: Path,
    val operationType: SyncOperationType,
    val expectedCentralHash: String,
    val expectedTargetHash: String?,
    val status: UserSkillSyncAuditStatus,
    val createdAt: Instant,
    val completedAt: Instant?,
    val actualTargetHash: String?,
    val backupPath: Path?,
    val errorMessage: String?,
)
