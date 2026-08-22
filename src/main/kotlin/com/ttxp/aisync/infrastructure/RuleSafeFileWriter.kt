package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Codex、Cursor、Claude 单文件 Rule 的安全替换写入器。
 *
 * 固定协议为：项目边界与旧 Hash 复核 → 持久化旧文件备份 → 同父目录 staging 写入并解析 →
 * 严格原子移动旧文件到 rollback → 原子安装新文件 → 再次解析和 Hash 校验。任一步失败都会尽力恢复
 * 旧文件；写入器不修改同目录其它 Rule，也不合并目标未受管正文。
 */
class RuleSafeFileWriter(
    private val parser: RuleConfigurationParser = RuleConfigurationParser(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val faultInjector: RuleWriteFaultInjector = RuleWriteFaultInjector.NONE,
) {
    /**
     * 按请求安装一个完整目标 Rule 文件。
     *
     * @param request 包含项目边界、目标工具、预览旧 Hash、目标格式字节与期望新 Hash。
     * @param observer 正式执行服务用于在每个危险阶段前后持久化日志；独立测试可使用默认空观察器。
     * @return 旧/新 Hash、备份和目标路径。
     * @throws StaleRuleTargetException 目标在计划后变化时抛出，且不会创建备份或 staging。
     * @throws IllegalArgumentException 路径越界、目标不是普通文件或请求内容 Hash 不一致时抛出。
     * @throws IllegalStateException staging/安装后解析失败、原子移动失败或自动回滚失败时抛出。
     * 本方法不是并发入口；同一目标文件必须由上层按项目串行执行。
     */
    fun install(
        request: RuleFileWriteRequest,
        observer: RuleWriteStageObserver = RuleWriteStageObserver.NONE,
    ): RuleFileWriteResult {
        val projectRoot = request.projectRoot.toAbsolutePath().normalize()
        val target = request.targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(projectRoot, target)
        require(hashBytes(request.content) == request.expectedInstalledHash) { "Rule 请求内容 Hash 与计划不一致" }

        val existed = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        if (existed) require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) { "Rule 目标不是普通文件：$target" }
        val actualOldHash = if (existed) fileHasher.hashFile(target) else null
        if (actualOldHash != request.expectedTargetHash) {
            throw StaleRuleTargetException("Rule 目标在预览后已变化，请重新生成计划。")
        }

        val operationId = UUID.randomUUID().toString()
        val extension = target.fileName.toString().substringAfterLast('.', "md")
        val backupDirectory = request.backupBatchId?.let { batchId ->
            SyncBackupLayout.operationDirectory(
                backupRoot = backupRoot,
                batchId = batchId,
                jobId = requireNotNull(request.backupJobId) { "Rule 统一备份缺少作业 ID" },
                projectName = request.backupProjectName ?: projectRoot.fileName?.toString().orEmpty(),
                artifactType = ArtifactType.RULE,
                artifactName = request.artifactName ?: target.fileName.toString(),
                operationId = requireNotNull(request.backupOperationId) { "Rule 统一备份缺少操作 ID" },
            )
        } ?: backupRoot.resolve("rule").resolve(operationId)
        val backup = if (existed) backupDirectory.resolve("before.$extension") else null
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-staging-$operationId")
        val rollback = if (existed) target.resolveSibling(".${target.fileName}.ai-sync-rollback-$operationId") else null
        var oldMoved = false
        var newInstalled = false

        try {
            // 首次创建 Rule 没有 before 文件，仍保留空操作目录供批次级人工查看。
            Files.createDirectories(backupDirectory)
            // 先持久化所有恢复路径；观察器失败会在任何文件创建之前终止。
            observer.prepared(RuleWriteRecoveryPaths(backup, staging, rollback))
            backup?.let { path ->
                safeFiles.copyTree(target, path)
                require(fileHasher.hashFile(path) == actualOldHash) { "Rule 持久化备份 Hash 校验失败" }
            }
            observer.backupVerified()

            require(!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) { "Rule staging 路径已存在：$staging" }
            rollback?.let { path -> require(!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { "Rule rollback 路径已存在：$path" } }
            Files.createDirectories(target.parent)
            Files.write(staging, request.content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            validateWrittenRule(request.tool, staging, request.expectedInstalledHash)
            observer.stagingReady(request.expectedInstalledHash)

            if (existed) {
                mover.move(target, rollback!!)
                oldMoved = true
                observer.targetMoved()
            }
            mover.move(staging, target)
            newInstalled = true
            observer.newTargetInstalled(request.expectedInstalledHash)
            faultInjector.afterInstall(target)
            validateWrittenRule(request.tool, target, request.expectedInstalledHash)
            val result = RuleFileWriteResult(
                targetPath = target,
                backupPath = backup,
                previousHash = actualOldHash,
                installedHash = request.expectedInstalledHash,
            )
            observer.verified(result)
            rollback?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                ?.let { safeFiles.deleteCreatedPath(it, projectRoot) }
            return result
        } catch (writeError: Exception) {
            val rollbackError = runCatching {
                rollbackAfterFailure(projectRoot, target, staging, rollback, existed, oldMoved, newInstalled, actualOldHash)
            }.exceptionOrNull()
            if (rollbackError != null) {
                writeError.addSuppressed(rollbackError)
                throw IllegalStateException("Rule 写入失败且自动回滚未完成，持久化备份已保留：$backup", writeError)
            }
            runCatching { observer.rollbackCompleted() }.onFailure(writeError::addSuppressed)
            throw writeError
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            safeFiles.deleteEmptyParents(target.parent, projectRoot)
        }
    }

    /**
     * 安全移除一个仍等于可信同步基线的独立 Rule 文件。
     *
     * 删除前先创建并校验持久化 before 备份，再把目标以严格 `ATOMIC_MOVE` 移到同父 rollback。目标
     * 不存在的终态验证和日志回调全部成功后才清理 rollback；任一步失败都会原子放回旧文件。
     *
     * @param request 项目边界、目标路径、预览 Hash 与统一备份身份；目标必须在调用时存在。
     * @param observer 复用 Rule 作业阶段日志；删除完成以空安装 Hash 表示。
     * @return 可由 [restore] 恢复的删除结果，`installedHash` 固定为空串。
     */
    fun remove(
        request: RuleFileRemovalRequest,
        observer: RuleWriteStageObserver = RuleWriteStageObserver.NONE,
    ): RuleFileWriteResult {
        val projectRoot = request.projectRoot.toAbsolutePath().normalize()
        val target = request.targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(projectRoot, target)
        require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) { "待删除 Rule 目标不是普通文件：$target" }
        val actualHash = fileHasher.hashFile(target)
        if (actualHash != request.expectedTargetHash) {
            throw StaleRuleTargetException("Rule 目标在删除预览后已变化，请重新生成计划。")
        }

        val operationId = UUID.randomUUID().toString()
        val extension = target.fileName.toString().substringAfterLast('.', "md")
        val backupDirectory = request.backupBatchId?.let { batchId ->
            SyncBackupLayout.operationDirectory(
                backupRoot = backupRoot,
                batchId = batchId,
                jobId = requireNotNull(request.backupJobId) { "Rule 删除统一备份缺少作业 ID" },
                projectName = request.backupProjectName ?: projectRoot.fileName?.toString().orEmpty(),
                artifactType = ArtifactType.RULE,
                artifactName = request.artifactName ?: target.fileName.toString(),
                operationId = requireNotNull(request.backupOperationId) { "Rule 删除统一备份缺少操作 ID" },
            )
        } ?: backupRoot.resolve("rule-removal").resolve(operationId)
        val backup = backupDirectory.resolve("before.$extension")
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-removal-staging-$operationId")
        val rollback = target.resolveSibling(".${target.fileName}.ai-sync-removal-rollback-$operationId")
        var moved = false
        try {
            Files.createDirectories(backupDirectory)
            observer.prepared(RuleWriteRecoveryPaths(backup, staging, rollback))
            safeFiles.copyTree(target, backup)
            require(fileHasher.hashFile(backup) == actualHash) { "Rule 删除持久化备份 Hash 校验失败" }
            observer.backupVerified()
            require(!Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "Rule 删除 rollback 路径已存在：$rollback" }
            observer.stagingReady(REMOVED_TARGET_HASH)
            mover.move(target, rollback)
            moved = true
            observer.targetMoved()
            require(!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "Rule 原子移除后目标仍然存在：$target" }
            observer.newTargetInstalled(REMOVED_TARGET_HASH)
            val result = RuleFileWriteResult(target, backup, actualHash, REMOVED_TARGET_HASH)
            observer.verified(result)
            safeFiles.deleteCreatedPath(rollback, projectRoot)
            return result
        } catch (error: Exception) {
            val rollbackError = runCatching {
                if (moved && !Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
                    mover.move(rollback, target)
                }
                require(fileHasher.hashFile(target) == actualHash) { "Rule 删除失败补偿后的旧文件 Hash 不一致" }
            }.exceptionOrNull()
            if (rollbackError != null) {
                error.addSuppressed(rollbackError)
                throw IllegalStateException("Rule 删除失败且自动回滚未完成，持久化备份已保留：$backup", error)
            }
            runCatching { observer.rollbackCompleted() }.onFailure(error::addSuppressed)
            throw error
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            safeFiles.deleteEmptyParents(target.parent, projectRoot)
        }
    }

    /**
     * 使用 [install] 结果恢复一次已成功安装的目标。
     *
     * 只有当前文件仍等于本次安装 Hash 才允许恢复；若用户在安装后再次编辑，拒绝覆盖并保留现场。
     * 持久化备份不会删除，便于审计和人工恢复。
     */
    fun restore(projectRoot: Path, result: RuleFileWriteResult) {
        val root = projectRoot.toAbsolutePath().normalize()
        val target = result.targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(root, target)
        val currentHash = if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hashFile(target) else null
        val installedStateMatches = if (result.installedHash.isEmpty()) currentHash == null else currentHash == result.installedHash
        if (!installedStateMatches) {
            throw StaleRuleTargetException("Rule 在安装成功后又被修改，拒绝自动覆盖恢复现场。")
        }
        if (result.backupPath == null) {
            safeFiles.deleteCreatedPath(target, root)
            safeFiles.deleteEmptyParents(target.parent, root)
            return
        }

        val backup = result.backupPath.toAbsolutePath().normalize()
        require(Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) { "Rule 持久化备份不存在：$backup" }
        require(fileHasher.hashFile(backup) == result.previousHash) { "Rule 持久化备份 Hash 已变化" }
        val restoreId = UUID.randomUUID().toString()
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-restore-$restoreId")
        val failedVersion = target.resolveSibling(".${target.fileName}.ai-sync-failed-$restoreId")
        safeFiles.copyTree(backup, staging)
        try {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) mover.move(target, failedVersion)
            mover.move(staging, target)
            require(fileHasher.hashFile(target) == result.previousHash) { "Rule 补偿恢复后旧文件 Hash 不一致" }
            safeFiles.deleteCreatedPath(failedVersion, root)
        } catch (error: Exception) {
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.exists(failedVersion, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { mover.move(failedVersion, target) }.onFailure(error::addSuppressed)
            }
            throw error
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
        }
    }

    /** staging 和正式目标均执行工具格式解析与精确文件 Hash 校验。 */
    private fun validateWrittenRule(tool: ToolType, path: Path, expectedHash: String) {
        parser.parse(tool, path)
        require(fileHasher.hashFile(path) == expectedHash) { "Rule 写后 Hash 校验失败" }
    }

    /** writer 内部失败补偿；旧目标恢复后必须与预览 Hash 一致。 */
    private fun rollbackAfterFailure(
        projectRoot: Path,
        target: Path,
        staging: Path,
        rollback: Path?,
        existed: Boolean,
        oldMoved: Boolean,
        newInstalled: Boolean,
        expectedOldHash: String?,
    ) {
        if (newInstalled && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(target, projectRoot)
        if (existed && oldMoved) {
            require(rollback != null && Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "Rule rollback 文件不存在" }
            mover.move(rollback, target)
            require(fileHasher.hashFile(target) == expectedOldHash) { "Rule 回滚后旧文件 Hash 不一致" }
        }
        if (!existed && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(target, projectRoot)
        if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
    }

    /** 对内存字节计算 SHA-256，执行前先证明请求内容与计划一致。 */
    private fun hashBytes(content: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(content)
        .joinToString("") { "%02x".format(it) }
}

/** 独立 Rule 文件删除请求；[expectedTargetHash] 必须来自当前订阅可信基线并在移动前重新复核。 */
data class RuleFileRemovalRequest(
    val projectRoot: Path,
    val targetPath: Path,
    val expectedTargetHash: String,
    val artifactName: String? = null,
    val backupBatchId: String? = null,
    val backupJobId: String? = null,
    val backupOperationId: String? = null,
    val backupProjectName: String? = null,
)

/** Rule 安全写入请求；[expectedTargetHash] 为 null 表示目标在执行前必须不存在。 */
data class RuleFileWriteRequest(
    val projectRoot: Path,
    val tool: ToolType,
    val targetPath: Path,
    val content: ByteArray,
    val expectedTargetHash: String?,
    val expectedInstalledHash: String,
    /** 仅用于生成用户可浏览的统一备份目录；正文和路径不进入普通日志。 */
    val artifactName: String? = null,
    val backupBatchId: String? = null,
    val backupJobId: String? = null,
    val backupOperationId: String? = null,
    /** 操作日志中的项目显示名，仅参与可浏览备份目录命名；为空时回退项目根目录名。 */
    val backupProjectName: String? = null,
)

/** Rule 写入结果；持久化备份在成功后保留。 */
data class RuleFileWriteResult(
    val targetPath: Path,
    val backupPath: Path?,
    val previousHash: String?,
    val installedHash: String,
)

/** 目标在预览后或安装后发生外部变化。 */
class StaleRuleTargetException(message: String) : IllegalStateException(message)

/** 空串是删除作业的“不存在”身份；合法 SHA-256 始终为 64 位十六进制，不会与其冲突。 */
private const val REMOVED_TARGET_HASH: String = ""

/** 测试专用安装后故障注入点；生产默认无副作用。 */
fun interface RuleWriteFaultInjector {
    fun afterInstall(target: Path)

    companion object {
        val NONE = RuleWriteFaultInjector { _ -> }
    }
}

/** writer 开始前确定的恢复路径；全部由内部 UUID 构造。 */
data class RuleWriteRecoveryPaths(
    val backupPath: Path?,
    val stagingPath: Path,
    val rollbackPath: Path?,
)

/**
 * Rule 写入阶段观察器；正式执行服务用它同步持久化每个危险动作，回调失败会触发 writer 回滚。
 */
interface RuleWriteStageObserver {
    fun prepared(paths: RuleWriteRecoveryPaths)
    fun backupVerified()
    fun stagingReady(installedHash: String)
    fun targetMoved()
    fun newTargetInstalled(installedHash: String)
    fun verified(result: RuleFileWriteResult)
    fun rollbackCompleted()

    companion object {
        val NONE = object : RuleWriteStageObserver {
            override fun prepared(paths: RuleWriteRecoveryPaths) = Unit
            override fun backupVerified() = Unit
            override fun stagingReady(installedHash: String) = Unit
            override fun targetMoved() = Unit
            override fun newTargetInstalled(installedHash: String) = Unit
            override fun verified(result: RuleFileWriteResult) = Unit
            override fun rollbackCompleted() = Unit
        }
    }
}
