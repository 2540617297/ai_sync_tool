package com.ttxp.aisync.application

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 验证 MCP 移除日志只允许打开应用统一备份根内真实存在的 before 文件。 */
class OperationsDashboardRemovalBackupTest {
    /**
     * 场景：统一批次目录中存在经过审计记录的 before.json，同时外部目录也存在普通文件。
     * 预期：根内备份通过并保持规范路径；根外路径即使真实存在也被拒绝，数据库路径不能扩大打开范围。
     */
    @Test
    fun `accepts only existing removal backup inside trusted root`() {
        val temp = Files.createTempDirectory("operations-removal-backup-boundary-test")
        try {
            val backupRoot = Files.createDirectories(temp.resolve("backups"))
            val inside = backupRoot.resolve("operations/batch/project/02-mcp/server/before.json")
            Files.createDirectories(inside.parent)
            Files.writeString(inside, "{}")
            val outside = temp.resolve("outside.json")
            Files.writeString(outside, "{}")

            assertEquals(inside.toAbsolutePath().normalize(), validateMcpRemovalBackupFile(backupRoot, inside))
            assertFailsWith<IllegalArgumentException> { validateMcpRemovalBackupFile(backupRoot, outside) }
            assertFailsWith<IllegalArgumentException> {
                validateMcpRemovalBackupFile(backupRoot, backupRoot.resolve("missing/before.json"))
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
