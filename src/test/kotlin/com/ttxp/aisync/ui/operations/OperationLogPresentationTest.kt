package com.ttxp.aisync.ui.operations

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.OperationsDashboardSnapshot
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJob
import com.ttxp.aisync.domain.SyncJobHistoryItem
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import androidx.compose.ui.unit.dp
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证一级操作日志页面的纯展示规则。
 *
 * 测试只构造内存中的持久化模型快照，不创建 SQLite、备份目录或项目文件，确保查询与摘要逻辑不会
 * 意外扩大到同步执行边界。
 */
class OperationLogPresentationTest {
    /**
     * 场景：刷新前选中过去批次，刷新快照在首部增加一个用户级 Skill 同步批次。
     * 预期：默认选择切到最新可见批次；现有类型筛选继续生效，没有匹配项时清空选择。
     */
    @Test
    fun selectsNewestVisibleBatchAfterRefresh() {
        val older = historyItem(
            jobId = "older",
            projectName = "service-a",
            artifactType = ArtifactType.MCP,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(operation("older-op", "docs", ".cursor/mcp.json", SyncOperationType.UPDATE)),
            createdAt = Instant.parse("2026-08-20T05:56:00Z"),
        )
        val newest = historyItem(
            jobId = "newest",
            projectName = "当前用户环境",
            artifactType = ArtifactType.SKILL,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(operation("newest-op", "review", ".codex/skills/review", SyncOperationType.CONFLICT)),
            createdAt = Instant.parse("2026-08-20T06:04:00Z"),
        )
        val snapshot = OperationsDashboardSnapshot(
            recentJobs = listOf(older, newest),
            attentionJobs = emptyList(),
            operationLogs = emptyList(),
            dataDirectory = Path.of("D:/data"),
            databasePath = Path.of("D:/data/sync.db"),
            backupsDirectory = Path.of("D:/data/backups"),
            loadedAt = Instant.parse("2026-08-20T06:04:01Z"),
        )

        assertEquals("newest", latestVisibleOperationBatchId(snapshot, "", null, null))
        assertEquals("older", latestVisibleOperationBatchId(snapshot, "", ArtifactType.MCP, null))
        assertEquals(null, latestVisibleOperationBatchId(snapshot, "not-found", null, null))
        assertEquals(listOf("newest", "older"), groupOperationBatches(snapshot.recentJobs).map { it.id })
    }

    /**
     * 场景：抽屉打开后通过侧栏离开操作日志，保留页面被约束为 0×0。
     * 预期：非活动或零尺寸页面都禁止组合抽屉；只有活动、正尺寸且存在选中批次时才允许展示。
     */
    @Test
    fun skipsAuditDrawerForInactiveOrZeroSizedRetainedPage() {
        assertEquals(false, shouldComposeOperationDrawer(false, 1000.dp, 700.dp, true))
        assertEquals(false, shouldComposeOperationDrawer(true, 0.dp, 0.dp, true))
        assertEquals(false, shouldComposeOperationDrawer(true, 1000.dp, 700.dp, false))
        assertEquals(true, shouldComposeOperationDrawer(true, 1000.dp, 700.dp, true))
    }

    /**
     * 场景：依次点击第一条、第二条，再次点击第二条 Skill 操作。
     * 预期：首次展开第一条，随后单选切换到第二条，重复点击当前项时全部收起。
     */
    @Test
    fun togglesOnlyOneExpandedOperationHashRecord() {
        val first = toggleExpandedOperation(null, "operation-a")
        val second = toggleExpandedOperation(first, "operation-b")
        val collapsed = toggleExpandedOperation(second, "operation-b")

        assertEquals("operation-a", first)
        assertEquals("operation-b", second)
        assertEquals(null, collapsed)
    }

    /**
     * 场景：常规高度和较矮窗口首次打开详情抽屉。
     * 预期：常规窗口默认使用七成高度；较矮窗口优先保证最小可读高度且不超过页面。
     */
    @Test
    fun choosesDefaultAuditDrawerHeightWithoutOverflow() {
        // Dp 底层使用 Float，0.6 倍换算允许极小的二进制浮点误差。
        assertEquals(560f, defaultOperationDrawerHeight(800.dp).value, absoluteTolerance = 0.01f)
        assertEquals(350.dp, defaultOperationDrawerHeight(500.dp))
        assertEquals(280.dp, defaultOperationDrawerHeight(280.dp))
    }

