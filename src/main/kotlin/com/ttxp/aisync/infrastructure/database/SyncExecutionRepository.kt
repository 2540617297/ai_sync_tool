package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJob
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.SyncBaseline
import java.nio.file.Path

/**
 * 持久化同步作业状态的仓储边界。
 *
 * 执行器必须在高风险文件移动前后调用本接口，使崩溃恢复不依赖内存。仓储只写 SQLite，
 * 不读写项目目录；文件操作由 `SafeDirectorySynchronizer` 完成。
 */
interface SyncExecutionRepository {
    /**
     * 为已确认计划创建作业和全部操作日志。
     *
     * @param plan 用户预览并确认的项目级计划。
     * @param batchId 一次确认操作的稳定批次 ID；为 null 时以新作业 ID 作为独立批次，适用于单项目执行。
     * @return 初始状态为 PREPARING 的作业；计划 ID 不作为安全凭证。
     * @throws java.sql.SQLException 事务写入失败时抛出，此时不得开始项目文件操作。
     */
    fun createJob(plan: SyncPlan, batchId: String? = null): SyncJob

    /**
     * 为 MCP 计划创建带 `artifact_type=MCP` 的作业与操作日志。
     * 操作的 expectedTargetHash 表示 Server Hash，expectedContainerHash 表示整个共享配置文件 Hash。
     */
    fun createMcpJob(plan: McpSyncPlan, batchId: String? = null): SyncJob

    /**
     * 为 Rule 计划创建带 `artifact_type=RULE` 的作业与操作日志。
     * expectedTargetHash 记录执行前目标文件 Hash，expectedContainerHash 复用为目标格式期望安装 Hash；
     * 两者都不是中央 canonical Hash。
     */
    fun createRuleJob(plan: RuleSyncPlan, batchId: String? = null): SyncJob

    /**
     * 更新作业最终或中间状态。
     *
     * @param completed 终态传 `true` 并记录完成时间；中间态传 `false`。
     */
    fun updateJob(jobId: String, status: SyncJobStatus, errorMessage: String? = null, completed: Boolean = false)

    /**
     * 更新单条操作的恢复元数据和阶段。
     *
     * 可空路径采用“未传则保留已有值”的 COALESCE 语义，避免后续状态推进意外清空恢复线索。
     */
    fun updateOperation(
        operationId: String,
        stage: SyncExecutionStage,
        backupPath: Path? = null,
        rollbackPath: Path? = null,
        stagingPath: Path? = null,
        actualTargetHash: String? = null,
        expectedContainerHash: String? = null,
        actualContainerHash: String? = null,
        installedContainerHash: String? = null,
        actualManifestHash: String? = null,
        manifestRollbackPath: Path? = null,
        manifestStagingPath: Path? = null,
        errorMessage: String? = null,
    )

    /** 返回指定作业及其按执行顺序排列的操作日志。 */
    fun loadJob(jobId: String): Pair<SyncJob, List<SyncExecutionRecord>>

    /** 返回最近作业，供同步中心显示；[limit] 必须在 1 到 100 之间。 */
    fun listRecentJobs(limit: Int = 20): List<SyncJob>

    /** 按稳定批次 ID 返回全部项目作业，供操作日志打开备份和逐项目历史回滚。 */
    fun listJobsByBatchId(batchId: String): List<SyncJob>

    /** 返回指定订阅当前提交的同步基线；不存在时返回 null，调用方不得据此猜测文件状态。 */
    fun loadCurrentBaseline(subscriptionId: String): SyncBaseline?

    /**
     * 在单个 SQLite 事务中恢复作业执行前的全部同步基线，并把作业/操作标记为用户已撤销。
     * 调用前项目文件必须已经按对应协议恢复并完成 Hash 校验；任一订阅或历史 Revision 不存在时
     * 整体回滚数据库事务，调用方保留 `REVERTING` 现场供重试，禁止生成部分旧基线。
     */
    fun completeHistoricalRollback(jobId: String)

    /**
     * 返回需要用户关注的中间态或人工恢复作业。
     *
     * @param limit 最大返回条数，必须在 1 到 100 之间，避免诊断页面一次装载无界历史。
     * @return 按创建时间倒序的作业；包含 PREPARING、APPLYING、ROLLING_BACK、REVERTING 和
     * RECOVERY_REQUIRED，不包含已经成功、失败或完成回滚的终态。
     */
    fun listAttentionJobs(limit: Int = 100): List<SyncJob>

    /**
     * 返回未进入终态的作业及操作明细，供应用启动时执行幂等恢复。
     *
     * 终态包括 SUCCEEDED、FAILED、ROLLED_BACK、REVERTED、RECOVERY_REQUIRED；REVERTING 由历史
     * 回滚服务续作，也不应被三类同步中断恢复器领取。
     */
    fun listInterruptedJobs(artifactType: ArtifactType = ArtifactType.SKILL): List<Pair<SyncJob, List<SyncExecutionRecord>>>
}
