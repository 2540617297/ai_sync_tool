package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserRuleProtocol
import com.ttxp.aisync.domain.UserRuleSyncAuditRecord
import com.ttxp.aisync.domain.UserRuleSyncAuditStatus
import java.nio.file.Path
import java.sql.ResultSet
import java.time.Instant

/** SQLite 用户级 Rule 审计实现；所有外部值均使用 JDBC 参数绑定。 */
class SqliteUserRuleSyncAuditRepository(private val database: SqliteDatabase) : UserRuleSyncAuditRepository {
    /** {@inheritDoc} */
    override fun create(record: UserRuleSyncAuditRecord) {
        require(record.status == UserRuleSyncAuditStatus.STARTED) { "新建用户级 Rule 审计必须处于 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO user_rule_sync_audit(
                    id, batch_id, artifact_id, active_version_id, rule_name, target_tool, protocol, target_path,
                    operation_type, expected_central_hash, expected_target_hash, status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, record.id)
                statement.setString(2, record.batchId)
                statement.setString(3, record.artifactId)
                statement.setString(4, record.activeVersionId)
                statement.setString(5, record.ruleName)
                statement.setString(6, record.targetTool.name)
                statement.setString(7, record.protocol.name)
                statement.setString(8, record.targetPath.toString())
                statement.setString(9, record.operationType.name)
                statement.setString(10, record.expectedCentralHash)
                statement.setString(11, record.expectedTargetHash)
                statement.setString(12, record.status.name)
                statement.setString(13, record.createdAt.toString())
                check(statement.executeUpdate() == 1) { "用户级 Rule 审计创建失败：${record.id}" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun markSucceeded(id: String, actualTargetHash: String, backupPath: Path?, completedAt: Instant) =
        updateTerminal(id, UserRuleSyncAuditStatus.SUCCEEDED, actualTargetHash, backupPath, null, completedAt)

    /** {@inheritDoc} */
    override fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant) =
        updateTerminal(id, UserRuleSyncAuditStatus.FAILED, null, backupPath, errorMessage, completedAt)

    /** {@inheritDoc} */
    override fun listRecent(limit: Int): List<UserRuleSyncAuditRecord> {
        require(limit > 0) { "用户级 Rule 审计查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM user_rule_sync_audit ORDER BY created_at DESC, id DESC LIMIT ?",
            ).use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun listRecentBatchIds(limit: Int): List<String> = listBatchIds(
        limit,
        "",
        "MAX(created_at) DESC, batch_id DESC",
    )

    /** {@inheritDoc} */
    override fun listStartedBatchIds(limit: Int): List<String> = listBatchIds(
        limit,
        "WHERE status = ?",
        "MIN(created_at), batch_id",
        UserRuleSyncAuditStatus.STARTED,
    )

    /** {@inheritDoc} */
    override fun listByBatchId(batchId: String): List<UserRuleSyncAuditRecord> {
        require(batchId.isNotBlank()) { "用户级 Rule 同步批次 ID 不能为空" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM user_rule_sync_audit WHERE batch_id = ? ORDER BY created_at, id",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /** 固定 SQL 片段只由仓储内部提供；状态和限制数仍通过 JDBC 参数绑定。 */
    private fun listBatchIds(
        limit: Int,
        whereClause: String,
        orderByClause: String,
        status: UserRuleSyncAuditStatus? = null,
    ): List<String> {
        require(limit > 0) { "用户级 Rule 审计批次查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT batch_id FROM user_rule_sync_audit $whereClause GROUP BY batch_id ORDER BY $orderByClause LIMIT ?",
            ).use { statement ->
                var index = 1
                status?.let { statement.setString(index++, it.name) }
                statement.setInt(index, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.getString(1)) } }
            }
        }
    }

    /** 通过 `WHERE status = STARTED` 保证终态单向提交，重复或并发更新会明确失败。 */
    private fun updateTerminal(
        id: String,
        status: UserRuleSyncAuditStatus,
        actualTargetHash: String?,
        backupPath: Path?,
        errorMessage: String?,
        completedAt: Instant,
    ) {
        require(status != UserRuleSyncAuditStatus.STARTED) { "用户级 Rule 终态不能回到 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE user_rule_sync_audit
                SET status = ?, completed_at = ?, actual_target_hash = ?, backup_path = ?, error_message = ?
                WHERE id = ? AND status = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, status.name)
                statement.setString(2, completedAt.toString())
                statement.setString(3, actualTargetHash)
                statement.setString(4, backupPath?.toString())
                statement.setString(5, errorMessage)
                statement.setString(6, id)
                statement.setString(7, UserRuleSyncAuditStatus.STARTED.name)
                check(statement.executeUpdate() == 1) { "用户级 Rule 审计不存在或已进入终态：$id" }
            }
        }
    }

    /** 将数据库行恢复为不含任何 Rule 正文的领域对象。 */
    private fun ResultSet.toRecord(): UserRuleSyncAuditRecord = UserRuleSyncAuditRecord(
        id = getString("id"),
        batchId = getString("batch_id"),
        artifactId = getString("artifact_id"),
        activeVersionId = getString("active_version_id"),
        ruleName = getString("rule_name"),
        targetTool = ToolType.valueOf(getString("target_tool")),
        protocol = UserRuleProtocol.valueOf(getString("protocol")),
        targetPath = Path.of(getString("target_path")),
        operationType = SyncOperationType.valueOf(getString("operation_type")),
        expectedCentralHash = getString("expected_central_hash"),
        expectedTargetHash = getString("expected_target_hash"),
        actualTargetHash = getString("actual_target_hash"),
        status = UserRuleSyncAuditStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
        completedAt = getString("completed_at")?.let(Instant::parse),
        backupPath = getString("backup_path")?.let(Path::of),
        errorMessage = getString("error_message"),
    )
}
