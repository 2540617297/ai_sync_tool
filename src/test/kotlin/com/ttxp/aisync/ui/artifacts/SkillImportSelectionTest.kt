package com.ttxp.aisync.ui.artifacts

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 验证原生“所有文件”选择结果能够稳定路由到目录或 ZIP 导入协议。 */
class SkillImportSelectionTest {
    /**
     * 场景：用户在系统文件窗口中选择 Skill 根内任意深度的脚本，而不是必须精确选择 `SKILL.md`。
     *
     * 预期：解析器向上定位最近的清单目录，并按目录协议导入整个 Skill；相邻普通文件不被误认。
     */
    @Test
    fun `resolves any file inside a skill to its nearest manifest root`() {
        val root = Files.createTempDirectory("skill-file-selection-test")
        try {
            val skill = Files.createDirectories(root.resolve("review"))
            Files.writeString(skill.resolve("SKILL.md"), "# Review")
            val script = Files.createDirectories(skill.resolve("scripts/checks")).resolve("verify.ps1")
            Files.writeString(script, "Write-Output ok")
            val unrelated = root.resolve("notes.txt")
            Files.writeString(unrelated, "not a skill")

            assertEquals(
                SkillImportSelection(skill.toAbsolutePath().normalize(), SkillImportSelectionKind.DIRECTORY),
                resolveSkillImportSelection(script),
            )
            assertNull(resolveSkillImportSelection(unrelated))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户选择任意大小写扩展名的 ZIP 文件。
     * 预期：文件本身进入 ZIP 解包协议，不因上级目录恰好存在 `SKILL.md` 而误路由为目录。
     */
    @Test
    fun `routes zip selection to archive import`() {
        val root = Files.createTempDirectory("skill-zip-selection-test")
        try {
            val zip = root.resolve("review.ZIP")
            Files.write(zip, byteArrayOf(1, 2, 3))

            assertEquals(
                SkillImportSelection(zip.toAbsolutePath().normalize(), SkillImportSelectionKind.ZIP),
                resolveSkillImportSelection(zip),
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
