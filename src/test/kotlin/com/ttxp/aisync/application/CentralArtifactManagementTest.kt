package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.ArtifactRemovalResult
import com.ttxp.aisync.domain.RevisionStatus
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 验证 local 中央制品的停用、安全移除和跨资源失败补偿。
 *
 * 每个场景都使用独立临时 SQLite 与 registry，并显式检查源微服务文件仍存在，防止管理动作
 * 意外越过中央库边界。
 */
class CentralArtifactManagementTest {
    /**
     * 场景：一个 ACTIVE Skill 已被目标项目订阅后执行“取消 ACTIVE”。
     *
     * 预期 Revision 变为 INACTIVE、订阅停止展示和规划、快照/源文件保留；重新导入相同 Hash
     * 会复用历史 Revision，而旧订阅必须经过用户再次订阅才重新启用。
     */
    @Test
    fun `deactivation retains revision and requires explicit resubscription after reactivation`() {
        val temp = Files.createTempDirectory("ai-sync-deactivate-test")
        try {
            val fixture = createFixture(temp)
            val imported = fixture.centralService.importLocalSkill(fixture.centralService.listSkillComparisons().single().occurrences.single())
            fixture.planningService.subscribe(fixture.targetProjectId, imported.artifact.id, ToolType.CODEX)

            val impact = fixture.centralService.getRemovalImpact(imported.artifact.id)
            assertEquals(1, impact.revisionCount)
            assertEquals(1, impact.subscriptionCount)

            val deactivated = fixture.centralService.deactivateLocalArtifact(imported.artifact.id)
            assertEquals(1, deactivated.disabledSubscriptionCount)
            assertEquals(RevisionStatus.INACTIVE, deactivated.deactivatedRevision?.status)
            assertNull(deactivated.artifact.activeVersionId)
            assertEquals(RevisionStatus.INACTIVE, fixture.centralService.listRevisions(imported.artifact.id).single().status)
            assertTrue(Files.isRegularFile(imported.revision.storagePath.resolve("SKILL.md")))
            assertTrue(Files.isRegularFile(fixture.sourceSkillFile))
            assertTrue(fixture.planningService.listLocalArtifacts().isEmpty(), "停用制品不能继续作为订阅候选")
            assertTrue(fixture.planningService.listSubscriptions().isEmpty(), "停用订阅不能继续出现在同步中心")
            assertTrue(fixture.planningService.buildAllPlans().isEmpty(), "停用订阅不能产生同步计划")

            val reactivated = fixture.centralService.importLocalSkill(fixture.centralService.listSkillComparisons().single().occurrences.single())
            assertEquals(ArtifactImportChange.REACTIVATED_REVISION, reactivated.change)
            assertEquals(imported.revision.id, reactivated.revision.id)
            assertTrue(fixture.planningService.listSubscriptions().isEmpty(), "重新激活制品不应隐式恢复旧订阅")

            fixture.planningService.subscribe(fixture.targetProjectId, imported.artifact.id, ToolType.CODEX)
            assertEquals(1, fixture.planningService.listSubscriptions().size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：移除一个已订阅的中央 Skill。
     *
     * 预期数据库制品、Revision 和订阅级联清理，独立审计记录保留，平铺工作目录与 `.history`
     * 一同移动到 `.trash` 的独立子目录；项目来源文件保持原样。
     */
    @Test
    fun `removal moves snapshots to trash and deletes metadata with audit`() {
        val temp = Files.createTempDirectory("ai-sync-remove-test")
        try {
            val fixture = createFixture(temp)
            val imported = fixture.centralService.importLocalSkill(fixture.centralService.listSkillComparisons().single().occurrences.single())
            fixture.planningService.subscribe(fixture.targetProjectId, imported.artifact.id, ToolType.CURSOR)
            val originalWorkingPath = assertNotNull(imported.artifact.workingPath)
            val originalHistoryRoot = imported.revision.storagePath.parent

            val result = fixture.centralService.removeLocalArtifact(imported.artifact.id)

            assertEquals(1, result.revisionCount)
            assertEquals(1, result.subscriptionCount)
            val trashPath = assertNotNull(result.trashPath)
            assertFalse(Files.exists(originalWorkingPath))
            assertFalse(Files.exists(originalHistoryRoot))
            assertTrue(Files.isRegularFile(trashPath.resolve("working/SKILL.md")))
            assertTrue(Files.isRegularFile(trashPath.resolve("history/r1/SKILL.md")))
            assertTrue(fixture.centralService.listLocalArtifacts().isEmpty())
            assertTrue(fixture.planningService.listSubscriptions().isEmpty())
            assertTrue(Files.isRegularFile(fixture.sourceSkillFile), "移除中央制品不得删除微服务来源 Skill")

            fixture.database.connect().use { connection ->
                connection.prepareStatement(
                    "SELECT artifact_id, trash_path, revision_count, subscription_count FROM artifact_removal_history WHERE artifact_id = ?",
                ).use { statement ->
                    statement.setString(1, imported.artifact.id)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals(trashPath.toString(), rows.getString("trash_path"))
                        assertEquals(1, rows.getInt("revision_count"))
                        assertEquals(1, rows.getInt("subscription_count"))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：文件已经移入回收区，但数据库删除阶段失败。
     *
     * 预期原异常向上传递、工作目录与历史目录都恢复到原位置、数据库元数据仍可读，验证补偿
     * 事务不会留下“数据库指向不存在工作内容或快照”的半完成状态。
     */
    @Test
    fun `restores staged directory when metadata deletion fails`() {
        val temp = Files.createTempDirectory("ai-sync-remove-rollback-test")
        try {
            val fixture = createFixture(temp)
            val imported = fixture.centralService.importLocalSkill(fixture.centralService.listSkillComparisons().single().occurrences.single())
            val originalWorkingPath = assertNotNull(imported.artifact.workingPath)
            val originalHistoryRoot = imported.revision.storagePath.parent
            val failingService = CentralArtifactService(
                repository = FailingDeleteRepository(fixture.centralRepository),
                storage = fixture.storage,
            )

            val error = assertFailsWith<IllegalStateException> {
                failingService.removeLocalArtifact(imported.artifact.id)
            }

            assertTrue(error.message.orEmpty().contains("模拟数据库删除失败"))
            assertTrue(Files.isRegularFile(originalWorkingPath.resolve("SKILL.md")))
            assertTrue(Files.isRegularFile(originalHistoryRoot.resolve("r1/SKILL.md")))
            assertEquals(1, fixture.centralService.listLocalArtifacts().size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 创建包含来源项目、空目标项目、数据库、中央库和应用服务的完整夹具。
     *
     * @param temp 当前测试独占的临时根目录，必须已经存在。
     * @return 可供停用、移除及订阅断言复用的组件集合。
     */
    private fun createFixture(temp: Path): ManagementFixture {
        val workspace = Files.createDirectories(temp.resolve("workspace"))
        val sourceSkillFile = createProjectWithSkill(workspace.resolve("source-service"), "shared-review", "v1")
        createEmptyProject(workspace.resolve("target-service"))
        val database = SqliteDatabase(temp.resolve("data/sync.db"))
        val projectRepository = SqliteProjectRepository(database)
        val centralRepository = SqliteCentralArtifactRepository(database)
        val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
        val registered = ProjectWorkspaceService(projectRepository)
            .registerWorkspace(workspace, refreshAfterRegistration = true)
            .projects
        val targetProject = registered.single { it.name == "target-service" }
        val storage = CentralRegistryStorage(temp.resolve("registry"))
        return ManagementFixture(
            database = database,
            centralRepository = centralRepository,
            storage = storage,
            centralService = CentralArtifactService(centralRepository, storage),
            planningService = SyncPlanningService(projectRepository, centralRepository, subscriptionRepository),
            sourceSkillFile = sourceSkillFile,
            targetProjectId = targetProject.id,
        )
    }

    /** 创建一个可被扫描器识别的 Maven 项目及 Codex Skill，返回其 `SKILL.md` 路径。 */
    private fun createProjectWithSkill(root: Path, skillName: String, body: String): Path {
        createEmptyProject(root)
        val skillFile = root.resolve(".agents/skills/$skillName/SKILL.md")
        Files.createDirectories(skillFile.parent)
        Files.writeString(skillFile, skillContent(skillName, body))
        return skillFile
    }

    /** 创建不含 Skill 的 Maven/IDEA 项目，作为订阅目标。 */
    private fun createEmptyProject(root: Path) {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        Files.createDirectories(root.resolve(".idea"))
    }

    /** 生成具有稳定 frontmatter 名称的最小 Skill 内容。 */
    private fun skillContent(name: String, body: String): String =
        "---\nname: $name\n---\n# $body"

    /** 复用真实仓储的全部行为，仅让元数据删除稳定失败，用于验证文件补偿路径。 */
    private class FailingDeleteRepository(
        delegate: CentralArtifactRepository,
    ) : CentralArtifactRepository by delegate {
        /**
         * 模拟数据库事务失败；trashPath 已由服务传入但不会持久化。
         *
         * @throws IllegalStateException 每次调用固定抛出，触发服务恢复中央制品目录。
         */
        override fun deleteArtifact(artifactId: String, trashPath: Path?): ArtifactRemovalResult {
            throw IllegalStateException("模拟数据库删除失败：$artifactId")
        }
    }

    /** 测试所需组件和值对象；所有路径都位于同一个临时根目录。 */
    private data class ManagementFixture(
        val database: SqliteDatabase,
        val centralRepository: SqliteCentralArtifactRepository,
        val storage: CentralRegistryStorage,
        val centralService: CentralArtifactService,
        val planningService: SyncPlanningService,
        val sourceSkillFile: Path,
        val targetProjectId: String,
    )
}
