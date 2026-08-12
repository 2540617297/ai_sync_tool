package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiAssetDecisionState
import com.ttxp.aisync.domain.ProjectAiAccessPolicy
import com.ttxp.aisync.domain.ProjectAiAssetDecision
import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.RecognitionDraft
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionRunStatus
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetMember
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillDependencySourceKind
import com.ttxp.aisync.domain.SkillExternalDependency
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import com.ttxp.aisync.domain.decisionIdentityKey
import com.ttxp.aisync.domain.decisionRelativePath
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证识别草稿、人工标签、确认状态和精确 CLI 授权的 SQLite 往返。 */
class SqliteAiRecognitionRepositoryTest {
    /**
     * Skill 外部文件引用是正式的用户识别结论，必须与草稿一起跨进程恢复，不能只存在 Compose 状态。
     *
     * 同时覆盖“任意普通资源”角色，证明该能力没有硬编码为脚本专用；来源 Hash 和 Skill 内目标路径
     * 都需要无损往返，后续中央导入才能执行并发变化校验和确定性物化。
     */
    @Test
    fun `persists generic skill external dependency with target mapping`() {
        val temp = Files.createTempDirectory("ai-recognition-skill-dependency-repository-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val project = SqliteProjectRepository(database).upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val dependency = SkillExternalDependency(
                sourceRelativePath = "shared/templates",
                sourceKind = SkillDependencySourceKind.DIRECTORY,
                role = RecognitionPathRole.RESOURCE,
                inclusionMode = SkillDependencyInclusionMode.VENDOR_INTO_SKILL,
                targetRelativePath = "resources/templates",
                sourceHash = "a".repeat(64),
            )
            val now = Instant.parse("2026-07-28T00:00:00Z")
            val repository = SqliteAiRecognitionRepository(database)
            repository.saveDraft(
                RecognitionDraft(
                    id = "skill-dependency-run",
                    projectId = project.id,
                    projectFingerprint = "fingerprint",
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = listOf(
                        RecognizedAsset(
                            id = "skill",
                            name = "review",
                            kind = RecognizedAssetKind.SKILL,
                            rootRelativePath = "skills/review",
                            members = listOf(
                                RecognizedAssetMember("skills/review", RecognitionPathRole.ROOT),
                            ),
                            source = RecognitionSource.USER,
                            confidence = 1.0,
                            externalDependencies = listOf(dependency),
                        ),
                    ),
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            // 新建仓储实例模拟应用重启，避免测试被同一个对象的内存状态误通过。
            val restored = SqliteAiRecognitionRepository(database)
                .findDraft("skill-dependency-run")
                ?.assets
                ?.single()

            assertNotNull(restored)
            assertEquals(listOf(dependency), restored.externalDependencies)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 未确认草稿应跨仓储实例恢复；人工修改来源升级为 USER，确认后全部资产进入已确认状态；
     * 授权只命中相同项目根和 CLI。
     */
    @Test
    fun `persists draft user override confirmation and exact access policy`() {
        val temp = Files.createTempDirectory("ai-recognition-repository-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val project = SqliteProjectRepository(database).upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val repository = SqliteAiRecognitionRepository(database)
            val now = Instant.parse("2026-07-26T00:00:00Z")
            val draft = RecognitionDraft(
                id = "run-1",
                projectId = project.id,
                projectFingerprint = "fingerprint",
                status = RecognitionRunStatus.REVIEW_REQUIRED,
                accessMode = AiAccessMode.DIRECT_SOURCE_READ,
                cliTool = ToolType.CODEX,
                cliVersion = "test-version",
                assets = listOf(
                    RecognizedAsset(
                        id = "asset-1",
                        name = "knowledge",
                        kind = RecognizedAssetKind.KNOWLEDGE,
                        rootRelativePath = "knowledge",
                        members = listOf(RecognizedAssetMember("knowledge", RecognitionPathRole.ROOT)),
                        source = RecognitionSource.DIRECTORY_HEURISTIC,
                        confidence = 0.8,
                    ),
                ),
                createdAt = now,
                updatedAt = now,
            )
            repository.saveDraft(draft)

            val restored = repository.findLatestDraft(project.id)
            assertNotNull(restored)
            assertEquals(RecognizedAssetKind.KNOWLEDGE, restored.assets.single().kind)

            val changed = repository.updateAssetKind("run-1", "asset-1", RecognizedAssetKind.RULE)
            assertEquals(RecognitionSource.USER, changed.assets.single().source)
            assertEquals(RecognizedAssetKind.RULE, changed.assets.single().kind)

            val confirmed = repository.confirmDraft(
                "run-1",
                listOf(decision(project.id, "run-1", changed.assets.single())),
            )
            assertEquals(RecognitionRunStatus.CONFIRMED, confirmed.status)
            assertTrue(confirmed.assets.single().userConfirmed)

            val policy = ProjectAiAccessPolicy(
                projectId = project.id,
                normalizedRootPath = projectRoot.toAbsolutePath().normalize().toString(),
                cliTool = ToolType.CODEX,
                accessMode = AiAccessMode.DIRECT_SOURCE_READ,
                confirmedAt = now,
            )
            repository.saveAccessPolicy(policy)
            assertEquals(policy, repository.findAccessPolicy(project.id, policy.normalizedRootPath, ToolType.CODEX))
            assertEquals(null, repository.findAccessPolicy(project.id, policy.normalizedRootPath, ToolType.CLAUDE))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 新识别批次需要复用逻辑资产 ID 保留用户标签，但两个批次必须能同时保存在历史中。
     * 该场景直接覆盖曾出现的 `UNIQUE constraint failed: recognized_asset.id` 回归。
     */
    @Test
    fun `persists same logical asset id in multiple recognition runs`() {
        val temp = Files.createTempDirectory("ai-recognition-repeated-run-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val project = SqliteProjectRepository(database).upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val repository = SqliteAiRecognitionRepository(database)
            val now = Instant.parse("2026-07-26T00:00:00Z")
            fun draft(runId: String) = RecognitionDraft(
                id = runId,
                projectId = project.id,
                projectFingerprint = "fingerprint",
                status = RecognitionRunStatus.REVIEW_REQUIRED,
                accessMode = AiAccessMode.AI_DISABLED,
                cliTool = null,
                cliVersion = null,
                assets = listOf(
                    RecognizedAsset(
                        id = "stable-asset-id",
                        name = "wiki",
                        kind = RecognizedAssetKind.KNOWLEDGE,
                        rootRelativePath = "wiki",
                        members = listOf(RecognizedAssetMember("wiki", RecognitionPathRole.ROOT)),
                        source = RecognitionSource.USER,
                        confidence = 1.0,
                    ),
                ),
                createdAt = now,
                updatedAt = now,
            )

            repository.saveDraft(draft("run-1"))
            repository.saveDraft(draft("run-2"))

            assertEquals("stable-asset-id", repository.findDraft("run-1")?.assets?.single()?.id)
            assertEquals("stable-asset-id", repository.findDraft("run-2")?.assets?.single()?.id)
            val changed = repository.updateAssetKind("run-2", "stable-asset-id", RecognizedAssetKind.RULE)
            assertEquals(RecognizedAssetKind.RULE, changed.assets.single().kind)
            assertEquals(RecognizedAssetKind.KNOWLEDGE, repository.findDraft("run-1")?.assets?.single()?.kind)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 单条确认只改变目标资产；批次仍有待确认项时保持 REVIEW_REQUIRED，但必须能作为最新正式结果恢复。
     */
    @Test
    fun `confirms one asset without forcing the whole draft`() {
        val temp = Files.createTempDirectory("ai-recognition-partial-confirm-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val project = SqliteProjectRepository(database).upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val repository = SqliteAiRecognitionRepository(database)
            val now = Instant.parse("2026-07-27T00:00:00Z")
            val assets = listOf("asset-1", "asset-2").map { assetId ->
                RecognizedAsset(
                    id = assetId,
                    name = assetId,
                    kind = RecognizedAssetKind.KNOWLEDGE,
                    rootRelativePath = assetId,
                    members = listOf(RecognizedAssetMember(assetId, RecognitionPathRole.ROOT)),
                    source = RecognitionSource.USER,
                    confidence = 1.0,
                )
            }
            repository.saveDraft(
                RecognitionDraft(
                    id = "partial-run",
                    projectId = project.id,
                    projectFingerprint = "fingerprint",
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = assets,
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val partiallyConfirmed = repository.confirmAsset(
                "partial-run",
                "asset-1",
                decision(project.id, "partial-run", assets.single { it.id == "asset-1" }),
            )

            assertEquals(RecognitionRunStatus.REVIEW_REQUIRED, partiallyConfirmed.status)
            assertTrue(partiallyConfirmed.assets.single { it.id == "asset-1" }.userConfirmed)
            assertFalse(partiallyConfirmed.assets.single { it.id == "asset-2" }.userConfirmed)
            assertEquals("partial-run", repository.findLatestConfirmedDraft(project.id)?.id)
            val fullyConfirmed = repository.confirmAsset(
                "partial-run",
                "asset-2",
                decision(project.id, "partial-run", assets.single { it.id == "asset-2" }),
            )
            assertEquals(RecognitionRunStatus.CONFIRMED, fullyConfirmed.status)
            assertTrue(fullyConfirmed.assets.all(RecognizedAsset::userConfirmed))
            assertEquals(
                setOf("asset-1", "asset-2"),
                repository.findAssetDecisions(project.id).mapTo(mutableSetOf(), ProjectAiAssetDecision::assetId),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 取消确认必须在同一事务把资产改回未确认并写入 REVOKED；重新确认时同一路径记录应覆盖为
     * CONFIRMED，而不是累积互相冲突的历史行。
     */
    @Test
    fun `persists revoke and allows explicit reconfirmation to replace it`() {
        val temp = Files.createTempDirectory("ai-recognition-revoke-decision-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val project = SqliteProjectRepository(database).upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val repository = SqliteAiRecognitionRepository(database)
            val now = Instant.parse("2026-07-28T00:00:00Z")
            val asset = RecognizedAsset(
                id = "asset",
                name = "wiki",
                kind = RecognizedAssetKind.KNOWLEDGE,
                rootRelativePath = "company/wiki",
                members = listOf(RecognizedAssetMember("company/wiki", RecognitionPathRole.ROOT)),
                source = RecognitionSource.USER,
                confidence = 1.0,
            )
            repository.saveDraft(
                RecognitionDraft(
                    id = "revoke-run",
                    projectId = project.id,
                    projectFingerprint = "fingerprint",
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = listOf(asset),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            repository.confirmAsset(
                "revoke-run",
                asset.id,
                decision(project.id, "revoke-run", asset),
            )

            val revoked = repository.revokeAsset(
                "revoke-run",
                asset.id,
                decision(project.id, "revoke-run", asset, AiAssetDecisionState.REVOKED),
            )

            assertFalse(revoked.assets.single().userConfirmed)
            assertEquals(RecognitionRunStatus.REVIEW_REQUIRED, revoked.status)
            assertEquals(AiAssetDecisionState.REVOKED, repository.findAssetDecisions(project.id).single().state)

            repository.confirmAsset(
                "revoke-run",
                asset.id,
                decision(project.id, "revoke-run", asset),
            )
            val decisions = repository.findAssetDecisions(project.id)
            assertEquals(1, decisions.size)
            assertEquals(AiAssetDecisionState.CONFIRMED, decisions.single().state)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 手动操作项恢复必须支持单条删除和项目级恢复默认；批量恢复只能清理会抑制扫描的状态，
     * 不能把正式 CONFIRMED 事实一起删除。
     */
    @Test
    fun `deletes one decision and clears only suppressing decisions`() {
        val temp = Files.createTempDirectory("ai-recognition-decision-restore-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val project = SqliteProjectRepository(database).upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val repository = SqliteAiRecognitionRepository(database)
            val now = Instant.parse("2026-07-28T00:00:00Z")
            fun asset(id: String, path: String) = RecognizedAsset(
                id = id,
                name = id,
                kind = RecognizedAssetKind.KNOWLEDGE,
                rootRelativePath = path,
                members = listOf(RecognizedAssetMember(path, RecognitionPathRole.ROOT)),
                source = RecognitionSource.USER,
                confidence = 1.0,
            )
            val confirmed = asset("confirmed", "confirmed")
            val ignored = asset("ignored", "ignored")
            val revoked = asset("revoked", "revoked")
            val draft = RecognitionDraft(
                id = "decision-restore-run",
                projectId = project.id,
                projectFingerprint = "fingerprint",
                status = RecognitionRunStatus.REVIEW_REQUIRED,
                accessMode = AiAccessMode.AI_DISABLED,
                cliTool = null,
                cliVersion = null,
                assets = listOf(confirmed, ignored, revoked),
                createdAt = now,
                updatedAt = now,
            )
            repository.saveDraftWithDecision(
                draft,
                decision(project.id, draft.id, confirmed, AiAssetDecisionState.CONFIRMED),
            )
            repository.saveDraftWithDecision(
                draft,
                decision(project.id, draft.id, ignored, AiAssetDecisionState.IGNORED),
            )
            repository.saveDraftWithDecision(
                draft,
                decision(project.id, draft.id, revoked, AiAssetDecisionState.REVOKED),
            )

            assertTrue(repository.deleteAssetDecision(project.id, ignored.decisionIdentityKey()))
            assertFalse(repository.deleteAssetDecision(project.id, ignored.decisionIdentityKey()))
            assertEquals(1, repository.deleteSuppressingAssetDecisions(project.id))
            val remaining = repository.findAssetDecisions(project.id)
            assertEquals(1, remaining.size)
            assertEquals(AiAssetDecisionState.CONFIRMED, remaining.single().state)
            assertEquals(confirmed.decisionIdentityKey(), remaining.single().identityKey)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 构造测试专用的项目级决策，字段算法与应用服务一致；不读取文件，也不写测试目录之外内容。
     */
    private fun decision(
        projectId: String,
        runId: String,
        asset: RecognizedAsset,
        state: AiAssetDecisionState = AiAssetDecisionState.CONFIRMED,
    ): ProjectAiAssetDecision = ProjectAiAssetDecision(
        projectId = projectId,
        identityKey = asset.decisionIdentityKey(),
        relativePath = asset.decisionRelativePath(),
        state = state,
        assetKind = asset.kind,
        runId = runId,
        assetId = asset.id,
        updatedAt = Instant.parse("2026-07-28T00:00:00Z"),
    )
}
