package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 一个启用订阅在部署状态视图中的实时只读快照。
 *
 * 状态不是从“是否订阅”推断，而是复用对应 Skill、MCP 或 Rule 规划器读取当前项目目标、中央
 * ACTIVE Revision 与上次成功基线后得出。因此本模型只能用于展示；真正执行仍需回到同步中心重新
 * 规划和二次确认，调用方不得把这里的 [operationType] 当作写入授权。
 *
 * @property deployedCatalogRevision 上次成功同步基线对应的中央 Revision；没有基线或历史 Revision
 * 已被移除时为空。它描述“最后成功部署过什么”，不保证当前目标仍未被本地修改。
 * @property inspectionError 当前协议的只读规划失败原因；失败时 [state] 为空，界面必须显示“检查失败”
 * 而不能伪装为未部署。
 */
data class DeploymentStatusItem(
    val subscriptionId: String,
    val artifactId: String,
    val artifactType: ArtifactType,
    val artifactName: String,
    val projectId: String,
    val projectName: String,
    val targetTool: ToolType,
    val targetPath: Path,
    val centralCatalogRevision: Long,
    val centralVersionId: String,
    val deployedCatalogRevision: Long?,
    val state: SyncState?,
    val operationType: SyncOperationType?,
    val lastSyncedAt: Instant?,
    val warnings: List<String>,
    val inspectionError: String? = null,
)

/**
 * 一次部署状态检查的聚合结果。
 *
 * @property items 按项目、制品类型、制品名和工具稳定排序的订阅状态。
 * @property generatedAt 文件系统与 SQLite 检查完成时间；返回页面时保留旧 Composition，因此不会自动
 * 重扫，用户可通过刷新按钮明确获取新快照。
 * @property errors 某一制品协议整体检查失败时的安全摘要；不得包含项目配置正文或密钥。
 */
data class DeploymentStatusSnapshot(
    val items: List<DeploymentStatusItem>,
    val generatedAt: Instant,
    val errors: List<String> = emptyList(),
)

/**
 * 最近同步任务、用户级同步审计或独立 Skill/MCP 移除审计的统一只读操作明细，专供历史和诊断页面展示。
 *
 * 普通作业来自项目同步持久化快照；用户级同步和 Skill/MCP 移除由独立审计记录投影为不可回滚的
 * 只读批次。即使项目、订阅或中央制品后来被移除，仍可解释当时执行了什么。
 * [operations] 中的备份、staging 和 rollback 路径只用于诊断展示，界面不得直接移动或删除这些路径。
 */
data class SyncJobHistoryItem(
    val job: SyncJob,
    val operations: List<SyncExecutionRecord>,
) {
    /** 失败摘要优先使用作业级错误，再回退到首条操作错误；成功时为空。 */
    val errorSummary: String?
        get() = job.errorMessage ?: operations.firstNotNullOfOrNull(SyncExecutionRecord::errorMessage)
}

/** 操作日志页统一日志级别；由持久化同步作业或 Skill/MCP 移除审计状态归纳，不记录密钥或配置正文。 */
enum class OperationLogLevel(val displayName: String) {
    INFO("信息"),
    SUCCESS("成功"),
    WARNING("警告"),
    ERROR("错误"),
}

/**
 * 面向 UI 的同步操作日志条目。
 *
 * 该模型把 [SyncJob] 和 [SyncExecutionRecord] 展开为统一时间线，覆盖 Skill、MCP、Rule 同步及 MCP
 * 单 Server 移除审计。
 * [details] 只允许放审计路径、Hash 前缀和阶段名，不放目标文件正文、CLI 原始输出或 SecretRef 值。
 */
data class OperationLogEntry(
    val id: String,
    val timestamp: Instant,
    val artifactType: ArtifactType,
    val projectName: String,
    val artifactName: String?,
    val level: OperationLogLevel,
    val title: String,
    val message: String,
    val targetPath: Path?,
    val details: List<String> = emptyList(),
)

/**
 * 操作日志页一次加载得到的任务、恢复关注项与本地诊断路径。
 *
 * @property recentJobs 最近任务，按创建时间倒序，最多由服务层配置的安全上限决定。
 * @property attentionJobs 尚在中间态或已经进入 RECOVERY_REQUIRED 的项目作业与用户级审计批次；
 * 它们都需要用户关注，但用户级 STARTED 只允许人工核对，不能交给项目自动恢复器处理。
 */
data class OperationsDashboardSnapshot(
    val recentJobs: List<SyncJobHistoryItem>,
    val attentionJobs: List<SyncJobHistoryItem>,
    val operationLogs: List<OperationLogEntry>,
    val dataDirectory: Path,
    val databasePath: Path,
    val backupsDirectory: Path,
    val loadedAt: Instant,
)

/**
 * 设置页“恢复关注项”的最小只读快照。
 *
 * 设置页不再承载操作历史和本地路径诊断，因此这里只加载中间态或 `RECOVERY_REQUIRED` 作业及其
 * 恢复判断所需的操作记录，避免为了一个计数同时构建最近 100 个作业的日志时间线。
 *
 * @property attentionJobs 需要用户关注的项目作业或用户级审计批次及其持久化操作证据，按最早时间返回。
 * @property loadedAt 本次数据库读取完成时间，只用于提示快照新鲜度。
 */
data class RecoveryAttentionSnapshot(
    val attentionJobs: List<SyncJobHistoryItem>,
    val loadedAt: Instant,
)

/**
 * 用户点击“安全恢复检查”后，三类既有恢复器返回的汇总。
 *
 * RECOVERY_REQUIRED 是保守终态，不会被自动重试；[stillRequiresManualRecovery] 统计检查后仍需人工处理
 * 的作业数量，提醒用户保留现场并查看操作路径。
 */
data class RecoveryRunSummary(
    val inspectedInterruptedJobs: Int,
    val recoveredSucceeded: Int,
    val recoveredRolledBack: Int,
    val stillRequiresManualRecovery: Int,
    val messages: List<String>,
)
