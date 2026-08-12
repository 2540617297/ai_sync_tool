package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证首版任务历史与恢复关注查询不会改变执行日志语义。 */
class SqliteSyncExecutionRepositoryTest {
    /**
     * 场景：一次用户确认产生两个项目作业，并向仓储传入相同批次 ID；另一次单项目执行不传批次。
     * 预期：共享批次 ID 可在重新读取后保留，单项目作业则使用自身 ID，且两者都不改变项目事务 ID。
     */
    @Test
    fun `persists explicit operation batch without changing job identity`() {
        val temp = Files.createTempDirectory("ai-sync-execution-batch-test")
        try {
            val repository = SqliteSyncExecutionRepository(SqliteDatabase(temp.resolve("sync.db")))
            val batchedJob = repository.createJob(testPlan(temp), batchId = "user-confirmation")
            val standaloneJob = repository.createJob(testPlan(temp))

            assertEquals("user-confirmation", repository.loadJob(batchedJob.id).first.batchId)
            assertEquals(standaloneJob.id, repository.loadJob(standaloneJob.id).first.batchId)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：创建一个 PREPARING 作业，依次推进到 RECOVERY_REQUIRED 和 ROLLED_BACK。
     * 预期：中间态与人工恢复终态会进入关注列表；完成回滚后移出列表，但始终保留在最近历史中。
     */
    @Test
    fun `lists only active and recovery-required jobs as attention items`() {
        val temp = Files.createTempDirectory("ai-sync-execution-dashboard-test")
        try {
            val repository = SqliteSyncExecutionRepository(SqliteDatabase(temp.resolve("sync.db")))
            val job = repository.createJob(testPlan(temp))

            assertEquals(listOf(job.id), repository.listAttentionJobs().map { it.id })
            repository.updateJob(job.id, SyncJobStatus.RECOVERY_REQUIRED, "无法证明现场 Hash", completed = true)
            assertEquals(SyncJobStatus.RECOVERY_REQUIRED, repository.listAttentionJobs().single().status)

            repository.updateJob(job.id, SyncJobStatus.ROLLED_BACK, completed = true)
            assertEquals(emptyList(), repository.listAttentionJobs())
            assertEquals(SyncJobStatus.ROLLED_BACK, repository.listRecentJobs().single().status)
            assertEquals(1, repository.loadJob(job.id).second.size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 创建不依赖真实项目登记的最小审计计划；仓储只持久化快照，不访问目标路径。 */
    private fun testPlan(temp: java.nio.file.Path): SyncPlan = SyncPlan(
        id = "plan-dashboard",
        projectId = "project-dashboard",
        projectName = "dashboard-project",
        createdAt = Instant.EPOCH,
        operations = listOf(
            SyncPlanOperation(
                subscriptionId = "subscription-dashboard",
                artifactId = "artifact-dashboard",
                artifactName = "dashboard-skill",
                targetTool = ToolType.CODEX,
                targetPath = temp.resolve("target"),
                activeVersionId = "version-dashboard",
                operationType = SyncOperationType.CREATE,
                state = SyncState.MISSING,
                centralHash = "central-hash",
                targetHash = null,
                baselineHash = null,
                fileDiffs = emptyList(),
                warnings = emptyList(),
            ),
        ),
        warnings = emptyList(),
    )
}
