package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJob
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleTargetManagementMode
import java.nio.file.Path
import java.sql.ResultSet
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/**
 * SQLite 同步作业日志仓储。
 *
 * 创建作业时把项目名称、目标路径、Revision 与 Hash 一并快照，避免项目或订阅之后被删除导致
 * 历史不可解释。状态更新使用独立短连接；执行器在调用返回后才进入下一文件系统阶段。
 */
class SqliteSyncExecutionRepository(private val database: SqliteDatabase) : SyncExecutionRepository {
    /** {@inheritDoc} */
    override fun createJob(plan: SyncPlan, batchId: String?): SyncJob {
        val jobId = UUID.randomUUID().toString()
        val job = SyncJob(
            id = jobId,
            // 单项目入口没有上层批次时，以作业自身作为批次，保持旧调用方的一作业一批次语义。
            batchId = batchId ?: jobId,
            projectId = plan.projectId,
            projectName = plan.projectName,
            planId = plan.id,
            status = SyncJobStatus.PREPARING,
            createdAt = Instant.now(),
            completedAt = null,
            errorMessage = null,
            artifactType = ArtifactType.SKILL,
        )
        persistJob(
            job,
            plan.operations.map { operation ->
                ExecutionOperationSeed(
                    subscriptionId = operation.subscriptionId,
                    artifactName = operation.artifactName,
                    activeVersionId = operation.activeVersionId,
                    operationType = operation.operationType,
                    targetPath = operation.targetPath,
                    expectedCentralHash = operation.centralHash,
                    expectedTargetHash = operation.targetHash,
                    expectedContainerHash = null,
                )
            },
        )
        return job
    }

    /** {@inheritDoc} */
    override fun createMcpJob(plan: McpSyncPlan, batchId: String?): SyncJob {
        val jobId = UUID.randomUUID().toString()
        val job = SyncJob(
            id = jobId,
            // 混合同步由编排层传入统一批次；独立 MCP 同步仍以自身作业 ID 作为批次。
            batchId = batchId ?: jobId,
            projectId = plan.projectId,
            projectName = plan.projectName,
            // McpSyncPlan 当前不持久化预览 ID；生成独立审计 ID，安全性仍由 Hash/Revision 二次校验保证。
            planId = "mcp-${UUID.randomUUID()}",
            status = SyncJobStatus.PREPARING,
            createdAt = Instant.now(),
            completedAt = null,
            errorMessage = null,
            artifactType = ArtifactType.MCP,
        )
        persistJob(
            job,
            plan.operations.map { operation ->
                ExecutionOperationSeed(
                    subscriptionId = operation.subscriptionId,
                    artifactName = operation.artifactName,
                    activeVersionId = operation.activeVersionId,
                    operationType = operation.operationType,
                    targetPath = operation.targetPath,
                    expectedCentralHash = operation.centralHash,
                    expectedTargetHash = operation.targetServerHash,
                    expectedContainerHash = operation.targetFileHash,
                )
            },
        )
        return job
    }

