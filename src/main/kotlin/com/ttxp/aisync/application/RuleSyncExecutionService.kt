package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionResult
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.ManagedRuleBlockCodec
import com.ttxp.aisync.infrastructure.ManagedRuleContainerStageObserver
import com.ttxp.aisync.infrastructure.ManagedRuleContainerWriteRequest
import com.ttxp.aisync.infrastructure.ManagedRuleContainerWriteResult
import com.ttxp.aisync.infrastructure.ManagedRuleContainerWriter
import com.ttxp.aisync.infrastructure.ManagedRuleRecoveryPaths
import com.ttxp.aisync.infrastructure.ManagedRuleSnapshotCodec
import com.ttxp.aisync.infrastructure.EncodedRuleAgentsEntry
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleFileChange
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleFileRole
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleStageObserver
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleWriteRequest
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleWriteResult
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleWriter
import com.ttxp.aisync.infrastructure.RuleAgentsEntryCodec
import com.ttxp.aisync.infrastructure.RuleCanonicalCodec
import com.ttxp.aisync.infrastructure.RuleFileWriteRequest
import com.ttxp.aisync.infrastructure.RuleFileRemovalRequest
import com.ttxp.aisync.infrastructure.RuleFileWriteResult
import com.ttxp.aisync.infrastructure.RuleSafeFileWriter
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.RuleManifestContainer
import com.ttxp.aisync.infrastructure.RuleManifestEntry
import com.ttxp.aisync.infrastructure.RuleProjectManifest
import com.ttxp.aisync.infrastructure.RuleProjectManifestCodec
import com.ttxp.aisync.infrastructure.UnsupportedRuleManifestVersionException
import com.ttxp.aisync.infrastructure.RuleWriteRecoveryPaths
import com.ttxp.aisync.infrastructure.RuleWriteStageObserver
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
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
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/**
 * 执行已经预览并由用户确认的项目级 Rule 同步计划。
 *
 * 服务以项目为补偿事务边界：先持久化 RULE 作业和全部操作日志，再重新生成计划复核 ACTIVE Revision、
 * canonical Hash、目标格式 Hash和旧目标 Hash；每个文件由 [RuleSafeFileWriter] 原子安装。只有本项目
 * 全部 Rule 写入并解析校验成功，才在一个 SQLite 事务中提交全部双 Hash 基线。任何前置或中途失败
 * 都按相反顺序恢复，进程异常退出则由 [recoverInterruptedJobs] 根据日志继续完成或回滚。
 */
