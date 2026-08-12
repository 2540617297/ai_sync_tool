package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * Skill 物理副本移除的明确作用域。
 *
 * 项目级副本来自项目扫描缓存，用户级副本来自当前用户标准 Skill 目录；两者具有不同的路径信任
 * 根和刷新方式，因此必须在计划与审计中显式保存，不能仅凭绝对路径推断。
 */
enum class SkillRemovalScope(val displayName: String) {
    PROJECT("项目级"),
    USER("用户级"),
}

/**
 * Skill 移除审计状态。
 *
 * [STARTED] 必须在任何文件变化前持久化；正常执行以 [SUCCEEDED] 或 [FAILED] 结束。进程若在严格
 * 原子移动后退出，记录会保留为 STARTED，操作日志据此提示人工核对目标与备份，而不会猜测覆盖。
 */
enum class SkillRemovalAuditStatus {
    STARTED,
    SUCCEEDED,
    FAILED,
}

/**
 * 一次 Skill 目录移除的最小安全审计快照。
 *
 * 记录只包含稳定身份、路径、目录 Hash、备份位置与终态，不保存 Skill 文件正文。项目字段只在
 * [scope] 为 [SkillRemovalScope.PROJECT] 时存在；用户级操作不会伪造项目或订阅身份。
 */
data class SkillRemovalAuditRecord(
    val id: String,
    val scope: SkillRemovalScope,
    val skillName: String,
    val targetPath: Path,
    val projectId: String?,
    val projectName: String?,
    val expectedDirectoryHash: String,
    val status: SkillRemovalAuditStatus,
    val createdAt: Instant,
    val completedAt: Instant?,
    val backupPath: Path?,
    val errorMessage: String?,
)
