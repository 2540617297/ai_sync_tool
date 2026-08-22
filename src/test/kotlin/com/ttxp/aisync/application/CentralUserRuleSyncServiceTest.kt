package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ManagedCursorSettings
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserRuleProtocol
import com.ttxp.aisync.domain.UserRuleActivationState
import com.ttxp.aisync.domain.UserRuleSyncAuditStatus
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleWriter
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteUserRuleSyncAuditRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证中央 Rule 到三种用户级宿主协议的规划、写入、再次比较和独立审计。
 *
 * 所有用户目录、中央仓储和备份目录均位于临时根，不访问开发机真实 Cursor、Claude 或 Codex 配置。
 */
class CentralUserRuleSyncServiceTest {
    /**
     * 场景：同一中央标准 Rule 分别下发到 Codex、Cursor、Claude 的空用户目录。
     *
     * 预期：Codex 生成 Guidance、AGENTS 引用和用户清单；Cursor 按设置名称生成本地插件及 MDC；Claude
     * 生成模块化用户规则文件。三端再次规划均为 IN_SYNC，审计记录携带各自显式协议且不含正文。
     */
    @Test
    fun `syncs central rule to three user protocols`() {
        val temp = Files.createTempDirectory("ai-sync-central-user-rule")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            // 真实 Codex 安装常预先创建 0 字节 AGENTS.md。首次同步只会安全追加引用，不能因此显示
            // 红色“未受管/接管”状态；该夹具直接覆盖用户反馈对应的回归场景。
            val emptyAgents = Files.createDirectories(userHome.resolve(".codex")).resolve("AGENTS.md")
            Files.writeString(emptyAgents, "")
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val created = central.saveManagedRule(
                ManagedRuleDraft(
                    title = "review-standard",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "# Review\n\n输出 USER_RULE_SYNC_OK。\n",
                    supportedTools = ToolType.entries.toSet(),
                    targetFileStem = "review-standard",
                    cursorSettings = ManagedCursorSettings(
                        fileName = "review-standard.mdc",
                        description = null,
                        globs = emptyList(),
                        alwaysApply = true,
                    ),
                    routingTitle = "Review standard",
                    routingSummary = "Apply the shared review rule.",
                ),
            )
            val audits = SqliteUserRuleSyncAuditRepository(database)
            val cursorPluginName = "team-user-rules"
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                cursorUserRulePluginName = cursorPluginName,
                applicationDataRoot = temp.resolve("data"),
                backupsRoot = temp.resolve("backups"),
                referencedRuleWriter = ReferencedRuleBundleWriter(
                    cursorPluginName = cursorPluginName,
                    backupRoot = temp.resolve("backups"),
                ),
                userRuleSyncAuditRepository = audits,
            )

            val initialStates = service.inspectRuleUserSyncStates().statesByArtifact.getValue(created.artifact.id)
            assertTrue(initialStates.values.all { state -> state == CentralUserRuleSyncState.PENDING_CREATE })

            ToolType.entries.forEach { tool ->
                val plan = service.plan(created.artifact.id, ArtifactType.RULE, tool)
                assertEquals(SyncState.MISSING, plan.state)
                if (tool == ToolType.CODEX) {
                    assertEquals(UserRuleActivationState.NOT_INSTALLED, plan.ruleActivationState)
                    assertFalse(plan.explanation.contains("接管"))
                }
                assertTrue(plan.executionSupported)
                val diffFiles = service.buildRuleDiffPreview(plan)
                assertEquals(plan.ruleFiles.map { it.role }, diffFiles.map { it.role })
                assertTrue(diffFiles.any { file -> file.diff.changeType != RuleContentChangeType.NO_CHANGE })
                if (tool == ToolType.CODEX) {
                    assertEquals(
                        setOf("GUIDANCE", "AGENTS", "USER_MANIFEST"),
                        diffFiles.map { it.role }.toSet(),
                    )
                }
                val result = service.execute(plan, allowUnmanagedOverwrite = false, batchId = "rule-batch")
                assertTrue(result.changed)
                assertEquals(SyncState.IN_SYNC, service.plan(created.artifact.id, ArtifactType.RULE, tool).state)
            }

            val synchronizedStates = service.inspectRuleUserSyncStates().statesByArtifact.getValue(created.artifact.id)
            assertTrue(synchronizedStates.values.all { state -> state == CentralUserRuleSyncState.SYNCED })

            val codexGuidance = userHome.resolve(".codex/guidance/review-standard.md")
            assertTrue(Files.readString(codexGuidance).contains("USER_RULE_SYNC_OK"))
            assertTrue(Files.readString(userHome.resolve(".codex/AGENTS.md")).contains("guidance/review-standard.md"))
            assertTrue(Files.isRegularFile(temp.resolve("data/state/user-rules/codex/manifest.json")))
            assertFalse(Files.exists(userHome.resolve(".codex/.ai-sync-tool")))

            val cursorRoot = userHome.resolve(".cursor/plugins/local/$cursorPluginName")
            val cursorPluginManifest = Files.readString(cursorRoot.resolve(".cursor-plugin/plugin.json"))
            assertTrue(cursorPluginManifest.contains("\"name\" : \"$cursorPluginName\""))
            assertTrue(cursorPluginManifest.contains("./rules"))
            assertTrue(Files.readString(cursorRoot.resolve("rules/review-standard.mdc")).contains("USER_RULE_SYNC_OK"))
            assertTrue(
                Files.isRegularFile(
                    temp.resolve("data/state/user-rules/cursor/$cursorPluginName/ownership.json"),
                ),
            )
            assertFalse(Files.exists(cursorRoot.resolve(".ai-sync-tool")))

