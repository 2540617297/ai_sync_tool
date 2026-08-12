package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.McpRemovalAuditRecord
import java.nio.file.Path
import java.time.Instant

/**
 * MCP 单 Server 移除审计的持久化边界。
 *
 * 仓储只写 SQLite，不读取或修改 MCP 配置。调用方必须先成功创建 STARTED 记录再进入文件写入，确保
 * 每次实际删除至少具有一条持久化意图；终态更新保存安全 Hash 和备份路径，不保存配置正文或密钥。
 */
interface McpRemovalAuditRepository {
    /** 在文件变更前创建一条不可覆盖的 STARTED 记录；ID 重复或数据库失败时抛出。 */
    fun create(record: McpRemovalAuditRecord)

    /** 将 STARTED 记录提交为成功，并保存写后整文件 Hash 与持久化备份位置。 */
    fun markSucceeded(id: String, installedFileHash: String, backupPath: Path, completedAt: Instant)

    /**
     * 将 STARTED 记录提交为失败；错误摘要必须已经由应用服务清理和限长。
     * [backupPath] 仅在安全 writer 已成功生成持久化 before 备份时提供，方便失败后人工核对。
     */
    fun markFailed(id: String, errorMessage: String, completedAt: Instant, backupPath: Path? = null)

    /** 返回最近移除记录，按创建时间倒序；limit 必须在 1 到 100 之间。 */
    fun listRecent(limit: Int = 100): List<McpRemovalAuditRecord>

    /** 按不可猜测的审计 ID 查询单条记录；不存在时返回 null，不接受路径作为查询条件。 */
    fun findById(id: String): McpRemovalAuditRecord?

    companion object {
        /**
         * 仅供不执行真实桌面审计的隔离单元测试使用。
         *
         * 生产默认装配必须使用 SQLite 实现；该对象避免测试为了验证纯路径规划而被迫创建数据库表。
         */
        val NONE: McpRemovalAuditRepository = object : McpRemovalAuditRepository {
            override fun create(record: McpRemovalAuditRecord) = Unit
            override fun markSucceeded(id: String, installedFileHash: String, backupPath: Path, completedAt: Instant) = Unit
            override fun markFailed(id: String, errorMessage: String, completedAt: Instant, backupPath: Path?) = Unit
            override fun listRecent(limit: Int): List<McpRemovalAuditRecord> = emptyList()
            override fun findById(id: String): McpRemovalAuditRecord? = null
        }
    }
}