    /** {@inheritDoc} */
    override fun createRuleJob(plan: RuleSyncPlan, batchId: String?): SyncJob {
        val jobId = UUID.randomUUID().toString()
        /*
         * Codex Guidance 根允许由设置改成任意安全项目相对目录，不能再按固定父目录层数从目标文件
         * 反推项目根。作业创建时从已登记项目读取权威根路径，随后只用它定位 manifest。
         */
        val projectRoot = findRegisteredProjectRoot(plan.projectId)
        val job = SyncJob(
            id = jobId,
            // 混合同步由编排层传入统一批次；独立 Rule 同步仍以自身作业 ID 作为批次。
            batchId = batchId ?: jobId,
            projectId = plan.projectId,
            projectName = plan.projectName,
            // RuleSyncPlan 与 MCP 一样不持久化预览 ID；安全性由 ACTIVE Revision 和双 Hash 二次校验保证。
            planId = "rule-${UUID.randomUUID()}",
            status = SyncJobStatus.PREPARING,
            createdAt = Instant.now(),
            completedAt = null,
            errorMessage = null,
            artifactType = ArtifactType.RULE,
        )
        persistJob(
            job,
            plan.operations.map { operation ->
                ExecutionOperationSeed(
                    subscriptionId = operation.subscriptionId,
                    artifactName = operation.artifactName,
                    activeVersionId = operation.activeVersionId,
                    operationType = operation.operationType,
                    targetPath = operation.targetPath,
                    expectedCentralHash = operation.centralHash,
                    expectedTargetHash = operation.targetHash,
                    expectedContainerHash = operation.desiredContainerHash,
                    ruleManagementMode = operation.managementMode,
                    desiredTargetHash = operation.desiredTargetHash,
                    expectedPreviousContainerHash = operation.containerHash,
                    manifestPath = when (operation.managementMode) {
                        RuleTargetManagementMode.MANAGED_BLOCK ->
                            operation.targetPath.parent.resolve(".ai-sync-tool/rule-manifest.json").normalize()
                        RuleTargetManagementMode.REFERENCED_GUIDANCE -> {
                            val normalizedTarget = operation.targetPath.toAbsolutePath().normalize()
                            require(normalizedTarget.startsWith(projectRoot) && normalizedTarget != projectRoot) {
                                "Codex Guidance 目标路径越出已登记项目：$normalizedTarget"
                            }
                            projectRoot.resolve(".ai-sync-tool/rule-manifest.json").normalize()
                        }
                        RuleTargetManagementMode.INDEPENDENT_FILE -> null
                    },
                    expectedManifestHash = operation.manifestHash,
                    desiredManifestHash = operation.desiredManifestHash,
                )
            },
        )
        return job
    }