            assertTrue(Files.readString(userHome.resolve(".claude/rules/review-standard.md")).contains("USER_RULE_SYNC_OK"))
            val records = audits.listByBatchId("rule-batch")
            assertEquals(3, records.size)
            assertTrue(records.all { it.status == UserRuleSyncAuditStatus.SUCCEEDED })
            assertEquals(
                setOf(
                    UserRuleProtocol.CODEX_USER_REFERENCED_GUIDANCE,
                    UserRuleProtocol.CURSOR_LOCAL_PLUGIN_MDC,
                    UserRuleProtocol.CLAUDE_USER_RULE_FILE,
                ),
                records.map { it.protocol }.toSet(),
            )
            assertFalse(records.any { it.errorMessage.orEmpty().contains("USER_RULE_SYNC_OK") })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor 插件 manifest 已安装后，第二个 MDC 原子移动发生故障。
     *
     * 预期：Bundle 按逆序删除已安装 manifest，MDC 与所有权清单均保持缺失，审计进入 FAILED；不能
     * 留下一个“插件存在但 Rule 不存在”的半提交目录。
     */
    @Test
    fun `rolls back cursor plugin bundle when a later atomic move fails`() {
        val temp = Files.createTempDirectory("ai-sync-user-rule-cursor-rollback")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val created = central.saveManagedRule(
                ManagedRuleDraft(
                    title = "rollback-rule",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "# rollback\n",
                    supportedTools = ToolType.entries.toSet(),
                    targetFileStem = "rollback-rule",
                    cursorSettings = ManagedCursorSettings(
                        fileName = "rollback-rule.mdc",
                        description = null,
                        globs = emptyList(),
                        alwaysApply = true,
                    ),
                ),
            )
            var moveCount = 0
            val failingMover = AtomicPathMover { source, target ->
                moveCount += 1
                if (moveCount == 2) error("cursor bundle move failure")
                NioAtomicPathMover.move(source, target)
            }
            val audits = SqliteUserRuleSyncAuditRepository(database)
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                applicationDataRoot = temp.resolve("data"),
                backupsRoot = temp.resolve("backups"),
                referencedRuleWriter = ReferencedRuleBundleWriter(
                    mover = failingMover,
                    backupRoot = temp.resolve("backups"),
                ),
                userRuleSyncAuditRepository = audits,
            )
            val plan = service.plan(created.artifact.id, ArtifactType.RULE, ToolType.CURSOR)

            assertFailsWith<IllegalStateException> {
                service.execute(plan, allowUnmanagedOverwrite = false, batchId = "cursor-failed-batch")
            }

            val pluginRoot = userHome.resolve(".cursor/plugins/local/ai-sync-tool-user-rules")
            assertFalse(Files.exists(pluginRoot.resolve(".cursor-plugin/plugin.json")))
            assertFalse(Files.exists(pluginRoot.resolve("rules/rollback-rule.mdc")))
            assertFalse(Files.exists(temp.resolve("data/state/user-rules/cursor/ai-sync-tool-user-rules/ownership.json")))
            assertFalse(Files.exists(pluginRoot.resolve(".ai-sync-tool")))
            val audit = audits.listByBatchId("cursor-failed-batch").single()
            assertEquals(UserRuleSyncAuditStatus.FAILED, audit.status)
            assertTrue(audit.errorMessage.orEmpty().contains("cursor bundle move failure"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Codex Guidance 正文仍与中央一致，但用户清空了 AGENTS 引用。
     *
     * 预期：计划显示黄色“待更新”并只补全辅助入口，不显示红色“未受管/接管”；普通确认即可执行，
     * 不需要把用户级未受管覆盖授权借给入口修复。
     */
    @Test
    fun `repairs codex agents reference without reporting unmanaged takeover`() {
        val temp = Files.createTempDirectory("ai-sync-user-rule-codex-reference-repair")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val created = central.saveManagedRule(
                ManagedRuleDraft(
                    title = "reference-repair",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = "# reference repair\n",
                    supportedTools = ToolType.entries.toSet(),
                    targetFileStem = "reference-repair",
                    cursorSettings = ManagedCursorSettings(
                        fileName = "reference-repair.mdc",
                        description = null,
                        globs = emptyList(),
                        alwaysApply = true,
                    ),
                ),
            )
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                applicationDataRoot = temp.resolve("data"),
                backupsRoot = temp.resolve("backups"),
                referencedRuleWriter = ReferencedRuleBundleWriter(backupRoot = temp.resolve("backups")),
            )
            service.execute(
                service.plan(created.artifact.id, ArtifactType.RULE, ToolType.CODEX),
                allowUnmanagedOverwrite = false,
            )
            val agentsPath = userHome.resolve(".codex/AGENTS.md")
            Files.writeString(agentsPath, "")

            val repairPlan = service.plan(created.artifact.id, ArtifactType.RULE, ToolType.CODEX)
            assertEquals(SyncState.OUTDATED, repairPlan.state)
            assertEquals(com.ttxp.aisync.domain.SyncOperationType.UPDATE, repairPlan.operationType)
            assertEquals(UserRuleActivationState.ACTIVATION_REPAIR_REQUIRED, repairPlan.ruleActivationState)
            assertFalse(repairPlan.explanation.contains("接管"))
            assertEquals(
                CentralUserRuleSyncState.PENDING_UPDATE,
                service.inspectRuleUserSyncStates().statesByArtifact.getValue(created.artifact.id).getValue(ToolType.CODEX),
            )

            service.execute(repairPlan, allowUnmanagedOverwrite = false)
            assertTrue(Files.readString(agentsPath).contains("guidance/reference-repair.md"))
            assertEquals(
                SyncState.IN_SYNC,
                service.plan(created.artifact.id, ArtifactType.RULE, ToolType.CODEX).state,
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
