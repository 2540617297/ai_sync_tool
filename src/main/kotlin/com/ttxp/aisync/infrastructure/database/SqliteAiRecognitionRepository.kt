package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiAssetDecisionState
import com.ttxp.aisync.domain.ProjectAiAccessPolicy
import com.ttxp.aisync.domain.ProjectAiAssetDecision
import com.ttxp.aisync.domain.RecognitionDraft
import com.ttxp.aisync.domain.RecognitionOwnership
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionRunStatus
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetMember
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillDependencySourceKind
import com.ttxp.aisync.domain.SkillExternalDependency
import com.ttxp.aisync.infrastructure.SkillExternalDependencyPolicy
import com.ttxp.aisync.domain.ToolType
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant

/**
 * [AiRecognitionRepository] 的 SQLite 实现。
 *
 * 每次草稿保存使用单事务整体替换子表，避免应用崩溃后出现“资产已保存但成员或外部依赖只写了
 * 一半”的状态。写入前会校验相对路径和单一 PRIMARY 所有者约束；任何一项非法时整个事务回滚。
 */
class SqliteAiRecognitionRepository(private val database: SqliteDatabase) : AiRecognitionRepository {
    override fun saveDraft(draft: RecognitionDraft) {
        validateDraft(draft)
        database.connect().use { connection ->
            connection.inTransaction {
                replaceDraft(connection, draft)
            }
        }
    }

    override fun saveDraftWithDecision(draft: RecognitionDraft, decision: ProjectAiAssetDecision) {
        validateDraft(draft)
        validateDecision(decision)
        require(draft.projectId == decision.projectId) { "草稿与人工决策不属于同一项目" }
        database.connect().use { connection ->
            connection.inTransaction {
                replaceDraft(connection, draft)
                upsertAssetDecision(connection, decision)
            }
        }
    }

