package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.RuleConfigurationParser
import com.ttxp.aisync.infrastructure.RuleCanonicalCodec
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.CentralArtifactImportCommand
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证 Rule 订阅路径、本地性约束、目标碰撞和双 Hash 只读计划。 */
class RuleSyncPlanningServiceTest {
    /**
     * 场景：升级数据库中仍保留会整文件写入 AGENTS.md 的旧版 canonical Rule。
     * 预期：订阅关系可以继续展示，但计划明确标记旧协议冲突并关闭执行安全门，不能覆盖项目本地内容。
     */
    @Test
    fun `blocks legacy codex whole file rule until explicit migration`() {
        val fixture = createFixture("rule-legacy-codex")
        try {
            val legacyDirectory = Files.createDirectories(fixture.temp.resolve("legacy-registry/revision-1"))
            val legacyDocument = RuleConfigurationParser().parseText(
                ToolType.CODEX,
                Path.of("AGENTS.md"),
                "# Legacy whole-file instructions\n",
            ).document
            val encoded = RuleCanonicalCodec().encode(legacyDocument)
            Files.write(legacyDirectory.resolve("rule.json"), encoded.bytes)
            val artifact = fixture.centralRepository.importAndActivate(
                CentralArtifactImportCommand(
                    namespace = ArtifactNamespace.LOCAL,
                    type = ArtifactType.RULE,
                    name = "legacy-agents",
                    normalizedName = "legacy-agents",
                    storageKey = "legacy-agents",
                    contentHash = encoded.contentHash,
                    sourceProjectId = fixture.sourceId,
                    sourcePath = fixture.source.resolve("AGENTS.md"),
                    storagePath = legacyDirectory,
                ),
            ).artifact
            fixture.ruleService.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)

            val operation = fixture.ruleService.buildPlan(fixture.targetId).operations.single()

            assertEquals(SyncState.CONFLICT, operation.state)
            assertTrue(!operation.executionSupported)
            assertTrue(operation.warnings.any { it.contains("旧式 Codex 整文件") })
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：从来源项目导入 Cursor Rule，再订阅到另一个项目的 Cursor 目标。
     * 预期：目标缺失时建议 CREATE；人工放入与渲染结果相同的文件后变为 IN_SYNC，计划过程不写文件。
     */
    @Test
    fun `builds read only rule plan with rendered target hash`() {
        val fixture = createFixture("rule-plan")
        try {
            val sourceRule = fixture.source.resolve(".cursor/rules/kotlin-style.mdc")
            Files.createDirectories(sourceRule.parent)
            Files.writeString(sourceRule, "---\nglobs: [\"**/*.kt\"]\n---\n# Kotlin")
            fixture.refresh()

            val occurrence = fixture.centralService.listRuleOccurrences().single()
            val artifact = fixture.centralService.importLocalRule(occurrence).artifact
            fixture.ruleService.subscribe(fixture.targetId, artifact.id, ToolType.CURSOR)

            val missingPlan = fixture.ruleService.buildPlan(fixture.targetId).operations.single()
            assertEquals(SyncOperationType.CREATE, missingPlan.operationType)
            assertEquals(SyncState.MISSING, missingPlan.state)
            assertTrue(Files.notExists(missingPlan.targetPath))
            assertEquals(RuleContentChangeType.CREATE, missingPlan.contentDiff?.changeType)
            assertTrue(requireNotNull(missingPlan.contentDiff?.addedLineCount) > 0)

            val rendered = RuleTargetFormatRenderer().render(
                RuleConfigurationParser().parse(ToolType.CURSOR, sourceRule).document.copy(name = occurrence.name),
                ToolType.CURSOR,
            )
            Files.createDirectories(missingPlan.targetPath.parent)
            Files.write(missingPlan.targetPath, rendered.bytes)
            val inSync = fixture.ruleService.buildPlan(fixture.targetId).operations.single()
            assertEquals(SyncOperationType.NO_CHANGE, inSync.operationType)
            assertEquals(SyncState.IN_SYNC, inSync.state)
            assertEquals(inSync.desiredTargetHash, inSync.targetHash)
            assertEquals(RuleContentChangeType.NO_CHANGE, inSync.contentDiff?.changeType)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：原始 Cursor MDC 声明 Codex 投影后创建跨工具订阅。
     * 预期：订阅层接受该目标，并按模块化引用协议创建独立 Guidance；AGENTS.md 只进入辅助容器快照，
     * 不再把跨工具支持错误实现成整文件覆盖。
     */
    @Test
    fun `plans raw cursor mdc codex target as referenced guidance`() {
        val fixture = createFixture("rule-collision")
        try {
            val rules = fixture.source.resolve(".cursor/rules")
            Files.createDirectories(rules)
            Files.writeString(rules.resolve("first.mdc"), "# First")
            Files.writeString(rules.resolve("second.mdc"), "# Second")
            fixture.refresh()
            val artifacts = fixture.centralService.listRuleOccurrences().map { fixture.centralService.importLocalRule(it).artifact }

            fixture.ruleService.subscribe(fixture.targetId, artifacts.first().id, ToolType.CODEX)
            val operation = fixture.ruleService.buildPlan(fixture.targetId).operations.single()
            assertTrue(operation.compatibility.allowed)
            assertTrue(operation.executionSupported)
            assertEquals(SyncState.MISSING, operation.state)
            assertEquals(RuleTargetManagementMode.REFERENCED_GUIDANCE, operation.managementMode)
            assertTrue(operation.targetPath.toString().replace('\\', '/').contains("/.codex/guidance/"))
            assertTrue(operation.warnings.any { it.contains("AGENTS.md 仅维护辅助引用") })
            assertEquals(1, fixture.ruleService.listSubscriptions().size)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：来源项目导入 CLAUDE.local.md，并尝试订阅回来源项目及另一个项目。
     * 预期：来源项目可以建立 Claude 独立 Rule 文件订阅并生成可执行计划；
     * 另一个项目仍因 localOnly 被阻断。
     */
    @Test
    fun `plans local claude independent rule only for source project`() {
        val fixture = createFixture("rule-local")
        try {
            Files.writeString(fixture.source.resolve("CLAUDE.local.md"), "# Private local rule")
            fixture.refresh()
            val artifact = fixture.centralService.importLocalRule(fixture.centralService.listRuleOccurrences().single()).artifact

            fixture.ruleService.subscribe(fixture.sourceId, artifact.id, ToolType.CLAUDE)
            val operation = fixture.ruleService.buildPlan(fixture.sourceId).operations.single()
            assertEquals(RuleTargetManagementMode.INDEPENDENT_FILE, operation.managementMode)
            assertTrue(operation.targetPath.toString().replace('\\', '/').contains("/.claude/rules/"))
            assertEquals(SyncState.MISSING, operation.state)
            assertTrue(operation.executionSupported)

            val error = assertFailsWith<IllegalStateException> {
                fixture.ruleService.subscribe(fixture.targetId, artifact.id, ToolType.CLAUDE)
            }
            assertTrue(error.message.orEmpty().contains("只允许同步回"))
            assertEquals(1, fixture.ruleService.listSubscriptions().size)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：目标项目同时订阅两条标准 Codex Rule。
     * 预期：两条订阅各自拥有稳定 Guidance 文件，同时共享同一个最终 AGENTS 辅助入口和 manifest
     * 快照；具体 Guidance Hash 独立决定各自状态。
     */
    @Test
    fun `groups multiple codex rules into one referenced bundle plan`() {
        val fixture = createFixture("rule-managed-container")
        try {
            val first = fixture.centralService.saveManagedRule(
                ManagedRuleDraft(
                    title = "Java 开发规范",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Java 规范\n\n- 检查空指针\n",
                    supportedTools = setOf(ToolType.CODEX),
                ),
            ).artifact
            val second = fixture.centralService.saveManagedRule(
                ManagedRuleDraft(
                    title = "Review 规范",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Review 规范\n\n- 检查事务边界\n",
                    supportedTools = setOf(ToolType.CODEX),
                ),
            ).artifact

            fixture.ruleService.subscribe(fixture.targetId, first.id, ToolType.CODEX)
            fixture.ruleService.subscribe(fixture.targetId, second.id, ToolType.CODEX)
            val operations = fixture.ruleService.buildPlan(fixture.targetId).operations

            assertEquals(2, operations.size)
            assertTrue(operations.all { it.managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE })
            assertEquals(2, operations.map { it.targetPath }.distinct().size)
            assertEquals(1, operations.map { it.desiredContainerHash }.distinct().size)
            assertTrue(operations.all { it.state == SyncState.MISSING && it.executionSupported })
            assertTrue(operations.all { it.desiredManifestHash != null })
            assertTrue(operations.all { it.contentDiff?.changeType == RuleContentChangeType.CREATE })
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：目标项目订阅两个标准 Rule，但同步中心本次只勾选其中一个订阅。
     * 预期：范围计划只包含被勾选的订阅 ID；另一条订阅不会进入操作列表，且所选操作仍使用
     * 引用 Guidance 协议生成可执行快照，证明 UI 的单 Rule/单项目范围可以安全落到规划层。
     */
    @Test
    fun `builds rule plan for selected subscription scope only`() {
        val fixture = createFixture("rule-scoped-plan")
        try {
            val first = fixture.centralService.saveManagedRule(
                ManagedRuleDraft(
                    title = "Scoped Java",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Scoped Java\n",
                    supportedTools = setOf(ToolType.CODEX),
                ),
            ).artifact
            val second = fixture.centralService.saveManagedRule(
                ManagedRuleDraft(
                    title = "Scoped Review",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Scoped Review\n",
                    supportedTools = setOf(ToolType.CODEX),
                ),
            ).artifact
            val selected = fixture.ruleService.subscribe(fixture.targetId, first.id, ToolType.CODEX)
            fixture.ruleService.subscribe(fixture.targetId, second.id, ToolType.CODEX)

            val scoped = fixture.ruleService.buildPlans(setOf(selected.id))

            assertEquals(1, scoped.size)
            assertEquals(listOf(selected.id), scoped.single().operations.map { it.subscriptionId })
            assertEquals(RuleTargetManagementMode.REFERENCED_GUIDANCE, scoped.single().operations.single().managementMode)
            assertTrue(scoped.single().operations.single().executionSupported)
        } finally {
            fixture.close()
        }
    }

    /** 创建包含来源/目标两个 Maven 标记项目、SQLite 仓储和应用服务的隔离夹具。 */
    private fun createFixture(prefix: String): Fixture {
        val temp = Files.createTempDirectory("ai-sync-$prefix-test")
        val workspace = Files.createDirectories(temp.resolve("workspace"))
        val source = createProject(workspace.resolve("source"))
        val target = createProject(workspace.resolve("target"))
        val database = SqliteDatabase(temp.resolve("data/sync.db"))
        val projectRepository = SqliteProjectRepository(database)
        val workspaceService = ProjectWorkspaceService(projectRepository)
        val centralRepository = SqliteCentralArtifactRepository(database)
        val subscriptionRepository = SqliteSyncSubscriptionRepository(database)
        val centralService = CentralArtifactService(centralRepository, CentralRegistryStorage(temp.resolve("registry")))
        // 两个项目在夹具创建时只有构建标记、尚无 AI 制品；自动发现会按产品规则跳过这类空项目，
        // 因此模拟用户明确“手动登记”，把目标作为合法空同步目录保留下来。
        val sourceProject = workspaceService.registerDirectoryAsProject(source)
        val targetProject = workspaceService.registerDirectoryAsProject(target)
        val ruleService = RuleSyncPlanningService(projectRepository, centralRepository, subscriptionRepository)
        return Fixture(
            temp = temp,
            source = source,
            target = target,
            sourceId = sourceProject.id,
            targetId = targetProject.id,
            workspaceService = workspaceService,
            centralService = centralService,
            centralRepository = centralRepository,
            ruleService = ruleService,
        )
    }

    /** 创建能被工作区发现器识别的最小项目。 */
    private fun createProject(root: Path): Path {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        return root
    }

    /** 隔离测试资源；refresh 会重新扫描两个项目，close 递归清理临时目录。 */
    private data class Fixture(
        val temp: Path,
        val source: Path,
        val target: Path,
        val sourceId: String,
        val targetId: String,
        val workspaceService: ProjectWorkspaceService,
        val centralService: CentralArtifactService,
        val centralRepository: SqliteCentralArtifactRepository,
        val ruleService: RuleSyncPlanningService,
    ) {
        /** 刷新来源和目标项目扫描缓存，使随后导入使用最新 Hash。 */
        fun refresh() {
            workspaceService.refreshProject(sourceId)
            workspaceService.refreshProject(targetId)
        }

        /** 删除本测试创建的临时目录；其中不包含用户数据。 */
        fun close() {
            temp.toFile().deleteRecursively()
        }
    }
}