    /**
     * 场景：用户从抽屉左边缘分别向左和向右拖动，并尝试超过允许范围。
     * 预期：向左扩大、向右缩小，最终宽度始终限制在 320–720dp。
     */
    @Test
    fun resizesAuditDrawerInBothDirectionsWithinBounds() {
        assertEquals(440.dp, resizeOperationDrawer(360.dp, -80f))
        assertEquals(320.dp, resizeOperationDrawer(360.dp, 80f))
        assertEquals(720.dp, resizeOperationDrawer(700.dp, -100f))
    }

    /**
     * 场景：用户拖动抽屉上边缘上下调整高度，并尝试超过页面高度和最小可读高度。
     * 预期：向上扩展、向下收短，最终高度始终位于 320dp 与当前可用高度之间。
     */
    @Test
    fun resizesAuditDrawerVerticallyWithinAvailableHeight() {
        assertEquals(680.dp, resizeOperationDrawerHeight(600.dp, -80f, 800.dp))
        assertEquals(500.dp, resizeOperationDrawerHeight(600.dp, 100f, 800.dp))
        assertEquals(320.dp, resizeOperationDrawerHeight(350.dp, 100f, 800.dp))
        assertEquals(800.dp, resizeOperationDrawerHeight(760.dp, -100f, 800.dp))
    }

    /**
     * 场景：用户抓住左上角向左上方拖动。
     * 预期：宽度和高度在同一次计算中同时扩大，模拟普通窗口左上角缩放行为。
     */
    @Test
    fun resizesAuditDrawerOnBothAxesFromTopLeftCorner() {
        assertEquals(
            440.dp to 700.dp,
            resizeOperationDrawerFromTopLeft(
                currentWidth = 360.dp,
                currentHeight = 600.dp,
                horizontalDeltaDp = -80f,
                verticalDeltaDp = -100f,
                availableHeight = 800.dp,
            ),
        )
    }

    /**
     * 场景：同时存在成功 Skill 作业和失败 MCP 作业。
     * 预期：查询能够命中操作制品名，类型与作业状态筛选可以继续收窄结果，未知文字返回空列表。
     */
    @Test
    fun filtersBatchesAcrossJobAndOperationFields() {
        val skill = historyItem(
            jobId = "skill-job",
            projectName = "order-service",
            artifactType = ArtifactType.SKILL,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(
                operation("skill-op", "code-review", ".agents/skills/code-review", SyncOperationType.UPDATE),
            ),
        )
        val mcp = historyItem(
            jobId = "mcp-job",
            projectName = "payment-service",
            artifactType = ArtifactType.MCP,
            status = SyncJobStatus.FAILED,
            operations = listOf(
                operation("mcp-op", "postgres", ".cursor/mcp.json", SyncOperationType.UPDATE, "验证失败"),
            ),
        )
        val batches = groupOperationBatches(listOf(skill, mcp))

        assertEquals(listOf(OperationLogBatch("skill-job", listOf(skill))), filterOperationBatches(batches, "code-review", null, null))
        assertEquals(listOf(OperationLogBatch("mcp-job", listOf(mcp))), filterOperationBatches(batches, "mcp.json", ArtifactType.MCP, SyncJobStatus.FAILED))
        assertEquals(emptyList(), filterOperationBatches(batches, "不存在", null, null))
    }

    /**
     * 场景：用户一次确认同时启动两个项目级 Skill 作业，两者共享同一个持久化批次 ID。
     * 预期：左侧只产生一个批次，右侧模型包含两个作业的全部 Skill 操作。
     */
    @Test
    fun groupsMultipleSkillJobsFromOneConfirmationIntoOneBatch() {
        val first = historyItem(
            jobId = "job-a",
            batchId = "confirmed-batch",
            projectName = "order-service",
            artifactType = ArtifactType.SKILL,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(operation("op-a", "code-review", ".agents/skills/code-review", SyncOperationType.UPDATE)),
        )
        val second = historyItem(
            jobId = "job-b",
            batchId = "confirmed-batch",
            projectName = "payment-service",
            artifactType = ArtifactType.SKILL,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(operation("op-b", "api-design", ".claude/skills/api-design", SyncOperationType.CREATE)),
        )

        val batch = groupOperationBatches(listOf(first, second)).single()

        assertEquals("confirmed-batch", batch.id)
        assertEquals(listOf("code-review", "api-design"), batch.operations.map { it.artifactName })
        assertEquals("新增 1 · 更新 1 · 2/2 完成", summarizeOperationBatch(batch))
    }

