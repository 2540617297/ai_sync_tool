package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证 Rule 单文件写入器的过期复核、备份、原子安装和失败补偿。 */
class RuleSafeFileWriterTest {
    private val hasher = FileHasher()
    private val renderer = RuleTargetFormatRenderer()

    /**
     * 场景：Cursor 目标已有旧 Rule，计划安装新的统一 Rule 渲染结果。
     * 预期：目标内容和 Hash 精确等于计划，旧文件持久化备份保持原 Hash，staging/rollback 不残留。
     */
    @Test
    fun `replaces existing rule with verified backup`() {
        val temp = Files.createTempDirectory("rule-writer-update-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".cursor/rules/kotlin.mdc")
            write(target, "---\ndescription: \"Old\"\n---\n# Old\n")
            val oldHash = hasher.hashFile(target)
            val desired = renderer.render(cursorDocument(), ToolType.CURSOR)

            val result = RuleSafeFileWriter(backupRoot = temp.resolve("backups")).install(
                RuleFileWriteRequest(project, ToolType.CURSOR, target, desired.bytes, oldHash, desired.contentHash),
            )

            assertEquals(desired.contentHash, hasher.hashFile(target))
            assertEquals(oldHash, hasher.hashFile(assertNotNull(result.backupPath)))
            assertEquals("New", RuleConfigurationParser().parse(ToolType.CURSOR, target).document
                .let { (it.overlay as RuleToolOverlay.Cursor).description })
            assertFalse(Files.list(target.parent).use { stream -> stream.anyMatch { it.fileName.toString().contains("ai-sync-") } })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：计划生成后用户修改了目标 Rule。
     * 预期：写入器在创建备份前抛出过期异常，用户最新内容保持不变。
     */
    @Test
    fun `rejects stale rule before creating recovery files`() {
        val temp = Files.createTempDirectory("rule-writer-stale-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve("AGENTS.md")
            write(target, "# Before preview\n")
            val previewHash = hasher.hashFile(target)
            Files.writeString(target, "# User changed\n")
            val desired = renderer.render(cursorDocument(), ToolType.CODEX)

            assertFailsWith<StaleRuleTargetException> {
                RuleSafeFileWriter(backupRoot = temp.resolve("backups")).install(
                    RuleFileWriteRequest(project, ToolType.CODEX, target, desired.bytes, previewHash, desired.contentHash),
                )
            }
            assertEquals("# User changed\n", Files.readString(target))
            assertFalse(Files.exists(temp.resolve("backups")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：新文件完成原子安装后注入校验异常。
     * 预期：失败版本被移除，rollback 原子恢复旧文件并校验 Hash，持久化备份继续保留。
     */
    @Test
    fun `restores old rule after post install failure`() {
        val temp = Files.createTempDirectory("rule-writer-rollback-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve("CLAUDE.md")
            val original = "# Existing Claude rule\n"
            write(target, original)
            val oldHash = hasher.hashFile(target)
            val desired = renderer.render(cursorDocument(), ToolType.CLAUDE)
            val writer = RuleSafeFileWriter(
                backupRoot = temp.resolve("backups"),
                faultInjector = RuleWriteFaultInjector { throw IllegalStateException("injected-rule-failure") },
            )

            val error = assertFailsWith<IllegalStateException> {
                writer.install(RuleFileWriteRequest(project, ToolType.CLAUDE, target, desired.bytes, oldHash, desired.contentHash))
            }
            assertTrue(error.message.orEmpty().contains("injected-rule-failure"))
            assertEquals(original, Files.readString(target))
            assertEquals(oldHash, hasher.hashFile(target))
            val backupFiles = Files.walk(temp.resolve("backups")).use { stream -> stream.filter(Files::isRegularFile).toList() }
            assertEquals(1, backupFiles.size)
            assertEquals(oldHash, hasher.hashFile(backupFiles.single()))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：目标不存在，首次安装成功后由项目级补偿请求恢复。
     * 预期：新建文件被删除，同时只清理由本次 CREATE 产生的空父目录。
     */
    @Test
    fun `removes created rule during explicit restore`() {
        val temp = Files.createTempDirectory("rule-writer-create-restore-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".claude/rules/kotlin.md")
            val desired = renderer.render(cursorDocument(), ToolType.CLAUDE)
            val writer = RuleSafeFileWriter(backupRoot = temp.resolve("backups"))

            val result = writer.install(
                RuleFileWriteRequest(project, ToolType.CLAUDE, target, desired.bytes, null, desired.contentHash),
            )
            assertTrue(Files.isRegularFile(target))
            writer.restore(project, result)

            assertFalse(Files.exists(target))
            assertFalse(Files.exists(project.resolve(".claude")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 构造含 Cursor Overlay 的统一 Rule，供三端渲染测试使用。 */
    private fun cursorDocument(): RuleDocument = RuleDocument(
        name = "kotlin",
        tool = ToolType.CURSOR,
        sourcePath = Path.of("central/rule.json"),
        commonBody = "# New rule",
        overlay = RuleToolOverlay.Cursor("New", listOf("**/*.kt"), false, emptyMap()),
    )

    /** 创建父目录并写入 UTF-8 测试文件。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