class RuleSyncExecutionService(
    private val planningService: RuleSyncPlanningService,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val executionRepository: SyncExecutionRepository,
    private val writer: RuleSafeFileWriter = RuleSafeFileWriter(),
    private val codec: RuleCanonicalCodec = RuleCanonicalCodec(),
    private val renderer: RuleTargetFormatRenderer = RuleTargetFormatRenderer(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val managedWriter: ManagedRuleContainerWriter = ManagedRuleContainerWriter(),
    private val managedBlockCodec: ManagedRuleBlockCodec = ManagedRuleBlockCodec(),
    private val manifestCodec: RuleProjectManifestCodec = RuleProjectManifestCodec(),
    private val agentsEntryCodec: RuleAgentsEntryCodec = RuleAgentsEntryCodec(),
    private val referencedWriter: ReferencedRuleBundleWriter = ReferencedRuleBundleWriter(),
    private val managedSnapshotCodec: ManagedRuleSnapshotCodec = ManagedRuleSnapshotCodec(),
    private val executionFaultInjector: RuleSyncExecutionFaultInjector = RuleSyncExecutionFaultInjector.NONE,
    /** 项目 Rule manifest 的独立安全边界；生产值为应用数据目录。 */
    applicationDataRoot: Path = AppPaths.dataDirectory(),
) {
    private val normalizedApplicationDataRoot: Path = applicationDataRoot.toAbsolutePath().normalize()

    /**
     * 执行单项目 Rule 计划。
     *
     * @param plan 用户刚预览的计划；调用开始后仍会重新生成，不是永久授权凭证。
     * @param approval 只允许精确授权当前计划的 UNMANAGED 目标接管或 AGENTS 文件尾追加；其它冲突始终阻断。
     * @param batchId 上层一次确认操作的稳定批次 ID；null 表示独立执行并以新作业 ID 建立批次。
     * @return 本次实际写入结果和一次性提交的基线；NO_CHANGE 不产生写入结果。
     * @throws IllegalArgumentException 空计划、重复目标、非法授权或硬冲突时抛出。
     * @throws StaleSyncPlanException 订阅、Revision 或目标在预览后变化时抛出。
     * @throws IllegalStateException 写入、校验、基线提交或补偿失败时抛出。
     */
    fun execute(
        plan: RuleSyncPlan,
        approval: RuleSyncExecutionApproval = RuleSyncExecutionApproval(),
        batchId: String? = null,
    ): RuleSyncExecutionResult {
        // 作业先落库；即使预检失败也留下 FAILED 审计，且此时尚未创建任何备份或 staging。
        // 混合同步由上层传入一次确认共用的批次 ID；独立调用保持一作业一批次。
        val job = executionRepository.createRuleJob(plan, batchId)
        val recordsBySubscription = executionRepository.loadJob(job.id).second
            .associateBy(SyncExecutionRecord::subscriptionId)
        val applied = mutableListOf<AppliedRuleWrite>()
        val baselines = mutableListOf<SyncBaseline>()
        var baselinesCommitted = false
        try {
            val contexts = preflight(plan, approval)
            executionRepository.updateJob(job.id, SyncJobStatus.APPLYING)
            executionGroups(plan.operations).forEach { operationGroup ->
                if (operationGroup.first().managementMode == RuleTargetManagementMode.MANAGED_BLOCK) {
                    val managedResult = executeManagedGroup(
                        job,
                        operationGroup,
                        contexts,
                        recordsBySubscription,
                    )
                    baselines += managedResult.baselines
                    managedResult.applied?.let(applied::add)
                    return@forEach
                }
                if (operationGroup.first().managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
                    val referencedResult = executeReferencedGuidance(
                        job,
                        operationGroup,
                        contexts,
                        recordsBySubscription,
                    )
                    baselines += referencedResult.baselines
                    referencedResult.applied?.let(applied::add)
                    return@forEach
                }
                val operation = operationGroup.single()
                val context = contexts.getValue(operation.subscriptionId)
                val record = recordsBySubscription.getValue(operation.subscriptionId)
                if (operation.operationType == SyncOperationType.NO_CHANGE) {
                    val targetHash = requireNotNull(operation.targetHash) { "NO_CHANGE Rule 缺少目标 Hash" }
                    baselines += operation.toBaseline(targetHash)
                    executionRepository.updateOperation(record.id, SyncExecutionStage.SKIPPED)
                    return@forEach
                }

                val canonicalFile = context.centralStoragePath.resolve("rule.json")
                val document = codec.decode(Files.readAllBytes(canonicalFile), canonicalFile)
                val rendered = renderer.render(document, operation.targetTool)
                require(rendered.contentHash == operation.desiredTargetHash) {
                    "Rule 目标格式渲染结果在执行前变化：${operation.artifactName}"
                }
                val result = writer.install(
                    RuleFileWriteRequest(
                        projectRoot = context.projectRoot,
                        tool = operation.targetTool,
                        targetPath = operation.targetPath,
                        content = rendered.bytes,
                        expectedTargetHash = operation.targetHash,
                        expectedInstalledHash = operation.desiredTargetHash,
                        artifactName = operation.artifactName,
                        backupBatchId = job.batchId,
                        backupJobId = job.id,
                        backupOperationId = record.id,
                        backupProjectName = job.projectName,
                    ),
                    JournalRuleWriteObserver(executionRepository, record, operation.desiredTargetHash),
                )
                applied += AppliedRuleWrite(
                    records = listOf(record),
                    result = result,
                    restore = { writer.restore(context.projectRoot, result) },
                )
                baselines += operation.toBaseline(result.installedHash)
            }

            // 基线事务是文件安装完成后的提交点；提交失败仍能使用 applied 中的持久化备份倒序恢复。
            subscriptionRepository.saveBaselines(baselines)
            baselinesCommitted = true
            executionFaultInjector.afterBaselinesCommitted(job.id)
            applied.flatMap(AppliedRuleWrite::records).forEach {
                executionRepository.updateOperation(it.id, SyncExecutionStage.SUCCEEDED)
            }
            executionRepository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            return RuleSyncExecutionResult(plan.projectId, applied.map(AppliedRuleWrite::result), baselines.toList())
        } catch (error: Exception) {
            if (baselinesCommitted) {
                // 新文件与新基线已经一致，最后审计写失败时不能反向恢复文件；交给启动恢复补齐成功日志。
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.RECOVERY_REQUIRED,
                        "Rule 文件与基线已提交，但作业日志未完成：${error.message}",
                        completed = true,
                    )
                }.onFailure(error::addSuppressed)
                throw error
            }
            if (applied.isNotEmpty()) executionRepository.updateJob(job.id, SyncJobStatus.ROLLING_BACK, error.message)
            val rollbackFailures = applied.asReversed().mapNotNull { state ->
                runCatching {
                    state.records.forEach { executionRepository.updateOperation(it.id, SyncExecutionStage.ROLLING_BACK) }
                    state.restore()
                    state.records.forEach { executionRepository.updateOperation(it.id, SyncExecutionStage.ROLLED_BACK) }
                }.exceptionOrNull()
            }
            if (rollbackFailures.isNotEmpty()) {
                rollbackFailures.forEach(error::addSuppressed)
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.RECOVERY_REQUIRED,
                        "Rule 同步失败且自动回滚未完成",
                        completed = true,
                    )
                }.onFailure(error::addSuppressed)
                throw IllegalStateException("Rule 项目同步失败且有 ${rollbackFailures.size} 个文件未能自动恢复，持久化备份已保留。", error)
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
     * 执行一条用户二次确认的项目级 Rule 删除计划。
     *
     * Cursor/Claude 删除独立文件；Codex 在同一 Bundle 补偿事务中删除 Guidance、精确清理 AGENTS
     * 引用并更新 manifest；历史受管区块仍沿用原双文件协议。所有模式都在项目文件终态验证完成后才
     * 删除稳定订阅 ID 和级联基线。数据库提交失败会恢复项目文件，订阅已删除后的审计异常则交给启动
     * 恢复补齐成功，避免形成“文件已恢复但订阅不存在”的反向不一致。
     *
     * @param plan [RuleSyncPlanningService.buildRemovalPlan] 刚生成的单条 DELETE 计划。
     * @param approval 可选的 `AGENTS.md` 内存草稿授权；仅 Codex 引用模式接受，并随执行前重规划复核。
     * @return 被移除的订阅 ID 和目标文件删除摘要；`installedHash` 为空表示目标终态不存在。
     */
    fun executeRemoval(
        plan: RuleSyncPlan,
        approval: RuleDeploymentRemovalApproval = RuleDeploymentRemovalApproval(),
    ): RuleDeploymentRemovalResult {
        require(plan.operations.size == 1) { "Rule 删除计划必须且只能包含一条操作" }
        val operation = plan.operations.single()
        require(operation.operationType == SyncOperationType.DELETE) { "Rule 删除执行器只接受 DELETE 计划" }
        require(operation.executionSupported) {
            "当前 Rule 删除计划不具备安全执行条件"
        }
        require(approval.agentsDraft == null || operation.managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
            "只有 Codex Guidance 删除允许携带 AGENTS.md 草稿"
        }
        val job = executionRepository.createRuleJob(plan)
        val record = executionRepository.loadJob(job.id).second.single()
        var writeResult: RuleFileWriteResult? = null
        var restoreInstalledFiles: (() -> Unit)? = null
        var subscriptionRemoved = false
        try {
            val fresh = planningService.buildRemovalPlan(
                plan.projectId,
                operation.artifactId,
                operation.targetTool,
                approval.agentsDraft,
            )
            val freshOperation = fresh.operations.single()
            if (!operation.sameSafetySnapshot(freshOperation)) {
                throw StaleSyncPlanException("Rule 删除计划已过期，请重新预览：${operation.artifactName}")
            }
            val context = subscriptionRepository.loadPlanningContexts(plan.projectId).singleOrNull {
                it.artifactType == ArtifactType.RULE && it.subscription.id == operation.subscriptionId
            } ?: throw StaleSyncPlanException("Rule 订阅已移除或替换：${operation.artifactName}")
            require(managedSnapshotCodec.calculateContentHash(context.centralStoragePath) == operation.centralHash) {
                "中央 Rule 快照在删除执行前已变化：${operation.artifactName}"
            }
            executionRepository.updateJob(job.id, SyncJobStatus.APPLYING)
            when (operation.managementMode) {
                RuleTargetManagementMode.MANAGED_BLOCK -> {
                    val payload = buildManagedRemovalPayload(operation, context)
                    require(payload.containerHash == operation.desiredContainerHash) { "Rule 删除后的入口文件 Hash 已变化" }
                    require(payload.manifestHash == operation.desiredManifestHash) { "Rule 删除后的 manifest Hash 已变化" }
                    val installed = managedWriter.install(
                        ManagedRuleContainerWriteRequest(
                            projectRoot = context.projectRoot,
                            tool = operation.targetTool,
                            targetPath = operation.targetPath,
                            targetContent = payload.containerBytes,
                            expectedPreviousContainerHash = operation.containerHash,
                            expectedInstalledContainerHash = requireNotNull(operation.desiredContainerHash),
                            manifestPath = manifestCodec.path(context.subscription.projectId, context.projectRoot),
                            manifestContent = payload.manifestBytes,
                            expectedPreviousManifestHash = operation.manifestHash,
                            expectedInstalledManifestHash = requireNotNull(operation.desiredManifestHash),
                            artifactName = operation.artifactName,
                            backupBatchId = job.batchId,
                            backupJobId = job.id,
                            backupOperationId = record.id,
                            backupProjectName = job.projectName,
                            manifestRoot = manifestBoundaryRoot(operation.manifestPath, context.projectRoot),
                        ),
                        JournalManagedRuleObserver(executionRepository, listOf(record), listOf(operation)),
                    )
                    writeResult = installed.targetResult()
                    restoreInstalledFiles = { managedWriter.restore(context.projectRoot, installed) }
                }
                RuleTargetManagementMode.INDEPENDENT_FILE -> {
                    if (operation.targetHash == null) {
                        // 目标已被人工删除且可信基线仍在时，本次没有物理写入，只提交订阅清理。
                        executionRepository.updateOperation(record.id, SyncExecutionStage.SKIPPED)
                        writeResult = RuleFileWriteResult(operation.targetPath, null, null, REMOVED_TARGET_HASH)
                    } else {
                        val removed = writer.remove(
                            RuleFileRemovalRequest(
                                projectRoot = context.projectRoot,
                                targetPath = operation.targetPath,
                                expectedTargetHash = operation.targetHash,
                                artifactName = operation.artifactName,
                                backupBatchId = job.batchId,
                                backupJobId = job.id,
                                backupOperationId = record.id,
                                backupProjectName = job.projectName,
                            ),
                            JournalRuleWriteObserver(executionRepository, record, REMOVED_TARGET_HASH),
                        )
                        writeResult = removed
                        restoreInstalledFiles = { writer.restore(context.projectRoot, removed) }
                    }
                }
                RuleTargetManagementMode.REFERENCED_GUIDANCE -> {
                    val changes = buildReferencedRemovalChanges(operation, context, approval.agentsDraft)
                    if (changes.isEmpty()) {
                        executionRepository.updateOperation(record.id, SyncExecutionStage.SKIPPED)
                        writeResult = RuleFileWriteResult(operation.targetPath, null, null, REMOVED_TARGET_HASH)
                    } else {
                        val backupDirectory = AppPaths.backupsDirectory()
                            .resolve(job.batchId).resolve(job.id).resolve(record.id).resolve("referenced-rule-removal")
                        val removed = referencedWriter.install(
                            ReferencedRuleBundleWriteRequest(
                                projectRoot = context.projectRoot,
                                changes = changes,
                                backupDirectory = backupDirectory,
                                transactionId = record.id,
                                additionalAllowedRoots = listOf(normalizedApplicationDataRoot),
                            ),
                            JournalReferencedRuleObserver(executionRepository, listOf(record), listOf(operation), changes),
                        )
                        writeResult = RuleFileWriteResult(
                            targetPath = operation.targetPath,
                            backupPath = removed.files.firstOrNull { it.targetPath == operation.targetPath }?.backupPath,
                            previousHash = operation.targetHash,
                            installedHash = REMOVED_TARGET_HASH,
                        )
                        restoreInstalledFiles = { referencedWriter.restore(removed) }
                    }
                }
            }
            check(subscriptionRepository.removeSubscriptionById(operation.subscriptionId)) {
                "Rule 订阅在删除提交前已变化，请重新预览"
            }
            subscriptionRemoved = true
            executionRepository.updateOperation(record.id, SyncExecutionStage.SUCCEEDED)
            executionRepository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            return RuleDeploymentRemovalResult(plan.projectId, operation.subscriptionId, requireNotNull(writeResult))
        } catch (error: Exception) {
            if (subscriptionRemoved) {
                // 文件与订阅删除已经形成一致的新状态，不能因最终审计失败重新部署旧区块。
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.APPLYING,
                        "Rule 已从项目移除，等待启动恢复补齐审计：${error.message}",
                    )
                }.onFailure(error::addSuppressed)
                throw error
            }
            val rollbackError = restoreInstalledFiles?.let { restore ->
                runCatching {
                    executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLING_BACK)
                    restore()
                    executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
                }.exceptionOrNull()
            }
            if (rollbackError != null) {
                error.addSuppressed(rollbackError)
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.RECOVERY_REQUIRED,
                        "Rule 删除失败且项目文件恢复未完成",
                        completed = true,
                    )
                }.onFailure(error::addSuppressed)
                throw IllegalStateException("Rule 删除失败且项目文件需要人工恢复。", error)
            }
            executionRepository.updateJob(
                job.id,
                if (restoreInstalledFiles == null) SyncJobStatus.FAILED else SyncJobStatus.ROLLED_BACK,
                error.message,
                completed = true,
            )
            throw error
        }
    }

    /**
     * 执行旧式 Codex 整文件订阅到受管区块协议的显式迁移。
     *
     * 本方法只接受 [RuleSyncPlanningService.buildLegacyMigrationPlan] 生成的单条计划。目标与旧基线完全
     * 一致时，双文件事务把整份 `AGENTS.md` 替换成单个受管区块并创建 manifest；随后把原订阅基线
     * 改为区块 Hash。中央 Revision 和订阅 ID 均保持不变，因此其它项目可独立选择迁移时机。
     */
    fun executeLegacyMigration(plan: RuleSyncPlan): RuleSyncExecutionResult {
        require(plan.operations.size == 1) { "旧 Rule 迁移计划必须且只能包含一条操作" }
        val operation = plan.operations.single()
        require(operation.targetTool == com.ttxp.aisync.domain.ToolType.CODEX) { "旧协议迁移只支持 Codex" }
        require(operation.operationType == SyncOperationType.UPDATE &&
            operation.managementMode == RuleTargetManagementMode.MANAGED_BLOCK &&
            operation.executionSupported
        ) { "当前旧 Rule 迁移计划不具备安全执行条件" }
        val job = executionRepository.createRuleJob(plan)
        val record = executionRepository.loadJob(job.id).second.single()
        var installed: ManagedRuleContainerWriteResult? = null
        var baselineCommitted = false
        try {
            val fresh = planningService.buildLegacyMigrationPlan(plan.projectId, operation.artifactId, operation.targetTool)
            val freshOperation = fresh.operations.single()
            if (!operation.sameSafetySnapshot(freshOperation)) {
                throw StaleSyncPlanException("旧 Rule 迁移计划已过期，请重新预览：${operation.artifactName}")
            }
            val context = subscriptionRepository.loadPlanningContexts(plan.projectId).singleOrNull {
                it.artifactType == ArtifactType.RULE && it.subscription.id == operation.subscriptionId
            } ?: throw StaleSyncPlanException("旧 Rule 订阅已移除或替换：${operation.artifactName}")
            require(managedSnapshotCodec.calculateContentHash(context.centralStoragePath) == operation.centralHash) {
                "中央 Rule 快照在迁移前已变化：${operation.artifactName}"
            }
            val payload = buildLegacyMigrationPayload(operation, context)
            require(payload.blockHashes.getValue(operation.artifactId) == operation.desiredTargetHash) {
                "旧 Rule 迁移后的区块 Hash 已变化"
            }
            require(payload.containerHash == operation.desiredContainerHash) { "旧 Rule 迁移后的入口文件 Hash 已变化" }
            require(payload.manifestHash == operation.desiredManifestHash) { "旧 Rule 迁移后的 manifest Hash 已变化" }
            executionRepository.updateJob(job.id, SyncJobStatus.APPLYING)
            installed = managedWriter.install(
                ManagedRuleContainerWriteRequest(
                    projectRoot = context.projectRoot,
                    tool = operation.targetTool,
                    targetPath = operation.targetPath,
                    targetContent = payload.containerBytes,
                    expectedPreviousContainerHash = operation.containerHash,
                    expectedInstalledContainerHash = requireNotNull(operation.desiredContainerHash),
                    manifestPath = manifestCodec.path(context.subscription.projectId, context.projectRoot),
                    manifestContent = payload.manifestBytes,
                    expectedPreviousManifestHash = operation.manifestHash,
                    expectedInstalledManifestHash = requireNotNull(operation.desiredManifestHash),
                    artifactName = operation.artifactName,
                    backupBatchId = job.batchId,
                    backupJobId = job.id,
                    backupOperationId = record.id,
                    backupProjectName = job.projectName,
                    manifestRoot = manifestBoundaryRoot(operation.manifestPath, context.projectRoot),
                ),
                JournalManagedRuleObserver(executionRepository, listOf(record), listOf(operation)),
            )
            val baseline = operation.toBaseline(operation.desiredTargetHash)
            subscriptionRepository.saveBaseline(baseline)
            baselineCommitted = true
            executionFaultInjector.afterBaselinesCommitted(job.id)
            executionRepository.updateOperation(record.id, SyncExecutionStage.SUCCEEDED)
            executionRepository.updateJob(job.id, SyncJobStatus.SUCCEEDED, completed = true)
            return RuleSyncExecutionResult(plan.projectId, listOf(installed.targetResult()), listOf(baseline))
        } catch (error: Exception) {
            if (baselineCommitted) {
                // 新区块、manifest 和模块基线已经一致；最终审计失败时交给启动恢复补齐，禁止退回旧整文件。
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.APPLYING,
                        "旧 Rule 已迁移，等待启动恢复补齐审计：${error.message}",
                    )
                }.onFailure(error::addSuppressed)
                throw error
            }
            val rollbackError = installed?.let { result ->
                runCatching {
                    executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLING_BACK)
                    managedWriter.restore(operation.targetPath.parent.toAbsolutePath().normalize(), result)
                    executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
                }.exceptionOrNull()
            }
            if (rollbackError != null) {
                error.addSuppressed(rollbackError)
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.RECOVERY_REQUIRED,
                        "旧 Rule 迁移失败且双文件恢复未完成",
                        completed = true,
                    )
                }.onFailure(error::addSuppressed)
                throw IllegalStateException("旧 Rule 迁移失败且项目文件需要人工恢复。", error)
            }
            executionRepository.updateJob(
                job.id,
                if (installed == null) SyncJobStatus.FAILED else SyncJobStatus.ROLLED_BACK,
                error.message,
                completed = true,
            )
            throw error
        }
    }

    /**
     * 把计划拆成物理写入组：受管区块按共享目标聚合；Guidance Bundle 和独立文件均保持一条订阅一个组。
     * 返回顺序取各组第一次出现的位置，确保补偿顺序与用户预览一致且可预测。
     */
    private fun executionGroups(operations: List<RuleSyncPlanOperation>): List<List<RuleSyncPlanOperation>> {
        val groups = linkedMapOf<String, MutableList<RuleSyncPlanOperation>>()
        operations.forEach { operation ->
            val key = if (operation.managementMode == RuleTargetManagementMode.MANAGED_BLOCK) {
                "managed:${operation.targetPath.toAbsolutePath().normalize()}"
            } else {
                if (operation.managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
                    "referenced:${operation.targetPath.parent?.parent?.parent}"
                } else {
                    "independent:${operation.subscriptionId}"
                }
            }
            groups.getOrPut(key) { mutableListOf() } += operation
        }
        return groups.values.map { it.toList() }
    }

    /**
     * 重新生成并安装一条 Codex Guidance Bundle。
     *
     * Guidance 是同步状态与基线的唯一目标内容；AGENTS 入口和 manifest 仍与其一起执行 Hash 复核、
     * 持久化备份和失败补偿，避免出现正文已更新但引用身份未提交的半完成部署。
     */
    private fun executeReferencedGuidance(
        job: com.ttxp.aisync.domain.SyncJob,
        operations: List<RuleSyncPlanOperation>,
        contexts: Map<String, SubscriptionPlanningContext>,
        records: Map<String, SyncExecutionRecord>,
    ): ManagedGroupExecution {
        require(operations.isNotEmpty() && operations.all {
            it.managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE
        }) {
            "Codex Guidance 执行组不能为空且不能混入其它协议"
        }
        val first = operations.first()
        val firstContext = contexts.getValue(first.subscriptionId)
        val groupRecords = operations.map { records.getValue(it.subscriptionId) }
        val payload = buildReferencedPayload(operations, contexts)
        operations.forEach { operation ->
            require(payload.guidance.getValue(operation.subscriptionId).second == operation.desiredTargetHash) {
                "Codex Guidance 渲染结果在执行前变化：${operation.artifactName}"
            }
            require(payload.agentsHash == operation.desiredContainerHash) {
                "Codex AGENTS 辅助入口在执行前变化：${operation.artifactName}"
            }
            require(payload.manifestHash == operation.desiredManifestHash) {
                "Codex Rule manifest 在执行前变化：${operation.artifactName}"
            }
        }
        val baselines = operations.map { it.toBaseline(it.desiredTargetHash) }
        val noPhysicalChange = operations.all { it.operationType == SyncOperationType.NO_CHANGE } &&
            first.containerHash == payload.agentsHash &&
            first.manifestHash == payload.manifestHash
        if (noPhysicalChange) {
            groupRecords.forEach { executionRepository.updateOperation(it.id, SyncExecutionStage.SKIPPED) }
            return ManagedGroupExecution(null, baselines)
        }

        val changes = buildList {
            operations.forEach { operation ->
                val (bytes, hash) = payload.guidance.getValue(operation.subscriptionId)
                if (operation.targetHash != hash) {
                    add(
                        ReferencedRuleBundleFileChange(
                            ReferencedRuleBundleFileRole.GUIDANCE,
                            operation.targetPath,
                            bytes,
                            operation.targetHash,
                            hash,
                        ),
                    )
                }
            }
            if (first.containerHash != payload.agentsHash) {
                add(
                    ReferencedRuleBundleFileChange(
                        ReferencedRuleBundleFileRole.AGENTS,
                        payload.agentsPath,
                        payload.agentsBytes,
                        first.containerHash,
                        payload.agentsHash,
                    ),
                )
            }
            if (first.manifestHash != payload.manifestHash) {
                add(
                    ReferencedRuleBundleFileChange(
                        ReferencedRuleBundleFileRole.MANIFEST,
                        payload.manifestPath,
                        payload.manifestBytes,
                        first.manifestHash,
                        payload.manifestHash,
                    ),
                )
            }
        }
        check(changes.isNotEmpty()) { "Codex Guidance 计划声明需要执行，但 Bundle 没有物理变化" }
        val backupDirectory = AppPaths.backupsDirectory()
            .resolve(job.batchId).resolve(job.id).resolve(groupRecords.first().id).resolve("referenced-rule")
        val result = referencedWriter.install(
            ReferencedRuleBundleWriteRequest(
                projectRoot = firstContext.projectRoot,
                changes = changes,
                backupDirectory = backupDirectory,
                transactionId = groupRecords.first().id,
                additionalAllowedRoots = listOf(normalizedApplicationDataRoot),
            ),
            JournalReferencedRuleObserver(executionRepository, groupRecords, operations, changes),
        )
        val targetResult = RuleFileWriteResult(
            targetPath = first.targetPath,
            backupPath = result.files.firstOrNull { it.targetPath == first.targetPath }?.backupPath,
            previousHash = first.targetHash,
            installedHash = first.desiredTargetHash,
        )
        return ManagedGroupExecution(
            AppliedRuleWrite(
                records = groupRecords,
                result = targetResult,
                restore = { referencedWriter.restore(result) },
            ),
            baselines,
        )
    }

    /**
     * 重新渲染并一次安装历史共享入口下的全部受管 Rule；新订阅不会进入该恢复专用路径。
     * 单条 NO_CHANGE 也会参加合并与 manifest 生成；只要同组其它模块变化，它的区块身份仍会在同一事务
     * 中复核并提交基线，不能把共享文件拆成多次覆盖。
     */
    private fun executeManagedGroup(
        job: com.ttxp.aisync.domain.SyncJob,
        operations: List<RuleSyncPlanOperation>,
        contexts: Map<String, SubscriptionPlanningContext>,
        records: Map<String, SyncExecutionRecord>,
    ): ManagedGroupExecution {
        require(operations.isNotEmpty() && operations.all { it.managementMode == RuleTargetManagementMode.MANAGED_BLOCK }) {
            "受管 Rule 执行组不能为空且不能混入独立文件"
        }
        val first = operations.first()
        require(operations.all { it.targetPath == first.targetPath && it.targetTool == first.targetTool }) {
            "受管 Rule 执行组目标不一致"
        }
        val firstContext = contexts.getValue(first.subscriptionId)
        val payload = buildManagedPayload(operations, contexts)
        operations.forEach { operation ->
            require(payload.blockHashes.getValue(operation.artifactId) == operation.desiredTargetHash) {
                "Rule 受管区块渲染结果在执行前变化：${operation.artifactName}"
            }
            require(payload.containerHash == operation.desiredContainerHash) {
                "Rule 共享入口文件合并结果在执行前变化：${operation.artifactName}"
            }
            require(payload.manifestHash == operation.desiredManifestHash) {
                "Rule manifest 合并结果在执行前变化：${operation.artifactName}"
            }
        }
        val baselines = operations.map { it.toBaseline(it.desiredTargetHash) }
        val groupRecords = operations.map { records.getValue(it.subscriptionId) }
        val noPhysicalChange = operations.all { it.operationType == SyncOperationType.NO_CHANGE } &&
            first.containerHash == first.desiredContainerHash && first.manifestHash == first.desiredManifestHash
        if (noPhysicalChange) {
            groupRecords.forEach { executionRepository.updateOperation(it.id, SyncExecutionStage.SKIPPED) }
            return ManagedGroupExecution(null, baselines)
        }

        val result = managedWriter.install(
            ManagedRuleContainerWriteRequest(
                projectRoot = firstContext.projectRoot,
                tool = first.targetTool,
                targetPath = first.targetPath,
                targetContent = payload.containerBytes,
                expectedPreviousContainerHash = first.containerHash,
                expectedInstalledContainerHash = requireNotNull(first.desiredContainerHash),
                manifestPath = manifestCodec.path(firstContext.subscription.projectId, firstContext.projectRoot),
                manifestContent = payload.manifestBytes,
                expectedPreviousManifestHash = first.manifestHash,
                expectedInstalledManifestHash = requireNotNull(first.desiredManifestHash),
                artifactName = first.artifactName,
                backupBatchId = job.batchId,
                backupJobId = job.id,
                backupOperationId = groupRecords.first().id,
                backupProjectName = job.projectName,
                manifestRoot = manifestBoundaryRoot(first.manifestPath, firstContext.projectRoot),
            ),
            JournalManagedRuleObserver(executionRepository, groupRecords, operations),
        )
        return ManagedGroupExecution(
            AppliedRuleWrite(
                records = groupRecords,
                result = result.targetResult(),
                restore = { managedWriter.restore(firstContext.projectRoot, result) },
            ),
            baselines,
        )
    }

    /** 按与规划器相同的规则重新生成 Guidance、AGENTS 和 manifest，供执行前逐 Hash 二次校验。 */
    private fun buildReferencedPayload(
        operations: List<RuleSyncPlanOperation>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ): ReferencedPayload {
        val first = operations.first()
        val firstContext = contexts.getValue(first.subscriptionId)
        val agentsPath = firstContext.projectRoot.resolve(CODEX_AGENTS_RELATIVE_PATH).toAbsolutePath().normalize()
        val agentsBytes = if (Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.readAllBytes(agentsPath)
        } else {
            byteArrayOf()
        }
        val manifestPath = manifestCodec.path(firstContext.subscription.projectId, firstContext.projectRoot)
        val manifest = readManifestForAuthorizedRebuild(firstContext, operations)
        val container = manifest.containers.firstOrNull {
            it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
        }
        require(container == null || container.tool == ToolType.CODEX) {
            "Rule manifest 中 AGENTS.md 的工具类型不是 Codex"
        }
        var desiredAgentsText = agentsBytes.toString(Charsets.UTF_8)
        val replacedIds = operations.mapTo(hashSetOf(), RuleSyncPlanOperation::artifactId)
        val desiredRules = buildList {
            addAll(container?.rules.orEmpty().filterNot { it.artifactId in replacedIds })
            operations.forEach { operation ->
                val context = contexts.getValue(operation.subscriptionId)
                val canonical = context.centralStoragePath.resolve("rule.json")
                val document = codec.decode(Files.readAllBytes(canonical), canonical)
                val rendered = renderer.renderManagedBlock(document, operation.targetTool)
                val relativePath = context.projectRoot.toAbsolutePath().normalize()
                    .relativize(operation.targetPath.toAbsolutePath().normalize()).joinToString("/")
                val desiredEntry = agentsEntry(document, operation.artifactName, relativePath)
                val existingEntry = container?.rules?.firstOrNull { it.artifactId == operation.artifactId }
                val previousEntry = previousAgentsEntry(context, existingEntry, relativePath)
                desiredAgentsText = agentsEntryCodec.planMutation(
                    desiredAgentsText,
                    previousEntry,
                    desiredEntry,
                ).desiredText
                add(
                    RuleManifestEntry(
                        artifactId = operation.artifactId,
                        subscriptionId = operation.subscriptionId,
                        artifactVersionId = operation.activeVersionId,
                        centralHash = operation.centralHash,
                        targetFileHash = rendered.contentHash,
                        targetRelativePath = relativePath,
                        agentsEntryHash = desiredEntry.contentHash,
                    ),
                )
            }
        }.sortedBy(RuleManifestEntry::artifactId)
        val desiredAgentsBytes = desiredAgentsText.toByteArray(Charsets.UTF_8)
        val desiredManifest = RuleProjectManifest(
            manifest.containers.filterNot {
                it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
            } + RuleManifestContainer(CODEX_AGENTS_RELATIVE_PATH, ToolType.CODEX, desiredRules),
        )
        val encodedManifest = manifestCodec.encode(desiredManifest)
        return ReferencedPayload(
            guidance = operations.associate { operation ->
                val context = contexts.getValue(operation.subscriptionId)
                val canonical = context.centralStoragePath.resolve("rule.json")
                val document = codec.decode(Files.readAllBytes(canonical), canonical)
                val rendered = renderer.renderManagedBlock(document, operation.targetTool)
                operation.subscriptionId to (rendered.bytes to rendered.contentHash)
            },
            agentsPath = agentsPath,
            agentsBytes = desiredAgentsBytes,
            agentsHash = sha256(desiredAgentsBytes),
            manifestPath = manifestPath,
            manifestBytes = encodedManifest.bytes,
            manifestHash = encodedManifest.contentHash,
        )
    }

    /** 从 manifest 指向的不可变 Revision 恢复旧入口；无法证明 Hash 时返回 null 并触发保守发现。 */
    private fun previousAgentsEntry(
        context: SubscriptionPlanningContext,
        manifestEntry: RuleManifestEntry?,
        referencePath: String,
    ): EncodedRuleAgentsEntry? {
        val expectedHash = manifestEntry?.agentsEntryHash ?: return null
        val previous = planningService.loadRevisionDocument(
            context.subscription.artifactId,
            manifestEntry.artifactVersionId,
        ) ?: return null
        return agentsEntry(previous, context.artifactName, referencePath).takeIf { it.contentHash == expectedHash }
    }

    /** 与规划器一致地优先使用独立 AGENTS 标题，避免执行前产生不同入口文本。 */
    private fun agentsEntry(
        document: com.ttxp.aisync.domain.RuleDocument,
        artifactName: String,
        referencePath: String,
    ): EncodedRuleAgentsEntry {
        val title = document.routingTitle?.takeIf(String::isNotBlank)
            ?: document.targetFileStem?.takeIf(String::isNotBlank)
            ?: artifactName
        val summary = document.routingSummary ?: (document.overlay as? com.ttxp.aisync.domain.RuleToolOverlay.Cursor)
            ?.description.orEmpty()
        return agentsEntryCodec.encode(
            title = title,
            summary = summary,
            referencePath = referencePath,
            applicationScope = document.applicationScope,
            headingLevel = document.routingHeadingLevel,
        )
    }

    /**
     * 为已通过 [preflight] 精确授权的执行读取 manifest。
     *
     * 只有规划结果中的全部共享操作都明确标记为 `CONFLICT/UNMANAGED` 时，版本不兼容才按空清单重建；
     * 调用到这里之前，执行预检已经验证每个订阅都包含在一次性接管授权中，并重新比较旧 manifest Hash。
     * JSON 损坏、路径越界和 Hash 非法仍会原样抛出，不能借重建流程绕过内容安全校验。
     *
     * @param projectRoot 当前执行计划对应的已登记项目根目录。
     * @param operations 同一物理 Rule Bundle 中经过预检的全部操作。
     * @return 可用于生成当前 schema manifest 的旧清单；授权重建时为空清单。
     */
    private fun readManifestForAuthorizedRebuild(
        context: SubscriptionPlanningContext,
        operations: List<RuleSyncPlanOperation>,
    ): RuleProjectManifest = try {
        manifestCodec.read(context.subscription.projectId, context.projectRoot)
    } catch (error: UnsupportedRuleManifestVersionException) {
        require(operations.isNotEmpty() && operations.all { operation ->
            operation.operationType == SyncOperationType.CONFLICT &&
                operation.state == SyncState.UNMANAGED &&
                operation.executionSupported
        }) {
            "Rule manifest 版本不兼容，但当前计划没有完整的重建授权"
        }
        RuleProjectManifest.EMPTY
    }

    /** 内存字节的稳定 SHA-256；实际项目文件仍由写入器读回校验。 */
    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    /** 按与规划器相同的确定性规则生成共享入口文件和 manifest，供执行前二次校验。 */
    private fun buildManagedPayload(
        operations: List<RuleSyncPlanOperation>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ): ManagedPayload {
        val first = operations.first()
        val firstContext = contexts.getValue(first.subscriptionId)
        val original = if (Files.isRegularFile(first.targetPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.readAllBytes(first.targetPath)
        } else {
            byteArrayOf()
        }
        val bodies = operations.associate { operation ->
            val context = contexts.getValue(operation.subscriptionId)
            val canonical = context.centralStoragePath.resolve("rule.json")
            val document = codec.decode(Files.readAllBytes(canonical), canonical)
            operation.artifactId to renderer.renderManagedBlock(document, operation.targetTool).bytes
        }
        val merged = managedBlockCodec.merge(original, bodies)
        val manifest = readManifestForAuthorizedRebuild(firstContext, operations)
        val relativePath = firstContext.subscription.targetRelativePath.replace('\\', '/')
        val existing = manifest.containers.firstOrNull { it.relativePath.equals(relativePath, ignoreCase = true) }
        require(existing == null || existing.tool == first.targetTool) { "Rule manifest 中共享目标工具类型不一致" }
        val replaced = operations.mapTo(hashSetOf(), RuleSyncPlanOperation::artifactId)
        val desiredEntries = buildList {
            addAll(existing?.rules.orEmpty().filterNot { it.artifactId in replaced })
            operations.forEach { operation ->
                add(
                    RuleManifestEntry(
                        artifactId = operation.artifactId,
                        subscriptionId = operation.subscriptionId,
                        artifactVersionId = operation.activeVersionId,
                        centralHash = operation.centralHash,
                        targetFileHash = merged.blockHashes.getValue(operation.artifactId),
                    ),
                )
            }
        }.sortedBy(RuleManifestEntry::artifactId)
        val desiredManifest = RuleProjectManifest(
            manifest.containers.filterNot { it.relativePath.equals(relativePath, ignoreCase = true) } +
                RuleManifestContainer(relativePath, first.targetTool, desiredEntries),
        )
        val encodedManifest = manifestCodec.encode(desiredManifest)
        return ManagedPayload(
            merged.bytes,
            merged.contentHash,
            merged.blockHashes,
            encodedManifest.bytes,
            encodedManifest.contentHash,
        )
    }

    /** 按删除计划重新移除目标区块和 manifest 条目，用于执行前 Hash 二次校验。 */
    private fun buildManagedRemovalPayload(
        operation: RuleSyncPlanOperation,
        context: SubscriptionPlanningContext,
    ): ManagedPayload {
        val original = if (Files.isRegularFile(operation.targetPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.readAllBytes(operation.targetPath)
        } else {
            byteArrayOf()
        }
        val removed = managedBlockCodec.remove(original, operation.artifactId)
        val manifest = manifestCodec.read(context.subscription.projectId, context.projectRoot)
        val relativePath = context.subscription.targetRelativePath.replace('\\', '/')
        val desiredContainers = manifest.containers.flatMap { container ->
            if (!container.relativePath.equals(relativePath, ignoreCase = true)) {
                listOf(container)
            } else {
                val remaining = container.rules.filterNot { it.artifactId == operation.artifactId }
                if (remaining.isEmpty()) emptyList() else listOf(container.copy(rules = remaining))
            }
        }
        val encodedManifest = manifestCodec.encode(RuleProjectManifest(desiredContainers))
        return ManagedPayload(
            containerBytes = removed.bytes,
            containerHash = removed.contentHash,
            blockHashes = emptyMap(),
            manifestBytes = encodedManifest.bytes,
            manifestHash = encodedManifest.contentHash,
        )
    }

    /**
     * 按刚刚重规划的删除快照重新生成 Codex Guidance Bundle 变更。
     *
     * Guidance 使用 Bundle 的显式删除成员；AGENTS 只删除历史 Revision 能唯一还原的完整入口；manifest
     * 只移除当前 artifact/subscription 对应条目。三个成员的最终 Hash 必须与确认窗口完全一致。
     */
    private fun buildReferencedRemovalChanges(
        operation: RuleSyncPlanOperation,
        context: SubscriptionPlanningContext,
        agentsDraft: RuleProjectAgentsEditDraft? = null,
    ): List<ReferencedRuleBundleFileChange> {
        val agentsPath = context.projectRoot.resolve(CODEX_AGENTS_RELATIVE_PATH).toAbsolutePath().normalize()
        val agentsExists = Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS)
        val agentsBytes = if (agentsExists) Files.readAllBytes(agentsPath) else byteArrayOf()
        val agentsHash = agentsBytes.takeIf { agentsExists }?.let(::sha256)
        require(agentsHash == operation.containerHash) { "Codex AGENTS 辅助入口在删除执行前已变化" }
        val agentsMutationBytes = agentsDraft?.let { draft ->
            require(draft.projectId == context.subscription.projectId && draft.artifactId == operation.artifactId) {
                "AGENTS.md 草稿与当前删除操作不匹配"
            }
            require(draft.agentsPath.toAbsolutePath().normalize() == agentsPath) { "AGENTS.md 草稿路径已变化" }
            require(draft.expectedHash == agentsHash) { "AGENTS.md 在暂存后已被其它程序修改" }
            val encoded = draft.content.toByteArray(Charsets.UTF_8)
            require(sha256(encoded) == draft.contentHash) { "AGENTS.md 草稿内容身份无效" }
            encoded
        } ?: agentsBytes

        val manifestPath = manifestCodec.path(context.subscription.projectId, context.projectRoot)
        val manifest = manifestCodec.read(context.subscription.projectId, context.projectRoot)
        val manifestHash = if (Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
            fileHasher.hashFile(manifestPath)
        } else {
            null
        }
        require(manifestHash == operation.manifestHash) { "Codex Rule manifest 在删除执行前已变化" }
        val container = manifest.containers.firstOrNull {
            it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
        } ?: error("Codex Rule manifest 缺少 AGENTS 容器")
        val entry = container.rules.firstOrNull { it.artifactId == operation.artifactId }
            ?: error("Codex Rule manifest 缺少待删除条目：${operation.artifactName}")
        require(entry.subscriptionId == operation.subscriptionId) { "Codex Rule manifest 订阅身份已变化" }
        val relativePath = context.projectRoot.toAbsolutePath().normalize()
            .relativize(operation.targetPath.toAbsolutePath().normalize()).joinToString("/")
        val previousEntry = previousAgentsEntry(context, entry, relativePath)
            ?: error("无法从历史 Revision 证明待删除的 AGENTS 入口")
        val mutation = agentsEntryCodec.planRemoval(agentsMutationBytes.toString(Charsets.UTF_8), previousEntry)
        require(mutation.type != com.ttxp.aisync.infrastructure.RuleAgentsMutationType.PRESERVE_MANUAL) {
            mutation.warning ?: "AGENTS 入口无法安全删除"
        }
        val desiredAgentsBytes = mutation.desiredText.toByteArray(Charsets.UTF_8)
        val desiredAgentsHash = desiredAgentsBytes.takeIf { agentsExists }?.let(::sha256)
        require(desiredAgentsHash == operation.desiredContainerHash) { "Codex AGENTS 删除结果与预览不一致" }

        val remainingRules = container.rules.filterNot { it.artifactId == operation.artifactId }
        val desiredContainers = manifest.containers.flatMap { existing ->
            if (!existing.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)) listOf(existing)
            else if (remainingRules.isEmpty()) emptyList()
            else listOf(existing.copy(rules = remainingRules))
        }
        val encodedManifest = manifestCodec.encode(RuleProjectManifest(desiredContainers))
        require(encodedManifest.contentHash == operation.desiredManifestHash) {
            "Codex Rule manifest 删除结果与预览不一致"
        }

        return buildList {
            if (operation.targetHash != null) {
                add(
                    ReferencedRuleBundleFileChange(
                        role = ReferencedRuleBundleFileRole.GUIDANCE,
                        targetPath = operation.targetPath,
                        content = byteArrayOf(),
                        expectedPreviousHash = operation.targetHash,
                        expectedInstalledHash = REMOVED_TARGET_HASH,
                        deleteTarget = true,
                    ),
                )
            }
            if (agentsHash != desiredAgentsHash) {
                add(
                    ReferencedRuleBundleFileChange(
                        role = ReferencedRuleBundleFileRole.AGENTS,
                        targetPath = agentsPath,
                        content = desiredAgentsBytes,
                        expectedPreviousHash = agentsHash,
                        expectedInstalledHash = requireNotNull(desiredAgentsHash) {
                            "AGENTS 不存在时不得生成删除写入"
                        },
                    ),
                )
            }
            if (manifestHash != encodedManifest.contentHash) {
                add(
                    ReferencedRuleBundleFileChange(
                        role = ReferencedRuleBundleFileRole.MANIFEST,
                        targetPath = manifestPath,
                        content = encodedManifest.bytes,
                        expectedPreviousHash = manifestHash,
                        expectedInstalledHash = encodedManifest.contentHash,
                    ),
                )
            }
        }
    }

    /** 按迁移计划从空容器重新生成唯一受管区块和对应 manifest，避免保留旧正文造成重复。 */
    private fun buildLegacyMigrationPayload(
        operation: RuleSyncPlanOperation,
        context: SubscriptionPlanningContext,
    ): ManagedPayload {
        val canonical = context.centralStoragePath.resolve("rule.json")
        val document = codec.decode(Files.readAllBytes(canonical), canonical)
        val rendered = renderer.renderManagedBlock(document, operation.targetTool)
        val merged = managedBlockCodec.merge(byteArrayOf(), mapOf(operation.artifactId to rendered.bytes))
        val manifest = manifestCodec.read(context.subscription.projectId, context.projectRoot)
        val relativePath = context.subscription.targetRelativePath.replace('\\', '/')
        require(manifest.containers.none { it.relativePath.equals(relativePath, ignoreCase = true) }) {
            "旧协议迁移前 manifest 已出现同目标容器"
        }
        val entry = RuleManifestEntry(
            artifactId = operation.artifactId,
            subscriptionId = operation.subscriptionId,
            artifactVersionId = operation.activeVersionId,
            centralHash = operation.centralHash,
            targetFileHash = merged.blockHashes.getValue(operation.artifactId),
        )
        val encodedManifest = manifestCodec.encode(
            RuleProjectManifest(
                manifest.containers + RuleManifestContainer(relativePath, operation.targetTool, listOf(entry)),
            ),
        )
        return ManagedPayload(
            containerBytes = merged.bytes,
            containerHash = merged.contentHash,
            blockHashes = merged.blockHashes,
            manifestBytes = encodedManifest.bytes,
            manifestHash = encodedManifest.contentHash,
        )
    }

    /**
     * 只领取 `artifact_type=RULE` 的中断作业。
     * 新目标、基线和双 Hash 全部成立时补齐成功日志；其它情况恢复执行前文件，无法证明安全则保留现场。
     */
    fun recoverInterruptedJobs(): List<SyncExecutionResult> = executionRepository
        .listInterruptedJobs(ArtifactType.RULE)
        .map { (job, records) ->
            runCatching { recoverInterruptedJob(job.id, job.projectId, records) }
                .onFailure { error ->
                    runCatching {
                        executionRepository.updateJob(
                            job.id,
                            SyncJobStatus.RECOVERY_REQUIRED,
                            "Rule 启动恢复失败：${error.message}",
                            completed = true,
                        )
                    }.onFailure(error::addSuppressed)
                }
            val (updatedJob, updatedRecords) = executionRepository.loadJob(job.id)
            SyncExecutionResult(updatedJob, updatedRecords)
        }

    /** 返回最近 Rule 作业；只读数据库并按类型过滤。 */
    fun listRecentJobs(limit: Int = 20) = executionRepository.listRecentJobs(limit)
        .filter { it.artifactType == ArtifactType.RULE }

    /** 判断中断现场应保留已提交新版本，还是倒序恢复旧文件。 */
    private fun recoverInterruptedJob(jobId: String, projectId: String, records: List<SyncExecutionRecord>) {
        val contexts = subscriptionRepository.loadPlanningContexts(projectId)
            .filter { it.artifactType == ArtifactType.RULE }
            .associateBy { it.subscription.id }
        val missingContextRecords = records.filterNot { it.subscriptionId in contexts }
        if (missingContextRecords.isNotEmpty() &&
            missingContextRecords.size == records.size &&
            canFinalizeCommittedRemoval(projectId, records)
        ) {
            val projectRoot = planningService.listProjects().firstOrNull { it.id == projectId }?.rootPath
                ?: error("Rule 删除中断作业的项目已不存在，无法清理恢复路径")
            records.forEach { record ->
                cleanupRecoveryPaths(record, projectRoot)
                executionRepository.updateOperation(record.id, SyncExecutionStage.SUCCEEDED)
            }
            executionRepository.updateJob(jobId, SyncJobStatus.SUCCEEDED, completed = true)
            return
        }
        require(records.all { it.subscriptionId in contexts }) {
            "Rule 中断作业的项目或订阅已不存在，无法证明恢复边界"
        }
        if (canFinalizeCommittedRule(records, contexts)) {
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

        executionRepository.updateJob(jobId, SyncJobStatus.ROLLING_BACK, "检测到 Rule 同步异常中断，正在恢复旧文件。")
        val recoveryGroups = records.groupBy { record ->
            when (record.ruleManagementMode) {
                RuleTargetManagementMode.MANAGED_BLOCK -> "managed:${record.targetPath.toAbsolutePath().normalize()}"
                RuleTargetManagementMode.REFERENCED_GUIDANCE -> "referenced:${record.targetPath.parent?.parent?.parent}"
                RuleTargetManagementMode.INDEPENDENT_FILE -> "independent:${record.id}"
            }
        }.values.toList()
        recoveryGroups.asReversed().forEach { group ->
            if (group.all { it.stage == SyncExecutionStage.SKIPPED }) return@forEach
            if (group.first().ruleManagementMode == RuleTargetManagementMode.MANAGED_BLOCK) {
                recoverInterruptedManagedGroup(group, contexts)
            } else if (group.first().ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
                recoverInterruptedReferenced(group, contexts)
            } else {
                val record = group.single()
                recoverInterruptedOperation(record, contexts.getValue(record.subscriptionId))
            }
        }
        executionRepository.updateJob(jobId, SyncJobStatus.ROLLED_BACK, "Rule 中断作业已恢复旧文件。", completed = true)
    }

    /**
     * DELETE 的订阅已提交删除时，基线会随外键级联消失，因此改用双文件新 Hash 和 manifest 中不再包含
     * 旧 subscriptionId 证明提交完成。只有全部条件成立才补齐成功日志，否则转人工恢复。
     */
    private fun canFinalizeCommittedRemoval(projectId: String, records: List<SyncExecutionRecord>): Boolean {
        if (records.size != 1 || records.any {
                it.operationType != SyncOperationType.DELETE ||
                    it.stage !in setOf(SyncExecutionStage.VERIFIED, SyncExecutionStage.SUCCEEDED, SyncExecutionStage.SKIPPED)
            }) {
            return false
        }
        val first = records.first()
        if (first.ruleManagementMode == RuleTargetManagementMode.INDEPENDENT_FILE) {
            return !Files.exists(first.targetPath, LinkOption.NOFOLLOW_LINKS)
        }
        if (first.ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
            if (Files.exists(first.targetPath, LinkOption.NOFOLLOW_LINKS)) return false
            val projectRoot = planningService.listProjects().firstOrNull { it.id == projectId }?.rootPath ?: return false
            val agentsPath = projectRoot.resolve(CODEX_AGENTS_RELATIVE_PATH).toAbsolutePath().normalize()
            val agentsHash = if (Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { fileHasher.hashFile(agentsPath) }.getOrNull()
            } else {
                null
            }
            if (agentsHash != first.expectedContainerHash) return false
            val manifestPath = first.manifestPath ?: return false
            val manifestHash = first.desiredManifestHash ?: return false
            if (!Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS) ||
                runCatching { fileHasher.hashFile(manifestPath) }.getOrNull() != manifestHash
            ) {
                return false
            }
            val manifest = runCatching { manifestCodec.decode(Files.readAllBytes(manifestPath)) }.getOrNull() ?: return false
            return manifest.containers.flatMap { it.rules }.none { it.subscriptionId == first.subscriptionId }
        }
        val targetHash = first.expectedContainerHash ?: return false
        val manifestPath = first.manifestPath ?: return false
        val manifestHash = first.desiredManifestHash ?: return false
        if (!Files.isRegularFile(first.targetPath, LinkOption.NOFOLLOW_LINKS) ||
            runCatching { fileHasher.hashFile(first.targetPath) }.getOrNull() != targetHash ||
            !Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS) ||
            runCatching { fileHasher.hashFile(manifestPath) }.getOrNull() != manifestHash
        ) {
            return false
        }
        val manifest = runCatching { manifestCodec.decode(Files.readAllBytes(manifestPath)) }.getOrNull() ?: return false
        val remainingSubscriptionIds = manifest.containers.flatMap { it.rules }.mapTo(hashSetOf()) { it.subscriptionId }
        return records.none { it.subscriptionId in remainingSubscriptionIds }
    }

    /** 只有目标文件和事务基线同时匹配日志的新 Hash，才允许把中断作业补齐为成功。 */
    private fun canFinalizeCommittedRule(
        records: List<SyncExecutionRecord>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ): Boolean = records.groupBy { record ->
        when (record.ruleManagementMode) {
            RuleTargetManagementMode.MANAGED_BLOCK -> "managed:${record.targetPath.toAbsolutePath().normalize()}"
            RuleTargetManagementMode.REFERENCED_GUIDANCE -> "referenced:${record.targetPath.parent?.parent?.parent}"
            RuleTargetManagementMode.INDEPENDENT_FILE -> "independent:${record.id}"
        }
    }.values.all { group ->
        if (group.first().ruleManagementMode == RuleTargetManagementMode.MANAGED_BLOCK) {
            return@all canFinalizeManagedGroup(group, contexts)
        }
        val record = group.single()
        val context = contexts.getValue(record.subscriptionId)
        if (record.ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
            return@all canFinalizeReferenced(record, context)
        }
        val baseline = context.baseline
        val expectedInstalledHash = record.desiredTargetHash ?: record.expectedContainerHash
        if (record.stage == SyncExecutionStage.SKIPPED) {
            expectedInstalledHash != null &&
                baseline?.artifactVersionId == record.activeVersionId &&
                baseline.centralHash == record.expectedCentralHash &&
                baseline.targetHash == expectedInstalledHash &&
                Files.isRegularFile(record.targetPath, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hashFile(record.targetPath) }.getOrNull() == expectedInstalledHash
        } else if (record.stage !in setOf(SyncExecutionStage.VERIFIED, SyncExecutionStage.SUCCEEDED)) {
            false
        } else {
            val installedHash = record.actualTargetHash ?: record.actualContainerHash
            installedHash != null && expectedInstalledHash == installedHash &&
                baseline?.artifactVersionId == record.activeVersionId &&
                baseline.centralHash == record.expectedCentralHash &&
                baseline.targetHash == installedHash &&
                Files.isRegularFile(record.targetPath, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hashFile(record.targetPath) }.getOrNull() == installedHash
        }
    }

    /** Guidance、AGENTS、manifest 和同步基线全部等于日志新身份时，才能补齐中断作业成功状态。 */
    private fun canFinalizeReferenced(
        record: SyncExecutionRecord,
        context: SubscriptionPlanningContext,
    ): Boolean {
        if (record.stage !in setOf(SyncExecutionStage.VERIFIED, SyncExecutionStage.SUCCEEDED, SyncExecutionStage.SKIPPED)) {
            return false
        }
        val guidanceHash = record.desiredTargetHash ?: return false
        val agentsHash = record.expectedContainerHash ?: return false
        val manifestPath = record.manifestPath ?: return false
        val manifestHash = record.desiredManifestHash ?: return false
        val agentsPath = context.projectRoot.resolve(CODEX_AGENTS_RELATIVE_PATH).toAbsolutePath().normalize()
        val baseline = context.baseline
        return baseline?.artifactVersionId == record.activeVersionId &&
            baseline.centralHash == record.expectedCentralHash &&
            baseline.targetHash == guidanceHash &&
            Files.isRegularFile(record.targetPath, LinkOption.NOFOLLOW_LINKS) &&
            runCatching { fileHasher.hashFile(record.targetPath) }.getOrNull() == guidanceHash &&
            Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS) &&
            runCatching { fileHasher.hashFile(agentsPath) }.getOrNull() == agentsHash &&
            Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS) &&
            runCatching { fileHasher.hashFile(manifestPath) }.getOrNull() == manifestHash
    }

    /** 受管组只有区块基线、完整入口文件和 manifest 三类 Hash 全部一致时才可补齐成功。 */
    private fun canFinalizeManagedGroup(
        records: List<SyncExecutionRecord>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ): Boolean {
        val first = records.first()
        val desiredContainerHash = first.expectedContainerHash ?: return false
        val manifestPath = first.manifestPath ?: return false
        val desiredManifestHash = first.desiredManifestHash ?: return false
        if (records.any { record ->
                record.stage !in setOf(SyncExecutionStage.VERIFIED, SyncExecutionStage.SUCCEEDED, SyncExecutionStage.SKIPPED)
            }) {
            return false
        }
        if (!Files.isRegularFile(first.targetPath, LinkOption.NOFOLLOW_LINKS) ||
            runCatching { fileHasher.hashFile(first.targetPath) }.getOrNull() != desiredContainerHash ||
            !Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS) ||
            runCatching { fileHasher.hashFile(manifestPath) }.getOrNull() != desiredManifestHash
        ) {
            return false
        }
        val parsed = runCatching { managedBlockCodec.parse(Files.readAllBytes(first.targetPath)) }.getOrNull() ?: return false
        val manifest = runCatching { manifestCodec.decode(Files.readAllBytes(manifestPath)) }.getOrNull() ?: return false
        return records.all { record ->
            val baseline = contexts.getValue(record.subscriptionId).baseline
            val desiredBlockHash = record.desiredTargetHash
            val entry = manifest.containers.asSequence().flatMap { it.rules.asSequence() }
                .firstOrNull { it.subscriptionId == record.subscriptionId }
            desiredBlockHash != null && entry != null &&
                parsed.blocks[entry.artifactId]?.bodyHash == desiredBlockHash &&
                baseline?.artifactVersionId == record.activeVersionId &&
                baseline.centralHash == record.expectedCentralHash &&
                baseline.targetHash == desiredBlockHash
        }
    }

    /**
     * 把中断的受管双文件事务恢复到旧入口文件与旧 manifest。
     * 每个当前文件只允许处于“旧 Hash、新 Hash、不存在”三种可解释状态；其它 Hash 表示用户已修改，
     * 必须拒绝覆盖并保留持久化备份供人工处理。
     */
    private fun recoverInterruptedManagedGroup(
        records: List<SyncExecutionRecord>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ) {
        val first = records.first()
        val root = contexts.getValue(first.subscriptionId).projectRoot
        val manifestPath = requireNotNull(first.manifestPath) { "Rule 受管中断日志缺少 manifest 路径" }
        val backupDirectory = first.backupPath
        records.forEach { executionRepository.updateOperation(it.id, SyncExecutionStage.ROLLING_BACK) }
        restoreManagedRecoveryFile(
            root,
            first.targetPath,
            first.expectedPreviousContainerHash,
            first.expectedContainerHash,
            backupDirectory?.resolve("target.before"),
        )
        restoreManagedRecoveryFile(
            root,
            manifestPath,
            first.expectedManifestHash,
            first.desiredManifestHash,
            backupDirectory?.resolve("manifest.before"),
        )
        records.forEach { record ->
            cleanupRecoveryPaths(record, root)
            executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
        }
    }

    /**
     * 恢复中断的 Codex 三文件 Bundle。
     *
     * 变更成员和备份文件序号由计划 Hash 确定，临时文件名由稳定操作 ID 推导；任一现场 Hash 超出
     * “旧值/新值/不存在”集合都会停止自动恢复，避免覆盖中断后发生的人工编辑。
     */
    private fun recoverInterruptedReferenced(
        records: List<SyncExecutionRecord>,
        contexts: Map<String, SubscriptionPlanningContext>,
    ) {
        require(records.isNotEmpty()) { "Codex Guidance 中断恢复组不能为空" }
        records.forEach { executionRepository.updateOperation(it.id, SyncExecutionStage.ROLLING_BACK) }
        val first = records.first()
        val context = contexts.getValue(first.subscriptionId)
        val agentsPath = context.projectRoot.resolve(CODEX_AGENTS_RELATIVE_PATH).toAbsolutePath().normalize()
        val manifestPath = requireNotNull(first.manifestPath) { "Codex Guidance 中断日志缺少 manifest 路径" }
        val changed = buildList {
            records.forEach { record ->
                if (record.expectedTargetHash != record.desiredTargetHash) {
                    add(Triple(record.targetPath, record.expectedTargetHash, record.desiredTargetHash))
                }
            }
            if (first.expectedPreviousContainerHash != first.expectedContainerHash) {
                add(Triple(agentsPath, first.expectedPreviousContainerHash, first.expectedContainerHash))
            }
            if (first.expectedManifestHash != first.desiredManifestHash) {
                add(Triple(manifestPath, first.expectedManifestHash, first.desiredManifestHash))
            }
        }
        changed.asReversed().forEach { (path, oldHash, installedHash) ->
            val index = changed.indexOfFirst { it.first == path } + 1
            val backup = first.backupPath?.resolve("%02d-%s.before".format(index, path.fileName))
            restoreManagedRecoveryFile(context.projectRoot, path, oldHash, installedHash, backup)
            cleanupReferencedTemporaryPath(path, context.projectRoot, first.id)
        }
        records.forEach { record ->
            cleanupRecoveryPaths(record, context.projectRoot)
            executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
        }
    }

    /** 删除引用 Bundle 使用稳定 operation ID 生成的同父 staging/rollback；只允许项目或应用数据根内精确路径。 */
    private fun cleanupReferencedTemporaryPath(path: Path, projectRoot: Path, transactionId: String) {
        val boundaryRoot = controlledRootFor(path, projectRoot)
        listOf("staging", "rollback").forEach { kind ->
            val temporary = path.resolveSibling(".${path.fileName}.ai-sync-$kind-$transactionId")
            if (Files.exists(temporary, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(temporary, boundaryRoot)
        }
    }

    /** 恢复受管事务中的一个文件；备份复制到同父 staging 后再原子安装。 */
    private fun restoreManagedRecoveryFile(
        projectRoot: Path,
        path: Path,
        oldHash: String?,
        installedHash: String?,
        backup: Path?,
    ) {
        val boundaryRoot = controlledRootFor(path, projectRoot)
        safeFiles.validateTarget(boundaryRoot, path)
        val currentHash = if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) fileHasher.hashFile(path) else null
        require(currentHash == null || currentHash == oldHash || currentHash == installedHash) {
            "Rule 受管事务文件已被外部修改，拒绝自动恢复：$path"
        }
        if (currentHash == oldHash) return
        if (oldHash == null) {
            if (currentHash != null) safeFiles.deleteCreatedPath(path, boundaryRoot)
            safeFiles.deleteEmptyParents(path.parent, boundaryRoot)
            return
        }
        val verifiedBackup = backup?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
            ?: error("Rule 受管中断恢复缺少持久化备份：$path")
        require(fileHasher.hashFile(verifiedBackup) == oldHash) { "Rule 受管中断备份 Hash 不一致：$path" }
        if (currentHash != null) safeFiles.deleteCreatedPath(path, boundaryRoot)
        val staging = path.resolveSibling(".${path.fileName}.ai-sync-recovery-${UUID.randomUUID()}")
        Files.createDirectories(staging.parent)
        Files.copy(verifiedBackup, staging)
        try {
            mover.move(staging, path)
            require(fileHasher.hashFile(path) == oldHash) { "Rule 受管中断恢复后 Hash 不一致：$path" }
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
        }
    }

    /** 按日志恢复一条中断操作；当前文件若已被外部修改则拒绝覆盖。 */
    private fun recoverInterruptedOperation(record: SyncExecutionRecord, context: SubscriptionPlanningContext) {
        safeFiles.validateTarget(context.projectRoot, record.targetPath)
        executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLING_BACK)
        val target = record.targetPath.toAbsolutePath().normalize()
        val oldHash = record.expectedTargetHash
        val installedHash = record.actualTargetHash ?: record.actualContainerHash ?: record.expectedContainerHash
        val currentHash = if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hashFile(target) else null

        if (oldHash == null) {
            if (currentHash != null) {
                require(installedHash != null && currentHash == installedHash) {
                    "Rule CREATE 后目标已被外部修改，拒绝自动删除"
                }
                safeFiles.deleteCreatedPath(target, context.projectRoot)
            }
            safeFiles.deleteEmptyParents(target.parent, context.projectRoot)
        } else if (currentHash != oldHash) {
            require(currentHash == null || (installedHash != null && currentHash == installedHash)) {
                "Rule 中断目标 Hash 不属于旧版本或本次安装版本，拒绝覆盖"
            }
            restoreOldFile(record, context.projectRoot, oldHash, installedHash, currentHash)
        }
        if (oldHash != null) require(fileHasher.hashFile(target) == oldHash) { "Rule 中断恢复后旧文件 Hash 不一致" }
        cleanupRecoveryPaths(record, context.projectRoot)
        executionRepository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
    }

    /** 优先使用同父 rollback，缺失时使用持久化 backup 原子重建旧目标。 */
    private fun restoreOldFile(
        record: SyncExecutionRecord,
        projectRoot: Path,
        oldHash: String,
        installedHash: String?,
        currentHash: String?,
    ) {
        val target = record.targetPath.toAbsolutePath().normalize()
        val rollback = record.rollbackPath?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
        if (rollback != null && fileHasher.hashFile(rollback) == oldHash) {
            if (currentHash != null) safeFiles.deleteCreatedPath(target, projectRoot)
            mover.move(rollback, target)
            return
        }
        val backup = record.backupPath?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
            ?: error("Rule 中断恢复缺少有效 rollback 和持久化 backup")
        require(fileHasher.hashFile(backup) == oldHash) { "Rule 持久化备份 Hash 与执行前文件不一致" }
        if (currentHash != null) {
            require(installedHash != null) { "缺少本次安装 Hash，无法安全使用备份覆盖" }
            writer.restore(projectRoot, RuleFileWriteResult(target, backup, oldHash, installedHash))
        } else {
            val staging = target.resolveSibling(".${target.fileName}.ai-sync-recovery-${UUID.randomUUID()}")
            safeFiles.copyTree(backup, staging)
            try {
                mover.move(staging, target)
            } finally {
                if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            }
        }
    }

    /** 删除不再需要的项目或应用数据目录 staging/rollback；持久化 backup 始终保留。 */
    private fun cleanupRecoveryPaths(record: SyncExecutionRecord, projectRoot: Path) {
        listOfNotNull(
            record.stagingPath,
            record.rollbackPath,
            record.manifestStagingPath,
            record.manifestRollbackPath,
        ).forEach { path ->
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                safeFiles.deleteCreatedPath(path, controlledRootFor(path, projectRoot))
            }
        }
        if (record.ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
            cleanupReferencedTemporaryPath(record.targetPath, projectRoot, record.id)
            cleanupReferencedTemporaryPath(projectRoot.resolve(CODEX_AGENTS_RELATIVE_PATH), projectRoot, record.id)
            record.manifestPath?.let { cleanupReferencedTemporaryPath(it, projectRoot, record.id) }
        }
    }

    /**
     * 返回精确文件所属的最窄受控根。
     *
     * 项目正文与 AGENTS 必须留在项目根；manifest 只能位于应用数据根。测试夹具仍可把 manifest
     * 放在项目内，因此先匹配项目根。任何落在两者之外的日志路径都视为损坏数据并拒绝恢复。
     */
    private fun controlledRootFor(path: Path, projectRoot: Path): Path {
        val normalizedPath = path.toAbsolutePath().normalize()
        val normalizedProjectRoot = projectRoot.toAbsolutePath().normalize()
        return when {
            normalizedPath.startsWith(normalizedProjectRoot) -> normalizedProjectRoot
            normalizedPath.startsWith(normalizedApplicationDataRoot) -> normalizedApplicationDataRoot
            else -> error("Rule 恢复路径不属于项目或应用数据目录：$normalizedPath")
        }
    }

    /** 解析计划中 manifest 的独立安全边界；旧测试计划缺少字段时回退项目根。 */
    private fun manifestBoundaryRoot(manifestPath: Path?, projectRoot: Path): Path =
        manifestPath?.let { controlledRootFor(it, projectRoot) } ?: projectRoot.toAbsolutePath().normalize()

    /** 在任何写入前重新生成计划并验证授权、目标、Revision 和 canonical 内容。 */
    private fun preflight(
        plan: RuleSyncPlan,
        approval: RuleSyncExecutionApproval,
    ): Map<String, SubscriptionPlanningContext> {
        require(plan.operations.isNotEmpty()) { "Rule 计划没有可执行操作" }
        require(plan.operations.all(RuleSyncPlanOperation::executionSupported)) {
            "计划包含解析失败或缺少安全执行协议的 Rule 操作，禁止写入。"
        }
        require(plan.operations.groupBy(RuleSyncPlanOperation::targetPath).values.all { group ->
            group.size == 1 || group.all { it.managementMode == RuleTargetManagementMode.MANAGED_BLOCK }
        }) {
            "Rule 计划仅允许受管区块共享目标文件"
        }
        val eligibleTakeovers = plan.operations
            .filter { it.operationType == SyncOperationType.CONFLICT && it.state == SyncState.UNMANAGED }
            .mapTo(linkedSetOf(), RuleSyncPlanOperation::subscriptionId)
        require(approval.unmanagedOverwriteSubscriptionIds.all { it in eligibleTakeovers }) {
            "Rule 接管授权包含非 UNMANAGED 订阅"
        }
        val eligibleAgentsAppends = plan.operations
            .filter(RuleSyncPlanOperation::auxiliaryAppendApprovalRequired)
            .mapTo(linkedSetOf(), RuleSyncPlanOperation::subscriptionId)
        require(approval.agentsAppendSubscriptionIds.all { it in eligibleAgentsAppends }) {
            "AGENTS 追加授权包含当前无需追加的 Rule 订阅"
        }
        require(eligibleAgentsAppends.all { it in approval.agentsAppendSubscriptionIds }) {
            "AGENTS 人工片段需要逐卡确认后才能在文件末尾追加中央入口"
        }
        require(plan.operations.all { operation ->
            operation.operationType in EXECUTABLE_OPERATIONS || operation.subscriptionId in approval.unmanagedOverwriteSubscriptionIds
        }) { "Rule 计划包含未授权冲突或兼容性阻断，禁止写入" }

        // 受管入口文件允许一次只更新其中部分 Rule；按原订阅集合重建计划才能既保留其它区块，
        // 又避免项目中的无关订阅导致计划数量校验失败。
        val expectedSubscriptionIds = plan.operations.mapTo(linkedSetOf(), RuleSyncPlanOperation::subscriptionId)
        val fresh = planningService.buildPlan(plan.projectId, expectedSubscriptionIds)
        val freshById = fresh.operations.associateBy(RuleSyncPlanOperation::subscriptionId)
        require(freshById.size == plan.operations.size) { "Rule 订阅列表已变化，请重新生成计划" }
        plan.operations.forEach { expected ->
            val actual = freshById[expected.subscriptionId]
                ?: throw StaleSyncPlanException("Rule 订阅已移除或停用：${expected.artifactName}")
            if (!expected.sameSafetySnapshot(actual)) {
                throw StaleSyncPlanException("Rule 计划已过期，请重新预览：${expected.artifactName}")
            }
        }

        val contexts = subscriptionRepository.loadPlanningContexts(plan.projectId)
            .filter { it.artifactType == ArtifactType.RULE }
            .filter { it.subscription.id in expectedSubscriptionIds }
            .associateBy { it.subscription.id }
        require(contexts.keys == freshById.keys) { "Rule 规划上下文已变化，请重新生成计划" }
        contexts.values.forEach { context ->
            val actualCentralHash = managedSnapshotCodec.calculateContentHash(context.centralStoragePath)
            require(actualCentralHash == context.centralHash) { "中央 Rule 快照 Hash 已变化：${context.artifactName}" }
            safeFiles.validateTarget(context.projectRoot, context.projectRoot.resolve(context.subscription.targetRelativePath))
        }
        return contexts
    }

    /** 只比较影响授权和写入的安全字段；展示 warning 不参与计划身份。 */
    private fun RuleSyncPlanOperation.sameSafetySnapshot(other: RuleSyncPlanOperation): Boolean =
        artifactId == other.artifactId &&
            targetTool == other.targetTool &&
            targetPath == other.targetPath &&
            activeVersionId == other.activeVersionId &&
            operationType == other.operationType &&
            state == other.state &&
            centralHash == other.centralHash &&
            desiredTargetHash == other.desiredTargetHash &&
            targetHash == other.targetHash &&
            managementMode == other.managementMode &&
            containerHash == other.containerHash &&
            desiredContainerHash == other.desiredContainerHash &&
            manifestPath == other.manifestPath &&
            manifestHash == other.manifestHash &&
            desiredManifestHash == other.desiredManifestHash &&
            auxiliaryAppendApprovalRequired == other.auxiliaryAppendApprovalRequired &&
            executionSupported == other.executionSupported &&
            compatibility.allowed == other.compatibility.allowed

    /** Rule 成功基线分别保存中央 canonical Hash 与实际目标格式文件 Hash。 */
    private fun RuleSyncPlanOperation.toBaseline(actualTargetHash: String): SyncBaseline = SyncBaseline(
        subscriptionId = subscriptionId,
        artifactVersionId = activeVersionId,
        centralHash = centralHash,
        targetHash = actualTargetHash,
        syncedAt = Instant.now(),
    )

    /**
     * 一次物理安装及其补偿动作。
     *
     * 独立文件包含一条日志，受管容器包含共享目标下全部日志；[restore] 已绑定正确 writer 和项目边界，
     * 上层只需按列表倒序调用，避免误用单文件恢复器处理双文件事务。
     */
    private data class AppliedRuleWrite(
        val records: List<SyncExecutionRecord>,
        val result: RuleFileWriteResult,
        val restore: () -> Unit,
    )

    /** 受管物理写入和各订阅区块基线的内部返回值。 */
    private data class ManagedGroupExecution(
        val applied: AppliedRuleWrite?,
        val baselines: List<SyncBaseline>,
    )

    /** 执行前重新生成的受管入口文件、区块 Hash 和 manifest 字节。 */
    private data class ManagedPayload(
        val containerBytes: ByteArray,
        val containerHash: String,
        val blockHashes: Map<String, String>,
        val manifestBytes: ByteArray,
        val manifestHash: String,
    )

    /** 执行前重新生成的 Codex 三文件 Bundle；AGENTS 字节已包含保守人工现场策略。 */
    private data class ReferencedPayload(
        /** 订阅 ID 到确定性 Guidance 字节及 Hash。 */
        val guidance: Map<String, Pair<ByteArray, String>>,
        val agentsPath: Path,
        val agentsBytes: ByteArray,
        val agentsHash: String,
        val manifestPath: Path,
        val manifestBytes: ByteArray,
        val manifestHash: String,
    )

    /** 把 writer 的每个恢复检查点同步到通用 V7 日志。 */
    private class JournalRuleWriteObserver(
        private val repository: SyncExecutionRepository,
        private val record: SyncExecutionRecord,
        private val expectedInstalledHash: String,
    ) : RuleWriteStageObserver {
        override fun prepared(paths: RuleWriteRecoveryPaths) {
            repository.updateOperation(
                record.id,
                SyncExecutionStage.PREPARING,
                backupPath = paths.backupPath,
                stagingPath = paths.stagingPath,
                rollbackPath = paths.rollbackPath,
                expectedContainerHash = expectedInstalledHash,
            )
        }

        override fun backupVerified() {
            repository.updateOperation(record.id, SyncExecutionStage.BACKED_UP)
        }

        override fun stagingReady(installedHash: String) {
            repository.updateOperation(record.id, SyncExecutionStage.STAGING_READY, actualContainerHash = installedHash)
        }

        override fun targetMoved() {
            repository.updateOperation(record.id, SyncExecutionStage.TARGET_MOVED)
        }

        override fun newTargetInstalled(installedHash: String) {
            repository.updateOperation(record.id, SyncExecutionStage.NEW_TARGET_INSTALLED, actualContainerHash = installedHash)
        }

        override fun verified(result: RuleFileWriteResult) {
            repository.updateOperation(
                record.id,
                SyncExecutionStage.VERIFIED,
                actualTargetHash = result.installedHash,
                actualContainerHash = result.installedHash,
            )
        }

        override fun rollbackCompleted() {
            repository.updateOperation(record.id, SyncExecutionStage.ROLLED_BACK)
        }
    }

    /** 把同一共享目标的双文件阶段同步写入全部订阅日志，保证任一记录都可解释现场。 */
    private class JournalManagedRuleObserver(
        private val repository: SyncExecutionRepository,
        private val records: List<SyncExecutionRecord>,
        operations: List<RuleSyncPlanOperation>,
    ) : ManagedRuleContainerStageObserver {
        private val desiredBlockHashes = operations.associate { it.subscriptionId to it.desiredTargetHash }

        override fun prepared(paths: ManagedRuleRecoveryPaths) {
            records.forEach { record ->
                repository.updateOperation(
                    record.id,
                    SyncExecutionStage.PREPARING,
                    backupPath = paths.backupDirectory,
                    stagingPath = paths.targetStagingPath,
                    rollbackPath = paths.targetRollbackPath,
                    manifestStagingPath = paths.manifestStagingPath,
                    manifestRollbackPath = paths.manifestRollbackPath,
                )
            }
        }

        override fun backupsVerified() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.BACKED_UP) }
        }

        override fun stagingReady() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.STAGING_READY) }
        }

        override fun targetMoved() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.TARGET_MOVED) }
        }

        override fun targetInstalled(containerHash: String) {
            records.forEach {
                repository.updateOperation(it.id, SyncExecutionStage.NEW_TARGET_INSTALLED, actualContainerHash = containerHash)
            }
        }

        override fun manifestMoved() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.MANIFEST_MOVED) }
        }

        override fun manifestInstalled(manifestHash: String) {
            records.forEach {
                repository.updateOperation(it.id, SyncExecutionStage.MANIFEST_INSTALLED, actualManifestHash = manifestHash)
            }
        }

        override fun verified(result: ManagedRuleContainerWriteResult) {
            records.forEach { record ->
                repository.updateOperation(
                    record.id,
                    SyncExecutionStage.VERIFIED,
                    actualTargetHash = desiredBlockHashes.getValue(record.subscriptionId),
                    actualContainerHash = result.installedContainerHash,
                    actualManifestHash = result.installedManifestHash,
                )
            }
        }

        override fun rollbackCompleted() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.ROLLED_BACK) }
        }
    }

    /**
     * 把 Guidance Bundle 的危险阶段写入一条 Rule 操作日志。
     *
     * `backupPath` 保存整个 Bundle 备份目录；Guidance 与 manifest 的临时路径复用现有专栏，AGENTS
     * 临时路径由稳定 operation ID 和固定命名规则在恢复时推导，避免测试期数据库继续扩列。
     */
    private class JournalReferencedRuleObserver(
        private val repository: SyncExecutionRepository,
        private val records: List<SyncExecutionRecord>,
        operations: List<RuleSyncPlanOperation>,
        private val changes: List<ReferencedRuleBundleFileChange>,
    ) : ReferencedRuleBundleStageObserver {
        private val operationByTarget = operations.associateBy { it.targetPath.toAbsolutePath().normalize() }
        private val recordBySubscription = records.associateBy(SyncExecutionRecord::subscriptionId)

        override fun prepared(
            backupDirectory: Path,
            files: List<com.ttxp.aisync.infrastructure.ReferencedRuleBundleRecoveryPath>,
        ) {
            val byRole = changes.zip(files).associate { (change, paths) -> change.role to paths }
            val guidancePaths = changes.zip(files)
                .filter { (change, _) -> change.role == ReferencedRuleBundleFileRole.GUIDANCE }
                .associate { (change, paths) -> change.targetPath.toAbsolutePath().normalize() to paths }
            val manifest = byRole[ReferencedRuleBundleFileRole.MANIFEST]
            records.forEach { record ->
                val operation = operationByTarget.values.first { it.subscriptionId == record.subscriptionId }
                val guidance = guidancePaths[operation.targetPath.toAbsolutePath().normalize()]
                repository.updateOperation(
                    record.id,
                    SyncExecutionStage.PREPARING,
                    backupPath = backupDirectory,
                    stagingPath = guidance?.stagingPath,
                    rollbackPath = guidance?.rollbackPath,
                    manifestStagingPath = manifest?.stagingPath,
                    manifestRollbackPath = manifest?.rollbackPath,
                )
            }
        }

        override fun backupsVerified() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.BACKED_UP) }
        }

        override fun stagingReady() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.STAGING_READY) }
        }

        override fun fileInstalled(index: Int, installedHash: String) {
            when (changes[index].role) {
                ReferencedRuleBundleFileRole.GUIDANCE -> {
                    val operation = operationByTarget.getValue(changes[index].targetPath.toAbsolutePath().normalize())
                    repository.updateOperation(
                        recordBySubscription.getValue(operation.subscriptionId).id,
                        SyncExecutionStage.NEW_TARGET_INSTALLED,
                        actualTargetHash = installedHash,
                    )
                }
                ReferencedRuleBundleFileRole.AGENTS -> records.forEach {
                    repository.updateOperation(it.id, SyncExecutionStage.NEW_TARGET_INSTALLED, actualContainerHash = installedHash)
                }
                ReferencedRuleBundleFileRole.MANIFEST -> records.forEach {
                    repository.updateOperation(it.id, SyncExecutionStage.MANIFEST_INSTALLED, actualManifestHash = installedHash)
                }
                ReferencedRuleBundleFileRole.USER_MANIFEST,
                ReferencedRuleBundleFileRole.CURSOR_PLUGIN_MANIFEST,
                ReferencedRuleBundleFileRole.CURSOR_RULE,
                ReferencedRuleBundleFileRole.CLAUDE_RULE,
                -> error("项目级 Codex Bundle 观察器收到用户级 Rule 文件角色：${changes[index].role}")
            }
        }

        override fun verified(result: ReferencedRuleBundleWriteResult) {
            // 未变化的 Bundle 成员不会出现在 result.files，仍使用计划期望 Hash 记录完整提交身份。
            records.forEach { record ->
                repository.updateOperation(
                    record.id,
                    SyncExecutionStage.VERIFIED,
                    actualTargetHash = record.desiredTargetHash,
                    actualContainerHash = record.expectedContainerHash,
                    actualManifestHash = record.desiredManifestHash,
                )
            }
        }

        override fun rollbackCompleted() {
            records.forEach { repository.updateOperation(it.id, SyncExecutionStage.ROLLED_BACK) }
        }
    }

    companion object {
        /** Codex 模块化 Guidance 的固定辅助入口。 */
        private const val CODEX_AGENTS_RELATIVE_PATH: String = "AGENTS.md"

        /** 删除作业用空串持久化“目标不存在”，不会与合法 SHA-256 冲突。 */
        private const val REMOVED_TARGET_HASH: String = ""

        private val EXECUTABLE_OPERATIONS = setOf(
            SyncOperationType.CREATE,
            SyncOperationType.UPDATE,
            SyncOperationType.NO_CHANGE,
        )

        /** 使用默认用户数据库、备份目录和严格原子移动构造 Rule 执行服务。 */
        fun createDefault(): RuleSyncExecutionService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val applicationDataRoot = AppPaths.dataDirectory()
            val manifestCodec = RuleProjectManifestCodec(stateRoot = AppPaths.projectRuleStateDirectory())
            val planning = RuleSyncPlanningService(
                projectRepository = SqliteProjectRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
                subscriptionRepository = subscriptions,
                manifestCodec = manifestCodec,
            )
            return RuleSyncExecutionService(
                planningService = planning,
                subscriptionRepository = subscriptions,
                executionRepository = SqliteSyncExecutionRepository(database),
                manifestCodec = manifestCodec,
                applicationDataRoot = applicationDataRoot,
            )
        }
    }
}

