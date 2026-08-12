package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** 验证目录型制品的统一 Hash 与复制边界。 */
class FileHasherTest {
    private val hasher = FileHasher()

    @Test
    fun `directory hash is stable and ignores build output`() {
        val root = Files.createTempDirectory("ai-sync-hash-test")
        try {
            Files.writeString(root.resolve("SKILL.md"), "# Review")
            Files.createDirectories(root.resolve("scripts"))
            Files.writeString(root.resolve("scripts/check.ps1"), "Write-Output ok")

            val initialHash = hasher.hashDirectory(root)

            Files.createDirectories(root.resolve("build"))
            Files.writeString(root.resolve("build/generated.txt"), "ignored")
            assertEquals(initialHash, hasher.hashDirectory(root))

            Files.writeString(root.resolve("scripts/check.ps1"), "Write-Output changed")
            assertNotEquals(initialHash, hasher.hashDirectory(root))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * runtime-state.json 已取消特殊排除语义。
     *
     * 当文件位于 Skill 内时，修改内容必须改变 Skill Hash，安全目录复制也必须保留该文件；这两个
     * 断言共同保护“跟随所属资产”的扫描、中央快照和同步行为，防止以后只改识别层却再次出现协议
     * 与执行层不一致。
     */
    @Test
    fun `runtime state file follows skill hash and directory copy`() {
        val temp = Files.createTempDirectory("ai-sync-runtime-state-follow-skill-test")
        try {
            val source = Files.createDirectories(temp.resolve("source"))
            val target = temp.resolve("target")
            Files.writeString(source.resolve("SKILL.md"), "# Runtime-aware Skill")
            Files.createDirectories(source.resolve("references"))
            val runtimeState = source.resolve("references/runtime-state.json")
            Files.writeString(runtimeState, "{\"environment\":\"dev\"}")

            val initialHash = hasher.hashDirectory(source)
            Files.writeString(runtimeState, "{\"environment\":\"prod\"}")
            val changedHash = hasher.hashDirectory(source)
            SafeDirectoryOperations().copyTree(source, target)

            assertNotEquals(initialHash, changedHash)
            assertTrue(Files.exists(target.resolve("references/runtime-state.json")))
            assertEquals(changedHash, hasher.hashDirectory(target))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 增强识别阶段不会提前写 Skill 根目录，因此扫描缓存使用“根目录 + 目标文件映射”的虚拟 Hash。
     *
     * 本测试把同一映射真实复制到另一个目录，再比较两个 Hash，确保中央导入 staging 物化后的
     * 内容身份与扫描阶段完全一致；否则分批导入时会把同一份引用误判为过期缓存。
     */
    @Test
    fun `virtual external file hash equals materialized skill hash`() {
        val temp = Files.createTempDirectory("ai-sync-virtual-skill-hash-test")
        try {
            val sourceSkill = Files.createDirectories(temp.resolve("source-skill"))
            val materializedSkill = temp.resolve("materialized-skill")
            val sharedFile = temp.resolve("shared/check.sql")
            Files.createDirectories(sharedFile.parent)
            Files.writeString(sourceSkill.resolve("SKILL.md"), "---\nname: review\n---\n# Review")
            Files.writeString(sharedFile, "select 1;")

            val virtualHash = hasher.hashDirectoryWithExternalFiles(
                sourceSkill,
                mapOf("resources/sql/check.sql" to sharedFile),
            )
            SafeDirectoryOperations().copyTree(sourceSkill, materializedSkill)
            val materializedFile = materializedSkill.resolve("resources/sql/check.sql")
            Files.createDirectories(materializedFile.parent)
            Files.copy(sharedFile, materializedFile)

            assertEquals(virtualHash, hasher.hashDirectory(materializedSkill))
            assertEquals("select 1;", Files.readString(materializedFile))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 外部依赖只能新增文件，不能静默覆盖 Skill 自有内容。覆盖会让来源优先级和最终 Hash 无法解释，
     * 因此即使两个文件内容恰好相同也必须阻断，要求用户换一个明确的目标路径。
     */
    @Test
    fun `virtual external file rejects target collision with skill content`() {
        val temp = Files.createTempDirectory("ai-sync-virtual-skill-collision-test")
        try {
            val skillRoot = Files.createDirectories(temp.resolve("skill"))
            val sharedFile = temp.resolve("shared.md")
            Files.writeString(skillRoot.resolve("SKILL.md"), "# Review")
            Files.createDirectories(skillRoot.resolve("references"))
            Files.writeString(skillRoot.resolve("references/guide.md"), "owned")
            Files.writeString(sharedFile, "external")

            val error = assertFailsWith<IllegalArgumentException> {
                hasher.hashDirectoryWithExternalFiles(
                    skillRoot,
                    mapOf("references/guide.md" to sharedFile),
                )
            }

            assertTrue(error.message.orEmpty().contains("冲突"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 整个目录引用必须与真实递归物化产生完全相同的 Skill Hash；统一忽略目录不能混入任一侧。
     *
     * 修改任意受管子文件都应改变虚拟 Hash，从而让后续 Skill 选择是否升级到新目录快照。
     */
    @Test
    fun `virtual external directory hash equals recursive materialization and tracks child changes`() {
        val temp = Files.createTempDirectory("ai-sync-virtual-directory-hash-test")
        try {
            val sourceSkill = Files.createDirectories(temp.resolve("source-skill"))
            val sharedDirectory = Files.createDirectories(temp.resolve("shared-kit/nested"))
            val materializedSkill = temp.resolve("materialized-skill")
            Files.writeString(sourceSkill.resolve("SKILL.md"), "# Directory dependency")
            Files.writeString(sharedDirectory.resolve("guide.md"), "v1")
            Files.writeString(sharedDirectory.resolve("schema.json"), "{\"version\":1}")
            Files.createDirectories(temp.resolve("shared-kit/build"))
            Files.writeString(temp.resolve("shared-kit/build/generated.txt"), "ignored")

            val firstVirtualHash = hasher.hashDirectoryWithExternalSources(
                sourceSkill,
                mapOf("references/shared-kit" to temp.resolve("shared-kit")),
            )
            SafeDirectoryOperations().copyTree(sourceSkill, materializedSkill)
            SafeDirectoryOperations().copyTree(
                temp.resolve("shared-kit"),
                materializedSkill.resolve("references/shared-kit"),
            )

            assertEquals(firstVirtualHash, hasher.hashDirectory(materializedSkill))
            assertTrue(Files.exists(materializedSkill.resolve("references/shared-kit/nested/guide.md")))
            assertTrue(!Files.exists(materializedSkill.resolve("references/shared-kit/build")))

            Files.writeString(sharedDirectory.resolve("guide.md"), "v2")
            assertNotEquals(
                firstVirtualHash,
                hasher.hashDirectoryWithExternalSources(
                    sourceSkill,
                    mapOf("references/shared-kit" to temp.resolve("shared-kit")),
                ),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
