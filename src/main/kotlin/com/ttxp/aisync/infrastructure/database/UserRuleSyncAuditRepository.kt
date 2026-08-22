package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.UserRuleSyncAuditRecord
import java.nio.file.Path
import java.time.Instant

/**
 * 用户级 Rule 审计仓储边界。
 *
 * 实现必须保证终态只能从 STARTED 单向转换。调用方按单个“中央 Rule × 目标工具”建立记录，
 * 因而 Codex/Cursor 的多文件补偿事务也只能提交一个一致终态。
 */
interface UserRuleSyncAuditRepository {
    /** 在创建备份、staging 或目标文件之前持久化 STARTED。 */
    fun create(record: UserRuleSyncAuditRecord)

    /** 写入成功终态；[actualTargetHash] 是主要 Rule 正文的 Hash，不代表辅助入口文件。 */
    fun markSucceeded(id: String, actualTargetHash: String, backupPath: Path?, completedAt: Instant)

    /** 写入失败终态；错误摘要必须由应用层先限制长度并排除正文。 */
    fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant)

    /** 按时间倒序读取有限记录，供操作历史聚合和诊断使用。 */
    fun listRecent(limit: Int = 100): List<UserRuleSyncAuditRecord>

    /** 按批次最新创建时间倒序返回有限批次 ID。 */
    fun listRecentBatchIds(limit: Int = 100): List<String>

    /** 按最早 STARTED 时间返回仍需人工核对的有限批次 ID。 */
    fun listStartedBatchIds(limit: Int = 100): List<String>

    /** 按批次读取全部记录，禁止先截断单行再聚合。 */
    fun listByBatchId(batchId: String): List<UserRuleSyncAuditRecord>

    companion object {
        /** 只读规划和不验证审计的单元测试可使用；生产装配必须替换为 SQLite 实现。 */
        val NONE: UserRuleSyncAuditRepository = object : UserRuleSyncAuditRepository {
            override fun create(record: UserRuleSyncAuditRecord) = Unit
            override fun markSucceeded(id: String, actualTargetHash: String, backupPath: Path?, completedAt: Instant) = Unit
            override fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant) = Unit
            override fun listRecent(limit: Int): List<UserRuleSyncAuditRecord> = emptyList()
            override fun listRecentBatchIds(limit: Int): List<String> = emptyList()
            override fun listStartedBatchIds(limit: Int): List<String> = emptyList()
            override fun listByBatchId(batchId: String): List<UserRuleSyncAuditRecord> = emptyList()
        }
    }
}