    /**
     * 场景：一次成功作业包含一个 CREATE 和两个 UPDATE 操作。
     * 预期：左侧摘要按动作稳定排序，并显示三项操作全部完成。
     */
    @Test
    fun summarizesOneJobAsOneOperationBatch() {
        val item = historyItem(
            jobId = "batch-job",
            projectName = "inventory-service",
            artifactType = ArtifactType.RULE,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(
                operation("op-1", "rule-a", ".cursor/rules/rule-a.mdc", SyncOperationType.CREATE),
                operation("op-2", "rule-b", "AGENTS.md", SyncOperationType.UPDATE),
                operation("op-3", "rule-c", "CLAUDE.md", SyncOperationType.UPDATE),
            ),
        )

        assertEquals("新增 1 · 更新 2 · 3/3 完成", summarizeOperationBatch(groupOperationBatches(listOf(item)).single()))
    }

    /**
     * 场景：独立 MCP 移除审计被投影为 DELETE 操作，Version 使用受控移除标记。
     * 预期：批次列表和详情标题明确显示“移除”，不把用户级删除误写成 MCP 同步；由于没有同步基线
     * 回滚元数据，批次不会开放现有历史同步回滚。
     */
    @Test
    fun labelsIndependentMcpRemovalAuditAsRemovalBatch() {
        val item = historyItem(
            jobId = "removal-audit",
            projectName = "当前用户环境",
            artifactType = ArtifactType.MCP,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(
                operation(
                    id = "remove-docs",
                    artifactName = "docs",
                    targetPath = "C:/Users/test/.cursor/mcp.json",
                    operationType = SyncOperationType.DELETE,
                    activeVersionId = "mcp-removal:USER:CURSOR",
                ),
            ),
        )
        val batch = groupOperationBatches(listOf(item)).single()

        assertEquals("移除 1 项 MCP", operationBatchTitle(batch))
        assertEquals("MCP 移除", operationBatchActionLabel(batch))
        assertEquals(false, batch.canRollback)
    }

    /**
     * 场景：中部副本右键移除 Skill 后，独立审计被投影为 DELETE 操作。
     * 预期：批次标题明确显示 Skill 移除，且没有同步基线证据时不开放历史回滚。
     */
    @Test
    fun labelsIndependentSkillRemovalAuditAsRemovalBatch() {
        val item = historyItem(
            jobId = "skill-removal-audit",
            projectName = "当前用户环境",
            artifactType = ArtifactType.SKILL,
            status = SyncJobStatus.SUCCEEDED,
            operations = listOf(
                operation(
                    id = "remove-review",
                    artifactName = "review",
                    targetPath = "C:/Users/test/.codex/skills/review",
                    operationType = SyncOperationType.DELETE,
                    activeVersionId = "skill-removal:USER",
                ),
            ),
        )
        val batch = groupOperationBatches(listOf(item)).single()

        assertEquals("移除 1 项 Skill", operationBatchTitle(batch))
        assertEquals("Skill 移除", operationBatchActionLabel(batch))
        assertEquals(false, batch.canRollback)
    }

