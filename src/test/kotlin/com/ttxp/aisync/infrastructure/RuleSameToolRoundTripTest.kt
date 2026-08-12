package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** 回归项目 → 中央 → 同工具项目的 Rule 字节与 SHA-256 无损要求。 */
class RuleSameToolRoundTripTest {
    /**
     * 场景：Cursor MDC 显式声明空 `description:`，并保留特定字段顺序和空行。
     * 预期：解析区分空值与未声明；中央 Revision Hash 等于源文件 Hash；从中央恢复后写回 Cursor 的
     * UTF-8 字节逐字节一致，因此目标 Hash 也与源文件完全相同。
     */
    @Test
    fun `preserves cursor source bytes and hash through central canonical`() {
        val temp = Files.createTempDirectory("rule-same-tool-roundtrip-test")
        try {
            val source = temp.resolve("karpathy-guidelines.mdc")
            val sourceText = "---\ndescription: \nalwaysApply: true\n---\n\n# Guidelines\n\nKeep changes surgical.\n"
            Files.writeString(source, sourceText)
            val parser = RuleConfigurationParser()
            val codec = RuleCanonicalCodec()
            val renderer = RuleTargetFormatRenderer()
            val hasher = FileHasher()

            val parsed = parser.parse(ToolType.CURSOR, source).document
            val canonical = codec.encode(parsed)
            val restored = codec.decode(canonical.bytes, temp.resolve("central/rule.json"))
            val rendered = renderer.render(restored, ToolType.CURSOR)

            assertEquals("", (parsed.overlay as RuleToolOverlay.Cursor).description)
            assertEquals(hasher.hashFile(source), canonical.contentHash)
            assertContentEquals(Files.readAllBytes(source), rendered.bytes)
            assertEquals(canonical.contentHash, rendered.contentHash)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
