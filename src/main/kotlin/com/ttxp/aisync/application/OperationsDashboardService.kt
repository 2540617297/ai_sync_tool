package com.ttxp.aisync.application

import com.ttxp.aisync.domain.OperationsDashboardSnapshot
import com.ttxp.aisync.domain.OperationLogEntry
import com.ttxp.aisync.domain.OperationLogLevel
import com.ttxp.aisync.domain.McpRemovalAuditRecord
import com.ttxp.aisync.domain.McpRemovalAuditStatus
import com.ttxp.aisync.domain.SkillRemovalAuditRecord
import com.ttxp.aisync.domain.SkillRemovalAuditStatus
import com.ttxp.aisync.domain.UserSkillSyncAuditRecord
import com.ttxp.aisync.domain.UserSkillSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserRuleSyncAuditRecord
import com.ttxp.aisync.domain.UserRuleSyncAuditStatus
import com.ttxp.aisync.domain.RecoveryRunSummary
import com.ttxp.aisync.domain.RecoveryAttentionSnapshot
import com.ttxp.aisync.domain.SyncExecutionResult
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJobHistoryItem
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.McpRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteMcpRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SkillRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteSkillRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteUserSkillSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.SyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.UserSkillSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteUserMcpSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.UserMcpSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteUserRuleSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.UserRuleSyncAuditRepository
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * 设置页允许打开的封闭诊断位置。
 *
 * UI 只能传入这些枚举值，不能把展示文本或用户输入转换为任意文件系统路径。文件型位置会打开其
 * 所在目录；目录尚不存在时打开最近的已存在祖先，不为只读诊断按钮创建新目录。
 */
enum class DiagnosticStorageLocation {
    DATA_DIRECTORY,
    STARTUP_SETTINGS_FILE,
    DATABASE_FILE,
    SKILL_WORKING_DIRECTORY,
    REGISTRY_HISTORY_DIRECTORY,
    REGISTRY_TRASH_DIRECTORY,
    BACKUPS_DIRECTORY,
    /** 用户级 Codex/Cursor Rule 的所有权清单与同步安全状态。 */
    USER_RULE_STATE_DIRECTORY,
    /** 按稳定项目 ID 隔离的项目 Rule manifest 根目录。 */
    PROJECT_RULE_STATE_DIRECTORY,
}

/**
 * 一次诊断位置打开结果。
 *
 * @property requestedPath 设置页展示的精确文件或目录。
 * @property openedDirectory 实际交给系统文件管理器的已存在目录；目标缺失时可能是其祖先。
 * @property requestedPathExists 点击时精确目标是否存在，用于 UI 明确提示是否打开了父级位置。
 */
data class DiagnosticStorageOpenResult(
    val requestedPath: Path,
    val openedDirectory: Path,
    val requestedPathExists: Boolean,
)

/**
 * 为操作日志与设置页提供同步历史、恢复关注项和安全恢复编排。
 *
 * 历史查询读取当前基线直接创建的持久化作业日志；batch_id 聚合一次确认操作，执行前证据允许
 * 从成功批次安全撤销。异常恢复按钮依次调用 Skill、MCP、Rule 原恢复器；历史撤销由专用服务按三类协议
 * 复核实时文件、当前基线、before 备份和 manifest。`RECOVERY_REQUIRED` 与 `REVERTING` 都保留现场，
 * 本服务不提供绕过验证的强制覆盖入口。
 */
