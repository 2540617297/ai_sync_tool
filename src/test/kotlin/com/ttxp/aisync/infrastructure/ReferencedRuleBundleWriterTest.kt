package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserRuleProtocol
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Codex 外置 Guidance、AGENTS 和 manifest 的全有或全无文件事务。 */
class ReferencedRuleBundleWriterTest {
    /**
     * 场景：用户级 Codex Bundle 的 AGENTS 位于用户目录，所有权清单位于独立应用数据目录。
     * 预期：两个封闭根可以参加同一补偿事务，安装和恢复均不会要求扩大到它们的公共父目录。
     */
    @Test
    fun `installs and restores user rule bundle across user and application data roots`() {
        val temp = Files.createTempDirectory("referenced-rule-two-roots")
        try {
            val userRoot = Files.createDirectories(temp.resolve("user"))
            val dataRoot = Files.createDirectories(temp.resolve("app-data"))
            val agents = userRoot.resolve(".codex/AGENTS.md")
            val stateManifest = dataRoot.resolve("state/user-rules/codex/manifest.json")
            val agentsBytes = "# User rules\n".toByteArray()
            val manifestBytes = UserRuleManifestCodec().encode(
                UserRuleManifest(UserRuleProtocol.CODEX_USER_REFERENCED_GUIDANCE, emptyList()),
            ).bytes
            val writer = ReferencedRuleBundleWriter(backupRoot = dataRoot.resolve("backups"))

            val result = writer.install(
                ReferencedRuleBundleWriteRequest(
                    projectRoot = userRoot,
                    additionalAllowedRoots = listOf(dataRoot),
                    changes = listOf(
                        change(ReferencedRuleBundleFileRole.AGENTS, agents, agentsBytes),
                        change(ReferencedRuleBundleFileRole.USER_MANIFEST, stateManifest, manifestBytes),
                    ),
                ),
            )

            assertTrue(Files.isRegularFile(agents))
            assertTrue(Files.isRegularFile(stateManifest))
            writer.restore(result)
            assertFalse(Files.exists(agents))
            assertFalse(Files.exists(stateManifest))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Bundle 同时删除 Guidance 并更新 AGENTS；随后上层数据库提交失败请求补偿。
     * 预期：删除成员以“不存在”作为安装后身份，restore 能从持久化 before 备份原子恢复 Guidance，
     * 并同时恢复 AGENTS 的旧内容。
     */
    @Test
    fun `restores bundle member that was explicitly deleted`() {
        val temp = Files.createTempDirectory("referenced-rule-delete-restore")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val guidance = project.resolve(".codex/guidance/java.md")
            val agents = project.resolve("AGENTS.md")
            Files.createDirectories(guidance.parent)
            Files.writeString(guidance, "# Java guidance\n")
            Files.writeString(agents, "# Project\n\n- [.codex/guidance/java.md](.codex/guidance/java.md)\n")
            val oldGuidance = hash(Files.readAllBytes(guidance))
            val oldAgentsBytes = Files.readAllBytes(agents)
            val newAgentsBytes = "# Project\n".toByteArray()
            val writer = ReferencedRuleBundleWriter(backupRoot = temp.resolve("backups"))

            val result = writer.install(
                ReferencedRuleBundleWriteRequest(
                    projectRoot = project,
                    changes = listOf(
                        ReferencedRuleBundleFileChange(
                            ReferencedRuleBundleFileRole.GUIDANCE,
                            guidance,
                            byteArrayOf(),
                            oldGuidance,
                            "",
                            deleteTarget = true,
                        ),
                        ReferencedRuleBundleFileChange(
                            ReferencedRuleBundleFileRole.AGENTS,
                            agents,
                            newAgentsBytes,
                            hash(oldAgentsBytes),
                            hash(newAgentsBytes),
                        ),
                    ),
                ),
            )
            assertFalse(Files.exists(guidance))
            assertEquals("# Project\n", Files.readString(agents))

            writer.restore(result)

            assertEquals("# Java guidance\n", Files.readString(guidance))
            assertEquals(oldAgentsBytes.toList(), Files.readAllBytes(agents).toList())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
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
