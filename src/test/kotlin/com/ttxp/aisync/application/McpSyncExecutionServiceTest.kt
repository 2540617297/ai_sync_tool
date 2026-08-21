package com.ttxp.aisync.application

import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证中央 MCP 导入、订阅、接管授权、安全局部写入和差异基线形成的完整应用服务链路。 */
class McpSyncExecutionServiceTest {
    /**
     * 场景：目标 Cursor 已有同名未受管 Server、其它 Server、顶层配置和目标专属未知字段。
     * 预期：无授权时完全阻断；精确授权后只更新同名 Server，保留所有未知内容并提交中央/目标
     * 不同 Hash 的可信基线；再次规划应为 IN_SYNC，而不是把保留字段误判成本地修改。
     */
    @Test
    fun `executes authorized cursor takeover and records distinct safe baseline`() {
        val temp = Files.createTempDirectory("mcp-execution-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val source = createProject(workspace.resolve("source"))
            write(
                source.resolve(".cursor/mcp.json"),
                """{"mcpServers":{"database":{"command":"new-command","args":["--readonly"],"centralOnly":"central"}}}""",
            )
            val target = createProject(workspace.resolve("target"))
            val targetMcp = target.resolve(".cursor/mcp.json")
            val originalTarget = """{"theme":"dark","mcpServers":{"database":{"command":"old-command","targetOnly":"target"},"other":{"command":"keep-command"}}}"""
            write(targetMcp, originalTarget)

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projects = SqliteProjectRepository(database)
            val central = SqliteCentralArtifactRepository(database)
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projects)
            // 本测试关注执行协议，使用手动登记消除工作区候选发现策略对夹具数量的影响。
            workspaceService.registerDirectoryAsProject(source, workspace, refreshAfterRegistration = true)
            val targetProject = workspaceService.registerDirectoryAsProject(target, workspace, refreshAfterRegistration = true)
            val centralService = CentralArtifactService(central, CentralRegistryStorage(temp.resolve("registry")))
            val sourceOccurrence = centralService.listMcpServerOccurrences()
                .firstOrNull { it.sourcePath.toAbsolutePath().normalize() == source.resolve(".cursor/mcp.json").toAbsolutePath().normalize() }
                ?: error("未找到来源 MCP；已发现：${centralService.listMcpServerOccurrences().map { it.projectName to it.sourcePath }}")
            val imported = centralService.importLocalMcpServer(sourceOccurrence)
            val planning = McpSyncPlanningService(projects, central, subscriptions)
            val subscription = planning.subscribe(targetProject.id, imported.artifact.id, ToolType.CURSOR)
            val plan = planning.buildPlan(targetProject.id)
            val operation = plan.operations.singleOrNull() ?: error("首次 MCP 计划操作数异常：${plan.operations}")
            assertEquals(SyncState.UNMANAGED, operation.state)

            val executionJournal = SqliteSyncExecutionRepository(database)
            val rejectingExecution = McpSyncExecutionService(
                planningService = planning,
                subscriptionRepository = subscriptions,
                executionRepository = executionJournal,
                writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("rejecting-backups")),
                toolValidator = McpPostWriteValidator { _, _, _ ->
                    McpToolValidationResult(
                        McpToolValidationStatus.SERVER_NOT_VISIBLE,
                        "测试模拟项目配置未被工具加载。",
                    )
                },
            )
            // 未授权在写入前阻断；用户显式启用 CLI 强验收时，工具自身未确认 Server 可见仍必须恢复
            // 旧文件且不提交基线。默认授权路径跳过 CLI，只以应用内写入、解析和 Hash 校验作为成功条件。
            assertFailsWith<IllegalArgumentException> { rejectingExecution.execute(plan) }
            assertEquals(originalTarget, Files.readString(targetMcp))
            assertFailsWith<McpToolValidationException> {
                rejectingExecution.execute(
                    plan,
                    McpSyncExecutionApproval(
                        unmanagedOverwriteSubscriptionIds = setOf(subscription.id),
                        validateWithCli = true,
                    ),
                )
            }
            assertEquals(originalTarget, Files.readString(targetMcp))
            assertEquals(SyncState.UNMANAGED, planning.buildPlan(targetProject.id).operations.single().state)
            assertEquals(SyncJobStatus.ROLLED_BACK, executionJournal.listRecentJobs().first().status)

