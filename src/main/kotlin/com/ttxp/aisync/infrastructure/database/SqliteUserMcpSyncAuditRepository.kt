package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import java.nio.file.Path
import java.sql.ResultSet
import java.time.Instant

/** SQLite 用户级 MCP 审计实现；参数绑定确保名称和路径不会进入 SQL 结构。 */
class SqliteUserMcpSyncAuditRepository(private val database: SqliteDatabase) : UserMcpSyncAuditRepository {
    /** {@inheritDoc} */
    override fun create(record: UserMcpSyncAuditRecord) {
        require(record.status == UserMcpSyncAuditStatus.STARTED) { "新建用户级 MCP 审计必须处于 STARTED" }
        require(record.batchId.isNotBlank() && record.serverName.isNotBlank()) { "用户级 MCP 审计身份不能为空" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO user_mcp_sync_audit(
                    id, batch_id, source_kind, artifact_id, active_version_id, server_name, source_tool,
                    target_tool, target_path, operation_type, status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, record.id)
                statement.setString(2, record.batchId)
                statement.setString(3, record.sourceKind.name)
                statement.setString(4, record.artifactId)
                statement.setString(5, record.activeVersionId)
                statement.setString(6, record.serverName)
                statement.setString(7, record.sourceTool?.name)
                statement.setString(8, record.targetTool.name)
                statement.setString(9, record.targetPath.toString())
                statement.setString(10, record.operationType.name)
                statement.setString(11, record.status.name)
                statement.setString(12, record.createdAt.toString())
                check(statement.executeUpdate() == 1) { "用户级 MCP 审计创建失败：${record.id}" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun markSucceeded(id: String, backupPath: Path?, completedAt: Instant) =
        updateTerminal(id, UserMcpSyncAuditStatus.SUCCEEDED, backupPath, null, completedAt)

    /** {@inheritDoc} */
    override fun markFailed(id: String, errorMessage: String, backupPath: Path?, completedAt: Instant) =
        updateTerminal(id, UserMcpSyncAuditStatus.FAILED, backupPath, errorMessage, completedAt)

    /** {@inheritDoc} */
    override fun listRecent(limit: Int): List<UserMcpSyncAuditRecord> {
        require(limit > 0) { "用户级 MCP 审计查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM user_mcp_sync_audit ORDER BY created_at DESC, id DESC LIMIT ?",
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
        status = UserMcpSyncAuditStatus.STARTED,
    )

    /** {@inheritDoc} */
    override fun findById(id: String): UserMcpSyncAuditRecord? = database.connect().use { connection ->
        connection.prepareStatement("SELECT * FROM user_mcp_sync_audit WHERE id = ?").use { statement ->
            statement.setString(1, id)
            statement.executeQuery().use { result -> if (result.next()) result.toRecord() else null }
        }
    }

    /** {@inheritDoc} */
    override fun listByBatchId(batchId: String): List<UserMcpSyncAuditRecord> {
        require(batchId.isNotBlank()) { "用户级 MCP 审计批次 ID 不能为空" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM user_mcp_sync_audit WHERE batch_id = ? ORDER BY created_at, id",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /**
     * 查询批次身份而不读取 MCP 配置内容。SQL 结构只由仓储内固定片段组成，状态和上限均参数化；
     * 这样既能按完整批次展示历史，也能让很早的 STARTED 不受普通最近记录挤出。
     */
    private fun listBatchIds(
        limit: Int,
        whereClause: String,
        orderByClause: String,
        status: UserMcpSyncAuditStatus? = null,
    ): List<String> {
        require(limit > 0) { "用户级 MCP 审计批次查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT batch_id FROM user_mcp_sync_audit $whereClause GROUP BY batch_id ORDER BY $orderByClause LIMIT ?",
            ).use { statement ->
                var parameterIndex = 1
                if (status != null) statement.setString(parameterIndex++, status.name)
                statement.setInt(parameterIndex, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.getString("batch_id")) } }
            }
        }
    }

    /** 终态更新携带旧状态条件，重复调用或并发终态竞争必须失败。 */
    private fun updateTerminal(
        id: String,
        status: UserMcpSyncAuditStatus,
        backupPath: Path?,
        errorMessage: String?,
        completedAt: Instant,
    ) {
        require(status != UserMcpSyncAuditStatus.STARTED) { "用户级 MCP 审计终态不能回到 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE user_mcp_sync_audit
                SET status = ?, completed_at = ?, backup_path = ?, error_message = ?
                WHERE id = ? AND status = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, status.name)
                statement.setString(2, completedAt.toString())
                statement.setString(3, backupPath?.toString())
                statement.setString(4, errorMessage)
                statement.setString(5, id)
                statement.setString(6, UserMcpSyncAuditStatus.STARTED.name)
                check(statement.executeUpdate() == 1) { "用户级 MCP 审计不存在或已进入终态：$id" }
            }
        }
    }

    /** JDBC 行只映射安全元数据，不读取任何 MCP 配置正文。 */
    private fun ResultSet.toRecord(): UserMcpSyncAuditRecord = UserMcpSyncAuditRecord(
        id = getString("id"),
        batchId = getString("batch_id"),
        sourceKind = UserMcpSyncSourceKind.valueOf(getString("source_kind")),
        artifactId = getString("artifact_id"),
        activeVersionId = getString("active_version_id"),
        serverName = getString("server_name"),
        sourceTool = getString("source_tool")?.let(ToolType::valueOf),
        targetTool = ToolType.valueOf(getString("target_tool")),
        targetPath = Path.of(getString("target_path")),
        operationType = SyncOperationType.valueOf(getString("operation_type")),
        status = UserMcpSyncAuditStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
        completedAt = getString("completed_at")?.let(Instant::parse),
        backupPath = getString("backup_path")?.let(Path::of),
        errorMessage = getString("error_message"),
    )
}
