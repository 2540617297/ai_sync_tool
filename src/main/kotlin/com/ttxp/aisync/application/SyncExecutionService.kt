package com.ttxp.aisync.application

import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.BatchSyncExecutionResult
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionApproval
import com.ttxp.aisync.domain.SyncExecutionResult
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJob
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.isEligibleConflictOverwrite
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.SyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SyncSubscriptionRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

/**
 * 安全执行已预览的项目级 Skill 同步计划。
 *
 * 核心顺序固定为：全项目预检 → 持久化备份 → 同父目录 staging → 再次预检 → 原子重命名 →
 * 安装后 Hash 校验 → 一次性更新全部基线。任何操作失败都会按相反顺序恢复本项目已替换目标。
 *
 * 这里的“原子”特指每次 `Files.move(ATOMIC_MOVE)` 的单次重命名；Windows 无法把多条目录替换
 * 合并为一个文件系统事务，因此使用持久化日志和项目级补偿回滚实现可恢复性。
 */
class SyncExecutionService(
    private val planningService: SyncPlanningService,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val executionRepository: SyncExecutionRepository,
    private val fileHasher: FileHasher = FileHasher(),
    private val files: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val faultInjector: SyncExecutionFaultInjector = SyncExecutionFaultInjector.NONE,
) {
    /**
     * 执行一份项目级计划。
     *
     * @param plan 用户刚刚预览的计划；执行器不会盲信其中状态，而会在写入前重新生成并逐项比较。
     * @param confirmDeletes 计划或二次计划含 DELETE 时必须为 `true`，否则在任何文件写入前失败。
     * @return 包含最终作业和操作日志的结果；常规失败会返回 ROLLED_BACK，而不是继续抛出。
     * @throws java.sql.SQLException 若连作业日志都无法创建则抛出，此时不会触碰项目文件。
     * 副作用包括备份目录、目标目录和 SQLite；方法不是线程安全的，同一项目不得并发调用。
     */
    fun execute(plan: SyncPlan, confirmDeletes: Boolean = false): SyncExecutionResult =
        execute(plan, SyncExecutionApproval(confirmDeletes = confirmDeletes))

    /**
     * 使用显式高风险授权执行单项目计划。
     *
     * @param plan 已预览计划。
     * @param approval 本次确认窗口产生的临时授权；只允许精确接管其中列出的 UNMANAGED 订阅。
     * @return 项目级执行结果；授权不合法或计划过期时返回 FAILED，且目标保持原内容。
     */
    fun execute(plan: SyncPlan, approval: SyncExecutionApproval): SyncExecutionResult {
        return executeProject(plan, approval, batchId = null)
    }

    /**
     * 执行单个项目事务，并把上层一次确认操作的批次 ID 仅写入审计日志。
     *
     * @param batchId 批量执行时由 [executeBatch] 生成；单项目入口传 null，由仓储使用作业 ID。
     * 批次 ID 不参与预检、Hash、备份、回滚或恢复，不能扩大项目级事务边界。
     */
    private fun executeProject(
        plan: SyncPlan,
        approval: SyncExecutionApproval,
        batchId: String?,
    ): SyncExecutionResult {
        val createdJob = executionRepository.createJob(plan, batchId)
        val initialRecords = executionRepository.loadJob(createdJob.id).second
        val recordsBySubscription = initialRecords.associateBy(SyncExecutionRecord::subscriptionId)
        val applied = mutableListOf<AppliedOperation>()
        try {
            val contexts = preflight(plan, approval)
            executionRepository.updateJob(createdJob.id, SyncJobStatus.APPLYING)

            plan.operations.forEach { operation ->
                val record = recordsBySubscription.getValue(operation.subscriptionId)
                if (operation.operationType == SyncOperationType.NO_CHANGE) {
                    executionRepository.updateOperation(record.id, SyncExecutionStage.SKIPPED)
                    return@forEach
                }
                val context = contexts.getValue(operation.subscriptionId)
                applyOperation(createdJob, record, operation, context, plan, approval, applied)
            }

            // 基线必须在全部目标都验证成功后一次事务写入，避免后续操作失败时留下部分新基线。
            // NO_CHANGE 也要建立/推进基线：双目录新增绑定可能已经与中央内容相同，若不记录该证据，
            // 下一次中央升级会把这个真实受管副本误判为没有基线的 UNMANAGED。
            val syncedAt = Instant.now()
            subscriptionRepository.saveBaselines(
                plan.operations.map { operation ->
                    SyncBaseline(
                        subscriptionId = operation.subscriptionId,
                        artifactVersionId = operation.activeVersionId,
                        centralHash = operation.centralHash,
                        targetHash = operation.centralHash,
                        syncedAt = syncedAt,
                    )
                },
            )

            applied.forEach { state ->
                state.rollbackPath?.let { files.deleteCreatedPath(it, state.context.projectRoot) }
                executionRepository.updateOperation(
                    state.record.id,
                    SyncExecutionStage.SUCCEEDED,
                    actualTargetHash = state.operation.centralHash,
                )
            }
            executionRepository.updateJob(createdJob.id, SyncJobStatus.SUCCEEDED, completed = true)
        } catch (error: Exception) {
            rollbackProject(createdJob, applied, error)
        }
        val (job, records) = executionRepository.loadJob(createdJob.id)
        return SyncExecutionResult(job, records)
    }

    /**
     * 按输入顺序执行多份项目级计划，并在首个失败项目完成自身回滚后停止。
     *
     * @param plans 用户在同一次确认弹窗中确认的项目计划；项目 ID 不得重复，避免同一目标被连续执行。
     * @param confirmDeletes 批次中任一计划含 DELETE 时都必须明确确认；单项目执行仍会再次校验。
     * @param batchId 混合编排统一批次 ID；null 时为本次纯 Skill 确认生成新 ID。
     * @return 已启动结果和未启动计划；空列表返回成功的空结果。
     * @throws IllegalArgumentException 输入包含重复项目 ID 时抛出，且不会创建任何作业。
     * @throws java.sql.SQLException 某项目连执行日志都无法创建时抛出；已经成功的前序项目不会回退。
     * 本方法不是跨项目事务，也不是线程安全入口；同一时刻只应运行一个批次。
     */
    fun executeBatch(
        plans: List<SyncPlan>,
        confirmDeletes: Boolean = false,
        batchId: String? = null,
    ): BatchSyncExecutionResult {
        return executeBatch(plans, SyncExecutionApproval(confirmDeletes = confirmDeletes), batchId)
    }

    /**
     * 使用一次确认窗口产生的授权执行多项目批次。
     *
     * @param plans 本次确认的项目级计划，项目 ID 不得重复。
     * @param approval 仅包含本批次逐项确认的 UNMANAGED 接管和受管 Skill 冲突覆盖授权；分发时会
     * 缩小到单项目范围，任何不能由当前计划证明的订阅 ID 都会在写盘前被拒绝。
     * @param batchId 混合编排统一批次 ID；null 时在本方法生成。
     * @return 已启动项目结果和首个失败后尚未启动的计划；跨项目不提供文件系统全局事务。
     */
    fun executeBatch(
        plans: List<SyncPlan>,
        approval: SyncExecutionApproval,
        batchId: String? = null,
    ): BatchSyncExecutionResult {
        require(plans.map(SyncPlan::projectId).distinct().size == plans.size) { "批量计划包含重复项目，禁止重复执行同一目标。" }
        val eligibleTakeovers = plans.flatMap(SyncPlan::operations)
            .filter(::isUnmanagedConflict)
            .mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId)
        require(approval.unmanagedOverwriteSubscriptionIds.all { it in eligibleTakeovers }) {
            "接管授权包含非 UNMANAGED 订阅，拒绝执行。"
        }
        val eligibleConflictOverwrites = plans.flatMap(SyncPlan::operations)
            .filter(SyncPlanOperation::isEligibleConflictOverwrite)
            .mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId)
        require(approval.conflictOverwriteSubscriptionIds.all { it in eligibleConflictOverwrites }) {
            "强制覆盖授权包含不可安全识别的 Skill 本地修改或冲突，拒绝执行。"
        }
        // 一次确认只生成一个展示批次；每个项目仍创建独立 job，并保持原有失败即停止的补偿边界。
        // 上层混合编排传入统一批次；纯 Skill 批量同步仍在此生成一次确认范围的批次 ID。
        val resolvedBatchId = batchId ?: UUID.randomUUID().toString()
        val results = mutableListOf<SyncExecutionResult>()
        plans.forEachIndexed { index, plan ->
            val projectSubscriptionIds = plan.operations.mapTo(hashSetOf(), SyncPlanOperation::subscriptionId)
            val projectApproval = approval.copy(
                unmanagedOverwriteSubscriptionIds = approval.unmanagedOverwriteSubscriptionIds.intersect(projectSubscriptionIds),
                conflictOverwriteSubscriptionIds = approval.conflictOverwriteSubscriptionIds.intersect(projectSubscriptionIds),
            )
            val result = executeProject(plan, projectApproval, resolvedBatchId)
            results += result
            if (!result.success) {
                // 项目是独立补偿事务：失败项目已在 execute 内回滚，后续项目保持完全未启动状态。
                return BatchSyncExecutionResult(results.toList(), plans.drop(index + 1))
            }
        }
        return BatchSyncExecutionResult(results.toList(), emptyList())
    }

    /** 返回最近执行作业；只读查询，不扫描项目目录。 */
    fun listRecentJobs(limit: Int = 20): List<SyncJob> = executionRepository.listRecentJobs(limit)

    /**
     * 恢复上次进程异常退出时未进入终态的作业。
     *
     * 若全部操作已 VERIFIED、目标为新 Hash 且新基线已经事务提交，说明崩溃只发生在“标记成功”
     * 之前，此时完成日志提交而不回退有效结果；其它情况一律恢复旧目标。任何无法证明安全的路径
     * 都标记 RECOVERY_REQUIRED 并保留现场，不继续处理该作业。
     *
     * @return 本次发现并处理的作业最终结果；无中断作业时返回空列表。
     * 方法会读写项目目标，应在应用启动的 IO 协程中调用，且不得与手动执行并发。
     */
    fun recoverInterruptedJobs(): List<SyncExecutionResult> = executionRepository.listInterruptedJobs().map { (job, records) ->
        runCatching { recoverInterruptedJob(job, records) }
            .onFailure { error ->
                executionRepository.updateJob(
                    job.id,
                    SyncJobStatus.RECOVERY_REQUIRED,
                    "启动恢复失败：${error.message}",
                    completed = true,
                )
            }
        val (updatedJob, updatedRecords) = executionRepository.loadJob(job.id)
        SyncExecutionResult(updatedJob, updatedRecords)
    }

    /**
     * 对整份计划执行无写入预检，确保冲突、删除确认和过期预览在创建备份前就被阻断。
     */
    private fun preflight(plan: SyncPlan, approval: SyncExecutionApproval): Map<String, SubscriptionPlanningContext> {
        val eligibleTakeovers = plan.operations.filter(::isUnmanagedConflict)
            .mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId)
        require(approval.unmanagedOverwriteSubscriptionIds.all { it in eligibleTakeovers }) {
            "接管授权只能用于当前计划中的 UNMANAGED 订阅。"
        }
        val eligibleConflictOverwrites = plan.operations.filter(SyncPlanOperation::isEligibleConflictOverwrite)
            .mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId)
        require(approval.conflictOverwriteSubscriptionIds.all { it in eligibleConflictOverwrites }) {
            "强制覆盖授权只能用于当前计划中可证明的 Skill 本地修改或双边冲突。"
        }
        val blockingConflicts = plan.operations.filter { operation ->
            operation.operationType == SyncOperationType.CONFLICT &&
                operation.subscriptionId !in approval.unmanagedOverwriteSubscriptionIds &&
                operation.subscriptionId !in approval.conflictOverwriteSubscriptionIds
        }
        require(blockingConflicts.isEmpty()) { "计划包含未授权冲突，禁止执行。" }
        require(plan.operations.all { operation ->
            operation.operationType in EXECUTABLE_OPERATIONS ||
                operation.subscriptionId in approval.unmanagedOverwriteSubscriptionIds ||
                operation.subscriptionId in approval.conflictOverwriteSubscriptionIds
        }) { "计划包含不支持的操作类型。" }
        require(approval.confirmDeletes || plan.operations.none(::containsDelete)) { "计划包含删除文件，但调用方未传递最终执行确认。" }

        // 本次范围可能只覆盖项目中的部分订阅；复核必须使用相同 ID 集合，不能把未参与本次执行的
        // 其它订阅误判为“订阅列表已变化”。缺失 ID 仍会在下面按过期计划严格阻断。
        val expectedSubscriptionIds = plan.operations.mapTo(linkedSetOf(), SyncPlanOperation::subscriptionId)
        val freshPlan = planningService.buildPlanForExactSubscriptions(plan.projectId, expectedSubscriptionIds)
        val freshBySubscription = freshPlan.operations.associateBy(SyncPlanOperation::subscriptionId)
        plan.operations.forEach { expected ->
            val fresh = freshBySubscription[expected.subscriptionId]
                ?: throw StaleSyncPlanException("订阅已移除或停用：${expected.artifactName}")
            assertSameOperation(expected, fresh)
        }
        require(freshBySubscription.size == plan.operations.size) { "订阅列表已变化，请重新生成计划。" }

        val contexts = subscriptionRepository.loadPlanningContexts(plan.projectId)
            .associateBy { it.subscription.id }
        plan.operations.filter { it.operationType != SyncOperationType.NO_CHANGE }.forEach { operation ->
            val context = contexts[operation.subscriptionId]
                ?: throw StaleSyncPlanException("无法重新加载订阅：${operation.artifactName}")
            files.validateTarget(context.projectRoot, operation.targetPath)
            val currentCentralHash = fileHasher.hash(context.centralStoragePath)
            require(currentCentralHash == operation.centralHash) { "中央快照 Hash 已变化：${operation.artifactName}" }
        }
        return contexts
    }

    /** 处理一个中断作业；调用方负责把未捕获异常转换为 RECOVERY_REQUIRED。 */
    private fun recoverInterruptedJob(job: SyncJob, records: List<SyncExecutionRecord>) {
        val contexts = subscriptionRepository.loadPlanningContexts(job.projectId).associateBy { it.subscription.id }
        require(records.all { it.subscriptionId in contexts }) { "中断作业的项目或订阅已不存在，无法自动确定安全边界。" }

        if (canFinalizeCommittedExecution(records, contexts)) {
            records.forEach { record ->
                val context = contexts.getValue(record.subscriptionId)
                record.rollbackPath?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                    ?.let { files.deleteCreatedPath(it, context.projectRoot) }
                record.stagingPath?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                    ?.let { files.deleteCreatedPath(it, context.projectRoot) }
                executionRepository.updateOperation(
                    record.id,
                    if (record.operationType == SyncOperationType.NO_CHANGE) SyncExecutionStage.SKIPPED else SyncExecutionStage.SUCCEEDED,
                    actualTargetHash = if (record.operationType == SyncOperationType.NO_CHANGE) null else record.expectedCentralHash,
                )
            }
            executionRepository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            return
        }

        executionRepository.updateJob(job.id, SyncJobStatus.ROLLING_BACK, "检测到上次同步异常中断，正在恢复旧目标。")
        records.asReversed().forEach { record ->
            if (record.operationType == SyncOperationType.NO_CHANGE || record.stage == SyncExecutionStage.SKIPPED) return@forEach
            recoverInterruptedOperation(record, contexts.getValue(record.subscriptionId))
        }
        executionRepository.updateJob(job.id, SyncJobStatus.ROLLED_BACK, "上次中断作业已自动恢复。", completed = true)
    }

    /**
     * 判断文件安装与基线事务是否都已完成；这是“崩溃后保留新版本”唯一允许的分支。
     */
    private fun canFinalizeCommittedExecution(
        records: List<SyncExecutionRecord>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ): Boolean = records.all { record ->
        val context = contexts.getValue(record.subscriptionId)
        val baseline = context.baseline
        if (record.operationType == SyncOperationType.NO_CHANGE || record.stage == SyncExecutionStage.SKIPPED) {
            // NO_CHANGE 虽未写文件，但确认执行会提交一条受管基线；只有基线与现场 Hash 都能证明提交完成，
            // 崩溃恢复才可把作业收尾为成功，否则转入无文件副作用的回滚分支。
            record.stage == SyncExecutionStage.SKIPPED &&
                baseline?.artifactVersionId == record.activeVersionId &&
                baseline.centralHash == record.expectedCentralHash &&
                baseline.targetHash == record.expectedCentralHash &&
                Files.exists(record.targetPath, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hash(record.targetPath) }.getOrNull() == record.expectedCentralHash
        } else {
            record.stage in setOf(SyncExecutionStage.VERIFIED, SyncExecutionStage.SUCCEEDED) &&
                baseline?.artifactVersionId == record.activeVersionId &&
                baseline.centralHash == record.expectedCentralHash &&
                baseline.targetHash == record.expectedCentralHash &&
                Files.exists(record.targetPath, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hash(record.targetPath) }.getOrNull() == record.expectedCentralHash
        }
    }

    /** 按日志路径恢复一条中断操作；恢复后的目标必须等于预览时旧 Hash。 */
    private fun recoverInterruptedOperation(record: SyncExecutionRecord, context: SubscriptionPlanningContext) {
        files.validateTarget(context.projectRoot, record.targetPath)
        executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLING_BACK)
        val target = record.targetPath.toAbsolutePath().normalize()
        val expectedOldHash = record.expectedTargetHash
        if (expectedOldHash == null) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) files.deleteCreatedPath(target, context.projectRoot)
        } else {
            val currentHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { fileHasher.hash(target) }.getOrNull()
            } else {
                null
            }
            if (currentHash != expectedOldHash) {
                val rollback = record.rollbackPath
                    ?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                    ?: error("旧目标不在原路径且 rollback 目录不存在：$target")
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) files.deleteCreatedPath(target, context.projectRoot)
                mover.move(rollback, target)
            }
            require(fileHasher.hash(target) == expectedOldHash) { "中断恢复后旧目标 Hash 不一致：$target" }
        }
        record.stagingPath?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
            ?.let { files.deleteCreatedPath(it, context.projectRoot) }
        if (expectedOldHash == null) files.deleteEmptyParents(target.parent, context.projectRoot)
        executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
    }

    /**
     * 完成单条备份、staging 和目录切换；成功验证后把恢复状态加入 [applied]。
     */
    private fun applyOperation(
        job: SyncJob,
        record: SyncExecutionRecord,
        operation: SyncPlanOperation,
        context: SubscriptionPlanningContext,
        originalPlan: SyncPlan,
        approval: SyncExecutionApproval,
        applied: MutableList<AppliedOperation>,
    ) {
        val target = operation.targetPath.toAbsolutePath().normalize()
        val targetWasMissing = operation.targetHash == null
        val operationBackupDirectory = SyncBackupLayout.operationDirectory(
            backupRoot = backupRoot,
            batchId = job.batchId,
            jobId = job.id,
            projectName = job.projectName,
            artifactType = job.artifactType,
            artifactName = operation.artifactName,
            operationId = record.id,
        )
        // CREATE 没有 before 正文，但仍建立空操作目录，使同一批次的全部修改在文件管理器中可见。
        Files.createDirectories(operationBackupDirectory)
        val backupPath = if (targetWasMissing) null else operationBackupDirectory.resolve("before")

        if (backupPath != null) {
            files.copyTree(target, backupPath)
            val backupHash = fileHasher.hash(backupPath)
            require(backupHash == operation.targetHash) { "备份 Hash 校验失败：${operation.artifactName}" }
        } else {
            require(!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "目标在执行前被创建，请重新生成计划：$target" }
        }
        executionRepository.updateOperation(record.id, SyncExecutionStage.BACKED_UP, backupPath = backupPath)

        val staging = target.resolveSibling(".${target.fileName}.ai-sync-staging-${job.id}")
        val rollback = if (targetWasMissing) null else target.resolveSibling(".${target.fileName}.ai-sync-rollback-${job.id}")
        require(!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) { "staging 路径已存在：$staging" }
        if (rollback != null) require(!Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "rollback 路径已存在：$rollback" }

        val state = AppliedOperation(record, operation, context, targetWasMissing, staging, rollback)
        // 从 staging 创建前就纳入回滚列表，保证复制中途失败留下的半成品也会被清理。
        applied += state
        files.copyTree(context.centralStoragePath, staging)
        require(fileHasher.hash(staging) == operation.centralHash) { "staging Hash 与中央计划不一致：${operation.artifactName}" }
        executionRepository.updateOperation(record.id, SyncExecutionStage.STAGING_READY, stagingPath = staging, rollbackPath = rollback)

        // staging 准备期间用户或另一进程仍可能修改目标/切换 ACTIVE，因此在第一次 move 前再做一次完整复核。
        val latestOperation = planningService.buildPlan(originalPlan.projectId).operations
            .firstOrNull { it.subscriptionId == operation.subscriptionId }
            ?: throw StaleSyncPlanException("提交前订阅已消失：${operation.artifactName}")
        assertSameOperation(operation, latestOperation)
        require(approval.confirmDeletes || !containsDelete(latestOperation)) { "提交前发现删除文件，但调用方未传递最终执行确认。" }
        require(
            latestOperation.operationType != SyncOperationType.CONFLICT ||
                (isUnmanagedConflict(latestOperation) && latestOperation.subscriptionId in approval.unmanagedOverwriteSubscriptionIds) ||
                (
                    latestOperation.isEligibleConflictOverwrite() &&
                        latestOperation.subscriptionId in approval.conflictOverwriteSubscriptionIds
                    ),
        ) { "提交前操作已变为未授权冲突。" }
        files.validateTarget(context.projectRoot, target)

        if (rollback != null) {
            mover.move(target, rollback)
            executionRepository.updateOperation(record.id, SyncExecutionStage.TARGET_MOVED, rollbackPath = rollback)
        }
        mover.move(staging, target)
        executionRepository.updateOperation(record.id, SyncExecutionStage.NEW_TARGET_INSTALLED)

        // 测试注入点位于新目录安装后、最终校验前，可验证内容损坏和校验异常都能恢复旧目录。
        faultInjector.afterInstall(operation, target)
        val installedHash = fileHasher.hash(target)
        require(installedHash == operation.centralHash) { "安装后 Hash 校验失败：${operation.artifactName}" }
        executionRepository.updateOperation(
            record.id,
            SyncExecutionStage.VERIFIED,
            actualTargetHash = installedHash,
        )
    }

    /**
     * 按倒序恢复已开始的操作。回滚失败时保留全部路径并把作业标记为 RECOVERY_REQUIRED。
     */
    private fun rollbackProject(job: SyncJob, applied: List<AppliedOperation>, cause: Exception) {
        executionRepository.updateJob(job.id, SyncJobStatus.ROLLING_BACK, cause.message)
        var recoveryError: Exception? = null
        applied.asReversed().forEach { state ->
            if (recoveryError != null) return@forEach
            runCatching { rollbackOperation(state) }
                .onFailure { recoveryError = it as? Exception ?: IllegalStateException(it.message, it) }
        }
        if (recoveryError == null) {
            val status = if (applied.isEmpty()) SyncJobStatus.FAILED else SyncJobStatus.ROLLED_BACK
            executionRepository.updateJob(job.id, status, cause.message, completed = true)
        } else {
            val message = "${cause.message}; 自动回滚失败：${recoveryError.message}"
            executionRepository.updateJob(job.id, SyncJobStatus.RECOVERY_REQUIRED, message, completed = true)
        }
    }

    /** 恢复单个目标并验证旧 Hash；只有验证成功后才把操作标记为 ROLLED_BACK。 */
    private fun rollbackOperation(state: AppliedOperation) {
        executionRepository.updateOperation(state.record.id, SyncExecutionStage.ROLLING_BACK)
        val target = state.operation.targetPath.toAbsolutePath().normalize()
        if (state.targetWasMissing) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) files.deleteCreatedPath(target, state.context.projectRoot)
        } else {
            val rollback = requireNotNull(state.rollbackPath)
            if (Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) files.deleteCreatedPath(target, state.context.projectRoot)
                mover.move(rollback, target)
            }
            require(Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "回滚后目标不存在：$target" }
            require(fileHasher.hash(target) == state.operation.targetHash) { "回滚后旧目标 Hash 不一致：$target" }
        }
        if (Files.exists(state.stagingPath, LinkOption.NOFOLLOW_LINKS)) {
            files.deleteCreatedPath(state.stagingPath, state.context.projectRoot)
        }
        if (state.targetWasMissing) {
            // CREATE 可能为了同父 staging 新建设置所选的 Codex Skill 父目录；失败时只删除仍为空的层级。
            files.deleteEmptyParents(target.parent, state.context.projectRoot)
        }
        executionRepository.updateOperation(state.record.id, SyncExecutionStage.ROLLED_BACK)
    }

    /** 比较预览与重新生成的关键字段，任一变化都视为过期计划。 */
    private fun assertSameOperation(expected: SyncPlanOperation, actual: SyncPlanOperation) {
        val unchanged = expected.activeVersionId == actual.activeVersionId &&
            expected.centralHash == actual.centralHash &&
            expected.targetHash == actual.targetHash &&
            expected.targetPath == actual.targetPath &&
            expected.operationType == actual.operationType &&
            expected.fileDiffs == actual.fileDiffs
        if (!unchanged) throw StaleSyncPlanException("计划已过期，请重新预览：${expected.artifactName}")
    }

    /** 判断操作是否会删除目标中中央快照不存在的文件。 */
    private fun containsDelete(operation: SyncPlanOperation): Boolean =
        operation.fileDiffs.any { it.changeType == FileChangeType.DELETE }

    /** 只有“目标有不同内容且从未建立基线”的冲突才允许通过人工接管覆盖。 */
    private fun isUnmanagedConflict(operation: SyncPlanOperation): Boolean =
        operation.operationType == SyncOperationType.CONFLICT && operation.state == com.ttxp.aisync.domain.SyncState.UNMANAGED

    /** 进程内保存回滚所需状态；相同信息同时写入 V6 日志供崩溃诊断。 */
    private data class AppliedOperation(
        val record: SyncExecutionRecord,
        val operation: SyncPlanOperation,
        val context: SubscriptionPlanningContext,
        val targetWasMissing: Boolean,
        val stagingPath: Path,
        val rollbackPath: Path?,
    )

    companion object {
        /** 执行器第一版只放行无冲突的创建、更新和无需写入操作。 */
        private val EXECUTABLE_OPERATIONS = setOf(
            SyncOperationType.CREATE,
            SyncOperationType.UPDATE,
            SyncOperationType.NO_CHANGE,
        )

        /** 使用默认用户数据库和备份目录构造服务。 */
        fun createDefault(): SyncExecutionService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val planning = SyncPlanningService(
                projectRepository = SqliteProjectRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
                subscriptionRepository = subscriptions,
            )
            return SyncExecutionService(
                planningService = planning,
                subscriptionRepository = subscriptions,
                executionRepository = SqliteSyncExecutionRepository(database),
            )
        }
    }
}

/** 预览后关键 Hash、Revision、路径或订阅变化，执行器据此拒绝任何写入。 */
class StaleSyncPlanException(message: String) : IllegalStateException(message)

/**
 * 仅用于自动化测试的故障注入边界；生产环境固定使用 [NONE]。
 */
fun interface SyncExecutionFaultInjector {
    /** 在新目标安装完成、最终 Hash 校验之前调用；可抛异常或修改测试目录模拟故障。 */
    fun afterInstall(operation: SyncPlanOperation, target: Path)

    companion object {
        /** 生产默认实现没有副作用。 */
        val NONE = SyncExecutionFaultInjector { _, _ -> }
    }
}
