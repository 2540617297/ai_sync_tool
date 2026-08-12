package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 验证 V7 MCP 日志能够在应用重启后恢复危险移动窗口或完成已经提交的新版本。 */
class McpSyncRecoveryServiceTest {
    /**
     * 分别模拟进程在 TARGET_MOVED 和 NEW_TARGET_INSTALLED 后直接退出，且新基线尚未提交。
     * 预期：启动恢复只领取 MCP 作业，优先使用 rollback 倒序恢复旧共享文件并标记 ROLLED_BACK。
     */
    @Test
    fun `recovers target-moved and new-installed crash windows`() {
        listOf(SyncExecutionStage.TARGET_MOVED, SyncExecutionStage.NEW_TARGET_INSTALLED).forEach { crashStage ->
            RecoveryFixture().use { fixture ->
                val original = Files.readString(fixture.targetFile)
                fixture.simulateInterruptedWrite(crashStage, commitBaseline = false)
                if (crashStage == SyncExecutionStage.TARGET_MOVED) {
                    assertTrue(Files.notExists(fixture.targetFile), "TARGET_MOVED 夹具必须把正式目标留空")
                } else {
                    assertTrue(Files.readString(fixture.targetFile) != original, "NEW_TARGET_INSTALLED 夹具必须已安装新文件")
                }

                val recovered = fixture.execution.recoverInterruptedJobs()

                assertEquals(1, recovered.size)
                assertEquals(SyncJobStatus.ROLLED_BACK, recovered.single().job.status)
                assertEquals(ArtifactType.MCP, recovered.single().job.artifactType)
                assertEquals(original, Files.readString(fixture.targetFile))
                assertTrue(fixture.jobs.listInterruptedJobs(ArtifactType.SKILL).isEmpty())
            }
        }
    }

    /**
     * 模拟新文件已验证且双 Hash 基线已经事务提交，但进程在作业标记 SUCCEEDED 前退出。
     * 预期：启动恢复验证文件、Server 和基线完全一致后保留新版本，只补齐成功日志而不回滚。
     */
    @Test
    fun `finalizes verified mcp write when baseline was committed`() {
        RecoveryFixture().use { fixture ->
            val original = Files.readString(fixture.targetFile)
            fixture.simulateInterruptedWrite(SyncExecutionStage.VERIFIED, commitBaseline = true)
            val installed = Files.readString(fixture.targetFile)
            assertTrue(installed != original)

            val recovered = fixture.execution.recoverInterruptedJobs()

            assertEquals(SyncJobStatus.SUCCEEDED, recovered.single().job.status)
            assertEquals(installed, Files.readString(fixture.targetFile))
            assertEquals(SyncExecutionStage.SUCCEEDED, recovered.single().records.single().stage)
        }
    }

    /** 创建完整中央导入、订阅、计划和 V7 日志夹具，并提供精确崩溃现场构造方法。 */
    private class RecoveryFixture : AutoCloseable {
        private val temp = Files.createTempDirectory("mcp-recovery-test")
        private val workspace = Files.createDirectories(temp.resolve("workspace"))
        private val sourceRoot = createProject(workspace.resolve("source"))
        private val targetRoot = createProject(workspace.resolve("target"))
        private val database = SqliteDatabase(temp.resolve("data/sync.db"))
        private val projects = SqliteProjectRepository(database)
        private val central = SqliteCentralArtifactRepository(database)
        private val subscriptions = SqliteSyncSubscriptionRepository(database)
        val jobs = SqliteSyncExecutionRepository(database)
        private val files = SafeDirectoryOperations()
        private val hasher = FileHasher()
        private val parser = McpConfigurationParser()
        private val codec = McpCanonicalCodec()
        private val targetProjectId: String
        private val planning: McpSyncPlanningService
        val targetFile: Path = targetRoot.resolve(".cursor/mcp.json")
        val execution: McpSyncExecutionService

