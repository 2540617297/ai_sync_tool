package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * M3 / v0.2.0 的十项目批量同步验收测试。
 *
 * 与单操作故障测试不同，本类验证产品级批量边界：同一个中央 Skill 能否部署到十个独立微服务，
 * 以及中间项目失败时已经完成、当前失败和尚未开始三组项目是否保持计划约定的不同状态。
 * 测试完全使用临时目录，不读取或修改开发者真实项目与 `~/.ai-sync-tool` 数据。
 */
class BatchSkillSyncAcceptanceTest {
    /**
     * 场景：十个空项目订阅同一中央 v1，然后中央升级为 v2。
     * 输入：10 个 CREATE 计划，随后 10 个 UPDATE 计划。
     * 预期：两批共 20 个项目作业全部成功；每个目标 Hash 等于对应 ACTIVE Hash，刷新计划均为 NO_CHANGE。
     */
    @Test
    fun `synchronizes one central skill to ten projects and upgrades all of them`() {
        withFixture { fixture ->
            val createPlans = fixture.planning.buildAllPlans()
            assertEquals(TARGET_PROJECT_COUNT, createPlans.size)
            assertTrue(createPlans.all { it.operations.single().operationType == SyncOperationType.CREATE })

            val createResult = fixture.execution().executeBatch(createPlans)

            assertTrue(createResult.success)
            assertEquals(TARGET_PROJECT_COUNT, createResult.results.size)
            assertTrue(createResult.skippedPlans.isEmpty())
            fixture.assertEveryTargetHasHash(fixture.activeHash)

            fixture.importSourceVersion("v2")
            val updatePlans = fixture.planning.buildAllPlans()
            assertEquals(TARGET_PROJECT_COUNT, updatePlans.size)
            assertTrue(updatePlans.all { it.operations.single().operationType == SyncOperationType.UPDATE })

            val updateResult = fixture.execution().executeBatch(updatePlans)

            assertTrue(updateResult.success)
            assertEquals(TARGET_PROJECT_COUNT, updateResult.results.size)
            assertTrue(updateResult.skippedPlans.isEmpty())
            fixture.assertEveryTargetHasHash(fixture.activeHash)
            assertTrue(
                fixture.planning.buildAllPlans().all { it.operations.single().operationType == SyncOperationType.NO_CHANGE },
                "全部项目写入和基线提交成功后，重新规划必须全部进入 NO_CHANGE。",
            )
            assertEquals(TARGET_PROJECT_COUNT * 2, fixture.execution().listRecentJobs(100).size)
        }
    }

    /**
     * 场景：十个项目已有 v1，升级 v2 时在第 5 个项目安装后注入失败。
     * 输入：按项目名排序的 10 个 UPDATE 计划。
     * 预期：前 4 个保留 v2；第 5 个回滚 v1；第 6～10 个完全不启动并保持 v1；返回 5 个结果和 5 个跳过计划。
     */
    @Test
    fun `stops ten project batch after fifth project fails and preserves each project boundary`() {
        withFixture { fixture ->
            val initial = fixture.execution().executeBatch(fixture.planning.buildAllPlans())
            assertTrue(initial.success)
            val v1Hash = fixture.activeHash

            fixture.importSourceVersion("v2")
            val v2Hash = fixture.activeHash
            val updatePlans = fixture.planning.buildAllPlans()
            val failingExecution = fixture.execution(
                faultInjector = SyncExecutionFaultInjector { _, target ->
                    if (target.toString().contains("target-05")) {
                        throw java.io.IOException("模拟第 5 个微服务安装后验证失败")
                    }
                },
            )

            val result = failingExecution.executeBatch(updatePlans)

            assertTrue(!result.success)
            assertEquals(5, result.results.size)
            assertEquals(5, result.skippedPlans.size)
            assertTrue(result.results.take(4).all { it.success })
            assertEquals("target-05", result.failedResult?.job?.projectName)
            assertEquals(SyncJobStatus.ROLLED_BACK, result.failedResult?.job?.status)
            assertEquals((6..10).map { "target-${it.toString().padStart(2, '0')}" }, result.skippedPlans.map { it.projectName })

            (1..4).forEach { index -> assertEquals(v2Hash, fixture.targetHash(index), "前序成功项目 target-$index 应保留 v2") }
            (5..10).forEach { index -> assertEquals(v1Hash, fixture.targetHash(index), "失败及未启动项目 target-$index 应保持 v1") }

            val replanned = fixture.planning.buildAllPlans().associateBy { it.projectName }
            (1..4).forEach { index ->
                assertEquals(SyncOperationType.NO_CHANGE, replanned.getValue(fixture.targetName(index)).operations.single().operationType)
            }
            (5..10).forEach { index ->
                assertEquals(SyncOperationType.UPDATE, replanned.getValue(fixture.targetName(index)).operations.single().operationType)
            }
            // 初始批次有 10 个成功作业，升级批次只启动前 5 个；跳过计划不得产生虚假日志。
            assertEquals(15, failingExecution.listRecentJobs(100).size)
        }
    }

