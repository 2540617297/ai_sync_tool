package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证三端 Skill 逻辑名称的统一优先级、兼容回退与公共格式安全门。 */
class SkillNamePolicyTest {
    /**
     * 场景：物理目录名是下载包装名，`SKILL.md` 声明了不同的合法 `name`。
     * 预期：返回作者声明的逻辑名称，目录名只保留为缺失元数据时的回退值。
     */
    @Test
    fun `prefers declared skill name over directory fallback`() {
        val root = Files.createTempDirectory("skill-name-policy-declared-test")
        try {
            Files.writeString(
                root.resolve("SKILL.md"),
                "---\nname: portable-review\ndescription: Review changes\n---\n# Review\n",
            )

            assertEquals("portable-review", SkillNamePolicy.resolve(root, "download-bundle"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Claude Code 兼容 Skill 没有声明可选 `name`。
     * 预期：保留物理目录名作为兼容身份，不因 Cursor/Codex 的更严格要求阻断已有 Claude Skill。
     */
    @Test
    fun `falls back to directory name when frontmatter name is absent`() {
        assertEquals(
            "legacy-claude-skill",
            SkillNamePolicy.resolve(
                metadata = mapOf("description" to "Legacy Claude skill"),
                fallbackName = "legacy-claude-skill",
            ),
        )
    }

    /**
     * 场景：作者显式声明包含大写、连续短横线或超长值的名称。
     * 预期：全部拒绝而不是静默 slug 化，防止中央归并身份与原始声明不一致。
     */
    @Test
    fun `rejects declared names outside portable three-tool subset`() {
        listOf("Code-Review", "code--review", "-code-review", "a".repeat(65)).forEach { invalidName ->
            val error = assertFailsWith<IllegalArgumentException> {
                SkillNamePolicy.resolve(mapOf("name" to invalidName), "fallback")
            }
            assertTrue(error.message.orEmpty().contains("SKILL.md name"), "错误应明确定位 name：$invalidName")
        }
    }
}
