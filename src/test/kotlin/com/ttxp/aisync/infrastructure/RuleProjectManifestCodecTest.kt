package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** 验证项目 Rule manifest 的确定性、最小信息原则和路径安全。 */
class RuleProjectManifestCodecTest {
    /** 相同逻辑清单无论传入顺序如何都生成相同字节和 Hash，并且不保存 Rule 正文。 */
    @Test
    fun `round trips deterministic manifest without rule body`() {
        val codec = RuleProjectManifestCodec()
        val hashA = "a".repeat(64)
        val hashB = "b".repeat(64)
        val manifest = RuleProjectManifest(
            listOf(
                RuleManifestContainer(
                    relativePath = "AGENTS.md",
                    tool = ToolType.CODEX,
                    rules = listOf(
                        RuleManifestEntry(
                            "rule-b", "sub-b", "rev-b", hashB, hashA,
                            targetRelativePath = ".codex/guidance/rule-b.md",
                            agentsEntryHash = hashA,
                        ),
                        RuleManifestEntry("rule-a", "sub-a", "rev-a", hashA, hashB),
                    ),
                ),
            ),
        )

        val encoded = codec.encode(manifest)
        val decoded = codec.decode(encoded.bytes)
        assertEquals(listOf("rule-a", "rule-b"), decoded.containers.single().rules.map { it.artifactId })
        assertEquals(".codex/guidance/rule-b.md", decoded.containers.single().rules.last().targetRelativePath)
        assertEquals(encoded.contentHash, codec.encode(decoded).contentHash)
        assertFalse(encoded.bytes.decodeToString().contains("Rule 正文"))
        assertFalse(encoded.bytes.decodeToString().contains("renderedBlockHash"))
        assertEquals(1, com.fasterxml.jackson.databind.ObjectMapper().readTree(encoded.bytes).path("schemaVersion").asInt())
    }

    /** manifest 中的绝对路径和父目录跳转均不得进入后续项目文件解析。 */
    @Test
    fun `rejects unsafe container path`() {
        val codec = RuleProjectManifestCodec()
        val invalid = """
            {"schemaVersion":1,"containers":[{"relativePath":"../AGENTS.md","tool":"CODEX","rules":[]}]}
        """.trimIndent().toByteArray()
        assertFailsWith<IllegalArgumentException> { codec.decode(invalid) }
    }
}
