package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserSkillSyncAuditRecord
import com.ttxp.aisync.domain.UserSkillSyncAuditStatus
import java.nio.file.Path
import java.sql.ResultSet
import java.time.Instant

/** SQLite 用户级 Skill 同步审计实现；所有终态更新只允许从 STARTED 单向转换。 */
class SqliteUserSkillSyncAuditRepository(private val database: SqliteDatabase) : UserSkillSyncAuditRepository {
    /** {@inheritDoc} */
    override fun create(record: UserSkillSyncAuditRecord) {
        require(record.status == UserSkillSyncAuditStatus.STARTED) { "新建用户级 Skill 同步审计必须处于 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO user_skill_sync_audit(
                    id, batch_id, artifact_id, active_version_id, skill_name, target_tool, target_path,
                    operation_type, expected_central_hash, expected_target_hash, status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, record.id)
                statement.setString(2, record.batchId)
                statement.setString(3, record.artifactId)
                statement.setString(4, record.activeVersionId)
                statement.setString(5, record.skillName)
                statement.setString(6, record.targetTool.name)
                statement.setString(7, record.targetPath.toString())
                statement.setString(8, record.operationType.name)
                statement.setString(9, record.expectedCentralHash)
                statement.setString(10, record.expectedTargetHash)
                statement.setString(11, record.status.name)
                statement.setString(12, record.createdAt.toString())
                check(statement.executeUpdate() == 1) { "用户级 Skill 同步审计创建失败：${record.id}" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun markSucceeded(id: String, actualTargetHash: String, backupPath: Path?, completedAt: Instant) =
        updateTerminal(id, UserSkillSyncAuditStatus.SUCCEEDED, actualTargetHash, backupPath, null, completedAt)

    /** {@inheritDoc} */
    override fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant) =
        updateTerminal(id, UserSkillSyncAuditStatus.FAILED, null, backupPath, errorMessage, completedAt)

    /** {@inheritDoc} */
    override fun listRecent(limit: Int): List<UserSkillSyncAuditRecord> {
        require(limit > 0) { "用户级 Skill 同步审计查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM user_skill_sync_audit ORDER BY created_at DESC, id DESC LIMIT ?",
            ).use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun listRecentBatchIds(limit: Int): List<String> = listBatchIds(
        limit = limit,
        whereClause = "",
        orderByClause = "MAX(created_at) DESC, batch_id DESC",
    )

    /** {@inheritDoc} */
    override fun listStartedBatchIds(limit: Int): List<String> = listBatchIds(
        limit = limit,
        whereClause = "WHERE status = ?",
        orderByClause = "MIN(created_at), batch_id",
        status = UserSkillSyncAuditStatus.STARTED,
    )

    /** {@inheritDoc} */
    override fun findById(id: String): UserSkillSyncAuditRecord? = database.connect().use { connection ->
        connection.prepareStatement("SELECT * FROM user_skill_sync_audit WHERE id = ?").use { statement ->
            statement.setString(1, id)
            statement.executeQuery().use { result -> if (result.next()) result.toRecord() else null }
        }
    }

    /** {@inheritDoc} */
    override fun listByBatchId(batchId: String): List<UserSkillSyncAuditRecord> {
        require(batchId.isNotBlank()) { "用户级 Skill 同步批次 ID 不能为空" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM user_skill_sync_audit WHERE batch_id = ? ORDER BY created_at, id",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /**
     * 使用固定 SQL 片段查询批次身份；所有外部值继续通过 JDBC 参数绑定，调用方不能注入 SQL。
     * 最近历史按批次最新操作排序，STARTED 关注项按最早中断时间排序，两者都以批次数而非记录数限流。
     */
    private fun listBatchIds(
        limit: Int,
        whereClause: String,
        orderByClause: String,
        status: UserSkillSyncAuditStatus? = null,
    ): List<String> {
        require(limit > 0) { "用户级 Skill 同步审计批次查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT batch_id FROM user_skill_sync_audit $whereClause GROUP BY batch_id ORDER BY $orderByClause LIMIT ?",
            ).use { statement ->
                var parameterIndex = 1
                if (status != null) statement.setString(parameterIndex++, status.name)
                statement.setInt(parameterIndex, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.getString("batch_id")) } }
            }
        }
    }

    /** 终态更新携带旧状态条件，避免重复调用或并发流程改写已经完成的审计。 */
    private fun updateTerminal(
        id: String,
        status: UserSkillSyncAuditStatus,
        actualTargetHash: String?,
        backupPath: Path?,
        errorMessage: String?,
        completedAt: Instant,
    ) {
        require(status != UserSkillSyncAuditStatus.STARTED) { "终态更新不能回到 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE user_skill_sync_audit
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
                statement.setString(7, UserSkillSyncAuditStatus.STARTED.name)
                check(statement.executeUpdate() == 1) { "用户级 Skill 同步审计不存在或已进入终态：$id" }
            }
        }
    }

    /** 将 JDBC 行转换为不含 Skill 正文的领域审计快照。 */
    private fun ResultSet.toRecord(): UserSkillSyncAuditRecord = UserSkillSyncAuditRecord(
        id = getString("id"),
        batchId = getString("batch_id"),
        artifactId = getString("artifact_id"),
        activeVersionId = getString("active_version_id"),
        skillName = getString("skill_name"),
        targetTool = ToolType.valueOf(getString("target_tool")),
        targetPath = Path.of(getString("target_path")),
        operationType = SyncOperationType.valueOf(getString("operation_type")),
        expectedCentralHash = getString("expected_central_hash"),
        expectedTargetHash = getString("expected_target_hash"),
        status = UserSkillSyncAuditStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
        completedAt = getString("completed_at")?.let(Instant::parse),
        actualTargetHash = getString("actual_target_hash"),
        backupPath = getString("backup_path")?.let(Path::of),
        errorMessage = getString("error_message"),
    )
}
