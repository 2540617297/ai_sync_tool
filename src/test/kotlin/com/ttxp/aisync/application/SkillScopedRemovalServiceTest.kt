package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.SkillRemovalAuditStatus
import com.ttxp.aisync.domain.SkillRemovalScope
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.infrastructure.SkillSafeRemovalWriter
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSkillRemovalAuditRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证中部副本列表的 Skill 移除只接受重新扫描可证明的物理目录，并形成完整安全审计。
 *
 * 测试只使用临时用户主目录、数据库和备份根，不读取或修改开发机真实 Skill。
 */
class SkillScopedRemovalServiceTest {
    /**
     * 场景：用户标准 `.codex/skills` 下存在一个含普通成员文件的 Skill。
     * 预期：计划保留用户级作用域与实时 Hash；执行后原目录消失、完整 before 备份可读，SQLite 审计
     * 进入 SUCCEEDED，且操作批次路径严格位于测试备份根。
     */
    @Test
    fun `plans removes and audits one user skill directory`() {
        val temp = Files.createTempDirectory("skill-user-removal-service-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val target = Files.createDirectories(userHome.resolve(".codex/skills/review"))
            Files.writeString(target.resolve("SKILL.md"), "---\nname: review\n---\n# Review")
            Files.createDirectories(target.resolve("references"))
            Files.writeString(target.resolve("references/checklist.md"), "safe checklist")

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val discovery = UserEnvironmentDiscoveryService(userHome = userHome)
            val audits = SqliteSkillRemovalAuditRepository(database)
            val service = SkillScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                artifactRepository = SqliteCentralArtifactRepository(database),
                userEnvironmentService = discovery,
                writer = SkillSafeRemovalWriter(backupRoot = temp.resolve("backups")),
                auditRepository = audits,
            )
            val source = discovery.scan().artifacts.single { artifact ->
                artifact.type == ArtifactType.SKILL && artifact.path == target.toAbsolutePath().normalize()
            }

            val plan = service.planRemoval(SkillVariantSource.User(source))
            val result = service.execute(plan)

            assertEquals(SkillRemovalScope.USER, plan.scope)
            assertEquals(source.contentFingerprint, plan.expectedDirectoryHash)
            assertFalse(Files.exists(target))
            assertTrue(Files.isRegularFile(result.backupPath.resolve("SKILL.md")))
            assertTrue(Files.isRegularFile(result.backupPath.resolve("references/checklist.md")))
            val audit = audits.listRecent().single()
            assertEquals(SkillRemovalAuditStatus.SUCCEEDED, audit.status)
            assertEquals(SkillRemovalScope.USER, audit.scope)
            assertEquals("review", audit.skillName)
            assertEquals(result.backupPath, audit.backupPath)
            assertTrue(result.backupPath.startsWith(SyncBackupLayout.batchDirectory(temp.resolve("backups"), audit.id)))
            assertEquals(audit, audits.findById(audit.id))
            assertEquals(null, audit.projectId)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：确认计划生成后，外部编辑器修改了 SKILL.md。
     * 预期：执行前用户目录重扫发现 Hash 漂移并拒绝删除；目标仍存在，且尚未开始文件操作时不伪造
     * STARTED 审计记录。
     */
    @Test
    fun `rejects changed user skill before creating removal audit`() {
        val temp = Files.createTempDirectory("skill-user-removal-drift-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val target = Files.createDirectories(userHome.resolve(".codex/skills/review"))
            val descriptor = Files.writeString(target.resolve("SKILL.md"), "# before")
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val discovery = UserEnvironmentDiscoveryService(userHome = userHome)
            val audits = SqliteSkillRemovalAuditRepository(database)
            val service = SkillScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                artifactRepository = SqliteCentralArtifactRepository(database),
                userEnvironmentService = discovery,
                writer = SkillSafeRemovalWriter(backupRoot = temp.resolve("backups")),
                auditRepository = audits,
            )
            val source = discovery.scan().artifacts.single { it.type == ArtifactType.SKILL }
            val plan = service.planRemoval(SkillVariantSource.User(source))
            Files.writeString(descriptor, "# externally changed")

            val failure = runCatching { service.execute(plan) }.exceptionOrNull()

            assertTrue(failure is IllegalStateException)
            assertTrue(Files.isDirectory(target))
            assertTrue(audits.listRecent().isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户在“全部副本”中一次选择两个用户级 Skill 副本并请求批量移除。
     * 预期：服务层为每个来源分别生成带实时 Hash 的移除计划，批量计划保留两个目标路径且标记需要
     * 刷新用户级快照；此阶段仍不创建审计、不修改目录。
     */
    @Test
    fun `plans multiple user skill removals without touching directories`() {
        val temp = Files.createTempDirectory("skill-user-batch-removal-plan-test")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val first = Files.createDirectories(userHome.resolve(".codex/skills/review"))
            Files.writeString(first.resolve("SKILL.md"), "# Review")
            val second = Files.createDirectories(userHome.resolve(".cursor/skills/docs"))
            Files.writeString(second.resolve("SKILL.md"), "# Docs")

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val discovery = UserEnvironmentDiscoveryService(userHome = userHome)
            val audits = SqliteSkillRemovalAuditRepository(database)
            val service = SkillScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                artifactRepository = SqliteCentralArtifactRepository(database),
                userEnvironmentService = discovery,
                writer = SkillSafeRemovalWriter(backupRoot = temp.resolve("backups")),
                auditRepository = audits,
            )
            val sources = discovery.scan().artifacts
                .filter { artifact -> artifact.type == ArtifactType.SKILL }
                .sortedBy { artifact -> artifact.name }
                .map(SkillVariantSource::User)

            val batch = service.planRemovals(sources)

            assertEquals(2, batch.plans.size)
            assertTrue(batch.containsUserScope)
            assertTrue(batch.projectIds.isEmpty())
            assertEquals(listOf("docs", "review"), batch.plans.map { plan -> plan.skillName })
            assertTrue(Files.isDirectory(first))
            assertTrue(Files.isDirectory(second))
            assertTrue(audits.listRecent().isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
