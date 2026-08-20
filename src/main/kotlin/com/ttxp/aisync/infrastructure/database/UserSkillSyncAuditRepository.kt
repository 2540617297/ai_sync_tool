package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.UserSkillSyncAuditRecord
import java.nio.file.Path
import java.time.Instant

/**
 * 用户级 Skill 同步审计仓储。
 *
 * 实现必须保证新记录先以 STARTED 落库，且终态只能写入一次；仓储不得保存 Skill 正文或文件内容。
 */
interface UserSkillSyncAuditRepository {
    /** 在任何用户目标写入前创建 STARTED 记录。 */
    fun create(record: UserSkillSyncAuditRecord)

    /** 保存成功后的实际 Hash 与可选 before 备份。 */
    fun markSucceeded(id: String, actualTargetHash: String, backupPath: Path?, completedAt: Instant)

    /** 保存脱敏失败摘要；已生成并验证的备份路径必须保留。 */
    fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant)

    /** 按创建时间倒序读取最近记录；仅用于单条审计诊断，批次展示不得先按记录数截断。 */
    fun listRecent(limit: Int = 100): List<UserSkillSyncAuditRecord>

    /**
     * 按批次内最新创建时间倒序读取最近批次 ID。
     *
     * @param limit 最多返回的批次数，必须大于 0。
     * @return 稳定批次 ID；调用方须再通过 [listByBatchId] 读取每个批次的全部操作，避免大批次被截断。
     */
    fun listRecentBatchIds(limit: Int = 100): List<String>

    /**
     * 读取仍包含 STARTED 操作的批次 ID，供人工恢复关注列表使用。
     *
     * @param limit 最多返回的批次数，必须大于 0；按批次内最早 STARTED 时间升序，优先展示滞留最久的记录。
     * @return 需要人工核对的批次 ID；仓储只查询审计状态，不尝试恢复或修改用户目录。
     */
    fun listStartedBatchIds(limit: Int = 100): List<String>

    /** 按稳定审计 ID 查询单条记录。 */
    fun findById(id: String): UserSkillSyncAuditRecord?

    /** 读取同一次用户确认下的全部用户级 Skill 操作，用于操作日志聚合和备份边界验证。 */
    fun listByBatchId(batchId: String): List<UserSkillSyncAuditRecord>

    companion object {
        /** 测试或纯规划场景使用的无持久化实现；生产入口必须显式注入 SQLite 实现。 */
        val NONE: UserSkillSyncAuditRepository = object : UserSkillSyncAuditRepository {
            override fun create(record: UserSkillSyncAuditRecord) = Unit
            override fun markSucceeded(id: String, actualTargetHash: String, backupPath: Path?, completedAt: Instant) = Unit
            override fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant) = Unit
            override fun listRecent(limit: Int): List<UserSkillSyncAuditRecord> = emptyList()
            override fun listRecentBatchIds(limit: Int): List<String> = emptyList()
            override fun listStartedBatchIds(limit: Int): List<String> = emptyList()
            override fun findById(id: String): UserSkillSyncAuditRecord? = null
            override fun listByBatchId(batchId: String): List<UserSkillSyncAuditRecord> = emptyList()
        }
    }
}