    /**
     * 场景：同为成功作业，一条证据完整，另一条缺少执行前基线快照。
     * 预期：只有安全证据完整的新批次开放回滚；进入 REVERTING 后仍允许用户点击继续，REVERTED 终态关闭按钮。
     */
    @Test
    fun enablesRollbackOnlyForCapturedSuccessfulOrRevertingBatch() {
        fun batch(status: SyncJobStatus, captured: Boolean): OperationLogBatch = groupOperationBatches(
            listOf(
                historyItem(
                    jobId = "job-$status-$captured",
                    projectName = "service",
                    artifactType = ArtifactType.SKILL,
                    status = status,
                    operations = listOf(
                        operation("op-$status-$captured", "review", ".agents/skills/review", SyncOperationType.UPDATE, captured = captured),
                    ),
                ),
            ),
        ).single()

        assertEquals(true, batch(SyncJobStatus.SUCCEEDED, true).canRollback)
        assertEquals(true, batch(SyncJobStatus.REVERTING, true).canRollback)
        assertEquals(false, batch(SyncJobStatus.SUCCEEDED, false).canRollback)
        assertEquals(false, batch(SyncJobStatus.REVERTED, true).canRollback)

        // 同一次混合确认的后序作业失败时，失败作业没有净写入，仍应允许撤销成功的前序作业。
        val partialMixedBatch = groupOperationBatches(
            listOf(
                historyItem(
                    jobId = "skill-success",
                    batchId = "mixed-batch",
                    projectName = "service-a",
                    artifactType = ArtifactType.SKILL,
                    status = SyncJobStatus.SUCCEEDED,
                    operations = listOf(operation("skill-success-op", "review", ".agents/skills/review", SyncOperationType.UPDATE, captured = true)),
                ),
                historyItem(
                    jobId = "rule-failed",
                    batchId = "mixed-batch",
                    projectName = "service-b",
                    artifactType = ArtifactType.RULE,
                    status = SyncJobStatus.FAILED,
                    operations = listOf(operation("rule-failed-op", "guard", "AGENTS.md", SyncOperationType.UPDATE, errorMessage = "blocked")),
                ),
            ),
        ).single()
        assertEquals(true, partialMixedBatch.canRollback)
    }

    /**
     * 场景：标准 Cursor、Claude、两种可选 Codex 目标路径和一个无法识别的普通路径。
     * 预期：页面只对能够由标准目录证明的工具给出名称，两种 Codex 根都可识别，未知路径保持破折号而不是猜测。
     */
    @Test
    fun infersOnlyProvableTargetTools() {
        assertEquals("Cursor", inferTargetTool(Path.of("D:/project/.cursor/mcp.json")))
        assertEquals("Claude", inferTargetTool(Path.of("D:/project/CLAUDE.md")))
        assertEquals("Codex", inferTargetTool(Path.of("D:/project/.codex/skills/review")))
        assertEquals("Codex", inferTargetTool(Path.of("D:/project/.agents/skills/review")))
        assertEquals("—", inferTargetTool(Path.of("D:/project/custom/config.json")))
    }

    /** 创建一个与仓储返回结构一致的内存作业；时间固定以避免耗时和排序测试受系统时钟影响。 */
    private fun historyItem(
        jobId: String,
        batchId: String = jobId,
        projectName: String,
        artifactType: ArtifactType,
        status: SyncJobStatus,
        operations: List<SyncExecutionRecord>,
        createdAt: Instant = Instant.parse("2026-07-22T06:00:00Z"),
    ): SyncJobHistoryItem = SyncJobHistoryItem(
        job = SyncJob(
            id = jobId,
            batchId = batchId,
            projectId = "project-$jobId",
            projectName = projectName,
            planId = "plan-$jobId",
            status = status,
            createdAt = createdAt,
            completedAt = createdAt.plusSeconds(2),
            errorMessage = if (status == SyncJobStatus.FAILED) "作业失败" else null,
            artifactType = artifactType,
        ),
        operations = operations,
    )

    /** 创建最小操作记录；除目标路径、动作和错误外的审计字段使用稳定测试值。 */
    private fun operation(
        id: String,
        artifactName: String,
        targetPath: String,
        operationType: SyncOperationType,
        errorMessage: String? = null,
        captured: Boolean = false,
        activeVersionId: String = "version-$id",
    ): SyncExecutionRecord = SyncExecutionRecord(
        id = id,
        jobId = "job-$id",
        subscriptionId = "subscription-$id",
        artifactName = artifactName,
        activeVersionId = activeVersionId,
        operationType = operationType,
        targetPath = Path.of(targetPath),
        expectedCentralHash = "central-$id",
        expectedTargetHash = "target-$id",
        stage = if (errorMessage == null) SyncExecutionStage.SUCCEEDED else SyncExecutionStage.FAILED,
        backupPath = null,
        rollbackPath = null,
        stagingPath = null,
        actualTargetHash = if (errorMessage == null) "actual-$id" else null,
        errorMessage = errorMessage,
        ruleManagementMode = RuleTargetManagementMode.INDEPENDENT_FILE,
        rollbackMetadataCaptured = captured,
    )
}
