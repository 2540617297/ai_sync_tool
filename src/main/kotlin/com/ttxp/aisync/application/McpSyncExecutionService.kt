package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncExecutionResult
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationWriteRequest
import com.ttxp.aisync.infrastructure.McpConfigurationWriteResult
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.McpWriteRecoveryPaths
import com.ttxp.aisync.infrastructure.McpWriteStageObserver
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.SyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.SyncExecutionRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant

/**
 * 执行一份已经预览并确认的项目级 MCP 同步计划。
 *
 * 多个 MCP Server 可能共享同一个 JSON/TOML 文件，因此本服务按计划顺序局部写入，并保存每一步
 * 的独立备份。任一步或最终基线事务失败时，按相反顺序补偿恢复，最终只有全部应用内写入验证成功
 * 才提交同项目的全部 [SyncBaseline]。V7 日志按 MCP 类型记录逐阶段恢复路径，启动时可完成已提交
 * 结果或倒序恢复旧配置。CLI 只在 [McpSyncExecutionApproval.validateWithCli] 为 true 时作为附加强
 * 验收；调用方不得并发执行同一项目，桌面 UI 通过忙碌状态串行调度项目计划。
 */
class McpSyncExecutionService(
    private val planningService: McpSyncPlanningService,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val executionRepository: SyncExecutionRepository,
    private val writer: McpSafeConfigurationWriter = McpSafeConfigurationWriter(),
    private val codec: McpCanonicalCodec = McpCanonicalCodec(),
    private val parser: McpConfigurationParser = McpConfigurationParser(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val toolValidator: McpPostWriteValidator = McpToolValidationService(),
    private val secretRefInspector: McpSecretRefInspector = McpSecretRefInspector(),
) {
    /**
     * 执行 Codex/Cursor/Claude Code MCP 计划。
     *
     * @param plan 用户刚预览的计划；写入前会重新生成并逐项比对，旧计划不能作为授权凭证。
     * @param approval 只允许精确授权当前计划中的 UNMANAGED Server 接管；其它冲突始终阻断。
     * @param batchId 上层一次确认操作的稳定批次 ID；null 表示独立执行并以新作业 ID 建立批次。
     * @return 成功写入结果和一次性提交的基线；NO_CHANGE 操作没有写入结果但会校正基线。默认不包含
     * CLI 验收结果，只有 [McpSyncExecutionApproval.validateWithCli] 为 true 且发生写入时才填充。
     * @throws IllegalArgumentException 计划包含缺失 SecretRef、未授权冲突、重复 Server 或非法授权时抛出。
     * @throws StaleSyncPlanException 订阅、Revision、目标 Server 或共享文件在预览后变化时抛出。
     * @throws IllegalStateException 写入、校验、基线提交或补偿回滚失败时抛出。
     */
    fun execute(
        plan: McpSyncPlan,
        approval: McpSyncExecutionApproval = McpSyncExecutionApproval(),
        batchId: String? = null,
    ): McpSyncExecutionResult {
        // 作业头和全部操作必须先事务落库；即使授权或二次预检失败，也留下可解释的 FAILED 审计记录。
        // 混合同步由上层传入一次确认共用的批次 ID；独立调用保持一作业一批次。
        val job = executionRepository.createMcpJob(plan, batchId)
        val recordsBySubscription = executionRepository.loadJob(job.id).second
            .associateBy(SyncExecutionRecord::subscriptionId)
        val applied = mutableListOf<AppliedMcpWrite>()
        val baselines = mutableListOf<SyncBaseline>()
        val validationResults = mutableListOf<McpToolValidationResult>()
        var baselinesCommitted = false
        // 每个共享文件从预览 Hash 开始，仅在本执行器成功安装后推进到新 Hash。若外部进程在两次
        // Server 更新之间修改文件，下一次 writer 复核会失败，不能把外部变化当成新的可信起点。
        val expectedFileHashes = plan.operations.groupBy(McpSyncPlanOperation::targetPath).mapValues { (_, operations) ->
            val hashes = operations.map(McpSyncPlanOperation::targetFileHash).distinct()
            require(hashes.size == 1) { "同一 MCP 共享文件的预览 Hash 不一致" }
            hashes.single()
        }.toMutableMap()
        try {
            val contexts = preflight(plan, approval)
            executionRepository.updateJob(job.id, SyncJobStatus.APPLYING)
            plan.operations.forEach { operation ->
                val context = contexts.getValue(operation.subscriptionId)
                val record = recordsBySubscription.getValue(operation.subscriptionId)
                if (operation.operationType == SyncOperationType.NO_CHANGE) {
                    val targetHash = requireNotNull(operation.targetServerHash) {
                        "NO_CHANGE MCP 操作缺少目标 Server Hash：${operation.artifactName}"
                    }
                    baselines += operation.toBaseline(targetHash)
                    executionRepository.updateOperation(record.id, SyncExecutionStage.SKIPPED)
                    return@forEach
                }

                val centralServer = codec.decode(Files.readAllBytes(context.centralStoragePath.resolve("mcp.json")))
                val trustedContainerHash = expectedFileHashes.getValue(operation.targetPath)
                val writeResult = writer.update(
                    McpConfigurationWriteRequest(
                        projectRoot = context.projectRoot,
                        tool = operation.targetTool,
                        targetPath = operation.targetPath,
                        server = centralServer,
                        // 同一个项目内前一个 Server 成功后才推进此可信 Hash；外部并发变化无法进入该值。
                        expectedFileHash = trustedContainerHash,
                        expectedServerHash = operation.targetServerHash,
                        backupBatchId = job.batchId,
                        backupJobId = job.id,
                        backupOperationId = record.id,
                        backupProjectName = job.projectName,
                    ),
                    JournalMcpWriteObserver(executionRepository, record, trustedContainerHash),
                )
                applied += AppliedMcpWrite(context, writeResult, record)
                expectedFileHashes[operation.targetPath] = writeResult.installedFileHash
                baselines += operation.toBaseline(writeResult.installedServerHash)
            }

            // 多个 Server 共享同一文件时，前序记录最初保存的是中间版本文件 Hash。全部局部写入完成后
            // 统一推进为最终容器 Hash，启动恢复才能在基线已提交场景验证同一份最终文件。
            applied.forEach { state ->
                executionRepository.updateOperation(
                    state.record.id,
                    SyncExecutionStage.VERIFIED,
                    actualTargetHash = state.result.installedServerHash,
                    actualContainerHash = expectedFileHashes.getValue(state.result.targetPath),
                )
            }
            if (approval.validateWithCli) {
                // CLI 验收依赖本机登录、项目信任和网络状态，默认不作为“写入配置文件”的成功条件。
                // 用户显式勾选后才恢复旧的强验收语义：任何非 VALID 都在基线提交前失败并倒序回滚。
                applied.forEach { state ->
                    val validation = toolValidator.validate(
                        state.context.subscription.targetTool,
                        state.context.projectRoot,
                        state.record.artifactName,
                    )
                    validationResults += validation
                    if (validation.status != McpToolValidationStatus.VALID) {
                        throw McpToolValidationException(
                            state.record.artifactName,
                            validation.status,
                            validation.message,
                        )
                    }
                    executionRepository.updateOperation(state.record.id, SyncExecutionStage.TOOL_VALIDATED)
                }
            }
            // 与 Skill 一致：只有所有文件都已通过写后解析和 Hash 校验，才允许一次事务提交项目基线。
            subscriptionRepository.saveBaselines(baselines)
            baselinesCommitted = true
            applied.forEach { executionRepository.updateOperation(it.record.id, SyncExecutionStage.SUCCEEDED) }
            executionRepository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            return McpSyncExecutionResult(
                plan.projectId,
                applied.map(AppliedMcpWrite::result),
                baselines.toList(),
                validationResults.toList(),
            )
        } catch (error: Exception) {
            if (baselinesCommitted) {
                // 新文件与新基线已同时成立，不能因最后的审计状态更新失败反向恢复文件，否则基线会
                // 指向不存在的版本。保留现场并交给启动恢复完成日志收尾。
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.RECOVERY_REQUIRED,
                        "MCP 文件与基线已提交，但作业日志未能完成：${error.message}",
                        completed = true,
                    )
                }.onFailure(error::addSuppressed)
                throw error
            }
            if (applied.isNotEmpty()) executionRepository.updateJob(job.id, SyncJobStatus.ROLLING_BACK, error.message)
            val rollbackFailures = applied.asReversed().mapNotNull { state ->
                runCatching {
                    executionRepository.updateOperation(state.record.id, SyncExecutionStage.ROLLING_BACK)
                    writer.restore(state.context.projectRoot, state.result)
                    executionRepository.updateOperation(state.record.id, SyncExecutionStage.ROLLED_BACK)
                }.exceptionOrNull()
            }
            if (rollbackFailures.isNotEmpty()) {
                rollbackFailures.forEach(error::addSuppressed)
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.RECOVERY_REQUIRED,
                        "MCP 同步失败且自动回滚未完成",
                        completed = true,
                    )
                }.onFailure(error::addSuppressed)
                throw IllegalStateException("MCP 项目同步失败且有 ${rollbackFailures.size} 条配置未能自动恢复，持久化备份已保留。", error)
            }
            executionRepository.updateJob(
                job.id,
                if (applied.isEmpty()) SyncJobStatus.FAILED else SyncJobStatus.ROLLED_BACK,
                error.message,
                completed = true,
            )
            throw error
        }
    }

    /**
     * 恢复 V7 中所有未进入终态的 MCP 作业。
     *
     * 只有 `artifact_type=MCP` 的作业会被领取。若新文件、Server Hash 和新基线均已提交，则完成
     * 成功日志；否则按操作相反顺序恢复各自执行前的共享文件。任何 Hash、路径或订阅无法证明安全
     * 时标记 RECOVERY_REQUIRED 并保留现场，不猜测覆盖。
     */
    fun recoverInterruptedJobs(): List<SyncExecutionResult> = executionRepository
        .listInterruptedJobs(ArtifactType.MCP)
        .map { (job, records) ->
            runCatching { recoverInterruptedJob(job.id, job.projectId, records) }
                .onFailure { error ->
                    runCatching {
                        executionRepository.updateJob(
                            job.id,
                            SyncJobStatus.RECOVERY_REQUIRED,
                            "MCP 启动恢复失败：${error.message}",
                            completed = true,
                        )
                    }.onFailure(error::addSuppressed)
                }
            val (updatedJob, updatedRecords) = executionRepository.loadJob(job.id)
            SyncExecutionResult(updatedJob, updatedRecords)
        }

    /**
     * 返回最近 MCP 作业供管理 UI 展示验证或恢复状态。
     *
     * @param limit 最大返回数量，必须为正数。
     * @return 仅包含 `artifact_type=MCP` 的作业，按仓储默认时间倒序。
     */
    fun listRecentJobs(limit: Int = 20) = executionRepository.listRecentJobs(limit)
        .filter { it.artifactType == ArtifactType.MCP }

    /** 判断是完成已提交结果还是倒序恢复旧文件，并推进作业终态。 */
    private fun recoverInterruptedJob(
        jobId: String,
        projectId: String,
        records: List<SyncExecutionRecord>,
    ) {
        val contexts = subscriptionRepository.loadPlanningContexts(projectId)
            .filter { it.artifactType == ArtifactType.MCP }
            .associateBy { it.subscription.id }
        require(records.all { it.subscriptionId in contexts }) {
            "MCP 中断作业的项目或订阅已不存在，无法证明恢复边界"
        }
        if (canFinalizeCommittedMcp(records, contexts)) {
            records.forEach { record ->
                val context = contexts.getValue(record.subscriptionId)
                cleanupRecoveryPaths(record, context.projectRoot)
                executionRepository.updateOperation(
                    record.id,
                    if (record.stage == SyncExecutionStage.SKIPPED) SyncExecutionStage.SKIPPED else SyncExecutionStage.SUCCEEDED,
                    actualTargetHash = record.actualTargetHash,
                    actualContainerHash = record.actualContainerHash,
                )
            }
            executionRepository.updateJob(jobId, SyncJobStatus.SUCCEEDED, completed = true)
            return
        }

        executionRepository.updateJob(jobId, SyncJobStatus.ROLLING_BACK, "检测到 MCP 同步异常中断，正在恢复旧配置。")
        records.asReversed().forEach { record ->
            if (record.stage == SyncExecutionStage.SKIPPED) return@forEach
            recoverInterruptedOperation(record, contexts.getValue(record.subscriptionId))
        }
        executionRepository.updateJob(jobId, SyncJobStatus.ROLLED_BACK, "MCP 中断作业已恢复旧配置。", completed = true)
    }

    /**
     * 新文件与基线均已提交是唯一允许保留新版本的分支；共享文件和单 Server Hash 必须同时吻合。
     */
    private fun canFinalizeCommittedMcp(
        records: List<SyncExecutionRecord>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ): Boolean = records.all { record ->
        if (record.stage == SyncExecutionStage.SKIPPED) {
            true
        } else if (record.stage !in setOf(
                SyncExecutionStage.VERIFIED,
                SyncExecutionStage.TOOL_VALIDATED,
                SyncExecutionStage.SUCCEEDED,
            )
        ) {
            false
        } else {
            val context = contexts.getValue(record.subscriptionId)
            val baseline = context.baseline
            val containerHash = record.actualContainerHash
            val serverHash = record.actualTargetHash
            if (containerHash == null || serverHash == null) return@all false
            baseline?.artifactVersionId == record.activeVersionId &&
                baseline.centralHash == record.expectedCentralHash &&
                baseline.targetHash == serverHash &&
                Files.isRegularFile(record.targetPath, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hash(record.targetPath) }.getOrNull() == containerHash &&
                runCatching { currentServerHash(context, record) }.getOrNull() == serverHash
        }
    }

    /** 按单条日志恢复操作执行前的整个共享文件；同一文件多 Server 会通过倒序逐级还原。 */
    private fun recoverInterruptedOperation(
        record: SyncExecutionRecord,
        context: SubscriptionPlanningContext,
    ) {
        safeFiles.validateTarget(context.projectRoot, record.targetPath)
        executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLING_BACK)
        val target = record.targetPath.toAbsolutePath().normalize()
        val oldHash = record.expectedContainerHash
        val newHash = record.actualContainerHash
        val currentHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hash(target) else null

        if (oldHash == null) {
            // CREATE 中断：只有目标仍等于本次 staging Hash 时才允许删除；用户后续修改必须保留现场。
            if (currentHash != null) {
                require(newHash != null && currentHash == newHash) { "CREATE 后目标已被外部修改，拒绝自动删除" }
                safeFiles.deleteCreatedPath(target, context.projectRoot)
            }
            safeFiles.deleteEmptyParents(target.parent, context.projectRoot)
            cleanupRecoveryPaths(record, context.projectRoot)
            executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
            return
        } else if (currentHash != oldHash) {
            // 当前只能是“目标已被移走”或“仍是本次安装的新文件”；其它 Hash 表示恢复前发生外部修改。
            require(currentHash == null || (newHash != null && currentHash == newHash)) {
                "MCP 中断目标 Hash 不属于旧版本或本次安装版本，拒绝覆盖"
            }
            restoreOldContainer(record, context.projectRoot, oldHash, newHash, currentHash)
        }

        require(fileHasher.hash(target) == oldHash) { "MCP 中断恢复后旧共享文件 Hash 不一致" }
        cleanupRecoveryPaths(record, context.projectRoot)
        executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
    }

    /** 优先使用同盘 rollback；不存在时使用已校验的持久化 backup 重建旧目标。 */
    private fun restoreOldContainer(
        record: SyncExecutionRecord,
        projectRoot: Path,
        oldHash: String,
        newHash: String?,
        currentHash: String?,
    ) {
        val target = record.targetPath.toAbsolutePath().normalize()
        val rollback = record.rollbackPath?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
        if (rollback != null && fileHasher.hash(rollback) == oldHash) {
            if (currentHash != null) safeFiles.deleteCreatedPath(target, projectRoot)
            mover.move(rollback, target)
            return
        }
        val backup = record.backupPath?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
            ?: error("MCP 中断恢复缺少有效 rollback 和持久化 backup")
        require(fileHasher.hash(backup) == oldHash) { "MCP 持久化备份 Hash 与执行前共享文件不一致" }
        if (currentHash != null) {
            require(newHash != null) { "缺少本次安装共享文件 Hash，无法安全使用备份覆盖" }
            writer.restore(
                projectRoot,
                McpConfigurationWriteResult(target, backup, oldHash, newHash, record.actualTargetHash.orEmpty()),
            )
        } else {
            val staging = target.resolveSibling(".${target.fileName}.ai-sync-recovery-${java.util.UUID.randomUUID()}")
            safeFiles.copyTree(backup, staging)
            try {
                mover.move(staging, target)
            } finally {
                if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            }
        }
    }

    /** 删除已经不再需要的项目内 staging/rollback；持久化 backup 始终保留。 */
    private fun cleanupRecoveryPaths(record: SyncExecutionRecord, projectRoot: Path) {
        listOfNotNull(record.stagingPath, record.rollbackPath).forEach { path ->
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(path, projectRoot)
        }
    }

    /** 实时解析目标共享文件并计算日志所指 Server Hash。 */
    private fun currentServerHash(context: SubscriptionPlanningContext, record: SyncExecutionRecord): String {
        val server = parser.parse(context.subscription.targetTool, record.targetPath).document.servers
            .firstOrNull { it.name == record.artifactName }
            ?: error("目标配置缺少 MCP Server：${record.artifactName}")
        return codec.encode(server).contentHash
    }

    /**
     * 在任何写入前重新生成计划，并校验状态、授权、Revision、Server Hash 与整个共享文件 Hash。
     */
    private fun preflight(
        plan: McpSyncPlan,
        approval: McpSyncExecutionApproval,
    ): Map<String, SubscriptionPlanningContext> {
        require(plan.operations.isNotEmpty()) { "MCP 计划没有可执行操作" }
        require(plan.operations.map { it.targetPath to it.artifactName }.distinct().size == plan.operations.size) {
            "MCP 计划包含重复的目标 Server"
        }
        val eligibleTakeovers = plan.operations
            .filter { it.operationType == SyncOperationType.CONFLICT && it.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf(), McpSyncPlanOperation::subscriptionId)
        require(approval.unmanagedOverwriteSubscriptionIds.all { it in eligibleTakeovers }) {
            "MCP 接管授权包含非 UNMANAGED 订阅"
        }
        require(plan.operations.all { operation ->
            operation.operationType in EXECUTABLE_OPERATIONS || operation.subscriptionId in approval.unmanagedOverwriteSubscriptionIds
        }) { "MCP 计划包含未授权冲突，禁止写入" }

        // MCP 共享文件允许一次只同步其中部分 Server；二次规划必须保持与弹窗相同的订阅边界。
        val expectedSubscriptionIds = plan.operations.mapTo(linkedSetOf(), McpSyncPlanOperation::subscriptionId)
        val fresh = planningService.buildPlan(plan.projectId, expectedSubscriptionIds)
        val freshById = fresh.operations.associateBy(McpSyncPlanOperation::subscriptionId)
        require(freshById.size == plan.operations.size) { "MCP 订阅列表已变化，请重新生成计划" }
        plan.operations.forEach { expected ->
            val actual = freshById[expected.subscriptionId]
                ?: throw StaleSyncPlanException("MCP 订阅已移除或停用：${expected.artifactName}")
            if (!expected.sameSafetySnapshot(actual)) {
                throw StaleSyncPlanException("MCP 计划已过期，请重新预览：${expected.artifactName}")
            }
        }

        val contexts = subscriptionRepository.loadPlanningContexts(plan.projectId)
            .filter { it.artifactType == ArtifactType.MCP }
            .filter { it.subscription.id in expectedSubscriptionIds }
            .associateBy { it.subscription.id }
        require(contexts.keys == freshById.keys) { "MCP 规划上下文已变化，请重新生成计划" }
        contexts.values.forEach { context ->
            val centralServer = codec.decode(Files.readAllBytes(context.centralStoragePath.resolve("mcp.json")))
            val actualCentralHash = codec.encode(centralServer).contentHash
            require(actualCentralHash == context.centralHash) { "中央 MCP 快照 Hash 已变化：${context.artifactName}" }
            val missing = secretRefInspector.inspect(centralServer).missingSecretRefKeys
            require(missing.isEmpty()) {
                "MCP Server ${context.artifactName} 仍有 ${missing.size} 个 SecretRef 来源不可用"
            }
        }
        return contexts
    }

    /** 安全快照只比较会影响授权和落盘的字段；人类可读 warning/diff 不参与身份判断。 */
    private fun McpSyncPlanOperation.sameSafetySnapshot(other: McpSyncPlanOperation): Boolean =
        artifactId == other.artifactId &&
            targetTool == other.targetTool &&
            targetPath == other.targetPath &&
            activeVersionId == other.activeVersionId &&
            operationType == other.operationType &&
            state == other.state &&
            centralHash == other.centralHash &&
            targetFileHash == other.targetFileHash &&
            targetServerHash == other.targetServerHash

    /** 成功写入或 NO_CHANGE 后创建基线；中央与目标 Hash 允许因保留未知字段而不同。 */
    private fun McpSyncPlanOperation.toBaseline(actualTargetHash: String): SyncBaseline = SyncBaseline(
        subscriptionId = subscriptionId,
        artifactVersionId = activeVersionId,
        centralHash = centralHash,
        targetHash = actualTargetHash,
        syncedAt = Instant.now(),
    )

    /** 单个已安装配置及其项目边界，用于失败时倒序补偿。 */
    private data class AppliedMcpWrite(
        val context: SubscriptionPlanningContext,
        val result: McpConfigurationWriteResult,
        val record: SyncExecutionRecord,
    )

    /** 把 writer 的每个恢复检查点同步映射到 V7 操作日志。 */
    private class JournalMcpWriteObserver(
        private val repository: SyncExecutionRepository,
        private val record: SyncExecutionRecord,
        private val expectedContainerHash: String?,
    ) : McpWriteStageObserver {
        override fun prepared(paths: McpWriteRecoveryPaths) {
            repository.updateOperation(
                record.id,
                SyncExecutionStage.PREPARING,
                backupPath = paths.backupPath,
                stagingPath = paths.stagingPath,
                rollbackPath = paths.rollbackPath,
                expectedContainerHash = expectedContainerHash,
            )
        }

        override fun backupVerified() {
            repository.updateOperation(record.id, SyncExecutionStage.BACKED_UP)
        }

        override fun stagingReady(containerHash: String) {
            repository.updateOperation(
                record.id,
                SyncExecutionStage.STAGING_READY,
                actualContainerHash = containerHash,
            )
        }

        override fun targetMoved() {
            repository.updateOperation(record.id, SyncExecutionStage.TARGET_MOVED)
        }

        override fun newTargetInstalled(containerHash: String) {
            repository.updateOperation(
                record.id,
                SyncExecutionStage.NEW_TARGET_INSTALLED,
                actualContainerHash = containerHash,
            )
        }

        override fun verified(result: McpConfigurationWriteResult) {
            repository.updateOperation(
                record.id,
                SyncExecutionStage.VERIFIED,
                actualTargetHash = result.installedServerHash,
                actualContainerHash = result.installedFileHash,
                installedContainerHash = result.installedFileHash,
            )
        }

        override fun rollbackCompleted() {
            repository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
        }
    }

    companion object {
        /** 无冲突 CREATE/UPDATE/NO_CHANGE 可执行；UNMANAGED 通过精确授权单独放行。 */
        private val EXECUTABLE_OPERATIONS = setOf(
            SyncOperationType.CREATE,
            SyncOperationType.UPDATE,
            SyncOperationType.NO_CHANGE,
        )

        /** 使用默认用户数据库、备份目录和真实工具验证器构造 MCP 安全执行服务。 */
        fun createDefault(): McpSyncExecutionService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val planning = McpSyncPlanningService(
                projectRepository = SqliteProjectRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
                subscriptionRepository = subscriptions,
            )
            return McpSyncExecutionService(
                planningService = planning,
                subscriptionRepository = subscriptions,
                executionRepository = SqliteSyncExecutionRepository(database),
            )
        }
    }
}

