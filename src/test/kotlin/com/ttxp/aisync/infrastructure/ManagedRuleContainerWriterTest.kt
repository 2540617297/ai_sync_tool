package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证受管 Rule 入口文件与 manifest 的双文件提交、项目正文保护和失败补偿。 */
class ManagedRuleContainerWriterTest {
    /**
     * 场景：项目已有本地 AGENTS.md 正文，首次增加一个中央 Rule 区块和 manifest。
     * 预期：入口文件与 manifest 同时安装，本地正文逐字保留，结果 Hash 与磁盘一致。
     */
    @Test
    fun `installs managed container and manifest together`() {
        val temp = Files.createTempDirectory("managed-rule-writer-success")
        try {
            val project = temp.resolve("project")
            val target = project.resolve("AGENTS.md")
            Files.createDirectories(project)
            Files.writeString(target, "# Project local\n\nKeep this section.\n")
            val blockCodec = ManagedRuleBlockCodec()
            val merged = blockCodec.merge(Files.readAllBytes(target), mapOf("rule-a" to "# Central A\n".toByteArray()))
            val applicationDataRoot = Files.createDirectories(temp.resolve("app-data"))
            val stateRoot = applicationDataRoot.resolve("state/project-rules")
            val manifestCodec = RuleProjectManifestCodec(stateRoot = stateRoot)
            val encodedManifest = manifestCodec.encode(testManifest(merged.blockHashes.getValue("rule-a")))
            val previousTargetHash = FileHasher().hashFile(target)
            val writer = ManagedRuleContainerWriter(backupRoot = temp.resolve("backups"))

            val result = writer.install(
                ManagedRuleContainerWriteRequest(
                    projectRoot = project,
                    tool = ToolType.CODEX,
                    targetPath = target,
                    targetContent = merged.bytes,
                    expectedPreviousContainerHash = previousTargetHash,
                    expectedInstalledContainerHash = merged.contentHash,
                    manifestPath = manifestCodec.path("project-a", project),
                    manifestContent = encodedManifest.bytes,
                    expectedPreviousManifestHash = null,
                    expectedInstalledManifestHash = encodedManifest.contentHash,
                    manifestRoot = applicationDataRoot,
                ),
            )

            assertTrue(Files.readString(target).startsWith("# Project local\n\nKeep this section.\n"))
            assertEquals(merged.contentHash, FileHasher().hashFile(target))
            assertEquals(encodedManifest.contentHash, FileHasher().hashFile(result.manifestPath))
            assertTrue(Files.isRegularFile(result.backupDirectory.resolve("target.before")))
            assertFalse(Files.exists(result.backupDirectory.resolve("manifest.before")))
            assertFalse(Files.exists(project.resolve(".ai-sync-tool")))

            writer.restore(project, result)
            assertEquals("# Project local\n\nKeep this section.\n", Files.readString(target))
            assertFalse(Files.exists(result.manifestPath))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：入口文件已经安装，写 manifest 前注入故障。
     * 预期：入口文件恢复原 Hash，首次创建的 manifest 不残留，不能出现一半新一半旧的项目状态。
     */
    @Test
    fun `rolls back target when managed manifest transaction fails`() {
        val temp = Files.createTempDirectory("managed-rule-writer-rollback")
        try {
            val project = temp.resolve("project")
            val target = project.resolve("AGENTS.md")
            Files.createDirectories(project)
            Files.writeString(target, "# Original project instructions\n")
            val original = Files.readAllBytes(target)
            val originalHash = FileHasher().hashFile(target)
            val merged = ManagedRuleBlockCodec().merge(original, mapOf("rule-a" to "# Central A\n".toByteArray()))
            val manifestCodec = RuleProjectManifestCodec()
            val encodedManifest = manifestCodec.encode(testManifest(merged.blockHashes.getValue("rule-a")))
            val writer = ManagedRuleContainerWriter(
                backupRoot = temp.resolve("backups"),
                faultInjector = object : ManagedRuleWriteFaultInjector {
                    override fun afterTargetInstalled(target: java.nio.file.Path) {
                        throw IllegalStateException("injected-after-target")
                    }

                    override fun afterManifestInstalled(manifest: java.nio.file.Path) = Unit
                },
            )

            assertFailsWith<IllegalStateException> {
                writer.install(
                    ManagedRuleContainerWriteRequest(
                        project,
                        ToolType.CODEX,
                        target,
                        merged.bytes,
                        originalHash,
                        merged.contentHash,
                        manifestCodec.path(project),
                        encodedManifest.bytes,
                        null,
                        encodedManifest.contentHash,
                    ),
                )
            }

            assertEquals(original.toList(), Files.readAllBytes(target).toList())
            assertEquals(originalHash, FileHasher().hashFile(target))
            assertFalse(Files.exists(manifestCodec.path(project)))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 构造包含单个 Codex Rule 的合法 schema v1 清单。 */
    private fun testManifest(blockHash: String): RuleProjectManifest = RuleProjectManifest(
        listOf(
            RuleManifestContainer(
                relativePath = "AGENTS.md",
                tool = ToolType.CODEX,
                rules = listOf(
                    RuleManifestEntry(
                        artifactId = "rule-a",
                        subscriptionId = "subscription-a",
                        artifactVersionId = "version-a",
                        centralHash = "a".repeat(64),
                        targetFileHash = blockHash,
                    ),
                ),
            ),
        ),
    )
}
