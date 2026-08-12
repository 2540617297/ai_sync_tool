package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.SkillRepository
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 GitHub 仓库归档的路径边界，避免远程 ZIP 越过隔离临时目录。 */
class GitHubSkillRepositoryClientTest {
    /** 恶意 `../` 条目必须让整次发现失败，不能部分接受同包内的合法 SKILL.md。 */
    @Test
    fun `rejects repository archive path traversal`() {
        val root = Files.createTempDirectory("github-skill-repository-slip-test")
        try {
            val zip = root.resolve("unsafe.zip")
            ZipOutputStream(Files.newOutputStream(zip), StandardCharsets.UTF_8).use { output ->
                output.putNextEntry(ZipEntry("demo-main/review/SKILL.md"))
                output.write("# Review".toByteArray())
                output.closeEntry()
                output.putNextEntry(ZipEntry("demo-main/../../escaped.txt"))
                output.write("unsafe".toByteArray())
                output.closeEntry()
            }
            val client = GitHubSkillRepositoryClient(
                SkillRepositoryArchiveDownloader { _, destination ->
                    Files.copy(zip, destination)
                    "main"
                },
            )
            val error = assertFailsWith<IllegalArgumentException> { client.download(repository()) }
            assertTrue(error.message.orEmpty().contains("越界"))
            assertFalse(Files.exists(root.resolve("escaped.txt")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** 测试仓库对象只包含公开坐标，不依赖真实数据库或网络。 */
    private fun repository(): SkillRepository = SkillRepository(
        id = "repo-1",
        owner = "example",
        name = "demo",
        branch = "main",
        enabled = true,
        createdAt = Instant.EPOCH,
        updatedAt = Instant.EPOCH,
    )
}
