package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SkillRemovalAuditRecord
import com.ttxp.aisync.domain.SkillRemovalAuditStatus
import com.ttxp.aisync.domain.SkillRemovalScope
import java.nio.file.Path
import java.sql.ResultSet
import java.time.Instant

/** SQLite 的 Skill 目录移除审计实现；所有终态更新只允许从 STARTED 单向转换。 */
class SqliteSkillRemovalAuditRepository(private val database: SqliteDatabase) : SkillRemovalAuditRepository {
    /** {@inheritDoc} */
    override fun create(record: SkillRemovalAuditRecord) {
        require(record.status == SkillRemovalAuditStatus.STARTED) { "新建 Skill 移除审计必须处于 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO skill_removal_audit(
                    id, scope, skill_name, target_path, project_id, project_name,
                    expected_directory_hash, status, created_at, completed_at, backup_path, error_message
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, NULL)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, record.id)
                statement.setString(2, record.scope.name)
                statement.setString(3, record.skillName)
                statement.setString(4, record.targetPath.toString())
                statement.setString(5, record.projectId)
                statement.setString(6, record.projectName)
                statement.setString(7, record.expectedDirectoryHash)
                statement.setString(8, record.status.name)
                statement.setString(9, record.createdAt.toString())
                check(statement.executeUpdate() == 1) { "Skill 移除审计创建失败：${record.id}" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun markSucceeded(id: String, backupPath: Path, completedAt: Instant) =
        updateTerminal(id, SkillRemovalAuditStatus.SUCCEEDED, completedAt, backupPath, null)

    /** {@inheritDoc} */
    override fun markFailed(id: String, errorMessage: String, completedAt: Instant, backupPath: Path?) =
        updateTerminal(id, SkillRemovalAuditStatus.FAILED, completedAt, backupPath, errorMessage)

    /** {@inheritDoc} */
    override fun listRecent(limit: Int): List<SkillRemovalAuditRecord> {
        require(limit > 0) { "Skill 移除审计查询条数必须大于 0" }
        return database.connect().use { connection ->
            connection.prepareStatement("SELECT * FROM skill_removal_audit ORDER BY created_at DESC LIMIT ?").use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toRecord()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun findById(id: String): SkillRemovalAuditRecord? = database.connect().use { connection ->
        connection.prepareStatement("SELECT * FROM skill_removal_audit WHERE id = ?").use { statement ->
            statement.setString(1, id)
            statement.executeQuery().use { result -> if (result.next()) result.toRecord() else null }
        }
    }

    /** 终态比较条件同时约束旧状态，避免重复点击或并发调用改写已完成审计。 */
    private fun updateTerminal(
        id: String,
        status: SkillRemovalAuditStatus,
        completedAt: Instant,
        backupPath: Path?,
        errorMessage: String?,
    ) {
        require(status != SkillRemovalAuditStatus.STARTED) { "终态更新不能回到 STARTED" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE skill_removal_audit
                SET status = ?, completed_at = ?, backup_path = ?, error_message = ?
                WHERE id = ? AND status = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, status.name)
                statement.setString(2, completedAt.toString())
                statement.setString(3, backupPath?.toString())
                statement.setString(4, errorMessage)
                statement.setString(5, id)
                statement.setString(6, SkillRemovalAuditStatus.STARTED.name)
                check(statement.executeUpdate() == 1) { "Skill 移除审计不存在或已进入终态：$id" }
            }
        }
    }

    /** 将 JDBC 行转换为不含文件正文的领域快照。 */
    private fun ResultSet.toRecord(): SkillRemovalAuditRecord = SkillRemovalAuditRecord(
        id = getString("id"),
        scope = SkillRemovalScope.valueOf(getString("scope")),
        skillName = getString("skill_name"),
        targetPath = Path.of(getString("target_path")),
        projectId = getString("project_id"),
        projectName = getString("project_name"),
        expectedDirectoryHash = getString("expected_directory_hash"),
        status = SkillRemovalAuditStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
        completedAt = getString("completed_at")?.let(Instant::parse),
        backupPath = getString("backup_path")?.let(Path::of),
        errorMessage = getString("error_message"),
    )
}
