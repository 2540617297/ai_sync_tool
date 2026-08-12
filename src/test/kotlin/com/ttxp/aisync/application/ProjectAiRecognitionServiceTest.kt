package com.ttxp.aisync.application

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiAssetDecisionState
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
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import com.ttxp.aisync.domain.isEffectiveFromStandardScan
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.database.SqliteAiRecognitionRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证项目重复识别会建立新批次，同时保留上一批次的人工分类和逻辑资产身份。 */
class ProjectAiRecognitionServiceTest {
    /**
     * 两个 Skill 引用同一共享目录时允许分批冻结不同版本。
     *
     * first 在共享目录 v1 时导入；目录变为 v2 后，second 的旧扫描条目必须阻断导入，但用户只更新
     * second 的引用即可形成新候选，first 不被迫同时重扫或升级。两个中央工作目录最终分别保留
     * v1/v2，证明同步阶段不依赖项目共享目录的当前状态。
     */
    @Test
    fun `shared directory can be versioned independently by skills imported in phases`() {
        val temp = Files.createTempDirectory("project-ai-recognition-shared-directory-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val firstRoot = Files.createDirectories(projectRoot.resolve("company/first"))
            val secondRoot = Files.createDirectories(projectRoot.resolve("company/second"))
            val sharedRoot = Files.createDirectories(projectRoot.resolve("shared/review-kit/nested"))
            Files.writeString(firstRoot.resolve("SKILL.md"), "---\nname: first\n---\n# First")
            Files.writeString(secondRoot.resolve("SKILL.md"), "---\nname: second\n---\n# Second")
            val sharedGuide = sharedRoot.resolve("guide.md")
            Files.writeString(sharedGuide, "shared-v1")
            Files.writeString(sharedRoot.resolve("schema.json"), "{\"version\":1}")
            Files.createDirectories(projectRoot.resolve("shared/review-kit/build"))
            Files.writeString(projectRoot.resolve("shared/review-kit/build/generated.txt"), "ignored")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val recognitionService = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            var draft = recognitionService.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null).draft
            val first = draft.assets.single { asset -> asset.rootRelativePath == "company/first" }
            val second = draft.assets.single { asset -> asset.rootRelativePath == "company/second" }
            draft = recognitionService.updateAssetKind(draft.id, first.id, RecognizedAssetKind.SKILL)
            draft = recognitionService.confirmAsset(draft.id, first.id)
            draft = recognitionService.updateAssetKind(draft.id, second.id, RecognizedAssetKind.SKILL)
            draft = recognitionService.confirmAsset(draft.id, second.id)
            draft = recognitionService.upsertSkillExternalDependency(
                runId = draft.id,
                assetId = first.id,
                sourceRelativePath = "shared/review-kit",
                role = RecognitionPathRole.REFERENCE,
                inclusionMode = SkillDependencyInclusionMode.VENDOR_INTO_SKILL,
                targetRelativePath = "references/review-kit",
            )
            draft = recognitionService.upsertSkillExternalDependency(
                runId = draft.id,
                assetId = second.id,
                sourceRelativePath = "shared/review-kit",
                role = RecognitionPathRole.REFERENCE,
                inclusionMode = SkillDependencyInclusionMode.VENDOR_INTO_SKILL,
                targetRelativePath = "references/review-kit",
            )
            assertTrue(
                draft.assets
                    .filter { asset -> asset.id == first.id || asset.id == second.id }
                    .all { asset ->
                        asset.externalDependencies.single().sourceKind == SkillDependencySourceKind.DIRECTORY
                    },
            )

            val centralRepository = SqliteCentralArtifactRepository(database)
            val centralService = CentralArtifactService(
                repository = centralRepository,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val initialOccurrences = centralRepository.listSkillOccurrences()
            val firstOccurrence = initialOccurrences.single { occurrence -> occurrence.name == "first" }
            val secondV1Occurrence = initialOccurrences.single { occurrence -> occurrence.name == "second" }
            val firstImport = centralService.importLocalSkill(firstOccurrence)
            val firstWorkingPath = assertNotNull(firstImport.artifact.workingPath)
            assertEquals(
                "shared-v1",
                Files.readString(firstWorkingPath.resolve("references/review-kit/nested/guide.md")),
            )
            assertFalse(Files.exists(firstWorkingPath.resolve("references/review-kit/build")))

            Files.writeString(sharedGuide, "shared-v2")
            val staleError = assertFailsWith<IllegalStateException> {
                centralService.importLocalSkill(secondV1Occurrence)
            }
            assertTrue(staleError.message.orEmpty().contains("重新确认"))

            draft = recognitionService.upsertSkillExternalDependency(
                runId = draft.id,
                assetId = second.id,
                sourceRelativePath = "shared/review-kit",
                role = RecognitionPathRole.REFERENCE,
                inclusionMode = SkillDependencyInclusionMode.VENDOR_INTO_SKILL,
                targetRelativePath = "references/review-kit",
            )
            val secondV2Occurrence = centralRepository.listSkillOccurrences()
                .single { occurrence -> occurrence.name == "second" }
            val secondImport = centralService.importLocalSkill(secondV2Occurrence)
            val secondWorkingPath = assertNotNull(secondImport.artifact.workingPath)

            assertEquals(
                "shared-v1",
                Files.readString(firstWorkingPath.resolve("references/review-kit/nested/guide.md")),
            )
            assertEquals(
                "shared-v2",
                Files.readString(secondWorkingPath.resolve("references/review-kit/nested/guide.md")),
            )
            assertFalse(Files.exists(firstRoot.resolve("references/review-kit")))
            assertFalse(Files.exists(secondRoot.resolve("references/review-kit")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 端到端验证“普通额外文件随 Skill 发布”的完整协议。
     *
     * 用户选择项目根内、Skill 根外的 txt 文件后，识别层只持久化引用和虚拟 Hash，不得修改项目；
     * 中央导入再在 registry staging 物化该文件，最终工作目录与不可变 rN 都必须自包含。这样多个
     * Skill 即使分批导入/同步，也各自使用已经冻结的中央 Revision，不依赖共享目录当时的现场状态。
     */
    @Test
    fun `vendors generic external file into central skill without changing project`() {
        val temp = Files.createTempDirectory("project-ai-recognition-external-resource-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val skillRoot = Files.createDirectories(projectRoot.resolve("company/reviewer"))
            val externalFile = projectRoot.resolve("shared/templates/review.txt")
            Files.createDirectories(externalFile.parent)
            Files.writeString(skillRoot.resolve("SKILL.md"), "---\nname: reviewer\n---\n# Reviewer")
            Files.writeString(externalFile, "review template v1")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val recognitionService = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val prepared = recognitionService.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val skill = prepared.draft.assets.single { asset -> asset.rootRelativePath == "company/reviewer" }
            val confirmed = recognitionService.updateAssetKind(
                prepared.draft.id,
                skill.id,
                RecognizedAssetKind.SKILL,
            )
            recognitionService.confirmAsset(confirmed.id, skill.id)

            val updated = recognitionService.upsertSkillExternalDependency(
                runId = confirmed.id,
                assetId = skill.id,
                sourceRelativePath = "shared/templates/review.txt",
                role = RecognitionPathRole.RESOURCE,
                inclusionMode = SkillDependencyInclusionMode.VENDOR_INTO_SKILL,
                targetRelativePath = "resources/review.txt",
            )
            val updatedSkill = updated.assets.single { asset -> asset.id == skill.id }
            val occurrence = SqliteCentralArtifactRepository(database).listSkillOccurrences().single()
            val expectedPackagedHash = FileHasher().hashDirectoryWithExternalFiles(
                skillRoot,
                mapOf("resources/review.txt" to externalFile),
            )

            assertEquals(1, updatedSkill.externalDependencies.size)
            assertEquals(expectedPackagedHash, occurrence.checksum)
            assertFalse(Files.exists(skillRoot.resolve("resources/review.txt")))

            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = centralService.importLocalSkill(occurrence)
            val workingPath = assertNotNull(imported.artifact.workingPath)

            assertEquals("review template v1", Files.readString(workingPath.resolve("resources/review.txt")))
            assertEquals(
                "review template v1",
                Files.readString(imported.revision.storagePath.resolve("resources/review.txt")),
            )
            assertEquals(expectedPackagedHash, imported.revision.contentHash)
            assertFalse(Files.exists(skillRoot.resolve("resources/review.txt")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 第二次扫描相同 wiki 路径不得触发资产主键冲突，人工修改不能被目录启发式覆盖；返回给 UI
     * 的物理树还必须引用恢复后的稳定 UUID，否则点击右侧资产时左侧路径无法匹配并显示高亮。
     */
    @Test
    fun `repeated recognition preserves user override without primary key conflict`() {
        val temp = Files.createTempDirectory("project-ai-recognition-repeat-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("wiki"))
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val service = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = SqliteAiRecognitionRepository(database),
            )

            val first = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val wiki = first.draft.assets.single { it.rootRelativePath == "wiki" }
            service.updateAssetKind(first.draft.id, wiki.id, RecognizedAssetKind.RULE)

            val second = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val rescannedWiki = second.draft.assets.single { it.rootRelativePath == "wiki" }

            assertNotEquals(first.draft.id, second.draft.id)
            assertEquals(wiki.id, rescannedWiki.id)
            assertEquals(RecognizedAssetKind.RULE, rescannedWiki.kind)
            assertEquals(
                setOf(rescannedWiki.id),
                second.pathEntries.single { entry -> entry.relativePath == "wiki" }.assetIds,
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 普通文件没有目录启发式候选时，用户在增强识别树上添加的标签仍须跨刷新和 AI 前置扫描保留。
     *
     * 该场景保护“AI 只是当前人工草稿的增强步骤”：再次准备草稿不能因为规则扫描没命中该文件，
     * 就丢失用户刚建立的资产 UUID、类型和 USER 来源。
     */
    @Test
    fun `precise recognition preserves manually tagged ordinary path across refresh`() {
        val temp = Files.createTempDirectory("project-precise-manual-path-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("misc"))
            Files.writeString(projectRoot.resolve("misc/company-notes.txt"), "internal notes")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val service = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = SqliteAiRecognitionRepository(database),
            )

            val first = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            assertFalse(first.draft.assets.any { asset ->
                asset.members.any { it.relativePath == "misc/company-notes.txt" }
            })
            val tagged = service.setPathKind(
                first.draft.id,
                "misc/company-notes.txt",
                RecognizedAssetKind.KNOWLEDGE,
            ).assets.single { asset ->
                asset.members.any { it.relativePath == "misc/company-notes.txt" }
            }

            val refreshed = service.prepareDraft(project.id, AiAccessMode.DIRECT_SOURCE_READ, ToolType.CODEX)
            val preserved = refreshed.draft.assets.single { asset ->
                asset.members.any { it.relativePath == "misc/company-notes.txt" }
            }
            assertEquals(tagged.id, preserved.id)
            assertEquals(RecognizedAssetKind.KNOWLEDGE, preserved.kind)
            assertEquals(RecognitionSource.USER, preserved.source)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** AI 即使返回 Skill 下独立 AGENT，合并前也应把其元数据成员归入 Skill 并移除伪资产。 */
    @Test
    fun `merging ai result folds skill agents metadata into parent skill`() {
        val temp = Files.createTempDirectory("project-ai-recognition-skill-normalize-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("skills/reviewer/agents"))
            Files.writeString(projectRoot.resolve("skills/reviewer/SKILL.md"), "# Reviewer")
            Files.writeString(projectRoot.resolve("skills/reviewer/agents/openai.yaml"), "name: Reviewer")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = recognitionRepository,
            )
            val prepared = service.prepareDraft(project.id, AiAccessMode.DIRECT_SOURCE_READ, ToolType.CODEX)
            val aiSkill = recognizedAsset("skills/reviewer", RecognizedAssetKind.SKILL, "skills/reviewer/SKILL.md")
            val falseAgent = recognizedAsset("skills/reviewer/agents", RecognizedAssetKind.AGENT, "skills/reviewer/agents/openai.yaml")
            val falseRootAgent = recognizedAsset("skills/reviewer", RecognizedAssetKind.AGENT, "skills/reviewer/SKILL.md")

            val merged = service.mergeAiResult(
                prepared.draft.id,
                listOf(aiSkill, falseAgent, falseRootAgent),
                ToolType.CODEX,
                "test",
                prepared.draft.projectFingerprint,
            )

            assertFalse(merged.assets.any { it.kind == RecognizedAssetKind.AGENT && it.rootRelativePath == "skills/reviewer/agents" })
            assertFalse(merged.assets.any { it.kind == RecognizedAssetKind.AGENT && it.rootRelativePath == "skills/reviewer" })
            assertTrue(
                merged.assets.single { it.kind == RecognizedAssetKind.SKILL && it.rootRelativePath == "skills/reviewer" }
                    .members.any { it.relativePath == "skills/reviewer/agents/openai.yaml" },
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 标准扫描已发现的 Skill 即使被 AI 再次返回，也只能合并为同一个“已生效”资产，不能重复确认
     * 或从增强识别中移除。旧版本已经留下的 IGNORED 决策也不得继续隐藏当前标准扫描事实。
     */
    @Test
    fun `standard asset is effective and cannot be removed from enhanced recognition`() {
        val temp = Files.createTempDirectory("project-ai-recognition-standard-effective-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val skillRoot = Files.createDirectories(projectRoot.resolve(".codex/skills/review"))
            Files.writeString(skillRoot.resolve("SKILL.md"), "# Review")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = recognitionRepository,
            )

            val prepared = service.prepareDraft(project.id, AiAccessMode.DIRECT_SOURCE_READ, ToolType.CODEX)
            val deterministic = prepared.draft.assets.single {
                it.kind == RecognizedAssetKind.SKILL && it.rootRelativePath == ".codex/skills/review"
            }
            assertTrue(deterministic.isEffectiveFromStandardScan())
            assertFalse(deterministic.userConfirmed)
            assertTrue(
                assertNotNull(projectRepository.getCachedScanResult(project.id)).artifacts.any { artifact ->
                    artifact.path.toAbsolutePath().normalize() == skillRoot.toAbsolutePath().normalize()
                },
            )

            val merged = service.mergeAiResult(
                prepared.draft.id,
                listOf(recognizedAsset(".codex/skills/review", RecognizedAssetKind.SKILL, ".codex/skills/review/SKILL.md")),
                ToolType.CODEX,
                "test",
                prepared.draft.projectFingerprint,
            )
            val effective = merged.assets.single {
                it.kind == RecognizedAssetKind.SKILL && it.rootRelativePath == ".codex/skills/review"
            }
            assertTrue(effective.isEffectiveFromStandardScan())
            assertFailsWith<IllegalArgumentException> {
                service.confirmAsset(merged.id, effective.id)
            }
            assertFailsWith<IllegalArgumentException> {
                service.removeAsset(merged.id, effective.id)
            }

            /*
             * 模拟升级前“移除 AI 标签”写入的历史决定。新版本必须让当前标准扫描结论优先，不能
             * 因数据库中残留的旧决策让增强识别目录树和资产组缺少真实 Skill。
             */
            recognitionRepository.saveDraftWithDecision(
                merged,
                ProjectAiAssetDecision(
                    projectId = project.id,
                    identityKey = "path:.codex/skills/review",
                    relativePath = ".codex/skills/review",
                    state = AiAssetDecisionState.IGNORED,
                    assetKind = effective.kind,
                    runId = merged.id,
                    assetId = effective.id,
                    updatedAt = Instant.now(),
                ),
            )
            val rescanned = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            assertTrue(rescanned.draft.assets.any { it.rootRelativePath == ".codex/skills/review" })
            assertTrue(
                assertNotNull(projectRepository.getCachedScanResult(project.id)).artifacts.any { artifact ->
                    artifact.path.toAbsolutePath().normalize() == skillRoot.toAbsolutePath().normalize()
                },
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * AI 即使沿用旧协议返回独立 RUNTIME_STATE，服务层也必须丢弃该资产；同一个
     * runtime-state.json 已作为 Skill 参考资料成员存在时，应继续跟随 Skill。
     */
    @Test
    fun `merging ai result removes legacy runtime state asset and keeps file in skill`() {
        val temp = Files.createTempDirectory("project-ai-recognition-ownership-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("global/skills/db-query/references"))
            Files.writeString(projectRoot.resolve("global/skills/db-query/SKILL.md"), "# DB query")
            val statePath = "global/skills/db-query/references/runtime-state.json"
            Files.writeString(projectRoot.resolve(statePath), "{}")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = recognitionRepository,
            )
            val prepared = service.prepareDraft(project.id, AiAccessMode.DIRECT_SOURCE_READ, ToolType.CODEX)
            val aiSkill = RecognizedAsset(
                id = "ai-skill",
                name = "db-query",
                kind = RecognizedAssetKind.SKILL,
                rootRelativePath = "global/skills/db-query",
                members = listOf(
                    RecognizedAssetMember("global/skills/db-query", RecognitionPathRole.ROOT),
                    RecognizedAssetMember("global/skills/db-query/SKILL.md", RecognitionPathRole.ENTRY, entryPoint = true),
                    RecognizedAssetMember(statePath, RecognitionPathRole.REFERENCE),
                ),
                source = RecognitionSource.AI_CODEX,
                confidence = 1.0,
            )
            val runtimeState = RecognizedAsset(
                id = "ai-runtime-state",
                name = "runtime-state.json",
                kind = RecognizedAssetKind.RUNTIME_STATE,
                rootRelativePath = statePath,
                members = listOf(RecognizedAssetMember(statePath, RecognitionPathRole.LOCAL_STATE, entryPoint = true)),
                source = RecognitionSource.AI_CODEX,
                confidence = 0.9,
            )
            /*
             * 模拟旧版本移除独立运行状态标签留下的文件级决定。该路径现在是 Skill 普通成员，
             * 历史决定不得通过成员路径匹配把整个 Skill 从新草稿中抑制。
             */
            recognitionRepository.saveDraftWithDecision(
                prepared.draft,
                ProjectAiAssetDecision(
                    projectId = project.id,
                    identityKey = "path:${statePath.lowercase()}",
                    relativePath = statePath,
                    state = AiAssetDecisionState.IGNORED,
                    assetKind = RecognizedAssetKind.RUNTIME_STATE,
                    runId = prepared.draft.id,
                    assetId = runtimeState.id,
                    updatedAt = Instant.now(),
                ),
            )

            val merged = service.mergeAiResult(
                prepared.draft.id,
                listOf(aiSkill, runtimeState),
                ToolType.CODEX,
                "test",
                prepared.draft.projectFingerprint,
            )
            val mergedSkill = merged.assets.single {
                it.kind == RecognizedAssetKind.SKILL && it.rootRelativePath == "global/skills/db-query"
            }

            assertFalse(merged.assets.any { it.kind == RecognizedAssetKind.RUNTIME_STATE })
            assertTrue(
                mergedSkill.members.any { member ->
                    member.relativePath == statePath && member.role == RecognitionPathRole.REFERENCE
                },
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 用户确认是类型权威：确认动作本身应生成 Skill 项目副本，不要求再点击一次归集按钮。 */
    @Test
    fun `promotes confirmed unconventional skill without standard scan match`() {
        val temp = Files.createTempDirectory("project-ai-recognition-promote-skill-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val skillRoot = Files.createDirectories(projectRoot.resolve("company-assets/reviewer"))
            Files.writeString(skillRoot.resolve("SKILL.md"), "---\nname: company-reviewer\n---\n# Reviewer")
            Files.createDirectories(skillRoot.resolve("scripts"))
            Files.writeString(skillRoot.resolve("scripts/check.ps1"), "Write-Output ok")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val asset = RecognizedAsset(
                id = "confirmed-skill",
                name = "人工确认名称",
                kind = RecognizedAssetKind.SKILL,
                rootRelativePath = "company-assets/reviewer",
                members = listOf(
                    RecognizedAssetMember("company-assets/reviewer", RecognitionPathRole.ROOT, entryPoint = true),
                    RecognizedAssetMember("company-assets/reviewer/SKILL.md", RecognitionPathRole.ENTRY),
                    RecognizedAssetMember("company-assets/reviewer/scripts/check.ps1", RecognitionPathRole.SCRIPT),
                ),
                supportedTools = setOf(ToolType.CODEX),
                source = RecognitionSource.USER,
                confidence = 1.0,
            )
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            recognitionRepository.saveDraft(confirmedDraft(project.id, asset, service.currentFingerprint(project.id)))

            val confirmed = service.confirmDraft("confirmed-run")
            val cached = projectRepository.getCachedScanResult(project.id)
            val promoted = assertNotNull(cached).artifacts.single { it.metadata["ai.assetId"] == asset.id }

            assertEquals(RecognitionRunStatus.CONFIRMED, confirmed.status)
            assertEquals("company-reviewer", promoted.name)
            assertEquals(skillRoot.toAbsolutePath().normalize(), promoted.path)
            assertEquals("true", promoted.metadata["ai.confirmed"])
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 一次确认应同时把三类受支持资产写入项目发现，普通项目刷新后也必须按实时现场重新叠加。
     */
    @Test
    fun `confirmation automatically aggregates skill mcp and rule and survives refresh`() {
        val temp = Files.createTempDirectory("project-ai-recognition-auto-aggregate-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val skillRoot = Files.createDirectories(projectRoot.resolve("company-assets/reviewer"))
            Files.writeString(skillRoot.resolve("SKILL.md"), "---\nname: company-reviewer\n---\n# Reviewer")
            val mcpFile = projectRoot.resolve("company-assets/company-mcp.json")
            Files.writeString(mcpFile, """{"mcpServers":{"company-db":{"command":"node","args":["server.js"]}}}""")
            val ruleFile = projectRoot.resolve("company-assets/company-rule.md")
            Files.writeString(ruleFile, "# Company Rule")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val assets = listOf(
                RecognizedAsset(
                    id = "auto-skill",
                    name = "company-reviewer",
                    kind = RecognizedAssetKind.SKILL,
                    rootRelativePath = "company-assets/reviewer",
                    members = listOf(
                        RecognizedAssetMember("company-assets/reviewer", RecognitionPathRole.ROOT, entryPoint = true),
                        RecognizedAssetMember("company-assets/reviewer/SKILL.md", RecognitionPathRole.ENTRY),
                    ),
                    supportedTools = setOf(ToolType.CODEX),
                    source = RecognitionSource.USER,
                    confidence = 1.0,
                ),
                RecognizedAsset(
                    id = "auto-mcp",
                    name = "company-mcp",
                    kind = RecognizedAssetKind.MCP_CONFIG,
                    rootRelativePath = "company-assets/company-mcp.json",
                    members = listOf(
                        RecognizedAssetMember("company-assets/company-mcp.json", RecognitionPathRole.CONFIG, entryPoint = true),
                    ),
                    supportedTools = setOf(ToolType.CURSOR),
                    source = RecognitionSource.USER,
                    confidence = 1.0,
                ),
                RecognizedAsset(
                    id = "auto-rule",
                    name = "company-rule",
                    kind = RecognizedAssetKind.RULE,
                    rootRelativePath = "company-assets/company-rule.md",
                    members = listOf(
                        RecognizedAssetMember("company-assets/company-rule.md", RecognitionPathRole.ENTRY, entryPoint = true),
                    ),
                    supportedTools = setOf(ToolType.CODEX),
                    source = RecognitionSource.USER,
                    confidence = 1.0,
                ),
            )
            val now = Instant.parse("2026-07-26T00:00:00Z")
            recognitionRepository.saveDraft(
                RecognitionDraft(
                    id = "auto-aggregate-run",
                    projectId = project.id,
                    projectFingerprint = service.currentFingerprint(project.id),
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = assets,
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            service.confirmDraft("auto-aggregate-run")
            val afterConfirmation = assertNotNull(projectRepository.getCachedScanResult(project.id))
            assertEquals(setOf("auto-skill", "auto-mcp", "auto-rule"), afterConfirmation.artifacts.mapNotNull { it.metadata["ai.assetId"] }.toSet())

            // 创建一轮更新但尚未确认的草稿，证明普通刷新读取的是最近正式确认结果而非简单取最新批次。
            service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val workspaceService = ProjectWorkspaceService(
                repository = projectRepository,
                confirmedAiArtifactOverlay = ConfirmedAiArtifactOverlay { projectId, scanResult ->
                    service.overlayLatestConfirmedArtifacts(projectId, scanResult)
                },
            )
            workspaceService.refreshProject(project.id)
            val afterRefresh = assertNotNull(projectRepository.getCachedScanResult(project.id))

            assertEquals(setOf("auto-skill", "auto-mcp", "auto-rule"), afterRefresh.artifacts.mapNotNull { it.metadata["ai.assetId"] }.toSet())
            assertEquals(setOf("SKILL", "MCP", "RULE"), afterRefresh.artifacts.mapTo(mutableSetOf()) { it.type.name })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 用户确认不能绕过 Skill 最低协议；缺少 SKILL.md 时必须给出可操作原因而非扫描器否决。 */
    @Test
    fun `rejects confirmed skill without descriptor with concrete reason`() {
        val temp = Files.createTempDirectory("project-ai-recognition-invalid-skill-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("company-assets/reviewer"))
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val asset = RecognizedAsset(
                id = "invalid-skill",
                name = "reviewer",
                kind = RecognizedAssetKind.SKILL,
                rootRelativePath = "company-assets/reviewer",
                members = listOf(RecognizedAssetMember("company-assets/reviewer", RecognitionPathRole.ROOT)),
                source = RecognitionSource.USER,
                confidence = 1.0,
            )
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            recognitionRepository.saveDraft(confirmedDraft(project.id, asset, service.currentFingerprint(project.id)))

            val error = assertFailsWith<IllegalArgumentException> {
                service.confirmDraft("confirmed-run")
            }

            assertTrue(error.message.orEmpty().contains("缺少普通文件 SKILL.md"))
            assertEquals(RecognitionRunStatus.REVIEW_REQUIRED, recognitionRepository.findDraft("confirmed-run")?.status)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 用户确认一个 Skill 后应立即归集该项，同时保留同批次知识库资产为可编辑草稿，不要求批量确认。
     */
    @Test
    fun `confirms and aggregates one asset while leaving other assets pending`() {
        val temp = Files.createTempDirectory("project-ai-recognition-single-confirm-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val skillRoot = Files.createDirectories(projectRoot.resolve("company/reviewer"))
            Files.writeString(skillRoot.resolve("SKILL.md"), "---\nname: reviewer\n---\n# Reviewer")
            val wikiRoot = Files.createDirectories(projectRoot.resolve("wiki"))
            Files.writeString(wikiRoot.resolve("README.md"), "# Project Wiki")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val now = Instant.parse("2026-07-27T00:00:00Z")
            recognitionRepository.saveDraft(
                RecognitionDraft(
                    id = "single-confirm-run",
                    projectId = project.id,
                    projectFingerprint = service.currentFingerprint(project.id),
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = listOf(
                        RecognizedAsset(
                            id = "skill",
                            name = "reviewer",
                            kind = RecognizedAssetKind.SKILL,
                            rootRelativePath = "company/reviewer",
                            members = listOf(
                                RecognizedAssetMember("company/reviewer", RecognitionPathRole.ROOT, entryPoint = true),
                                RecognizedAssetMember("company/reviewer/SKILL.md", RecognitionPathRole.ENTRY),
                            ),
                            supportedTools = setOf(ToolType.CODEX),
                            source = RecognitionSource.USER,
                            confidence = 1.0,
                        ),
                        RecognizedAsset(
                            id = "wiki",
                            name = "project-wiki",
                            kind = RecognizedAssetKind.KNOWLEDGE,
                            rootRelativePath = "wiki",
                            members = listOf(RecognizedAssetMember("wiki", RecognitionPathRole.ROOT)),
                            source = RecognitionSource.USER,
                            confidence = 1.0,
                        ),
                    ),
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val partial = service.confirmAsset("single-confirm-run", "skill")
            val cached = assertNotNull(projectRepository.getCachedScanResult(project.id))

            assertEquals(RecognitionRunStatus.REVIEW_REQUIRED, partial.status)
            assertTrue(partial.assets.single { it.id == "skill" }.userConfirmed)
            assertFalse(partial.assets.single { it.id == "wiki" }.userConfirmed)
            assertEquals(listOf("skill"), cached.artifacts.mapNotNull { it.metadata["ai.assetId"] })
            assertEquals("single-confirm-run", recognitionRepository.findLatestConfirmedDraft(project.id)?.id)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 用户移除未确认候选后，长期 IGNORED 必须同时拦截下一次确定性识别和 CLI 再次返回的同路径资产。
     * 该测试不删除 wiki 目录，用来证明结果消失来自人工决策而不是现场变化。
     */
    @Test
    fun `ignored asset is not rediscovered by later scan or ai merge`() {
        val temp = Files.createTempDirectory("project-ai-recognition-ignore-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("wiki"))
            Files.writeString(projectRoot.resolve("wiki/README.md"), "# Company Wiki")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val first = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val wiki = first.draft.assets.single { it.rootRelativePath == "wiki" }

            service.removeAsset(first.draft.id, wiki.id)
            val second = service.prepareDraft(project.id, AiAccessMode.DIRECT_SOURCE_READ, ToolType.CODEX)

            assertFalse(second.draft.assets.any { it.rootRelativePath == "wiki" })
            assertEquals(AiAssetDecisionState.IGNORED, recognitionRepository.findAssetDecisions(project.id).single().state)

            // 模拟 CLI 把原单根 wiki 改成跨目录组合资产并生成新 UUID；旧根仍作为成员存在时必须命中忽略。
            val aiReturnedWiki = RecognizedAsset(
                id = "regrouped-wiki",
                name = "regrouped-wiki",
                kind = RecognizedAssetKind.KNOWLEDGE,
                rootRelativePath = null,
                members = listOf(
                    RecognizedAssetMember("wiki", RecognitionPathRole.CONTENT),
                    RecognizedAssetMember("wiki/README.md", RecognitionPathRole.ENTRY, entryPoint = true),
                ),
                source = RecognitionSource.AI_CODEX,
                confidence = 1.0,
            )
            val merged = service.mergeAiResult(
                second.draft.id,
                listOf(aiReturnedWiki),
                ToolType.CODEX,
                "test",
                second.draft.projectFingerprint,
            )
            assertFalse(merged.assets.any { it.id == "regrouped-wiki" || it.members.any { member -> member.relativePath == "wiki" } })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 用户误删一个扫描器无法推断的普通文件标签后，单条恢复不仅要删除 IGNORED，还必须按记录中的
     * 原类型重建候选；否则它虽然不再被过滤，下一轮仍然无法自动出现在资产组中。
     */
    @Test
    fun `restoring ignored ordinary path recreates its previous manual label`() {
        val temp = Files.createTempDirectory("project-ai-recognition-restore-ordinary-path-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            Files.createDirectories(projectRoot.resolve("misc"))
            Files.writeString(projectRoot.resolve("misc/company-notes.txt"), "internal notes")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val prepared = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val tagged = service.setPathKind(
                prepared.draft.id,
                "misc/company-notes.txt",
                RecognizedAssetKind.KNOWLEDGE,
            ).assets.single { asset ->
                asset.members.any { member -> member.relativePath == "misc/company-notes.txt" }
            }
            service.removeAsset(prepared.draft.id, tagged.id)
            val suppressed = service.findSuppressingAssetDecisions(project.id).single()
            assertEquals(AiAssetDecisionState.IGNORED, suppressed.state)

            val restored = service.restoreSuppressingAssetDecision(project.id, suppressed.identityKey)
            val restoredAsset = restored.snapshot.draft.assets.single { asset ->
                asset.members.any { member -> member.relativePath == "misc/company-notes.txt" }
            }

            assertEquals(1, restored.restoredCount)
            assertEquals(RecognizedAssetKind.KNOWLEDGE, restoredAsset.kind)
            assertEquals(RecognitionSource.USER, restoredAsset.source)
            assertTrue(service.findSuppressingAssetDecisions(project.id).isEmpty())
            assertEquals(
                RecognizedAssetKind.KNOWLEDGE,
                restored.snapshot.pathEntries.single { it.relativePath == "misc/company-notes.txt" }.suggestedKind,
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 取消已确认 Skill 后应立即撤出项目归集，并在下一轮扫描保持撤销；用户在当前项目上重新手工
     * 标注并确认时，CONFIRMED 应显式覆盖 REVOKED，恢复正常归集。
     */
    @Test
    fun `revoked confirmed asset stays removed until user explicitly confirms again`() {
        val temp = Files.createTempDirectory("project-ai-recognition-revoke-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val skillRoot = Files.createDirectories(projectRoot.resolve("company/reviewer"))
            Files.writeString(skillRoot.resolve("SKILL.md"), "---\nname: reviewer\n---\n# Reviewer")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val prepared = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            val skill = prepared.draft.assets.single { it.rootRelativePath == "company/reviewer" }
            service.updateAssetKind(prepared.draft.id, skill.id, RecognizedAssetKind.SKILL)
            service.confirmAsset(prepared.draft.id, skill.id)
            assertTrue(
                assertNotNull(projectRepository.getCachedScanResult(project.id))
                    .artifacts.any { it.metadata["ai.assetId"] == skill.id },
            )

            val revoked = service.revokeAsset(prepared.draft.id, skill.id)
            assertFalse(revoked.assets.single { it.id == skill.id }.userConfirmed)
            assertFalse(
                assertNotNull(projectRepository.getCachedScanResult(project.id))
                    .artifacts.any { it.metadata["ai.assetId"] == skill.id },
            )
            assertEquals(AiAssetDecisionState.REVOKED, recognitionRepository.findAssetDecisions(project.id).single().state)

            val rescanned = service.prepareDraft(project.id, AiAccessMode.AI_DISABLED, null)
            assertFalse(rescanned.draft.assets.any { it.rootRelativePath == "company/reviewer" })

            val manuallyRestored = service.setPathKind(
                rescanned.draft.id,
                "company/reviewer",
                RecognizedAssetKind.SKILL,
            ).assets.single { it.rootRelativePath == "company/reviewer" }
            service.confirmAsset(rescanned.draft.id, manuallyRestored.id)

            assertEquals(AiAssetDecisionState.CONFIRMED, recognitionRepository.findAssetDecisions(project.id).single().state)
            assertTrue(
                assertNotNull(projectRepository.getCachedScanResult(project.id))
                    .artifacts.any { it.metadata["ai.assetId"] == manuallyRestored.id },
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 内容预览应列出目录内文本并返回正文，同时拒绝借相对路径读取当前资产根之外的普通项目文件。
     */
    @Test
    fun `previews asset files without allowing reads outside the asset`() {
        val temp = Files.createTempDirectory("project-ai-recognition-preview-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val assetRoot = Files.createDirectories(projectRoot.resolve("company/reviewer/references"))
            Files.writeString(projectRoot.resolve("company/reviewer/SKILL.md"), "# Reviewer 用途")
            Files.writeString(assetRoot.resolve("guide.md"), "请检查数据库脚本。")
            Files.writeString(projectRoot.resolve("unrelated.txt"), "不属于当前资产")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val service = ProjectAiRecognitionService(projectRepository, recognitionRepository)
            val now = Instant.parse("2026-07-27T00:00:00Z")
            recognitionRepository.saveDraft(
                RecognitionDraft(
                    id = "preview-run",
                    projectId = project.id,
                    projectFingerprint = service.currentFingerprint(project.id),
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = listOf(
                        RecognizedAsset(
                            id = "preview-skill",
                            name = "reviewer",
                            kind = RecognizedAssetKind.SKILL,
                            rootRelativePath = "company/reviewer",
                            members = listOf(RecognizedAssetMember("company/reviewer", RecognitionPathRole.ROOT)),
                            source = RecognitionSource.USER,
                            confidence = 1.0,
                        ),
                    ),
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val inspection = service.inspectAsset("preview-run", "preview-skill")
            val text = service.readAssetText("preview-run", "preview-skill", "company/reviewer/references/guide.md")

            assertTrue(inspection.entries.any { it.relativePath == "company/reviewer/SKILL.md" })
            assertEquals("请检查数据库脚本。", text.content)
            assertFalse(text.truncated)
            val error = assertFailsWith<IllegalArgumentException> {
                service.readAssetText("preview-run", "preview-skill", "unrelated.txt")
            }
            assertTrue(error.message.orEmpty().contains("不属于当前资产"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 目录树文件应返回应用内只读正文，文件夹仍由资源管理器打开，伪造的越界路径必须被服务拒绝。 */
    @Test
    fun `previews recognition tree files and opens folders within project boundary`() {
        val temp = Files.createTempDirectory("project-ai-recognition-tree-open-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val rulesRoot = Files.createDirectories(projectRoot.resolve("rules"))
            Files.writeString(rulesRoot.resolve("company.md"), "# Company Rule")
            Files.writeString(temp.resolve("outside.md"), "# Outside")
            val projectRepository = SqliteProjectRepository(database)
            val project = projectRepository.upsertProject(
                WorkspaceProjectCandidate("project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val recognitionRepository = SqliteAiRecognitionRepository(database)
            val openedFolders = mutableListOf<java.nio.file.Path>()
            val service = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = recognitionRepository,
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )
            val now = Instant.parse("2026-07-28T00:00:00Z")
            recognitionRepository.saveDraft(
                RecognitionDraft(
                    id = "tree-open-run",
                    projectId = project.id,
                    projectFingerprint = service.currentFingerprint(project.id),
                    status = RecognitionRunStatus.REVIEW_REQUIRED,
                    accessMode = AiAccessMode.AI_DISABLED,
                    cliTool = null,
                    cliVersion = null,
                    assets = listOf(
                        RecognizedAsset(
                            id = "rule",
                            name = "company-rule",
                            kind = RecognizedAssetKind.RULE,
                            rootRelativePath = "rules/company.md",
                            members = listOf(RecognizedAssetMember("rules/company.md", RecognitionPathRole.ENTRY)),
                            source = RecognitionSource.USER,
                            confidence = 1.0,
                        ),
                    ),
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val preview = service.readRecognitionText("tree-open-run", "rules/company.md")
            assertEquals(rulesRoot.toAbsolutePath().normalize(), service.openRecognitionFolder("tree-open-run", "rules"))
            assertEquals("# Company Rule", preview.content)
            assertFalse(preview.truncated)
            assertEquals(listOf(rulesRoot.toAbsolutePath().normalize()), openedFolders)
            assertFailsWith<IllegalArgumentException> {
                service.readRecognitionText("tree-open-run", "../outside.md")
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建待仓储执行正式确认的单资产草稿，避免测试绕过真实 user_confirmed 状态转换。 */
    private fun confirmedDraft(projectId: String, asset: RecognizedAsset, projectFingerprint: String): RecognitionDraft {
        val now = Instant.parse("2026-07-26T00:00:00Z")
        return RecognitionDraft(
            id = "confirmed-run",
            projectId = projectId,
            projectFingerprint = projectFingerprint,
            status = RecognitionRunStatus.REVIEW_REQUIRED,
            accessMode = AiAccessMode.AI_DISABLED,
            cliTool = null,
            cliVersion = null,
            assets = listOf(asset),
            createdAt = now,
            updatedAt = now,
        )
    }

    /** 构造仅供合并协议测试使用的 AI 资产；成员路径均由测试夹具预先创建。 */
    private fun recognizedAsset(root: String, kind: RecognizedAssetKind, entry: String): RecognizedAsset = RecognizedAsset(
        id = java.util.UUID.randomUUID().toString(),
        name = root.substringAfterLast('/'),
        kind = kind,
        rootRelativePath = root,
        members = listOf(
            RecognizedAssetMember(root, RecognitionPathRole.ROOT),
            RecognizedAssetMember(entry, RecognitionPathRole.ENTRY, entryPoint = true),
        ),
        source = RecognitionSource.AI_CODEX,
        confidence = 1.0,
    )
}
