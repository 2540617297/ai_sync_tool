package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** 验证项目 Rule manifest 的确定性、最小信息原则和路径安全。 */
class RuleProjectManifestCodecTest {
    /** 项目清单按稳定项目 ID 隔离到应用状态根，项目源码树不得参与路径计算。 */
    @Test
    fun `resolves manifest under application state by project id`() {
        val temp = Files.createTempDirectory("rule-manifest-state")
        try {
            val stateRoot = temp.resolve("app-data/state/project-rules")
            val projectRoot = temp.resolve("source-project")
            val codec = RuleProjectManifestCodec(stateRoot = stateRoot)

            assertEquals(
                stateRoot.resolve("project-a/manifest.json").toAbsolutePath().normalize(),
                codec.path("project-a", projectRoot),
            )
            assertFalse(codec.path("project-a", projectRoot).startsWith(projectRoot))
            assertFailsWith<IllegalArgumentException> { codec.path("../project-a", projectRoot) }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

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

    /**
     * 场景：项目清单由其它 schema 版本生成。
     * 预期：编解码器抛出专用版本异常，使规划器可以只对该情况提供“备份并重建”，而路径、Hash 等
     * 内容损坏仍继续使用普通解析异常硬阻断。
     */
    @Test
    fun `reports unsupported schema with dedicated exception`() {
        val invalid = """{"schemaVersion":2,"containers":[]}""".toByteArray()

        val error = assertFailsWith<UnsupportedRuleManifestVersionException> {
            RuleProjectManifestCodec().decode(invalid)
        }

        assertEquals(2, error.actualVersion)
        assertEquals(1, error.supportedVersion)
    }

    /** 顶层结构损坏不是 schema 升级，必须保留为不可重建的普通解析错误。 */
    @Test
    fun `does not classify structural corruption as version upgrade`() {
        val error = assertFailsWith<IllegalArgumentException> {
            RuleProjectManifestCodec().decode("[]".toByteArray())
        }

        assertFalse(error is UnsupportedRuleManifestVersionException)
    }
}
