package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.FileChangeType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证中央快照和目标目录的文件级 Hash Diff，不涉及任何写回操作。 */
class FileDiffServiceTest {
    /**
     * 场景：中央新增一个文件、修改一个公共文件，目标还包含一个中央不存在的旧文件。
     * 预期：分别得到 ADD、MODIFY、DELETE，路径使用 `/` 且按字典序稳定返回。
     */
    @Test
    fun `reports add modify and delete changes`() {
        val temp = Files.createTempDirectory("ai-sync-diff-test")
        try {
            val central = Files.createDirectories(temp.resolve("central"))
            val target = Files.createDirectories(temp.resolve("target"))
            write(central.resolve("SKILL.md"), "new content")
            write(central.resolve("references/new.md"), "new file")
            write(target.resolve("SKILL.md"), "old content")
            write(target.resolve("scripts/obsolete.ps1"), "obsolete")

            val diffs = FileDiffService().compare(central, target)

            assertEquals(
                listOf(
                    "references/new.md" to FileChangeType.ADD,
                    "SKILL.md" to FileChangeType.MODIFY,
                    "scripts/obsolete.ps1" to FileChangeType.DELETE,
                ).sortedBy { it.first },
                diffs.map { it.relativePath to it.changeType },
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建父目录并写入 UTF-8 测试内容；仅作用于临时测试目录。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
