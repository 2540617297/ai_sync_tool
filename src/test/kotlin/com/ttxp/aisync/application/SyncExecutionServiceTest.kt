package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncExecutionApproval
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

/**
 * 验证真实同步执行器的写入安全边界和补偿回滚。
 *
 * 所有数据库、中央库、备份和微服务目录都位于单个临时根内，测试不会访问用户 HOME，且能让
 * staging、目标与 rollback 位于同一文件系统，从而覆盖 Windows 原子重命名的真实行为。
 */
class SyncExecutionServiceTest {
    /**
     * 场景：用户在同一个确认窗口执行两个项目计划，每个项目仍建立独立安全作业。
     * 预期：两个作业 ID 不同但共享同一个操作批次 ID，供操作日志合并为一条用户操作记录。
     */
    @Test
    fun `shares one operation batch across jobs from one confirmation`() = withFixture { fixture ->
        val secondProjectId = fixture.registerAdditionalTarget("target-service-b")
        val result = fixture.execution.executeBatch(
            listOf(
                fixture.planning.buildPlan(fixture.targetProjectId),
                fixture.planning.buildPlan(secondProjectId),
            ),
        )

        assertEquals(2, result.results.size)
        assertEquals(2, result.results.map { it.job.id }.distinct().size)
        assertEquals(1, result.results.map { it.job.batchId }.distinct().size)
    }

    /**
     * 场景：同一项目通过 Codex、Cursor 订阅同一个 Skill，但本次范围只包含 Codex 订阅。
     * 预期：执行前二次规划沿用相同订阅 ID 集合，Codex 成功写入；未选中的 Cursor 目标保持不存在，
     * 证明项目中的其它订阅既不会造成“列表已变化”误报，也不会被单次同步带入执行。
     */
    @Test
    fun `executes selected subscription scope without touching other project subscriptions`() {
        withFixture { fixture ->
            val artifactId = fixture.planning.listSubscriptions().single().subscription.artifactId
            fixture.planning.subscribe(fixture.targetProjectId, artifactId, ToolType.CURSOR)
            val scopedPlan = fixture.planning.buildPlans(setOf(fixture.subscriptionId)).single()

            val result = fixture.execution.execute(scopedPlan)

            assertTrue(result.success)
            assertTrue(Files.isDirectory(fixture.targetSkillRoot))
            assertTrue(
                Files.notExists(fixture.targetSkillRoot.parent.parent.parent.resolve(".cursor/skills/shared-review")),
                "未进入本次范围的 Cursor 订阅不得创建目标目录",
            )
        }
    }

    /**
     * 场景：目标不存在，用户执行 CREATE。
     * 输入：中央 v1、空目标项目、无删除项。
     * 预期：目标 Hash 等于中央、基线落库、作业成功，并记录“原目标不存在”而不伪造备份路径。
     */
    @Test
    fun `creates missing target and commits baseline only after verification`() {
        withFixture { fixture ->
            val plan = fixture.planning.buildPlan(fixture.targetProjectId)
            assertEquals(SyncOperationType.CREATE, plan.operations.single().operationType)

            val result = fixture.execution.execute(plan)

            assertTrue(result.success)
            assertEquals(SyncJobStatus.SUCCEEDED, result.job.status)
            assertEquals(plan.operations.single().centralHash, FileHasher().hash(fixture.targetSkillRoot))
            assertEquals(null, result.records.single().backupPath)
            val refreshed = fixture.planning.buildPlan(fixture.targetProjectId).operations.single()
            assertEquals(SyncOperationType.NO_CHANGE, refreshed.operationType)
        }
    }

    /**
     * 场景：用户预览 CREATE 后，外部进程在目标位置写入未知内容。
     * 预期：二次 Hash/状态校验把计划判定为过期，在备份、staging 和 move 之前失败，未知内容保持原样。
     */
    @Test
    fun `rejects stale target without overwriting newly created local content`() {
        withFixture { fixture ->
            val stalePlan = fixture.planning.buildPlan(fixture.targetProjectId)
            fixture.write(fixture.targetSkillRoot.resolve("SKILL.md"), skillContent("shared-review", "external"))

            val result = fixture.execution.execute(stalePlan)

            assertFalse(result.success)
            assertEquals(SyncJobStatus.FAILED, result.job.status)
            assertEquals(skillContent("shared-review", "external"), Files.readString(fixture.targetSkillRoot.resolve("SKILL.md")))
            assertTrue(result.job.errorMessage.orEmpty().contains("过期"))
        }
    }