    /**
     * 读取 Rule 作业所属项目的权威根目录。
     *
     * @param projectId [RuleSyncPlan] 中的已登记项目 ID，不可为空。
     * @return 数据库保存的规范化绝对项目根；方法不要求目标目录已经存在。
     * @throws IllegalArgumentException 项目在计划后被删除或根路径为空时抛出，作业不会落库。
     */
    private fun findRegisteredProjectRoot(projectId: String): Path = database.connect().use { connection ->
        connection.prepareStatement("SELECT root_path FROM project WHERE id = ?").use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { resultSet ->
                require(resultSet.next()) { "Rule 同步项目不存在或已被删除：$projectId" }
                Path.of(resultSet.getString("root_path")).toAbsolutePath().normalize()
            }
        }
    }

    /** 在单个事务内保存作业头和按预览顺序排列的操作恢复快照。 */
    private fun persistJob(job: SyncJob, operations: List<ExecutionOperationSeed>) {
        database.connect().use { connection ->
            connection.autoCommit = false
            try {
                connection.prepareStatement(
                    "INSERT INTO sync_job(id, batch_id, project_id, project_name, plan_id, status, created_at, artifact_type) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                ).use { statement ->
                    statement.setString(1, job.id)
                    statement.setString(2, job.batchId)
                    statement.setString(3, job.projectId)
                    statement.setString(4, job.projectName)
                    statement.setString(5, job.planId)
                    statement.setString(6, job.status.name)
                    statement.setString(7, job.createdAt.toString())
                    statement.setString(8, job.artifactType.name)
                    statement.executeUpdate()
                }
                operations.forEachIndexed { index, operation ->
                    // 在任何文件写入前，从同一数据库事务读取当前基线并写入不可变作业快照。
                    // null 表示该订阅此前从未成功同步；rollback_metadata_captured=1 用于与旧日志区分。
                    val previousBaseline = loadBaseline(connection, operation.subscriptionId)
                    connection.prepareStatement(
                        """
                        INSERT INTO sync_execution(
                            id, job_id, subscription_id, artifact_name, active_version_id,
                            operation_type, target_path, expected_central_hash, expected_target_hash,
                            stage, operation_order, expected_container_hash, rule_management_mode,
                            desired_target_hash, expected_previous_container_hash, manifest_path,
                            expected_manifest_hash, desired_manifest_hash, rollback_metadata_captured,
                            previous_baseline_version_id, previous_baseline_central_hash,
                            previous_baseline_target_hash, previous_baseline_synced_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?)
                        """.trimIndent(),
                    ).use { statement ->
                        statement.setString(1, UUID.randomUUID().toString())
                        statement.setString(2, job.id)
                        statement.setString(3, operation.subscriptionId)
                        statement.setString(4, operation.artifactName)
                        statement.setString(5, operation.activeVersionId)
                        statement.setString(6, operation.operationType.name)
                        statement.setString(7, operation.targetPath.toString())
                        statement.setString(8, operation.expectedCentralHash)
                        statement.setString(9, operation.expectedTargetHash)
                        statement.setString(10, SyncExecutionStage.PREPARING.name)
                        statement.setInt(11, index)
                        statement.setString(12, operation.expectedContainerHash)
                        statement.setString(13, operation.ruleManagementMode.name)
                        statement.setString(14, operation.desiredTargetHash)
                        statement.setString(15, operation.expectedPreviousContainerHash)
                        statement.setString(16, operation.manifestPath?.toString())
                        statement.setString(17, operation.expectedManifestHash)
                        statement.setString(18, operation.desiredManifestHash)
                        statement.setString(19, previousBaseline?.artifactVersionId)
                        statement.setString(20, previousBaseline?.centralHash)
                        statement.setString(21, previousBaseline?.targetHash)
                        statement.setString(22, previousBaseline?.syncedAt?.toString())
                        statement.executeUpdate()
                    }
                }
                connection.commit()
            } catch (error: Exception) {
                // 作业头与操作明细必须同时存在，否则崩溃恢复缺少关键路径和 Hash，不能允许半条日志。
                connection.rollback()
                throw error
            }
        }
    }

    /** {@inheritDoc} */
    override fun updateJob(jobId: String, status: SyncJobStatus, errorMessage: String?, completed: Boolean) {
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE sync_job
                SET status = ?, error_message = ?, completed_at = CASE WHEN ? = 1 THEN ? ELSE completed_at END
                WHERE id = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, status.name)
                statement.setString(2, errorMessage)
                statement.setInt(3, if (completed) 1 else 0)
                statement.setString(4, Instant.now().toString())
                statement.setString(5, jobId)
                check(statement.executeUpdate() == 1) { "找不到同步作业：$jobId" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun updateOperation(
        operationId: String,
        stage: SyncExecutionStage,
        backupPath: Path?,
        rollbackPath: Path?,
        stagingPath: Path?,
        actualTargetHash: String?,
        expectedContainerHash: String?,
        actualContainerHash: String?,
        installedContainerHash: String?,
        actualManifestHash: String?,
        manifestRollbackPath: Path?,
        manifestStagingPath: Path?,
        errorMessage: String?,
    ) {
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                UPDATE sync_execution SET stage = ?,
                    backup_path = COALESCE(?, backup_path),
                    rollback_path = COALESCE(?, rollback_path),
                    staging_path = COALESCE(?, staging_path),
                    actual_target_hash = COALESCE(?, actual_target_hash),
                    expected_container_hash = COALESCE(?, expected_container_hash),
                    actual_container_hash = COALESCE(?, actual_container_hash),
                    installed_container_hash = COALESCE(?, installed_container_hash),
                    actual_manifest_hash = COALESCE(?, actual_manifest_hash),
                    manifest_rollback_path = COALESCE(?, manifest_rollback_path),
                    manifest_staging_path = COALESCE(?, manifest_staging_path),
                    error_message = ?
                WHERE id = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, stage.name)
                statement.setString(2, backupPath?.toString())
                statement.setString(3, rollbackPath?.toString())
                statement.setString(4, stagingPath?.toString())
                statement.setString(5, actualTargetHash)
                statement.setString(6, expectedContainerHash)
                statement.setString(7, actualContainerHash)
                statement.setString(8, installedContainerHash)
                statement.setString(9, actualManifestHash)
                statement.setString(10, manifestRollbackPath?.toString())
                statement.setString(11, manifestStagingPath?.toString())
                statement.setString(12, errorMessage)
                statement.setString(13, operationId)
                check(statement.executeUpdate() == 1) { "找不到同步操作：$operationId" }
            }
        }
    }

    /** {@inheritDoc} */
    override fun loadJob(jobId: String): Pair<SyncJob, List<SyncExecutionRecord>> = database.connect().use { connection ->
        val job = connection.prepareStatement("SELECT * FROM sync_job WHERE id = ?").use { statement ->
            statement.setString(1, jobId)
            statement.executeQuery().use { result ->
                check(result.next()) { "找不到同步作业：$jobId" }
                result.toJob()
            }
        }
        val operations = connection.prepareStatement(
            "SELECT * FROM sync_execution WHERE job_id = ? ORDER BY operation_order",
        ).use { statement ->
            statement.setString(1, jobId)
            statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toExecutionRecord()) } }
        }
        job to operations
    }

    /** {@inheritDoc} */
    override fun listRecentJobs(limit: Int): List<SyncJob> {
        require(limit in 1..100) { "最近作业条数必须在 1 到 100 之间" }
        return database.connect().use { connection ->
            connection.prepareStatement("SELECT * FROM sync_job ORDER BY created_at DESC LIMIT ?").use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toJob()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun listJobsByBatchId(batchId: String): List<SyncJob> {
        require(batchId.isNotBlank()) { "同步批次 ID 不能为空" }
        return database.connect().use { connection ->
            connection.prepareStatement("SELECT * FROM sync_job WHERE batch_id = ? ORDER BY created_at").use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toJob()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun loadCurrentBaseline(subscriptionId: String): com.ttxp.aisync.domain.SyncBaseline? {
        require(subscriptionId.isNotBlank()) { "订阅 ID 不能为空" }
        return database.connect().use { connection -> loadBaseline(connection, subscriptionId) }
    }

    /** {@inheritDoc} */
    override fun completeHistoricalRollback(jobId: String) {
        database.connect().use { connection ->
            connection.autoCommit = false
            try {
                val operations = connection.prepareStatement(
                    "SELECT * FROM sync_execution WHERE job_id = ? ORDER BY operation_order",
                ).use { statement ->
                    statement.setString(1, jobId)
                    statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toExecutionRecord()) } }
                }
                require(operations.isNotEmpty() && operations.all(SyncExecutionRecord::rollbackMetadataCaptured)) {
                    "同步作业缺少执行前基线快照，禁止猜测回滚：$jobId"
                }
                operations.forEach { record ->
                    // 数据库提交点再次验证当前基线仍属于被撤销作业，防止文件预检后发生并发同步。
                    validateInstalledBaseline(connection, record)
                }
                operations.forEach { record -> restorePreviousBaseline(connection, record) }
                connection.prepareStatement(
                    "UPDATE sync_execution SET stage = ? WHERE job_id = ? AND stage <> ?",
                ).use { statement ->
                    statement.setString(1, SyncExecutionStage.REVERTED.name)
                    statement.setString(2, jobId)
                    statement.setString(3, SyncExecutionStage.SKIPPED.name)
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    "UPDATE sync_job SET status = ?, error_message = NULL, completed_at = ? WHERE id = ?",
                ).use { statement ->
                    statement.setString(1, SyncJobStatus.REVERTED.name)
                    statement.setString(2, Instant.now().toString())
                    statement.setString(3, jobId)
                    check(statement.executeUpdate() == 1) { "找不到同步作业：$jobId" }
                }
                connection.commit()
            } catch (error: Exception) {
                connection.rollback()
                throw error
            }
        }
    }

    /** {@inheritDoc} */
    override fun listAttentionJobs(limit: Int): List<SyncJob> {
        require(limit in 1..100) { "待关注作业条数必须在 1 到 100 之间" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                """
                SELECT * FROM sync_job
                WHERE status IN (?, ?, ?, ?, ?)
                ORDER BY created_at DESC
                LIMIT ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, SyncJobStatus.PREPARING.name)
                statement.setString(2, SyncJobStatus.APPLYING.name)
                statement.setString(3, SyncJobStatus.ROLLING_BACK.name)
                statement.setString(4, SyncJobStatus.RECOVERY_REQUIRED.name)
                statement.setString(5, SyncJobStatus.REVERTING.name)
                statement.setInt(6, limit)
                statement.executeQuery().use { result -> buildList { while (result.next()) add(result.toJob()) } }
            }
        }
    }

    /** {@inheritDoc} */
    override fun listInterruptedJobs(artifactType: ArtifactType): List<Pair<SyncJob, List<SyncExecutionRecord>>> {
        val terminalStatuses = listOf(
            SyncJobStatus.SUCCEEDED,
            SyncJobStatus.FAILED,
            SyncJobStatus.ROLLED_BACK,
            SyncJobStatus.REVERTED,
            // 历史撤销由 OperationHistoryRollbackService 依据 before 备份续作；三类“执行中断”
            // 恢复器不能把它误当成本次同步失败，否则会使用不同的基线提交假设。
            SyncJobStatus.REVERTING,
            SyncJobStatus.RECOVERY_REQUIRED,
        )
        return database.connect().use { connection ->
            connection.prepareStatement(
                """
                SELECT * FROM sync_job
                WHERE artifact_type = ? AND status NOT IN (?, ?, ?, ?, ?, ?)
                ORDER BY created_at
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, artifactType.name)
                terminalStatuses.forEachIndexed { index, status -> statement.setString(index + 2, status.name) }
                statement.executeQuery().use { result ->
                    buildList {
                        while (result.next()) {
                            val job = result.toJob()
                            val operations = connection.prepareStatement(
                                "SELECT * FROM sync_execution WHERE job_id = ? ORDER BY operation_order",
                            ).use { operationStatement ->
                                operationStatement.setString(1, job.id)
                                operationStatement.executeQuery().use { operationResult ->
                                    buildList { while (operationResult.next()) add(operationResult.toExecutionRecord()) }
                                }
                            }
                            add(job to operations)
                        }
                    }
                }
            }
        }
    }

    /** 将结果集当前行转换为作业摘要；调用前必须已调用 `next()`。 */
    private fun ResultSet.toJob(): SyncJob = SyncJob(
        id = getString("id"),
        // batch_id 在全新基线中非空；COALESCE 仅为手工数据库缺陷保留可读降级，不影响恢复判断。
        batchId = getString("batch_id") ?: getString("id"),
        projectId = getString("project_id"),
        projectName = getString("project_name"),
        planId = getString("plan_id"),
        status = SyncJobStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
        completedAt = getString("completed_at")?.let(Instant::parse),
        errorMessage = getString("error_message"),
        artifactType = ArtifactType.valueOf(getString("artifact_type")),
    )

    /** 将结果集当前行转换为可恢复操作；数据库路径按当前平台重新构造。 */
    private fun ResultSet.toExecutionRecord(): SyncExecutionRecord = SyncExecutionRecord(
        id = getString("id"),
        jobId = getString("job_id"),
        subscriptionId = getString("subscription_id"),
        artifactName = getString("artifact_name"),
        activeVersionId = getString("active_version_id"),
        operationType = com.ttxp.aisync.domain.SyncOperationType.valueOf(getString("operation_type")),
        targetPath = Path.of(getString("target_path")),
        expectedCentralHash = getString("expected_central_hash"),
        expectedTargetHash = getString("expected_target_hash"),
        stage = SyncExecutionStage.valueOf(getString("stage")),
        backupPath = getString("backup_path")?.let(Path::of),
        rollbackPath = getString("rollback_path")?.let(Path::of),
        stagingPath = getString("staging_path")?.let(Path::of),
        actualTargetHash = getString("actual_target_hash"),
        errorMessage = getString("error_message"),
        expectedContainerHash = getString("expected_container_hash"),
        actualContainerHash = getString("actual_container_hash"),
        ruleManagementMode = RuleTargetManagementMode.valueOf(getString("rule_management_mode")),
        desiredTargetHash = getString("desired_target_hash"),
        expectedPreviousContainerHash = getString("expected_previous_container_hash"),
        manifestPath = getString("manifest_path")?.let(Path::of),
        expectedManifestHash = getString("expected_manifest_hash"),
        desiredManifestHash = getString("desired_manifest_hash"),
        actualManifestHash = getString("actual_manifest_hash"),
        manifestRollbackPath = getString("manifest_rollback_path")?.let(Path::of),
        manifestStagingPath = getString("manifest_staging_path")?.let(Path::of),
        rollbackMetadataCaptured = getInt("rollback_metadata_captured") == 1,
        previousBaselineVersionId = getString("previous_baseline_version_id"),
        previousBaselineCentralHash = getString("previous_baseline_central_hash"),
        previousBaselineTargetHash = getString("previous_baseline_target_hash"),
        previousBaselineSyncedAt = getString("previous_baseline_synced_at")?.let(Instant::parse),
        installedContainerHash = getString("installed_container_hash"),
    )

    /** 在作业创建事务内读取执行前基线；四个业务字段必须作为同一个快照保存。 */
    private fun loadBaseline(connection: Connection, subscriptionId: String): com.ttxp.aisync.domain.SyncBaseline? =
        connection.prepareStatement("SELECT * FROM sync_baseline WHERE subscription_id = ?").use { statement ->
            statement.setString(1, subscriptionId)
            statement.executeQuery().use { result ->
                if (!result.next()) null else com.ttxp.aisync.domain.SyncBaseline(
                    subscriptionId = subscriptionId,
                    artifactVersionId = result.getString("artifact_version_id"),
                    centralHash = result.getString("central_hash"),
                    targetHash = result.getString("target_hash"),
                    syncedAt = Instant.parse(result.getString("synced_at")),
                )
            }
        }

    /** 恢复单条订阅基线；旧快照为空表示执行前没有基线，应删除本次同步建立的基线。 */
    private fun restorePreviousBaseline(connection: Connection, record: SyncExecutionRecord) {
        val versionId = record.previousBaselineVersionId
        if (versionId == null) {
            require(
                record.previousBaselineCentralHash == null && record.previousBaselineTargetHash == null &&
                    record.previousBaselineSyncedAt == null,
            ) { "执行前基线快照不完整：${record.artifactName}" }
            connection.prepareStatement("DELETE FROM sync_baseline WHERE subscription_id = ?").use { statement ->
                statement.setString(1, record.subscriptionId)
                statement.executeUpdate()
            }
            return
        }
        val centralHash = requireNotNull(record.previousBaselineCentralHash) { "执行前基线缺少中央 Hash" }
        val targetHash = requireNotNull(record.previousBaselineTargetHash) { "执行前基线缺少目标 Hash" }
        val syncedAt = requireNotNull(record.previousBaselineSyncedAt) { "执行前基线缺少同步时间" }
        connection.prepareStatement(
            """
            INSERT INTO sync_baseline(subscription_id, artifact_version_id, central_hash, target_hash, synced_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(subscription_id) DO UPDATE SET
                artifact_version_id = excluded.artifact_version_id,
                central_hash = excluded.central_hash,
                target_hash = excluded.target_hash,
                synced_at = excluded.synced_at
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, record.subscriptionId)
            statement.setString(2, versionId)
            statement.setString(3, centralHash)
            statement.setString(4, targetHash)
            statement.setString(5, syncedAt.toString())
            statement.executeUpdate()
        }
    }

    /**
     * 历史回滚只允许撤销当前基线仍指向该作业安装结果的订阅。即使文件 Hash 碰巧相同，只要后来
     * 又提交过其它 Revision，也必须拒绝把较新的基线退回更早记录。
     */
    private fun validateInstalledBaseline(connection: Connection, record: SyncExecutionRecord) {
        val current = requireNotNull(loadBaseline(connection, record.subscriptionId)) {
            "当前同步基线已移除，无法撤销历史作业：${record.artifactName}"
        }
        val installedTargetHash = requireNotNull(record.actualTargetHash ?: record.expectedTargetHash) {
            "成功日志缺少可验证的安装后目标 Hash：${record.artifactName}"
        }
        require(
            current.artifactVersionId == record.activeVersionId &&
                current.centralHash == record.expectedCentralHash &&
                current.targetHash == installedTargetHash,
        ) { "订阅在该记录后又发生过同步，拒绝回滚旧记录：${record.artifactName}" }
    }

    /** 不依赖具体计划类型的操作日志初始值。 */
    private data class ExecutionOperationSeed(
        val subscriptionId: String,
        val artifactName: String,
        val activeVersionId: String,
        val operationType: com.ttxp.aisync.domain.SyncOperationType,
        val targetPath: Path,
        val expectedCentralHash: String,
        val expectedTargetHash: String?,
        val expectedContainerHash: String?,
        val ruleManagementMode: RuleTargetManagementMode = RuleTargetManagementMode.INDEPENDENT_FILE,
        val desiredTargetHash: String? = null,
        val expectedPreviousContainerHash: String? = null,
        val manifestPath: Path? = null,
        val expectedManifestHash: String? = null,
        val desiredManifestHash: String? = null,
    )
}