        init {
            write(
                sourceRoot.resolve(".cursor/mcp.json"),
                """{"mcpServers":{"database":{"command":"new-command","centralOnly":"central"}}}""",
            )
            write(
                targetFile,
                """{"theme":"dark","mcpServers":{"database":{"command":"old-command","targetOnly":"target"},"other":{"command":"keep"}}}""",
            )
            val workspaceService = ProjectWorkspaceService(projects)
            workspaceService.registerDirectoryAsProject(sourceRoot, workspace, refreshAfterRegistration = true)
            val targetProject = workspaceService.registerDirectoryAsProject(targetRoot, workspace, refreshAfterRegistration = true)
            targetProjectId = targetProject.id
            val centralService = CentralArtifactService(central, CentralRegistryStorage(temp.resolve("registry")))
            val occurrence = centralService.listMcpServerOccurrences()
                .single { it.sourcePath.toAbsolutePath().normalize() == sourceRoot.resolve(".cursor/mcp.json").toAbsolutePath().normalize() }
            val imported = centralService.importLocalMcpServer(occurrence)
            planning = McpSyncPlanningService(projects, central, subscriptions)
            planning.subscribe(targetProjectId, imported.artifact.id, ToolType.CURSOR)
            execution = McpSyncExecutionService(
                planning,
                subscriptions,
                jobs,
                McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")),
            )
        }

        /**
         * 按生产日志顺序构造中断现场；故意不调用执行服务 catch/finally，等价于 JVM 被强制终止。
         */
        fun simulateInterruptedWrite(crashStage: SyncExecutionStage, commitBaseline: Boolean) {
            require(crashStage in setOf(
                SyncExecutionStage.TARGET_MOVED,
                SyncExecutionStage.NEW_TARGET_INSTALLED,
                SyncExecutionStage.VERIFIED,
            )) { "测试只支持三个明确崩溃阶段" }
            val plan = planning.buildPlan(targetProjectId)
            val operation = plan.operations.single()
            val job = jobs.createMcpJob(plan)
            val record = jobs.loadJob(job.id).second.single()
            val oldHash = hasher.hash(targetFile)
            val backup = temp.resolve("backups/${job.id}/before.json")
            val staging = targetFile.resolveSibling(".${targetFile.fileName}.staging-${job.id}")
            val rollback = targetFile.resolveSibling(".${targetFile.fileName}.rollback-${job.id}")
            val desired = """{"theme":"dark","mcpServers":{"database":{"command":"new-command","targetOnly":"target","centralOnly":"central"},"other":{"command":"keep"}}}"""

            jobs.updateJob(job.id, SyncJobStatus.APPLYING)
            jobs.updateOperation(
                record.id,
                SyncExecutionStage.PREPARING,
                backupPath = backup,
                stagingPath = staging,
                rollbackPath = rollback,
                expectedContainerHash = oldHash,
            )
            files.copyTree(targetFile, backup)
            jobs.updateOperation(record.id, SyncExecutionStage.BACKED_UP)
            Files.writeString(staging, desired)
            val newFileHash = hasher.hash(staging)
            val newServerHash = codec.encode(parser.parse(ToolType.CURSOR, staging).document.servers.single { it.name == "database" }).contentHash
            jobs.updateOperation(
                record.id,
                SyncExecutionStage.STAGING_READY,
                actualContainerHash = newFileHash,
            )
            NioAtomicPathMover.move(targetFile, rollback)
            jobs.updateOperation(record.id, SyncExecutionStage.TARGET_MOVED)
            if (crashStage == SyncExecutionStage.TARGET_MOVED) return

            NioAtomicPathMover.move(staging, targetFile)
            jobs.updateOperation(
                record.id,
                SyncExecutionStage.NEW_TARGET_INSTALLED,
                actualContainerHash = newFileHash,
            )
            if (crashStage == SyncExecutionStage.NEW_TARGET_INSTALLED) return

            jobs.updateOperation(
                record.id,
                SyncExecutionStage.VERIFIED,
                actualTargetHash = newServerHash,
                actualContainerHash = newFileHash,
            )
            if (commitBaseline) {
                subscriptions.saveBaseline(
                    SyncBaseline(
                        subscriptionId = operation.subscriptionId,
                        artifactVersionId = operation.activeVersionId,
                        centralHash = operation.centralHash,
                        targetHash = newServerHash,
                        syncedAt = Instant.now(),
                    ),
                )
            }
        }

        override fun close() {
            temp.toFile().deleteRecursively()
        }

        /** 创建最小 Maven/IDE 项目。 */
        private fun createProject(root: Path): Path {
            Files.createDirectories(root)
            Files.writeString(root.resolve("pom.xml"), "<project />")
            Files.createDirectories(root.resolve(".idea"))
            return root
        }

        /** 创建父目录并写入测试文件。 */
        private fun write(path: Path, content: String) {
            Files.createDirectories(path.parent)
            Files.writeString(path, content)
        }
    }
}