    /** 创建并自动清理一个包含 1 个来源项目和 10 个目标项目的验收夹具。 */
    private fun withFixture(block: (BatchFixture) -> Unit) {
        val fixture = BatchFixture()
        try {
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    /**
     * 十项目验收环境，集中维护项目 ID、目标路径和中央 ACTIVE Hash。
     *
     * 所有服务共享同一个临时 SQLite，执行器的备份根也显式指向临时目录，确保测试失败时不会
     * 污染用户备份历史。项目命名使用两位数字，保证按名称排序时第 5 个稳定为 `target-05`。
     */
    private class BatchFixture {
        private val temp = Files.createTempDirectory("ai-sync-ten-project-acceptance")
        private val workspace = Files.createDirectories(temp.resolve("workspace"))
        private val sourceRoot = createEmptyProject(workspace.resolve("source-service"))
        private val sourceSkillFile = sourceRoot.resolve(".agents/skills/shared-review/SKILL.md")
        private val database = SqliteDatabase(temp.resolve("data/sync.db"))
        private val projects = SqliteProjectRepository(database)
        private val central = SqliteCentralArtifactRepository(database)
        private val subscriptions = SqliteSyncSubscriptionRepository(database)
        private val jobs = SqliteSyncExecutionRepository(database)
        private val workspaceService = ProjectWorkspaceService(projects)
        private val centralService = CentralArtifactService(central, CentralRegistryStorage(temp.resolve("registry")))
        private val targetRoots: Map<Int, Path>
        val planning: SyncPlanningService
        var activeHash: String
            private set

        init {
            write(sourceSkillFile, skillContent("v1"))
            (1..TARGET_PROJECT_COUNT).forEach { index -> createEmptyProject(workspace.resolve(targetName(index))) }
            val registered = workspaceService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
            targetRoots = registered
                .filter { it.name.startsWith("target-") }
                .associate { project -> project.name.substringAfterLast('-').toInt() to project.rootPath }
            require(targetRoots.size == TARGET_PROJECT_COUNT) { "验收夹具未登记完整的 $TARGET_PROJECT_COUNT 个目标项目" }

            val sourceOccurrence = centralService.listSkillComparisons().single().occurrences.single()
            val imported = centralService.importLocalSkillWithConfirmation(sourceOccurrence)
            activeHash = imported.revision.contentHash
            planning = SyncPlanningService(projects, central, subscriptions)
            registered.filter { it.name.startsWith("target-") }
                .sortedBy { it.name }
                .forEach { project -> planning.subscribe(project.id, imported.artifact.id, ToolType.CODEX) }
        }

        /** 构造批量执行器；[faultInjector] 可按目标路径只破坏指定项目。 */
        fun execution(
            faultInjector: SyncExecutionFaultInjector = SyncExecutionFaultInjector.NONE,
        ): SyncExecutionService = SyncExecutionService(
            planningService = planning,
            subscriptionRepository = subscriptions,
            executionRepository = jobs,
            backupRoot = temp.resolve("backups"),
            faultInjector = faultInjector,
        )

        /** 修改来源正文、刷新唯一来源项目扫描缓存并导入新的 ACTIVE Revision。 */
        fun importSourceVersion(body: String) {
            write(sourceSkillFile, skillContent(body))
            val sourceProject = projects.listProjects().single { it.name == "source-service" }
            workspaceService.refreshProject(sourceProject.id)
            val normalizedSourceRoot = sourceSkillFile.parent.toAbsolutePath().normalize()
            val occurrence = centralService.listSkillComparisons()
                .flatMap { it.occurrences }
                .single { it.path.toAbsolutePath().normalize() == normalizedSourceRoot }
            activeHash = centralService.importLocalSkillWithConfirmation(occurrence).revision.contentHash
        }

        /** 断言十个目标目录都等于 [expectedHash]；不存在或内容不完整时 Hash 计算会直接使测试失败。 */
        fun assertEveryTargetHasHash(expectedHash: String) {
            (1..TARGET_PROJECT_COUNT).forEach { index ->
                assertEquals(expectedHash, targetHash(index), "${targetName(index)} 未同步到预期中央版本")
            }
        }

        /** 返回指定编号目标 Skill 目录的实时 SHA-256。 */
        fun targetHash(index: Int): String = FileHasher().hash(targetRoots.getValue(index).resolve(TARGET_RELATIVE_PATH))

        /** 返回稳定的两位数字项目名。 */
        fun targetName(index: Int): String = Companion.targetName(index)

        /** 清理临时数据库、中央库、备份和十一份项目目录。 */
        fun close() {
            temp.toFile().deleteRecursively()
        }

        companion object {
            /** 创建能被工作区发现服务登记的空 Maven/IDE 项目。 */
            private fun createEmptyProject(root: Path): Path {
                Files.createDirectories(root)
                Files.writeString(root.resolve("pom.xml"), "<project />")
                Files.createDirectories(root.resolve(".idea"))
                return root
            }

            /** 创建父目录并写入测试文本。 */
            private fun write(path: Path, content: String) {
                Files.createDirectories(path.parent)
                Files.writeString(path, content)
            }

            /** 生成具有固定名称、正文版本可变的 Skill 内容。 */
            private fun skillContent(body: String): String = "---\nname: shared-review\n---\n# $body"

            /** 生成 target-01 到 target-10，保证字典序等于数值顺序。 */
            private fun targetName(index: Int): String = "target-${index.toString().padStart(2, '0')}"
        }
    }

    companion object {
        /** M3 验收标准要求的目标微服务数量。 */
        private const val TARGET_PROJECT_COUNT = 10

        /** Codex 订阅策略生成的目标 Skill 相对路径。 */
        /** 新安装默认把 Codex Skill 部署到 `.codex/skills`；来源仍保留 `.agents` 验证兼容扫描。 */
        private val TARGET_RELATIVE_PATH: Path = Path.of(".codex", "skills", "shared-review")
    }
}