    /**
     * 场景：订阅建立前目标位置已经存在不同 Skill，因此计划为 UNMANAGED。
     * 预期：普通执行保持阻断；用户精确确认该订阅“接管并覆盖”后，旧内容先备份，再安全安装中央版本并建立基线。
     */
    @Test
    fun `takes over existing unmanaged skill only with explicit subscription approval`() {
        withFixture { fixture ->
            val unmanagedFile = fixture.targetSkillRoot.resolve("SKILL.md")
            fixture.write(unmanagedFile, skillContent("shared-review", "existing-local-skill"))
            val unmanagedHash = FileHasher().hash(fixture.targetSkillRoot)
            val plan = fixture.planning.buildPlan(fixture.targetProjectId)
            assertEquals(SyncOperationType.CONFLICT, plan.operations.single().operationType)
            assertEquals(com.ttxp.aisync.domain.SyncState.UNMANAGED, plan.operations.single().state)

            val blocked = fixture.execution.execute(plan)

            assertEquals(SyncJobStatus.FAILED, blocked.job.status)
            assertEquals(unmanagedHash, FileHasher().hash(fixture.targetSkillRoot))
            assertTrue(blocked.job.errorMessage.orEmpty().contains("未授权冲突"))

            val approved = fixture.execution.execute(
                plan = plan,
                approval = SyncExecutionApproval(
                    unmanagedOverwriteSubscriptionIds = setOf(fixture.subscriptionId),
                ),
            )

            assertTrue(approved.success)
            assertEquals(fixture.activeHash, FileHasher().hash(fixture.targetSkillRoot))
            val backup = assertNotNull(approved.records.single().backupPath)
            assertEquals(unmanagedHash, FileHasher().hash(backup), "接管前必须完整保留原有 Skill")
            assertEquals(SyncOperationType.NO_CHANGE, fixture.planning.buildPlan(fixture.targetProjectId).operations.single().operationType)
        }
    }

    /**
     * 场景：设置目标为 `.codex/skills`，项目只有 `.agents/skills` 同名旧副本。
     * 预期：计划自动扩展为 Codex CREATE 和 Agents UNMANAGED 两条独立绑定；授权接管后两边都安装中央
     * 版本并分别提交基线、备份。随后从操作日志回滚同一批次时，新增 Codex 目录被删除，Agents
     * 目录恢复旧正文，两条基线都恢复为执行前不存在的状态。
     */
    @Test
    fun `syncs configured and existing codex skill directories and rolls both back`() {
        withFixture { fixture ->
            val existingAgentsFile = fixture.targetAgentsSkillRoot.resolve("SKILL.md")
            val previousAgentsContent = skillContent("shared-review", "existing-agents-copy")
            fixture.write(existingAgentsFile, previousAgentsContent)

            val plan = fixture.planning.buildPlans(setOf(fixture.subscriptionId)).single()
            assertEquals(
                setOf(fixture.targetSkillRoot, fixture.targetAgentsSkillRoot),
                plan.operations.map { operation -> operation.targetPath }.toSet(),
            )
            assertEquals(2, plan.operations.map { operation -> operation.subscriptionId }.distinct().size)
            assertEquals(1, fixture.planning.listSubscriptions().size, "UI 仍应只展示一个逻辑 Codex 订阅")
            val unmanagedAgents = plan.operations.single { operation ->
                operation.targetPath == fixture.targetAgentsSkillRoot
            }
            assertEquals(com.ttxp.aisync.domain.SyncState.UNMANAGED, unmanagedAgents.state)

            val result = fixture.execution.execute(
                plan,
                SyncExecutionApproval(
                    unmanagedOverwriteSubscriptionIds = setOf(unmanagedAgents.subscriptionId),
                ),
            )

            assertTrue(result.success)
            assertEquals(fixture.activeHash, FileHasher().hash(fixture.targetSkillRoot))
            assertEquals(fixture.activeHash, FileHasher().hash(fixture.targetAgentsSkillRoot))
            assertEquals(2, result.records.size)
            assertEquals(2, fixture.subscriptions.loadPlanningContexts(fixture.targetProjectId).count { it.baseline != null })
            assertEquals(1, result.records.count { record -> record.backupPath != null })

            fixture.historyRollback.rollbackBatch(result.job.batchId)

            assertTrue(Files.notExists(fixture.targetSkillRoot))
            assertEquals(previousAgentsContent, Files.readString(existingAgentsFile))
            assertTrue(fixture.subscriptions.loadPlanningContexts(fixture.targetProjectId).all { it.baseline == null })
        }
    }

