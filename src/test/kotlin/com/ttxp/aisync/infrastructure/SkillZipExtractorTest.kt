package com.ttxp.aisync.infrastructure

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Skill ZIP 的合法结构定位、临时清理和路径穿越防护。 */
class SkillZipExtractorTest {
    /**
     * 场景：常见下载包使用一个同名顶层目录包装 `SKILL.md` 和脚本。
     *
     * 预期：解包器选择包装目录作为 Skill 根和名称，保留普通文件；关闭结果后整个临时根被删除，
     * 不在用户选择的 ZIP 旁留下任何解包缓存。
     */
    @Test
    fun `extracts one wrapped skill and removes temporary content on close`() {
        val testRoot = Files.createTempDirectory("skill-zip-extractor-test")
        try {
            val zip = testRoot.resolve("review.zip")
            writeZip(
                zip,
                "review/SKILL.md" to "# Review",
                "review/scripts/check.ps1" to "Write-Output ok",
            )

            val extraction = SkillZipExtractor().extract(zip)
            val temporaryRoot = extraction.skillRoot.parent.parent
            assertEquals("review", extraction.skillName)
            assertEquals("# Review", Files.readString(extraction.skillRoot.resolve("SKILL.md")))
            assertTrue(Files.isRegularFile(extraction.skillRoot.resolve("scripts/check.ps1")))

            extraction.close()
            assertFalse(Files.exists(temporaryRoot), "关闭解包结果必须清理整棵隔离临时目录")
            assertTrue(Files.exists(zip), "清理临时目录不能修改用户选择的源 ZIP")
        } finally {
            testRoot.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：恶意 ZIP 使用 `../` 试图把文件写出隔离解包目录。
     *
     * 预期：在创建越界文件前拒绝导入；即使包内同时带有合法 `SKILL.md`，也不能部分接受。
     */
    @Test
    fun `rejects zip entry that escapes extraction root`() {
        val testRoot = Files.createTempDirectory("skill-zip-slip-test")
        try {
            val zip = testRoot.resolve("unsafe.zip")
            writeZip(
                zip,
                "SKILL.md" to "# Unsafe",
                "../escaped.txt" to "must not escape",
            )

            val error = assertFailsWith<IllegalArgumentException> { SkillZipExtractor().extract(zip) }
            assertTrue(error.message.orEmpty().contains("越过解压目录"))
            assertFalse(Files.exists(testRoot.resolve("escaped.txt")))
        } finally {
            testRoot.toFile().deleteRecursively()
        }
    }

    /** 创建使用 UTF-8 条目名与正文的最小测试 ZIP；条目顺序与调用参数一致。 */
    private fun writeZip(zip: java.nio.file.Path, vararg entries: Pair<String, String>) {
        ZipOutputStream(Files.newOutputStream(zip), StandardCharsets.UTF_8).use { output ->
            entries.forEach { (name, content) ->
                output.putNextEntry(ZipEntry(name))
                output.write(content.toByteArray(StandardCharsets.UTF_8))
                output.closeEntry()
            }
        }
    }
}