            val result = rejectingExecution.execute(
                plan,
                McpSyncExecutionApproval(setOf(subscription.id)),
                batchId = "mixed-confirmation",
            )
            val json = ObjectMapper().readTree(targetMcp.toFile())
            assertEquals("dark", json.path("theme").asText())
            assertEquals("keep-command", json.path("mcpServers").path("other").path("command").asText())
            assertEquals("target", json.path("mcpServers").path("database").path("targetOnly").asText())
            assertEquals("central", json.path("mcpServers").path("database").path("centralOnly").asText())
            assertEquals("new-command", json.path("mcpServers").path("database").path("command").asText())
            assertEquals(1, result.writes.size)
            assertEquals(1, result.baselines.size)
            assertTrue(result.validations.isEmpty())
            val baseline = result.baselines.singleOrNull() ?: error("执行结果基线数异常：${result.baselines}")
            val writeResult = result.writes.singleOrNull() ?: error("执行结果写入数异常：${result.writes}")
            assertNotEquals(baseline.centralHash, baseline.targetHash)
            assertTrue(Files.isRegularFile(assertNotNull(writeResult.backupPath)))

            val afterPlan = planning.buildPlan(targetProject.id)
            val after = afterPlan.operations.singleOrNull() ?: error("写后 MCP 计划操作数异常：${afterPlan.operations}")
            assertEquals(SyncState.IN_SYNC, after.state)
            assertEquals(SyncOperationType.NO_CHANGE, after.operationType)
            val recentJobs = executionJournal.listRecentJobs()
            assertEquals(SyncJobStatus.SUCCEEDED, recentJobs.first().status)
            assertEquals(ArtifactType.MCP, recentJobs.first().artifactType)
            assertTrue(executionJournal.listInterruptedJobs(ArtifactType.SKILL).isEmpty())
            assertTrue(executionJournal.listInterruptedJobs(ArtifactType.MCP).isEmpty())

