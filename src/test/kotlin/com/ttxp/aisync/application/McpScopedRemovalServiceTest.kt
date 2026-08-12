package com.ttxp.aisync.application

import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.McpRemovalAuditStatus
import com.ttxp.aisync.domain.McpRemovalScope
import com.ttxp.aisync.domain.McpServerOccurrence
import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpConfigurationRemovalFailedException
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.McpWriteFaultInjector
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteMcpRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证作用域删除服务只能修改三工具标准入口，并把现场并发证据交给安全 writer。 */
class McpScopedRemovalServiceTest {
    /**
     * 场景：Cursor 用户级共享配置包含目标和另一个 Server。
     * 预期：计划明确标记用户级作用域；执行只删除目标 Server，保留共享文件、其它 Server 和备份。
     */
    @Test
    fun `plans and removes one user level cursor server`() {
        val temp = Files.createTempDirectory("mcp-user-removal-service-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val target = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(target.parent)
            Files.writeString(
                target,
                """{"mcpServers":{"docs":{"command":"docs-mcp","env":{"DOCS_TOKEN":"${'$'}{env:DOCS_TOKEN}"}},"keep":{"command":"keep-mcp"}}}""",
            )
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val repository = SqliteProjectRepository(database)
            val auditRepository = SqliteMcpRemovalAuditRepository(database)
            val service = McpScopedRemovalService(
                projectRepository = repository,
                userHome = userHome,
                writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")),
                auditRepository = auditRepository,
            )

            val plan = service.planUserRemoval(ToolType.CURSOR, "docs")
            val result = service.execute(plan)

            assertEquals(McpRemovalScope.USER, plan.scope)
            assertEquals(target.toAbsolutePath().normalize(), plan.targetPath)
            assertTrue(plan.targetFileBeforeText.contains("docs-mcp"))
            assertTrue(plan.targetFileBeforeText.contains("keep-mcp"))
            assertTrue(plan.targetFileBeforeText.contains("DOCS_TOKEN"))
            assertFalse(plan.targetFileBeforeText.contains("actual-secret-value"))
            assertFalse(plan.targetFileAfterText.contains("docs-mcp"))
            assertFalse(plan.targetFileAfterText.contains("DOCS_TOKEN"))
            assertTrue(plan.targetFileAfterText.contains("keep-mcp"))
            assertEquals(listOf("keep"), plan.preservedServerNames)
            val json = ObjectMapper().readTree(target.toFile())
            assertFalse(json.path("mcpServers").has("docs"))
            assertEquals("keep-mcp", json.path("mcpServers").path("keep").path("command").asText())
            assertTrue(Files.isRegularFile(result.backupPath))
            val audit = auditRepository.listRecent().single()
            assertEquals(McpRemovalAuditStatus.SUCCEEDED, audit.status)
            assertEquals(McpRemovalScope.USER, audit.scope)
            assertEquals(ToolType.CURSOR, audit.tool)
            assertEquals("docs", audit.serverName)
            assertEquals(result.installedFileHash, audit.installedFileHash)
            assertEquals(result.backupPath, audit.backupPath)
            assertEquals("before.json", result.backupPath.fileName.toString())
            assertTrue(result.backupPath.startsWith(SyncBackupLayout.batchDirectory(temp.resolve("backups"), audit.id)))
            assertEquals(audit, auditRepository.findById(audit.id))
            assertEquals(null, audit.projectId)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：登记项目的 Cursor MCP 共享配置包含待删除 Server。
     * 预期：项目级删除成功，审计保留项目身份、作用域、执行前双 Hash、写后文件 Hash 与备份路径；
     * 不依赖同步订阅，也不把项目记录作为外键生命周期的一部分。
     */
    @Test
    fun `audits successful project level removal with project snapshot`() {
        val temp = Files.createTempDirectory("mcp-project-removal-audit-test")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("project"))
            val target = projectRoot.resolve(".cursor/mcp.json")
            Files.createDirectories(target.parent)
            Files.writeString(target, """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""")
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val projects = SqliteProjectRepository(database)
            val project = projects.upsertProject(
                WorkspaceProjectCandidate("audit-project", projectRoot, ProjectBuildSystem.UNKNOWN, "test"),
                projectRoot,
            )
            val audits = SqliteMcpRemovalAuditRepository(database)
            val parser = McpConfigurationParser()
            val server = parser.parse(ToolType.CURSOR, target).document.servers.single()
            val service = McpScopedRemovalService(
                projectRepository = projects,
                userHome = temp.resolve("user"),
                writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")),
                auditRepository = audits,
            )
            val plan = service.planProjectRemoval(
                McpServerOccurrence(
                    projectId = project.id,
                    projectName = project.name,
                    tool = ToolType.CURSOR,
                    sourcePath = target,
                    sourceChecksum = com.ttxp.aisync.infrastructure.FileHasher().hash(target),
                    server = server,
                    warnings = emptyList(),
                ),
            )

            val result = service.execute(plan)

            val audit = audits.listRecent().single()
            assertEquals(McpRemovalAuditStatus.SUCCEEDED, audit.status)
            assertEquals(McpRemovalScope.PROJECT, audit.scope)
            assertEquals(project.id, audit.projectId)
            assertEquals(project.name, audit.projectName)
            assertEquals(plan.expectedFileHash, audit.expectedFileHash)
            assertEquals(plan.expectedServerHash, audit.expectedServerHash)
            assertTrue(plan.targetFileBeforeText.contains("docs-mcp"))
            assertFalse(plan.targetFileAfterText.contains("docs-mcp"))
            assertTrue(plan.preservedServerNames.isEmpty())
            assertEquals(result.installedFileHash, audit.installedFileHash)
            assertEquals("before.json", audit.backupPath?.fileName?.toString())
            assertTrue(requireNotNull(audit.backupPath).startsWith(SyncBackupLayout.batchDirectory(temp.resolve("backups"), audit.id)))
            assertNotNull(audit.completedAt)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户确认删除后，共享配置在执行前被外部修改。
     * 预期：双 Hash 复核拒绝写入，目标保留外部新内容，并持久化 FAILED 审计和安全错误摘要；失败记录
     * 不伪造写后 Hash 或备份路径。
     */
    @Test
    fun `audits failed user removal when configuration changes after planning`() {
        val temp = Files.createTempDirectory("mcp-user-removal-failure-audit-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val target = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(target.parent)
            Files.writeString(target, """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""")
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val audits = SqliteMcpRemovalAuditRepository(database)
            val service = McpScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                userHome = userHome,
                writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")),
                auditRepository = audits,
            )
            val plan = service.planUserRemoval(ToolType.CURSOR, "docs")
            Files.writeString(target, """{"mcpServers":{"docs":{"command":"externally-changed"}}}""")

            assertFailsWith<IllegalStateException> { service.execute(plan) }

            val audit = audits.listRecent().single()
            assertEquals(McpRemovalAuditStatus.FAILED, audit.status)
            assertTrue(audit.errorMessage.orEmpty().contains("确认后已变化"))
            assertEquals(null, audit.installedFileHash)
            assertEquals(null, audit.backupPath)
            assertEquals("externally-changed", ObjectMapper().readTree(target.toFile())
                .path("mcpServers").path("docs").path("command").asText())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户级 MCP 已生成统一 before.json，安装新文件后出现故障并自动恢复目标。
     * 预期：失败审计仍保存经过旧文件 Hash 验证的统一备份路径，路径位于审计 ID 对应批次目录；
     * 目标恢复原文，日志可用于打开备份目录，但不会获得同步基线回滚授权。
     */
    @Test
    fun `records unified before backup when removal fails after installation`() {
        val temp = Files.createTempDirectory("mcp-removal-failed-backup-audit-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val target = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(target.parent)
            val original = """{"mcpServers":{"docs":{"command":"docs-mcp"},"keep":{"command":"keep-mcp"}}}"""
            Files.writeString(target, original)
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val audits = SqliteMcpRemovalAuditRepository(database)
            val service = McpScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                userHome = userHome,
                writer = McpSafeConfigurationWriter(
                    backupRoot = temp.resolve("backups"),
                    faultInjector = McpWriteFaultInjector { throw IllegalStateException("injected-removal-failure") },
                ),
                auditRepository = audits,
            )
            val plan = service.planUserRemoval(ToolType.CURSOR, "docs")

            val error = assertFailsWith<McpConfigurationRemovalFailedException> { service.execute(plan) }

            val audit = audits.listRecent().single()
            assertTrue(error.message.orEmpty().contains("injected-removal-failure"))
            assertEquals(McpRemovalAuditStatus.FAILED, audit.status)
            assertEquals(original, Files.readString(target))
            val backup = requireNotNull(audit.backupPath)
            assertEquals("before.json", backup.fileName.toString())
            assertTrue(backup.startsWith(SyncBackupLayout.batchDirectory(temp.resolve("backups"), audit.id)))
            assertTrue(Files.isRegularFile(backup))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
