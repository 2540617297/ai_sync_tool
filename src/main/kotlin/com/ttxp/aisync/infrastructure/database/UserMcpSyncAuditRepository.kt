package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import java.nio.file.Path
import java.time.Instant

/**
 * 用户级 MCP 单 Server 同步审计仓储。
 *
 * 实现必须先持久化 STARTED，再允许共享配置写入；终态只能从 STARTED 单向转换。任何实现都不得把
 * MCP 正文、密钥值或由密钥值派生的 Hash 写入数据库。
 */
interface UserMcpSyncAuditRepository {
    /** 在目标共享配置发生变化前创建 STARTED 记录。 */
    fun create(record: UserMcpSyncAuditRecord)

    /** 保存成功终态和安全写入器返回的可选 before 备份。 */
    fun markSucceeded(id: String, backupPath: Path?, completedAt: Instant)

    /** 保存有界错误摘要和已经明确取得的可选备份路径。 */
    fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant)

    /** 按创建时间倒序读取最近记录；仅用于单条审计诊断，批次展示不得先按记录数截断。 */
    fun listRecent(limit: Int = 100): List<UserMcpSyncAuditRecord>

    /**
     * 按批次内最新创建时间倒序读取最近批次 ID。
     *
     * @param limit 最多返回的批次数，必须大于 0。
     * @return 稳定批次 ID；调用方须再通过 [listByBatchId] 加载整批记录，确保状态和明细完整。
     */
    fun listRecentBatchIds(limit: Int = 100): List<String>

    /**
     * 读取仍包含 STARTED 操作的批次 ID，供人工恢复关注列表使用。
     *
     * @param limit 最多返回的批次数，必须大于 0；按最早 STARTED 时间升序，优先返回滞留最久的批次。
     * @return 需要人工核对的批次 ID；不会读取 MCP 正文、密钥或配置 Hash。
     */
    fun listStartedBatchIds(limit: Int = 100): List<String>

    /** 按稳定审计 ID 查询单条记录。 */
    fun findById(id: String): UserMcpSyncAuditRecord?

    /** 读取一个界面确认批次内的全部用户级 MCP 操作。 */
    fun listByBatchId(batchId: String): List<UserMcpSyncAuditRecord>

    companion object {
        /** 纯规划和显式单元测试可使用；生产入口必须注入 SQLite 实现。 */
        val NONE: UserMcpSyncAuditRepository = object : UserMcpSyncAuditRepository {
            override fun create(record: UserMcpSyncAuditRecord) = Unit
            override fun markSucceeded(id: String, backupPath: Path?, completedAt: Instant) = Unit
            override fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant) = Unit
            override fun listRecent(limit: Int): List<UserMcpSyncAuditRecord> = emptyList()
            override fun listRecentBatchIds(limit: Int): List<String> = emptyList()
            override fun listStartedBatchIds(limit: Int): List<String> = emptyList()
            override fun findById(id: String): UserMcpSyncAuditRecord? = null
            override fun listByBatchId(batchId: String): List<UserMcpSyncAuditRecord> = emptyList()
        }
    }
}