            // 操作日志回滚必须使用统一批次目录中的 before 文件，并恢复执行前未受管共享配置与空基线。
            val successfulJob = recentJobs.first()
            assertEquals("mixed-confirmation", successfulJob.batchId)
            val successfulRecord = executionJournal.loadJob(successfulJob.id).second.single()
            assertNotNull(successfulRecord.installedContainerHash)
            assertTrue(
                assertNotNull(successfulRecord.backupPath).startsWith(
                    temp.resolve("rejecting-backups/operations").resolve(successfulJob.batchId),
                ),
            )
            OperationHistoryRollbackService(
                executionRepository = executionJournal,
                projectRepository = projects,
                backupRoot = temp.resolve("backups"),
            ).rollbackBatch(successfulJob.batchId)
            assertEquals(originalTarget, Files.readString(targetMcp))
            assertEquals(SyncJobStatus.REVERTED, executionJournal.loadJob(successfulJob.id).first.status)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 stdio Server 带有 Codex 默认开关 enabled=true、required=false，并订阅到尚无
     * `.mcp.json` 的 Claude Code 项目。
     * 预期：规划生成 CREATE 且不报兼容性冲突；执行时省略两个 Codex 字段、创建合法 Claude 配置并
     * 提交基线，写后重新规划仍为 IN_SYNC。
     */
    @Test
    fun `creates and validates claude project mcp through shared safety protocol`() {
        val temp = Files.createTempDirectory("mcp-claude-execution-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val source = createProject(workspace.resolve("source"))
            write(
                source.resolve(".mcp.json"),
                """{"mcpServers":{"docs":{"type":"stdio","command":"docs-mcp","args":["--safe"],"enabled":true,"required":false}}}""",
            )
            val target = createProject(workspace.resolve("target"))
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projects = SqliteProjectRepository(database)
            val central = SqliteCentralArtifactRepository(database)
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projects)
            workspaceService.registerDirectoryAsProject(source, workspace, refreshAfterRegistration = true)
            val targetProject = workspaceService.registerDirectoryAsProject(target, workspace, refreshAfterRegistration = true)
            val centralService = CentralArtifactService(central, CentralRegistryStorage(temp.resolve("registry")))
            val occurrence = centralService.listMcpServerOccurrences()
                .single { it.sourcePath.toAbsolutePath().normalize() == source.resolve(".mcp.json").toAbsolutePath().normalize() }
            val imported = centralService.importLocalMcpServer(occurrence)
            val planning = McpSyncPlanningService(projects, central, subscriptions)
            planning.subscribe(targetProject.id, imported.artifact.id, ToolType.CLAUDE)
            val plan = planning.buildPlan(targetProject.id)
            val operation = plan.operations.single()

            assertEquals(SyncOperationType.CREATE, operation.operationType)
            assertEquals(SyncState.MISSING, operation.state)
            assertFalse(operation.warnings.any { it.contains("只读") })
            assertFalse(operation.warnings.any { it.contains("enabled") || it.contains("required") })

            var cliCalled = false
            val execution = McpSyncExecutionService(
                planningService = planning,
                subscriptionRepository = subscriptions,
                executionRepository = SqliteSyncExecutionRepository(database),
                writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")),
                toolValidator = McpPostWriteValidator { _, _, _ ->
                    cliCalled = true
                    McpToolValidationResult(McpToolValidationStatus.COMMAND_FAILED, "默认执行不应调用 CLI。")
                },
            )

            val result = execution.execute(plan)
            val targetConfig = target.resolve(".mcp.json")
            val json = ObjectMapper().readTree(targetConfig.toFile())
            assertEquals("stdio", json.path("mcpServers").path("docs").path("type").asText())
            assertEquals("docs-mcp", json.path("mcpServers").path("docs").path("command").asText())
            assertFalse(json.path("mcpServers").path("docs").has("enabled"))
            assertFalse(json.path("mcpServers").path("docs").has("required"))
            assertTrue(result.validations.isEmpty())
            assertFalse(cliCalled)
            assertEquals(SyncState.IN_SYNC, planning.buildPlan(targetProject.id).operations.single().state)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同步计划中的 Cursor MCP 与中央命令不同，共享文件还包含其它 Server 和顶层设置。
     * 预期：按需 Diff 只返回当前 Server 的项目值与中央值；计划生成后即使只修改其它 Server，也因
     * 整文件 Hash 漂移拒绝继续展示旧计划 Diff，避免把新现场内容混入已经确认的计划。
     */
    @Test
    fun `builds single server diff preview and rejects shared file drift`() {
        val temp = Files.createTempDirectory("mcp-diff-preview-test")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val source = createProject(workspace.resolve("source"))
            write(
                source.resolve(".cursor/mcp.json"),
                """{"mcpServers":{"database":{"command":"central-command","args":["--readonly"]}}}""",
            )
            val target = createProject(workspace.resolve("target"))
            val targetConfig = target.resolve(".cursor/mcp.json")
            write(
                targetConfig,
                """{"theme":"dark","mcpServers":{"database":{"command":"project-command"},"other":{"command":"keep-command"}}}""",
            )

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projects = SqliteProjectRepository(database)
            val central = SqliteCentralArtifactRepository(database)
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projects)
            workspaceService.registerDirectoryAsProject(source, workspace, refreshAfterRegistration = true)
            val targetProject = workspaceService.registerDirectoryAsProject(
                target,
                workspace,
                refreshAfterRegistration = true,
            )
            val centralService = CentralArtifactService(central, CentralRegistryStorage(temp.resolve("registry")))
            val sourceOccurrence = centralService.listMcpServerOccurrences().single { occurrence ->
                occurrence.sourcePath.toAbsolutePath().normalize() ==
                    source.resolve(".cursor/mcp.json").toAbsolutePath().normalize()
            }
            val imported = centralService.importLocalMcpServer(sourceOccurrence)
            val planning = McpSyncPlanningService(projects, central, subscriptions)
            planning.subscribe(targetProject.id, imported.artifact.id, ToolType.CURSOR)
            val operation = planning.buildPlan(targetProject.id).operations.single()

            val preview = planning.buildDiffPreview(operation)
            assertTrue(preview.sourceCanonicalText.contains("project-command"))
            assertTrue(preview.centralCanonicalText.contains("central-command"))
            assertFalse(preview.sourceCanonicalText.contains("keep-command"))
            assertFalse(preview.sourceCanonicalText.contains("theme"))
            assertTrue(preview.differences.any { difference -> difference.fieldPath == "command" })

            // 其它 Server 不是视觉 Diff 内容，但共享文件仍是 writer 的并发边界，变化后旧计划必须失效。
            write(
                targetConfig,
                """{"theme":"dark","mcpServers":{"database":{"command":"project-command"},"other":{"command":"changed-command"}}}""",
            )
            val error = assertFailsWith<IllegalStateException> { planning.buildDiffPreview(operation) }
            assertTrue(error.message.orEmpty().contains("共享配置文件已变化"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建可被自动登记的最小 Maven/IDE 项目。 */
    private fun createProject(root: Path): Path {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        Files.createDirectories(root.resolve(".idea"))
        return root
    }

    /** 创建父目录并写入测试文本。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
