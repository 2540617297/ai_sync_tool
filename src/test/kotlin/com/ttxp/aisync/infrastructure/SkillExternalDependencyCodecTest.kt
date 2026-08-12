package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillDependencySourceKind
import com.ttxp.aisync.domain.SkillExternalDependency
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证扫描缓存依赖清单的稳定往返和不可信元数据安全门。 */
class SkillExternalDependencyCodecTest {
    private val codec = SkillExternalDependencyCodec()

    /**
     * 普通资源与脚本使用同一协议；编码会按来源路径稳定排序，解码后保留用途、发布模式和目标。
     */
    @Test
    fun `round trips generic external dependencies in stable order`() {
        val dependencies = listOf(
            dependency("shared/template.txt", RecognitionPathRole.RESOURCE, "resources/template.txt"),
            dependency("shared/check.ps1", RecognitionPathRole.SCRIPT, "scripts/check.ps1"),
            dependency(
                "shared/review-kit",
                RecognitionPathRole.REFERENCE,
                "references/review-kit",
                SkillDependencySourceKind.DIRECTORY,
            ),
        )

        val restored = codec.decode(codec.encode(dependencies.reversed()))
        val expected = dependencies.sortedBy(SkillExternalDependency::sourceRelativePath)

        assertEquals(expected.map(SkillExternalDependency::sourceRelativePath), restored.map { it.sourceRelativePath })
        assertEquals(expected, restored)
    }

    /**
     * SQLite 扫描缓存不是信任边界；即使 JSON 能被 Jackson 解析，越界路径也必须在访问磁盘前失败。
     */
    @Test
    fun `rejects traversal in cached dependency metadata`() {
        val encoded = """
            {"schemaVersion":1,"dependencies":[{
              "sourceRelativePath":"../secret.txt",
              "role":"RESOURCE",
              "inclusionMode":"VENDOR_INTO_SKILL",
              "targetRelativePath":"resources/secret.txt",
              "sourceHash":"${"a".repeat(64)}"
            }]}
        """.trimIndent()

        val error = assertFailsWith<IllegalArgumentException> { codec.decode(encoded) }

        assertTrue(error.message.orEmpty().contains("越界"))
    }

    /**
     * 明显密钥文件名不得进入中央 Hash；无密钥用途的 `.env.example` 模板仍可作为普通资源。
     */
    @Test
    fun `blocks sensitive file names but allows explicit environment template`() {
        val temp = Files.createTempDirectory("skill-external-dependency-policy-test")
        try {
            val secret = temp.resolve(".env.production")
            val template = temp.resolve(".env.example")
            Files.writeString(secret, "TOKEN=secret")
            Files.writeString(template, "TOKEN=\${TOKEN}")

            assertFailsWith<IllegalArgumentException> {
                SkillExternalDependencyPolicy.validateSourceFile(secret, ".env.production")
            }
            SkillExternalDependencyPolicy.validateSourceFile(template, ".env.example")
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 构造内容 Hash 固定的测试依赖；文件现场由其它应用服务测试负责。 */
    private fun dependency(
        source: String,
        role: RecognitionPathRole,
        target: String,
        sourceKind: SkillDependencySourceKind = SkillDependencySourceKind.FILE,
    ): SkillExternalDependency = SkillExternalDependency(
        sourceRelativePath = source,
        sourceKind = sourceKind,
        role = role,
        inclusionMode = SkillDependencyInclusionMode.VENDOR_INTO_SKILL,
        targetRelativePath = target,
        sourceHash = "a".repeat(64),
    )
}
