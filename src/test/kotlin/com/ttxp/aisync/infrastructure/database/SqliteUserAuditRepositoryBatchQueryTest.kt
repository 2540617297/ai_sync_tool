package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import com.ttxp.aisync.domain.UserSkillSyncAuditRecord
import com.ttxp.aisync.domain.UserSkillSyncAuditStatus
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证用户级审计以完整批次查询历史，并让较早的 STARTED 独立进入人工关注候选。
 *
 * 测试使用临时 SQLite，不访问真实用户 Skill 目录或 MCP 配置；记录只包含安全审计元数据。
 */
class SqliteUserAuditRepositoryBatchQueryTest {
    /**
     * 场景：同一 Skill 批次先留下 1 条 STARTED，随后写入 100 条成功记录。
     * 预期：记录级最近 100 条看不到 STARTED，但批次查询仍返回该批次，加载整批后得到 101 条并保留中断状态。
     */
    @Test
    fun `skill batch queries do not truncate started operation`() {
        val temp = Files.createTempDirectory("user-skill-audit-batch-query-test")
        try {
            val repository = SqliteUserSkillSyncAuditRepository(SqliteDatabase(temp.resolve("sync.db")))
            val startedAt = Instant.parse("2026-08-20T00:00:00Z")
            repository.create(skillRecord("skill-started", "skill-batch", startedAt))
            repeat(100) { index ->
                val id = "skill-success-${index.toString().padStart(3, '0')}"
                val createdAt = startedAt.plusSeconds(index.toLong() + 1L)
                repository.create(skillRecord(id, "skill-batch", createdAt))
                repository.markSucceeded(id, "actual-$index", null, createdAt.plusMillis(500))
            }

            assertTrue(repository.listRecent(100).none { record -> record.status == UserSkillSyncAuditStatus.STARTED })
            assertEquals(listOf("skill-batch"), repository.listRecentBatchIds(1))
            assertEquals(listOf("skill-batch"), repository.listStartedBatchIds(100))
            val completeBatch = repository.listByBatchId("skill-batch")
            assertEquals(101, completeBatch.size)
            assertTrue(completeBatch.any { record -> record.status == UserSkillSyncAuditStatus.STARTED })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：较早 MCP 批次保留 STARTED，之后另一个批次产生大量成功记录。
     * 预期：最近批次查询按批次最新时间返回新批次，而 STARTED 查询不受普通历史挤压并返回旧批次。
     */
    @Test
    fun `mcp started batches remain recovery attention candidates`() {
        val temp = Files.createTempDirectory("user-mcp-audit-batch-query-test")
        try {
            val repository = SqliteUserMcpSyncAuditRepository(SqliteDatabase(temp.resolve("sync.db")))
            val startedAt = Instant.parse("2026-08-20T00:00:00Z")
            repository.create(mcpRecord("mcp-started", "interrupted-batch", startedAt))
            repeat(100) { index ->
                val id = "mcp-success-${index.toString().padStart(3, '0')}"
                val createdAt = startedAt.plusSeconds(index.toLong() + 1L)
                repository.create(mcpRecord(id, "recent-batch", createdAt))
                repository.markSucceeded(id, null, createdAt.plusMillis(500))
            }

            assertEquals(listOf("recent-batch"), repository.listRecentBatchIds(1))
            assertEquals(listOf("interrupted-batch"), repository.listStartedBatchIds(100))
            val interruptedBatch = repository.listByBatchId("interrupted-batch")
            assertEquals(UserMcpSyncAuditStatus.STARTED, interruptedBatch.single().status)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建不含正文的用户级 Skill STARTED 测试记录；时间由用例显式控制以验证数据库排序。 */
    private fun skillRecord(id: String, batchId: String, createdAt: Instant): UserSkillSyncAuditRecord =
        UserSkillSyncAuditRecord(
            id = id,
            batchId = batchId,
            artifactId = "artifact-review",
            activeVersionId = "version-review",
            skillName = "review",
            targetTool = ToolType.CODEX,
            targetPath = Path.of("C:/test-user/.codex/skills/review"),
            operationType = SyncOperationType.UPDATE,
            expectedCentralHash = "central-hash",
            expectedTargetHash = "target-hash",
            status = UserSkillSyncAuditStatus.STARTED,
            createdAt = createdAt,
            completedAt = null,
            actualTargetHash = null,
            backupPath = null,
            errorMessage = null,
        )

    /** 创建不含 MCP 正文、密钥和 Hash 的 STARTED 测试记录。 */
    private fun mcpRecord(id: String, batchId: String, createdAt: Instant): UserMcpSyncAuditRecord =
        UserMcpSyncAuditRecord(
            id = id,
            batchId = batchId,
            sourceKind = UserMcpSyncSourceKind.CENTRAL,
            artifactId = "artifact-server",
            activeVersionId = "version-server",
            serverName = "safe-server",
            sourceTool = null,
            targetTool = ToolType.CURSOR,
            targetPath = Path.of("C:/test-user/.cursor/mcp.json"),
            operationType = SyncOperationType.UPDATE,
            status = UserMcpSyncAuditStatus.STARTED,
            createdAt = createdAt,
            completedAt = null,
            backupPath = null,
            errorMessage = null,
        )
}
