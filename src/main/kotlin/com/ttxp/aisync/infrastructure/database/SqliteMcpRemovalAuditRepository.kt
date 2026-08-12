package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.McpRemovalAuditRecord
import com.ttxp.aisync.domain.McpRemovalAuditStatus
import com.ttxp.aisync.domain.McpRemovalScope
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import java.sql.ResultSet
import java.time.Instant

/**
 * 基于 SQLite 的 MCP 移除审计仓储。
 *
 * 创建与终态更新均使用独立短连接，使 STARTED 意图在文件写入前提交。更新只允许命中 STARTED，防止
 * 重复回调覆盖已经形成的审计终态；项目或中央制品之后被删除也不会影响这里的历史快照。
 */
class SqliteMcpRemovalAuditRepository(private val database: SqliteDatabase) : McpRemovalAuditRepository {
    /** {@inheritDoc} */
    override fun create(record: McpRemovalAuditRecord) {
        require(record.status == McpRemovalAuditStatus.STARTED) { "新建 MCP 移除审计必须处于 STARTED" }
        require(record.completedAt == null && record.installedFileHash == null && record.backupPath == null) {
            "STARTED MCP 移除审计不得提前包含执行结果"
        }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO mcp_removal_audit(
                    id, scope, tool, server_name, target_path, project_id, project_name,
                    expected_file_hash, expected_server_hash, status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, record.id)
                statement.setString(2, record.scope.name)
                statement.setString(3, record.tool.name)
                statement.setString(4, record.serverName)
                statement.setString(5, record.targetPath.toString())
                statement.setString(6, record.projectId)
                statement.setString(7, record.projectName)
                statement.setString(8, record.expectedFileHash)
                statement.setString(9, record.expectedServerHash)
                statement.setString(10, record.status.name)
                statement.setString(11, record.createdAt.toString())
                check(statement.executeUpdate() == 1) { "MCP 移除审计创建失败：${record.id}" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun markSucceeded(id: String, installedFileHash: String, backupPath: Path, completedAt: Instant) {
        updateTerminal(id, McpRemovalAuditStatus.SUCCEEDED, installedFileHash, backupPath, null, completedAt)
    }

    /** {@inheritDoc} */
    override fun markFailed(id: String, errorMessage: String, completedAt: Instant, backupPath: Path?) {
        updateTerminal(id, McpRemovalAuditStatus.FAILED, null, backupPath, errorMessage, completedAt)
    }

    /** {@inheritDoc} */
    override fun listRecent(limit: Int): List<McpRemovalAuditRecord> {
        require(limit in 1..100) { "MCP 移除审计条数必须在 1 到 100 之间" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT * FROM mcp_removal_audit ORDER BY created_at DESC LIMIT ?",
            ).use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun findById(id: String): McpRemovalAuditRecord? {
        require(id.isNotBlank()) { "MCP 移除审计 ID 不能为空" }
        return database.connect().use { connection ->
            connection.prepareStatement("SELECT * FROM mcp_removal_audit WHERE id = ?").use { statement ->
                statement.setString(1, id)
                statement.executeQuery().use { result -> if (result.next()) result.toRecord() else null }
            }
        }
    }

    /** 只允许 STARTED 到单一终态的状态转换，避免并发完成或重试篡改历史。 */
    private fun updateTerminal(
        id: String,
        status: McpRemovalAuditStatus,
        installedFileHash: String?,
        backupPath: Path?,
        errorMessage: String?,
        completedAt: Instant,
    ) {
        require(status != McpRemovalAuditStatus.STARTED) { "终态更新不能回到 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE mcp_removal_audit
                SET status = ?, completed_at = ?, installed_file_hash = ?, backup_path = ?, error_message = ?
                WHERE id = ? AND status = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, status.name)
                statement.setString(2, completedAt.toString())
                statement.setString(3, installedFileHash)
                statement.setString(4, backupPath?.toString())
                statement.setString(5, errorMessage)
                statement.setString(6, id)
                statement.setString(7, McpRemovalAuditStatus.STARTED.name)
                check(statement.executeUpdate() == 1) { "MCP 移除审计不存在或已进入终态：$id" }
            }
        }
    }

    /** 将一行受约束审计字段还原为领域模型；枚举未知时明确失败，禁止猜测作用域或工具。 */
    private fun ResultSet.toRecord(): McpRemovalAuditRecord = McpRemovalAuditRecord(
        id = getString("id"),
        scope = McpRemovalScope.valueOf(getString("scope")),
        tool = ToolType.valueOf(getString("tool")),
        serverName = getString("server_name"),
        targetPath = Path.of(getString("target_path")),
        projectId = getString("project_id"),
        projectName = getString("project_name"),
        expectedFileHash = getString("expected_file_hash"),
        expectedServerHash = getString("expected_server_hash"),
        status = McpRemovalAuditStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
        completedAt = getString("completed_at")?.let(Instant::parse),
        installedFileHash = getString("installed_file_hash"),
        backupPath = getString("backup_path")?.let(Path::of),
        errorMessage = getString("error_message"),
    )
}
