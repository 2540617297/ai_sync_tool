package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.FileHasher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 验证项目 Skill 副本的文件级分类、文本行对齐和扫描缓存时效保护。
 *
 * 所有内容位于临时目录，比较服务必须保持只读，不得修改任一副本。
 */
class SkillVariantComparisonServiceTest {
    /**
     * 左右版本同时包含单侧文件和正文修改。
     * 预期文件分类准确，修改文件的旧行/新行带正确方向，且共同上下文仍可见。
     */
    @Test
    fun `compares variant files and produces contextual line diff`() {
        val temp = Files.createTempDirectory("ai-sync-variant-diff-test")
        try {
            val left = Files.createDirectories(temp.resolve("left/shared-review"))
            val right = Files.createDirectories(temp.resolve("right/shared-review"))
            write(left.resolve("SKILL.md"), "---\nname: shared-review\n---\n# Review\nold rule\ncommon tail\n")
            write(right.resolve("SKILL.md"), "---\nname: shared-review\n---\n# Review\nnew rule\ncommon tail\n")
            write(left.resolve("left-only.md"), "left detail\n")
            write(right.resolve("right-only.md"), "right detail\n")

            val leftOccurrence = occurrence("left-service", left)
            val rightOccurrence = occurrence("right-service", right)
            val comparison = SkillVariantComparisonService().compare(leftOccurrence, rightOccurrence)

            assertEquals(
                listOf("SKILL.md", "left-only.md", "right-only.md"),
                comparison.files.map { it.relativePath },
            )
            assertEquals(
                SkillVariantFileChangeType.ONLY_LEFT,
                comparison.files.single { it.relativePath == "left-only.md" }.changeType,
            )
            assertEquals(
                SkillVariantFileChangeType.ONLY_RIGHT,
                comparison.files.single { it.relativePath == "right-only.md" }.changeType,
            )
            val skillDiff = comparison.files.single { it.relativePath == "SKILL.md" }
            assertEquals(SkillVariantFileChangeType.MODIFIED, skillDiff.changeType)
            assertTrue(skillDiff.previewLines.any {
                it.changeType == SkillVariantLineChangeType.LEFT_ONLY && it.text == "old rule"
            })
            assertTrue(skillDiff.previewLines.any {
                it.changeType == SkillVariantLineChangeType.RIGHT_ONLY && it.text == "new rule"
            })
            assertTrue(skillDiff.previewLines.any {
                it.changeType == SkillVariantLineChangeType.CONTEXT && it.text == "common tail"
            })
            assertEquals("left detail\n", Files.readString(left.resolve("left-only.md")))
            assertEquals("right detail\n", Files.readString(right.resolve("right-only.md")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 扫描完成后任一副本被修改时，缓存 Hash 已无法代表用户看到的版本。
     * 预期比较在产生任何结果前失败，并明确要求刷新扫描缓存。
     */
    @Test
    fun `rejects comparison when a scanned occurrence changed`() {
        val temp = Files.createTempDirectory("ai-sync-variant-stale-test")
        try {
            val left = Files.createDirectories(temp.resolve("left/shared-review"))
            val right = Files.createDirectories(temp.resolve("right/shared-review"))
            write(left.resolve("SKILL.md"), "left v1")
            write(right.resolve("SKILL.md"), "right v1")
            val staleLeft = occurrence("left-service", left)
            val rightOccurrence = occurrence("right-service", right)
            write(left.resolve("SKILL.md"), "left v2")

            val error = assertFailsWith<IllegalArgumentException> {
                SkillVariantComparisonService().compare(staleLeft, rightOccurrence)
            }

            assertTrue(error.message.orEmpty().contains("刷新项目扫描缓存"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 同步计划允许项目目标尚不存在，此时中央全部文本都应作为“同步后新增”方向返回。
     * 预览生成后若目标被外部创建，旧计划的 null 目标 Hash 已失效，必须拒绝继续展示。
     */
    @Test
    fun `compares central tree with missing target and rejects stale target`() {
        val temp = Files.createTempDirectory("ai-sync-plan-diff-missing-target")
        try {
            val central = Files.createDirectories(temp.resolve("central/shared-review"))
            val target = temp.resolve("target/shared-review")
            write(central.resolve("SKILL.md"), "# Central\nnew rule\n")
            val centralHash = FileHasher().hash(central)
            val service = SkillVariantComparisonService()

            val preview = service.comparePaths(
                leftPath = central,
                rightPath = target,
                expectedLeftHash = centralHash,
                expectedRightHash = null,
            )

            val file = preview.single()
            assertEquals(SkillVariantFileChangeType.ONLY_LEFT, file.changeType)
            assertTrue(file.previewLines.all { line -> line.changeType == SkillVariantLineChangeType.LEFT_ONLY })

            write(target.resolve("SKILL.md"), "# External creation\n")
            val error = assertFailsWith<IllegalArgumentException> {
                service.comparePaths(
                    leftPath = central,
                    rightPath = target,
                    expectedLeftHash = centralHash,
                    expectedRightHash = null,
                )
            }
            assertTrue(error.message.orEmpty().contains("重新生成同步计划"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建包含实时目录 Hash 的测试扫描条目。 */
    private fun occurrence(projectName: String, path: Path): SkillOccurrence = SkillOccurrence(
        projectId = projectName,
        projectName = projectName,
        name = "shared-review",
        tool = ToolType.CODEX,
        path = path,
        checksum = FileHasher().hash(path),
    )

    /** 创建父目录并写入 UTF-8 测试文本。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
