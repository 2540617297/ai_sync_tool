package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 验证从项目扫描、中央导入、订阅到只读 SyncPlan 的完整链路。
 *
 * 所有夹具位于临时目录；测试会直接检查目标文件内容，确保计划生成过程没有写入副作用。
 */
class SyncPlanningServiceTest {
    /**
     * 场景：Skill 订阅从目标缺失、成功同步到中央升级，部署聚合服务读取同一规划器与基线。
     * 预期：依次显示 MISSING、IN_SYNC、OUTDATED；中央 Revision 升到 r2 时仍保留已部署 r1 和同步时间。
     */
    @Test
    fun `deployment dashboard reports live state and deployed revision separately`() {
        val temp = Files.createTempDirectory("ai-sync-deployment-dashboard-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val sourceSkillFile = createProjectWithSkill(workspace.resolve("source-service"), "shared-review", "v1")
            createEmptyProject(workspace.resolve("target-service"))
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projectRepository)
            val projects = workspaceService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
            val sourceProject = projects.single { it.name == "source-service" }
            val targetProject = projects.single { it.name == "target-service" }
            val centralService = CentralArtifactService(
                repository = centralRepository,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val importedV1 = centralService.importLocalSkillWithConfirmation(
                centralService.listSkillComparisons().single().occurrences.single(),
            )
            val skillPlanning = SyncPlanningService(projectRepository, centralRepository, subscriptions)
            val mcpPlanning = McpSyncPlanningService(projectRepository, centralRepository, subscriptions)
            val rulePlanning = RuleSyncPlanningService(projectRepository, centralRepository, subscriptions)
            val subscription = skillPlanning.subscribe(targetProject.id, importedV1.artifact.id, ToolType.CODEX)
            val fixedSyncTime = Instant.parse("2026-07-20T00:00:00Z")
            val dashboard = DeploymentStatusService(
                skillPlanningService = skillPlanning,
                mcpPlanningService = mcpPlanning,
                rulePlanningService = rulePlanning,
                subscriptionRepository = subscriptions,
                centralArtifactRepository = centralRepository,
                now = { Instant.parse("2026-07-20T01:00:00Z") },
            )

            val missing = dashboard.inspectArtifact(com.ttxp.aisync.domain.ArtifactType.SKILL, importedV1.artifact.id).items.single()
            assertEquals(SyncState.MISSING, missing.state)
            assertEquals(1, missing.centralCatalogRevision)
            assertNull(missing.deployedCatalogRevision)

            val targetRoot = targetProject.rootPath.resolve(".codex/skills/shared-review")
            Files.createDirectories(targetRoot)
            Files.writeString(targetRoot.resolve("SKILL.md"), Files.readString(importedV1.revision.storagePath.resolve("SKILL.md")))
            val installedHash = FileHasher().hash(targetRoot)
            subscriptions.saveBaseline(
                SyncBaseline(
                    subscriptionId = subscription.id,
                    artifactVersionId = importedV1.revision.id,
                    centralHash = importedV1.revision.contentHash,
                    targetHash = installedHash,
                    syncedAt = fixedSyncTime,
                ),
            )
            val inSync = dashboard.inspectAll().items.single()
            assertEquals(SyncState.IN_SYNC, inSync.state)
            assertEquals(1, inSync.deployedCatalogRevision)
            assertEquals(fixedSyncTime, inSync.lastSyncedAt)

            Files.writeString(sourceSkillFile, skillContent("shared-review", "v2"))
            workspaceService.refreshProject(sourceProject.id)
            val sourceRoot = sourceSkillFile.parent.toAbsolutePath().normalize()
            val v2Occurrence = centralService.listSkillComparisons().flatMap { it.occurrences }
                .single { it.path.toAbsolutePath().normalize() == sourceRoot }
            val importedV2 = centralService.importLocalSkillWithConfirmation(v2Occurrence)
            val outdated = dashboard.inspectArtifact(com.ttxp.aisync.domain.ArtifactType.SKILL, importedV2.artifact.id).items.single()
            assertEquals(SyncState.OUTDATED, outdated.state)
            assertEquals(2, outdated.centralCatalogRevision)
            assertEquals(1, outdated.deployedCatalogRevision)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景依次覆盖缺失目标、无基线已有内容、仅中央升级、中央与本地同时修改。
     * 预期状态依次为 MISSING、UNMANAGED、OUTDATED、CONFLICT，且计划生成不改变目标文件。
     */
    @Test
    fun `builds conservative plans across subscription lifecycle`() {
        val temp = Files.createTempDirectory("ai-sync-plan-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val sourceSkillFile = createProjectWithSkill(workspace.resolve("source-service"), "shared-review", "v1")
            createEmptyProject(workspace.resolve("target-service"))

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projectRepository)
            val registered = workspaceService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
            val sourceProject = registered.firstOrNull { it.name == "source-service" }
                ?: error("未登记 source-service；当前项目：${registered.map { it.name }}")
            val targetProject = registered.firstOrNull { it.name == "target-service" }
                ?: error("未登记 target-service；当前项目：${registered.map { it.name }}")

            val centralService = CentralArtifactService(
                repository = centralRepository,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val firstOccurrence = centralService.listSkillComparisons().single().occurrences.single()
            val firstImport = centralService.importLocalSkillWithConfirmation(firstOccurrence)

            val planningService = SyncPlanningService(
                projectRepository = projectRepository,
                centralArtifactRepository = centralRepository,
                subscriptionRepository = subscriptionRepository,
            )
            val subscription = planningService.subscribe(targetProject.id, firstImport.artifact.id, ToolType.CODEX)
            val targetRoot = targetProject.rootPath.resolve(".codex/skills/shared-review")

            val missingOperation = planningService.buildPlan(targetProject.id).operations.single()
            assertEquals(SyncOperationType.CREATE, missingOperation.operationType)
            assertEquals(SyncState.MISSING, missingOperation.state)
            assertTrue(missingOperation.fileDiffs.any { it.relativePath == "SKILL.md" })
            assertTrue(Files.notExists(targetRoot), "只读计划不得创建目标目录")

            // 平铺中央目录可被人工编辑；未刷新前 SQLite ACTIVE Hash 仍是 v1，规划器必须明确阻断，
            // 不能把磁盘上的未登记正文伪装成已审核 Revision 生成 CREATE/UPDATE。
            val centralWorkingFile = assertNotNull(firstImport.artifact.workingPath).resolve("SKILL.md")
            Files.writeString(centralWorkingFile, skillContent("shared-review", "manual-unrefreshed"))
            val unrefreshedCentral = planningService.buildPlan(targetProject.id).operations.single()
            assertEquals(SyncOperationType.CONFLICT, unrefreshedCentral.operationType)
            assertEquals(SyncState.CONFLICT, unrefreshedCentral.state)
            assertTrue(unrefreshedCentral.warnings.single().contains("刷新中央目录"))
            Files.writeString(centralWorkingFile, skillContent("shared-review", "v1"))

            // 首次订阅已有未知内容时没有可信基线，必须阻断覆盖。
            write(targetRoot.resolve("SKILL.md"), skillContent("shared-review", "unmanaged"))
            val unmanagedOperation = planningService.buildPlan(targetProject.id).operations.single()
            assertEquals(SyncOperationType.CONFLICT, unmanagedOperation.operationType)
            assertEquals(SyncState.UNMANAGED, unmanagedOperation.state)
            val unmanagedContent = Files.readString(targetRoot.resolve("SKILL.md"))
            // “查看 Diff”必须基于当前计划的精确 Hash 按需生成文本预览，帮助用户在授权接管前看到
            // 中央 v1 与项目 unmanaged 正文的具体行差异；读取过程不得修改目标文件。
            val unmanagedDiff = planningService.buildDiffPreview(unmanagedOperation)
                .single { file -> file.relativePath == "SKILL.md" }
            assertEquals(SkillVariantFileChangeType.MODIFIED, unmanagedDiff.changeType)
            assertTrue(unmanagedDiff.previewLines.any { line ->
                line.changeType == SkillVariantLineChangeType.LEFT_ONLY && line.text.contains("v1")
            })
            assertTrue(unmanagedDiff.previewLines.any { line ->
                line.changeType == SkillVariantLineChangeType.RIGHT_ONLY && line.text.contains("unmanaged")
            })
            assertEquals(unmanagedContent, Files.readString(targetRoot.resolve("SKILL.md")))

            // 模拟一次已经由未来执行器成功完成的 v1 同步，并保存可信基线。
            Files.writeString(targetRoot.resolve("SKILL.md"), Files.readString(firstImport.revision.storagePath.resolve("SKILL.md")))
            val v1TargetHash = FileHasher().hash(targetRoot)
            assertEquals(firstImport.revision.contentHash, v1TargetHash)
            subscriptionRepository.saveBaseline(
                SyncBaseline(
                    subscriptionId = subscription.id,
                    artifactVersionId = firstImport.revision.id,
                    centralHash = firstImport.revision.contentHash,
                    targetHash = v1TargetHash,
                    syncedAt = Instant.now(),
                ),
            )

            // 中央升级为 v2，目标仍为基线 v1，应生成安全 UPDATE。
            Files.writeString(sourceSkillFile, skillContent("shared-review", "v2"))
            workspaceService.refreshProject(sourceProject.id)
            // 目标项目此时也包含同名 Skill，必须按来源项目选择中央升级候选，不能依赖集合只有一个元素。
            val refreshedGroups = centralService.listSkillComparisons()
            val normalizedSourceSkillRoot = sourceSkillFile.parent.toAbsolutePath().normalize()
            val secondOccurrence = refreshedGroups
                .flatMap { it.occurrences }
                .firstOrNull { it.path.toAbsolutePath().normalize() == normalizedSourceSkillRoot }
                ?: error("刷新后未找到来源 Skill；当前归集结果：$refreshedGroups")
            val secondImport = centralService.importLocalSkillWithConfirmation(secondOccurrence)
            assertEquals(2, secondImport.revision.catalogRevision)
            val outdatedOperation = planningService.buildPlan(targetProject.id).operations.single()
            assertEquals(SyncOperationType.UPDATE, outdatedOperation.operationType)
            assertEquals(SyncState.OUTDATED, outdatedOperation.state)

            // 在中央 v2 尚未落地时再修改目标，中央和本地都相对 v1 基线变化，应进入冲突。
            Files.writeString(targetRoot.resolve("SKILL.md"), skillContent("shared-review", "local-change"))
            val conflictOperation = planningService.buildPlan(targetProject.id).operations.single()
            assertEquals(SyncOperationType.CONFLICT, conflictOperation.operationType)
            assertEquals(SyncState.CONFLICT, conflictOperation.state)
            assertEquals(skillContent("shared-review", "local-change"), Files.readString(targetRoot.resolve("SKILL.md")))
            assertTrue(unmanagedContent.contains("unmanaged"), "中间计划生成不得改写无基线内容")

            // 批量订阅重复调用保持幂等：两个项目各一个 Codex 订阅，不产生重复记录。
            planningService.subscribeAllProjects(firstImport.artifact.id, ToolType.CODEX)
            planningService.subscribeAllProjects(firstImport.artifact.id, ToolType.CODEX)
            assertEquals(2, planningService.listSubscriptions().count { it.subscription.targetTool == ToolType.CODEX })
            assertEquals(1, centralRepository.listArtifacts(ArtifactNamespace.LOCAL).size)

            // “生成本次”必须严格保留用户勾选的目标订阅；同一 Skill 在来源项目还有另一条订阅，
            // 但范围计划只能包含 target-service，且不能因为未选订阅存在而扩大操作集合。
            val scopedPlans = planningService.buildPlans(setOf(subscription.id))
            assertEquals(1, scopedPlans.size)
            assertEquals(targetProject.id, scopedPlans.single().projectId)
            assertEquals(listOf(subscription.id), scopedPlans.single().operations.map { it.subscriptionId })

            // 当前订阅列表的删除操作只移除目标项目的订阅元数据和级联基线；即使目标 Skill 已有
            // 本地修改，也必须原样保留，避免用户把“取消订阅”误操作成真实目录删除。
            val contentBeforeUnsubscribe = Files.readString(targetRoot.resolve("SKILL.md"))
            planningService.unsubscribe(targetProject.id, firstImport.artifact.id, ToolType.CODEX)
            assertEquals(
                1,
                planningService.listSubscriptions().count { it.subscription.targetTool == ToolType.CODEX },
                "批量订阅的另一个项目不应受到单条删除影响",
            )
            assertEquals(
                contentBeforeUnsubscribe,
                Files.readString(targetRoot.resolve("SKILL.md")),
                "取消订阅不得删除或改写项目目标 Skill",
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：从 Cursor 项目导入一个已脱敏的 MCP Server，并给另一个项目建立 Cursor 订阅。
     * 预期：目标配置缺失时生成 CREATE；目标出现无基线的同名 Server 时生成 UNMANAGED，且结构化
     * 差异只展示字段摘要。传统 Skill 规划器必须忽略这条订阅，避免共享配置文件进入目录执行链路。
     */
    /**
     * 场景：源项目 Skill 从官网 `.agents/skills` 被扫描导入，但用户同步设置明确选择该官网目录。
     * 预期：新订阅和只读计划都以设置生成 `.agents/skills` 目标；扫描来源路径不会把同步目标反向改成
     * `.codex/skills`，从而证明“扫描多路径、同步看设置”两条规则相互隔离。
     */
    @Test
    fun `uses configured codex skill directory independently from discovery source`() {
        val temp = Files.createTempDirectory("ai-sync-configured-codex-target-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            createProjectWithSkill(workspace.resolve("source-service"), "shared-review", "official source")
            createEmptyProject(workspace.resolve("target-service"))
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
            val projects = ProjectWorkspaceService(projectRepository)
                .registerWorkspace(workspace, refreshAfterRegistration = true)
                .projects
            val targetProject = projects.single { it.name == "target-service" }
            val centralService = CentralArtifactService(
                repository = centralRepository,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = centralService.importLocalSkillWithConfirmation(
                centralService.listSkillComparisons().single().occurrences.single(),
            )
            val planningService = SyncPlanningService(
                projectRepository = projectRepository,
                centralArtifactRepository = centralRepository,
                subscriptionRepository = subscriptionRepository,
                codexSkillDirectory = CodexSkillDirectory.DOT_AGENTS,
            )

            val subscription = planningService.subscribe(targetProject.id, imported.artifact.id, ToolType.CODEX)
            val operation = planningService.buildPlans(setOf(subscription.id)).single().operations.single()

            assertEquals(".agents/skills/shared-review", subscription.targetRelativePath)
            assertEquals(targetProject.rootPath.resolve(".agents/skills/shared-review"), operation.targetPath)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 Skill 来源于 Claude 项目，但用户把 Cursor 项目主目标设置为共享 `.agents/skills`。
     * 预期：Cursor 新订阅与执行前只读计划都使用设置目标；来源工具和路径不会反向覆盖 Cursor 设置。
     */
    @Test
    fun `uses configured cursor skill directory independently from discovery source`() {
        val temp = Files.createTempDirectory("ai-sync-configured-cursor-target-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val sourceRoot = workspace.resolve("source-service")
            createEmptyProject(sourceRoot)
            write(
                sourceRoot.resolve(".claude/skills/shared-review/SKILL.md"),
                skillContent("shared-review", "Claude source"),
            )
            createEmptyProject(workspace.resolve("target-service"))
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
            val projects = ProjectWorkspaceService(projectRepository)
                .registerWorkspace(workspace, refreshAfterRegistration = true)
                .projects
            val targetProject = projects.single { it.name == "target-service" }
            val centralService = CentralArtifactService(
                repository = centralRepository,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = centralService.importLocalSkillWithConfirmation(
                centralService.listSkillComparisons().single().occurrences.single(),
            )
            val planningService = SyncPlanningService(
                projectRepository = projectRepository,
                centralArtifactRepository = centralRepository,
                subscriptionRepository = subscriptionRepository,
                cursorSkillDirectory = CursorSkillDirectory.DOT_AGENTS,
            )

            val subscription = planningService.subscribe(targetProject.id, imported.artifact.id, ToolType.CURSOR)
            val operation = planningService.buildPlans(setOf(subscription.id)).single().operations.single()

            assertEquals(".agents/skills/shared-review", subscription.targetRelativePath)
            assertEquals(targetProject.rootPath.resolve(".agents/skills/shared-review"), operation.targetPath)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `builds isolated mcp plans without leaking into skill planner`() {
        val temp = Files.createTempDirectory("ai-sync-mcp-plan-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val sourceRoot = workspace.resolve("mcp-source")
            createEmptyProject(sourceRoot)
            val sourceMcp = sourceRoot.resolve(".cursor/mcp.json")
            write(
                sourceMcp,
                """{"mcpServers":{"database":{"command":"db-mcp","args":["--readonly"],"env":{"API_TOKEN":"source-secret"}}}}""",
            )
            createEmptyProject(workspace.resolve("mcp-target"))

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projectRepository)
            val projects = workspaceService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
            val sourceProject = projects.single { it.name == "mcp-source" }
            val targetProject = projects.single { it.name == "mcp-target" }
            val centralService = CentralArtifactService(
                repository = centralRepository,
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = centralService.importLocalMcpServer(centralService.listMcpServerOccurrences().single())
            val mcpPlanningService = McpSyncPlanningService(
                projectRepository = projectRepository,
                centralArtifactRepository = centralRepository,
                subscriptionRepository = subscriptionRepository,
            )
            val targetSubscription = mcpPlanningService.subscribe(targetProject.id, imported.artifact.id, ToolType.CURSOR)
            mcpPlanningService.subscribe(sourceProject.id, imported.artifact.id, ToolType.CODEX)

            // MCP 共享配置不能因为“生成本次”而把同一中央 Server 的其它项目订阅带入计划。
            val scopedMcpPlans = mcpPlanningService.buildPlans(setOf(targetSubscription.id))
            assertEquals(1, scopedMcpPlans.size)
            assertEquals(targetProject.id, scopedMcpPlans.single().projectId)
            assertEquals(listOf(targetSubscription.id), scopedMcpPlans.single().operations.map { it.subscriptionId })

            val missing = mcpPlanningService.buildPlans(setOf(targetSubscription.id)).single().operations.single()
            assertEquals(SyncOperationType.CREATE, missing.operationType)
            assertEquals(SyncState.MISSING, missing.state)
            assertTrue(missing.differences.any { it.serverName == "database" })
            assertTrue(Files.notExists(targetProject.rootPath.resolve(".cursor/mcp.json")))

            val targetMcp = targetProject.rootPath.resolve(".cursor/mcp.json")
            write(
                targetMcp,
                """{"editorSetting":true,"mcpServers":{"database":{"command":"different-command","env":{"API_TOKEN":"target-secret"}}}}""",
            )
            val unmanaged = mcpPlanningService.buildPlans(setOf(targetSubscription.id)).single().operations.single()
            assertEquals(SyncOperationType.CONFLICT, unmanaged.operationType)
            assertEquals(SyncState.UNMANAGED, unmanaged.state)
            assertTrue(unmanaged.differences.any { it.fieldPath == "command" })
            // 两侧均明确使用 Literal，结构化差异必须忠实展示用户配置，而不是根据字段名自动脱敏。
            assertTrue(unmanaged.differences.toString().contains("source-secret"))
            assertTrue(unmanaged.differences.toString().contains("target-secret"))

            val skillPlanningService = SyncPlanningService(
                projectRepository = projectRepository,
                centralArtifactRepository = centralRepository,
                subscriptionRepository = subscriptionRepository,
            )
            assertTrue(skillPlanningService.buildAllPlans().isEmpty())
            assertTrue(skillPlanningService.buildPlan(targetProject.id).operations.isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建 Maven 项目和一个 Codex Skill，并返回后续升级时需要修改的 SKILL.md。 */
    private fun createProjectWithSkill(root: Path, skillName: String, body: String): Path {
        createEmptyProject(root)
        val skillFile = root.resolve(".agents/skills/$skillName/SKILL.md")
        write(skillFile, skillContent(skillName, body))
        return skillFile
    }

    /**
     * 创建 Maven 与 IntelliJ IDEA 标记的空项目，作为未来同步目标。
     *
     * `.idea` 只用于满足“允许登记空 IDE 项目”的候选策略，扫描器会忽略其内部内容。
     */
    private fun createEmptyProject(root: Path) {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        Files.createDirectories(root.resolve(".idea"))
    }

    /** 创建父目录并写入测试内容；所有路径均由临时根派生。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }

    /** 生成具有相同 frontmatter 名称、不同正文版本的 Skill 内容。 */
    private fun skillContent(name: String, body: String): String =
        "---\nname: $name\n---\n# $body"
}
