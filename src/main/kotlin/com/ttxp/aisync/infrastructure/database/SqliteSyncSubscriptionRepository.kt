package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactSubscription
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

/**
 * 基于 SQLite JDBC 的订阅和同步基线仓储。
 *
 * 所有公开方法每次获取独立连接，因此可从 Compose 后台协程串行或并发调用。SQLite 的唯一约束保证
 * 同一项目、制品、工具和目标路径最多一个绑定；Codex Skill 可用两条绑定分别保存双目录基线，
 * 外键级联保证移除项目或订阅后不会留下孤立基线。
 */
class SqliteSyncSubscriptionRepository(
    private val database: SqliteDatabase,
) : SyncSubscriptionRepository {
    /** {@inheritDoc} */
    override fun upsertSubscription(command: UpsertSubscriptionCommand): ArtifactSubscription =
        database.connect().use { connection ->
            val now = Instant.now()
            val existing = findSubscription(connection, command)
            if (existing == null) {
                connection.prepareStatement(
                    """
                    INSERT INTO subscription(
                        id, project_id, artifact_id, target_tool, target_relative_path,
                        enabled, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, 1, ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, UUID.randomUUID().toString())
                    statement.setString(2, command.projectId)
                    statement.setString(3, command.artifactId)
                    statement.setString(4, command.targetTool.name)
                    statement.setString(5, command.targetRelativePath)
                    statement.setString(6, now.toString())
                    statement.setString(7, now.toString())
                    statement.executeUpdate()
                }
            } else {
                // 路径策略未来可能升级；幂等订阅时同步刷新目标路径，并保留首次 createdAt。
                connection.prepareStatement(
                    """
                    UPDATE subscription
                    SET target_relative_path = ?, enabled = 1, updated_at = ?
                    WHERE id = ?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, command.targetRelativePath)
                    statement.setString(2, now.toString())
                    statement.setString(3, existing.id)
                    statement.executeUpdate()
                }
            }
            findSubscription(connection, command) ?: error("订阅保存后无法读取")
        }

    /** {@inheritDoc} */
    override fun reconcileSubscriptionTargets(
        command: ReconcileSubscriptionTargetsCommand,
    ): List<ArtifactSubscription> {
        val desiredPaths = command.targetRelativePaths.distinct()
        require(desiredPaths.isNotEmpty()) { "订阅目标路径不能为空" }
        require(desiredPaths.all(String::isNotBlank)) { "订阅目标路径不能包含空值" }

        return database.connect().use { connection ->
            connection.autoCommit = false
            try {
                val existing = loadSubscriptions(connection, command.projectId, command.artifactId, command.targetTool)
                val desiredSet = desiredPaths.toSet()
                existing.filter { subscription -> subscription.targetRelativePath !in desiredSet }
                    .forEach { subscription ->
                        connection.prepareStatement("DELETE FROM subscription WHERE id = ?").use { statement ->
                            statement.setString(1, subscription.id)
                            statement.executeUpdate()
                        }
                    }

                val now = Instant.now()
                desiredPaths.forEach { relativePath ->
                    val current = existing.firstOrNull { it.targetRelativePath == relativePath }
                    if (current == null) {
                        insertSubscription(connection, command, relativePath, now)
                    } else if (!current.enabled) {
                        connection.prepareStatement(
                            "UPDATE subscription SET enabled = 1, updated_at = ? WHERE id = ?",
                        ).use { statement ->
                            statement.setString(1, now.toString())
                            statement.setString(2, current.id)
                            statement.executeUpdate()
                        }
                    }
                }
                val reconciled = loadSubscriptions(connection, command.projectId, command.artifactId, command.targetTool)
                    .associateBy(ArtifactSubscription::targetRelativePath)
                val result = desiredPaths.map { path -> reconciled[path] ?: error("订阅目标协调后无法读取：$path") }
                connection.commit()
                result
            } catch (error: Exception) {
                connection.rollback()
                throw error
            } finally {
                connection.autoCommit = true
            }
        }
    }

    /** {@inheritDoc} */
    override fun removeSubscription(projectId: String, artifactId: String, targetTool: ToolType) {
        database.connect().use { connection ->
            connection.prepareStatement(
                "DELETE FROM subscription WHERE project_id = ? AND artifact_id = ? AND target_tool = ?",
            ).use { statement ->
                statement.setString(1, projectId)
                statement.setString(2, artifactId)
                statement.setString(3, targetTool.name)
                statement.executeUpdate()
            }
        }
    }

    /** {@inheritDoc} */
    override fun removeSubscriptionById(subscriptionId: String): Boolean = database.connect().use { connection ->
        connection.prepareStatement("DELETE FROM subscription WHERE id = ?").use { statement ->
            statement.setString(1, subscriptionId)
            statement.executeUpdate() == 1
        }
    }

    /** {@inheritDoc} */
    override fun listSubscriptionViews(): List<SubscriptionView> = database.connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """
                SELECT s.*, p.name AS project_name, a.name AS artifact_name,
                       v.catalog_revision, v.content_hash
                FROM subscription s
                JOIN project p ON p.id = s.project_id
                JOIN artifact a ON a.id = s.artifact_id
                JOIN artifact_version v ON v.id = a.active_version_id
                WHERE s.enabled = 1
                ORDER BY p.name COLLATE NOCASE, a.name COLLATE NOCASE, s.target_tool
                """.trimIndent(),
            ).use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            SubscriptionView(
                                subscription = resultSet.toSubscription(),
                                projectName = resultSet.getString("project_name"),
                                artifactName = resultSet.getString("artifact_name"),
                                activeCatalogRevision = resultSet.getLong("catalog_revision"),
                                activeContentHash = resultSet.getString("content_hash"),
                            ),
                        )
                    }
                }
            }
        }
    }

    /** {@inheritDoc} */
    override fun loadPlanningContexts(projectId: String?): List<SubscriptionPlanningContext> =
        database.connect().use { connection ->
            val filter = if (projectId == null) "" else " AND s.project_id = ?"
            connection.prepareStatement(
                """
                SELECT s.*, p.name AS project_name, p.root_path,
                       a.name AS artifact_name, a.namespace, a.type AS artifact_type,
                       v.id AS active_version_id, v.content_hash AS central_hash,
                       CASE
                           WHEN a.type = 'SKILL' THEN a.working_path
                           ELSE v.storage_path
                       END AS storage_path,
                       b.subscription_id AS baseline_subscription_id,
                       b.artifact_version_id AS baseline_version_id,
                       b.central_hash AS baseline_central_hash,
                       b.target_hash AS baseline_target_hash,
                       b.synced_at AS baseline_synced_at
                FROM subscription s
                JOIN project p ON p.id = s.project_id
                JOIN artifact a ON a.id = s.artifact_id
                JOIN artifact_version v ON v.id = a.active_version_id
                LEFT JOIN sync_baseline b ON b.subscription_id = s.id
                WHERE s.enabled = 1$filter
                ORDER BY p.name COLLATE NOCASE, a.name COLLATE NOCASE, s.target_tool
                """.trimIndent(),
            ).use { statement ->
                if (projectId != null) statement.setString(1, projectId)
                statement.executeQuery().use { resultSet ->
                    buildList {
                        while (resultSet.next()) add(resultSet.toPlanningContext())
                    }
                }
            }
        }

    /** {@inheritDoc} */
    override fun saveBaseline(baseline: SyncBaseline) {
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO sync_baseline(
                    subscription_id, artifact_version_id, central_hash, target_hash, synced_at
                ) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(subscription_id) DO UPDATE SET
                    artifact_version_id = excluded.artifact_version_id,
                    central_hash = excluded.central_hash,
                    target_hash = excluded.target_hash,
                    synced_at = excluded.synced_at
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, baseline.subscriptionId)
                statement.setString(2, baseline.artifactVersionId)
                statement.setString(3, baseline.centralHash)
                statement.setString(4, baseline.targetHash)
                statement.setString(5, baseline.syncedAt.toString())
                statement.executeUpdate()
            }
        }
    }

    /** {@inheritDoc} */
    override fun saveBaselines(baselines: List<SyncBaseline>) {
        if (baselines.isEmpty()) return
        database.connect().use { connection ->
            connection.autoCommit = false
            try {
                connection.prepareStatement(
                    """
                    INSERT INTO sync_baseline(
                        subscription_id, artifact_version_id, central_hash, target_hash, synced_at
                    ) VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(subscription_id) DO UPDATE SET
                        artifact_version_id = excluded.artifact_version_id,
                        central_hash = excluded.central_hash,
                        target_hash = excluded.target_hash,
                        synced_at = excluded.synced_at
                    """.trimIndent(),
                ).use { statement ->
                    baselines.forEach { baseline ->
                        statement.setString(1, baseline.subscriptionId)
                        statement.setString(2, baseline.artifactVersionId)
                        statement.setString(3, baseline.centralHash)
                        statement.setString(4, baseline.targetHash)
                        statement.setString(5, baseline.syncedAt.toString())
                        statement.addBatch()
                    }
                    statement.executeBatch()
                }
                connection.commit()
            } catch (error: Exception) {
                // 项目级执行不能留下“部分操作使用新基线、部分仍是旧基线”的数据库中间态。
                connection.rollback()
                throw error
            }
        }
    }

    /** 查询唯一订阅；不存在时返回 `null`，不会创建记录。 */
    private fun findSubscription(
        connection: Connection,
        command: UpsertSubscriptionCommand,
    ): ArtifactSubscription? = connection.prepareStatement(
        """
        SELECT * FROM subscription
        WHERE project_id = ? AND artifact_id = ? AND target_tool = ? AND target_relative_path = ?
        """.trimIndent(),
    ).use { statement ->
        statement.setString(1, command.projectId)
        statement.setString(2, command.artifactId)
        statement.setString(3, command.targetTool.name)
        statement.setString(4, command.targetRelativePath)
        statement.executeQuery().use { resultSet ->
            if (resultSet.next()) resultSet.toSubscription() else null
        }
    }

    /** 在调用方事务中插入一条独立目标绑定；时间由整批协调统一提供。 */
    private fun insertSubscription(
        connection: Connection,
        command: ReconcileSubscriptionTargetsCommand,
        relativePath: String,
        now: Instant,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO subscription(
                id, project_id, artifact_id, target_tool, target_relative_path,
                enabled, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, 1, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, UUID.randomUUID().toString())
            statement.setString(2, command.projectId)
            statement.setString(3, command.artifactId)
            statement.setString(4, command.targetTool.name)
            statement.setString(5, relativePath)
            statement.setString(6, now.toString())
            statement.setString(7, now.toString())
            statement.executeUpdate()
        }
    }

    /** 读取一个逻辑订阅下的全部物理路径绑定；事务边界由调用方管理。 */
    private fun loadSubscriptions(
        connection: Connection,
        projectId: String,
        artifactId: String,
        targetTool: ToolType,
    ): List<ArtifactSubscription> = connection.prepareStatement(
        """
        SELECT * FROM subscription
        WHERE project_id = ? AND artifact_id = ? AND target_tool = ?
        ORDER BY target_relative_path
        """.trimIndent(),
    ).use { statement ->
        statement.setString(1, projectId)
        statement.setString(2, artifactId)
        statement.setString(3, targetTool.name)
        statement.executeQuery().use { resultSet ->
            buildList { while (resultSet.next()) add(resultSet.toSubscription()) }
        }
    }

    /** 将当前行转换为订阅领域对象；调用前结果集必须位于有效行。 */
    private fun ResultSet.toSubscription(): ArtifactSubscription = ArtifactSubscription(
        id = getString("id"),
        projectId = getString("project_id"),
        artifactId = getString("artifact_id"),
        targetTool = ToolType.valueOf(getString("target_tool")),
        targetRelativePath = getString("target_relative_path"),
        enabled = getInt("enabled") == 1,
        createdAt = Instant.parse(getString("created_at")),
        updatedAt = Instant.parse(getString("updated_at")),
    )

    /**
     * 将联表查询当前行转换为计划上下文。
     *
     * 基线左连接列为空表示从未成功同步；此时返回 `baseline = null`，交由决策引擎按未受管内容处理。
     */
    private fun ResultSet.toPlanningContext(): SubscriptionPlanningContext {
        val baseline = if (getString("baseline_subscription_id") == null) {
            null
        } else {
            SyncBaseline(
                subscriptionId = getString("baseline_subscription_id"),
                artifactVersionId = getString("baseline_version_id"),
                centralHash = getString("baseline_central_hash"),
                targetHash = getString("baseline_target_hash"),
                syncedAt = Instant.parse(getString("baseline_synced_at")),
            )
        }
        return SubscriptionPlanningContext(
            subscription = toSubscription(),
            projectName = getString("project_name"),
            projectRoot = Path.of(getString("root_path")),
            artifactName = getString("artifact_name"),
            artifactNamespace = ArtifactNamespace.valueOf(getString("namespace")),
            artifactType = com.ttxp.aisync.domain.ArtifactType.valueOf(getString("artifact_type")),
            activeVersionId = getString("active_version_id"),
            centralHash = getString("central_hash"),
            centralStoragePath = Path.of(getString("storage_path")),
            baseline = baseline,
        )
    }
}
