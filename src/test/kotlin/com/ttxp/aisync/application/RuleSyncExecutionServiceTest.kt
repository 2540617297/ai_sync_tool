package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.ManagedRuleBlockCodec
import com.ttxp.aisync.infrastructure.ManagedRuleContainerWriter
import com.ttxp.aisync.infrastructure.ManagedRuleWriteFaultInjector
import com.ttxp.aisync.infrastructure.RuleProjectManifestCodec
import com.ttxp.aisync.infrastructure.RuleFileWriteRequest
import com.ttxp.aisync.infrastructure.RuleCanonicalCodec
import com.ttxp.aisync.infrastructure.RuleConfigurationParser
import com.ttxp.aisync.infrastructure.RuleSafeFileWriter
import com.ttxp.aisync.infrastructure.RuleWriteFaultInjector
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.UpsertSubscriptionCommand
import com.ttxp.aisync.infrastructure.database.CentralArtifactImportCommand
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证 Rule 项目级执行、精确接管授权、失败补偿和 RULE 类型中断恢复。 */
class RuleSyncExecutionServiceTest {
    /** 仅完成持久化双备份时崩溃，恢复器应保留旧入口文件、旧 manifest 和旧模块基线。 */
    /** 旧入口文件已移到 rollback、新目标尚未安装时崩溃，恢复器应从持久化备份重建旧入口。 */
    /** 新入口已安装而 manifest 仍是旧版本时崩溃，恢复器必须同时回退入口文件与 manifest。 */
    /** 新入口和新 manifest 都已安装但模块基线尚未提交时崩溃，恢复器必须共同恢复两份旧文件。 */
    /**
     * 场景：同一项目通过新版入口订阅两条 Codex Rule，AGENTS.md 已包含项目自有说明。
     * 预期：一次 Bundle 事务安装两个独立 Guidance、一个辅助入口和一个 manifest；Guidance Hash 独立
     * 保存为基线。人工删除 AGENTS 引用后 Guidance 状态仍为 IN_SYNC，但共享容器 Hash 会驱动
     * 第二次 Bundle 事务补回已订阅的 ref，且不覆盖项目自有说明。
     */
    @Test
    fun `executes multiple codex rules as one referenced guidance bundle`() {
        val fixture = createFixture("rule-referenced-execution")
        try {
            val first = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Java Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Java body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "修改 Java 文件时使用。",
                ),
            ).artifact
            val second = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Review Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Review body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "代码审查时使用。",
                    applicationScope = RuleApplicationScope.REQUIRED,
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, first.id, ToolType.CODEX)
            fixture.planning.subscribe(fixture.targetId, second.id, ToolType.CODEX)
            val agents = fixture.target.resolve("AGENTS.md")
            write(agents, "# Project index\n\nKeep local commands.\n")

            val plan = fixture.planning.buildPlan(fixture.targetId)
            val result = fixture.execution().execute(plan)
            val manifest = RuleProjectManifestCodec().read(fixture.target)

            assertEquals(1, result.writes.size)
            assertEquals(2, result.baselines.size)
            assertTrue(plan.operations.all { Files.isRegularFile(it.targetPath) })
            assertTrue(plan.operations.all { "--" !in it.targetPath.fileName.toString() })
            assertTrue(Files.readString(agents).startsWith("# Project index\n\nKeep local commands.\n"))
            assertTrue(Files.readString(agents).contains(".codex/guidance/"))
            assertTrue(Files.readString(agents).contains("处理相关任务前，必须完整读取并遵守："))
            assertEquals(2, manifest.containers.single().rules.size)
            assertTrue(manifest.containers.single().rules.all { it.targetRelativePath?.startsWith(".codex/guidance/") == true })
            assertTrue(fixture.planning.buildPlan(fixture.targetId).operations.all { it.state == SyncState.IN_SYNC })

            Files.writeString(agents, "# Project index\n\nUser removed generated references.\n")
            val repairPlan = fixture.planning.buildPlan(fixture.targetId)
            assertTrue(repairPlan.operations.all { it.state == SyncState.IN_SYNC })
            assertTrue(repairPlan.operations.all { it.containerHash != it.desiredContainerHash })
            assertTrue(repairPlan.operations.all {
                it.auxiliaryContainerDiff?.changeType == RuleContentChangeType.UPDATE
            })
            assertTrue(repairPlan.operations.all { operation ->
                operation.auxiliaryContainerDiff?.lines.orEmpty().any { line ->
                    line.type == com.ttxp.aisync.domain.RuleContentDiffLineType.ADDED &&
                        line.text.contains(".codex/guidance/")
                }
            })

            val repairResult = fixture.execution().execute(repairPlan)
            val repairedAgents = Files.readString(agents)
            assertEquals(1, repairResult.writes.size)
            assertTrue(repairedAgents.startsWith("# Project index\n\nUser removed generated references.\n"))
            assertTrue(repairedAgents.contains("修改 Java 文件时使用。"))
            assertTrue(repairedAgents.contains("代码审查时使用。"))
            assertEquals(2, Regex("\\.codex/guidance/[^)]+\\.md").findAll(repairedAgents).count())
            assertTrue(fixture.planning.buildPlan(fixture.targetId).operations.all {
                it.containerHash == it.desiredContainerHash
            })
        } finally {
            fixture.close()
        }
    }

    /**
     * 验证目标：Codex 受管入口被人工改写且 ref 删除后，允许显式授权保留现场并在文件尾追加。
     * 场景：Guidance 与基线仍一致，AGENTS 标题、简介和 REQUIRED 提示都被改写，无法安全原位替换。
     * 预期：规划标记逐卡授权；无授权执行失败且不写文件，授权后原子追加标准入口并恢复稳定计划。
     */
    @Test
    fun `requires approval before appending codex entry after manual agents changes`() {
        val fixture = createFixture("rule-agents-approved-append")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "java-dev-standards",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "# Java 开发规范\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingTitle = "java-dev-standards",
                    routingSummary = "Java 代码开发规范。在编写、修改、重构或审查 Java 代码（*.java）时使用此规则",
                    applicationScope = RuleApplicationScope.REQUIRED,
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)
            val initialPlan = fixture.planning.buildPlan(fixture.targetId)
            fixture.execution().execute(initialPlan)

            val agents = fixture.target.resolve("AGENTS.md")
            val manual = buildString {
                append("# 项目说明\r\n\r\n测试\r\n")
                append("### java-dev-standards测试\r\n\r\n")
                append("Java 代码开发规范。在编写、修改、重构或审查 Java 代码（*.java）时使用此规则 测试\r\n\r\n")
                append("处理相关任务前，必须完整读取并遵守：测试")
            }
            Files.writeString(agents, manual)

            val appendPlan = fixture.planning.buildPlan(fixture.targetId)
            val operation = appendPlan.operations.single()
            assertTrue(operation.auxiliaryAppendApprovalRequired)
            assertTrue(operation.containerHash != operation.desiredContainerHash)

            assertFailsWith<IllegalArgumentException> {
                fixture.execution().execute(appendPlan)
            }
            assertEquals(manual, Files.readString(agents))

            val result = fixture.execution().execute(
                appendPlan,
                RuleSyncExecutionApproval(agentsAppendSubscriptionIds = setOf(operation.subscriptionId)),
            )
            val installed = Files.readString(agents)
            assertEquals(1, result.writes.size)
            assertTrue(installed.startsWith(manual))
            assertTrue(installed.contains("\r\n\r\n# java-dev-standards\r\n"))
            assertEquals(2, Regex("\\.codex/guidance/java-dev-standards\\.md").findAll(installed).count())

            val stable = fixture.planning.buildPlan(fixture.targetId).operations.single()
            assertFalse(stable.auxiliaryAppendApprovalRequired)
            assertEquals(stable.containerHash, stable.desiredContainerHash)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：旧测试版已经为 Cursor MDC 保存 Codex → AGENTS.md 订阅，但从未成功同步、没有基线。
     * 预期：首次执行安全升级为 Guidance Bundle；订阅 ID 即使仍保留旧路径，也能由 manifest 证明
     * 已切换协议，下一次规划保持 IN_SYNC。manifest 被误删时，只要 Guidance Hash 仍精确命中最后成功
     * 基线就安全重建；Guidance 同时被修改时证据不足，必须继续按旧整文件安全门阻断。
     */
    @Test
    fun `upgrades unsynced raw mdc agents subscription to referenced guidance`() {
        val fixture = createFixture("rule-raw-migration")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Legacy raw MDC",
                    kind = ManagedRuleKind.CURSOR_MDC,
                    content = "---\ndescription: Java rule\nglobs: \"**/*.java\"\nalwaysApply: false\n---\n# Java rule\n",
                    supportedTools = setOf(ToolType.CODEX, ToolType.CURSOR),
                    routingSummary = "修改 Java 文件时使用。",
                ),
            ).artifact
            val subscription = fixture.subscriptions.upsertSubscription(
                UpsertSubscriptionCommand(fixture.targetId, artifact.id, ToolType.CODEX, "AGENTS.md"),
            )

            val firstPlan = fixture.planning.buildPlan(fixture.targetId)
            assertEquals(RuleTargetManagementMode.REFERENCED_GUIDANCE, firstPlan.operations.single().managementMode)
            fixture.execution().execute(firstPlan)
            val after = fixture.planning.buildPlan(fixture.targetId).operations.single()

            assertEquals(subscription.id, after.subscriptionId)
            assertEquals(RuleTargetManagementMode.REFERENCED_GUIDANCE, after.managementMode)
            assertEquals(SyncState.IN_SYNC, after.state)
            assertTrue(Files.readString(after.targetPath).contains("# Java rule"))

            val manifestPath = RuleProjectManifestCodec().path(fixture.target)
            Files.delete(manifestPath)
            val recoverable = fixture.planning.buildPlan(fixture.targetId).operations.single()
            assertEquals(RuleTargetManagementMode.REFERENCED_GUIDANCE, recoverable.managementMode)
            assertEquals(SyncState.IN_SYNC, recoverable.state)
            assertEquals(null, recoverable.manifestHash)
            assertTrue(recoverable.warnings.any { it.contains("将安全重建清单") })
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            assertTrue(Files.isRegularFile(manifestPath))

            // 历史版本使用 name--artifactHash.md；清单丢失后也只能以同一基线 Hash 恢复该真实旧路径，
            // 不得借恢复过程把文件静默搬到现行无 Hash 路径。
            val legacyGuidance = fixture.target.resolve(
                RuleTargetPathPolicy.legacyCodexGuidanceRelativePath("legacy-raw-mdc", artifact.id),
            )
            Files.move(after.targetPath, legacyGuidance)
            Files.delete(manifestPath)
            val legacyRecoverable = fixture.planning.buildPlan(fixture.targetId).operations.single()
            assertEquals(legacyGuidance, legacyRecoverable.targetPath)
            assertEquals(SyncState.IN_SYNC, legacyRecoverable.state)
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            assertTrue(Files.isRegularFile(legacyGuidance))
            assertTrue(!Files.exists(after.targetPath))

            // 清单和 Guidance 同时变化时不能仅凭文件存在猜测所有权，否则会掩盖真实本地修改。
            Files.delete(manifestPath)
            Files.writeString(legacyGuidance, "# 用户修改后的 Guidance\n")
            val blocked = fixture.planning.buildPlan(fixture.targetId).operations.single()
            assertEquals(RuleTargetManagementMode.INDEPENDENT_FILE, blocked.managementMode)
            assertEquals(SyncState.CONFLICT, blocked.state)
            assertTrue(blocked.warnings.any { it.contains("旧式 Codex 整文件") })
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：一条 Codex Guidance 已成功部署，AGENTS.md 同时包含项目自有说明和应用生成的唯一引用。
     * 预期：删除计划可执行；确认后 Guidance 不存在、对应引用与 manifest 身份被清理，项目自有说明和
     * 中央 Rule 保持不变，最后才删除订阅及其基线。
     */
    @Test
    fun `removes codex guidance and its exact auxiliary identity`() {
        val fixture = createFixture("rule-referenced-removal")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Java Removal Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Java removal body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "修改 Java 文件时使用。",
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)
            val agents = fixture.target.resolve("AGENTS.md")
            write(agents, "# Project-owned instructions\n\nKeep this paragraph.\n")
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            val deployed = fixture.planning.buildPlan(fixture.targetId).operations.single()

            val removalPlan = fixture.planning.buildRemovalPlan(fixture.targetId, artifact.id, ToolType.CODEX)
            val removal = removalPlan.operations.single()
            assertEquals(RuleTargetManagementMode.REFERENCED_GUIDANCE, removal.managementMode)
            assertEquals(com.ttxp.aisync.domain.SyncOperationType.DELETE, removal.operationType)
            assertTrue(removal.executionSupported)
            assertEquals(RuleContentChangeType.DELETE, removal.contentDiff?.changeType)

            fixture.execution().executeRemoval(removalPlan)

            assertFalse(Files.exists(deployed.targetPath))
            val remainingAgents = Files.readString(agents)
            assertTrue(remainingAgents.startsWith("# Project-owned instructions\n\nKeep this paragraph.\n"))
            assertFalse(remainingAgents.contains(".codex/guidance/"))
            assertTrue(RuleProjectManifestCodec().read(fixture.target).containers.isEmpty())
            assertTrue(fixture.planning.listSubscriptions().none { it.subscription.id == removal.subscriptionId })
            assertNotNull(fixture.central.loadManagedRuleDraft(artifact.id))
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：Codex Rule 部署后，用户把 AGENTS 引用展示文本改写，导致自动删除为避免悬空引用而阻断。
     * 预期：应用内编辑服务允许用户删除相关引用并只暂存内存草稿；重新规划后删除按钮恢复可用，磁盘
     * 内容保持原样；最终确认才将草稿、Guidance 删除和 manifest 更新作为同一事务提交。
     */
    @Test
    fun `edits rewritten agents reference and unblocks codex removal`() {
        val fixture = createFixture("rule-agents-removal-editor")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Editable Java Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Editable Java body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "编辑器删除引用测试。",
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)
            val agents = fixture.target.resolve("AGENTS.md")
            write(agents, "# Project instructions\n")
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            val deployed = fixture.planning.buildPlan(fixture.targetId).operations.single()
            val referencePath = fixture.target.relativize(deployed.targetPath).joinToString("/")
            Files.writeString(
                agents,
                Files.readString(agents).replace(
                    "- [$referencePath]($referencePath)",
                    "- [用户改写的 Rule 引用]($referencePath)",
                ),
            )
            val blocked = fixture.planning.buildRemovalPlan(fixture.targetId, artifact.id, ToolType.CODEX).operations.single()
            assertFalse(blocked.executionSupported)
            assertTrue(blocked.warnings.any { it.contains("AGENTS") && it.contains("人工") })

            val editor = RuleProjectAgentsEditorService(fixture.planning)
            val snapshot = editor.open(fixture.targetId, artifact.id)
            assertTrue(snapshot.guidanceReferencePath.startsWith(".codex/guidance/"))
            val originalAgents = Files.readString(agents)
            val draft = editor.stage(snapshot, "# Project instructions\n")
            val refreshedPlan = fixture.planning.buildRemovalPlan(
                fixture.targetId,
                artifact.id,
                ToolType.CODEX,
                draft,
            )
            val refreshed = refreshedPlan.operations.single()

            assertTrue(refreshed.executionSupported)
            assertEquals(originalAgents, Files.readString(agents))

            fixture.execution().executeRemoval(refreshedPlan, RuleDeploymentRemovalApproval(draft))

            assertEquals("# Project instructions\n", Files.readString(agents))
            assertFalse(Files.exists(deployed.targetPath))
            assertTrue(fixture.planning.listSubscriptions().none { it.subscription.artifactId == artifact.id })
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：用户打开应用内 AGENTS 编辑器后，外部 IDE 又修改了同一文件。
     * 预期：暂存前实时 Hash 复核拒绝接受草稿，外部内容保持不变，用户必须重新打开后合并。
     */
    @Test
    fun `rejects agents editor save after external modification`() {
        val fixture = createFixture("rule-agents-editor-stale")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Stale Java Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Stale body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "并发修改测试。",
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            val editor = RuleProjectAgentsEditorService(fixture.planning)
            val snapshot = editor.open(fixture.targetId, artifact.id)
            val external = snapshot.content + "\n外部 IDE 新增说明。\n"
            Files.writeString(snapshot.agentsPath, external)

            val error = assertFailsWith<IllegalStateException> {
                editor.stage(snapshot, "# User draft\n")
            }

            assertTrue(error.message.orEmpty().contains("其它程序修改"))
            assertEquals(external, Files.readString(snapshot.agentsPath))
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：用户已经暂存可解除阻断的 AGENTS 草稿，最终确认前外部 IDE 修改了磁盘文件。
     * 预期：执行前重规划识别 Hash 漂移并拒绝整个 Bundle；外部内容、Guidance 和订阅全部保持不变。
     */
    @Test
    fun `rejects staged agents removal after external modification`() {
        val fixture = createFixture("rule-agents-staged-removal-stale")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Staged Stale Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Staged stale body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "确认前并发修改测试。",
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            val deployed = fixture.planning.buildPlan(fixture.targetId).operations.single()
            val editor = RuleProjectAgentsEditorService(fixture.planning)
            val snapshot = editor.open(fixture.targetId, artifact.id)
            val draft = editor.stage(snapshot, "# User-owned instructions\n")
            val removalPlan = fixture.planning.buildRemovalPlan(
                fixture.targetId,
                artifact.id,
                ToolType.CODEX,
                draft,
            )
            assertTrue(removalPlan.operations.single().executionSupported)
            val external = snapshot.content + "\n外部 IDE 在确认前新增说明。\n"
            Files.writeString(snapshot.agentsPath, external)

            assertFailsWith<StaleSyncPlanException> {
                fixture.execution().executeRemoval(removalPlan, RuleDeploymentRemovalApproval(draft))
            }

            assertEquals(external, Files.readString(snapshot.agentsPath))
            assertTrue(Files.isRegularFile(deployed.targetPath))
            assertTrue(fixture.planning.listSubscriptions().any { it.subscription.artifactId == artifact.id })
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：Cursor 独立 Rule 已成功部署且目标仍等于最后成功基线。
     * 预期：删除使用独立文件安全写入器的持久化备份与原子移动协议，成功后文件和订阅都消失；中央
     * Revision 不受项目级移除影响。
     */
    @Test
    fun `removes trusted cursor independent rule file`() {
        val fixture = createFixture("rule-independent-removal")
        try {
            val artifactId = fixture.importCursorRule("removable", "# Removable Cursor rule\n")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            val deployed = fixture.planning.buildPlan(fixture.targetId).operations.single()

            val removalPlan = fixture.planning.buildRemovalPlan(fixture.targetId, artifactId, ToolType.CURSOR)
            val removal = removalPlan.operations.single()
            assertEquals(RuleTargetManagementMode.INDEPENDENT_FILE, removal.managementMode)
            assertEquals(SyncState.IN_SYNC, removal.state)
            assertTrue(removal.executionSupported)

            fixture.execution().executeRemoval(removalPlan)

            assertFalse(Files.exists(deployed.targetPath))
            assertTrue(fixture.planning.listSubscriptions().none { it.subscription.id == removal.subscriptionId })
            assertNotNull(fixture.central.loadManagedRuleDraft(artifactId))
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：Cursor Rule 同步后被项目人工修改，再请求从项目移除。
     * 预期：规划识别为本地修改并关闭执行安全门，执行器拒绝调用且项目文件、订阅均保持不变。
     */
    @Test
    fun `blocks independent rule removal after local modification`() {
        val fixture = createFixture("rule-independent-removal-blocked")
        try {
            val artifactId = fixture.importCursorRule("locally-modified", "# Central body\n")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
            val target = fixture.planning.buildPlan(fixture.targetId).operations.single().targetPath
            Files.writeString(target, "# User changed body\n")

            val removalPlan = fixture.planning.buildRemovalPlan(fixture.targetId, artifactId, ToolType.CURSOR)
            val removal = removalPlan.operations.single()
            assertEquals(SyncState.LOCAL_MODIFIED, removal.state)
            assertFalse(removal.executionSupported)
            assertFailsWith<IllegalArgumentException> { fixture.execution().executeRemoval(removalPlan) }
            assertEquals("# User changed body\n", Files.readString(target))
            assertTrue(fixture.planning.listSubscriptions().any { it.subscription.id == removal.subscriptionId })
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：Codex Rule 已成功同步，但项目 manifest 来自当前程序不支持的更高 schema。
     * 预期：规划保留旧清单 Hash 并生成可授权的 UNMANAGED 重建项；无精确授权不得改文件，授权后通过
     * 现有 Bundle 备份事务重建当前 schema，Guidance 与 AGENTS 内容保持有效，重新规划回到 IN_SYNC。
     */
    @Test
    fun `rebuilds unsupported codex manifest only after exact approval`() {
        val fixture = createFixture("rule-rebuild-unsupported-manifest")
        try {
            val artifact = fixture.central.saveManagedRule(
                ManagedRuleDraft(
                    title = "Manifest Upgrade Guidance",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "## Upgrade body\n",
                    supportedTools = setOf(ToolType.CODEX),
                    routingSummary = "验证 manifest 安全重建。",
                ),
            ).artifact
            fixture.planning.subscribe(fixture.targetId, artifact.id, ToolType.CODEX)
            fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))

            val manifestPath = RuleProjectManifestCodec().path(fixture.target)
            val unsupported = """{"schemaVersion":2,"containers":[{"futureField":true}]}"""
            Files.writeString(manifestPath, unsupported)

            val rebuildPlan = fixture.planning.buildPlan(fixture.targetId)
            val operation = rebuildPlan.operations.single()
            assertEquals(SyncState.UNMANAGED, operation.state)
            assertTrue(operation.executionSupported)
            assertTrue(operation.warnings.any { it.contains("备份旧文件") && it.contains("重建为 v1") })
            assertFailsWith<IllegalArgumentException> { fixture.execution().execute(rebuildPlan) }
            assertEquals(unsupported, Files.readString(manifestPath))

            fixture.execution().execute(
                rebuildPlan,
                RuleSyncExecutionApproval(setOf(operation.subscriptionId)),
            )

            val rebuilt = RuleProjectManifestCodec().read(fixture.target)
            assertEquals(artifact.id, rebuilt.containers.single().rules.single().artifactId)
            assertEquals(SyncState.IN_SYNC, fixture.planning.buildPlan(fixture.targetId).operations.single().state)
        } finally {
            fixture.close()
        }
    }


    /**
     * 场景：目标 Cursor Rule 不存在，用户确认 CREATE 计划。
     * 预期：写入、解析校验和基线事务全部成功，重新规划为 IN_SYNC，作业按 RULE 类型记录成功。
     */
    @Test
    fun `executes rule create and commits target format baseline`() {
        val fixture = createFixture("rule-execute-success")
        try {
            val artifactId = fixture.importCursorRule("kotlin", "# Kotlin rule")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            val plan = fixture.planning.buildPlan(fixture.targetId)

            val result = fixture.execution().execute(plan)
            val target = plan.operations.single().targetPath
            val after = fixture.planning.buildPlan(fixture.targetId).operations.single()
            val context = fixture.subscriptions.loadPlanningContexts(fixture.targetId).single()

            assertEquals(1, result.writes.size)
            assertTrue(Files.isRegularFile(target))
            assertEquals(SyncState.IN_SYNC, after.state)
            assertEquals(after.desiredTargetHash, after.targetHash)
            assertEquals(after.desiredTargetHash, assertNotNull(context.baseline).targetHash)
            val job = fixture.executionRepository.listRecentJobs().first()
            assertEquals(ArtifactType.RULE, job.artifactType)
            assertEquals(SyncJobStatus.SUCCEEDED, job.status)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：目标已有不同 Rule 且没有同步基线。
     * 预期：普通执行在写入前失败并保留用户文件；只有精确授权该 UNMANAGED 订阅后才允许接管。
     */
    @Test
    fun `requires exact unmanaged approval before replacing existing rule`() {
        val fixture = createFixture("rule-execute-unmanaged")
        try {
            val artifactId = fixture.importCursorRule("security", "# Central security")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            val target = fixture.target.resolve(".cursor/rules/security.mdc")
            write(target, "# User managed rule\n")
            val plan = fixture.planning.buildPlan(fixture.targetId)
            val operation = plan.operations.single()
            assertEquals(SyncState.UNMANAGED, operation.state)

            assertFailsWith<IllegalArgumentException> { fixture.execution().execute(plan) }
            assertEquals("# User managed rule\n", Files.readString(target))

            fixture.execution().execute(
                plan,
                RuleSyncExecutionApproval(setOf(operation.subscriptionId)),
            )
            assertTrue(Files.readString(target).contains("# Central security"))
            assertEquals(SyncState.IN_SYNC, fixture.planning.buildPlan(fixture.targetId).operations.single().state)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：用户接管一个已有 Cursor Rule 后，从操作日志撤销该成功作业。
     * 预期：独立文件 before 位于统一批次目录；仅在当前文件仍等于安装 Hash 时恢复原文，删除本次
     * 新建基线并标记 REVERTED，后续规划重新回到未受管状态。
     */
    @Test
    fun `reverts successful independent rule from operation log backup`() {
        val fixture = createFixture("rule-history-rollback")
        try {
            val artifactId = fixture.importCursorRule("security", "# Central security")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            val target = fixture.target.resolve(".cursor/rules/security.mdc")
            val original = "# User managed rule\n"
            write(target, original)
            val plan = fixture.planning.buildPlan(fixture.targetId)
            val operation = plan.operations.single()
            fixture.execution().execute(
                plan,
                RuleSyncExecutionApproval(setOf(operation.subscriptionId)),
                batchId = "mixed-confirmation",
            )
            val job = fixture.executionRepository.listRecentJobs().first()
            assertEquals("mixed-confirmation", job.batchId)
            val record = fixture.executionRepository.loadJob(job.id).second.single()
            assertTrue(assertNotNull(record.backupPath).startsWith(fixture.temp.resolve("backups/operations").resolve(job.batchId)))

            OperationHistoryRollbackService(
                executionRepository = fixture.executionRepository,
                projectRepository = SqliteProjectRepository(fixture.database),
                backupRoot = fixture.temp.resolve("backups"),
            ).rollbackBatch(job.batchId)

            assertEquals(original, Files.readString(target))
            assertEquals(SyncJobStatus.REVERTED, fixture.executionRepository.loadJob(job.id).first.status)
            assertEquals(SyncState.UNMANAGED, fixture.planning.buildPlan(fixture.targetId).operations.single().state)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：同一项目两条 CREATE，第一条已安装，第二条安装后注入失败。
     * 预期：第二条由 writer 内部恢复，第一条由项目执行器倒序删除；基线不提交，作业为 ROLLED_BACK。
     */
    @Test
    fun `rolls back earlier rule when later write fails`() {
        val fixture = createFixture("rule-execute-rollback")
        try {
            val first = fixture.importCursorRule("first", "# First")
            val second = fixture.importCursorRule("second", "# Second")
            fixture.planning.subscribe(fixture.targetId, first, ToolType.CURSOR)
            fixture.planning.subscribe(fixture.targetId, second, ToolType.CURSOR)
            val plan = fixture.planning.buildPlan(fixture.targetId)
            val failingWriter = RuleSafeFileWriter(
                backupRoot = fixture.temp.resolve("backups"),
                faultInjector = RuleWriteFaultInjector { target ->
                    if (target.fileName.toString() == "second.mdc") throw IllegalStateException("injected-second-rule")
                },
            )

            assertFailsWith<IllegalStateException> { fixture.execution(failingWriter).execute(plan) }

            assertFalse(Files.exists(fixture.target.resolve(".cursor/rules/first.mdc")))
            assertFalse(Files.exists(fixture.target.resolve(".cursor/rules/second.mdc")))
            assertTrue(fixture.subscriptions.loadPlanningContexts(fixture.targetId).all { it.baseline == null })
            assertEquals(SyncJobStatus.ROLLED_BACK, fixture.executionRepository.listRecentJobs().first().status)
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：文件和基线已经提交，但进程在把 RULE 作业标为成功前退出。
     * 预期：启动恢复验证 ACTIVE Revision、中央/目标双 Hash 与真实文件后补齐 SUCCEEDED，不回退有效文件。
     */
    @Test
    fun `finalizes interrupted rule job when file and baseline are committed`() {
        val fixture = createFixture("rule-execute-recovery")
        try {
            val artifactId = fixture.importCursorRule("recover", "# Recover")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            val plan = fixture.planning.buildPlan(fixture.targetId)
            val operation = plan.operations.single()
            val context = fixture.subscriptions.loadPlanningContexts(fixture.targetId).single()
            val job = fixture.executionRepository.createRuleJob(plan)
            val record = fixture.executionRepository.loadJob(job.id).second.single()
            val canonicalFile = context.centralStoragePath.resolve("rule.json")
            val document = com.ttxp.aisync.infrastructure.RuleCanonicalCodec()
                .decode(Files.readAllBytes(canonicalFile), canonicalFile)
            val rendered = com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer().render(document, operation.targetTool)
            RuleSafeFileWriter(backupRoot = fixture.temp.resolve("backups")).install(
                RuleFileWriteRequest(context.projectRoot, operation.targetTool, operation.targetPath, rendered.bytes, null, rendered.contentHash),
            )
            fixture.executionRepository.updateOperation(
                record.id,
                SyncExecutionStage.VERIFIED,
                actualTargetHash = rendered.contentHash,
                expectedContainerHash = rendered.contentHash,
                actualContainerHash = rendered.contentHash,
            )
            fixture.subscriptions.saveBaseline(operation.toTestBaseline(rendered.contentHash))
            fixture.executionRepository.updateJob(job.id, SyncJobStatus.APPLYING)

            val recovered = fixture.execution().recoverInterruptedJobs().single()

            assertEquals(SyncJobStatus.SUCCEEDED, recovered.job.status)
            assertTrue(Files.isRegularFile(operation.targetPath))
            assertEquals(rendered.contentHash, com.ttxp.aisync.infrastructure.FileHasher().hashFile(operation.targetPath))
        } finally {
            fixture.close()
        }
    }

    /**
     * 场景：CREATE 新文件已安装，但进程在基线事务前退出。
     * 预期：启动恢复只在目标仍等于日志安装 Hash 时删除新文件，并把 RULE 作业标记 ROLLED_BACK。
     */
    @Test
    fun `rolls back interrupted create when baseline was not committed`() {
        val fixture = createFixture("rule-execute-recovery-rollback")
        try {
            val artifactId = fixture.importCursorRule("interrupted", "# Interrupted")
            fixture.planning.subscribe(fixture.targetId, artifactId, ToolType.CURSOR)
            val plan = fixture.planning.buildPlan(fixture.targetId)
            val operation = plan.operations.single()
            val context = fixture.subscriptions.loadPlanningContexts(fixture.targetId).single()
            val job = fixture.executionRepository.createRuleJob(plan)
            val record = fixture.executionRepository.loadJob(job.id).second.single()
            val canonicalFile = context.centralStoragePath.resolve("rule.json")
            val document = com.ttxp.aisync.infrastructure.RuleCanonicalCodec()
                .decode(Files.readAllBytes(canonicalFile), canonicalFile)
            val rendered = com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer().render(document, operation.targetTool)
            RuleSafeFileWriter(backupRoot = fixture.temp.resolve("backups")).install(
                RuleFileWriteRequest(context.projectRoot, operation.targetTool, operation.targetPath, rendered.bytes, null, rendered.contentHash),
            )
            fixture.executionRepository.updateOperation(
                record.id,
                SyncExecutionStage.NEW_TARGET_INSTALLED,
                expectedContainerHash = rendered.contentHash,
                actualContainerHash = rendered.contentHash,
            )
            fixture.executionRepository.updateJob(job.id, SyncJobStatus.APPLYING)

            val recovered = fixture.execution().recoverInterruptedJobs().single()

            assertEquals(SyncJobStatus.ROLLED_BACK, recovered.job.status)
            assertFalse(Files.exists(operation.targetPath))
            assertEquals(null, fixture.subscriptions.loadPlanningContexts(fixture.targetId).single().baseline)
        } finally {
            fixture.close()
        }
    }

    /** 测试中模拟成功提交基线；字段与生产执行服务保持相同双 Hash 语义。 */
    private fun RuleSyncPlanOperation.toTestBaseline(targetHash: String): SyncBaseline = SyncBaseline(
        subscriptionId = subscriptionId,
        artifactVersionId = activeVersionId,
        centralHash = centralHash,
        targetHash = targetHash,
        syncedAt = Instant.now(),
    )

    /** 为四个“基线提交前”窗口复用同一断言，确保每个测试仍创建完全隔离的项目和数据库。 */
    private fun assertManagedUpdateCrashRollsBack(window: ManagedCrashWindow) {
        val fixture = createFixture("managed-window-${window.name.lowercase()}")
        try {
            val update = prepareManagedUpdate(fixture)
            val writer = ManagedRuleContainerWriter(
                backupRoot = fixture.temp.resolve("backups"),
                faultInjector = crashInjector(window),
            )

            assertFailsWith<SimulatedManagedProcessCrash> {
                fixture.execution(managedWriter = writer).execute(update.plan)
            }
            val recovered = fixture.execution().recoverInterruptedJobs().single()

            assertEquals(SyncJobStatus.ROLLED_BACK, recovered.job.status)
            assertEquals(update.oldTargetHash, com.ttxp.aisync.infrastructure.FileHasher().hashFile(update.target))
            assertEquals(update.oldManifestHash, com.ttxp.aisync.infrastructure.FileHasher().hashFile(update.manifest))
            assertEquals(update.oldBaselineHash, assertNotNull(fixture.subscriptions.loadPlanningContexts(fixture.targetId).single().baseline).targetHash)
        } finally {
            fixture.close()
        }
    }

    /**
     * 为仍需覆盖的旧受管区块测试显式建立 `AGENTS.md` 订阅。
     * 新产品入口已经改为 Guidance，测试不能再通过普通 subscribe 偶然获得旧协议。
     */
    private fun subscribeLegacyManaged(fixture: Fixture, artifactId: String) = fixture.subscriptions.upsertSubscription(
        UpsertSubscriptionCommand(fixture.targetId, artifactId, ToolType.CODEX, "AGENTS.md"),
    )

    /**
     * 创建一条已经成功部署的 Codex Rule，再生成正文更新计划。
     * 返回旧三方 Hash 供异常恢复断言；所有写入仅发生在测试临时项目。
     */
    private fun prepareManagedUpdate(fixture: Fixture): ManagedUpdateFixture {
        val created = fixture.central.saveManagedRule(
            ManagedRuleDraft(
                title = "Managed crash window",
                kind = ManagedRuleKind.STANDARD_TEXT,
                content = "## Managed version one\n",
                supportedTools = setOf(ToolType.CODEX),
            ),
        ).artifact
        subscribeLegacyManaged(fixture, created.id)
        val target = fixture.target.resolve("AGENTS.md")
        write(target, "# Project local index\n\nKeep local content.\n")
        fixture.execution().execute(fixture.planning.buildPlan(fixture.targetId))
        val manifest = RuleProjectManifestCodec().path(fixture.target)
        val hasher = com.ttxp.aisync.infrastructure.FileHasher()
        val oldTargetHash = hasher.hashFile(target)
        val oldManifestHash = hasher.hashFile(manifest)
        val oldBaselineHash = assertNotNull(fixture.subscriptions.loadPlanningContexts(fixture.targetId).single().baseline).targetHash
        val draft = fixture.central.loadManagedRuleDraft(created.id)
        fixture.central.saveManagedRule(draft.copy(content = "## Managed version two\n"))
        val plan = fixture.planning.buildPlan(fixture.targetId)
        assertEquals(SyncState.OUTDATED, plan.operations.single().state)
        assertEquals(RuleContentChangeType.UPDATE, plan.operations.single().contentDiff?.changeType)
        assertTrue(plan.operations.single().contentDiff?.lines.orEmpty().any { it.text.contains("version two") })
        return ManagedUpdateFixture(plan, target, manifest, oldTargetHash, oldManifestHash, oldBaselineHash)
    }

    /** 为指定危险窗口构造只抛出一次 JVM Error 的崩溃注入器；Error 会绕过生产补偿 catch。 */
    private fun crashInjector(window: ManagedCrashWindow): ManagedRuleWriteFaultInjector =
        object : ManagedRuleWriteFaultInjector {
            override fun afterBackupsVerified(backupDirectory: Path) {
                if (window == ManagedCrashWindow.BACKUPS_VERIFIED) throw SimulatedManagedProcessCrash(window.name)
            }

            override fun afterTargetMoved(target: Path) {
                if (window == ManagedCrashWindow.TARGET_MOVED) throw SimulatedManagedProcessCrash(window.name)
            }

            override fun afterTargetInstalled(target: Path) {
                if (window == ManagedCrashWindow.TARGET_INSTALLED) throw SimulatedManagedProcessCrash(window.name)
            }

            override fun afterManifestInstalled(manifest: Path) {
                if (window == ManagedCrashWindow.MANIFEST_INSTALLED) throw SimulatedManagedProcessCrash(window.name)
            }
        }

    /** 基线提交前需要覆盖的四个文件系统危险窗口。 */
    private enum class ManagedCrashWindow {
        BACKUPS_VERIFIED,
        TARGET_MOVED,
        TARGET_INSTALLED,
        MANIFEST_INSTALLED,
    }

    /** 模拟进程直接终止；继承 Error 是为了刻意绕过只处理可恢复 Exception 的生产补偿分支。 */
    private class SimulatedManagedProcessCrash(window: String) : Error("simulated-managed-crash:$window")

    /** 一次已部署 Rule 的更新计划及执行前目标、manifest、区块基线 Hash。 */
    private data class ManagedUpdateFixture(
        val plan: com.ttxp.aisync.domain.RuleSyncPlan,
        val target: Path,
        val manifest: Path,
        val oldTargetHash: String,
        val oldManifestHash: String,
        val oldBaselineHash: String,
    )

    /** 创建来源/目标两个手动登记项目和共享 SQLite 仓储。 */
    private fun createFixture(prefix: String): Fixture {
        val temp = Files.createTempDirectory("ai-sync-$prefix-test")
        val source = createProject(temp.resolve("workspace/source"))
        val target = createProject(temp.resolve("workspace/target"))
        val database = SqliteDatabase(temp.resolve("data/sync.db"))
        val projects = SqliteProjectRepository(database)
        val workspaceService = ProjectWorkspaceService(projects)
        val sourceProject = workspaceService.registerDirectoryAsProject(source)
        val targetProject = workspaceService.registerDirectoryAsProject(target)
        val centralRepository = SqliteCentralArtifactRepository(database)
        val subscriptions = SqliteSyncSubscriptionRepository(database)
        val executionRepository = SqliteSyncExecutionRepository(database)
        val central = CentralArtifactService(centralRepository, CentralRegistryStorage(temp.resolve("registry")))
        val planning = RuleSyncPlanningService(projects, centralRepository, subscriptions)
        return Fixture(
            temp,
            database,
            source,
            target,
            sourceProject.id,
            targetProject.id,
            workspaceService,
            central,
            centralRepository,
            planning,
            subscriptions,
            executionRepository,
        )
    }

    /** 创建包含 Maven 标记的最小项目。 */
    private fun createProject(root: Path): Path {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        return root
    }

    /** 创建父目录并写入测试文本。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }

    /** 隔离应用服务夹具；所有文件均位于 [temp]。 */
    private data class Fixture(
        val temp: Path,
        val database: SqliteDatabase,
        val source: Path,
        val target: Path,
        val sourceId: String,
        val targetId: String,
        val workspaceService: ProjectWorkspaceService,
        val central: CentralArtifactService,
        val centralRepository: SqliteCentralArtifactRepository,
        val planning: RuleSyncPlanningService,
        val subscriptions: SqliteSyncSubscriptionRepository,
        val executionRepository: SqliteSyncExecutionRepository,
    ) {
        /** 创建仅用于升级测试的 legacy canonical v2 Codex Rule，不经过新版 v3 草稿转换。 */
        fun createLegacyCodexArtifact(name: String, content: String): com.ttxp.aisync.domain.CentralArtifact {
            val directory = Files.createDirectories(temp.resolve("legacy-registry/$name"))
            val document = RuleConfigurationParser().parseText(ToolType.CODEX, Path.of("AGENTS.md"), content).document
            val encoded = RuleCanonicalCodec().encode(document)
            Files.write(directory.resolve("rule.json"), encoded.bytes)
            return centralRepository.importAndActivate(
                CentralArtifactImportCommand(
                    namespace = ArtifactNamespace.LOCAL,
                    type = ArtifactType.RULE,
                    name = name,
                    normalizedName = name,
                    storageKey = name,
                    contentHash = encoded.contentHash,
                    sourceProjectId = sourceId,
                    sourcePath = source.resolve("AGENTS.md"),
                    storagePath = directory,
                ),
            ).artifact
        }

        /** 写入并扫描一个 Cursor Rule，再导入中央库，返回中央制品 ID。 */
        fun importCursorRule(name: String, body: String): String {
            val rule = source.resolve(".cursor/rules/$name.mdc")
            writeFixture(rule, body)
            workspaceService.refreshProject(sourceId)
            workspaceService.refreshProject(targetId)
            val occurrence = central.listRuleOccurrences().single { it.name == name }
            return central.importLocalRule(occurrence).artifact.id
        }

        /** 使用共享仓储和可替换 writer 创建执行服务。 */
        fun execution(
            writer: RuleSafeFileWriter = RuleSafeFileWriter(backupRoot = temp.resolve("backups")),
            managedWriter: ManagedRuleContainerWriter = ManagedRuleContainerWriter(backupRoot = temp.resolve("backups")),
            executionFaultInjector: RuleSyncExecutionFaultInjector = RuleSyncExecutionFaultInjector.NONE,
        ): RuleSyncExecutionService = RuleSyncExecutionService(
            planning,
            subscriptions,
            executionRepository,
            writer,
            managedWriter = managedWriter,
            executionFaultInjector = executionFaultInjector,
        )

        /** 清理测试创建的隔离临时目录。 */
        fun close() {
            temp.toFile().deleteRecursively()
        }

        companion object {
            /** data class 内部不能调用外层实例方法，使用静态辅助创建父目录和文件。 */
            private fun writeFixture(path: Path, content: String) {
                Files.createDirectories(path.parent)
                Files.writeString(path, content)
            }
        }
    }
}
