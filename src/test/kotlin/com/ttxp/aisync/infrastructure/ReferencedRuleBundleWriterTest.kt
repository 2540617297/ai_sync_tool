package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Codex 外置 Guidance、AGENTS 和 manifest 的全有或全无文件事务。 */
class ReferencedRuleBundleWriterTest {
    /** 三个新文件全部安装并验证后，显式恢复应删除全部新目标且保留持久化备份目录。 */
    @Test
    fun `installs and restores new referenced rule bundle`() {
        val root = Files.createTempDirectory("referenced-rule-bundle")
        try {
            val guidance = root.resolve(".codex/guidance/java--01.md")
            val agents = root.resolve("AGENTS.md")
            val manifestPath = root.resolve(".ai-sync-tool/rule-manifest.json")
            val manifest = RuleProjectManifestCodec().encode(
                RuleProjectManifest(
                    listOf(
                        RuleManifestContainer(
                            "AGENTS.md",
                            ToolType.CODEX,
                            listOf(
                                RuleManifestEntry(
                                    artifactId = "rule-01",
                                    subscriptionId = "sub-01",
                                    artifactVersionId = "rev-01",
                                    centralHash = "a".repeat(64),
                                    targetFileHash = "b".repeat(64),
                                    targetRelativePath = ".codex/guidance/java--01.md",
                                    agentsEntryHash = "c".repeat(64),
                                ),
                            ),
                        ),
                    ),
                ),
            ).bytes
            val guidanceBytes = "# Java\n\n完整规范。\n".toByteArray()
            val agentsBytes = "# 项目\n\n### Java\n\n[规则](.codex/guidance/java--01.md)\n".toByteArray()
            val backup = root.resolve("backups/job-01")
            val writer = ReferencedRuleBundleWriter(backupRoot = root.resolve("unused-backups"))

            val result = writer.install(
                ReferencedRuleBundleWriteRequest(
                    projectRoot = root,
                    backupDirectory = backup,
                    changes = listOf(
                        change(ReferencedRuleBundleFileRole.GUIDANCE, guidance, guidanceBytes),
                        change(ReferencedRuleBundleFileRole.AGENTS, agents, agentsBytes),
                        change(ReferencedRuleBundleFileRole.MANIFEST, manifestPath, manifest),
                    ),
                ),
            )

            assertEquals(guidanceBytes.toList(), Files.readAllBytes(guidance).toList())
            assertEquals(agentsBytes.toList(), Files.readAllBytes(agents).toList())
            assertTrue(Files.isRegularFile(manifestPath))
            writer.restore(result)
            assertFalse(Files.exists(guidance))
            assertFalse(Files.exists(agents))
            assertFalse(Files.exists(manifestPath))
            assertTrue(Files.isDirectory(backup))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** 预览后 AGENTS 被修改时必须在创建正式目标前拒绝，不能只复核 Guidance。 */
    @Test
    fun `rejects stale agents before installing bundle`() {
        val root = Files.createTempDirectory("referenced-rule-stale")
        try {
            val agents = root.resolve("AGENTS.md")
            Files.writeString(agents, "# 旧项目\n")
            val oldHash = FileHasher().hashFile(agents)
            val desired = "# 新项目\n".toByteArray()
            Files.writeString(agents, "# 人工并发修改\n")
            val writer = ReferencedRuleBundleWriter(backupRoot = root.resolve("backups"))

            assertFailsWith<StaleRuleTargetException> {
                writer.install(
                    ReferencedRuleBundleWriteRequest(
                        root,
                        listOf(
                            ReferencedRuleBundleFileChange(
                                ReferencedRuleBundleFileRole.AGENTS,
                                agents,
                                desired,
                                oldHash,
                                hash(desired),
                            ),
                        ),
                    ),
                )
            }
            assertEquals("# 人工并发修改\n", Files.readString(agents))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** 新文件变化的测试构造器；旧 Hash 为 null 表示执行前必须不存在。 */
    private fun change(role: ReferencedRuleBundleFileRole, path: java.nio.file.Path, bytes: ByteArray) =
        ReferencedRuleBundleFileChange(role, path, bytes, null, hash(bytes))

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
