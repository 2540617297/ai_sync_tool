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
 * 原子安装 Codex/Claude 共享入口文件及项目 Rule manifest。
 *
 * 两个文件无法由普通文件系统提供真正的跨文件原子提交，因此这里采用“持久化双备份 + 同目录原子
 * 替换 + 失败补偿”的小型事务协议。入口文件和 manifest 全部校验成功后才返回；任一步失败会把两者
 * 恢复到执行前 Hash。进程异常退出时，上层可依据 [ManagedRuleContainerWriteResult] 等价字段和持久化
 * 备份目录继续恢复，不能只修复其中一个文件。
 */
class ManagedRuleContainerWriter(
    private val parser: RuleConfigurationParser = RuleConfigurationParser(),
    private val blockCodec: ManagedRuleBlockCodec = ManagedRuleBlockCodec(),
    private val manifestCodec: RuleProjectManifestCodec = RuleProjectManifestCodec(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val faultInjector: ManagedRuleWriteFaultInjector = ManagedRuleWriteFaultInjector.NONE,
) {
    /**
     * 安装一次受管容器事务。
     *
     * @param request 包含入口文件、manifest 的旧 Hash、新字节和新 Hash；旧 Hash 为 null 表示文件必须不存在。
     * @param observer 在每个危险阶段把恢复路径和实际 Hash 写入 SQLite；回调失败同样触发完整补偿。
     * @return 可用于同一项目事务后续失败补偿的双文件结果；持久化备份不会自动删除。
     * @throws StaleRuleTargetException 任一现场文件相对预览发生变化时抛出，且不会开始替换。
     * @throws IllegalStateException 写入、解析、Hash 校验或补偿失败时抛出。
     */
    fun install(
        request: ManagedRuleContainerWriteRequest,
        observer: ManagedRuleContainerStageObserver = ManagedRuleContainerStageObserver.NONE,
    ): ManagedRuleContainerWriteResult {
        val root = request.projectRoot.toAbsolutePath().normalize()
        val manifestRoot = request.manifestRoot.toAbsolutePath().normalize()
        val target = request.targetPath.toAbsolutePath().normalize()
        val manifest = request.manifestPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(root, target)
        // 项目入口和应用状态清单属于两个受控根；分别校验，禁止用共同父目录扩大写入边界。
        safeFiles.validateTarget(manifestRoot, manifest)
        require(target != manifest) { "Rule 入口文件与 manifest 不能是同一个文件" }
        require(hash(request.targetContent) == request.expectedInstalledContainerHash) { "Rule 容器字节与计划 Hash 不一致" }
        require(hash(request.manifestContent) == request.expectedInstalledManifestHash) { "Rule manifest 字节与计划 Hash 不一致" }
        // 在创建任何恢复文件前验证内容语法，避免把明显无效的请求带入事务阶段。
        blockCodec.parse(request.targetContent)
        manifestCodec.decode(request.manifestContent)

        val targetOldHash = currentHash(target)
        val manifestOldHash = currentHash(manifest)
        if (targetOldHash != request.expectedPreviousContainerHash || manifestOldHash != request.expectedPreviousManifestHash) {
            throw StaleRuleTargetException("Rule 入口文件或 manifest 在预览后已变化，请重新生成计划。")
        }

        val transactionId = UUID.randomUUID().toString()
        val backupDirectory = request.backupBatchId?.let { batchId ->
            SyncBackupLayout.operationDirectory(
                backupRoot = backupRoot,
                batchId = batchId,
                jobId = requireNotNull(request.backupJobId) { "受管 Rule 统一备份缺少作业 ID" },
                projectName = request.backupProjectName ?: root.fileName?.toString().orEmpty(),
                artifactType = ArtifactType.RULE,
                artifactName = request.artifactName ?: target.fileName.toString(),
                operationId = requireNotNull(request.backupOperationId) { "受管 Rule 统一备份缺少操作 ID" },
            )
        } ?: backupRoot.resolve("rule-managed").resolve(transactionId)
        val targetBackup = backupDirectory.resolve("target.before")
        val manifestBackup = backupDirectory.resolve("manifest.before")
        val targetStaging = sibling(target, "staging", transactionId)
        val targetRollback = targetOldHash?.let { sibling(target, "rollback", transactionId) }
        val manifestStaging = sibling(manifest, "staging", transactionId)
        val manifestRollback = manifestOldHash?.let { sibling(manifest, "rollback", transactionId) }
        val paths = ManagedRuleRecoveryPaths(
            backupDirectory,
            targetStaging,
            targetRollback,
            manifestStaging,
            manifestRollback,
        )
        var targetMoved = false
        var targetInstalled = false
        var manifestMoved = false
        var manifestInstalled = false

        try {
            // 观察器必须先拿到所有路径；若此时进程退出，恢复器知道事务尚未触碰项目文件。
            observer.prepared(paths)
            Files.createDirectories(backupDirectory)
            if (targetOldHash != null) copyAndVerify(target, targetBackup, targetOldHash)
            if (manifestOldHash != null) copyAndVerify(manifest, manifestBackup, manifestOldHash)
            observer.backupsVerified()
            faultInjector.afterBackupsVerified(backupDirectory)

            writeStaging(targetStaging, request.targetContent)
            validateTarget(request.tool, targetStaging, request.expectedInstalledContainerHash)
            writeStaging(manifestStaging, request.manifestContent)
            validateManifest(manifestStaging, request.expectedInstalledManifestHash)
            observer.stagingReady()

            if (targetOldHash != null) {
                mover.move(target, requireNotNull(targetRollback))
                targetMoved = true
                observer.targetMoved()
                faultInjector.afterTargetMoved(target)
            }
            mover.move(targetStaging, target)
            targetInstalled = true
            observer.targetInstalled(request.expectedInstalledContainerHash)
            faultInjector.afterTargetInstalled(target)

            if (manifestOldHash != null) {
                mover.move(manifest, requireNotNull(manifestRollback))
                manifestMoved = true
                observer.manifestMoved()
                faultInjector.afterManifestMoved(manifest)
            }
            mover.move(manifestStaging, manifest)
            manifestInstalled = true
            observer.manifestInstalled(request.expectedInstalledManifestHash)
            faultInjector.afterManifestInstalled(manifest)

            validateTarget(request.tool, target, request.expectedInstalledContainerHash)
            validateManifest(manifest, request.expectedInstalledManifestHash)
            val result = ManagedRuleContainerWriteResult(
                targetPath = target,
                manifestPath = manifest,
                backupDirectory = backupDirectory,
                previousContainerHash = targetOldHash,
                installedContainerHash = request.expectedInstalledContainerHash,
                previousManifestHash = manifestOldHash,
                installedManifestHash = request.expectedInstalledManifestHash,
                manifestRoot = manifestRoot,
            )
            observer.verified(result)
            listOfNotNull(targetRollback, manifestRollback).forEach { rollback ->
                // 两个正式文件已经完成解析与 Hash 校验；临时旧版本清理失败不能反向触发半套补偿。
                // 持久化 backup 仍是恢复依据，遗留的隐藏 rollback 可由启动恢复路径安全清理。
                if (Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
                    val boundaryRoot = if (rollback == manifestRollback) manifestRoot else root
                    runCatching { safeFiles.deleteCreatedPath(rollback, boundaryRoot) }
                }
            }
            return result
        } catch (error: Exception) {
            val rollbackError = runCatching {
                rollbackFailedInstall(
                    root,
                    manifestRoot,
                    target,
                    manifest,
                    targetStaging,
                    manifestStaging,
                    targetRollback,
                    manifestRollback,
                    targetOldHash,
                    manifestOldHash,
                    targetMoved,
                    targetInstalled,
                    manifestMoved,
                    manifestInstalled,
                )
            }.exceptionOrNull()
            if (rollbackError != null) {
                error.addSuppressed(rollbackError)
                throw IllegalStateException("Rule 受管容器写入失败且双文件补偿未完成，备份已保留：$backupDirectory", error)
            }
            runCatching { observer.rollbackCompleted() }.onFailure(error::addSuppressed)
            throw error
        } finally {
            listOf(targetStaging, manifestStaging).forEach { staging ->
                if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            }
            safeFiles.deleteEmptyParents(manifest.parent, manifestRoot)
            safeFiles.deleteEmptyParents(target.parent, root)
        }
    }

    /**
     * 把一次已成功的双文件安装恢复到执行前状态。
     *
     * 只有入口文件和 manifest 都仍等于本次安装 Hash 时才允许补偿；任一文件被用户再次修改都会拒绝
     * 覆盖。恢复本身同样保留两个新文件的临时副本，第二步失败时会重新装回新版本。
     */
    fun restore(projectRoot: Path, result: ManagedRuleContainerWriteResult) {
        val root = projectRoot.toAbsolutePath().normalize()
        val manifestRoot = result.manifestRoot.toAbsolutePath().normalize()
        safeFiles.validateTarget(root, result.targetPath)
        safeFiles.validateTarget(manifestRoot, result.manifestPath)
        require(currentHash(result.targetPath) == result.installedContainerHash) {
            "Rule 入口文件在安装后被修改，拒绝自动恢复。"
        }
        require(currentHash(result.manifestPath) == result.installedManifestHash) {
            "Rule manifest 在安装后被修改，拒绝自动恢复。"
        }

        val restoreId = UUID.randomUUID().toString()
        val targetOldStaging = prepareOldStaging(
            result.targetPath,
            result.backupDirectory.resolve("target.before"),
            result.previousContainerHash,
            restoreId,
        )
        val manifestOldStaging = prepareOldStaging(
            result.manifestPath,
            result.backupDirectory.resolve("manifest.before"),
            result.previousManifestHash,
            restoreId,
        )
        val targetFailed = sibling(result.targetPath, "failed", restoreId)
        val manifestFailed = sibling(result.manifestPath, "failed", restoreId)
        var targetOldInstalled = false
        var manifestOldInstalled = false
        try {
            mover.move(result.targetPath, targetFailed)
            mover.move(result.manifestPath, manifestFailed)
            targetOldStaging?.let { mover.move(it, result.targetPath); targetOldInstalled = true }
            manifestOldStaging?.let { mover.move(it, result.manifestPath); manifestOldInstalled = true }
            require(currentHash(result.targetPath) == result.previousContainerHash) { "Rule 入口文件恢复 Hash 不一致" }
            require(currentHash(result.manifestPath) == result.previousManifestHash) { "Rule manifest 恢复 Hash 不一致" }
        } catch (error: Exception) {
            // 若恢复旧版本的任一步失败，先删除已装回的旧文件，再把两个已知新版本放回，避免留下混合状态。
            if (targetOldInstalled && Files.exists(result.targetPath, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { safeFiles.deleteCreatedPath(result.targetPath, root) }.onFailure(error::addSuppressed)
            }
            if (manifestOldInstalled && Files.exists(result.manifestPath, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { safeFiles.deleteCreatedPath(result.manifestPath, manifestRoot) }.onFailure(error::addSuppressed)
            }
            if (!Files.exists(result.targetPath, LinkOption.NOFOLLOW_LINKS) && Files.exists(targetFailed, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { mover.move(targetFailed, result.targetPath) }.onFailure(error::addSuppressed)
            }
            if (!Files.exists(result.manifestPath, LinkOption.NOFOLLOW_LINKS) && Files.exists(manifestFailed, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { mover.move(manifestFailed, result.manifestPath) }.onFailure(error::addSuppressed)
            }
            throw error
        } finally {
            listOfNotNull(targetOldStaging, manifestOldStaging).forEach { staging ->
                if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            }
        }
        // 到这里两个旧版本已经验证完成；清理失败只会留下已知新版本的临时副本，不能再触发反向切换。
        safeFiles.deleteCreatedPath(targetFailed, root)
        safeFiles.deleteCreatedPath(manifestFailed, manifestRoot)
        safeFiles.deleteEmptyParents(result.manifestPath.parent, manifestRoot)
        safeFiles.deleteEmptyParents(result.targetPath.parent, root)
    }

    /** 从持久化备份准备旧版本 staging；旧文件原本不存在时返回 null。 */
    private fun prepareOldStaging(target: Path, backup: Path, oldHash: String?, restoreId: String): Path? {
        if (oldHash == null) return null
        require(Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) { "Rule 受管事务备份不存在：$backup" }
        require(fileHasher.hashFile(backup) == oldHash) { "Rule 受管事务备份 Hash 已变化：$backup" }
        val staging = sibling(target, "restore", restoreId)
        Files.createDirectories(staging.parent)
        Files.copy(backup, staging)
        return staging
    }

    /** 安装途中失败时按 manifest、入口文件的逆序恢复，且复核两个旧 Hash。 */
    private fun rollbackFailedInstall(
        root: Path,
        manifestRoot: Path,
        target: Path,
        manifest: Path,
        targetStaging: Path,
        manifestStaging: Path,
        targetRollback: Path?,
        manifestRollback: Path?,
        targetOldHash: String?,
        manifestOldHash: String?,
        targetMoved: Boolean,
        targetInstalled: Boolean,
        manifestMoved: Boolean,
        manifestInstalled: Boolean,
    ) {
        if (manifestInstalled && Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            safeFiles.deleteCreatedPath(manifest, manifestRoot)
        }
        if (manifestMoved) mover.move(requireNotNull(manifestRollback), manifest)
        if (targetInstalled && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(target, root)
        if (targetMoved) mover.move(requireNotNull(targetRollback), target)
        if (Files.exists(targetStaging, LinkOption.NOFOLLOW_LINKS)) Files.delete(targetStaging)
        if (Files.exists(manifestStaging, LinkOption.NOFOLLOW_LINKS)) Files.delete(manifestStaging)
        require(currentHash(target) == targetOldHash) { "Rule 入口文件自动回滚 Hash 不一致" }
        require(currentHash(manifest) == manifestOldHash) { "Rule manifest 自动回滚 Hash 不一致" }
    }

    /** 写入同父目录 staging，CREATE_NEW 防止误覆盖外部文件或上次异常现场。 */
    private fun writeStaging(path: Path, content: ByteArray) {
        require(!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { "Rule staging 已存在：$path" }
        Files.createDirectories(path.parent)
        Files.write(path, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    }

    /** 入口文件必须同时满足工具解析、受管标记解析和完整 Hash 校验。 */
    private fun validateTarget(tool: ToolType, path: Path, expectedHash: String) {
        parser.parse(tool, path)
        blockCodec.parse(Files.readAllBytes(path))
        require(fileHasher.hashFile(path) == expectedHash) { "Rule 入口文件写后 Hash 校验失败" }
    }

    /** manifest 必须满足严格 schema v1 解码和完整 Hash 校验。 */
    private fun validateManifest(path: Path, expectedHash: String) {
        manifestCodec.decode(Files.readAllBytes(path))
        require(fileHasher.hashFile(path) == expectedHash) { "Rule manifest 写后 Hash 校验失败" }
    }

    /** 复制旧文件到持久化备份，并立即复核 Hash，备份失败时不会移动项目文件。 */
    private fun copyAndVerify(source: Path, backup: Path, expectedHash: String) {
        Files.createDirectories(backup.parent)
        Files.copy(source, backup)
        require(fileHasher.hashFile(backup) == expectedHash) { "Rule 受管事务持久化备份 Hash 校验失败" }
    }

    /** 文件不存在返回 null；存在但不是无符号链接普通文件时拒绝管理。 */
    private fun currentHash(path: Path): String? {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Rule 受管事务目标不是普通文件：$path" }
        return fileHasher.hashFile(path)
    }

    /** 所有临时路径均由内部 UUID 构造，且与目标同父目录以满足严格原子移动要求。 */
    private fun sibling(target: Path, kind: String, id: String): Path =
        target.resolveSibling(".${target.fileName}.ai-sync-$kind-$id")

    /** 对调用方字节计算固定 SHA-256 小写十六进制。 */
    private fun hash(content: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(content).joinToString("") { "%02x".format(it) }
}

/** 一次受管容器双文件写入请求；两个 expectedPrevious Hash 为 null 时表示对应文件必须不存在。 */
data class ManagedRuleContainerWriteRequest(
    val projectRoot: Path,
    val tool: ToolType,
    val targetPath: Path,
    val targetContent: ByteArray,
    val expectedPreviousContainerHash: String?,
    val expectedInstalledContainerHash: String,
    val manifestPath: Path,
    val manifestContent: ByteArray,
    val expectedPreviousManifestHash: String?,
    val expectedInstalledManifestHash: String,
    /** 同一受管容器组使用首条日志身份建立一份双文件备份，组内其它记录引用相同目录。 */
    val artifactName: String? = null,
    val backupBatchId: String? = null,
    val backupJobId: String? = null,
    val backupOperationId: String? = null,
    /** 操作日志中的项目显示名，仅用于人类可读目录；为空时回退项目根目录名。 */
    val backupProjectName: String? = null,
    /** manifest 所属受控根；生产为应用数据目录，测试可回退项目根。 */
    val manifestRoot: Path = projectRoot,
)

/** 成功安装后的双文件身份；[backupDirectory] 内按固定文件名保存存在过的旧版本。 */
data class ManagedRuleContainerWriteResult(
    val targetPath: Path,
    val manifestPath: Path,
    val backupDirectory: Path,
    val previousContainerHash: String?,
    val installedContainerHash: String,
    val previousManifestHash: String?,
    val installedManifestHash: String,
    /** manifest 的独立安全边界，用于补偿和临时文件清理。 */
    val manifestRoot: Path,
) {
    /** 兼容现有执行结果列表，只暴露共享入口文件的一次物理写入。 */
    fun targetResult(): RuleFileWriteResult = RuleFileWriteResult(
        targetPath,
        backupDirectory.resolve("target.before").takeIf { previousContainerHash != null },
        previousContainerHash,
        installedContainerHash,
    )
}

/** 在文件移动前一次性持久化的双文件恢复路径。 */
data class ManagedRuleRecoveryPaths(
    val backupDirectory: Path,
    val targetStagingPath: Path,
    val targetRollbackPath: Path?,
    val manifestStagingPath: Path,
    val manifestRollbackPath: Path?,
)

/** 受管容器事务阶段观察器；实现不得吞掉数据库写入失败。 */
interface ManagedRuleContainerStageObserver {
    fun prepared(paths: ManagedRuleRecoveryPaths)
    fun backupsVerified()
    fun stagingReady()
    /** 旧入口文件已移入 rollback；目标路径暂时不存在。 */
    fun targetMoved() = Unit
    fun targetInstalled(containerHash: String)
    /** 旧 manifest 已移入 rollback；manifest 路径暂时不存在。 */
    fun manifestMoved() = Unit
    fun manifestInstalled(manifestHash: String)
    fun verified(result: ManagedRuleContainerWriteResult)
    fun rollbackCompleted()

    companion object {
        val NONE = object : ManagedRuleContainerStageObserver {
            override fun prepared(paths: ManagedRuleRecoveryPaths) = Unit
            override fun backupsVerified() = Unit
            override fun stagingReady() = Unit
            override fun targetInstalled(containerHash: String) = Unit
            override fun manifestInstalled(manifestHash: String) = Unit
            override fun verified(result: ManagedRuleContainerWriteResult) = Unit
            override fun rollbackCompleted() = Unit
        }
    }
}

/** 测试故障注入点；生产默认无副作用，禁止根据项目内容触发。 */
interface ManagedRuleWriteFaultInjector {
    /** 持久化双备份完成、尚未创建或移动项目文件。 */
    fun afterBackupsVerified(backupDirectory: Path) = Unit

    /** 旧入口文件已移走、新入口文件尚未安装。 */
    fun afterTargetMoved(target: Path) = Unit

    fun afterTargetInstalled(target: Path)

    /** 旧 manifest 已移走、新 manifest 尚未安装。 */
    fun afterManifestMoved(manifest: Path) = Unit

    fun afterManifestInstalled(manifest: Path)

    companion object {
        val NONE = object : ManagedRuleWriteFaultInjector {
            override fun afterTargetInstalled(target: Path) = Unit
            override fun afterManifestInstalled(manifest: Path) = Unit
        }
    }
}