    /**
     * 场景：新版同步中心把 Codex 双目录计划拆成单条物理订阅后逐项执行，第一条只包含 `.codex/skills`
     * 目标，而同一逻辑 Skill 的 `.agents/skills` 绑定仍留在数据库中。
     * 预期：执行器二次复核按物理订阅 ID 精确规划，不把另一条绑定扩进当前作业并误报“订阅列表已变化”。
     */
    @Test
    fun `executes one physical codex binding without expanding sibling binding during preflight`() {
        withFixture { fixture ->
            fixture.write(
                fixture.targetAgentsSkillRoot.resolve("SKILL.md"),
                skillContent("shared-review", "existing-agents-copy"),
            )
            val expandedPlan = fixture.planning.buildPlans(setOf(fixture.subscriptionId)).single()
            val configuredOperation = expandedPlan.operations.single { operation ->
                operation.targetPath == fixture.targetSkillRoot
            }
            val isolatedPlan = expandedPlan.copy(operations = listOf(configuredOperation))

            val result = fixture.execution.executeBatch(listOf(isolatedPlan))

            assertTrue(result.results.single().success)
            assertEquals(fixture.activeHash, FileHasher().hash(fixture.targetSkillRoot))
            assertTrue(
                fixture.subscriptions.loadPlanningContexts(fixture.targetProjectId)
                    .single { context -> context.subscription.id == configuredOperation.subscriptionId }
                    .baseline != null,
                "本次确认的物理订阅必须提交基线",
            )
            assertEquals(
                null,
                fixture.subscriptions.loadPlanningContexts(fixture.targetProjectId)
                    .single { context -> context.subscription.targetRelativePath == ".agents/skills/shared-review" }
                    .baseline,
                "同逻辑 Skill 的兄弟绑定未进入本次计划，不能被隐式同步或提交基线",
            )
        }
    }

    /**
     * 场景：已有可信基线后中央和项目同时变化，形成真正的双边冲突。
     * 预期：即便调用方错误地把订阅 ID 放入“接管”集合，也不能把 UNMANAGED 授权扩大为强制覆盖。
     */
    @Test
    fun `never applies unmanaged approval to a real two sided conflict`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            fixture.importSourceVersion("v2")
            val localFile = fixture.targetSkillRoot.resolve("SKILL.md")
            fixture.write(localFile, skillContent("shared-review", "local-change"))
            val localHash = FileHasher().hash(fixture.targetSkillRoot)
            val conflictPlan = fixture.planning.buildPlan(fixture.targetProjectId)
            assertEquals(com.ttxp.aisync.domain.SyncState.CONFLICT, conflictPlan.operations.single().state)

            val result = fixture.execution.execute(
                plan = conflictPlan,
                approval = SyncExecutionApproval(
                    unmanagedOverwriteSubscriptionIds = setOf(fixture.subscriptionId),
                ),
            )

