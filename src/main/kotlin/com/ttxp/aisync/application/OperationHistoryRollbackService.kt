package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.OperationRollbackResult
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SyncExecutionRecord
import com.ttxp.aisync.domain.SyncExecutionStage
import com.ttxp.aisync.domain.SyncJob
import com.ttxp.aisync.domain.SyncJobStatus
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SyncExecutionRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * 根据完整操作日志和持久化 before 备份撤销已经成功的同步作业。
 *
 * 本服务只负责“用户主动撤销历史成功结果”，不替代三类执行器的失败补偿和启动恢复。调度层按
 * [ArtifactType] 明确进入 Skill 目录、MCP 共享文件或 Rule 独立/受管双文件协议；任何现场 Hash
 * 不等于本次安装结果时都拒绝覆盖，无法证明安全时保留 `REVERTING` 现场供用户检查或重试。
 * 文件全部恢复后，SQLite 在一个事务中恢复执行前基线并标记 `REVERTED`。批次跨项目时仍按项目
 * 作业逐个撤销，不伪装成文件系统无法提供的跨项目原子事务。
 */
class OperationHistoryRollbackService(
    private val executionRepository: SyncExecutionRepository,
    private val projectRepository: ProjectRepository,
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val folderOpener: LocalFolderOpener = LocalFolderOpener(),
    /** 项目 Rule manifest 所属的第二安全边界。 */
    applicationDataRoot: Path = AppPaths.dataDirectory(),
) {
    private val normalizedApplicationDataRoot = applicationDataRoot.toAbsolutePath().normalize()

    /**
     * 撤销一次操作日志批次中的全部成功项目作业。
     *
     * @param batchId 用户选择的稳定批次 ID，不接受路径。
     * @return 已按倒序完成撤销的项目作业 ID。
     * @throws IllegalStateException 批次不存在、含未终结/待人工恢复作业、属于旧日志、备份损坏、
     * 项目已移除或当前文件在同步后又被修改时抛出；FAILED/ROLLED_BACK 无净写入作业会被忽略。
     */
    fun rollbackBatch(batchId: String): OperationRollbackResult {
        val jobs = executionRepository.listJobsByBatchId(batchId)
        require(jobs.isNotEmpty()) { "找不到同步批次：$batchId" }
        val snapshots = jobs.map { job -> executionRepository.loadJob(job.id) }
        require(snapshots.all { (job, _) -> job.status in ROLLBACK_BATCH_TERMINAL_STATUSES }) {
            "该批次仍有执行中或待人工恢复的作业，不能发起历史回滚。"
        }
        // 混合批次后序协议失败时，FAILED/ROLLED_BACK 作业没有保留净写入，只撤销已成功的前序作业。
        val pending = snapshots.filter { (job, _) -> job.status in ROLLBACK_PENDING_STATUSES }
        require(pending.isNotEmpty()) { "该批次没有尚可撤销的成功作业。" }
        pending.forEach { (job, records) -> validateRollbackSnapshot(job, records) }

        val reverted = mutableListOf<String>()
        pending.asReversed().forEach { (job, records) ->
            executionRepository.updateJob(job.id, SyncJobStatus.REVERTING, "用户正在从操作日志撤销本次同步。")
            try {
                val project = projectRepository.findProject(job.projectId)
                    ?: error("同步项目已移除，无法验证回滚边界：${job.projectName}")
                when (job.artifactType) {
                    ArtifactType.SKILL -> rollbackSkillJob(job, records, project.rootPath)
                    ArtifactType.MCP -> rollbackMcpJob(job, records, project.rootPath)
                    ArtifactType.RULE -> rollbackRuleJob(job, records, project.rootPath)
                }
                // 文件均已恢复且 Hash 成立后，基线和日志在同一个 SQLite 事务中切回执行前快照。
                executionRepository.completeHistoricalRollback(job.id)
                cleanupHistoricalPaths(job, records, project.rootPath)
                reverted += job.id
            } catch (error: Exception) {
                runCatching {
                    executionRepository.updateJob(
                        job.id,
                        SyncJobStatus.REVERTING,
                        "历史回滚尚未完成：${error.message?.take(MAX_SAFE_ERROR_LENGTH) ?: "未知错误"}",
                    )
                }.onFailure(error::addSuppressed)
                throw error
            }
        }
        return OperationRollbackResult(batchId, reverted)
    }

    /** 打开当前批次的统一备份目录；目录不存在时不创建空目录冒充历史备份。 */
    fun openBatchBackupDirectory(batchId: String): Path {
        require(executionRepository.listJobsByBatchId(batchId).isNotEmpty()) { "找不到同步批次：$batchId" }
        val directory = SyncBackupLayout.batchDirectory(backupRoot, batchId)
        require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) { "该批次没有可打开的备份目录。" }
        return folderOpener.openFolderFor(directory)
    }

    /** 所有写盘前统一验证日志资格；证据不完整及已撤销/失败记录不能进入恢复分支。 */
    private fun validateRollbackSnapshot(job: SyncJob, records: List<SyncExecutionRecord>) {
        require(job.status in setOf(SyncJobStatus.SUCCEEDED, SyncJobStatus.REVERTING)) {
            "只有成功或正在续作撤销的同步作业可以回滚：${job.projectName}"
        }
        require(records.isNotEmpty() && records.all(SyncExecutionRecord::rollbackMetadataCaptured)) {
            "该同步记录创建于历史回滚功能启用前，缺少执行前基线快照，无法安全回滚。"
        }
        require(records.all {
            it.stage in setOf(SyncExecutionStage.SUCCEEDED, SyncExecutionStage.SKIPPED, SyncExecutionStage.REVERTING)
        }) {
            "同步操作日志不是完整成功终态，禁止历史回滚：${job.projectName}"
        }
        require(projectRepository.findProject(job.projectId) != null) { "同步项目已移除：${job.projectName}" }
        // 文件 Hash 可能在不同 Revision 间碰巧相同；同步基线也必须仍指向被撤销作业的安装结果。
        records.forEach(::validateInstalledBaseline)
        // 类型专属预检覆盖整个项目作业后才开始第一处 move，避免可提前发现的后序损坏造成部分恢复。
        val root = projectRepository.findProject(job.projectId)!!.rootPath
        when (job.artifactType) {
            ArtifactType.SKILL -> records.filterNot(::isSkipped).forEach { validatePathRestore(it, root, it.expectedTargetHash, it.actualTargetHash, it.backupPath) }
            ArtifactType.MCP -> validateMcpChain(records, root)
            ArtifactType.RULE -> validateRuleRecords(records, root)
        }
    }

    /** 当前基线必须与该条成功日志的 Revision、中央 Hash 和目标 Hash 完全一致。 */
    private fun validateInstalledBaseline(record: SyncExecutionRecord) {
        val current = requireNotNull(executionRepository.loadCurrentBaseline(record.subscriptionId)) {
            "当前同步基线已移除，无法撤销历史作业：${record.artifactName}"
        }
        val installedTargetHash = requireNotNull(record.actualTargetHash ?: record.expectedTargetHash) {
            "成功日志缺少可验证的安装后目标 Hash：${record.artifactName}"
        }
        require(
            current.artifactVersionId == record.activeVersionId &&
                current.centralHash == record.expectedCentralHash &&
                current.targetHash == installedTargetHash,
        ) { "订阅在该记录后又发生过同步，拒绝回滚旧记录：${record.artifactName}" }
    }

    /** Skill 一条日志对应一个完整目标目录，按操作倒序恢复。 */
    private fun rollbackSkillJob(job: SyncJob, records: List<SyncExecutionRecord>, projectRoot: Path) {
        records.asReversed().filterNot(::isSkipped).forEach { record ->
            restorePath(job, record, projectRoot, record.targetPath, record.expectedTargetHash, record.actualTargetHash, record.backupPath)
        }
    }

    /** MCP 同一共享文件按 Server 写入顺序逐步备份，必须严格倒序恢复每个中间文件版本。 */
    private fun rollbackMcpJob(job: SyncJob, records: List<SyncExecutionRecord>, projectRoot: Path) {
        records.filterNot(::isSkipped).groupBy { it.targetPath.toAbsolutePath().normalize() }.values.forEach { chain ->
            val target = chain.first().targetPath
            val currentHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hash(target) else null
            val states = listOf(chain.first().expectedContainerHash) + chain.map { it.installedContainerHash }
            val currentStateIndex = states.indexOf(currentHash)
            require(currentStateIndex >= 0) { "MCP 当前共享文件不属于本次写入链，拒绝继续回滚：$target" }
            // 状态索引 k 表示前 k 步仍然生效，只需从第 k 条记录继续倒序；已恢复的后序步骤不重复执行。
            chain.take(currentStateIndex).asReversed().forEach { record ->
                restorePath(
                    job,
                    record,
                    projectRoot,
                    record.targetPath,
                    record.expectedContainerHash,
                    requireNotNull(record.installedContainerHash) { "MCP 日志缺少逐步安装 Hash：${record.artifactName}" },
                    record.backupPath,
                )
            }
        }
    }

    /** Rule 独立文件逐条恢复；受管区块按共享入口分组，每组只恢复一次入口文件和 manifest。 */
    private fun rollbackRuleJob(job: SyncJob, records: List<SyncExecutionRecord>, projectRoot: Path) {
        val groups = records.filterNot(::isSkipped).groupBy { record ->
            when (record.ruleManagementMode) {
                RuleTargetManagementMode.MANAGED_BLOCK -> "managed:${record.targetPath.toAbsolutePath().normalize()}"
                RuleTargetManagementMode.REFERENCED_GUIDANCE -> "referenced:${record.targetPath.parent?.parent?.parent}"
                RuleTargetManagementMode.INDEPENDENT_FILE -> "independent:${record.id}"
            }
        }.values.toList()
        groups.asReversed().forEach { group ->
            val first = group.first()
            if (first.ruleManagementMode == RuleTargetManagementMode.INDEPENDENT_FILE) {
                restorePath(job, first, projectRoot, first.targetPath, first.expectedTargetHash, first.actualContainerHash, first.backupPath)
            } else if (first.ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
                referencedRestoreMembers(group, projectRoot).asReversed().forEach { member ->
                    restorePath(
                        job,
                        member.record,
                        projectRoot,
                        member.path,
                        member.oldHash,
                        member.installedHash,
                        member.backupPath,
                        manifest = member.manifest,
                    )
                }
            } else {
                val backupDirectory = requireNotNull(first.backupPath) { "受管 Rule 缺少双文件备份目录" }
                restorePath(
                    job,
                    first,
                    projectRoot,
                    first.targetPath,
                    first.expectedPreviousContainerHash,
                    first.actualContainerHash,
                    backupDirectory.resolve("target.before").takeIf { first.expectedPreviousContainerHash != null },
                )
                restorePath(
                    job,
                    first,
                    projectRoot,
                    requireNotNull(first.manifestPath) { "受管 Rule 缺少 manifest 路径" },
                    first.expectedManifestHash,
                    first.actualManifestHash,
                    backupDirectory.resolve("manifest.before").takeIf { first.expectedManifestHash != null },
                    manifest = true,
                )
                group.drop(1).forEach { record ->
                    executionRepository.updateOperation(record.id, SyncExecutionStage.REVERTING)
                }
            }
        }
    }

    /** 验证 MCP 同文件各步 Hash 可以首尾衔接，并验证最终现场和所有 before 备份。 */
    private fun validateMcpChain(records: List<SyncExecutionRecord>, projectRoot: Path) {
        records.filterNot(::isSkipped).groupBy { it.targetPath.toAbsolutePath().normalize() }.values.forEach { chain ->
            chain.zipWithNext().forEach { (previous, next) ->
                require(next.expectedContainerHash == previous.installedContainerHash) {
                    "MCP 共享文件逐步 Hash 无法衔接：${next.targetPath}"
                }
            }
            chain.forEach { record ->
                requireNotNull(record.installedContainerHash) { "MCP 日志缺少逐步安装 Hash：${record.artifactName}" }
                validateBackup(record.expectedContainerHash, record.backupPath)
            }
            val allowedStates = setOf(chain.first().expectedContainerHash) + chain.map { it.installedContainerHash }
            val currentHash = if (Files.exists(chain.last().targetPath, LinkOption.NOFOLLOW_LINKS)) {
                fileHasher.hash(chain.last().targetPath)
            } else {
                null
            }
            require(currentHash in allowedStates) { "MCP 共享文件不属于本次可恢复 Hash 链：${chain.last().targetPath}" }
        }
    }

    /** 验证 Rule 的独立文件或受管双文件现场；共享组只检查一次物理目标。 */
    private fun validateRuleRecords(records: List<SyncExecutionRecord>, projectRoot: Path) {
        records.filterNot(::isSkipped).groupBy { record ->
            when (record.ruleManagementMode) {
                RuleTargetManagementMode.MANAGED_BLOCK -> "managed:${record.targetPath.toAbsolutePath().normalize()}"
                RuleTargetManagementMode.REFERENCED_GUIDANCE -> "referenced:${record.targetPath.parent?.parent?.parent}"
                RuleTargetManagementMode.INDEPENDENT_FILE -> "independent:${record.id}"
            }
        }.values.forEach { group ->
            val first = group.first()
            if (first.ruleManagementMode == RuleTargetManagementMode.INDEPENDENT_FILE) {
                validatePathRestore(first, projectRoot, first.expectedTargetHash, first.actualContainerHash, first.backupPath)
            } else if (first.ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
                referencedRestoreMembers(group, projectRoot).forEach { member ->
                    validatePathRestore(
                        member.record,
                        projectRoot,
                        member.oldHash,
                        member.installedHash,
                        member.backupPath,
                        target = member.path,
                    )
                }
            } else {
                val backup = requireNotNull(first.backupPath) { "受管 Rule 缺少双文件备份目录" }
                validatePathRestore(
                    first,
                    projectRoot,
                    first.expectedPreviousContainerHash,
                    first.actualContainerHash,
                    backup.resolve("target.before").takeIf { first.expectedPreviousContainerHash != null },
                )
                validatePathRestore(
                    first,
                    projectRoot,
                    first.expectedManifestHash,
                    first.actualManifestHash,
                    backup.resolve("manifest.before").takeIf { first.expectedManifestHash != null },
                    target = requireNotNull(first.manifestPath),
                )
            }
        }
    }

    /**
     * 从单条引用协议日志重建实际发生变化的 Bundle 成员及其持久化 before 备份。
     * 序号必须与执行器的 Guidance → AGENTS → manifest 变更顺序一致，否则会读取到其它成员备份。
     */
    private fun referencedRestoreMembers(
        records: List<SyncExecutionRecord>,
        projectRoot: Path,
    ): List<ReferencedRestoreMember> {
        require(records.isNotEmpty()) { "Codex Guidance 历史恢复组不能为空" }
        val first = records.first()
        val backupDirectory = requireNotNull(first.backupPath) { "Codex Guidance 缺少 Bundle 备份目录" }
        val candidates = buildList {
            records.forEach { record ->
                add(ReferencedRestoreCandidate(record, record.targetPath, record.expectedTargetHash, record.desiredTargetHash, false))
            }
            add(ReferencedRestoreCandidate(
                first,
                projectRoot.resolve("AGENTS.md").toAbsolutePath().normalize(),
                first.expectedPreviousContainerHash,
                first.expectedContainerHash,
                false,
            ))
            add(ReferencedRestoreCandidate(
                first,
                requireNotNull(first.manifestPath) { "Codex Guidance 缺少 manifest 路径" },
                first.expectedManifestHash,
                first.desiredManifestHash,
                true,
            ))
        }.filter { it.oldHash != it.installedHash }
        return candidates.mapIndexed { index, candidate ->
            ReferencedRestoreMember(
                record = candidate.record,
                path = candidate.path,
                oldHash = candidate.oldHash,
                installedHash = candidate.installedHash,
                backupPath = backupDirectory.resolve("%02d-%s.before".format(index + 1, candidate.path.fileName))
                    .takeIf { candidate.oldHash != null },
                manifest = candidate.manifest,
            )
        }
    }

    /** 单路径恢复前同时验证项目或应用数据边界、当前新 Hash 和旧备份 Hash。 */
    private fun validatePathRestore(
        record: SyncExecutionRecord,
        projectRoot: Path,
        oldHash: String?,
        newHash: String?,
        backup: Path?,
        target: Path = record.targetPath,
    ) {
        safeFiles.validateTarget(controlledRootFor(target, projectRoot), target)
        requireNotNull(newHash) { "成功日志缺少安装后 Hash：${record.artifactName}" }
        validateCurrentHash(target, projectRoot, newHash, oldHash)
        validateBackup(oldHash, backup)
    }

    /** 旧 Hash 非空时必须存在完全匹配的持久化 before；CREATE 则必须没有伪造备份。 */
    private fun validateBackup(oldHash: String?, backup: Path?) {
        if (oldHash == null) return
        val path = requireNotNull(backup) { "历史回滚缺少 before 备份" }
        require(Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { "历史回滚备份不存在：$path" }
        require(fileHasher.hash(path) == oldHash) { "历史回滚备份 Hash 已变化：$path" }
    }

    /** 写盘前现场必须仍等于该成功操作最终安装的版本；用户后续修改一律阻断。 */
    private fun validateCurrentHash(target: Path, projectRoot: Path, newHash: String?, oldHash: String? = null) {
        safeFiles.validateTarget(controlledRootFor(target, projectRoot), target)
        val currentHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hash(target) else null
        require(newHash != null && currentHash in setOf(newHash, oldHash)) {
            "目标在同步成功后已变化，拒绝用历史备份覆盖：$target"
        }
    }

    /**
     * 把一个目录或普通文件恢复到旧 Hash。当前新版本先移入同父 rollback，旧备份经同父 staging
     * 校验后严格原子安装；CREATE 的旧状态是“不存在”，只移动当前新版本。中途退出时确定性路径
     * 保留新旧两份内容，用户再次点击回滚可以幂等续作。
     */
    private fun restorePath(
        job: SyncJob,
        record: SyncExecutionRecord,
        projectRoot: Path,
        targetPath: Path,
        oldHash: String?,
        newHash: String?,
        backupPath: Path?,
        manifest: Boolean = false,
    ) {
        val target = targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(controlledRootFor(target, projectRoot), target)
        val token = "${job.id.take(8)}-${record.id.take(8)}${if (manifest) "-manifest" else ""}"
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-history-staging-$token")
        val rollback = target.resolveSibling(".${target.fileName}.ai-sync-history-new-$token")
        val currentHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hash(target) else null
        if (currentHash == oldHash) return
        require(currentHash == newHash || currentHash == null && Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
            "目标已不属于本次同步版本，拒绝继续历史回滚：$target"
        }

        if (oldHash != null && !Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
            val backup = requireNotNull(backupPath) { "历史回滚缺少 before 备份：$target" }
            safeFiles.copyTree(backup, staging)
            require(fileHasher.hash(staging) == oldHash) { "历史回滚 staging Hash 不一致：$target" }
        }
        if (manifest) {
            executionRepository.updateOperation(
                record.id,
                SyncExecutionStage.REVERTING,
                manifestStagingPath = staging.takeIf { oldHash != null },
                manifestRollbackPath = rollback,
            )
        } else {
            executionRepository.updateOperation(
                record.id,
                SyncExecutionStage.REVERTING,
                stagingPath = staging.takeIf { oldHash != null },
                rollbackPath = rollback,
            )
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            require(!Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "历史回滚新版本暂存已存在：$rollback" }
            mover.move(target, rollback)
        }
        if (oldHash != null && !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) mover.move(staging, target)
        val restoredHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hash(target) else null
        require(restoredHash == oldHash) { "历史回滚后旧目标 Hash 不一致：$target" }
    }

    /** 数据库提交后清理同父临时新版本；持久化 before 备份永久保留供用户查看。 */
    private fun cleanupHistoricalPaths(job: SyncJob, records: List<SyncExecutionRecord>, projectRoot: Path) {
        records.filterNot(::isSkipped).forEach { record ->
            val targets = buildList {
                add(record.targetPath to false)
                if (record.ruleManagementMode == RuleTargetManagementMode.MANAGED_BLOCK) {
                    record.manifestPath?.let { add(it to true) }
                } else if (record.ruleManagementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE) {
                    add(projectRoot.resolve("AGENTS.md").toAbsolutePath().normalize() to false)
                    record.manifestPath?.let { add(it to true) }
                }
            }
            targets.forEach { (target, manifest) ->
                val token = "${job.id.take(8)}-${record.id.take(8)}${if (manifest) "-manifest" else ""}"
                listOf(
                    target.resolveSibling(".${target.fileName}.ai-sync-history-staging-$token"),
                    target.resolveSibling(".${target.fileName}.ai-sync-history-new-$token"),
                ).forEach { path ->
                    if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                        safeFiles.deleteCreatedPath(path, controlledRootFor(path, projectRoot))
                    }
                }
            }
        }
    }

    /**
     * 历史回滚只接受项目文件或应用数据中的项目 manifest。
     *
     * 先匹配项目根以兼容测试夹具；任何超出这两个精确根的数据库路径都按日志损坏处理。
     */
    private fun controlledRootFor(path: Path, projectRoot: Path): Path {
        val normalizedPath = path.toAbsolutePath().normalize()
        val normalizedProjectRoot = projectRoot.toAbsolutePath().normalize()
        return when {
            normalizedPath.startsWith(normalizedProjectRoot) -> normalizedProjectRoot
            normalizedPath.startsWith(normalizedApplicationDataRoot) -> normalizedApplicationDataRoot
            else -> error("历史回滚路径不属于项目或应用数据目录：$normalizedPath")
        }
    }

    private fun isSkipped(record: SyncExecutionRecord): Boolean = record.stage == SyncExecutionStage.SKIPPED

    /** 引用 Bundle 变更候选；未变化成员在编号前移除。 */
    private data class ReferencedRestoreCandidate(
        val record: SyncExecutionRecord,
        val path: Path,
        val oldHash: String?,
        val installedHash: String?,
        val manifest: Boolean,
    )

    /** 一条实际需要历史恢复的 Bundle 成员。 */
    private data class ReferencedRestoreMember(
        val record: SyncExecutionRecord,
        val path: Path,
        val oldHash: String?,
        val installedHash: String?,
        val backupPath: Path?,
        val manifest: Boolean,
    )

    private companion object {
        const val MAX_SAFE_ERROR_LENGTH = 500
        val ROLLBACK_PENDING_STATUSES = setOf(SyncJobStatus.SUCCEEDED, SyncJobStatus.REVERTING)
        val ROLLBACK_BATCH_TERMINAL_STATUSES = ROLLBACK_PENDING_STATUSES + setOf(
            SyncJobStatus.REVERTED,
            SyncJobStatus.FAILED,
            SyncJobStatus.ROLLED_BACK,
        )
    }
}
