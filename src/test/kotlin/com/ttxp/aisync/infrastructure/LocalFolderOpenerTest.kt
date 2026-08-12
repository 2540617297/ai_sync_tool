package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 验证右键打开目录的路径选择和不存在路径保护，不实际启动 Windows 资源管理器。 */
class LocalFolderOpenerTest {
    /** 目录 Skill 打开自身，单文件 Skill 打开父目录，两者都传入规范化绝对路径。 */
    @Test
    fun `opens directory itself and parent of single file`() {
        val temp = Files.createTempDirectory("ai-sync-folder-opener-test")
        try {
            val opened = mutableListOf<Path>()
            val opener = LocalFolderOpener(opened::add)
            val skillDirectory = Files.createDirectories(temp.resolve("skill"))
            val skillFile = Files.writeString(skillDirectory.resolve("SKILL.md"), "# skill")

            assertEquals(skillDirectory.toAbsolutePath().normalize(), opener.openFolderFor(skillDirectory))
            assertEquals(skillDirectory.toAbsolutePath().normalize(), opener.openFolderFor(skillFile))
            assertEquals(listOf(skillDirectory.toAbsolutePath().normalize(), skillDirectory.toAbsolutePath().normalize()), opened)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 路径已经被删除时必须拒绝启动文件管理器，并保留清晰错误。 */
    @Test
    fun `rejects missing local path`() {
        val missing = Path.of("build/nonexistent-skill-folder").toAbsolutePath().normalize()
        val error = assertFailsWith<IllegalArgumentException> {
            LocalFolderOpener { }.openFolderFor(missing)
        }
        assertEquals("本地 Skill 路径不存在：$missing", error.message)
    }

}