    override fun findLatestDraft(projectId: String): RecognitionDraft? = database.connect().use { connection ->
        connection.prepareStatement(
            "SELECT * FROM ai_recognition_run WHERE project_id = ? ORDER BY updated_at DESC LIMIT 1",
        ).use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { result -> if (result.next()) result.toDraft(connection) else null }
        }
    }

    override fun findLatestConfirmedDraft(projectId: String): RecognitionDraft? = database.connect().use { connection ->
        connection.prepareStatement(
            """
            SELECT run.* FROM ai_recognition_run run
            WHERE run.project_id = ?
              AND (
                  run.status = ?
                  OR EXISTS (
                      SELECT 1 FROM recognized_asset asset
                      WHERE asset.run_id = run.id AND asset.user_confirmed = 1
                  )
              )
            ORDER BY run.confirmed_at DESC, run.updated_at DESC
            LIMIT 1
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, projectId)
            statement.setString(2, RecognitionRunStatus.CONFIRMED.name)
            statement.executeQuery().use { result -> if (result.next()) result.toDraft(connection) else null }
        }
    }

    override fun findDraft(runId: String): RecognitionDraft? = database.connect().use { connection ->
        loadDraft(connection, runId)
    }

    override fun updateAssetKind(runId: String, assetId: String, kind: RecognizedAssetKind): RecognitionDraft =
        database.connect().use { connection ->
            connection.inTransaction {
                val updated = connection.prepareStatement(
                    """
                    UPDATE recognized_asset
                    SET kind = ?, source = ?, user_confirmed = 0
                    WHERE run_id = ? AND (id = ? OR id = ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, kind.name)
                    statement.setString(2, RecognitionSource.USER.name)
                    statement.setString(3, runId)
                    statement.setString(4, assetStorageId(runId, assetId))
                    // 兼容修复前已经写入数据库、尚未经过下一次整体保存转换的旧格式资产 ID。
                    statement.setString(5, assetId)
                    statement.executeUpdate()
                }
                check(updated == 1) { "找不到待修改的识别资产：$assetId" }
                touchRun(connection, runId, RecognitionRunStatus.REVIEW_REQUIRED)
                loadDraft(connection, runId) ?: error("修改后无法读取识别草稿：$runId")
            }
        }

    override fun confirmAsset(
        runId: String,
        assetId: String,
        decision: ProjectAiAssetDecision,
    ): RecognitionDraft = database.connect().use { connection ->
        connection.inTransaction {
            val draft = loadDraft(connection, runId) ?: error("找不到识别草稿：$runId")
            validateDraft(draft)
            validateDecisionForAsset(draft, assetId, decision, AiAssetDecisionState.CONFIRMED)
            val selected = draft.assets.firstOrNull { it.id == assetId }
                ?: error("找不到待确认的识别资产：$assetId")
            require(selected.kind != RecognizedAssetKind.OTHER) { "该资产仍为“其它”类型，请先完成分类" }
            if (!selected.userConfirmed) {
                val updated = connection.prepareStatement(
                    "UPDATE recognized_asset SET user_confirmed = 1 WHERE run_id = ? AND (id = ? OR id = ?)",
                ).use { statement ->
                    statement.setString(1, runId)
                    statement.setString(2, assetStorageId(runId, assetId))
                    // 兼容修复前已经落库、尚未经过整体保存转换的旧格式资产 ID。
                    statement.setString(3, assetId)
                    statement.executeUpdate()
                }
                check(updated == 1) { "找不到待确认的识别资产：$assetId" }
            }
            upsertAssetDecision(connection, decision)
            val remaining = connection.prepareStatement(
                "SELECT COUNT(*) FROM recognized_asset WHERE run_id = ? AND user_confirmed = 0",
            ).use { statement ->
                statement.setString(1, runId)
                statement.executeQuery().use { result ->
                    check(result.next()) { "确认后无法统计识别资产：$runId" }
                    result.getInt(1)
                }
            }
            val now = Instant.now().toString()
            val status = if (remaining == 0) RecognitionRunStatus.CONFIRMED else RecognitionRunStatus.REVIEW_REQUIRED
            connection.prepareStatement(
                "UPDATE ai_recognition_run SET status = ?, updated_at = ?, confirmed_at = ? WHERE id = ?",
            ).use { statement ->
                statement.setString(1, status.name)
                statement.setString(2, now)
                // confirmed_at 记录最近一次单条确认时间，使部分确认批次也能成为最新正式结果。
                statement.setString(3, now)
                statement.setString(4, runId)
                check(statement.executeUpdate() == 1) { "找不到识别草稿：$runId" }
            }
            loadDraft(connection, runId) ?: error("确认后无法读取识别结果：$runId")
        }
    }

    override fun revokeAsset(
        runId: String,
        assetId: String,
        decision: ProjectAiAssetDecision,
    ): RecognitionDraft = database.connect().use { connection ->
        connection.inTransaction {
            val draft = loadDraft(connection, runId) ?: error("找不到识别草稿：$runId")
            validateDraft(draft)
            validateDecisionForAsset(draft, assetId, decision, AiAssetDecisionState.REVOKED)
            val selected = draft.assets.firstOrNull { it.id == assetId }
                ?: error("找不到待撤销的识别资产：$assetId")
            require(selected.userConfirmed) { "资产“${selected.name}”尚未确认，无需撤销" }
            val updated = connection.prepareStatement(
                "UPDATE recognized_asset SET user_confirmed = 0 WHERE run_id = ? AND (id = ? OR id = ?)",
            ).use { statement ->
                statement.setString(1, runId)
                statement.setString(2, assetStorageId(runId, assetId))
                statement.setString(3, assetId)
                statement.executeUpdate()
            }
            check(updated == 1) { "找不到待撤销的识别资产：$assetId" }
            upsertAssetDecision(connection, decision)

            val remainingConfirmed = connection.prepareStatement(
                "SELECT COUNT(*) FROM recognized_asset WHERE run_id = ? AND user_confirmed = 1",
            ).use { statement ->
                statement.setString(1, runId)
                statement.executeQuery().use { result ->
                    check(result.next()) { "撤销后无法统计确认资产：$runId" }
                    result.getInt(1)
                }
            }
            val now = Instant.now().toString()
            connection.prepareStatement(
                "UPDATE ai_recognition_run SET status = ?, updated_at = ?, confirmed_at = ? WHERE id = ?",
            ).use { statement ->
                // 被撤销的资产仍保留在当前窗口供用户重新确认，因此批次回到待审核而不是伪装成全量确认。
                statement.setString(1, RecognitionRunStatus.REVIEW_REQUIRED.name)
                statement.setString(2, now)
                statement.setString(3, if (remainingConfirmed > 0) draft.confirmedAt?.toString() ?: now else null)
                statement.setString(4, runId)
                check(statement.executeUpdate() == 1) { "找不到识别草稿：$runId" }
            }
            loadDraft(connection, runId) ?: error("撤销后无法读取识别结果：$runId")
        }
    }

    override fun confirmDraft(
        runId: String,
        decisions: List<ProjectAiAssetDecision>,
    ): RecognitionDraft = database.connect().use { connection ->
        connection.inTransaction {
            val draft = loadDraft(connection, runId) ?: error("找不到识别草稿：$runId")
            validateDraft(draft)
            check(draft.assets.none { it.kind == RecognizedAssetKind.OTHER }) {
                "仍有“其它”类型资产未完成分类，不能整体确认"
            }
            val decisionByAssetId = decisions.associateBy(ProjectAiAssetDecision::assetId)
            require(decisionByAssetId.size == draft.assets.size && draft.assets.all { it.id in decisionByAssetId }) {
                "批量确认必须为每个识别资产提供一条持久化人工决策"
            }
            decisions.forEach { decision ->
                validateDecisionForAsset(draft, decision.assetId, decision, AiAssetDecisionState.CONFIRMED)
            }
            connection.prepareStatement("UPDATE recognized_asset SET user_confirmed = 1 WHERE run_id = ?").use { statement ->
                statement.setString(1, runId)
                statement.executeUpdate()
            }
            decisions.forEach { decision -> upsertAssetDecision(connection, decision) }
            val now = Instant.now().toString()
            connection.prepareStatement(
                "UPDATE ai_recognition_run SET status = ?, updated_at = ?, confirmed_at = ? WHERE id = ?",
            ).use { statement ->
                statement.setString(1, RecognitionRunStatus.CONFIRMED.name)
                statement.setString(2, now)
                statement.setString(3, now)
                statement.setString(4, runId)
                check(statement.executeUpdate() == 1) { "找不到识别草稿：$runId" }
            }
            loadDraft(connection, runId) ?: error("确认后无法读取识别结果：$runId")
        }
    }

    override fun findAssetDecisions(projectId: String): List<ProjectAiAssetDecision> =
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                SELECT project_id, identity_key, relative_path, decision_state, asset_kind,
                       source_run_id, source_asset_id, updated_at
                FROM project_ai_asset_decision
                WHERE project_id = ?
                ORDER BY updated_at DESC, identity_key
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, projectId)
                statement.executeQuery().use { result ->
                    buildList {
                        while (result.next()) {
                            add(
                                ProjectAiAssetDecision(
                                    projectId = result.getString("project_id"),
                                    identityKey = result.getString("identity_key"),
                                    relativePath = result.getString("relative_path"),
                                    state = AiAssetDecisionState.valueOf(result.getString("decision_state")),
                                    assetKind = RecognizedAssetKind.valueOf(result.getString("asset_kind")),
                                    runId = result.getString("source_run_id"),
                                    assetId = result.getString("source_asset_id"),
                                    updatedAt = Instant.parse(result.getString("updated_at")),
                                ),
                            )
                        }
                    }
                }
            }
        }

    override fun deleteAssetDecision(projectId: String, identityKey: String): Boolean {
        require(projectId.isNotBlank()) { "人工决策项目 ID 不能为空" }
        require(identityKey.startsWith("path:") && identityKey.length > "path:".length) {
            "人工决策身份键格式无效"
        }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "DELETE FROM project_ai_asset_decision WHERE project_id = ? AND identity_key = ?",
            ).use { statement ->
                statement.setString(1, projectId)
                statement.setString(2, identityKey)
                statement.executeUpdate() == 1
            }
        }
    }

    override fun deleteSuppressingAssetDecisions(projectId: String): Int {
        require(projectId.isNotBlank()) { "人工决策项目 ID 不能为空" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                """
                DELETE FROM project_ai_asset_decision
                WHERE project_id = ? AND decision_state IN (?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, projectId)
                statement.setString(2, AiAssetDecisionState.IGNORED.name)
                statement.setString(3, AiAssetDecisionState.REVOKED.name)
                statement.executeUpdate()
            }
        }
    }

    override fun saveAccessPolicy(policy: ProjectAiAccessPolicy) {
        require(policy.accessMode != AiAccessMode.AI_DISABLED) { "增强识别不调用 AI，因此不需要创建源码访问授权" }
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO project_ai_access_policy(
                    project_id, normalized_root_path, cli_tool, access_mode, confirmed_at
                ) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(project_id, normalized_root_path, cli_tool) DO UPDATE SET
                    access_mode = excluded.access_mode,
                    confirmed_at = excluded.confirmed_at
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, policy.projectId)
                statement.setString(2, policy.normalizedRootPath)
                statement.setString(3, policy.cliTool.name)
                statement.setString(4, policy.accessMode.name)
                statement.setString(5, policy.confirmedAt.toString())
                statement.executeUpdate()
            }
        }
    }

    override fun findAccessPolicy(
        projectId: String,
        normalizedRootPath: String,
        cliTool: ToolType,
    ): ProjectAiAccessPolicy? = database.connect().use { connection ->
        connection.prepareStatement(
            """
            SELECT project_id, normalized_root_path, cli_tool, access_mode, confirmed_at
            FROM project_ai_access_policy
            WHERE project_id = ? AND normalized_root_path = ? AND cli_tool = ?
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, projectId)
            statement.setString(2, normalizedRootPath)
            statement.setString(3, cliTool.name)
            statement.executeQuery().use { result ->
                if (!result.next()) null else ProjectAiAccessPolicy(
                    projectId = result.getString("project_id"),
                    normalizedRootPath = result.getString("normalized_root_path"),
                    cliTool = ToolType.valueOf(result.getString("cli_tool")),
                    accessMode = AiAccessMode.valueOf(result.getString("access_mode")),
                    confirmedAt = Instant.parse(result.getString("confirmed_at")),
                )
            }
        }
    }

    private fun upsertRun(connection: Connection, draft: RecognitionDraft) {
        connection.prepareStatement(
            """
            INSERT INTO ai_recognition_run(
                id, project_id, project_fingerprint, status, access_mode, cli_tool, cli_version,
                created_at, updated_at, confirmed_at, error_summary
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                project_fingerprint = excluded.project_fingerprint,
                status = excluded.status,
                access_mode = excluded.access_mode,
                cli_tool = excluded.cli_tool,
                cli_version = excluded.cli_version,
                updated_at = excluded.updated_at,
                confirmed_at = excluded.confirmed_at,
                error_summary = excluded.error_summary
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, draft.id)
            statement.setString(2, draft.projectId)
            statement.setString(3, draft.projectFingerprint)
            statement.setString(4, draft.status.name)
            statement.setString(5, draft.accessMode.name)
            statement.setString(6, draft.cliTool?.name)
            statement.setString(7, draft.cliVersion)
            statement.setString(8, draft.createdAt.toString())
            statement.setString(9, draft.updatedAt.toString())
            statement.setString(10, draft.confirmedAt?.toString())
            statement.setString(11, draft.errorSummary)
            statement.executeUpdate()
        }
    }

    /** 在调用方事务中整体替换草稿子树；成员和外部依赖随资产外键级联清理。 */
    private fun replaceDraft(connection: Connection, draft: RecognitionDraft) {
        upsertRun(connection, draft)
        connection.prepareStatement("DELETE FROM recognized_asset WHERE run_id = ?").use { statement ->
            statement.setString(1, draft.id)
            statement.executeUpdate()
        }
        draft.assets.forEach { asset -> insertAsset(connection, draft.id, asset) }
    }

    /** 以“项目 + 代表路径键”为唯一身份覆盖旧决策，使重新确认可以显式替换忽略或撤销。 */
    private fun upsertAssetDecision(connection: Connection, decision: ProjectAiAssetDecision) {
        connection.prepareStatement(
            """
            INSERT INTO project_ai_asset_decision(
                project_id, identity_key, relative_path, decision_state, asset_kind,
                source_run_id, source_asset_id, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(project_id, identity_key) DO UPDATE SET
                relative_path = excluded.relative_path,
                decision_state = excluded.decision_state,
                asset_kind = excluded.asset_kind,
                source_run_id = excluded.source_run_id,
                source_asset_id = excluded.source_asset_id,
                updated_at = excluded.updated_at
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, decision.projectId)
            statement.setString(2, decision.identityKey)
            statement.setString(3, decision.relativePath)
            statement.setString(4, decision.state.name)
            statement.setString(5, decision.assetKind.name)
            statement.setString(6, decision.runId)
            statement.setString(7, decision.assetId)
            statement.setString(8, decision.updatedAt.toString())
            statement.executeUpdate()
        }
    }

    /** 校验决策不包含空身份或不安全相对路径。 */
    private fun validateDecision(decision: ProjectAiAssetDecision) {
        require(decision.projectId.isNotBlank()) { "人工决策项目 ID 不能为空" }
        require(decision.identityKey.startsWith("path:") && decision.identityKey.length > "path:".length) {
            "人工决策身份键格式无效"
        }
        requireSafeRelativePath(decision.relativePath)
        require(decision.runId.isNotBlank() && decision.assetId.isNotBlank()) { "人工决策来源批次和资产不能为空" }
    }

    /** 校验决策与当前草稿目标严格一致，避免调用方把一个资产的决定写到另一路径。 */
    private fun validateDecisionForAsset(
        draft: RecognitionDraft,
        assetId: String,
        decision: ProjectAiAssetDecision,
        expectedState: AiAssetDecisionState,
    ) {
        validateDecision(decision)
        val asset = draft.assets.firstOrNull { it.id == assetId } ?: error("找不到识别资产：$assetId")
        require(decision.projectId == draft.projectId && decision.runId == draft.id && decision.assetId == asset.id) {
            "人工决策与当前识别资产不匹配"
        }
        require(decision.assetKind == asset.kind && decision.state == expectedState) {
            "人工决策类型或状态与当前操作不匹配"
        }
    }

    private fun insertAsset(connection: Connection, runId: String, asset: RecognizedAsset) {
        val storageAssetId = assetStorageId(runId, asset.id)
        connection.prepareStatement(
            """
            INSERT INTO recognized_asset(
                id, run_id, name, kind, root_relative_path, source, confidence, user_confirmed
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, storageAssetId)
            statement.setString(2, runId)
            statement.setString(3, asset.name)
            statement.setString(4, asset.kind.name)
            statement.setString(5, asset.rootRelativePath)
            statement.setString(6, asset.source.name)
            statement.setDouble(7, asset.confidence.coerceIn(0.0, 1.0))
            statement.setInt(8, if (asset.userConfirmed) 1 else 0)
            statement.executeUpdate()
        }
        asset.members.forEach { member ->
            connection.prepareStatement(
                "INSERT INTO recognized_asset_member(asset_id, relative_path, role, ownership, entry_point) VALUES (?, ?, ?, ?, ?)",
            ).use { statement ->
                statement.setString(1, storageAssetId)
                statement.setString(2, member.relativePath)
                statement.setString(3, member.role.name)
                statement.setString(4, member.ownership.name)
                statement.setInt(5, if (member.entryPoint) 1 else 0)
                statement.executeUpdate()
            }
        }
        asset.externalDependencies.forEach { dependency ->
            connection.prepareStatement(
                """
                INSERT INTO recognized_asset_dependency(
                    asset_id, source_relative_path, source_kind, role, inclusion_mode, target_relative_path, source_hash
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, storageAssetId)
                statement.setString(2, dependency.sourceRelativePath)
                statement.setString(3, dependency.sourceKind.name)
                statement.setString(4, dependency.role.name)
                statement.setString(5, dependency.inclusionMode.name)
                statement.setString(6, dependency.targetRelativePath)
                statement.setString(7, dependency.sourceHash)
                statement.executeUpdate()
            }
        }
        asset.supportedTools.forEach { tool ->
            connection.prepareStatement("INSERT INTO recognized_asset_tool(asset_id, tool) VALUES (?, ?)").use { statement ->
                statement.setString(1, storageAssetId)
                statement.setString(2, tool.name)
                statement.executeUpdate()
            }
        }
        insertNotes(connection, storageAssetId, "EVIDENCE", asset.evidence)
        insertNotes(connection, storageAssetId, "WARNING", asset.warnings)
    }

    private fun insertNotes(connection: Connection, assetId: String, type: String, values: List<String>) {
        values.forEachIndexed { index, value ->
            connection.prepareStatement(
                "INSERT INTO recognized_asset_note(asset_id, note_type, note_order, content) VALUES (?, ?, ?, ?)",
            ).use { statement ->
                statement.setString(1, assetId)
                statement.setString(2, type)
                statement.setInt(3, index)
                statement.setString(4, value)
                statement.executeUpdate()
            }
        }
    }

    private fun ResultSet.toDraft(connection: Connection): RecognitionDraft {
        val runId = getString("id")
        return RecognitionDraft(
            id = runId,
            projectId = getString("project_id"),
            projectFingerprint = getString("project_fingerprint"),
            status = RecognitionRunStatus.valueOf(getString("status")),
            accessMode = AiAccessMode.valueOf(getString("access_mode")),
            cliTool = getString("cli_tool")?.let(ToolType::valueOf),
            cliVersion = getString("cli_version"),
            assets = loadAssets(connection, runId),
            createdAt = Instant.parse(getString("created_at")),
            updatedAt = Instant.parse(getString("updated_at")),
            confirmedAt = getString("confirmed_at")?.let(Instant::parse),
            errorSummary = getString("error_summary"),
        )
    }

    private fun loadDraft(connection: Connection, runId: String): RecognitionDraft? =
        connection.prepareStatement("SELECT * FROM ai_recognition_run WHERE id = ?").use { statement ->
            statement.setString(1, runId)
            statement.executeQuery().use { result -> if (result.next()) result.toDraft(connection) else null }
        }

    private fun loadAssets(connection: Connection, runId: String): List<RecognizedAsset> =
        connection.prepareStatement("SELECT * FROM recognized_asset WHERE run_id = ? ORDER BY name COLLATE NOCASE, id").use { statement ->
            statement.setString(1, runId)
            statement.executeQuery().use { result ->
                buildList {
                    while (result.next()) {
                        val storageAssetId = result.getString("id")
                        add(
                            RecognizedAsset(
                                id = logicalId(runId, storageAssetId),
                                name = result.getString("name"),
                                kind = RecognizedAssetKind.valueOf(result.getString("kind")),
                                rootRelativePath = result.getString("root_relative_path"),
                                members = loadMembers(connection, storageAssetId),
                                supportedTools = loadTools(connection, storageAssetId),
                                source = RecognitionSource.valueOf(result.getString("source")),
                                confidence = result.getDouble("confidence"),
                                evidence = loadNotes(connection, storageAssetId, "EVIDENCE"),
                                warnings = loadNotes(connection, storageAssetId, "WARNING"),
                                userConfirmed = result.getInt("user_confirmed") == 1,
                                externalDependencies = loadExternalDependencies(connection, storageAssetId),
                            ),
                        )
                    }
                }
            }
        }

    /** 读取一个 Skill 的人工外部文件/目录依赖；旧草稿没有子记录时自然返回空集合。 */
    private fun loadExternalDependencies(connection: Connection, assetId: String): List<SkillExternalDependency> =
        connection.prepareStatement(
            """
            SELECT source_relative_path, source_kind, role, inclusion_mode, target_relative_path, source_hash
            FROM recognized_asset_dependency
            WHERE asset_id = ?
            ORDER BY source_relative_path
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, assetId)
            statement.executeQuery().use { result ->
                buildList {
                    while (result.next()) {
                        add(
                            SkillExternalDependency(
                                sourceRelativePath = result.getString("source_relative_path"),
                                sourceKind = SkillDependencySourceKind.valueOf(result.getString("source_kind")),
                                role = RecognitionPathRole.valueOf(result.getString("role")),
                                inclusionMode = SkillDependencyInclusionMode.valueOf(result.getString("inclusion_mode")),
                                targetRelativePath = result.getString("target_relative_path"),
                                sourceHash = result.getString("source_hash"),
                            ),
                        )
                    }
                }
            }
        }

    private fun loadMembers(connection: Connection, assetId: String): List<RecognizedAssetMember> =
        connection.prepareStatement(
            "SELECT relative_path, role, ownership, entry_point FROM recognized_asset_member WHERE asset_id = ? ORDER BY relative_path",
        ).use { statement ->
            statement.setString(1, assetId)
            statement.executeQuery().use { result ->
                buildList {
                    while (result.next()) add(
                        RecognizedAssetMember(
                            relativePath = result.getString("relative_path"),
                            role = RecognitionPathRole.valueOf(result.getString("role")),
                            ownership = RecognitionOwnership.valueOf(result.getString("ownership")),
                            entryPoint = result.getInt("entry_point") == 1,
                        ),
                    )
                }
            }
        }

    private fun loadTools(connection: Connection, assetId: String): Set<ToolType> =
        connection.prepareStatement("SELECT tool FROM recognized_asset_tool WHERE asset_id = ? ORDER BY tool").use { statement ->
            statement.setString(1, assetId)
            statement.executeQuery().use { result -> buildSet { while (result.next()) add(ToolType.valueOf(result.getString(1))) } }
        }

    private fun loadNotes(connection: Connection, assetId: String, type: String): List<String> =
        connection.prepareStatement(
            "SELECT content FROM recognized_asset_note WHERE asset_id = ? AND note_type = ? ORDER BY note_order",
        ).use { statement ->
            statement.setString(1, assetId)
            statement.setString(2, type)
            statement.executeQuery().use { result -> buildList { while (result.next()) add(result.getString(1)) } }
        }

    private fun touchRun(connection: Connection, runId: String, status: RecognitionRunStatus) {
        connection.prepareStatement("UPDATE ai_recognition_run SET status = ?, updated_at = ? WHERE id = ?").use { statement ->
            statement.setString(1, status.name)
            statement.setString(2, Instant.now().toString())
            statement.setString(3, runId)
            check(statement.executeUpdate() == 1) { "找不到识别草稿：$runId" }
        }
    }

    /** 校验数据库无法完整表达的跨行约束，拒绝越界路径和多个 PRIMARY 所有者。 */
    private fun validateDraft(draft: RecognitionDraft) {
        require(draft.assets.map(RecognizedAsset::id).distinct().size == draft.assets.size) { "识别资产 ID 重复" }
        val primaryOwners = mutableMapOf<String, String>()
        draft.assets.forEach { asset ->
            require(asset.name.isNotBlank()) { "识别资产名称不能为空" }
            require(asset.confidence in 0.0..1.0) { "识别资产置信度必须在 0 到 1 之间" }
            asset.rootRelativePath?.let(::requireSafeRelativePath)
            asset.members.forEach { member ->
                requireSafeRelativePath(member.relativePath)
                if (member.ownership == RecognitionOwnership.PRIMARY) {
                    val oldOwner = primaryOwners.putIfAbsent(member.relativePath.lowercase(), asset.id)
                    require(oldOwner == null || oldOwner == asset.id) {
                        "路径 ${member.relativePath} 存在多个主要所有者"
                    }
                }
            }
            require(asset.kind == RecognizedAssetKind.SKILL || asset.externalDependencies.isEmpty()) {
                "只有 Skill 可以声明外部文件/目录依赖"
            }
            require(asset.externalDependencies.size <= SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT) {
                "单个 Skill 最多允许 ${SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT} 个外部依赖"
            }
            val dependencySources = hashSetOf<String>()
            val vendorTargets = mutableListOf<String>()
            asset.externalDependencies.forEach { dependency ->
                requireSafeRelativePath(dependency.sourceRelativePath)
                require(dependencySources.add(dependency.sourceRelativePath.lowercase())) {
                    "Skill 外部依赖来源重复：${dependency.sourceRelativePath}"
                }
                require(dependency.role !in setOf(
                    RecognitionPathRole.ROOT,
                    RecognitionPathRole.ENTRY,
                    RecognitionPathRole.LOCAL_STATE,
                    RecognitionPathRole.EXCLUDED,
                )) {
                    "Skill 外部依赖角色不允许发布：${dependency.role}"
                }
                require(dependency.sourceHash.matches(Regex("[0-9a-f]{64}"))) {
                    "Skill 外部依赖 Hash 格式无效：${dependency.sourceRelativePath}"
                }
                when (dependency.inclusionMode) {
                    SkillDependencyInclusionMode.REFERENCE_ONLY ->
                        require(dependency.targetRelativePath == null) { "仅引用依赖不能声明 Skill 内目标路径" }
                    SkillDependencyInclusionMode.VENDOR_INTO_SKILL -> {
                        val target = requireNotNull(dependency.targetRelativePath) { "随 Skill 发布的依赖缺少目标路径" }
                        requireSafeRelativePath(target)
                        require(target != ".") { "外部依赖目标不能是 Skill 根目录" }
                        val targetIdentity = target.lowercase()
                        require(vendorTargets.none { existing ->
                            existing == targetIdentity ||
                                existing.startsWith("$targetIdentity/") ||
                                targetIdentity.startsWith("$existing/")
                        }) { "多个外部依赖目标路径重叠：$target" }
                        vendorTargets += targetIdentity
                    }
                }
            }
        }
    }

    private fun requireSafeRelativePath(path: String) {
        require(path == "." || (path.isNotBlank() && !path.startsWith('/') && !DRIVE_PREFIX.matches(path))) {
            "识别路径必须是项目内相对路径：$path"
        }
        require(path.split('/', '\\').none { it == ".." || it.isBlank() }) { "识别路径包含越界或空片段：$path" }
    }

    /**
     * 把跨批次稳定的逻辑资产 ID 转为数据库全局主键。
     *
     * `recognized_asset.id` 是旧 V1 基线中的单列主键，而应用需要在新批次复用逻辑 ID 以保留用户
     * 标签。用批次 ID 建立存储命名空间可以同时满足两者，并且不要求已存在的开发数据库改表。
     */
    private fun assetStorageId(runId: String, logicalAssetId: String): String =
        "$runId$STORAGE_ID_SEPARATOR$logicalAssetId"

    /**
     * 从数据库主键恢复领域逻辑 ID；没有当前批次前缀时按旧格式原样返回。
     *
     * 兼容分支确保修复前已经保存的草稿可以继续读取，并会在下一次 [saveDraft] 时自然转成新格式。
     */
    private fun logicalId(runId: String, storageId: String): String {
        val prefix = "$runId$STORAGE_ID_SEPARATOR"
        return if (storageId.startsWith(prefix)) storageId.removePrefix(prefix) else storageId
    }

    private inline fun <T> Connection.inTransaction(block: () -> T): T {
        val oldAutoCommit = autoCommit
        autoCommit = false
        return try {
            val value = block()
            commit()
            value
        } catch (error: Exception) {
            rollback()
            throw error
        } finally {
            autoCommit = oldAutoCommit
        }
    }

    private companion object {
        /** runId 和领域 UUID 都由应用生成，不包含该分隔符；仅用于 SQLite 内部存储键。 */
        const val STORAGE_ID_SEPARATOR = "::"
        val DRIVE_PREFIX = Regex("^[A-Za-z]:.*")
    }
}
