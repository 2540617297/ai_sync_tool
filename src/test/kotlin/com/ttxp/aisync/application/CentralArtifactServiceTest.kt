package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredRuleLibraryState
import com.ttxp.aisync.domain.DiscoveredMcpLibraryState
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource
import com.ttxp.aisync.domain.RevisionStatus
import com.ttxp.aisync.domain.SkillComparisonState
import com.ttxp.aisync.domain.SkillCentralImportConfirmationRequired
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.UserEnvironmentVariableStore
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.UpsertSubscriptionCommand
import java.nio.file.Files
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CentralArtifactServiceTest {
    /**
     * 场景：用户通过制品库“导入 ZIP”选择一个根级包含 `SKILL.md` 的压缩包。
     *
     * 预期：`SKILL.md.name` 成为 Skill 名称并决定中央工作目录，ZIP 文件名只作为缺失 name 时的
     * 回退；源 ZIP 保持原样，重复导入相同包不会制造新版本。
     */
    @Test
    fun `imports a selected skill zip into central artifacts`() {
        val temp = Files.createTempDirectory("ai-sync-zip-skill-import-test")
        try {
            val zip = temp.resolve("release-review.zip")
            val content = skillContent("portable-release-review", "imported from zip")
            ZipOutputStream(Files.newOutputStream(zip), StandardCharsets.UTF_8).use { output ->
                output.putNextEntry(ZipEntry("SKILL.md"))
                output.write(content.toByteArray(StandardCharsets.UTF_8))
                output.closeEntry()
            }
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val first = service.importSkillZip(zip)
            assertEquals("portable-release-review", first.artifact.name)
            val firstWorkingPath = assertNotNull(first.artifact.workingPath)
            assertEquals("portable-release-review", firstWorkingPath.fileName.toString())
            assertEquals(ArtifactImportChange.CREATED_REVISION, first.change)
            assertEquals(content, Files.readString(firstWorkingPath.resolve("SKILL.md")))
            assertTrue(Files.exists(zip), "ZIP 导入不能移动或删除用户选择的源文件")

            val duplicate = service.importSkillZip(zip)
            assertEquals(ArtifactImportChange.NO_CHANGE, duplicate.change)
            assertEquals(1, service.listRevisions(first.artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户从系统目录选择器选中一个不属于项目缓存或标准用户目录的普通 Skill 根。
     *
     * 预期：应用服务使用 `SKILL.md.name` 而非下载目录名创建中央平铺工作目录和 r1，重复导入不
     * 增版；来源内容变化后必须先返回零写入 Diff 确认，确认绑定的来源 Hash 漂移后失效，使用最新
     * 确认才创建 r2，同时原目录和文件保持原位且不被中央流程反向修改。
     */
    @Test
    fun `imports a selected skill directory directly into central artifacts`() {
        val temp = Files.createTempDirectory("ai-sync-direct-skill-import-test")
        try {
            val source = Files.createDirectories(temp.resolve("downloads/code-review"))
            val sourceFile = source.resolve("SKILL.md")
            val firstContent = skillContent("portable-code-review", "first selected version")
            Files.writeString(sourceFile, firstContent)
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val first = service.importSkillDirectory(source)
            assertEquals(ArtifactImportChange.CREATED_REVISION, first.change)
            assertEquals("portable-code-review", first.artifact.name)
            val firstWorkingPath = assertNotNull(first.artifact.workingPath)
            assertEquals("portable-code-review", firstWorkingPath.fileName.toString())
            assertEquals(1L, first.revision.catalogRevision)
            assertEquals(firstContent, Files.readString(firstWorkingPath.resolve("SKILL.md")))
            assertEquals(firstContent, Files.readString(sourceFile), "直接导入不能修改用户选择的来源目录")

            val duplicate = service.importSkillDirectory(source)
            assertEquals(ArtifactImportChange.NO_CHANGE, duplicate.change)
            assertEquals(1, service.listRevisions(first.artifact.id).size)

            var secondContent = skillContent("portable-code-review", "second selected version")
            Files.writeString(sourceFile, secondContent)
            val confirmation = assertFailsWith<SkillCentralImportConfirmationRequired> {
                service.importSkillDirectory(source)
            }
            assertEquals(1, service.listRevisions(first.artifact.id).size, "查看 Diff 前不得创建中央 Revision")
            assertTrue(confirmation.conflict.files.any { it.relativePath == "SKILL.md" })
            secondContent = skillContent("portable-code-review", "changed after confirmation")
            Files.writeString(sourceFile, secondContent)
            val refreshedConfirmation = assertFailsWith<SkillCentralImportConfirmationRequired> {
                service.importSkillDirectory(source, confirmation.conflict.approval())
            }
            assertEquals(1, service.listRevisions(first.artifact.id).size, "来源漂移后旧确认不得产生写入")
            val second = service.importSkillDirectory(source, refreshedConfirmation.conflict.approval())
            assertEquals(ArtifactImportChange.CREATED_REVISION, second.change)
            assertEquals(2L, second.revision.catalogRevision)
            assertEquals(secondContent, Files.readString(assertNotNull(second.artifact.workingPath).resolve("SKILL.md")))
            assertEquals(secondContent, Files.readString(sourceFile), "更新中央版本后来源目录也必须保持原样")
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户环境扫描到一个位于当前用户目录内的普通 Skill，随后用户选择导入中央制品库。
     *
     * 预期：首次导入创建中央 r1 和平铺工作目录，重复导入不增版；扫描后来源变化会被实时 Hash
     * 阻断，用户级源目录始终不被修改。越过扫描用户主目录的伪造来源必须在复制前拒绝。
     */
    @Test
    fun `imports a scanned user skill without treating it as a project`() {
        val temp = Files.createTempDirectory("ai-sync-user-skill-import-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val source = Files.createDirectories(userHome.resolve(".codex/skills/review"))
            val skillFile = source.resolve("SKILL.md")
            val originalContent = skillContent("review", "user source")
            Files.writeString(skillFile, originalContent)
            val hasher = FileHasher()
            val scanned = UserConfigurationArtifact(
                name = "review",
                type = ArtifactType.SKILL,
                tools = setOf(ToolType.CODEX),
                path = source,
                contentFingerprint = hasher.hash(source),
                recognitionReason = "测试用户级 Skill",
            )
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val first = service.importUserSkill(scanned, userHome)
            assertEquals(ArtifactImportChange.CREATED_REVISION, first.change)
            assertEquals(1L, first.revision.catalogRevision)
            assertEquals(originalContent, Files.readString(assertNotNull(first.artifact.workingPath).resolve("SKILL.md")))
            assertEquals(originalContent, Files.readString(skillFile), "中央导入不能修改用户级 Skill")

            val duplicate = service.importUserSkill(scanned, userHome)
            assertEquals(ArtifactImportChange.NO_CHANGE, duplicate.change)
            assertEquals(1, service.listRevisions(first.artifact.id).size)

            Files.writeString(skillFile, skillContent("review", "changed after scan"))
            val stale = assertFailsWith<IllegalStateException> {
                service.importUserSkill(scanned, userHome)
            }
            assertTrue(stale.message.orEmpty().contains("重新扫描"))
            assertEquals(1, service.listRevisions(first.artifact.id).size)

            val outside = scanned.copy(
                path = Files.createDirectories(temp.resolve("outside/review")).also { directory ->
                    Files.writeString(directory.resolve("SKILL.md"), originalContent)
                },
            )
            val boundary = assertFailsWith<IllegalArgumentException> {
                service.importUserSkill(outside.copy(contentFingerprint = hasher.hash(outside.path)), userHome)
            }
            assertTrue(boundary.message.orEmpty().contains("越过当前用户目录"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户级发现从 Cursor 标准配置中识别出一个带直接 Header Token 的 HTTP MCP。
     *
     * 预期：用户明确选择该物理来源后只导入同名 Server，Literal Token 原样进入中央 canonical，
     * Revision 不伪造来源项目；用户目录内的任意其它 JSON 文件不能冒充扫描来源。
     */
    @Test
    fun `imports a scanned user mcp from its standard tool configuration`() {
        val temp = Files.createTempDirectory("ai-sync-user-mcp-import-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val sourcePath = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(sourcePath.parent)
            val sourceContent =
                """{"mcpServers":{"flux-db":{"url":"https://example.test/mcp","headers":{"X-Auth-token":"literal-token"}}}}"""
            Files.writeString(sourcePath, sourceContent)
            val scanned = UserConfigurationArtifact(
                name = "flux-db",
                type = ArtifactType.MCP,
                tools = setOf(ToolType.CURSOR),
                path = sourcePath,
                contentFingerprint = null,
                metadata = mapOf("mcp.transport" to McpTransport.HTTP.name),
                recognitionReason = "测试用户级 Cursor MCP",
            )
            val openedFolders = mutableListOf<Path>()
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )

            val imported = service.importUserMcp(scanned, userHome)
            val canonicalText = Files.readString(imported.revision.storagePath.resolve("mcp.json"))

            assertEquals(ArtifactImportChange.CREATED_REVISION, imported.change)
            assertEquals(ArtifactType.MCP, imported.artifact.type)
            assertEquals(null, imported.revision.sourceProjectId, "用户级来源不能伪造成项目依赖")
            assertEquals(sourcePath.toAbsolutePath().normalize(), imported.revision.sourcePath)
            assertTrue(canonicalText.contains("literal-token"), "用户直接填写的 Header 值必须原样保存")
            assertEquals(sourceContent, Files.readString(sourcePath), "导入中央库不能修改用户 MCP 配置")

            val userPreview = service.loadUserMcpSourcePreview(scanned, userHome)
            assertEquals("flux-db", userPreview.serverName)
            assertEquals("用户级 / Cursor", userPreview.sourceLabel)
            assertEquals(sourceContent, userPreview.content)
            assertFalse(userPreview.truncated)
            assertEquals(sourcePath.parent, service.openUserMcpSourceFolder(scanned, userHome))
            assertEquals(listOf(sourcePath.parent.toAbsolutePath().normalize()), openedFolders)
            assertTrue(
                service.compareUserMcpWithCentral(scanned, userHome).differences.isEmpty(),
                "刚导入的用户级 Server 应与中央 ACTIVE 没有结构化差异",
            )

            val changedSourceContent = sourceContent.replace("literal-token", "changed-token")
            Files.writeString(sourcePath, changedSourceContent)
            val userComparison = service.compareUserMcpWithCentral(scanned, userHome)
            val userDifferences = userComparison.differences
            assertEquals(listOf("headers.X-Auth-token"), userDifferences.map { difference -> difference.fieldPath })
            assertEquals("changed-token", userDifferences.single().beforeSummary)
            assertEquals("literal-token", userDifferences.single().afterSummary)
            assertTrue(userComparison.sourceCanonicalText.contains("changed-token"))
            assertTrue(userComparison.centralCanonicalText.contains("literal-token"))
            Files.writeString(sourcePath, sourceContent)

            /*
             * 同一用户级来源再次导入必须在中央快照写入前按 ACTIVE canonical Hash 短路；结果复用
             * 原 Revision，不能生成 r2，也不能把重复操作登记成重新激活。
             */
            val repeated = service.importUserMcp(scanned, userHome)
            assertEquals(ArtifactImportChange.NO_CHANGE, repeated.change)
            assertEquals(imported.revision.id, repeated.revision.id)
            assertEquals(1, service.listRevisions(imported.artifact.id).size)

            // 超大共享文件只返回固定上限前缀，不能把无界用户配置常驻预览窗口内存。
            Files.writeString(sourcePath, " ".repeat(512 * 1024 + 32))
            val truncated = service.loadUserMcpSourcePreview(scanned, userHome)
            assertTrue(truncated.truncated)
            assertEquals(512 * 1024, truncated.content.length)
            Files.writeString(sourcePath, sourceContent)

            val outsideStandardPath = userHome.resolve("downloads/mcp.json")
            Files.createDirectories(outsideStandardPath.parent)
            Files.writeString(outsideStandardPath, sourceContent)
            val invalid = assertFailsWith<IllegalArgumentException> {
                service.importUserMcp(scanned.copy(path = outsideStandardPath), userHome)
            }
            assertTrue(invalid.message.orEmpty().contains("标准配置入口"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `groups same-name variants and manages active revisions without duplicate hashes`() {
        val temp = Files.createTempDirectory("ai-sync-central-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val firstSkill = createProject(workspace.resolve("order-service"), "shared-review", "first")
            createProject(workspace.resolve("stock-service"), "shared-review", "second")

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            projectService.registerWorkspace(workspace, refreshAfterRegistration = true)
            val openedFolders = mutableListOf<Path>()

            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )

            val group = centralService.listSkillComparisons().single()
            assertEquals(SkillComparisonState.VARIANTS, group.state)
            assertEquals(2, group.distinctHashes.size)

            val firstOccurrence = group.occurrences.single { it.projectName == "order-service" }
            val secondOccurrence = group.occurrences.single { it.projectName == "stock-service" }

            val firstImport = centralService.importLocalSkill(firstOccurrence)
            assertEquals(ArtifactImportChange.CREATED_REVISION, firstImport.change)
            assertEquals(1, firstImport.revision.catalogRevision)
            assertTrue(Files.isRegularFile(firstImport.revision.storagePath.resolve("SKILL.md")))

            // 新布局只有一个可编辑工作目录；打开与未来应用内编辑都定位该目录，rN 历史不直接修改。
            val workingPath = assertNotNull(firstImport.artifact.workingPath)
            assertEquals(workingPath, centralService.openCentralSkillFolder(firstImport.artifact.id))
            assertEquals(workingPath, centralService.openCentralSkillSourceFolder(firstImport.artifact.id))
            assertEquals(listOf(workingPath, workingPath), openedFolders)

            val duplicateImport = centralService.importLocalSkill(firstOccurrence)
            assertEquals(ArtifactImportChange.NO_CHANGE, duplicateImport.change)
            assertEquals(1, centralService.listRevisions(firstImport.artifact.id).size)

            val secondConfirmation = assertFailsWith<SkillCentralImportConfirmationRequired> {
                centralService.importLocalSkill(secondOccurrence)
            }
            assertEquals(1, centralService.listRevisions(firstImport.artifact.id).size, "未确认时中央历史必须保持不变")
            val secondImport = centralService.importLocalSkill(secondOccurrence, secondConfirmation.conflict.approval())
            assertEquals(ArtifactImportChange.CREATED_REVISION, secondImport.change)
            assertEquals(2, secondImport.revision.catalogRevision)
            val afterSecond = centralService.listRevisions(firstImport.artifact.id)
            assertEquals(RevisionStatus.ACTIVE, afterSecond.single { it.catalogRevision == 2L }.status)
            assertEquals(RevisionStatus.SUPERSEDED, afterSecond.single { it.catalogRevision == 1L }.status)

            val reactivationConfirmation = assertFailsWith<SkillCentralImportConfirmationRequired> {
                centralService.importLocalSkill(firstOccurrence)
            }
            val reactivated = centralService.importLocalSkill(firstOccurrence, reactivationConfirmation.conflict.approval())
            assertEquals(ArtifactImportChange.REACTIVATED_REVISION, reactivated.change)
            assertEquals(1, reactivated.revision.catalogRevision)
            val finalRevisions = centralService.listRevisions(firstImport.artifact.id)
            assertEquals(2, finalRevisions.size)
            assertEquals(RevisionStatus.ACTIVE, finalRevisions.single { it.catalogRevision == 1L }.status)
            assertEquals(RevisionStatus.SUPERSEDED, finalRevisions.single { it.catalogRevision == 2L }.status)

            Files.writeString(firstSkill, skillContent("shared-review", "changed-after-scan"))
            val error = assertFailsWith<IllegalStateException> {
                centralService.importLocalSkill(firstOccurrence)
            }
            assertTrue(error.message.orEmpty().contains("刷新扫描缓存"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一个 Codex 项目同时在 `.agents/skills` 与 `.codex/skills` 保存逻辑同名、正文不同的 Skill。
     *
     * 预期：项目扫描和制品库比较保留两个可独立选择的物理副本；分别导入后仍只有一个中央 Skill，
     * 两种内容作为该制品的 r1/r2 保存，避免把“项目副本数量”错误映射成“中央制品数量”。
     */
    @Test
    fun `keeps dual-root project copies under one central skill identity`() {
        val temp = Files.createTempDirectory("ai-sync-central-dual-root-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("order-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val agentsSkill = projectRoot.resolve(".agents/skills/shared-review/SKILL.md")
            val codexSkill = projectRoot.resolve(".codex/skills/shared-review/SKILL.md")
            Files.createDirectories(agentsSkill.parent)
            Files.createDirectories(codexSkill.parent)
            Files.writeString(agentsSkill, skillContent("shared-review", "Agents copy"))
            Files.writeString(codexSkill, skillContent("shared-review", "Codex copy"))

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val registeredProject = projectService
                .registerWorkspace(workspace, refreshAfterRegistration = true)
                .projects
                .single()
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val group = centralService.listSkillComparisons().single()
            assertEquals("shared-review", group.normalizedName)
            assertEquals(2, group.occurrences.size)
            assertEquals(2, group.distinctHashes.size)
            assertEquals(
                setOf(agentsSkill.parent, codexSkill.parent),
                group.occurrences.mapTo(linkedSetOf()) { occurrence -> occurrence.path },
            )

            val agentsOccurrence = group.occurrences.single { occurrence -> occurrence.path == agentsSkill.parent }
            val codexOccurrence = group.occurrences.single { occurrence -> occurrence.path == codexSkill.parent }
            val firstImport = centralService.importLocalSkill(agentsOccurrence)
            val confirmation = assertFailsWith<SkillCentralImportConfirmationRequired> {
                centralService.importLocalSkill(codexOccurrence)
            }
            val secondImport = centralService.importLocalSkill(codexOccurrence, confirmation.conflict.approval())

            assertEquals(firstImport.artifact.id, secondImport.artifact.id)
            assertEquals(1, centralService.listLocalArtifacts().count { artifact ->
                artifact.type == ArtifactType.SKILL && artifact.normalizedName == "shared-review"
            })
            assertEquals(2, centralService.listRevisions(firstImport.artifact.id).size)

            // 刷新缓存采用整项目替换语义；删除一个物理副本后，该路径必须从项目发现结果消失，
            // 但用户已经明确导入的中央制品及其历史 Revision 不能被项目扫描反向删除。
            codexSkill.parent.toFile().deleteRecursively()
            projectService.refreshProject(registeredProject.id)
            val refreshedGroup = centralService.listSkillComparisons().single()
            assertEquals(listOf(agentsSkill.parent), refreshedGroup.occurrences.map { occurrence -> occurrence.path })
            assertEquals(1, centralService.listLocalArtifacts().count { artifact ->
                artifact.type == ArtifactType.SKILL && artifact.normalizedName == "shared-review"
            })
            assertEquals(2, centralService.listRevisions(firstImport.artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户直接把 Skill 投放到平铺中央目录，随后反复刷新、人工修改并回退内容。
     *
     * 预期：首刷建立 r1；内容未变时无论点击多少次都只报告 NO_CHANGE；真正修改才建立 r2；
     * 内容回到历史 Hash 时重新激活 r1，不创建 r3，且 r1/r2 快照始终保持各自原始内容。
     */
    @Test
    fun `refreshes manual skill only when content hash changes and reuses historical revision`() {
        val temp = Files.createTempDirectory("ai-sync-manual-skill-refresh-test")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val storage = CentralRegistryStorage(temp.resolve("registry"))
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = storage,
            )
            val workingPath = Files.createDirectories(storage.skillWorkingRoot().resolve("manual-drop-folder"))
            val skillFile = workingPath.resolve("SKILL.md")
            val firstContent = skillContent("my-manual-skill", "first")
            val secondContent = skillContent("my-manual-skill", "second")
            Files.writeString(skillFile, firstContent)
            Files.createDirectories(workingPath.resolve("scripts"))
            Files.writeString(workingPath.resolve("scripts/check.ps1"), "Write-Output 'first'")

            val firstRefresh = service.refreshLocalSkillDirectory()
            assertEquals(1, firstRefresh.scannedCount)
            assertEquals(1, firstRefresh.createdArtifactCount)
            assertEquals(1, firstRefresh.createdRevisionCount)
            assertTrue(firstRefresh.issues.isEmpty())
            val artifact = service.listLocalArtifacts().single()
            assertEquals("my-manual-skill", artifact.name)
            val firstRevision = service.listRevisions(artifact.id).single()
            assertEquals(workingPath.toAbsolutePath().normalize(), artifact.workingPath)
            assertEquals("r1", firstRevision.storagePath.fileName.toString())
            assertEquals(
                artifact.id,
                service.validateArtifactForSyncNavigation(artifact.id, ArtifactType.SKILL).id,
            )

            repeat(3) {
                val unchanged = service.refreshLocalSkillDirectory()
                assertEquals(1, unchanged.unchangedCount)
                assertEquals(0, unchanged.createdRevisionCount)
            }
            assertEquals(1, service.listRevisions(artifact.id).size)
            database.connect().use { connection ->
                connection.prepareStatement(
                    "SELECT COUNT(*) FROM artifact_activation_history WHERE artifact_id = ?",
                ).use { statement ->
                    statement.setString(1, artifact.id)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt(1), "内容未变化的刷新不能制造重复激活审计")
                    }
                }
            }

            Files.writeString(skillFile, secondContent)
            val driftError = assertFailsWith<IllegalStateException> {
                service.validateArtifactForSyncNavigation(artifact.id, ArtifactType.SKILL)
            }
            assertTrue(driftError.message.orEmpty().contains("尚未刷新"))
            val changed = service.refreshLocalSkillDirectory()
            assertEquals(1, changed.createdRevisionCount)
            val twoRevisions = service.listRevisions(artifact.id).sortedBy { it.catalogRevision }
            assertEquals(listOf(1L, 2L), twoRevisions.map { it.catalogRevision })
            assertEquals(firstContent, Files.readString(twoRevisions[0].storagePath.resolve("SKILL.md")))
            assertEquals(secondContent, Files.readString(twoRevisions[1].storagePath.resolve("SKILL.md")))

            Files.writeString(skillFile, firstContent)
            val reverted = service.refreshLocalSkillDirectory()
            assertEquals(1, reverted.reactivatedRevisionCount)
            assertEquals(0, reverted.createdRevisionCount)
            assertEquals(2, service.listRevisions(artifact.id).size)
            assertEquals(1L, service.listLocalArtifacts().single().activeCatalogRevision)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户从中央 Skill 菜单打开应用内编辑器，同时修改 `SKILL.md` 和 scripts 下的脚本；目录
     * 还包含一个二进制资源。随后外部编辑器修改同一工作目录，并尝试提交较早的旧草稿。
     * 预期：文本文件可编辑、二进制文件只读；首次保存以目录为单位更新并创建 r2，r1 保持所有旧
     * 内容；旧草稿因整个目录 Hash 已变化而被拒绝，外部新内容不会被应用覆盖。
     */
    @Test
    fun `edits central skill files with revision creation and optimistic concurrency`() {
        val temp = Files.createTempDirectory("ai-sync-central-skill-editor-test")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val storage = CentralRegistryStorage(temp.resolve("registry"))
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = storage,
            )
            val workingPath = Files.createDirectories(storage.skillWorkingRoot().resolve("editable-skill"))
            val skillFile = workingPath.resolve("SKILL.md")
            val scriptFile = Files.createDirectories(workingPath.resolve("scripts")).resolve("check.ps1")
            val binaryFile = workingPath.resolve("icon.bin")
            val firstContent = skillContent("editable-skill", "first")
            val secondContent = skillContent("editable-skill", "edited in app")
            val externalContent = skillContent("editable-skill", "edited outside")
            val firstScript = "Write-Output 'first'\n"
            val secondScript = "Write-Output 'edited in app'\n"
            Files.writeString(skillFile, firstContent)
            Files.writeString(scriptFile, firstScript)
            Files.write(binaryFile, byteArrayOf(0, 1, 2, 3))
            val imported = service.refreshLocalSkillDirectory()
            val artifact = service.listLocalArtifacts().single()
            assertEquals(1, imported.createdRevisionCount)

            val firstDraft = service.loadCentralSkillEditDraft(artifact.id)
            val firstDraftContents = firstDraft.files.mapNotNull { file ->
                file.content?.let { content -> file.relativePath to content }
            }.toMap()
            assertEquals(firstContent, firstDraftContents["SKILL.md"])
            assertEquals(firstScript, firstDraftContents["scripts/check.ps1"])
            assertEquals(false, firstDraft.files.single { it.relativePath == "icon.bin" }.editable)
            val saved = service.saveCentralSkillFiles(
                firstDraft,
                firstDraftContents + mapOf(
                    "SKILL.md" to secondContent,
                    "scripts/check.ps1" to secondScript,
                ),
            )

            assertEquals(ArtifactImportChange.CREATED_REVISION, saved.change)
            assertEquals(2L, saved.revision.catalogRevision)
            assertEquals(secondContent, Files.readString(skillFile))
            assertEquals(secondScript, Files.readString(scriptFile))
            assertTrue(Files.readAllBytes(binaryFile).contentEquals(byteArrayOf(0, 1, 2, 3)))
            val revisions = service.listRevisions(artifact.id).sortedBy { it.catalogRevision }
            assertEquals(2, revisions.size)
            assertEquals(firstContent, Files.readString(revisions[0].storagePath.resolve("SKILL.md")))
            assertEquals(firstScript, Files.readString(revisions[0].storagePath.resolve("scripts/check.ps1")))
            assertEquals(secondContent, Files.readString(revisions[1].storagePath.resolve("SKILL.md")))
            assertEquals(secondScript, Files.readString(revisions[1].storagePath.resolve("scripts/check.ps1")))

            val staleDraft = service.loadCentralSkillEditDraft(artifact.id)
            val staleContents = staleDraft.files.mapNotNull { file ->
                file.content?.let { content -> file.relativePath to content }
            }.toMap()
            Files.writeString(skillFile, externalContent)
            val concurrencyError = assertFailsWith<IllegalStateException> {
                service.saveCentralSkillFiles(staleDraft, staleContents + ("SKILL.md" to firstContent))
            }
            assertTrue(concurrencyError.message.orEmpty().contains("外部修改"))
            assertEquals(externalContent, Files.readString(skillFile))
            assertEquals(2, service.listRevisions(artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：两个中央 Skill 已完成登记，其中一个工作目录被用户从磁盘完整删除，另一个仅误删
     * `SKILL.md`、但目录和其它内容仍在；被完整删除的 Skill 还存在项目订阅。
     *
     * 预期：刷新只自动移除能够明确证明目录不存在的 Skill，历史进入回收区，SQLite 制品、Revision
     * 和订阅全部级联清理；仍存在但无效的目录只返回问题并保留原数据，避免一次编辑失误造成不可逆
     * 元数据清理。刷新不会删除或修改订阅项目中的任何文件。
     */
    @Test
    fun `refresh removes metadata for missing skill but preserves invalid existing directory`() {
        val temp = Files.createTempDirectory("ai-sync-missing-manual-skill-refresh-test")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val registryRoot = temp.resolve("registry")
            val storage = CentralRegistryStorage(registryRoot)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val service = CentralArtifactService(
                repository = centralRepository,
                storage = storage,
            )

            val removedPath = Files.createDirectories(storage.skillWorkingRoot().resolve("removed-skill"))
            Files.writeString(removedPath.resolve("SKILL.md"), skillContent("removed-skill", "first"))
            val invalidPath = Files.createDirectories(storage.skillWorkingRoot().resolve("invalid-skill"))
            Files.writeString(invalidPath.resolve("SKILL.md"), skillContent("invalid-skill", "first"))
            Files.writeString(invalidPath.resolve("notes.txt"), "保留这份仍存在的目录")
            val imported = service.refreshLocalSkillDirectory()
            assertEquals(2, imported.createdArtifactCount)
            val artifactsByName = service.listLocalArtifacts().associateBy { it.name }
            val removedArtifact = assertNotNull(artifactsByName["removed-skill"])
            val invalidArtifact = assertNotNull(artifactsByName["invalid-skill"])

            // 建立真实项目订阅，用于验证制品自动清理仍通过 SQLite 外键删除关系，不留下孤立记录。
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("demo-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val projectSkill = projectRoot.resolve(".agents/skills/project-only/SKILL.md")
            Files.createDirectories(projectSkill.parent)
            Files.writeString(projectSkill, skillContent("project-only", "project copy"))
            val project = ProjectWorkspaceService(SqliteProjectRepository(database))
                .registerWorkspace(workspace, refreshAfterRegistration = true)
                .projects
                .single()
            val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
            subscriptionRepository.upsertSubscription(
                UpsertSubscriptionCommand(
                    projectId = project.id,
                    artifactId = removedArtifact.id,
                    targetTool = ToolType.CODEX,
                    targetRelativePath = ".codex/skills/removed-skill",
                ),
            )
            assertEquals(1, subscriptionRepository.listSubscriptionViews().size)

            removedPath.toFile().deleteRecursively()
            Files.delete(invalidPath.resolve("SKILL.md"))
            val refreshed = service.refreshLocalSkillDirectory()

            assertEquals(0, refreshed.scannedCount)
            assertEquals(1, refreshed.removedArtifactCount)
            assertEquals(1, refreshed.issues.size)
            assertTrue(refreshed.issues.single().message.contains("已保留原数据"))
            assertEquals(listOf(invalidArtifact.id), service.listLocalArtifacts().map { it.id })
            assertTrue(service.listRevisions(removedArtifact.id).isEmpty())
            assertEquals(1, service.listRevisions(invalidArtifact.id).size)
            assertTrue(subscriptionRepository.listSubscriptionViews().isEmpty())
            assertTrue(Files.exists(invalidPath.resolve("notes.txt")), "刷新不得删除仍存在的无效目录内容")
            assertFalse(Files.exists(storage.skillHistoryRoot(removedArtifact.storageKey)))
            assertTrue(Files.exists(registryRoot.resolve(".trash")), "缺失 Skill 的历史必须先进入回收区")
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目 Cursor MCP 文件包含一个普通变量和一个直接 Token。
     * 预期：中央库按独立 Server 创建 MCP Revision并保留 Literal；源文件扫描后变化会阻断旧引用，
     * 刷新后 Token 值变化会产生新 Revision。
     */
    @Test
    fun `imports mcp server while preserving literal values`() {
        val temp = Files.createTempDirectory("ai-sync-central-mcp-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("mcp-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val mcpFile = projectRoot.resolve(".cursor/mcp.json")
            Files.createDirectories(mcpFile.parent)
            Files.writeString(
                mcpFile,
                """{"mcpServers":{"database":{"command":"db-mcp","env":{"MODE":"readonly","API_TOKEN":"first-secret"}}}}""",
            )

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val registered = projectService.registerWorkspace(workspace, refreshAfterRegistration = true).projects.single()
            val openedFolders = mutableListOf<Path>()
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )

            assertTrue(
                centralService.inspectMcpProjectScanCacheChanges().isEmpty(),
                "刚完成项目扫描时 MCP 配置 Hash 不应被误报为变化",
            )
            val occurrence = centralService.listMcpServerOccurrences().single()
            val projectPreview = centralService.loadProjectMcpSourcePreview(occurrence)
            assertEquals("database", projectPreview.serverName)
            assertEquals("${registered.name} / Cursor", projectPreview.sourceLabel)
            assertTrue(projectPreview.content.contains("first-secret"))
            assertFalse(projectPreview.truncated)
            assertEquals(mcpFile.parent, centralService.openProjectMcpSourceFolder(occurrence))
            assertEquals(listOf(mcpFile.parent.toAbsolutePath().normalize()), openedFolders)
            assertEquals(
                DiscoveredMcpLibraryState.NOT_IMPORTED,
                centralService.listDiscoveredMcpGroups().single().state,
            )
            val imported = centralService.importLocalMcpServer(occurrence)
            val canonicalFile = imported.revision.storagePath.resolve("mcp.json")
            val canonicalText = Files.readString(canonicalFile)

            assertEquals(ArtifactType.MCP, imported.artifact.type)
            assertTrue(imported.revision.storagePath.toString().contains("mcps"))
            assertTrue(canonicalText.contains("literal"))
            assertTrue(canonicalText.contains("API_TOKEN"))
            assertTrue(canonicalText.contains("first-secret"))
            assertEquals(
                DiscoveredMcpLibraryState.SAME_AS_CENTRAL,
                centralService.listDiscoveredMcpGroups().single().state,
            )
            assertTrue(
                centralService.compareProjectMcpWithCentral(occurrence, imported.artifact.id).differences.isEmpty(),
                "刚导入的项目 Server 应与中央 ACTIVE 没有结构化差异",
            )

            Files.writeString(
                mcpFile,
                """{"mcpServers":{"database":{"command":"db-mcp","env":{"MODE":"readonly","API_TOKEN":"second-secret"}}}}""",
            )
            val detectedChanges = centralService.inspectMcpProjectScanCacheChanges().single()
            assertEquals(registered.id, detectedChanges.projectId)
            assertEquals(listOf(mcpFile.toAbsolutePath().normalize()), detectedChanges.changedPaths)
            assertFailsWith<IllegalStateException> { centralService.importLocalMcpServer(occurrence) }
            val staleComparison = assertFailsWith<ProjectScanCacheStaleException> {
                centralService.compareProjectMcpWithCentral(occurrence, imported.artifact.id)
            }
            assertEquals(registered.id, staleComparison.projectId)
            assertEquals(registered.name, staleComparison.projectName)
            assertTrue(staleComparison.message.orEmpty().contains("刷新扫描缓存"))

            projectService.refreshProject(registered.id)
            assertTrue(
                centralService.inspectMcpProjectScanCacheChanges().isEmpty(),
                "用户确认刷新项目后，新 Hash 应成为可信扫描缓存",
            )
            val refreshedOccurrence = centralService.listMcpServerOccurrences().single()
            val comparison = centralService.compareProjectMcpWithCentral(refreshedOccurrence, imported.artifact.id)
            val differences = comparison.differences
            assertEquals(listOf("environment.API_TOKEN"), differences.map { difference -> difference.fieldPath })
            assertEquals("second-secret", differences.single().beforeSummary)
            assertEquals("first-secret", differences.single().afterSummary)
            val duplicate = centralService.importLocalMcpServer(refreshedOccurrence)
            assertEquals(ArtifactImportChange.CREATED_REVISION, duplicate.change)
            assertEquals(2, centralService.listRevisions(imported.artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一个 Cursor MCP Server 同时存在于项目和用户级标准入口，但用户级 Token 不同。
     *
     * 预期：项目右键对比实时读取两侧并只报告 Token 字段；项目文件在扫描后变化会阻断旧引用，
     * 用户来源伪造成其它工具或非标准路径也必须拒绝，且比较过程不修改任何一侧配置。
     */
    @Test
    fun `compares project mcp with matching user level server safely`() {
        val temp = Files.createTempDirectory("ai-sync-project-user-mcp-comparison-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("mcp-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val projectMcp = projectRoot.resolve(".cursor/mcp.json")
            Files.createDirectories(projectMcp.parent)
            Files.writeString(
                projectMcp,
                """{"mcpServers":{"database":{"command":"db-mcp","env":{"API_TOKEN":"project-token"}}}}""",
            )
            val userHome = Files.createDirectories(temp.resolve("user"))
            val userMcp = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(userMcp.parent)
            Files.writeString(
                userMcp,
                """{"mcpServers":{"database":{"command":"db-mcp","env":{"API_TOKEN":"user-token"}}}}""",
            )

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            projectService.registerWorkspace(workspace, refreshAfterRegistration = true)
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val occurrence = service.listMcpServerOccurrences().single()
            val userSource = UserConfigurationArtifact(
                name = "database",
                type = ArtifactType.MCP,
                tools = setOf(ToolType.CURSOR),
                path = userMcp,
                contentFingerprint = null,
                metadata = mapOf("mcp.transport" to McpTransport.STDIO.name),
                recognitionReason = "测试用户级 Cursor MCP 标准入口",
            )

            val comparison = service.compareProjectMcpWithUser(occurrence, userSource, userHome)

            assertEquals(listOf("environment.API_TOKEN"), comparison.differences.map { it.fieldPath })
            assertEquals("project-token", comparison.differences.single().beforeSummary)
            assertEquals("user-token", comparison.differences.single().afterSummary)
            assertTrue(Files.readString(projectMcp).contains("project-token"))
            assertTrue(Files.readString(userMcp).contains("user-token"))

            val imported = service.importLocalMcpServer(occurrence)
            val centralUserComparison = service.compareCentralMcpWithUser(
                centralArtifactId = imported.artifact.id,
                userSource = userSource,
                userHome = userHome,
            )
            assertEquals(
                listOf("environment.API_TOKEN"),
                centralUserComparison.differences.map { it.fieldPath },
            )
            assertEquals("project-token", centralUserComparison.differences.single().beforeSummary)
            assertEquals("user-token", centralUserComparison.differences.single().afterSummary)

            assertFailsWith<IllegalArgumentException> {
                service.compareProjectMcpWithUser(
                    occurrence,
                    userSource.copy(tools = setOf(ToolType.CODEX)),
                    userHome,
                )
            }

            Files.writeString(
                projectMcp,
                """{"mcpServers":{"database":{"command":"changed"}}}""",
            )
            assertFailsWith<IllegalStateException> {
                service.compareProjectMcpWithUser(occurrence, userSource, userHome)
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目扫描缓存中原本存在一个 MCP Server，用户从项目配置删除该 Server 后刷新项目。
     *
     * 预期：最新 SQLite 扫描缓存不再产生对应项目发现分组。该场景为制品库“项目发现”按钮每次
     * 打开前重新查询提供真实仓储回归保障，避免只能通过重启应用清除旧分组。
     */
    @Test
    fun `removes mcp discovery after project refresh replaces scan cache`() {
        val temp = Files.createTempDirectory("ai-sync-mcp-discovery-refresh-test")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("mcp-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val mcpFile = projectRoot.resolve(".cursor/mcp.json")
            Files.createDirectories(mcpFile.parent)
            Files.writeString(
                mcpFile,
                """{"mcpServers":{"filesystem":{"command":"filesystem-mcp"}}}""",
            )

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val project = projectService.registerDirectoryAsProject(projectRoot)
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            assertEquals(listOf("filesystem"), centralService.listDiscoveredMcpGroups().map { it.name })

            // 删除 Server 后显式刷新项目，replaceScanResult 必须替换而不是合并旧 MCP 缓存行。
            Files.writeString(mcpFile, """{"mcpServers":{}}""")
            projectService.refreshProject(project.id)

            assertTrue(centralService.listDiscoveredMcpGroups().isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户在 MCP 制品库手工新建 STDIO Server，随后修改参数并保存。
     * 预期：首存创建 ACTIVE Revision，编辑沿用稳定制品 ID 并创建 r2；SecretRef 只保存来源键，
     * 用户明确提供的 Literal（包括 Token 字段）按原值保存。
     */
    @Test
    fun `creates and edits managed mcp while preserving selected value modes`() {
        val temp = Files.createTempDirectory("ai-sync-managed-mcp-test")
        try {
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                mcpSecretRefInspector = McpSecretRefInspector { false },
            )
            val server = managedMcpServer()

            val created = service.saveManagedMcp(server)
            val firstItem = service.listManagedMcps().single()
            assertEquals(ArtifactImportChange.CREATED_REVISION, created.change)
            assertEquals(McpTransport.STDIO, firstItem.server?.transport)
            assertEquals(listOf("GITHUB_TOKEN"), firstItem.secretRefKeys)
            assertEquals(listOf("GITHUB_TOKEN"), firstItem.missingSecretRefKeys)
            // 该夹具把 GITHUB_TOKEN 映射为目标 API_TOKEN；Cursor/Claude 可以用占位符保留别名，
            // Codex env_vars 只能同名转发，因此管理列表必须准确排除 Codex。
            assertEquals(setOf(ToolType.CURSOR, ToolType.CLAUDE), firstItem.supportedTools)
            assertFalse(Files.readString(created.revision.storagePath.resolve("mcp.json")).contains("actual-token"))
            assertEquals(
                created.artifact.id,
                service.validateArtifactForSyncNavigation(created.artifact.id, ArtifactType.MCP).id,
            )

            // 不可变中央 MCP 被外部改写后，即使 JSON 仍可解析，也必须在离开制品库前阻断导航。
            val canonicalPath = created.revision.storagePath.resolve("mcp.json")
            val originalCanonical = Files.readString(canonicalPath)
            Files.writeString(canonicalPath, originalCanonical.replace("github-mcp", "tampered-mcp"))
            val tamperedError = assertFailsWith<IllegalStateException> {
                service.validateArtifactForSyncNavigation(created.artifact.id, ArtifactType.MCP)
            }
            assertTrue(tamperedError.message.orEmpty().contains("已变化或损坏"))
            Files.writeString(canonicalPath, originalCanonical)

            val edited = service.saveManagedMcp(
                server.copy(arguments = listOf("--mode", "readonly")),
                artifactId = created.artifact.id,
            )
            assertEquals(created.artifact.id, edited.artifact.id)
            assertEquals(2L, edited.revision.catalogRevision)
            assertEquals(2, service.listRevisions(created.artifact.id).size)

            service.removeLocalArtifact(edited.artifact.id)
            val removedError = assertFailsWith<IllegalStateException> {
                service.validateArtifactForSyncNavigation(edited.artifact.id, ArtifactType.MCP)
            }
            assertTrue(removedError.message.orEmpty().contains("已移除或不存在"))

            val literal = server.copy(
                environment = mapOf("API_TOKEN" to McpConfigValue.Literal("actual-token")),
            )
            val literalCreated = service.saveManagedMcp(literal)
            assertTrue(
                Files.readString(literalCreated.revision.storagePath.resolve("mcp.json"))
                    .contains("actual-token"),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户从文件选择器导入一个包含两个直接 Token Header 的 Cursor JSON。
     * 预期：准备阶段保留 Literal 且不写数据库；确认后分别创建中央制品，快照保持原始 Header 值。
     */
    @Test
    fun `prepares and imports multiple mcp servers from selected json`() {
        val temp = Files.createTempDirectory("ai-sync-mcp-file-import-test")
        try {
            val source = temp.resolve("mcp.json")
            Files.writeString(
                source,
                """{"mcpServers":{"docs":{"url":"https://docs.example.test","headers":{"Authorization":"docs-token"}},"github":{"url":"https://mcp.example.test","headers":{"Authorization":"actual-token"}}}}""",
            )
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                mcpSecretRefInspector = McpSecretRefInspector { false },
            )

            val candidates = service.prepareMcpFileImport(source)
            assertEquals(listOf("docs", "github"), candidates.map { it.server.name })
            val docsCandidate = candidates.single { it.server.name == "docs" }
            assertEquals(McpConfigValue.Literal("docs-token"), docsCandidate.server.headers["Authorization"])
            val githubCandidate = candidates.single { it.server.name == "github" }
            assertEquals(McpConfigValue.Literal("actual-token"), githubCandidate.server.headers["Authorization"])
            assertTrue(service.listManagedMcps().isEmpty())
            candidates.forEach(service::importMcpFileCandidate)

            val items = service.listManagedMcps()
            assertEquals(2, items.size)
            val github = items.single { it.artifact.name == "github" }
            assertTrue(github.secretRefKeys.isEmpty())
            assertTrue(Files.readString(github.activeRevision!!.storagePath.resolve("mcp.json")).contains("actual-token"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor 文件通过 envFile 同时提供普通路径、疑似 Token 和一个不需要的键。
     * 预期：未作完整选择时拒绝导入；确认后普通路径可作为 Literal，Token 可写用户变量并保存引用，
     * 忽略项不进入 environment，但原始 envFile 路径保留在中央快照供编辑器展示。所有选择均由用户
     * 决定，疑似密钥名称不构成硬限制。
     */
    @Test
    fun `imports envFile strictly according to explicit per-variable choices`() {
        val temp = Files.createTempDirectory("ai-sync-mcp-env-choice-test")
        try {
            val source = temp.resolve("mcp.json")
            Files.writeString(
                source,
                """{"mcpServers":{"sonar":{"command":"java","envFile":".env"}}}""",
            )
            Files.writeString(
                temp.resolve(".env"),
                "STORAGE_PATH=E:\\mcp-storage\nSONAR_TOKEN=real-token\nIGNORED_VALUE=drop-me",
            )
            val userValues = mutableMapOf("SONAR_TOKEN" to "old-token")
            var publishCount = 0
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                userEnvironmentVariableStore = object : UserEnvironmentVariableStore {
                    override fun read(name: String): String? = userValues[name]
                    override fun write(name: String, value: String) { userValues[name] = value }
                    override fun remove(name: String) { userValues.remove(name) }
                    override fun publishChanges() { publishCount++ }
                },
            )
            val candidate = service.prepareMcpFileImport(source).single()
            val plan = requireNotNull(candidate.envFilePlan)
            assertEquals(listOf("STORAGE_PATH", "SONAR_TOKEN", "IGNORED_VALUE"), plan.variables.map { it.name })
            assertFailsWith<IllegalArgumentException> { service.importMcpFileCandidate(candidate) }

            val imported = service.importMcpFileCandidate(
                candidate,
                mapOf(
                    "STORAGE_PATH" to McpEnvFileValueChoice.LITERAL,
                    "SONAR_TOKEN" to McpEnvFileValueChoice.USER_ENVIRONMENT,
                    "IGNORED_VALUE" to McpEnvFileValueChoice.IGNORE,
                ),
            )

            assertEquals("real-token", userValues["SONAR_TOKEN"])
            assertEquals(1, publishCount, "一批用户环境变量写入成功后应只广播一次，避免逐键阻塞 UI")
            val server = requireNotNull(service.listManagedMcps().single().server)
            assertEquals(McpConfigValue.Literal("E:\\mcp-storage"), server.environment["STORAGE_PATH"])
            assertEquals("SONAR_TOKEN", (server.environment["SONAR_TOKEN"] as McpConfigValue.Secret).reference.sourceKey)
            assertFalse("IGNORED_VALUE" in server.environment)
            assertEquals(com.ttxp.aisync.domain.McpRawValue.StringValue(".env"), server.unknownFields["envFile"])
            assertFalse(Files.readString(imported.revision.storagePath.resolve("mcp.json")).contains("real-token"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：写入第二个用户环境变量失败，随后恢复第一个变量时注册表补偿也失败。
     * 预期：导入不能吞掉恢复错误或声称已经恢复；异常只列出需要人工核对的变量名，不得包含 dotenv
     * 实际值。中央库仍保持为空，避免环境变量与中央 SecretRef 形成无证据的半完成状态。
     */
    @Test
    fun `reports manual recovery when user environment compensation fails`() {
        val temp = Files.createTempDirectory("ai-sync-mcp-env-recovery-failure-test")
        try {
            val source = temp.resolve("mcp.json")
            Files.writeString(source, """{"mcpServers":{"sonar":{"command":"java","envFile":".env"}}}""")
            Files.writeString(temp.resolve(".env"), "FIRST_TOKEN=first-secret\nSECOND_TOKEN=second-secret")
            val persistedValues = mutableMapOf<String, String>()
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                userEnvironmentVariableStore = object : UserEnvironmentVariableStore {
                    override fun read(name: String): String? = null

                    override fun write(name: String, value: String) {
                        if (name == "SECOND_TOKEN") error("模拟第二个变量写入失败")
                        persistedValues[name] = value
                    }

                    override fun remove(name: String) {
                        if (name == "FIRST_TOKEN") error("模拟第一个变量补偿失败")
                        persistedValues.remove(name)
                    }
                },
            )
            val candidate = service.prepareMcpFileImport(source).single()

            val error = assertFailsWith<IllegalStateException> {
                service.importMcpFileCandidate(
                    candidate,
                    mapOf(
                        "FIRST_TOKEN" to McpEnvFileValueChoice.USER_ENVIRONMENT,
                        "SECOND_TOKEN" to McpEnvFileValueChoice.USER_ENVIRONMENT,
                    ),
                )
            }

            assertTrue(error.message.orEmpty().contains("人工核对"))
            assertTrue(error.message.orEmpty().contains("FIRST_TOKEN"))
            assertTrue(error.message.orEmpty().contains("SECOND_TOKEN"))
            assertFalse(error.message.orEmpty().contains("first-secret"))
            assertFalse(error.message.orEmpty().contains("second-secret"))
            assertEquals("first-secret", persistedValues["FIRST_TOKEN"], "补偿失败现场应由错误明确交给人工处理")
            assertTrue(service.listManagedMcps().isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目 Cursor MCP 的 envFile 分别按 Literal、用户环境变量和忽略导入。
     * 预期：导入后项目发现和只读中央对比都识别为等价；dotenv 中已导入的 Literal 随后变化时，
     * 即使 mcp.json 本身未变化，也必须重新显示“内容不同”，不能永久掩盖真实配置漂移。
     */
    @Test
    fun `treats current envFile import choices as equivalent in project discovery`() {
        val temp = Files.createTempDirectory("ai-sync-project-env-file-equivalence-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("sonar-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val mcpFile = Files.createDirectories(projectRoot.resolve(".cursor")).resolve("mcp.json")
            Files.writeString(
                mcpFile,
                """{"mcpServers":{"sonar":{"command":"java","envFile":".env"}}}""",
            )
            val envFile = projectRoot.resolve(".env")
            Files.writeString(envFile, "STORAGE_PATH=E:\\storage\nSONAR_TOKEN=token-one\nIGNORED_VALUE=keep-in-file")
            val userValues = mutableMapOf<String, String>()
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            ProjectWorkspaceService(SqliteProjectRepository(database))
                .registerWorkspace(workspace, refreshAfterRegistration = true)
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                userEnvironmentVariableStore = object : UserEnvironmentVariableStore {
                    override fun read(name: String): String? = userValues[name]
                    override fun write(name: String, value: String) { userValues[name] = value }
                    override fun remove(name: String) { userValues.remove(name) }
                },
            )
            val occurrence = service.listMcpServerOccurrences().single()
            val imported = service.importLocalMcpServer(
                occurrence,
                mapOf(
                    "STORAGE_PATH" to McpEnvFileValueChoice.LITERAL,
                    "SONAR_TOKEN" to McpEnvFileValueChoice.USER_ENVIRONMENT,
                    "IGNORED_VALUE" to McpEnvFileValueChoice.IGNORE,
                ),
            )

            assertEquals(DiscoveredMcpLibraryState.SAME_AS_CENTRAL, service.listDiscoveredMcpGroups().single().state)
            assertTrue(service.compareProjectMcpWithCentral(occurrence, imported.artifact.id).differences.isEmpty())
            assertEquals("token-one", userValues["SONAR_TOKEN"])
            assertEquals(
                com.ttxp.aisync.domain.McpRawValue.StringValue(".env"),
                requireNotNull(service.listManagedMcps().single().server).unknownFields["envFile"],
            )

            Files.writeString(envFile, "STORAGE_PATH=E:\\changed\nSONAR_TOKEN=token-one\nIGNORED_VALUE=keep-in-file")
            assertEquals(
                DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL,
                service.listDiscoveredMcpGroups().single().state,
            )
            assertEquals(
                listOf("environment.STORAGE_PATH"),
                service.compareProjectMcpWithCentral(occurrence, imported.artifact.id).differences.map { it.fieldPath },
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一个 STDIO MCP 先从 Cursor JSON 导入，再从 Codex TOML 导入；Codex 文件显式包含
     * writer 为默认语义补出的 `enabled=true`、`required=false`，并冗余携带与已解析连接方式一致的
     * `type=stdio`。
     *
     * 预期：第二次导入按跨工具语义识别为 NO_CHANGE，保留原 ACTIVE Revision 和完整中央快照，
     * 不因为工具表示不同创建无意义的 r2。
     */
    @Test
    fun `does not create revision for equivalent codex and cursor mcp imports`() {
        val temp = Files.createTempDirectory("ai-sync-cross-tool-mcp-import-test")
        try {
            val cursorFile = temp.resolve("cursor.json")
            val codexFile = temp.resolve("codex.toml")
            Files.writeString(cursorFile, """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""")
            Files.writeString(
                codexFile,
                "[mcp_servers.docs]\ncommand = \"docs-mcp\"\nenabled = true\nrequired = false\ntype = \"stdio\"\n",
            )
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val first = service.importMcpFileCandidate(service.prepareMcpFileImport(cursorFile).single())
            val second = service.importMcpFileCandidate(service.prepareMcpFileImport(codexFile).single())

            assertEquals(ArtifactImportChange.CREATED_REVISION, first.change)
            assertEquals(ArtifactImportChange.NO_CHANGE, second.change)
            assertEquals(first.artifact.id, second.artifact.id)
            assertEquals(first.revision.id, second.revision.id)
            assertEquals(1, service.listRevisions(first.artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目中存在带 Cursor frontmatter 的 Rule，随后用户在扫描后修改正文。
     * 预期：首次导入生成 rules/rule.json 中央 Revision，重复导入不新增版本；旧缓存引用在源文件变化后
     * 被阻断，刷新项目后再次导入才生成新的 Revision。
     */
    @Test
    fun `imports rule as canonical revision and rejects stale source`() {
        val temp = Files.createTempDirectory("ai-sync-central-rule-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("rule-service"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val ruleFile = projectRoot.resolve(".cursor/rules/kotlin-style.mdc")
            Files.createDirectories(ruleFile.parent)
            Files.writeString(
                ruleFile,
                "---\ndescription: Kotlin style\nglobs: [\"**/*.kt\"]\nalwaysApply: false\n---\n# First rule",
            )

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val registered = projectService.registerWorkspace(workspace, refreshAfterRegistration = true).projects.single()
            var openedFolder: Path? = null
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                localFolderOpener = LocalFolderOpener { folder -> openedFolder = folder },
            )

            val occurrence = centralService.listRuleOccurrences().single()
            // 首次扫描到的项目 Rule 尚无中央对应项，页面应提供“导入中央库”，而不是误标为已部署。
            assertEquals(
                DiscoveredRuleLibraryState.NOT_IMPORTED,
                centralService.listDiscoveredRuleGroups().single().state,
            )
            val imported = centralService.importLocalRule(occurrence)
            // 三个项目发现动作必须绑定当前物理来源，并在服务层复核扫描缓存与实时文件。
            assertEquals(ruleFile.parent, centralService.openProjectRuleSourceFolder(occurrence))
            assertEquals(ruleFile.parent, openedFolder)
            val preview = centralService.loadProjectRuleSourcePreview(occurrence)
            assertEquals("kotlin-style", preview.ruleName)
            assertEquals(Files.readString(ruleFile), preview.content)
            assertFalse(preview.truncated)
            val sameComparison = centralService.compareProjectRuleWithCentral(occurrence, imported.artifact.id)
            assertEquals(0, sameComparison.diff.addedLineCount)
            assertEquals(0, sameComparison.diff.removedLineCount)
            val canonicalText = Files.readString(imported.revision.storagePath.resolve("rule.json"))
            val markdownText = Files.readString(imported.revision.storagePath.resolve("content.md"))
            val sourceText = Files.readString(imported.revision.storagePath.resolve("source.mdc"))
            assertEquals(
                imported.artifact.id,
                centralService.validateArtifactForSyncNavigation(imported.artifact.id, ArtifactType.RULE).id,
            )

            assertEquals(ArtifactType.RULE, imported.artifact.type)
            assertEquals("kotlin-style", imported.artifact.name)
            // Revision 身份同时覆盖原始 MDC 与跨工具配置，因此不能与项目物理文件 Hash 直接比较。
            assertTrue(occurrence.sourceChecksum != imported.revision.contentHash)
            assertTrue(imported.revision.storagePath.toString().contains("rules"))
            // 新版目录式 Revision 让 JSON 只保存结构，正文可直接按 Markdown 查看，原始 MDC 单独无损保留。
            assertTrue(canonicalText.contains("Kotlin style"))
            assertTrue(markdownText.contains("# First rule"))
            assertEquals(Files.readString(ruleFile), sourceText)
            assertFalse(canonicalText.contains(projectRoot.toString()))
            val centralSourcePath = imported.revision.storagePath.resolve("source.mdc")
            Files.writeString(centralSourcePath, sourceText.replace("# First rule", "# Tampered rule"))
            val tamperedRuleError = assertFailsWith<IllegalStateException> {
                centralService.validateArtifactForSyncNavigation(imported.artifact.id, ArtifactType.RULE)
            }
            assertTrue(tamperedRuleError.message.orEmpty().contains("已变化或损坏"))
            Files.writeString(centralSourcePath, sourceText)
            // 导入后候选快照 Hash 与 ACTIVE Revision 相同；同一 Rule 即使出现在更多项目也只显示一条关系记录。
            assertEquals(
                DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
                centralService.listDiscoveredRuleGroups().single().state,
            )

            val duplicate = centralService.importLocalRule(occurrence)
            assertEquals(ArtifactImportChange.NO_CHANGE, duplicate.change)
            assertEquals(1, centralService.listRevisions(imported.artifact.id).size)

            // 只修改中央范围会形成新 Revision，但项目文件和中央源码仍完全一致；右侧“项目”关系必须
            // 与对比窗口保持同一正文口径，不能把范围配置变化误报为项目内容不同。
            centralService.saveManagedRule(
                centralService.loadManagedRuleDraft(imported.artifact.id).copy(
                    applicationScope = RuleApplicationScope.REQUIRED,
                ),
            )
            assertEquals(
                DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
                centralService.listDiscoveredRuleGroups().single().state,
            )
            val configOnlyComparison = centralService.compareProjectRuleWithCentral(occurrence, imported.artifact.id)
            assertEquals(0, configOnlyComparison.diff.addedLineCount)
            assertEquals(0, configOnlyComparison.diff.removedLineCount)

            Files.writeString(ruleFile, "---\ndescription: Kotlin style\n---\n# Changed after scan")
            assertFailsWith<IllegalStateException> { centralService.importLocalRule(occurrence) }
            assertFailsWith<IllegalStateException> { centralService.loadProjectRuleSourcePreview(occurrence) }
            assertFailsWith<IllegalStateException> {
                centralService.compareProjectRuleWithCentral(occurrence, imported.artifact.id)
            }

            projectService.refreshProject(registered.id)
            val refreshed = centralService.listRuleOccurrences().single()
            // 同名项目 Rule 发生内容变化时不能静默视为已入库；UI 应明确提供“导入为新版本”。
            assertEquals(
                DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL,
                centralService.listDiscoveredRuleGroups().single().state,
            )
            val changedComparison = centralService.compareProjectRuleWithCentral(refreshed, imported.artifact.id)
            assertTrue(changedComparison.diff.addedLineCount.orZero() > 0)
            assertTrue(changedComparison.diff.removedLineCount.orZero() > 0)
            assertTrue(changedComparison.diff.lines.isNotEmpty(), "制品库对比必须返回可直接渲染的逐行 Diff")
            val changed = centralService.importLocalRule(refreshed)
            assertEquals(ArtifactImportChange.CREATED_REVISION, changed.change)
            assertEquals(3, changed.revision.catalogRevision)
            assertEquals(
                DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
                centralService.listDiscoveredRuleGroups().single().state,
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：带 description、globs、alwaysApply 的 Cursor MDC 导入中央库后，其正文被同步语义投影为
     * Codex `.codex/guidance/kotlin-style.md`，因此 Codex 目标不会包含 Cursor frontmatter。
     *
     * 预期：制品库按 Codex 真实 Guidance 投影判定为已入库，只读 Diff 右侧也展示 Guidance 正文；
     * 随后人工修改 Guidance 正文时仍必须报告差异，不能因为忽略 frontmatter 而放宽正文校验。
     */
    @Test
    fun `treats codex guidance projection of cursor mdc as same central rule`() {
        val temp = Files.createTempDirectory("ai-sync-cross-tool-rule-comparison-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val cursorProject = Files.createDirectories(workspace.resolve("cursor-source"))
            val codexProject = Files.createDirectories(workspace.resolve("codex-target"))
            Files.writeString(cursorProject.resolve("pom.xml"), "<project />")
            Files.writeString(codexProject.resolve("pom.xml"), "<project />")
            val cursorRule = cursorProject.resolve(".cursor/rules/kotlin-style.mdc")
            val codexGuidance = codexProject.resolve(".codex/guidance/kotlin-style.md")
            Files.createDirectories(cursorRule.parent)
            Files.createDirectories(codexGuidance.parent)
            Files.writeString(
                cursorRule,
                "---\ndescription: Kotlin style\nglobs: [\"**/*.kt\"]\nalwaysApply: false\n---\n# Shared body",
            )
            // 生产同步渲染会规范化为 LF 并保留一个结尾换行；夹具必须使用同一物理目标格式。
            Files.writeString(codexGuidance, "# Shared body\n")

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            val registered = projectService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val cursorOccurrence = centralService.listRuleOccurrences().single { it.tool == ToolType.CURSOR }
            val imported = centralService.importLocalRule(cursorOccurrence)
            val groups = centralService.listDiscoveredRuleGroups()

            assertEquals(2, groups.size)
            assertTrue(groups.all { it.state == DiscoveredRuleLibraryState.SAME_AS_CENTRAL })
            val codexOccurrence = centralService.listRuleOccurrences().single { it.tool == ToolType.CODEX }
            val comparison = centralService.compareProjectRuleWithCentral(codexOccurrence, imported.artifact.id)
            assertEquals("# Shared body\n", comparison.centralContent)
            assertFalse(comparison.centralContent.contains("description:"))
            assertEquals(0, comparison.diff.addedLineCount)
            assertEquals(0, comparison.diff.removedLineCount)

            Files.writeString(codexGuidance, "# Locally changed body\n")
            val codexProjectId = registered.single { it.name == "codex-target" }.id
            projectService.refreshProject(codexProjectId)
            val refreshedCodexGroup = centralService.listDiscoveredRuleGroups().single { it.tool == ToolType.CODEX }
            assertEquals(DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL, refreshedCodexGroup.state)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Claude 模块化 Rule 原文件通过 frontmatter 声明 paths，并分别经过文件选择器准备入口和
     * 项目发现导入入口进入标准中央 Rule。
     *
     * 预期：中央 content.md 只保存公共正文，paths 只保存到结构化 Claude 设置；渲染后的 Claude
     * 目标恰好包含一份 paths，重复导入或重新保存不会追加第二份声明，也不会制造无意义 Revision。
     */
    @Test
    fun `imports claude paths once without retaining frontmatter in standard rule body`() {
        val temp = Files.createTempDirectory("ai-sync-claude-paths-import-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val projectRoot = Files.createDirectories(workspace.resolve("claude-project"))
            Files.writeString(projectRoot.resolve("pom.xml"), "<project />")
            val ruleFile = projectRoot.resolve(".claude/rules/review.md")
            Files.createDirectories(ruleFile.parent)
            Files.writeString(
                ruleFile,
                "---\npaths:\n  - \"src/**\"\n  - \"tests/**\"\n---\n# Review\n\nCheck carefully.",
            )

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectService = ProjectWorkspaceService(SqliteProjectRepository(database))
            projectService.registerWorkspace(workspace, refreshAfterRegistration = true)
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val prepared = centralService.prepareStandardRuleImport(ruleFile)
            assertEquals("# Review\n\nCheck carefully.", prepared.content)
            assertEquals(listOf("src/**", "tests/**"), prepared.claudeSettings?.paths)

            val occurrence = centralService.listRuleOccurrences().single { it.tool == ToolType.CLAUDE }
            val imported = centralService.importLocalRule(occurrence)
            val managed = centralService.listManagedRules().single().activeContent
            assertNotNull(managed)
            assertEquals("# Review\n\nCheck carefully.", managed.content)
            assertEquals(listOf("src/**", "tests/**"), managed.claudeSettings?.paths)
            assertFalse(Files.readString(imported.revision.storagePath.resolve("content.md")).contains("paths:"))

            val rendered = String(
                RuleTargetFormatRenderer().render(managed.document, ToolType.CLAUDE).bytes,
                StandardCharsets.UTF_8,
            )
            assertEquals(1, Regex("(?m)^paths:$").findAll(rendered).count())
            assertEquals(1, Regex("(?m)^  - \\\"src/\\*\\*\\\"$").findAll(rendered).count())
            assertEquals(1, Regex("(?m)^  - \\\"tests/\\*\\*\\\"$").findAll(rendered).count())

            val duplicate = centralService.importLocalRule(occurrence)
            assertEquals(ArtifactImportChange.NO_CHANGE, duplicate.change)
            val savedAgain = centralService.saveManagedRule(centralService.loadManagedRuleDraft(imported.artifact.id))
            assertEquals(ArtifactImportChange.NO_CHANGE, savedAgain.change)
            assertEquals(1, centralService.listRevisions(imported.artifact.id).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户级发现扫描到 Claude 模块化 Rule，并且中央已有同名 ACTIVE Rule。
     * 预期：打开、查看和对比均重新证明来源属于标准用户位置；文件在扫描后变化时旧引用立即失效，
     * 不会展示或对比未经本轮扫描确认的正文。
     */
    @Test
    fun `validates user rule source before opening preview and central comparison`() {
        val temp = Files.createTempDirectory("ai-sync-user-rule-actions-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val ruleFile = userHome.resolve(".claude/rules/review.md")
            Files.createDirectories(ruleFile.parent)
            Files.writeString(ruleFile, "# Review\n\nUse immutable values.\n")
            val source = UserEnvironmentDiscoveryService(userHome).scan().artifacts.single {
                it.type == ArtifactType.RULE && it.path == ruleFile
            }
            var openedFolder: Path? = null
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                localFolderOpener = LocalFolderOpener { folder -> openedFolder = folder },
            )
            val saved = service.saveManagedRule(
                ManagedRuleDraft(
                    title = "review",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = Files.readString(ruleFile),
                    supportedTools = setOf(ToolType.CLAUDE),
                ),
            )

            assertEquals(ruleFile.parent, service.openUserRuleSourceFolder(source, userHome))
            assertEquals(ruleFile.parent, openedFolder)
            assertEquals(Files.readString(ruleFile), service.loadUserRuleSourcePreview(source, userHome).content)
            val comparison = service.compareUserRuleWithCentral(source, userHome)
            assertEquals(saved.artifact.id, service.listManagedRules().single().artifact.id)
            assertEquals(0, comparison.diff.addedLineCount)
            assertEquals(0, comparison.diff.removedLineCount)

            Files.writeString(ruleFile, "# Review\n\nChanged after scan.\n")
            val stale = assertFailsWith<IllegalStateException> {
                service.compareUserRuleWithCentral(source, userHome)
            }
            assertTrue(stale.message.orEmpty().contains("重新扫描"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户确认移除扫描到的 Claude 用户级 Rule。
     * 预期：服务重新验证来源后把原文件严格原子移动到隔离备份；扫描后被修改的旧引用不得移除文件。
     */
    @Test
    fun `atomically backs up a validated user rule before removal`() {
        val temp = Files.createTempDirectory("ai-sync-user-rule-removal-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val ruleFile = userHome.resolve(".claude/rules/review.md")
            Files.createDirectories(ruleFile.parent)
            val content = "# Review\n\nUse immutable values.\n"
            Files.writeString(ruleFile, content)
            val source = UserEnvironmentDiscoveryService(userHome).scan().artifacts.single {
                it.type == ArtifactType.RULE && it.path == ruleFile
            }
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                userRuleRemovalBackupsRoot = temp.resolve("backups/user-rule-removals"),
            )

            val backup = service.removeUserRuleSource(source, userHome)

            assertFalse(Files.exists(ruleFile))
            assertEquals(content, Files.readString(backup))
            assertTrue(backup.startsWith(temp.resolve("backups/user-rule-removals")))

            Files.writeString(ruleFile, "# Recreated after removal\n")
            val stale = assertFailsWith<IllegalStateException> {
                service.removeUserRuleSource(source, userHome)
            }
            assertTrue(stale.message.orEmpty().contains("重新扫描"))
            assertEquals("# Recreated after removal\n", Files.readString(ruleFile))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户在制品库 Rule 的“用户级发现”二级框选择一个 Claude 模块化 Rule 导入。
     *
     * 预期：服务重新扫描标准用户目录并复核实时指纹，把正文保存为中央 Revision；原用户文件保持
     * 不变，也不会创建项目来源关系。扫描后再修改文件时，旧来源引用必须拒绝导入。
     */
    @Test
    fun `imports a validated user rule into central revisions`() {
        val temp = Files.createTempDirectory("ai-sync-user-rule-import-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val ruleFile = userHome.resolve(".claude/rules/review.md")
            Files.createDirectories(ruleFile.parent)
            val content = "# Review\n\nUse immutable values.\n"
            Files.writeString(ruleFile, content)
            val source = UserEnvironmentDiscoveryService(userHome).scan().artifacts.single {
                it.type == ArtifactType.RULE && it.path == ruleFile
            }
            val service = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )

            val imported = service.importUserRule(source, userHome)

            assertEquals(ArtifactImportChange.CREATED_REVISION, imported.change)
            assertEquals("review", imported.artifact.name)
            assertEquals(content, Files.readString(ruleFile))
            assertEquals(content, service.listManagedRules().single().activeContent?.document?.commonBody)

            Files.writeString(ruleFile, "# Changed after scan\n")
            val stale = assertFailsWith<IllegalStateException> {
                service.importUserRule(source, userHome)
            }
            assertTrue(stale.message.orEmpty().contains("重新扫描"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    private fun createProject(root: Path, skillName: String, body: String): Path {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        val skillFile = root.resolve(".agents/skills/$skillName/SKILL.md")
        Files.createDirectories(skillFile.parent)
        Files.writeString(skillFile, skillContent(skillName, body))
        return skillFile
    }

    private fun skillContent(name: String, body: String): String =
        "---\nname: $name\n---\n# $body"

    /** 可空 Diff 统计在预览不可用时为 null；测试只把 null 视为零以保持断言可读。 */
    private fun Int?.orZero(): Int = this ?: 0

    /** 构造一个只含普通 MODE 和 SecretRef 的测试 Server，不携带任何密钥明文。 */
    private fun managedMcpServer(): McpServerDefinition = McpServerDefinition(
        name = "github",
        transport = McpTransport.STDIO,
        command = "github-mcp",
        arguments = emptyList(),
        url = null,
        workingDirectory = null,
        environment = mapOf(
            "MODE" to McpConfigValue.Literal("readonly"),
            "API_TOKEN" to McpConfigValue.Secret(
                SecretRef("mcp.github.api-token", SecretSource.ENVIRONMENT, "GITHUB_TOKEN"),
            ),
        ),
        forwardedEnvironmentVariables = emptyList(),
        headers = emptyMap(),
        environmentHeaders = emptyMap(),
        bearerToken = null,
        enabled = null,
        required = null,
        enabledTools = emptyList(),
        disabledTools = emptyList(),
        unknownFields = emptyMap(),
    )
}
