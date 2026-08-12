package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ArtifactType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证统一备份目录既适合人工浏览，又保持批次、项目事务和物理操作之间的稳定隔离。
 *
 * 测试只计算路径，不创建目录或文件；因此不会触碰用户真实备份、项目内容或操作日志数据库。
 */
class SyncBackupLayoutTest {
    /**
     * 场景：同一批次中的 Skill 写入属于一个名称明确的项目和制品。
     * 预期：目录按“项目 → 有序协议 → 制品”展开，完整内部 UUID 只留下 8 位短后缀。
     */
    @Test
    fun `builds a human readable project type and artifact hierarchy`() {
        val backupRoot = Path.of("build", "test-backups")
        val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, "batch-20260724")

        val operationDirectory = SyncBackupLayout.operationDirectory(
            backupRoot = backupRoot,
            batchId = "batch-20260724",
            jobId = "abcdef12-3456-7890-abcd-ef1234567890",
            projectName = "WMS Service",
            artifactType = ArtifactType.SKILL,
            artifactName = "release-note",
            operationId = "12345678-abcd-ef00-1234-567890abcdef",
        )

        assertEquals(
            batchDirectory.resolve("WMS-Service__job-abcdef12/01-skill/release-note__op-12345678"),
            operationDirectory,
        )
        assertTrue(operationDirectory.startsWith(batchDirectory))
    }

    /**
     * 场景：项目和制品显示名包含路径分隔符、空格及父目录符号，并分别产生 MCP、Rule 备份。
     * 预期：外部名称只能形成安全的单层目录，协议目录稳定排序，不能逃出当前批次根。
     */
    @Test
    fun `sanitizes display names and keeps every artifact type inside the batch`() {
        val backupRoot = Path.of("build", "test-backups")
        val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, "batch-safe")

        val mcpDirectory = SyncBackupLayout.operationDirectory(
            backupRoot,
            "batch-safe",
            "job-1234567890",
            " OMS / Core ",
            ArtifactType.MCP,
            "../../filesystem server",
            "operation-abcdef123456",
        )
        val ruleDirectory = SyncBackupLayout.operationDirectory(
            backupRoot,
            "batch-safe",
            "job-1234567890",
            " OMS / Core ",
            ArtifactType.RULE,
            "coding rule",
            "operation-fedcba654321",
        )

        assertEquals(
            batchDirectory.resolve("OMS-Core__job-12345678/02-mcp/filesystem-server__op-abcdef12"),
            mcpDirectory,
        )
        assertEquals(
            batchDirectory.resolve("OMS-Core__job-12345678/03-rule/coding-rule__op-fedcba65"),
            ruleDirectory,
        )
        assertTrue(mcpDirectory.startsWith(batchDirectory))
        assertTrue(ruleDirectory.startsWith(batchDirectory))
    }

    /**
     * 场景：项目和 MCP Server 使用中文显示名。
     * 预期：Unicode 字母保留为可读单层目录，统一布局不会因净化结果为空而阻断项目级移除备份。
     */
    @Test
    fun `preserves unicode letters in readable backup segments`() {
        val backupRoot = Path.of("build", "test-backups")
        val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, "batch-unicode")

        val operationDirectory = SyncBackupLayout.operationDirectory(
            backupRoot,
            "batch-unicode",
            "job-1234567890",
            "库存服务",
            ArtifactType.MCP,
            "文档查询",
            "operation-abcdef123456",
        )

        assertEquals(
            batchDirectory.resolve("库存服务__job-12345678/02-mcp/文档查询__op-abcdef12"),
            operationDirectory,
        )
        assertTrue(operationDirectory.startsWith(batchDirectory))
    }
}