class OperationsDashboardService(
    private val executionRepository: SyncExecutionRepository,
    private val skillExecutionService: SyncExecutionService,
    private val mcpExecutionService: McpSyncExecutionService,
    private val ruleExecutionService: RuleSyncExecutionService,
    private val historyRollbackService: OperationHistoryRollbackService,
    private val mcpRemovalAuditRepository: McpRemovalAuditRepository = McpRemovalAuditRepository.NONE,
    private val skillRemovalAuditRepository: SkillRemovalAuditRepository = SkillRemovalAuditRepository.NONE,
    private val userSkillSyncAuditRepository: UserSkillSyncAuditRepository = UserSkillSyncAuditRepository.NONE,
    private val userMcpSyncAuditRepository: UserMcpSyncAuditRepository = UserMcpSyncAuditRepository.NONE,
    private val userRuleSyncAuditRepository: UserRuleSyncAuditRepository = UserRuleSyncAuditRepository.NONE,
    private val folderOpener: LocalFolderOpener = LocalFolderOpener(),
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val now: () -> Instant = Instant::now,
) {
    /**
     * 读取最近任务和所有待关注任务。
     *
     * @param historyLimit 最近历史条数，必须在 1 到 100 之间；操作明细随作业一并加载。
     * @return 不包含项目配置正文和密钥的诊断快照。
     */
    fun loadSnapshot(historyLimit: Int = DEFAULT_HISTORY_LIMIT): OperationsDashboardSnapshot {
        require(historyLimit in 1..MAX_JOB_LIMIT) { "历史任务条数必须在 1 到 $MAX_JOB_LIMIT 之间" }
        // MCP 单 Server 移除不是项目同步作业，使用独立审计表持久化；这里只在展示层转换为不可回滚
        // 的单操作批次，并与同步历史按时间统一截断，避免用户级删除伪造订阅或被恢复器领取。
        val syncHistory = executionRepository.listRecentJobs(historyLimit).map(::loadHistoryItem)
        val removalHistory = mcpRemovalAuditRepository.listRecent(historyLimit).map(::toHistoryItem)
        val skillRemovalHistory = skillRemovalAuditRepository.listRecent(historyLimit).map(::toHistoryItem)
        // 用户级审计必须先以“批次”为单位限流，再加载整批操作。若先 listRecent(historyLimit) 后分组，
        // 单批超过上限时，较早的 FAILED/STARTED 会被截掉，进而把不完整批次误报为成功。
        val userSkillHistory = loadRecentUserSkillHistory(historyLimit)
        val userMcpHistory = loadRecentUserMcpHistory(historyLimit)
        val userRuleHistory = loadRecentUserRuleHistory(historyLimit)
        val userAttention = loadUserAuditAttention()
        val recentCandidates = syncHistory + removalHistory + skillRemovalHistory + userSkillHistory + userMcpHistory +
            userRuleHistory
        // 未完成用户级操作属于比普通终态历史更重要的人工核对证据。先为它们保留展示名额，再统一按
        // 时间排序；这样即使随后产生大量成功批次，旧 STARTED 仍不会从操作日志中静默消失。
        val attentionIds = userAttention.mapTo(mutableSetOf()) { item -> item.job.id }
        val terminalHistoryLimit = (historyLimit - userAttention.size).coerceAtLeast(0)
        val recentTerminalHistory = recentCandidates
            .filterNot { item -> item.job.id in attentionIds }
            .sortedByDescending { it.job.createdAt }
            .take(terminalHistoryLimit)
        val recent = (userAttention.take(historyLimit) + recentTerminalHistory)
            .sortedByDescending { it.job.createdAt }
        val attention = (executionRepository.listAttentionJobs(MAX_JOB_LIMIT).map(::loadHistoryItem) + userAttention)
            .distinctBy { item -> item.job.id }
            .sortedBy { item -> item.job.createdAt }
        return OperationsDashboardSnapshot(
            recentJobs = recent,
            attentionJobs = attention,
            operationLogs = recent.flatMap(::toOperationLogs),
            dataDirectory = AppPaths.dataDirectory(),
            databasePath = AppPaths.databasePath(),
            backupsDirectory = AppPaths.backupsDirectory(),
            loadedAt = now(),
        )
    }

    /**
     * 只读取设置页需要的恢复关注项，不构建最近历史和操作日志时间线。
     *
     * @return 中间态及 `RECOVERY_REQUIRED` 作业的安全摘要；不包含项目配置正文、密钥或普通历史。
     * @throws RuntimeException SQLite 查询或单个作业明细读取失败时向上传递，由设置页保留旧快照。
     */
    fun loadRecoveryAttention(): RecoveryAttentionSnapshot {
        val attention = executionRepository.listAttentionJobs(MAX_JOB_LIMIT).map(::loadHistoryItem) +
            loadUserAuditAttention()
        return RecoveryAttentionSnapshot(
            // 项目恢复作业与用户级人工核对项共享展示模型，但后者没有项目恢复授权，只会显示
            // RECOVERY_REQUIRED。按最早时间排序便于优先处理滞留最久的中断记录。
            attentionJobs = attention.distinctBy { item -> item.job.id }.sortedBy { item -> item.job.createdAt },
            loadedAt = now(),
        )
    }

    /** 按最近批次身份加载每个用户级 Skill 批次的全部操作，避免记录级 LIMIT 切断批次。 */
    private fun loadRecentUserSkillHistory(limit: Int): List<SyncJobHistoryItem> =
        userSkillSyncAuditRepository.listRecentBatchIds(limit).map { batchId ->
            toUserSkillHistoryItem(userSkillSyncAuditRepository.listByBatchId(batchId))
        }

    /** 按最近批次身份加载每个用户级 MCP 批次的全部安全审计元数据。 */
    private fun loadRecentUserMcpHistory(limit: Int): List<SyncJobHistoryItem> =
        userMcpSyncAuditRepository.listRecentBatchIds(limit).map { batchId ->
            toUserMcpHistoryItem(userMcpSyncAuditRepository.listByBatchId(batchId))
        }

    /** 按最近批次身份加载用户级 Rule 的完整多工具审计。 */
    private fun loadRecentUserRuleHistory(limit: Int): List<SyncJobHistoryItem> =
        userRuleSyncAuditRepository.listRecentBatchIds(limit).map { batchId ->
            toUserRuleHistoryItem(userRuleSyncAuditRepository.listByBatchId(batchId))
        }

    /**
     * 加载用户级 Skill/MCP 中仍含 STARTED 的完整批次，投影为只读人工关注项。
     *
     * 这里不调用三类项目恢复器，也不尝试根据目标 Hash 猜测终态；用户级 MCP 本就不持久化敏感 Hash，
     * 因此只能提醒用户核对目标和备份。每种协议最多读取 [MAX_JOB_LIMIT] 个批次，避免无界占用内存。
     */
    private fun loadUserAuditAttention(): List<SyncJobHistoryItem> {
        val userSkillAttention = userSkillSyncAuditRepository.listStartedBatchIds(MAX_JOB_LIMIT).map { batchId ->
            toUserSkillHistoryItem(userSkillSyncAuditRepository.listByBatchId(batchId))
        }.filter { item -> item.job.status == SyncJobStatus.RECOVERY_REQUIRED }
        val userMcpAttention = userMcpSyncAuditRepository.listStartedBatchIds(MAX_JOB_LIMIT).map { batchId ->
            toUserMcpHistoryItem(userMcpSyncAuditRepository.listByBatchId(batchId))
        }.filter { item -> item.job.status == SyncJobStatus.RECOVERY_REQUIRED }
        val userRuleAttention = userRuleSyncAuditRepository.listStartedBatchIds(MAX_JOB_LIMIT).map { batchId ->
            toUserRuleHistoryItem(userRuleSyncAuditRepository.listByBatchId(batchId))
        }.filter { item -> item.job.status == SyncJobStatus.RECOVERY_REQUIRED }
        return (userSkillAttention + userMcpAttention + userRuleAttention).sortedBy { item -> item.job.createdAt }
    }

    /** 把作业头与按执行顺序保存的操作日志组合成界面模型。 */
    private fun loadHistoryItem(job: com.ttxp.aisync.domain.SyncJob): SyncJobHistoryItem {
        val (freshJob, operations) = executionRepository.loadJob(job.id)
        return SyncJobHistoryItem(freshJob, operations)
    }

    /**
     * 将独立 MCP 移除审计投影为操作日志页面既有的只读批次模型。
     *
     * 投影使用 `DELETE` 操作且不设置 rollbackMetadataCaptured，因此页面不会把安全 writer 的单文件
     * 备份误当成“同步文件 + 基线”历史回滚授权。STARTED 表示进程可能在终态落库前退出，只显示
     * `RECOVERY_REQUIRED` 供人工核对，不进入三类同步恢复查询。
     */
    private fun toHistoryItem(audit: McpRemovalAuditRecord): SyncJobHistoryItem {
        val jobStatus = when (audit.status) {
            McpRemovalAuditStatus.STARTED -> SyncJobStatus.RECOVERY_REQUIRED
            McpRemovalAuditStatus.SUCCEEDED -> SyncJobStatus.SUCCEEDED
            McpRemovalAuditStatus.FAILED -> SyncJobStatus.FAILED
        }
        val stage = when (audit.status) {
            McpRemovalAuditStatus.STARTED -> SyncExecutionStage.RECOVERY_REQUIRED
            McpRemovalAuditStatus.SUCCEEDED -> SyncExecutionStage.SUCCEEDED
            McpRemovalAuditStatus.FAILED -> SyncExecutionStage.FAILED
        }
        val incompleteMessage = if (audit.status == McpRemovalAuditStatus.STARTED) {
            "MCP 移除审计未进入终态，请核对目标文件与备份目录。"
        } else {
            null
        }
        val job = com.ttxp.aisync.domain.SyncJob(
            id = audit.id,
            batchId = audit.id,
            projectId = audit.projectId ?: USER_ENVIRONMENT_ID,
            projectName = audit.projectName ?: USER_ENVIRONMENT_NAME,
            planId = "mcp-removal:${audit.scope.name}:${audit.tool.name}",
            status = jobStatus,
            createdAt = audit.createdAt,
            completedAt = audit.completedAt,
            errorMessage = audit.errorMessage ?: incompleteMessage,
            artifactType = com.ttxp.aisync.domain.ArtifactType.MCP,
        )
        val operation = SyncExecutionRecord(
            id = "${audit.id}:remove",
            jobId = audit.id,
            subscriptionId = "mcp-removal-audit:${audit.id}",
            artifactName = audit.serverName,
            activeVersionId = "mcp-removal:${audit.scope.name}:${audit.tool.name}",
            operationType = com.ttxp.aisync.domain.SyncOperationType.DELETE,
            targetPath = audit.targetPath,
            // 删除没有中央 Revision；复用字段保存删除前 Server Hash，详情层会按删除操作展示为 Server Hash。
            expectedCentralHash = audit.expectedServerHash,
            expectedTargetHash = audit.expectedServerHash,
            stage = stage,
            backupPath = audit.backupPath,
            rollbackPath = null,
            stagingPath = null,
            actualTargetHash = null,
            errorMessage = audit.errorMessage ?: incompleteMessage,
            expectedContainerHash = audit.expectedFileHash,
            actualContainerHash = audit.installedFileHash,
            installedContainerHash = audit.installedFileHash,
            rollbackMetadataCaptured = false,
        )
        return SyncJobHistoryItem(job, listOf(operation))
    }

    /**
     * 将独立 Skill 目录移除审计投影为现有只读操作日志批次。
     *
     * 投影使用 DELETE 且不授权历史回滚：完整 before 目录仅作为人工备份证据，不能绕过项目登记、
     * 订阅和实时 Hash 重新写回。STARTED 显示为需要人工核对，但不会被同步恢复器领取。
     */
    private fun toHistoryItem(audit: SkillRemovalAuditRecord): SyncJobHistoryItem {
        val jobStatus = when (audit.status) {
            SkillRemovalAuditStatus.STARTED -> SyncJobStatus.RECOVERY_REQUIRED
            SkillRemovalAuditStatus.SUCCEEDED -> SyncJobStatus.SUCCEEDED
            SkillRemovalAuditStatus.FAILED -> SyncJobStatus.FAILED
        }
        val stage = when (audit.status) {
            SkillRemovalAuditStatus.STARTED -> SyncExecutionStage.RECOVERY_REQUIRED
            SkillRemovalAuditStatus.SUCCEEDED -> SyncExecutionStage.SUCCEEDED
            SkillRemovalAuditStatus.FAILED -> SyncExecutionStage.FAILED
        }
        val incompleteMessage = if (audit.status == SkillRemovalAuditStatus.STARTED) {
            "Skill 移除审计未进入终态，请核对目标目录与备份目录。"
        } else {
            null
        }
        val job = com.ttxp.aisync.domain.SyncJob(
            id = audit.id,
            batchId = audit.id,
            projectId = audit.projectId ?: USER_ENVIRONMENT_ID,
            projectName = audit.projectName ?: USER_ENVIRONMENT_NAME,
            planId = "skill-removal:${audit.scope.name}",
            status = jobStatus,
            createdAt = audit.createdAt,
            completedAt = audit.completedAt,
            errorMessage = audit.errorMessage ?: incompleteMessage,
            artifactType = com.ttxp.aisync.domain.ArtifactType.SKILL,
        )
        val operation = SyncExecutionRecord(
            id = "${audit.id}:remove",
            jobId = audit.id,
            subscriptionId = "skill-removal-audit:${audit.id}",
            artifactName = audit.skillName,
            activeVersionId = "skill-removal:${audit.scope.name}",
            operationType = com.ttxp.aisync.domain.SyncOperationType.DELETE,
            targetPath = audit.targetPath,
            expectedCentralHash = audit.expectedDirectoryHash,
            expectedTargetHash = audit.expectedDirectoryHash,
            stage = stage,
            backupPath = audit.backupPath,
            rollbackPath = null,
            stagingPath = null,
            actualTargetHash = null,
            errorMessage = audit.errorMessage ?: incompleteMessage,
            rollbackMetadataCaptured = false,
        )
        return SyncJobHistoryItem(job, listOf(operation))
    }

    /**
     * 将同一确认批次的用户级 Skill 同步审计投影为只读作业视图。
     *
     * 该视图不会获得项目同步的恢复或历史回滚资格；STARTED 仅提示人工核对。一个批次中任一记录
     * 未结束时批次为 RECOVERY_REQUIRED，其次任一失败则为 FAILED，全部成功才为 SUCCEEDED。
     */
    private fun toUserSkillHistoryItem(records: List<UserSkillSyncAuditRecord>): SyncJobHistoryItem {
        require(records.isNotEmpty()) { "用户级 Skill 同步审计批次不能为空" }
        val batchId = records.first().batchId
        require(records.all { record -> record.batchId == batchId }) { "用户级 Skill 同步审计批次身份不一致" }
        val jobStatus = when {
            records.any { it.status == UserSkillSyncAuditStatus.STARTED } -> SyncJobStatus.RECOVERY_REQUIRED
            records.any { it.status == UserSkillSyncAuditStatus.FAILED } -> SyncJobStatus.FAILED
            else -> SyncJobStatus.SUCCEEDED
        }
        val incompleteMessage = if (jobStatus == SyncJobStatus.RECOVERY_REQUIRED) {
            "用户级 Skill 同步审计未全部进入终态，请核对目标目录与备份目录。"
        } else {
            records.firstOrNull { it.errorMessage != null }?.errorMessage
        }
        val job = com.ttxp.aisync.domain.SyncJob(
            // 同一混合确认可同时包含用户级 Skill 和 MCP；作业投影 ID 必须带协议后缀，避免详情
            // LazyColumn 的稳定 key 冲突，batchId 仍保持原值用于一级聚合。
            id = "$batchId:user-skill",
            batchId = batchId,
            projectId = USER_ENVIRONMENT_ID,
            projectName = USER_ENVIRONMENT_NAME,
            planId = USER_SKILL_SYNC_PLAN_ID,
            status = jobStatus,
            createdAt = records.minOf(UserSkillSyncAuditRecord::createdAt),
            completedAt = records.mapNotNull(UserSkillSyncAuditRecord::completedAt).maxOrNull()
                .takeIf { jobStatus != SyncJobStatus.RECOVERY_REQUIRED },
            errorMessage = incompleteMessage,
            artifactType = com.ttxp.aisync.domain.ArtifactType.SKILL,
        )
        val operations = records.map { audit ->
            val stage = when (audit.status) {
                UserSkillSyncAuditStatus.STARTED -> SyncExecutionStage.RECOVERY_REQUIRED
                UserSkillSyncAuditStatus.SUCCEEDED ->
                    if (audit.operationType == com.ttxp.aisync.domain.SyncOperationType.NO_CHANGE) {
                        SyncExecutionStage.SKIPPED
                    } else {
                        SyncExecutionStage.SUCCEEDED
                    }
                UserSkillSyncAuditStatus.FAILED -> SyncExecutionStage.FAILED
            }
            SyncExecutionRecord(
                id = audit.id,
                jobId = job.id,
                subscriptionId = "user-skill-sync-audit:${audit.id}",
                artifactName = audit.skillName,
                activeVersionId = audit.activeVersionId,
                operationType = audit.operationType,
                targetPath = audit.targetPath,
                expectedCentralHash = audit.expectedCentralHash,
                expectedTargetHash = audit.expectedTargetHash,
                stage = stage,
                backupPath = audit.backupPath,
                rollbackPath = null,
                stagingPath = null,
                actualTargetHash = audit.actualTargetHash,
                errorMessage = audit.errorMessage,
                rollbackMetadataCaptured = false,
            )
        }
        return SyncJobHistoryItem(job, operations)
    }

    /**
     * 将同一确认批次的用户级 MCP 审计投影为只读作业视图。
     *
     * 投影不伪造项目订阅、文件 Hash 或恢复资格；MCP 配置可能携带 Literal 密钥，因此 Hash 字段只放
     * 固定安全占位，并在时间线中明确显示“未持久化”。STARTED 只要求人工核对目标与备份。
     */
    private fun toUserMcpHistoryItem(records: List<UserMcpSyncAuditRecord>): SyncJobHistoryItem {
        require(records.isNotEmpty()) { "用户级 MCP 同步审计批次不能为空" }
        val batchId = records.first().batchId
        require(records.all { record -> record.batchId == batchId }) { "用户级 MCP 同步审计批次身份不一致" }
        val jobStatus = when {
            records.any { it.status == UserMcpSyncAuditStatus.STARTED } -> SyncJobStatus.RECOVERY_REQUIRED
            records.any { it.status == UserMcpSyncAuditStatus.FAILED } -> SyncJobStatus.FAILED
            else -> SyncJobStatus.SUCCEEDED
        }
        val incompleteMessage = if (jobStatus == SyncJobStatus.RECOVERY_REQUIRED) {
            "用户级 MCP 同步审计未全部进入终态，请核对目标共享配置与备份目录。"
        } else {
            records.firstOrNull { it.errorMessage != null }?.errorMessage
        }
        val job = com.ttxp.aisync.domain.SyncJob(
            id = "$batchId:user-mcp",
            batchId = batchId,
            projectId = USER_ENVIRONMENT_ID,
            projectName = USER_ENVIRONMENT_NAME,
            planId = USER_MCP_SYNC_PLAN_ID,
            status = jobStatus,
            createdAt = records.minOf(UserMcpSyncAuditRecord::createdAt),
            completedAt = records.mapNotNull(UserMcpSyncAuditRecord::completedAt).maxOrNull()
                .takeIf { jobStatus != SyncJobStatus.RECOVERY_REQUIRED },
            errorMessage = incompleteMessage,
            artifactType = com.ttxp.aisync.domain.ArtifactType.MCP,
        )
        val operations = records.map { audit ->
            val stage = when (audit.status) {
                UserMcpSyncAuditStatus.STARTED -> SyncExecutionStage.RECOVERY_REQUIRED
                UserMcpSyncAuditStatus.SUCCEEDED ->
                    if (audit.operationType == com.ttxp.aisync.domain.SyncOperationType.NO_CHANGE) {
                        SyncExecutionStage.SKIPPED
                    } else {
                        SyncExecutionStage.SUCCEEDED
                    }
                UserMcpSyncAuditStatus.FAILED -> SyncExecutionStage.FAILED
            }
            SyncExecutionRecord(
                id = audit.id,
                jobId = job.id,
                subscriptionId = "user-mcp-sync-audit:${audit.id}",
                artifactName = audit.serverName,
                activeVersionId = audit.activeVersionId ?: "user-tool:${audit.sourceTool?.name ?: "unknown"}",
                operationType = audit.operationType,
                targetPath = audit.targetPath,
                expectedCentralHash = USER_MCP_HASH_NOT_PERSISTED,
                expectedTargetHash = null,
                stage = stage,
                backupPath = audit.backupPath,
                rollbackPath = null,
                stagingPath = null,
                actualTargetHash = null,
                errorMessage = audit.errorMessage,
                rollbackMetadataCaptured = false,
            )
        }
        return SyncJobHistoryItem(job, operations)
    }

    /**
     * 将用户级 Rule 批次投影到统一操作历史。
     *
     * Codex/Cursor 多文件协议仍显示一条“制品 × 工具”操作；备份目录可供人工浏览，但该投影不授予
     * 项目历史回滚能力。STARTED 只能显示 RECOVERY_REQUIRED，禁止根据主要正文 Hash 猜测辅助文件终态。
     */
    private fun toUserRuleHistoryItem(records: List<UserRuleSyncAuditRecord>): SyncJobHistoryItem {
        require(records.isNotEmpty()) { "用户级 Rule 同步审计批次不能为空" }
        val batchId = records.first().batchId
        require(records.all { it.batchId == batchId }) { "用户级 Rule 同步审计批次身份不一致" }
        val status = when {
            records.any { it.status == UserRuleSyncAuditStatus.STARTED } -> SyncJobStatus.RECOVERY_REQUIRED
            records.any { it.status == UserRuleSyncAuditStatus.FAILED } -> SyncJobStatus.FAILED
            else -> SyncJobStatus.SUCCEEDED
        }
        val job = com.ttxp.aisync.domain.SyncJob(
            id = "$batchId:user-rule",
            batchId = batchId,
            projectId = USER_ENVIRONMENT_ID,
            projectName = USER_ENVIRONMENT_NAME,
            planId = USER_RULE_SYNC_PLAN_ID,
            status = status,
            createdAt = records.minOf(UserRuleSyncAuditRecord::createdAt),
            completedAt = records.mapNotNull(UserRuleSyncAuditRecord::completedAt).maxOrNull()
                .takeIf { status != SyncJobStatus.RECOVERY_REQUIRED },
            errorMessage = if (status == SyncJobStatus.RECOVERY_REQUIRED) {
                "用户级 Rule 同步审计未全部进入终态，请核对目标协议文件与备份目录。"
            } else records.firstOrNull { it.errorMessage != null }?.errorMessage,
            artifactType = com.ttxp.aisync.domain.ArtifactType.RULE,
        )
        val operations = records.map { audit ->
            val stage = when (audit.status) {
                UserRuleSyncAuditStatus.STARTED -> SyncExecutionStage.RECOVERY_REQUIRED
                UserRuleSyncAuditStatus.SUCCEEDED -> if (
                    audit.operationType == com.ttxp.aisync.domain.SyncOperationType.NO_CHANGE
                ) SyncExecutionStage.SKIPPED else SyncExecutionStage.SUCCEEDED
                UserRuleSyncAuditStatus.FAILED -> SyncExecutionStage.FAILED
            }
            SyncExecutionRecord(
                id = audit.id,
                jobId = job.id,
                subscriptionId = "user-rule-sync-audit:${audit.id}",
                artifactName = audit.ruleName,
                activeVersionId = audit.activeVersionId,
                operationType = audit.operationType,
                targetPath = audit.targetPath,
                expectedCentralHash = audit.expectedCentralHash,
                expectedTargetHash = audit.expectedTargetHash,
                stage = stage,
                backupPath = audit.backupPath,
                rollbackPath = null,
                stagingPath = null,
                actualTargetHash = audit.actualTargetHash,
                errorMessage = audit.errorMessage,
                rollbackMetadataCaptured = false,
            )
        }
        return SyncJobHistoryItem(job, operations)
    }

    /** 把作业级和操作级持久化状态展开成统一日志条目，供 UI 按时间线排障。 */
    private fun toOperationLogs(item: SyncJobHistoryItem): List<OperationLogEntry> {
        val job = item.job
        // 独立移除审计复用只读作业视图，但不能在时间线标题中被误称为“同步”。受控 planId 仅用于
        // 展示分类，不参与恢复、路径计算或文件操作。
        val actionLabel = when {
            job.planId.startsWith("skill-removal:") -> "移除 Skill"
            job.planId.startsWith("mcp-removal:") -> "移除 MCP"
            job.planId == USER_SKILL_SYNC_PLAN_ID -> "同步用户级 Skill"
            job.planId == USER_MCP_SYNC_PLAN_ID -> "同步用户级 MCP"
            else -> "同步 ${job.artifactType.displayName}"
        }
        val start = OperationLogEntry(
            id = "${job.id}:start",
            timestamp = job.createdAt,
            artifactType = job.artifactType,
            projectName = job.projectName,
            artifactName = null,
            level = OperationLogLevel.INFO,
            title = "开始$actionLabel",
            message = "创建操作记录 ${job.id}，共 ${item.operations.size} 项。",
            targetPath = null,
            details = listOf("状态：${job.status.displayName}", "Plan：${job.planId}"),
        )
        val operations = item.operations.mapIndexed { index, record -> record.toOperationLog(job, index) }
        val finish = job.completedAt?.let { completedAt ->
            OperationLogEntry(
                id = "${job.id}:finish",
                timestamp = completedAt,
                artifactType = job.artifactType,
                projectName = job.projectName,
                artifactName = null,
                level = job.status.toLogLevel(),
                title = "结束$actionLabel",
                message = job.errorMessage ?: "作业结束：${job.status.displayName}",
                targetPath = null,
                details = listOf("最终状态：${job.status.displayName}"),
            )
        }
        return (listOf(start) + operations + listOfNotNull(finish))
            .sortedWith(compareByDescending<OperationLogEntry> { it.timestamp }.thenBy { it.id })
    }

    /** 单条操作日志使用作业创建时间作为近似时间；阶段顺序由 details 保留，避免新增双写事件表。 */
    private fun SyncExecutionRecord.toOperationLog(
        job: com.ttxp.aisync.domain.SyncJob,
        index: Int,
    ): OperationLogEntry {
        val details = buildList {
            add("操作：$operationType")
            add("阶段：$stage")
            if (subscriptionId.startsWith("user-mcp-sync-audit:")) {
                add("Hash：未持久化（用户级 MCP 密钥安全）")
            } else {
                add("中央 Hash：${expectedCentralHash.take(HASH_PREFIX_LENGTH)}")
            }
            expectedTargetHash?.let { add("预期目标 Hash：${it.take(HASH_PREFIX_LENGTH)}") }
            actualTargetHash?.let { add("实际目标 Hash：${it.take(HASH_PREFIX_LENGTH)}") }
            expectedContainerHash?.let { add("预期容器 Hash：${it.take(HASH_PREFIX_LENGTH)}") }
            actualContainerHash?.let { add("实际容器 Hash：${it.take(HASH_PREFIX_LENGTH)}") }
            backupPath?.let { add("备份：$it") }
            stagingPath?.let { add("Staging：$it") }
            rollbackPath?.let { add("Rollback：$it") }
            manifestPath?.let { add("Manifest：$it") }
            manifestStagingPath?.let { add("Manifest Staging：$it") }
            manifestRollbackPath?.let { add("Manifest Rollback：$it") }
        }
        return OperationLogEntry(
            id = id,
            timestamp = job.createdAt.plusMillis(index.toLong() + 1L),
            artifactType = job.artifactType,
            projectName = job.projectName,
            artifactName = artifactName,
            level = stage.toLogLevel(errorMessage),
            title = "$artifactName · $operationType · $stage",
            message = errorMessage ?: stage.toUserMessage(job.artifactType.displayName),
            targetPath = targetPath,
            details = details,
        )
    }

    /**
     * 运行三类既有中断恢复器并返回终态汇总。
     *
     * 此方法可能恢复上次异常退出留下的项目文件，必须由用户在确认弹窗中主动触发，并在 IO 线程串行
     * 调用；不得与正在执行的同步并发。每个协议独立捕获顶层异常，某一协议初始化失败不会阻止其它
     * 协议检查，但错误会进入 [RecoveryRunSummary.messages]。
     */
    fun runSafeRecovery(): RecoveryRunSummary {
        val messages = mutableListOf<String>()
        val results = mutableListOf<SyncExecutionResult>()
        listOf(
            "Skill" to { skillExecutionService.recoverInterruptedJobs() },
            "MCP" to { mcpExecutionService.recoverInterruptedJobs() },
            "Rule" to { ruleExecutionService.recoverInterruptedJobs() },
        ).forEach { (label, recover) ->
            runCatching(recover).onSuccess { recovered ->
                results += recovered
                if (recovered.isNotEmpty()) messages += "$label 检查 ${recovered.size} 个中断作业。"
            }.onFailure { error ->
                messages += "$label 恢复检查失败：${error.message?.take(MAX_SAFE_ERROR_LENGTH) ?: "未知错误"}"
            }
        }
        val manualCount = executionRepository.listAttentionJobs(MAX_JOB_LIMIT)
            .count { it.status == SyncJobStatus.RECOVERY_REQUIRED } + loadUserAuditAttention().size
        if (results.isEmpty() && messages.isEmpty()) messages += "没有发现可自动处理的中断作业。"
        if (manualCount > 0) messages += "仍有 $manualCount 个作业需要人工恢复，请保留现场并查看操作明细。"
        return RecoveryRunSummary(
            inspectedInterruptedJobs = results.size,
            recoveredSucceeded = results.count { it.job.status == SyncJobStatus.SUCCEEDED },
            recoveredRolledBack = results.count { it.job.status == SyncJobStatus.ROLLED_BACK },
            stillRequiresManualRecovery = manualCount,
            messages = messages,
        )
    }

    /**
     * 打开应用数据根目录；目录尚不存在时只创建应用自己的 `~/.ai-sync-tool`，不接触项目目录。
     *
     * @return 已交给系统文件管理器的绝对目录。
     */
    fun openDataDirectory(): Path = openApplicationDirectory(AppPaths.dataDirectory())

    /**
     * 打开持久化同步备份目录；没有执行过同步时会创建空目录，便于用户确认约定位置。
     *
     * @return 已交给系统文件管理器的绝对目录。
     */
    fun openBackupsDirectory(): Path = openApplicationDirectory(AppPaths.backupsDirectory())

    /**
     * 打开设置页预定义的只读诊断位置。
     *
     * 文件型位置打开父目录；目录型位置不存在时向上查找最近的已存在目录。该方法不创建、不移动、
     * 不删除任何文件，也不读取目录内容或 SecretRef 密文。
     *
     * @param location 封闭枚举中的诊断位置，不接受任意路径。
     * @return 精确目标、实际打开目录及目标存在性。
     * @throws IllegalStateException 找不到任何可打开祖先或桌面环境不支持打开文件夹时抛出。
     */
    fun openDiagnosticStorageLocation(location: DiagnosticStorageLocation): DiagnosticStorageOpenResult {
        val requestedPath = when (location) {
            DiagnosticStorageLocation.DATA_DIRECTORY -> AppPaths.dataDirectory()
            DiagnosticStorageLocation.STARTUP_SETTINGS_FILE -> ApplicationSettingsStore.defaultSettingsFile()
            DiagnosticStorageLocation.DATABASE_FILE -> AppPaths.databasePath()
            DiagnosticStorageLocation.SKILL_WORKING_DIRECTORY -> AppPaths.skillWorkingDirectory()
            DiagnosticStorageLocation.REGISTRY_HISTORY_DIRECTORY -> AppPaths.registryHistoryDirectory()
            DiagnosticStorageLocation.REGISTRY_TRASH_DIRECTORY -> AppPaths.registryTrashDirectory()
            DiagnosticStorageLocation.BACKUPS_DIRECTORY -> AppPaths.backupsDirectory()
            DiagnosticStorageLocation.USER_RULE_STATE_DIRECTORY -> AppPaths.userRuleStateDirectory()
            DiagnosticStorageLocation.PROJECT_RULE_STATE_DIRECTORY -> AppPaths.projectRuleStateDirectory()
        }.toAbsolutePath().normalize()
        val requestedExists = Files.exists(requestedPath)
        val preferredDirectory = when (location) {
            DiagnosticStorageLocation.STARTUP_SETTINGS_FILE,
            DiagnosticStorageLocation.DATABASE_FILE ->
                requireNotNull(requestedPath.parent) { "诊断文件没有父目录：$requestedPath" }

            else -> requestedPath
        }
        val existingDirectory = nearestExistingDiagnosticDirectory(preferredDirectory)
        return DiagnosticStorageOpenResult(
            requestedPath = requestedPath,
            openedDirectory = folderOpener.openFolderFor(existingDirectory),
            requestedPathExists = requestedExists,
        )
    }

    /**
     * 打开精确操作批次的统一备份目录。
     *
     * Skill/MCP 移除审计都以自身 ID 作为统一备份批次 ID；查询命中时重新验证记录的 before
     * 目录/文件严格位于应用备份根且确实存在，再交给文件管理器。普通同步批次仍使用既有布局计算，
     * 任何分支都不会把用户输入或被篡改的数据库路径直接作为可打开目录。
     */
    fun openBatchBackupDirectory(batchId: String): Path {
        val userRuleSyncBackups = userRuleSyncAuditRepository.listByBatchId(batchId)
            .mapNotNull(UserRuleSyncAuditRecord::backupPath)
        if (userRuleSyncBackups.isNotEmpty()) {
            val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
            userRuleSyncBackups.forEach { backup -> validateSkillRemovalBackupDirectory(batchDirectory, backup) }
            require(Files.isDirectory(batchDirectory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "用户级 Rule 同步备份批次目录不存在：$batchDirectory"
            }
            return folderOpener.openFolderFor(batchDirectory)
        }
        val userMcpSyncRecords = userMcpSyncAuditRepository.listByBatchId(batchId)
        val userMcpSyncBackups = userMcpSyncRecords.mapNotNull(UserMcpSyncAuditRecord::backupPath)
        if (userMcpSyncBackups.isNotEmpty()) {
            val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
            userMcpSyncBackups.forEach { backup -> validateMcpRemovalBackupFile(batchDirectory, backup) }
            require(Files.isDirectory(batchDirectory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "用户级 MCP 同步备份批次目录不存在：$batchDirectory"
            }
            return folderOpener.openFolderFor(batchDirectory)
        }
        val userSkillSyncRecords = userSkillSyncAuditRepository.listByBatchId(batchId)
        val userSkillSyncBackups = userSkillSyncRecords.mapNotNull(UserSkillSyncAuditRecord::backupPath)
        if (userSkillSyncBackups.isNotEmpty()) {
            val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
            userSkillSyncBackups.forEach { backup -> validateSkillRemovalBackupDirectory(batchDirectory, backup) }
            require(Files.isDirectory(batchDirectory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "用户级 Skill 同步备份批次目录不存在：$batchDirectory"
            }
            return folderOpener.openFolderFor(batchDirectory)
        }
        val skillRemoval = skillRemovalAuditRepository.findById(batchId)
        if (skillRemoval != null) {
            val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
            validateSkillRemovalBackupDirectory(batchDirectory, skillRemoval.backupPath)
            require(Files.isDirectory(batchDirectory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "Skill 移除统一备份批次目录不存在：$batchDirectory"
            }
            return folderOpener.openFolderFor(batchDirectory)
        }
        val removal = mcpRemovalAuditRepository.findById(batchId)
            ?: return historyRollbackService.openBatchBackupDirectory(batchId)
        val batchDirectory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
        validateMcpRemovalBackupFile(batchDirectory, removal.backupPath)
        require(Files.isDirectory(batchDirectory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            "MCP 移除统一备份批次目录不存在：$batchDirectory"
        }
        return folderOpener.openFolderFor(batchDirectory)
    }

    /**
     * 从操作日志撤销一个完整成功批次。文件恢复按 Skill/MCP/Rule 协议隔离并复核实时 Hash，
     * 不提供绕过校验的强制覆盖参数。
     */
    fun rollbackBatch(batchId: String): com.ttxp.aisync.domain.OperationRollbackResult =
        historyRollbackService.rollbackBatch(batchId)

    /** 创建并打开精确的应用目录；调用方不得传入项目路径或任意用户输入。 */
    private fun openApplicationDirectory(path: Path): Path {
        Files.createDirectories(path)
        return folderOpener.openFolderFor(path)
    }

    companion object {
        private const val DEFAULT_HISTORY_LIMIT = 100
        private const val MAX_JOB_LIMIT = 100
        private const val MAX_SAFE_ERROR_LENGTH = 500
        private const val HASH_PREFIX_LENGTH = 16

        /** 使用应用根已经持有的三类执行器和当前用户数据库构造诊断服务。 */
        fun createDefault(
            skillExecutionService: SyncExecutionService,
            mcpExecutionService: McpSyncExecutionService,
            ruleExecutionService: RuleSyncExecutionService,
        ): OperationsDashboardService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val executions = SqliteSyncExecutionRepository(database)
            return OperationsDashboardService(
                executionRepository = executions,
                skillExecutionService = skillExecutionService,
                mcpExecutionService = mcpExecutionService,
                ruleExecutionService = ruleExecutionService,
                historyRollbackService = OperationHistoryRollbackService(
                    executionRepository = executions,
                    projectRepository = com.ttxp.aisync.infrastructure.database.SqliteProjectRepository(database),
                ),
                mcpRemovalAuditRepository = SqliteMcpRemovalAuditRepository(database),
                skillRemovalAuditRepository = SqliteSkillRemovalAuditRepository(database),
                userSkillSyncAuditRepository = SqliteUserSkillSyncAuditRepository(database),
                userMcpSyncAuditRepository = SqliteUserMcpSyncAuditRepository(database),
                userRuleSyncAuditRepository = SqliteUserRuleSyncAuditRepository(database),
            )
        }

        /** 用户级审计只读投影使用的稳定展示身份，不会写入项目表或同步订阅。 */
        private const val USER_ENVIRONMENT_ID = "current-user-environment"
        private const val USER_ENVIRONMENT_NAME = "当前用户环境"
        private const val USER_SKILL_SYNC_PLAN_ID = "user-skill-sync"
        private const val USER_MCP_SYNC_PLAN_ID = "user-mcp-sync"
        private const val USER_RULE_SYNC_PLAN_ID = "user-rule-sync"
        private const val USER_MCP_HASH_NOT_PERSISTED = "not-persisted-for-secret-safety"
    }
}

/**
 * 验证 Skill 移除记录中的 before 目录严格位于对应应用备份批次内。
 *
 * 先检查规范路径边界和目录形态，再比较真实路径，拒绝数据库篡改或目录链接把“打开备份”跳转到
 * 任意项目/用户位置。方法只读，不创建、移动或恢复目录。
 */
internal fun validateSkillRemovalBackupDirectory(trustedBackupDirectory: Path, recordedBackupPath: Path?): Path {
    val backup = requireNotNull(recordedBackupPath) { "该 Skill 移除记录没有可打开的备份目录。" }
        .toAbsolutePath()
        .normalize()
    val trustedRoot = trustedBackupDirectory.toAbsolutePath().normalize()
    require(backup.startsWith(trustedRoot) && backup != trustedRoot) { "Skill 移除备份路径越过应用备份目录。" }
    require(Files.isDirectory(backup, java.nio.file.LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(backup)) {
        "Skill 移除备份不存在或不是普通目录：$backup"
    }
    val realRoot = trustedRoot.toRealPath()
    val realBackup = backup.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS)
    require(realBackup.startsWith(realRoot)) { "Skill 移除备份真实路径越过应用备份目录。" }
    return backup
}

/**
 * 重新验证 MCP 移除审计中的 before 文件确实位于调用方指定的受信备份目录。
 *
 * 生产调用传入该审计 ID 对应的统一批次目录。先做规范路径边界检查，再拒绝最终路径符号链接并比较
 * 真实路径，防止数据库被篡改后通过目录内链接跳转到任意位置；方法不创建或修改任何文件。
 */
internal fun validateMcpRemovalBackupFile(trustedBackupDirectory: Path, recordedBackupPath: Path?): Path {
    val backup = requireNotNull(recordedBackupPath) { "该 MCP 移除记录没有可打开的备份文件。" }
        .toAbsolutePath()
        .normalize()
    val trustedRoot = trustedBackupDirectory.toAbsolutePath().normalize()
    require(backup.startsWith(trustedRoot) && backup != trustedRoot) { "MCP 移除备份路径越过应用备份目录。" }
    require(Files.isRegularFile(backup, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        "MCP 移除备份文件不存在或不是普通文件：$backup"
    }
    val realRoot = trustedRoot.toRealPath()
    val realBackup = backup.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS)
    require(realBackup.startsWith(realRoot)) { "MCP 移除备份真实路径越过应用备份目录。" }
    return backup
}

/**
 * 从期望目录向上查找最近的已存在目录。
 *
 * 只读设置页可能展示尚未按需创建的 `.history`、`.trash` 或 `backups`。打开按钮不能为了
 * 提升成功率创建这些目录，因此统一回退到已有祖先；方法只调用存在性检查，没有文件系统副作用。
 *
 * @param preferredDirectory 用户期望打开的目录或文件型位置的父目录。
 * @return 规范化绝对路径链中第一个已存在的目录。
 * @throws IllegalStateException 整条祖先链都没有可打开目录时抛出。
 */
internal fun nearestExistingDiagnosticDirectory(preferredDirectory: Path): Path {
    val normalized = preferredDirectory.toAbsolutePath().normalize()
    return generateSequence(normalized) { candidate -> candidate.parent }
        .firstOrNull { candidate -> Files.isDirectory(candidate) }
        ?: error("找不到可打开的诊断目录：$normalized")
}

/** 作业状态到日志级别的只读映射。 */
private fun SyncJobStatus.toLogLevel(): OperationLogLevel = when (this) {
    SyncJobStatus.SUCCEEDED -> OperationLogLevel.SUCCESS
    SyncJobStatus.FAILED, SyncJobStatus.RECOVERY_REQUIRED -> OperationLogLevel.ERROR
    SyncJobStatus.ROLLED_BACK, SyncJobStatus.REVERTED -> OperationLogLevel.WARNING
    SyncJobStatus.PREPARING, SyncJobStatus.APPLYING, SyncJobStatus.ROLLING_BACK, SyncJobStatus.REVERTING -> OperationLogLevel.INFO
}

/** 操作阶段到日志级别的只读映射。 */
private fun SyncExecutionStage.toLogLevel(errorMessage: String?): OperationLogLevel = when {
    errorMessage != null -> OperationLogLevel.ERROR
    this == SyncExecutionStage.SUCCEEDED || this == SyncExecutionStage.TOOL_VALIDATED -> OperationLogLevel.SUCCESS
    this == SyncExecutionStage.FAILED || this == SyncExecutionStage.RECOVERY_REQUIRED -> OperationLogLevel.ERROR
    name.contains("ROLL") -> OperationLogLevel.WARNING
    this == SyncExecutionStage.REVERTING || this == SyncExecutionStage.REVERTED -> OperationLogLevel.WARNING
    else -> OperationLogLevel.INFO
}

/** 阶段的人类可读说明。 */
private fun SyncExecutionStage.toUserMessage(artifactTypeName: String): String = when (this) {
    SyncExecutionStage.PREPARING -> "$artifactTypeName 操作已创建，等待执行。"
    SyncExecutionStage.BACKED_UP -> "旧目标已备份。"
    SyncExecutionStage.STAGING_READY -> "新目标已写入 staging 并完成预校验。"
    SyncExecutionStage.TARGET_MOVED -> "旧目标已移动到 rollback 位置。"
    SyncExecutionStage.NEW_TARGET_INSTALLED -> "新目标已安装，等待写后校验。"
    SyncExecutionStage.MANIFEST_MOVED -> "Rule manifest 已移动到 rollback 位置。"
    SyncExecutionStage.MANIFEST_INSTALLED -> "Rule manifest 已安装。"
    SyncExecutionStage.VERIFIED -> "写后解析和 Hash 校验通过。"
    SyncExecutionStage.TOOL_VALIDATED -> "目标工具只读验证通过。"
    SyncExecutionStage.SUCCEEDED -> "操作成功。"
    SyncExecutionStage.ROLLING_BACK -> "正在回滚。"
    SyncExecutionStage.ROLLED_BACK -> "已回滚到执行前状态。"
    SyncExecutionStage.REVERTING -> "正在按历史备份撤销。"
    SyncExecutionStage.REVERTED -> "已由用户从操作日志撤销。"
    SyncExecutionStage.FAILED -> "操作失败。"
    SyncExecutionStage.RECOVERY_REQUIRED -> "需要人工恢复。"
    SyncExecutionStage.SKIPPED -> "无需写入，已跳过。"
}
