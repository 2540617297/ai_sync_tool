package com.ttxp.aisync.infrastructure

import java.nio.file.AccessDeniedException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Skill 目录移除对 Windows 瞬时占用只做有限安全重试，且始终保持严格原子移动。 */
class SkillSafeRemovalWriterTest {
    /**
     * 场景：前两次严格原子移动被 Windows 临时句柄以 AccessDenied 拒绝，第三次句柄已经释放。
     * 预期：只在源仍存在、隔离目标不存在时重试；最终完成移除并保留完整备份，没有降级为复制删除。
     */
    @Test
    fun `retries transient windows access denial before removing directory`() {
        val temp = Files.createTempDirectory("skill-removal-access-retry-test")
        try {
            val root = Files.createDirectories(temp.resolve("project"))
            val target = Files.createDirectories(root.resolve(".codex/skills/review"))
            Files.writeString(target.resolve("SKILL.md"), "# review")
            val expectedHash = FileHasher().hash(target)
            var attempts = 0
            val mover = AtomicPathMover { source, destination ->
                attempts++
                if (attempts < 3) {
                    throw AccessDeniedException(source.toString(), destination.toString(), "文件正被另一进程使用")
                }
                NioAtomicPathMover.move(source, destination)
            }
            val writer = SkillSafeRemovalWriter(
                backupRoot = temp.resolve("backups"),
                atomicMover = mover,
                retryDelay = { /* 测试不等待真实退避时间，只验证重试状态机。 */ },
            )

            val result = writer.remove(
                SkillDirectoryRemovalRequest(
                    rootPath = root,
                    targetPath = target,
                    skillName = "review",
                    expectedDirectoryHash = expectedHash,
                    auditId = "retry-audit",
                    scopeDisplayName = "project",
                ),
            )

            assertEquals(3, attempts)
            assertFalse(Files.exists(target))
            assertTrue(Files.isRegularFile(result.backupPath.resolve("SKILL.md")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Windows 三次都拒绝目录重命名。
     * 预期：目标保持原位、完整备份仍存在，异常提供关闭占用程序后重试的中文操作提示。
     */
    @Test
    fun `reports actionable error after persistent windows access denial`() {
        val temp = Files.createTempDirectory("skill-removal-access-failure-test")
        try {
            val root = Files.createDirectories(temp.resolve("project"))
            val target = Files.createDirectories(root.resolve(".codex/skills/review"))
            Files.writeString(target.resolve("SKILL.md"), "# review")
            val expectedHash = FileHasher().hash(target)
            var attempts = 0
            val writer = SkillSafeRemovalWriter(
                backupRoot = temp.resolve("backups"),
                atomicMover = AtomicPathMover { source, destination ->
                    attempts++
                    throw AccessDeniedException(source.toString(), destination.toString(), "文件正被另一进程使用")
                },
                retryDelay = { /* 测试不等待真实退避时间。 */ },
            )

            val failure = runCatching {
                writer.remove(
                    SkillDirectoryRemovalRequest(
                        rootPath = root,
                        targetPath = target,
                        skillName = "review",
                        expectedDirectoryHash = expectedHash,
                        auditId = "failure-audit",
                        scopeDisplayName = "project",
                    ),
                )
            }.exceptionOrNull()

            assertEquals(3, attempts)
            assertTrue(Files.isDirectory(target))
            assertTrue(failure is SkillDirectoryRemovalFailedException)
            assertTrue(failure.message.orEmpty().contains("请关闭正在使用该 Skill 的程序后重试"))
            assertTrue(Files.isDirectory(failure.backupPath))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
