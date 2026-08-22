package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

/**
 * 验证设置页历史清理只删除稳定终态日志及其独占备份，不触碰恢复关注记录。
 *
 * 测试使用独立临时 SQLite 和备份根，不读取或修改用户真实应用数据、项目目录或中央 Revision。
 */
class ApplicationHistoryCleanupServiceTest {
    /**
     * 场景：数据库同时包含成功同步、执行中的同步、成功移除审计和 STARTED 移除审计。
     * 预期：预览准确说明范围；执行后只移除三个稳定终态记录及其独占备份，处理中记录和备份保留。
     */
    @Test
    fun `clears terminal operation history while preserving recovery evidence`() {
        val temp = Files.createTempDirectory("ai-sync-history-cleanup-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val repository = SqliteSyncExecutionRepository(database)
            val backupRoot = temp.resolve("backups")

            val completed = repository.createJob(testPlan(temp, "completed"), batchId = "completed-batch")
            repository.updateJob(completed.id, SyncJobStatus.SUCCEEDED, completed = true)
            val protected = repository.createJob(testPlan(temp, "protected"), batchId = "protected-batch")
            insertRemovalAudits(database)

            val completedBackup = createBackup(backupRoot, "completed-batch", "completed-data")
            val protectedBackup = createBackup(backupRoot, "protected-batch", "protected-data")
            val mcpBackup = createBackup(backupRoot, "mcp-finished", "mcp-data")
            val skillBackup = createBackup(backupRoot, "skill-failed", "skill-data")
            val startedBackup = createBackup(backupRoot, "mcp-started", "started-data")
            val userSkillBackup = createBackup(backupRoot, "user-skill-finished-batch", "user-skill-data")
            val userSkillStartedBackup = createBackup(backupRoot, "user-skill-started-batch", "user-skill-started-data")
            val userMcpBackup = createBackup(backupRoot, "user-mcp-finished-batch", "user-mcp-data")
            val userMcpStartedBackup = createBackup(backupRoot, "user-mcp-started-batch", "user-mcp-started-data")

            val service = ApplicationHistoryCleanupService(database = database, backupRoot = backupRoot)
            val preview = service.preview()

            assertEquals(1, preview.syncJobCount)
            assertEquals(1, preview.syncExecutionCount)
            assertEquals(1, preview.mcpRemovalAuditCount)
            assertEquals(1, preview.skillRemovalAuditCount)
            assertEquals(1, preview.userSkillSyncAuditCount)
            assertEquals(1, preview.userMcpSyncAuditCount)
            assertEquals(5, preview.backupBatchCount)
            assertEquals(4, preview.protectedRecordCount)
            assertTrue(preview.reclaimableBytes > 0L)

            val result = service.clear()

            assertEquals(1, result.syncJobCount)
            assertEquals(1, result.syncExecutionCount)
            assertEquals(1, result.mcpRemovalAuditCount)
            assertEquals(1, result.skillRemovalAuditCount)
            assertEquals(1, result.userSkillSyncAuditCount)
            assertEquals(1, result.userMcpSyncAuditCount)
            assertEquals(5, result.backupBatchCount)
            assertTrue(result.warnings.isEmpty())
            assertFalse(Files.exists(completedBackup))
            assertFalse(Files.exists(mcpBackup))
            assertFalse(Files.exists(skillBackup))
            assertFalse(Files.exists(userSkillBackup))
            assertFalse(Files.exists(userMcpBackup))
            assertTrue(Files.exists(protectedBackup))
            assertTrue(Files.exists(startedBackup))
            assertTrue(Files.exists(userSkillStartedBackup))
            assertTrue(Files.exists(userMcpStartedBackup))
            assertEquals(protected.id, repository.listRecentJobs().single().id)
            assertDatabaseCounts(database, expectedMcpAudits = 1, expectedSkillAudits = 0)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：候选备份原子隔离时，另一入口把原成功作业切换为正在历史撤销的 REVERTING。
     * 预期：事务内状态复核拒绝删除，已经隔离的备份原子移回，作业和逐项日志都完整保留。
     */
    @Test
    fun `restores isolated backup when terminal job starts reverting during cleanup`() {
        val temp = Files.createTempDirectory("ai-sync-history-cleanup-race-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val repository = SqliteSyncExecutionRepository(database)
            val backupRoot = temp.resolve("backups")
            val job = repository.createJob(testPlan(temp, "race"), batchId = "race-batch")
            repository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            val backup = createBackup(backupRoot, "race-batch", "race-data")
            var firstMove = true
            val racingMover = AtomicPathMover { source, target ->
                if (firstMove) {
                    firstMove = false
                    repository.updateJob(job.id, SyncJobStatus.REVERTING, "用户开始撤销")
                }
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
            }
            val service = ApplicationHistoryCleanupService(
                database = database,
                backupRoot = backupRoot,
                atomicMover = racingMover,
            )

            assertFailsWith<IllegalStateException> { service.clear() }

            assertTrue(Files.exists(backup))
            val (retainedJob, retainedExecutions) = repository.loadJob(job.id)
            assertEquals(SyncJobStatus.REVERTING, retainedJob.status)
            assertEquals(1, retainedExecutions.size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：两个成功作业分别完成于 60 天前和 10 天前，用户选择保留最近 30 天。
     * 预期：只删除较旧作业和备份，较新终态记录作为日期保留项继续可浏览。
     */
    @Test
    fun `clears only terminal history older than requested retention days`() {
        val temp = Files.createTempDirectory("ai-sync-history-cleanup-date-test")
        try {
            val referenceTime = Instant.parse("2026-08-12T00:00:00Z")
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val repository = SqliteSyncExecutionRepository(database)
            val backupRoot = temp.resolve("backups")
            val oldJob = repository.createJob(testPlan(temp, "old"), batchId = "old-batch")
            val recentJob = repository.createJob(testPlan(temp, "recent"), batchId = "recent-batch")
            repository.updateJob(oldJob.id, SyncJobStatus.SUCCEEDED, completed = true)
            repository.updateJob(recentJob.id, SyncJobStatus.SUCCEEDED, completed = true)
            setCompletedAt(database, oldJob.id, referenceTime.minusSeconds(60L * 24L * 60L * 60L))
            setCompletedAt(database, recentJob.id, referenceTime.minusSeconds(10L * 24L * 60L * 60L))
            val oldBackup = createBackup(backupRoot, "old-batch", "old")
            val recentBackup = createBackup(backupRoot, "recent-batch", "recent")
            val request = ApplicationHistoryCleanupRequest(
                mode = ApplicationHistoryCleanupMode.BEFORE_DAYS,
                retentionDays = 30,
            )
            val service = ApplicationHistoryCleanupService(
                database = database,
                backupRoot = backupRoot,
                now = { referenceTime },
            )

            val preview = service.preview(request)
            assertEquals(1, preview.syncJobCount)
            assertEquals(1, preview.dateRetainedRecordCount)

            service.clear(request)

            assertFalse(Files.exists(oldBackup))
            assertTrue(Files.exists(recentBackup))
            assertEquals(recentJob.id, repository.listRecentJobs().single().id)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：成功项目作业和用户级 Skill 审计各有 before 备份，另有一个未引用遗留批次，用户选择
     * “仅清空全部备份”。预期：三个目录都删除，两类日志正文保留，但所有备份引用和项目历史回滚
     * 资格被清空。
     */
    @Test
    fun `clears all removable backups while retaining operation audit rows`() {
        val temp = Files.createTempDirectory("ai-sync-history-cleanup-backups-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val repository = SqliteSyncExecutionRepository(database)
            val backupRoot = temp.resolve("backups")
            val job = repository.createJob(testPlan(temp, "backup-only"), batchId = "backup-only-batch")
            repository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            val operationBackup = createBackup(backupRoot, "backup-only-batch", "operation")
            val orphanBackup = createBackup(backupRoot, "orphan-batch", "orphan")
            val userSkillBackup = createBackup(backupRoot, "user-skill-backup-batch", "user-skill-operation")
            val userMcpBackup = createBackup(backupRoot, "user-mcp-backup-batch", "user-mcp-operation")
            database.connect().use { connection ->
                connection.prepareStatement(
                    "UPDATE sync_execution SET backup_path = ?, rollback_metadata_captured = 1 WHERE job_id = ?",
                ).use { statement ->
                    statement.setString(1, operationBackup.resolve("before.txt").toString())
                    statement.setString(2, job.id)
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    """
                    INSERT INTO user_mcp_sync_audit(
                        id, batch_id, source_kind, artifact_id, active_version_id, server_name,
                        target_tool, target_path, operation_type, status, created_at, completed_at, backup_path
                    ) VALUES (
                        'user-mcp-backup', 'user-mcp-backup-batch', 'CENTRAL', 'artifact', 'version', 'server',
                        'CURSOR', 'target', 'UPDATE', 'SUCCEEDED', ?, ?, ?
                    )
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, Instant.EPOCH.toString())
                    statement.setString(2, Instant.EPOCH.toString())
                    statement.setString(3, userMcpBackup.resolve("before.txt").toString())
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    """
                    INSERT INTO user_skill_sync_audit(
                        id, batch_id, artifact_id, active_version_id, skill_name, target_tool, target_path,
                        operation_type, expected_central_hash, status, created_at, completed_at,
                        actual_target_hash, backup_path
                    ) VALUES (
                        'user-skill-backup', 'user-skill-backup-batch', 'artifact', 'version', 'skill',
                        'CODEX', 'target', 'UPDATE', 'central-hash', 'SUCCEEDED', ?, ?, 'central-hash', ?
                    )
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, Instant.EPOCH.toString())
                    statement.setString(2, Instant.EPOCH.toString())
                    statement.setString(3, userSkillBackup.resolve("before.txt").toString())
                    statement.executeUpdate()
                }
            }
            val request = ApplicationHistoryCleanupRequest(mode = ApplicationHistoryCleanupMode.ALL_BACKUPS)
            val service = ApplicationHistoryCleanupService(database = database, backupRoot = backupRoot)

            val preview = service.preview(request)
            assertEquals(1, preview.syncJobCount)
            assertEquals(1, preview.userSkillSyncAuditCount)
            assertEquals(1, preview.userMcpSyncAuditCount)
            assertEquals(4, preview.backupBatchCount)

            val result = service.clear(request)

            assertEquals(1, result.syncJobCount)
            assertEquals(1, result.userSkillSyncAuditCount)
            assertEquals(1, result.userMcpSyncAuditCount)
            assertEquals(4, result.backupBatchCount)
            assertFalse(Files.exists(operationBackup))
            assertFalse(Files.exists(orphanBackup))
            assertFalse(Files.exists(userSkillBackup))
            assertFalse(Files.exists(userMcpBackup))
            val (retainedJob, retainedExecutions) = repository.loadJob(job.id)
            assertEquals(SyncJobStatus.SUCCEEDED, retainedJob.status)
            assertEquals(1, retainedExecutions.size)
            assertEquals(null, retainedExecutions.single().backupPath)
            assertFalse(retainedExecutions.single().rollbackMetadataCaptured)
            database.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "SELECT backup_path FROM user_skill_sync_audit WHERE id = 'user-skill-backup'",
                    ).use { resultSet ->
                        assertTrue(resultSet.next())
                        assertEquals(null, resultSet.getString("backup_path"))
                    }
                    statement.executeQuery(
                        "SELECT backup_path FROM user_mcp_sync_audit WHERE id = 'user-mcp-backup'",
                    ).use { resultSet ->
                        assertTrue(resultSet.next())
                        assertEquals(null, resultSet.getString("backup_path"))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：数据库只有一条不带备份的已成功用户级 Rule 同步审计。
     * 预期：预览仍必须显示可清理，并在执行后精确返回 Rule 审计计数，避免设置页
     * 因备份数为 0 而误报“没有可清理的数据”。
     */
    @Test
    fun `counts terminal user rule audit even when it has no backup`() {
        val temp = Files.createTempDirectory("ai-sync-history-cleanup-user-rule-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            database.connect().use { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO user_rule_sync_audit(
                        id, batch_id, artifact_id, active_version_id, rule_name, target_tool, protocol,
                        target_path, operation_type, expected_central_hash, status, created_at, completed_at
                    ) VALUES (
                        'user-rule-finished', 'user-rule-finished-batch', 'artifact', 'version', 'rule',
                        'CODEX', 'CODEX_USER_REFERENCED_GUIDANCE', 'target-user-rule', 'CREATE',
                        'central-hash', 'SUCCEEDED', ?, ?
                    )
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, Instant.EPOCH.toString())
                    statement.setString(2, Instant.EPOCH.toString())
                    statement.executeUpdate()
                }
            }
            val service = ApplicationHistoryCleanupService(
                database = database,
                backupRoot = temp.resolve("backups"),
            )

            val preview = service.preview()
            assertEquals(1, preview.userRuleSyncAuditCount)
            assertEquals(0, preview.backupBatchCount)
            assertTrue(preview.hasClearableData)

            val result = service.clear()
            assertEquals(1, result.userRuleSyncAuditCount)
            database.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT COUNT(*) FROM user_rule_sync_audit").use { resultSet ->
                        assertTrue(resultSet.next())
                        assertEquals(0, resultSet.getInt(1))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 写入一个终态 MCP、一个 STARTED MCP 和一个终态 Skill 审计，覆盖两类独立操作日志。 */
    private fun insertRemovalAudits(database: SqliteDatabase) {
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO mcp_removal_audit(
                    id, scope, tool, server_name, target_path, expected_file_hash,
                    expected_server_hash, status, created_at
                ) VALUES (?, 'USER', 'CODEX', 'server', ?, 'file-hash', 'server-hash', ?, ?)
                """.trimIndent(),
            ).use { statement ->
                listOf("mcp-finished" to "SUCCEEDED", "mcp-started" to "STARTED").forEach { (id, status) ->
                    statement.setString(1, id)
                    statement.setString(2, "target-$id")
                    statement.setString(3, status)
                    statement.setString(4, Instant.EPOCH.toString())
                    statement.addBatch()
                }
                statement.executeBatch()
            }
            connection.prepareStatement(
                """
                INSERT INTO user_mcp_sync_audit(
                    id, batch_id, source_kind, artifact_id, active_version_id, server_name,
                    target_tool, target_path, operation_type, status, created_at, backup_path
                ) VALUES (?, ?, 'CENTRAL', 'artifact', 'version', 'server', 'CURSOR', 'target-user-mcp',
                    'UPDATE', ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                listOf(
                    Triple("user-mcp-finished", "user-mcp-finished-batch", "SUCCEEDED"),
                    Triple("user-mcp-started", "user-mcp-started-batch", "STARTED"),
                ).forEach { (id, batchId, status) ->
                    statement.setString(1, id)
                    statement.setString(2, batchId)
                    statement.setString(3, status)
                    statement.setString(4, Instant.EPOCH.toString())
                    statement.setString(5, "placeholder")
                    statement.addBatch()
                }
                statement.executeBatch()
            }
            connection.prepareStatement(
                """
                INSERT INTO skill_removal_audit(
                    id, scope, skill_name, target_path, expected_directory_hash, status, created_at
                ) VALUES ('skill-failed', 'USER', 'skill', 'target-skill', 'directory-hash', 'FAILED', ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, Instant.EPOCH.toString())
                statement.executeUpdate()
            }
            connection.prepareStatement(
                """
                INSERT INTO user_skill_sync_audit(
                    id, batch_id, artifact_id, active_version_id, skill_name, target_tool, target_path,
                    operation_type, expected_central_hash, status, created_at, backup_path
                ) VALUES (?, ?, 'artifact', 'version', 'skill', 'CODEX', 'target-user-skill',
                    'UPDATE', 'central-hash', ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                listOf(
                    Triple("user-skill-finished", "user-skill-finished-batch", "SUCCEEDED"),
                    Triple("user-skill-started", "user-skill-started-batch", "STARTED"),
                ).forEach { (id, batchId, status) ->
                    statement.setString(1, id)
                    statement.setString(2, batchId)
                    statement.setString(3, status)
                    statement.setString(4, Instant.EPOCH.toString())
                    statement.setString(5, "placeholder")
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        }
    }

    /** 创建符合统一布局的批次目录和普通文件，使预览可以验证真实字节统计。 */
    private fun createBackup(backupRoot: Path, batchId: String, content: String): Path {
        val directory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("before.txt"), content)
        return directory
    }

    /** 精确设置测试作业完成时间，避免依赖测试运行机器的当前日期。 */
    private fun setCompletedAt(database: SqliteDatabase, jobId: String, completedAt: Instant) {
        database.connect().use { connection ->
            connection.prepareStatement("UPDATE sync_job SET completed_at = ? WHERE id = ?").use { statement ->
                statement.setString(1, completedAt.toString())
                statement.setString(2, jobId)
                statement.executeUpdate()
            }
        }
    }

    /** 清理后直接核对两张独立审计表，确保 STARTED MCP 被保留且终态 Skill 被删除。 */
    private fun assertDatabaseCounts(
        database: SqliteDatabase,
        expectedMcpAudits: Int,
        expectedSkillAudits: Int,
    ) {
        database.connect().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM mcp_removal_audit").use { result ->
                    result.next()
                    assertEquals(expectedMcpAudits, result.getInt(1))
                }
                statement.executeQuery("SELECT COUNT(*) FROM skill_removal_audit").use { result ->
                    result.next()
                    assertEquals(expectedSkillAudits, result.getInt(1))
                }
                statement.executeQuery("SELECT COUNT(*) FROM user_skill_sync_audit").use { result ->
                    result.next()
                    assertEquals(1, result.getInt(1))
                }
                statement.executeQuery("SELECT COUNT(*) FROM user_mcp_sync_audit").use { result ->
                    result.next()
                    assertEquals(1, result.getInt(1))
                }
            }
        }
    }

    /** 创建不访问真实项目文件的最小 Skill 计划；仓储只把目标路径当作审计快照保存。 */
    private fun testPlan(temp: Path, suffix: String): SyncPlan = SyncPlan(
        id = "plan-$suffix",
        projectId = "project-$suffix",
        projectName = "project-$suffix",
        createdAt = Instant.EPOCH,
        operations = listOf(
            SyncPlanOperation(
                subscriptionId = "subscription-$suffix",
                artifactId = "artifact-$suffix",
                artifactName = "skill-$suffix",
                targetTool = ToolType.CODEX,
                targetPath = temp.resolve("target-$suffix"),
                activeVersionId = "version-$suffix",
                operationType = SyncOperationType.CREATE,
                state = SyncState.MISSING,
                centralHash = "central-$suffix",
                targetHash = null,
                baselineHash = null,
                fileDiffs = emptyList(),
                warnings = emptyList(),
            ),
        ),
        warnings = emptyList(),
    )
}