            assertEquals(SyncJobStatus.FAILED, result.job.status)
            assertEquals(localHash, FileHasher().hash(fixture.targetSkillRoot))
            assertTrue(result.job.errorMessage.orEmpty().contains("UNMANAGED"))
        }
    }

    /**
     * 场景：Skill 已成功同步 v1，随后项目正文被人工修改且中央升级到 v2，形成真实双边冲突。
     * 预期：普通执行继续阻断；用户只对当前订阅明确选择强制使用中央版本后，执行器重新规划并备份
     * 项目修改，再以严格原子目录替换安装中央 v2。该授权不能复用于其它订阅或读取失败状态。
     */
    @Test
    fun `overwrites a real two sided skill conflict only with explicit conflict approval`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            val localContent = skillContent("shared-review", "local-change-after-v1")
            Files.writeString(fixture.targetSkillRoot.resolve("SKILL.md"), localContent)
            val localHash = FileHasher().hash(fixture.targetSkillRoot)
            fixture.importSourceVersion("central-v2")
            val conflictPlan = fixture.planning.buildPlan(fixture.targetProjectId)
            assertEquals(com.ttxp.aisync.domain.SyncState.CONFLICT, conflictPlan.operations.single().state)

            val blocked = fixture.execution.execute(conflictPlan)
            assertFalse(blocked.success)
            assertEquals(localHash, FileHasher().hash(fixture.targetSkillRoot))

            val approved = fixture.execution.execute(
                plan = conflictPlan,
                approval = SyncExecutionApproval(
                    conflictOverwriteSubscriptionIds = setOf(fixture.subscriptionId),
                ),
            )

            assertTrue(approved.success)
            assertEquals(fixture.activeHash, FileHasher().hash(fixture.targetSkillRoot))
            val backup = assertNotNull(approved.records.single().backupPath)
            assertEquals(localHash, FileHasher().hash(backup), "强制覆盖前必须完整备份项目 Skill 修改")
        }
    }

    /**
     * 场景：Skill 已成功同步 v1，随后只有项目正文被人工修改，中央仍保持 v1，状态为 LOCAL_MODIFIED。
     * 预期：普通执行继续阻断；用户逐项确认强制使用中央版本后，执行器在重新规划和备份通过后恢复
     * 中央 v1。备份必须保留本次项目修改，证明放宽授权没有绕过既有原子替换与回滚证据链。
     */
    @Test
    fun `overwrites local modified skill only with explicit conflict approval`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            val localContent = skillContent("shared-review", "local-only-change-after-v1")
            Files.writeString(fixture.targetSkillRoot.resolve("SKILL.md"), localContent)
            val localHash = FileHasher().hash(fixture.targetSkillRoot)
            val localModifiedPlan = fixture.planning.buildPlan(fixture.targetProjectId)
            assertEquals(com.ttxp.aisync.domain.SyncState.LOCAL_MODIFIED, localModifiedPlan.operations.single().state)

            val blocked = fixture.execution.execute(localModifiedPlan)
            assertFalse(blocked.success)
            assertEquals(localHash, FileHasher().hash(fixture.targetSkillRoot))

            val approved = fixture.execution.execute(
                plan = localModifiedPlan,
                approval = SyncExecutionApproval(
                    conflictOverwriteSubscriptionIds = setOf(fixture.subscriptionId),
                ),
            )

            assertTrue(approved.success)
            assertEquals(fixture.activeHash, FileHasher().hash(fixture.targetSkillRoot))
            val backup = assertNotNull(approved.records.single().backupPath)
            assertEquals(localHash, FileHasher().hash(backup), "强制恢复中央版本前必须完整备份项目侧修改")
        }
    }

    /**
     * 场景：UPDATE 已安装新目录，但最终校验前模拟内容损坏。
     * 预期：作业倒序回滚到 v1，持久化备份 Hash 等于旧目标，且旧基线不会被新版本覆盖。
     */
    @Test
    fun `restores old target when post install verification fails`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            val oldHash = FileHasher().hash(fixture.targetSkillRoot)
            fixture.importSourceVersion("v2")
            val updatePlan = fixture.planning.buildPlan(fixture.targetProjectId)

            val failingExecution = fixture.newExecution(
                faultInjector = SyncExecutionFaultInjector { _, target ->
                    Files.writeString(target.resolve("SKILL.md"), skillContent("shared-review", "damaged-after-install"))
                },
            )
            val result = failingExecution.execute(updatePlan)

            assertEquals(SyncJobStatus.ROLLED_BACK, result.job.status)
            assertEquals(oldHash, FileHasher().hash(fixture.targetSkillRoot))
            val backup = assertNotNull(result.records.single().backupPath)
            assertEquals(oldHash, FileHasher().hash(backup))
            assertEquals(SyncOperationType.UPDATE, fixture.planning.buildPlan(fixture.targetProjectId).operations.single().operationType)
        }
    }

    /**
     * 场景：UPDATE 的“旧目标 -> rollback”成功，但“staging -> 目标”原子移动失败，模拟 Windows 文件占用。
     * 预期：执行器使用第三次原子移动把 rollback 恢复为目标，作业以 ROLLED_BACK 结束。
     */
    @Test
    fun `rolls back when atomic staging install fails`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            val oldHash = FileHasher().hash(fixture.targetSkillRoot)
            fixture.importSourceVersion("v2")
            val updatePlan = fixture.planning.buildPlan(fixture.targetProjectId)
            var moveCount = 0
            val failSecondMove = AtomicPathMover { source, target ->
                moveCount += 1
                if (moveCount == 2) throw java.io.IOException("模拟目标目录被占用")
                NioAtomicPathMover.move(source, target)
            }

            val result = fixture.newExecution(mover = failSecondMove).execute(updatePlan)

            assertEquals(3, moveCount)
            assertEquals(SyncJobStatus.ROLLED_BACK, result.job.status)
            assertEquals(oldHash, FileHasher().hash(fixture.targetSkillRoot))
        }
    }

    /**
     * 场景：安装 move 失败后，恢复 rollback 的 move 也失败。
     * 预期：执行器不得声称已回滚，而应标记 RECOVERY_REQUIRED，并保留 rollback 路径供人工恢复。
     */
    @Test
    fun `preserves rollback evidence when automatic recovery also fails`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            fixture.importSourceVersion("v2")
            val updatePlan = fixture.planning.buildPlan(fixture.targetProjectId)
            var moveCount = 0
            val failInstallAndRestore = AtomicPathMover { source, target ->
                moveCount += 1
                if (moveCount >= 2) throw java.io.IOException("模拟持续文件系统故障")
                NioAtomicPathMover.move(source, target)
            }

            val result = fixture.newExecution(mover = failInstallAndRestore).execute(updatePlan)

            assertEquals(SyncJobStatus.RECOVERY_REQUIRED, result.job.status)
            val rollback = assertNotNull(result.records.single().rollbackPath)
            assertTrue(Files.exists(rollback), "人工恢复所需的旧目标目录必须保留")
            assertTrue(result.job.errorMessage.orEmpty().contains("自动回滚失败"))
        }
    }

    /**
     * 场景：可信基线中的目标包含中央没有的额外文件，中央升级后计划出现 DELETE。
     * 预期：未明确确认删除时，整个作业在写入前失败，额外文件和旧目标均保留。
     */
    @Test
    fun `blocks delete diff until user explicitly confirms`() {
        withFixture { fixture ->
            val createResult = fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(createResult.success)
            val extra = fixture.targetSkillRoot.resolve("notes.md")
            fixture.write(extra, "keep me")
            val targetHashWithExtra = FileHasher().hash(fixture.targetSkillRoot)
            fixture.subscriptions.saveBaseline(
                SyncBaseline(
                    subscriptionId = fixture.subscriptionId,
                    artifactVersionId = fixture.activeVersionId,
                    centralHash = fixture.activeHash,
                    targetHash = targetHashWithExtra,
                    syncedAt = Instant.now(),
                ),
            )
            fixture.importSourceVersion("v2")
            val plan = fixture.planning.buildPlan(fixture.targetProjectId)
            assertTrue(plan.operations.single().fileDiffs.any { it.relativePath == "notes.md" })

            val result = fixture.execution.execute(plan, confirmDeletes = false)

            assertEquals(SyncJobStatus.FAILED, result.job.status)
            assertTrue(Files.exists(extra))
            assertEquals("keep me", Files.readString(extra))
        }
    }

    /**
     * 场景：模拟进程在新目标安装完成后直接退出，未执行 catch 回滚，也未提交新基线。
     * 预期：下次进入同步中心调用启动恢复时，根据 V6 日志找到 rollback，恢复旧 Hash 并结束作业。
     */
    @Test
    fun `recovers interrupted installed directory on next startup`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            val oldHash = FileHasher().hash(fixture.targetSkillRoot)
            fixture.importSourceVersion("v2")
            fixture.simulateInterruptedAfterInstall(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(FileHasher().hash(fixture.targetSkillRoot) != oldHash, "夹具必须先把新版本安装到目标")

            val recovered = fixture.execution.recoverInterruptedJobs()

            assertEquals(1, recovered.size)
            assertEquals(SyncJobStatus.ROLLED_BACK, recovered.single().job.status)
            assertEquals(oldHash, FileHasher().hash(fixture.targetSkillRoot))
        }
    }

    /**
     * 场景：Skill 先成功部署 v1，再成功升级 v2，用户随后从操作日志点击回滚升级批次。
     * 预期：v2 作业的 before 目录位于统一批次根；回滚只在目标仍等于 v2 时执行，恢复 v1 文件和
     * v1 同步基线，并把原成功作业标记为 REVERTED。中央仍保持 v2 ACTIVE，因此重新规划显示 UPDATE。
     */
    @Test
    fun `reverts successful skill job from unified operation backup and restores previous baseline`() {
        withFixture { fixture ->
            val first = fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(first.success)
            val v1Hash = FileHasher().hash(fixture.targetSkillRoot)
            fixture.importSourceVersion("v2")
            val second = fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(second.success)
            assertTrue(FileHasher().hash(fixture.targetSkillRoot) != v1Hash)
            val backup = assertNotNull(second.records.single().backupPath)
            assertTrue(backup.startsWith(fixture.backupRoot.resolve("operations").resolve(second.job.batchId)))

            val reverted = fixture.historyRollback.rollbackBatch(second.job.batchId)

            assertEquals(listOf(second.job.id), reverted.revertedJobIds)
            assertEquals(v1Hash, FileHasher().hash(fixture.targetSkillRoot))
            assertEquals(SyncJobStatus.REVERTED, fixture.jobs.loadJob(second.job.id).first.status)
            assertEquals(SyncOperationType.UPDATE, fixture.planning.buildPlan(fixture.targetProjectId).operations.single().operationType)
        }
    }

    /**
     * 场景：成功同步后用户又人工修改目标，再尝试从日志回滚。
     * 预期：全项目预检在任何 move 前阻断，人工内容和原 SUCCEEDED 日志保持不变，不提供强制覆盖。
     */
    @Test
    fun `rejects historical rollback after target was manually modified`() {
        withFixture { fixture ->
            val result = fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(result.success)
            val manual = skillContent("shared-review", "manual-after-sync")
            Files.writeString(fixture.targetSkillRoot.resolve("SKILL.md"), manual)

            val error = assertFailsWith<IllegalArgumentException> {
                fixture.historyRollback.rollbackBatch(result.job.batchId)
            }

            assertTrue(error.message.orEmpty().contains("拒绝"))
            assertEquals(manual, Files.readString(fixture.targetSkillRoot.resolve("SKILL.md")))
            assertEquals(SyncJobStatus.SUCCEEDED, fixture.jobs.loadJob(result.job.id).first.status)
        }
    }

    /**
     * 场景：v2 成功后又同步了 v3，随后用户把文件内容人工改回与 v2 完全相同，再点击 v2 记录回滚。
     * 预期：文件 Hash 虽然能通过旧记录校验，但当前基线仍指向 v3，因此必须在写盘前阻断旧记录，
     * 防止把较新的订阅状态错误退回 v1。
     */
    @Test
    fun `rejects older history record when current baseline belongs to a later sync`() {
        withFixture { fixture ->
            assertTrue(fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId)).success)
            fixture.importSourceVersion("v2")
            val second = fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(second.success)
            val v2Text = Files.readString(fixture.targetSkillRoot.resolve("SKILL.md"))
            fixture.importSourceVersion("v3")
            val third = fixture.execution.execute(fixture.planning.buildPlan(fixture.targetProjectId))
            assertTrue(third.success)
            Files.writeString(fixture.targetSkillRoot.resolve("SKILL.md"), v2Text)

            val error = assertFailsWith<IllegalArgumentException> {
                fixture.historyRollback.rollbackBatch(second.job.batchId)
            }

            assertTrue(error.message.orEmpty().contains("又发生过同步"))
            assertEquals(v2Text, Files.readString(fixture.targetSkillRoot.resolve("SKILL.md")))
            assertEquals(SyncJobStatus.SUCCEEDED, fixture.jobs.loadJob(second.job.id).first.status)
            assertEquals(SyncJobStatus.SUCCEEDED, fixture.jobs.loadJob(third.job.id).first.status)
        }
    }

    /** 创建并自动清理一个完整执行夹具。 */
    private fun withFixture(block: (ExecutionFixture) -> Unit) {
        val fixture = ExecutionFixture()
        try {
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    /**
     * 把项目登记、中央导入、订阅及执行器依赖集中在一个临时环境中，减少各测试重复准备逻辑。
     */
    private class ExecutionFixture {
        private val temp = Files.createTempDirectory("ai-sync-execution-test")
        private val workspace = Files.createDirectories(temp.resolve("workspace"))
        private val sourceSkillFile = createProjectWithSkill(workspace.resolve("source-service"), "v1")
        private val targetRoot = createEmptyProject(workspace.resolve("target-service"))
        private val database = SqliteDatabase(temp.resolve("data/sync.db"))
        private val projects = SqliteProjectRepository(database)
        private val central = SqliteCentralArtifactRepository(database)
        val subscriptions = SqliteSyncSubscriptionRepository(database)
        val jobs = SqliteSyncExecutionRepository(database)
        val backupRoot: Path = temp.resolve("backups")
        private val workspaceService = ProjectWorkspaceService(projects)
        private val centralService = CentralArtifactService(central, CentralRegistryStorage(temp.resolve("registry")))

        val planning: SyncPlanningService
        val targetProjectId: String
        val subscriptionId: String
        private val artifactId: String
        val targetSkillRoot: Path = targetRoot.resolve(".codex/skills/shared-review")
        /** 项目中可能已经存在的官网 Skill 副本，用于验证设置目标与现场目标取并集。 */
        val targetAgentsSkillRoot: Path = targetRoot.resolve(".agents/skills/shared-review")
        var activeVersionId: String
            private set
        var activeHash: String
            private set

        init {
            val registered = workspaceService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
            targetProjectId = registered.single { it.name == "target-service" }.id
            val occurrence = centralService.listSkillComparisons().single().occurrences.single()
            val imported = centralService.importLocalSkillWithConfirmation(occurrence)
            artifactId = imported.artifact.id
            activeVersionId = imported.revision.id
            activeHash = imported.revision.contentHash
            planning = SyncPlanningService(projects, central, subscriptions)
            subscriptionId = planning.subscribe(targetProjectId, imported.artifact.id, ToolType.CODEX).id
        }

        /**
         * 在同一临时工作区登记额外目标项目并订阅当前中央 Skill。
         * 返回项目 ID 供批量计划构建；方法只用于验证一次确认跨多个项目作业的批次关联。
         */
        fun registerAdditionalTarget(name: String): String {
            createEmptyProject(workspace.resolve(name))
            val projectId = workspaceService.registerWorkspace(workspace, refreshAfterRegistration = true).projects
                .single { it.name == name }
                .id
            planning.subscribe(projectId, artifactId, ToolType.CODEX)
            return projectId
        }

        /** 构造共享同一数据库与规划服务、但可注入移动或校验故障的执行器。 */
        fun newExecution(
            mover: AtomicPathMover = NioAtomicPathMover,
            faultInjector: SyncExecutionFaultInjector = SyncExecutionFaultInjector.NONE,
        ): SyncExecutionService = SyncExecutionService(
            planningService = planning,
            subscriptionRepository = subscriptions,
            executionRepository = jobs,
            mover = mover,
            backupRoot = temp.resolve("backups"),
            faultInjector = faultInjector,
        )

        val execution: SyncExecutionService get() = newExecution()

        /** 使用与执行器相同的数据库、项目仓储和临时备份根构造操作日志历史回滚服务。 */
        val historyRollback: OperationHistoryRollbackService
            get() = OperationHistoryRollbackService(
                executionRepository = jobs,
                projectRepository = projects,
                backupRoot = backupRoot,
            )

        /** 修改来源 Skill、刷新扫描缓存并导入为新的 ACTIVE Revision。 */
        fun importSourceVersion(body: String) {
            Files.writeString(sourceSkillFile, skillContent("shared-review", body))
            val sourceProjectId = projects.listProjects().single { it.name == "source-service" }.id
            workspaceService.refreshProject(sourceProjectId)
            val occurrence = centralService.listSkillComparisons()
                .flatMap { it.occurrences }
                .single { it.path.toAbsolutePath().normalize() == sourceSkillFile.parent.toAbsolutePath().normalize() }
            val imported = centralService.importLocalSkillWithConfirmation(occurrence)
            activeVersionId = imported.revision.id
            activeHash = imported.revision.contentHash
        }

        /**
         * 直接执行到 NEW_TARGET_INSTALLED 并停止，用来模拟 JVM 在危险窗口异常退出。
         * 所有状态和路径都按生产执行器相同顺序写入 V6 日志，但故意不提交基线、不更新作业终态。
         */
        fun simulateInterruptedAfterInstall(plan: com.ttxp.aisync.domain.SyncPlan) {
            val operation = plan.operations.single()
            val context = subscriptions.loadPlanningContexts(targetProjectId).single()
            val job = jobs.createJob(plan)
            val record = jobs.loadJob(job.id).second.single()
            val fileOperations = SafeDirectoryOperations()
            val backup = temp.resolve("backups/${job.id}/before")
            val staging = operation.targetPath.resolveSibling(".${operation.targetPath.fileName}.ai-sync-staging-${job.id}")
            val rollback = operation.targetPath.resolveSibling(".${operation.targetPath.fileName}.ai-sync-rollback-${job.id}")

            jobs.updateJob(job.id, SyncJobStatus.APPLYING)
            fileOperations.copyTree(operation.targetPath, backup)
            jobs.updateOperation(record.id, SyncExecutionStage.BACKED_UP, backupPath = backup)
            fileOperations.copyTree(context.centralStoragePath, staging)
            jobs.updateOperation(record.id, SyncExecutionStage.STAGING_READY, stagingPath = staging, rollbackPath = rollback)
            NioAtomicPathMover.move(operation.targetPath, rollback)
            jobs.updateOperation(record.id, SyncExecutionStage.TARGET_MOVED, rollbackPath = rollback)
            NioAtomicPathMover.move(staging, operation.targetPath)
            jobs.updateOperation(record.id, SyncExecutionStage.NEW_TARGET_INSTALLED)
        }

        /** 创建父目录并写入 UTF-8 测试文本。 */
        fun write(path: Path, content: String) {
            Files.createDirectories(path.parent)
            Files.writeString(path, content)
        }

        /** 删除临时目录；所有服务均使用短连接，无需额外 close。 */
        fun close() {
            temp.toFile().deleteRecursively()
        }

        companion object {
            /** 创建包含一个 Codex Skill 的 Maven 来源项目，并返回 SKILL.md 路径。 */
            private fun createProjectWithSkill(root: Path, body: String): Path {
                createEmptyProject(root)
                val skill = root.resolve(".agents/skills/shared-review/SKILL.md")
                Files.createDirectories(skill.parent)
                Files.writeString(skill, skillContent("shared-review", body))
                return skill
            }

            /** 创建可登记但没有 AI 制品的 Maven/IDE 目标项目。 */
            private fun createEmptyProject(root: Path): Path {
                Files.createDirectories(root)
                Files.writeString(root.resolve("pom.xml"), "<project />")
                Files.createDirectories(root.resolve(".idea"))
                return root
            }
        }
    }

    companion object {
        /** 生成同名不同正文的测试 Skill。 */
        private fun skillContent(name: String, body: String): String = "---\nname: $name\n---\n# $body"
    }
}