/**
 * 当前确认窗口产生的一次性 Rule 高风险授权，不持久化。
 *
 * @property unmanagedOverwriteSubscriptionIds 允许接管 UNMANAGED Rule 正文的订阅 ID。
 * @property agentsAppendSubscriptionIds 允许保留人工 `AGENTS.md` 内容并在文件尾追加中央入口的订阅 ID；
 * 不能用于覆盖 Guidance 正文，执行前必须重新规划仍命中相同追加条件。
 */
data class RuleSyncExecutionApproval(
    val unmanagedOverwriteSubscriptionIds: Set<String> = emptySet(),
    val agentsAppendSubscriptionIds: Set<String> = emptySet(),
)

/**
 * 项目级 Rule 删除的一次性授权。
 *
 * [agentsDraft] 只驻留当前确认会话，不能写入 SQLite 或日志；执行器会用它重新规划，并在首次写盘前
 * 再次校验磁盘 `AGENTS.md` 仍等于草稿打开时的 Hash。
 */
data class RuleDeploymentRemovalApproval(
    val agentsDraft: RuleProjectAgentsEditDraft? = null,
)

/** 项目级 Rule 执行成功结果；方法抛异常表示已回滚或需要人工恢复。 */
data class RuleSyncExecutionResult(
    val projectId: String,
    val writes: List<RuleFileWriteResult>,
    val baselines: List<SyncBaseline>,
)

/** 一次项目级 Rule 安全移除成功后的摘要；不包含被删除的正文。 */
data class RuleDeploymentRemovalResult(
    val projectId: String,
    val removedSubscriptionId: String,
    val write: RuleFileWriteResult,
)

/**
 * Rule 执行服务的测试故障注入点。
 *
 * 生产默认实现无副作用；测试可在数据库基线已经提交、作业成功日志尚未完成的唯一窗口抛出不可被
 * `Exception` 捕获的模拟崩溃，以验证启动恢复不会错误回滚已提交的新版本。
 */
fun interface RuleSyncExecutionFaultInjector {
    fun afterBaselinesCommitted(jobId: String)

    companion object {
        val NONE = RuleSyncExecutionFaultInjector { _ -> }
    }
}