/**
 * 当前确认窗口产生的一次性 MCP 执行授权，不持久化。
 *
 * [validateWithCli] 默认为 false：MCP 同步的主目标是生成可被目标工具读取的配置文件，CLI 可能因为
 * 本机未登录、网络、项目未信任或供应商命令行为变化失败，不应默认触发回滚。用户显式启用后才把
 * `mcp list` 作为强验收门，并在失败时沿用基线提交前回滚语义。
 */
data class McpSyncExecutionApproval(
    val unmanagedOverwriteSubscriptionIds: Set<String> = emptySet(),
    val validateWithCli: Boolean = false,
)

/** 项目级 MCP 执行成功结果；方法抛异常表示已回滚或需要人工恢复。 */
data class McpSyncExecutionResult(
    val projectId: String,
    val writes: List<McpConfigurationWriteResult>,
    val baselines: List<SyncBaseline>,
    /** 本次实际发生写入且用户启用 CLI 验收的 Server 结果；NO_CHANGE 和默认跳过 CLI 时为空。 */
    val validations: List<McpToolValidationResult>,
)

/** 工具自身未确认新 Server 可见；执行服务会在抛出前恢复本项目全部已写配置。 */
class McpToolValidationException(
    serverName: String,
    val status: McpToolValidationStatus,
    safeMessage: String,
) : IllegalStateException("MCP Server $serverName 工具验证失败（$status）：$safeMessage")
