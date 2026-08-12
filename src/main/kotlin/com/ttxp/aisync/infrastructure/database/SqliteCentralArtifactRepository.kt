package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactImportResult
import com.ttxp.aisync.domain.ArtifactOccurrence
import com.ttxp.aisync.domain.ArtifactDeactivationResult
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactRemovalImpact
import com.ttxp.aisync.domain.ArtifactRemovalResult
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.RevisionStatus
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

/**
 * 基于 SQLite 的中央制品仓储，负责 Revision 状态、激活指针和删除审计的一致性。
 *
 * 每个写操作使用独立连接和显式事务；类只处理数据库，不移动中央快照，也不访问微服务目录。
 */
class SqliteCentralArtifactRepository(
    private val database: SqliteDatabase,
) : CentralArtifactRepository {
    /**
     * 联表 `discovered_artifact_cache`（各项目扫描缓存的制品）和 `project`（项目名），
     * 只筛选 `type = 'SKILL'` 的行，得到“制品库”页面按名称聚合展示所需的全部原始副本信息。
     */
    override fun listSkillOccurrences(): List<SkillOccurrence> = database.connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """
                SELECT c.id, c.project_id, p.name AS project_name, p.root_path AS project_root,
                       c.name, c.tool, c.path, c.checksum
                FROM discovered_artifact_cache c
                JOIN project p ON p.id = c.project_id
                WHERE c.type = 'SKILL'
                ORDER BY c.name COLLATE NOCASE, p.name COLLATE NOCASE, c.tool
                """.trimIndent(),
            ).use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            SkillOccurrence(
                                projectId = resultSet.getString("project_id"),
                                projectName = resultSet.getString("project_name"),
                                name = resultSet.getString("name"),
                                tool = ToolType.valueOf(resultSet.getString("tool")),
                                path = Path.of(resultSet.getString("path")),
                                checksum = resultSet.getString("checksum"),
                                metadata = loadArtifactMetadata(connection, resultSet.getLong("id")),
                                projectRoot = Path.of(resultSet.getString("project_root")).toAbsolutePath().normalize(),
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * 读取扫描缓存单条制品的安全元数据。
     *
     * Skill 外部依赖清单通过这里进入中央导入服务；查询不读取来源文件，真正的路径和 Hash 校验仍在
     * `CentralArtifactService.importLocalSkill` 执行，避免把 SQLite 缓存当作实时现场。
     */
    private fun loadArtifactMetadata(connection: Connection, artifactCacheId: Long): Map<String, String> =
        connection.prepareStatement(
            """
            SELECT metadata_key, metadata_value
            FROM artifact_metadata_cache
            WHERE artifact_cache_id = ?
            ORDER BY metadata_key
            """.trimIndent(),
        ).use { statement ->
            statement.setLong(1, artifactCacheId)
            statement.executeQuery().use { result ->
                buildMap {
                    while (result.next()) put(result.getString("metadata_key"), result.getString("metadata_value"))
                }
            }
        }

    /** 按制品类型联表读取扫描缓存；调用方可继续把整份 MCP 文件拆分为独立 Server。 */
    override fun listArtifactOccurrences(type: ArtifactType): List<ArtifactOccurrence> =
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                SELECT c.project_id, p.name AS project_name, c.name, c.type, c.tool, c.path, c.checksum
                FROM discovered_artifact_cache c
                JOIN project p ON p.id = c.project_id
                WHERE c.type = ?
                ORDER BY c.name COLLATE NOCASE, p.name COLLATE NOCASE, c.tool
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, type.name)
                statement.executeQuery().use { resultSet ->
                    buildList {
                        while (resultSet.next()) {
                            add(
                                ArtifactOccurrence(
                                    projectId = resultSet.getString("project_id"),
                                    projectName = resultSet.getString("project_name"),
                                    name = resultSet.getString("name"),
                                    type = ArtifactType.valueOf(resultSet.getString("type")),
                                    tool = ToolType.valueOf(resultSet.getString("tool")),
                                    path = Path.of(resultSet.getString("path")),
                                    checksum = resultSet.getString("checksum"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /**
     * 用 `LEFT JOIN`（而不是 `INNER JOIN`）关联 `artifact_version`，是因为制品的
     * `active_version_id` 可能为 `NULL`（已被 [deactivateArtifact] 取消 ACTIVE），
     * 这种情况下仍需要把该制品本身列出来，只是 Revision 相关列全部为空。
     */
    override fun listArtifacts(namespace: ArtifactNamespace): List<CentralArtifact> =
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                SELECT a.*, v.catalog_revision AS active_catalog_revision,
                       v.content_hash AS active_content_hash
                FROM artifact a
                LEFT JOIN artifact_version v ON v.id = a.active_version_id
                WHERE a.namespace = ?
                ORDER BY a.type, a.name COLLATE NOCASE
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, namespace.name)
                statement.executeQuery().use { resultSet ->
                    buildList {
                        while (resultSet.next()) add(resultSet.toArtifact())
                    }
                }
            }
        }

    /** 返回指定制品全部 Revision 历史，按 catalogRevision 降序（最新版本在前）。 */
    override fun listRevisions(artifactId: String): List<ArtifactRevision> =
        database.connect().use { connection -> loadRevisions(connection, artifactId) }

    /**
     * 读取新版 Rule 管理元数据，并实时按启用订阅统计不同项目数。
     *
     * `COUNT(DISTINCT ...)` 避免同一项目同时授权多个目标工具时把部署项目数量重复累计。
     */
    override fun listRuleMetadata(): List<RuleMetadataRecord> = database.connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """
                SELECT m.artifact_id, m.title, m.rule_kind, m.updated_at,
                       COUNT(DISTINCT CASE WHEN s.enabled = 1 THEN s.project_id END) AS deployment_count
                FROM rule_artifact_metadata m
                LEFT JOIN subscription s ON s.artifact_id = m.artifact_id
                GROUP BY m.artifact_id, m.title, m.rule_kind, m.updated_at
                ORDER BY m.title COLLATE NOCASE
                """.trimIndent(),
            ).use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            RuleMetadataRecord(
                                artifactId = resultSet.getString("artifact_id"),
                                title = resultSet.getString("title"),
                                kind = com.ttxp.aisync.domain.ManagedRuleKind.valueOf(resultSet.getString("rule_kind")),
                                updatedAt = Instant.parse(resultSet.getString("updated_at")),
                                deploymentCount = resultSet.getInt("deployment_count"),
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * 导入并激活一次 Skill 内容，实现“同 Hash 不重复增版、不同 Hash 创建新 Revision、
     * 历史 Hash 可重新激活”的核心规则，README 中描述的中央 Revision 管理策略正是由本方法实现。
     *
     * 处理步骤：
     * 1. 按命名空间 + 类型 + 归一化名称找到已有制品，找不到则新建一个（[createArtifact]）；
     * 2. 按内容 Hash 查找该制品下是否已存在对应 Revision；
     * 3. 如果这个 Revision 恰好就是当前 ACTIVE 版本，说明内容和上次导入完全相同，
     *    直接返回 [ArtifactImportChange.NO_CHANGE]；Skill 仍会更新工作路径/最后刷新时间，但不产生
     *    新 Revision 或激活历史，保持版本幂等；
     * 4. 否则先把当前 ACTIVE Revision 标记为 [RevisionStatus.SUPERSEDED]（如果存在），
     *    再视情况重新激活历史 Revision 或创建全新 Revision，最后更新制品的 `active_version_id`
     *    指针并写入一条激活历史，用于审计“这次激活是因为新导入还是重新激活旧版本”。
     *
     * 整个过程包裹在一个事务中，避免出现“旧版本已被标记为 SUPERSEDED，但新版本激活失败”
     * 导致制品短暂没有任何 ACTIVE 版本的中间状态。
     */
    override fun importAndActivate(command: CentralArtifactImportCommand): ArtifactImportResult =
        database.connect().use { connection ->
            connection.inTransaction {
                require(command.type != ArtifactType.SKILL || (command.workingPath != null && command.lastRefreshedAt != null)) {
                    "Skill 导入必须同时提供 workingPath 和 lastRefreshedAt"
                }
                require(command.type == ArtifactType.SKILL || command.workingPath == null) {
                    "MCP/Rule 不允许登记 Skill workingPath"
                }
                val now = Instant.now()
                val artifact = command.artifactId?.let { artifactId ->
                    val existing = findArtifactById(connection, artifactId)
                        ?: error("找不到待编辑的中央制品：$artifactId")
                    require(existing.namespace == command.namespace && existing.type == command.type) {
                        "待编辑中央制品的命名空间或类型不一致"
                    }
                    updateArtifactIdentity(connection, existing.id, command.name, command.normalizedName, now)
                    findArtifactById(connection, existing.id) ?: error("更新后无法读取中央制品：${existing.id}")
                } ?: (
                    findArtifact(
                        connection = connection,
                        namespace = command.namespace,
                        type = command.type,
                        normalizedName = command.normalizedName,
                    ) ?: createArtifact(connection, command, now)
                )

                // Rule 展示元数据与激活指针必须在同一事务内收敛；即使重复保存命中 NO_CHANGE，
                // 也重写标题和维护形态，修复测试期外部数据库编辑造成的不一致。
                command.ruleMetadata?.let { metadata ->
                    require(command.type == ArtifactType.RULE) { "只有 Rule 导入允许携带 Rule 管理元数据" }
                    upsertRuleMetadata(connection, artifact.id, metadata, now)
                }

                // Skill 的平铺目录是可变工作副本，必须与本次已校验内容在同一事务中登记。
                // MCP、Rule 不传 workingPath，因此不会被本次 Skill 布局升级误改存储语义。
                command.workingPath?.let { workingPath ->
                    updateArtifactWorkingState(
                        connection = connection,
                        artifactId = artifact.id,
                        workingPath = workingPath,
                        lastRefreshedAt = command.lastRefreshedAt ?: now,
                    )
                }

                val existingRevision = findRevisionByHash(connection, artifact.id, command.contentHash)
                if (existingRevision != null && artifact.activeVersionId == existingRevision.id) {
                    // 本次导入内容与当前生效版本完全一致（相同 Hash 且已是 ACTIVE），
                    // 属于内容未变化的重复导入，直接短路返回；前面的 Skill 刷新元数据允许更新，
                    // 但绝不产生新的 Revision 或激活历史记录。
                    return@inTransaction ArtifactImportResult(
                        artifact = findArtifactById(connection, artifact.id) ?: artifact,
                        revision = existingRevision,
                        change = ArtifactImportChange.NO_CHANGE,
                    )
                }

                supersedeActiveRevision(connection, artifact.id)
                val revision = if (existingRevision != null) {
                    activateExistingRevision(connection, existingRevision.id)
                    existingRevision.copy(status = RevisionStatus.ACTIVE)
                } else {
                    createRevision(connection, artifact.id, command, now)
                }
                activateArtifact(connection, artifact.id, revision.id, now)
                insertActivationHistory(
                    connection = connection,
                    artifactId = artifact.id,
                    versionId = revision.id,
                    reason = command.activationReason ?: if (existingRevision == null) {
                        "IMPORT_FROM_PROJECT"
                    } else {
                        "REACTIVATE_EXISTING_HASH"
                    },
                    activatedAt = now,
                )

                ArtifactImportResult(
                    artifact = findArtifactById(connection, artifact.id)
                        ?: error("激活后无法读取中央制品：${artifact.id}"),
                    revision = revision,
                    change = if (existingRevision == null) {
                        ArtifactImportChange.CREATED_REVISION
                    } else {
                        ArtifactImportChange.REACTIVATED_REVISION
                    },
                )
            }
        }

    /** {@inheritDoc} */
    override fun getRemovalImpact(artifactId: String): ArtifactRemovalImpact =
        database.connect().use { connection -> loadRemovalImpact(connection, artifactId) }

    /** {@inheritDoc} */
    override fun deactivateArtifact(artifactId: String): ArtifactDeactivationResult =
        database.connect().use { connection ->
            connection.inTransaction {
                val impact = loadRemovalImpact(connection, artifactId)
                check(impact.artifact.namespace == ArtifactNamespace.LOCAL) {
                    "当前只允许停用 local 中央制品：${impact.artifact.name}"
                }
                val activeRevision = impact.artifact.activeVersionId?.let { versionId ->
                    findRevisionById(connection, versionId)
                }
                if (activeRevision == null) {
                    return@inTransaction ArtifactDeactivationResult(
                        artifact = impact.artifact,
                        deactivatedRevision = null,
                        disabledSubscriptionCount = 0,
                    )
                }

                // INACTIVE 表示用户主动取消生效，区别于被新版本替代的 SUPERSEDED。
                connection.prepareStatement(
                    "UPDATE artifact_version SET status = ? WHERE id = ? AND status = ?",
                ).use { statement ->
                    statement.setString(1, RevisionStatus.INACTIVE.name)
                    statement.setString(2, activeRevision.id)
                    statement.setString(3, RevisionStatus.ACTIVE.name)
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    "UPDATE artifact SET active_version_id = NULL, updated_at = ? WHERE id = ?",
                ).use { statement ->
                    statement.setString(1, Instant.now().toString())
                    statement.setString(2, artifactId)
                    statement.executeUpdate()
                }
                val disabledSubscriptions = connection.prepareStatement(
                    "UPDATE subscription SET enabled = 0, updated_at = ? WHERE artifact_id = ? AND enabled = 1",
                ).use { statement ->
                    statement.setString(1, Instant.now().toString())
                    statement.setString(2, artifactId)
                    statement.executeUpdate()
                }

                ArtifactDeactivationResult(
                    artifact = findArtifactById(connection, artifactId)
                        ?: error("停用后无法读取中央制品：$artifactId"),
                    deactivatedRevision = activeRevision.copy(status = RevisionStatus.INACTIVE),
                    disabledSubscriptionCount = disabledSubscriptions,
                )
            }
        }

    /** {@inheritDoc} */
    override fun deleteArtifact(artifactId: String, trashPath: Path?): ArtifactRemovalResult =
        database.connect().use { connection ->
            connection.inTransaction {
                val impact = loadRemovalImpact(connection, artifactId)
                check(impact.artifact.namespace == ArtifactNamespace.LOCAL) {
                    "当前只允许移除 local 中央制品：${impact.artifact.name}"
                }
                val removedAt = Instant.now()
                connection.prepareStatement(
                    """
                    INSERT INTO artifact_removal_history(
                        id, artifact_id, namespace, type, name, storage_key, trash_path,
                        revision_count, subscription_count, removed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, UUID.randomUUID().toString())
                    statement.setString(2, impact.artifact.id)
                    statement.setString(3, impact.artifact.namespace.name)
                    statement.setString(4, impact.artifact.type.name)
                    statement.setString(5, impact.artifact.name)
                    statement.setString(6, impact.artifact.storageKey)
                    statement.setString(7, trashPath?.toString())
                    statement.setInt(8, impact.revisionCount)
                    statement.setInt(9, impact.subscriptionCount)
                    statement.setString(10, removedAt.toString())
                    statement.executeUpdate()
                }

                // 外键级联会删除 Revision、激活历史、订阅和同步基线；回收区文件由应用服务保留。
                connection.prepareStatement("DELETE FROM artifact WHERE id = ?").use { statement ->
                    statement.setString(1, artifactId)
                    check(statement.executeUpdate() == 1) { "中央制品删除失败：$artifactId" }
                }
                ArtifactRemovalResult(
                    artifactId = impact.artifact.id,
                    artifactName = impact.artifact.name,
                    revisionCount = impact.revisionCount,
                    subscriptionCount = impact.subscriptionCount,
                    trashPath = trashPath,
                    removedAt = removedAt,
                )
            }
        }

    /** 按命名空间 + 类型 + 归一化名称查找已有制品，这三者共同构成“同一个制品”的业务唯一键。 */
    private fun findArtifact(
        connection: Connection,
        namespace: ArtifactNamespace,
        type: ArtifactType,
        normalizedName: String,
    ): CentralArtifact? = connection.prepareStatement(
        """
        SELECT a.*, v.catalog_revision AS active_catalog_revision,
               v.content_hash AS active_content_hash
        FROM artifact a
        LEFT JOIN artifact_version v ON v.id = a.active_version_id
        WHERE a.namespace = ? AND a.type = ? AND a.normalized_name = ?
        """.trimIndent(),
    ).use { statement ->
        statement.setString(1, namespace.name)
        statement.setString(2, type.name)
        statement.setString(3, normalizedName)
        statement.executeQuery().use { resultSet -> if (resultSet.next()) resultSet.toArtifact() else null }
    }

    /** 按主键读取制品及其当前 ACTIVE Revision 摘要信息（通过 `LEFT JOIN` 兼容无 ACTIVE 版本的情况）。 */
    private fun findArtifactById(connection: Connection, artifactId: String): CentralArtifact? =
        connection.prepareStatement(
            """
            SELECT a.*, v.catalog_revision AS active_catalog_revision,
                   v.content_hash AS active_content_hash
            FROM artifact a
            LEFT JOIN artifact_version v ON v.id = a.active_version_id
            WHERE a.id = ?
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.executeQuery().use { resultSet -> if (resultSet.next()) resultSet.toArtifact() else null }
        }

    /** 首次导入某个 Skill 时创建全新的制品元数据行（此时还没有任何 Revision，也没有 ACTIVE 指针）。 */
    private fun createArtifact(
        connection: Connection,
        command: CentralArtifactImportCommand,
        now: Instant,
    ): CentralArtifact {
        val id = UUID.randomUUID().toString()
        connection.prepareStatement(
            """
            INSERT INTO artifact(
                id, namespace, type, name, normalized_name, storage_key,
                working_path, last_refreshed_at, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, id)
            statement.setString(2, command.namespace.name)
            statement.setString(3, command.type.name)
            statement.setString(4, command.name)
            statement.setString(5, command.normalizedName)
            statement.setString(6, command.storageKey)
            statement.setString(7, command.workingPath?.toString())
            statement.setString(8, command.lastRefreshedAt?.toString())
            statement.setString(9, now.toString())
            statement.setString(10, now.toString())
            statement.executeUpdate()
        }
        return findArtifactById(connection, id) ?: error("创建后无法读取中央制品：$id")
    }

    /**
     * 编辑 Rule 展示标题时同步更新通用 artifact 名称和归一化名称，但保持 ID、storageKey、订阅不变。
     * 唯一索引会拒绝与其它制品重名，异常触发当前导入事务整体回滚。
     */
    private fun updateArtifactIdentity(
        connection: Connection,
        artifactId: String,
        name: String,
        normalizedName: String,
        now: Instant,
    ) {
        connection.prepareStatement(
            "UPDATE artifact SET name = ?, normalized_name = ?, updated_at = ? WHERE id = ?",
        ).use { statement ->
            statement.setString(1, name)
            statement.setString(2, normalizedName)
            statement.setString(3, now.toString())
            statement.setString(4, artifactId)
            check(statement.executeUpdate() == 1) { "更新中央制品标题失败：$artifactId" }
        }
    }

    /**
     * 保存 Skill 当前平铺工作目录及最后一次可信刷新时间。
     *
     * 路径已经由应用服务完成边界、链接和实时 Hash 校验；仓储只在当前导入事务中持久化，
     * 避免 ACTIVE Revision 已切换但规划器仍读取旧工作目录。该方法不会改写 MCP/Rule。
     */
    private fun updateArtifactWorkingState(
        connection: Connection,
        artifactId: String,
        workingPath: Path,
        lastRefreshedAt: Instant,
    ) {
        connection.prepareStatement(
            "UPDATE artifact SET working_path = ?, last_refreshed_at = ?, updated_at = ? WHERE id = ?",
        ).use { statement ->
            statement.setString(1, workingPath.toAbsolutePath().normalize().toString())
            statement.setString(2, lastRefreshedAt.toString())
            statement.setString(3, lastRefreshedAt.toString())
            statement.setString(4, artifactId)
            check(statement.executeUpdate() == 1) { "更新中央 Skill 工作目录失败：$artifactId" }
        }
    }

    /** 在指定制品下按内容 Hash 查找是否已经存在对应 Revision（无论其当前状态是否为 ACTIVE）。 */
    private fun findRevisionByHash(
        connection: Connection,
        artifactId: String,
        contentHash: String,
    ): ArtifactRevision? = connection.prepareStatement(
        "SELECT * FROM artifact_version WHERE artifact_id = ? AND content_hash = ?",
    ).use { statement ->
        statement.setString(1, artifactId)
        statement.setString(2, contentHash)
        statement.executeQuery().use { resultSet -> if (resultSet.next()) resultSet.toRevision() else null }
    }

    /** 按主键读取 Revision；ACTIVE 指针损坏或版本不存在时返回 `null`。 */
    private fun findRevisionById(connection: Connection, versionId: String): ArtifactRevision? =
        connection.prepareStatement("SELECT * FROM artifact_version WHERE id = ?").use { statement ->
            statement.setString(1, versionId)
            statement.executeQuery().use { resultSet -> if (resultSet.next()) resultSet.toRevision() else null }
        }

    /**
     * 在同一数据库连接内读取制品、Revision 数量和订阅数量，供停用/删除事务复用。
     * 制品不存在时立即失败，防止文件层错误暂存错误目标。
     */
    private fun loadRemovalImpact(connection: Connection, artifactId: String): ArtifactRemovalImpact {
        val artifact = findArtifactById(connection, artifactId) ?: error("找不到中央制品：$artifactId")
        val revisionCount = connection.prepareStatement(
            "SELECT COUNT(*) FROM artifact_version WHERE artifact_id = ?",
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.executeQuery().use { resultSet ->
                resultSet.next()
                resultSet.getInt(1)
            }
        }
        val subscriptionCount = connection.prepareStatement(
            "SELECT COUNT(*) FROM subscription WHERE artifact_id = ?",
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.executeQuery().use { resultSet ->
                resultSet.next()
                resultSet.getInt(1)
            }
        }
        return ArtifactRemovalImpact(artifact, revisionCount, subscriptionCount)
    }

    /**
     * 为制品创建一个全新的 Revision，并直接以 ACTIVE 状态写入。
     *
     * `catalog_revision` 是面向用户展示的内部版本号（`r1`、`r2`……），通过查询当前最大值加一
     * 计算得出；用 `COALESCE(MAX(...), 0) + 1` 而不是自增列，是因为版本号只在“制品”这个维度下
     * 连续递增（不同制品各自从 1 开始），普通的表级自增列做不到这一点。
     */
    private fun createRevision(
        connection: Connection,
        artifactId: String,
        command: CentralArtifactImportCommand,
        now: Instant,
    ): ArtifactRevision {
        val nextRevision = connection.prepareStatement(
            "SELECT COALESCE(MAX(catalog_revision), 0) + 1 FROM artifact_version WHERE artifact_id = ?",
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.executeQuery().use { resultSet ->
                resultSet.next()
                resultSet.getLong(1)
            }
        }
        val id = UUID.randomUUID().toString()
        connection.prepareStatement(
            """
            INSERT INTO artifact_version(
                id, artifact_id, catalog_revision, content_hash, source_project_id,
                source_path, storage_path, status, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, id)
            statement.setString(2, artifactId)
            statement.setLong(3, nextRevision)
            statement.setString(4, command.contentHash)
            statement.setString(5, command.sourceProjectId)
            statement.setString(6, command.sourcePath?.toString())
            statement.setString(7, command.storagePath.toString())
            statement.setString(8, RevisionStatus.ACTIVE.name)
            statement.setString(9, now.toString())
            statement.executeUpdate()
        }
        return ArtifactRevision(
            id = id,
            artifactId = artifactId,
            catalogRevision = nextRevision,
            contentHash = command.contentHash,
            sourceProjectId = command.sourceProjectId,
            sourcePath = command.sourcePath,
            storagePath = command.storagePath,
            status = RevisionStatus.ACTIVE,
            createdAt = now,
        )
    }

    /** 在当前导入事务内新增或更新 Rule 的标题与维护形态元数据。 */
    private fun upsertRuleMetadata(
        connection: Connection,
        artifactId: String,
        metadata: RuleMetadataWrite,
        now: Instant,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO rule_artifact_metadata(artifact_id, title, rule_kind, updated_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(artifact_id) DO UPDATE SET
                title = excluded.title,
                rule_kind = excluded.rule_kind,
                updated_at = excluded.updated_at
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.setString(2, metadata.title)
            statement.setString(3, metadata.kind.name)
            statement.setString(4, now.toString())
            statement.executeUpdate()
        }
    }

    /**
     * 把制品当前的 ACTIVE Revision（如果存在）标记为 [RevisionStatus.SUPERSEDED]（被新版本取代）。
     * 用 `WHERE ... AND status = ACTIVE` 而不是按主键更新，是为了保证幂等：即使制品当前没有
     * ACTIVE 版本，这条更新也只是影响 0 行，不会报错。
     */
    private fun supersedeActiveRevision(connection: Connection, artifactId: String) {
        connection.prepareStatement(
            "UPDATE artifact_version SET status = ? WHERE artifact_id = ? AND status = ?",
        ).use { statement ->
            statement.setString(1, RevisionStatus.SUPERSEDED.name)
            statement.setString(2, artifactId)
            statement.setString(3, RevisionStatus.ACTIVE.name)
            statement.executeUpdate()
        }
    }

    /** 把一个历史 Revision（原状态可能是 SUPERSEDED 或 INACTIVE）重新标记为 ACTIVE。 */
    private fun activateExistingRevision(connection: Connection, versionId: String) {
        connection.prepareStatement("UPDATE artifact_version SET status = ? WHERE id = ?").use { statement ->
            statement.setString(1, RevisionStatus.ACTIVE.name)
            statement.setString(2, versionId)
            statement.executeUpdate()
        }
    }

    /** 更新制品表上的 `active_version_id` 指针，使其指向新激活的 Revision，并刷新 `updated_at`。 */
    private fun activateArtifact(
        connection: Connection,
        artifactId: String,
        versionId: String,
        updatedAt: Instant,
    ) {
        connection.prepareStatement(
            "UPDATE artifact SET active_version_id = ?, updated_at = ? WHERE id = ?",
        ).use { statement ->
            statement.setString(1, versionId)
            statement.setString(2, updatedAt.toString())
            statement.setString(3, artifactId)
            statement.executeUpdate()
        }
    }

    /**
     * 写入一条激活历史记录，作为“这个制品什么时候激活过哪个 Revision、原因是什么”的审计轨迹。
     * `reason` 由应用服务按入口传入，例如项目导入、人工目录刷新或重新激活历史 Hash；旧调用方
     * 未指定时继续使用 `IMPORT_FROM_PROJECT` / `REACTIVATE_EXISTING_HASH` 兼容值。
     */
    private fun insertActivationHistory(
        connection: Connection,
        artifactId: String,
        versionId: String,
        reason: String,
        activatedAt: Instant,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO artifact_activation_history(artifact_id, version_id, activated_at, reason)
            VALUES (?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.setString(2, versionId)
            statement.setString(3, activatedAt.toString())
            statement.setString(4, reason)
            statement.executeUpdate()
        }
    }

    /** 按 catalogRevision 降序读取制品全部 Revision，供 [listRevisions] 和 [importAndActivate] 内部复用。 */
    private fun loadRevisions(connection: Connection, artifactId: String): List<ArtifactRevision> =
        connection.prepareStatement(
            "SELECT * FROM artifact_version WHERE artifact_id = ? ORDER BY catalog_revision DESC",
        ).use { statement ->
            statement.setString(1, artifactId)
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) add(resultSet.toRevision())
                }
            }
        }

    /**
     * 把当前结果集所在行转换为 [CentralArtifact]。
     * `activeCatalogRevision` 使用 `takeUnless { wasNull() }` 处理 `LEFT JOIN` 可能带来的
     * SQL NULL：JDBC 的 `getLong` 遇到 NULL 会返回 0，必须紧接着调用 `wasNull()` 才能区分
     * “真实值是 0”和“这一列本来就是 NULL”。
     */
    private fun ResultSet.toArtifact(): CentralArtifact = CentralArtifact(
        id = getString("id"),
        namespace = ArtifactNamespace.valueOf(getString("namespace")),
        type = ArtifactType.valueOf(getString("type")),
        name = getString("name"),
        normalizedName = getString("normalized_name"),
        storageKey = getString("storage_key"),
        activeVersionId = getString("active_version_id"),
        activeCatalogRevision = getLong("active_catalog_revision").takeUnless { wasNull() },
        activeContentHash = getString("active_content_hash"),
        createdAt = Instant.parse(getString("created_at")),
        updatedAt = Instant.parse(getString("updated_at")),
        workingPath = getString("working_path")?.let(Path::of),
        lastRefreshedAt = getString("last_refreshed_at")?.let(Instant::parse),
    )

    /**
     * 把当前结果集所在行转换为 [ArtifactRevision]。
     * `sourcePath` 允许为 `null`（`getString(...)?.let(Path::of)`），因为某些历史数据或特殊来源
     * 的 Revision 可能没有记录来源路径；`storagePath` 则始终必填，因为它是快照在磁盘上的实际位置。
     */
    private fun ResultSet.toRevision(): ArtifactRevision = ArtifactRevision(
        id = getString("id"),
        artifactId = getString("artifact_id"),
        catalogRevision = getLong("catalog_revision"),
        contentHash = getString("content_hash"),
        sourceProjectId = getString("source_project_id"),
        sourcePath = getString("source_path")?.let(Path::of),
        storagePath = Path.of(getString("storage_path")),
        status = RevisionStatus.valueOf(getString("status")),
        createdAt = Instant.parse(getString("created_at")),
    )

    /**
     * 在一个显式事务中执行 [block]：成功则提交，抛出异常则回滚，最后恢复连接原本的
     * autoCommit 状态。中央制品的状态迁移（多张表联动更新）都必须整体成功或整体失败，
     * 否则会出现“旧版本已下线但新版本未激活”之类的中间态，因此几乎每个写方法都会用到本工具函数。
     */
    private inline fun <T> Connection.inTransaction(block: () -> T): T {
        val previousAutoCommit = autoCommit
        autoCommit = false
        return try {
            val result = block()
            commit()
            result
        } catch (error: Exception) {
            rollback()
            throw error
        } finally {
            autoCommit = previousAutoCommit
        }
    }
}
