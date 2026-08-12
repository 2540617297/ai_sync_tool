package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID

/**
 * 原子安装一个 Codex 外置 Rule Bundle：Guidance、可选 `AGENTS.md` 和项目 manifest。
 *
 * 普通文件系统不提供跨文件原子提交，本写入器采用“全部持久化备份 → 全部同父 staging → 逐文件
 * ATOMIC_MOVE → 全部读回校验”的补偿事务。任一步失败会按逆序恢复执行前 Hash；进程中断恢复所需的
 * 路径和 Hash 通过 [ReferencedRuleBundleStageObserver] 在危险动作前持久化。该协议只服务 Rule，禁止
 * 与 Skill 目录替换或 MCP 共享配置写入合并。
 */
class ReferencedRuleBundleWriter(
    private val parser: RuleConfigurationParser = RuleConfigurationParser(),
    private val manifestCodec: RuleProjectManifestCodec = RuleProjectManifestCodec(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val backupRoot: Path = AppPaths.backupsDirectory(),
) {
    /**
     * 安装一个预览期已经确定全部字节的 Bundle。
     *
     * @throws StaleRuleTargetException 任一文件相对预览变化时在创建 staging 前拒绝。
     * @throws IllegalStateException 内容校验、移动或失败补偿无法完成时抛出。
     */
    fun install(
        request: ReferencedRuleBundleWriteRequest,
        observer: ReferencedRuleBundleStageObserver = ReferencedRuleBundleStageObserver.NONE,
    ): ReferencedRuleBundleWriteResult {
        val root = request.projectRoot.toAbsolutePath().normalize()
        val changes = request.changes.map { it.normalized(root) }
        require(changes.isNotEmpty()) { "外置 Rule Bundle 不能为空" }
        require(changes.map { it.targetPath }.distinct().size == changes.size) { "外置 Rule Bundle 包含重复目标" }
        changes.forEach { change ->
            safeFiles.validateTarget(root, change.targetPath)
            require(hash(change.content) == change.expectedInstalledHash) { "Bundle 内容与期望 Hash 不一致：${change.targetPath}" }
            validateContent(change)
        }
        changes.forEach { change ->
            if (currentHash(change.targetPath) != change.expectedPreviousHash) {
                throw StaleRuleTargetException("Rule Bundle 文件在预览后已变化：${change.targetPath}")
            }
        }

        // 执行服务传入稳定事务 ID 时，中断恢复可以仅凭作业日志重新推导同父 staging/rollback 路径；
        // 独立调用仍生成随机 ID，保持测试和其它调用方互不碰撞。
        val transactionId = request.transactionId?.also {
            require(TRANSACTION_ID.matches(it)) { "Rule Bundle 事务 ID 只能包含字母、数字、点、下划线和短横线" }
        } ?: UUID.randomUUID().toString()
        val backupDirectory = request.backupDirectory?.toAbsolutePath()?.normalize()
            ?: backupRoot.resolve("rule-referenced").resolve(transactionId)
        val states = changes.mapIndexed { index, change ->
            val safeName = "%02d-%s".format(index + 1, change.targetPath.fileName)
            ReferencedRuleBundleFileState(
                change = change,
                backupPath = backupDirectory.resolve("$safeName.before"),
                stagingPath = sibling(change.targetPath, "staging", transactionId),
                rollbackPath = change.expectedPreviousHash?.let { sibling(change.targetPath, "rollback", transactionId) },
            )
        }
        observer.prepared(backupDirectory, states.map(ReferencedRuleBundleFileState::recoveryPath))

        try {
            Files.createDirectories(backupDirectory)
            states.forEach { state ->
                state.change.expectedPreviousHash?.let { oldHash ->
                    Files.copy(state.change.targetPath, state.backupPath)
                    require(fileHasher.hashFile(state.backupPath) == oldHash) { "Bundle 持久化备份 Hash 不一致" }
                }
            }
            observer.backupsVerified()

            states.forEach { state ->
                Files.createDirectories(state.stagingPath.parent)
                Files.write(
                    state.stagingPath,
                    state.change.content,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE,
                )
                validateInstalledFile(state.change.copy(targetPath = state.stagingPath))
            }
            observer.stagingReady()

            states.forEachIndexed { index, state ->
                state.rollbackPath?.let { rollback ->
                    mover.move(state.change.targetPath, rollback)
                    state.oldMoved = true
                }
                mover.move(state.stagingPath, state.change.targetPath)
                state.newInstalled = true
                observer.fileInstalled(index, state.change.expectedInstalledHash)
            }
            states.forEach { state -> validateInstalledFile(state.change) }
            val result = ReferencedRuleBundleWriteResult(
                projectRoot = root,
                backupDirectory = backupDirectory,
                files = states.map { state ->
                    ReferencedRuleBundleInstalledFile(
                        targetPath = state.change.targetPath,
                        backupPath = state.backupPath.takeIf { state.change.expectedPreviousHash != null },
                        previousHash = state.change.expectedPreviousHash,
                        installedHash = state.change.expectedInstalledHash,
                    )
                },
            )
            observer.verified(result)
            states.mapNotNull(ReferencedRuleBundleFileState::rollbackPath).forEach { rollback ->
                if (Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) runCatching { safeFiles.deleteCreatedPath(rollback, root) }
            }
            return result
        } catch (error: Exception) {
            val rollbackError = runCatching { rollbackFailedInstall(root, states) }.exceptionOrNull()
            if (rollbackError != null) {
                error.addSuppressed(rollbackError)
                throw IllegalStateException("Rule Bundle 写入失败且自动补偿未完成：$backupDirectory", error)
            }
            runCatching { observer.rollbackCompleted() }.onFailure(error::addSuppressed)
            throw error
        } finally {
            states.forEach { state ->
                if (Files.exists(state.stagingPath, LinkOption.NOFOLLOW_LINKS)) Files.delete(state.stagingPath)
            }
        }
    }

    /**
     * 把成功安装的 Bundle 整体恢复到执行前状态。
     *
     * 只有所有正式文件仍等于本次安装 Hash 时才开始恢复，避免覆盖同步后发生的人工修改。
     */
    fun restore(result: ReferencedRuleBundleWriteResult) {
        val root = result.projectRoot.toAbsolutePath().normalize()
        result.files.forEach { file ->
            safeFiles.validateTarget(root, file.targetPath)
            require(currentHash(file.targetPath) == file.installedHash) { "Rule Bundle 文件在安装后被修改，拒绝恢复：${file.targetPath}" }
            file.previousHash?.let { oldHash ->
                val backup = requireNotNull(file.backupPath) { "Rule Bundle 恢复缺少备份路径" }
                require(Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS) && fileHasher.hashFile(backup) == oldHash) {
                    "Rule Bundle 恢复备份不存在或 Hash 已变化：$backup"
                }
            }
        }
        val restoreId = UUID.randomUUID().toString()
        val installedCopies = mutableListOf<Pair<Path, Path>>()
        try {
            result.files.forEach { file ->
                val failed = sibling(file.targetPath, "failed", restoreId)
                mover.move(file.targetPath, failed)
                installedCopies += file.targetPath to failed
                if (file.previousHash != null) {
                    val staging = sibling(file.targetPath, "restore", restoreId)
                    Files.copy(requireNotNull(file.backupPath), staging)
                    mover.move(staging, file.targetPath)
                }
            }
            result.files.forEach { file ->
                require(currentHash(file.targetPath) == file.previousHash) { "Rule Bundle 恢复后 Hash 不一致：${file.targetPath}" }
            }
        } catch (error: Exception) {
            installedCopies.asReversed().forEach { (target, failed) ->
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) runCatching { safeFiles.deleteCreatedPath(target, root) }
                if (Files.exists(failed, LinkOption.NOFOLLOW_LINKS)) runCatching { mover.move(failed, target) }.onFailure(error::addSuppressed)
            }
            throw error
        }
        installedCopies.forEach { (_, failed) -> safeFiles.deleteCreatedPath(failed, root) }
        result.files.forEach { file -> safeFiles.deleteEmptyParents(file.targetPath.parent, root) }
    }

    /** 失败安装按相反顺序删除新文件并放回 rollback，最后复核全部旧 Hash。 */
    private fun rollbackFailedInstall(root: Path, states: List<ReferencedRuleBundleFileState>) {
        states.asReversed().forEach { state ->
            if (state.newInstalled && Files.exists(state.change.targetPath, LinkOption.NOFOLLOW_LINKS)) {
                safeFiles.deleteCreatedPath(state.change.targetPath, root)
            }
            if (state.oldMoved && state.rollbackPath != null) mover.move(state.rollbackPath, state.change.targetPath)
        }
        states.forEach { state ->
            require(currentHash(state.change.targetPath) == state.change.expectedPreviousHash) {
                "Rule Bundle 自动补偿 Hash 不一致：${state.change.targetPath}"
            }
        }
    }

    /** staging 与正式文件使用相同的类型专属解析和完整 Hash 校验。 */
    private fun validateInstalledFile(change: ReferencedRuleBundleFileChange) {
        validateContent(change.copy(content = Files.readAllBytes(change.targetPath)))
        require(fileHasher.hashFile(change.targetPath) == change.expectedInstalledHash) {
            "Rule Bundle 写后 Hash 不一致：${change.targetPath}"
        }
    }

    /** 根据明确角色校验语法；AGENTS 与 Guidance 都必须是 Codex 可解析 Markdown。 */
    private fun validateContent(change: ReferencedRuleBundleFileChange) {
        when (change.role) {
            ReferencedRuleBundleFileRole.GUIDANCE,
            ReferencedRuleBundleFileRole.AGENTS,
            -> parser.parseText(ToolType.CODEX, change.targetPath, change.content.toString(Charsets.UTF_8))
            ReferencedRuleBundleFileRole.MANIFEST -> manifestCodec.decode(change.content)
        }
    }

    /** 文件不存在返回 null；存在的链接、目录和特殊文件一律拒绝管理。 */
    private fun currentHash(path: Path): String? {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Rule Bundle 目标不是普通文件：$path" }
        return fileHasher.hashFile(path)
    }

    private fun sibling(target: Path, kind: String, id: String): Path =
        target.resolveSibling(".${target.fileName}.ai-sync-$kind-$id")

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        /** 文件名安全的稳定事务 ID；禁止路径分隔符，避免恢复路径逃逸目标父目录。 */
        val TRANSACTION_ID: Regex = Regex("[A-Za-z0-9._-]+")
    }
}

/** Bundle 文件角色决定写前/写后解析器，禁止调用方用扩展名猜测。 */
enum class ReferencedRuleBundleFileRole { GUIDANCE, AGENTS, MANIFEST }

/** 一个 Bundle 文件的全部预览期证据；旧 Hash 为 null 表示目标必须不存在。 */
data class ReferencedRuleBundleFileChange(
    val role: ReferencedRuleBundleFileRole,
    val targetPath: Path,
    val content: ByteArray,
    val expectedPreviousHash: String?,
    val expectedInstalledHash: String,
) {
    /** 统一绝对路径，避免同一路径的不同文本表达绕过重复目标检查。 */
    fun normalized(projectRoot: Path): ReferencedRuleBundleFileChange = copy(
        targetPath = targetPath.toAbsolutePath().normalize(),
    )
}

/** 一次 Bundle 写入请求；备份目录为空时使用应用统一 Rule 备份根。 */
data class ReferencedRuleBundleWriteRequest(
    val projectRoot: Path,
    val changes: List<ReferencedRuleBundleFileChange>,
    val backupDirectory: Path? = null,
    /** 可选稳定事务 ID；执行日志需要在进程重启后推导临时路径时必须传入。 */
    val transactionId: String? = null,
)

/** 成功安装后单个文件的旧/新身份和持久化备份。 */
data class ReferencedRuleBundleInstalledFile(
    val targetPath: Path,
    val backupPath: Path?,
    val previousHash: String?,
    val installedHash: String,
)

/** 成功安装的完整 Bundle，可由 [ReferencedRuleBundleWriter.restore] 做全有或全无恢复。 */
data class ReferencedRuleBundleWriteResult(
    val projectRoot: Path,
    val backupDirectory: Path,
    val files: List<ReferencedRuleBundleInstalledFile>,
)

/** 供执行日志持久化的单文件 staging/rollback 路径。 */
data class ReferencedRuleBundleRecoveryPath(
    val targetPath: Path,
    val stagingPath: Path,
    val rollbackPath: Path?,
)

/** 危险阶段观察器；生产实现不得吞掉数据库错误。 */
interface ReferencedRuleBundleStageObserver {
    fun prepared(backupDirectory: Path, files: List<ReferencedRuleBundleRecoveryPath>)
    fun backupsVerified()
    fun stagingReady()
    fun fileInstalled(index: Int, installedHash: String)
    fun verified(result: ReferencedRuleBundleWriteResult)
    fun rollbackCompleted()

    companion object {
        val NONE = object : ReferencedRuleBundleStageObserver {
            override fun prepared(backupDirectory: Path, files: List<ReferencedRuleBundleRecoveryPath>) = Unit
            override fun backupsVerified() = Unit
            override fun stagingReady() = Unit
            override fun fileInstalled(index: Int, installedHash: String) = Unit
            override fun verified(result: ReferencedRuleBundleWriteResult) = Unit
            override fun rollbackCompleted() = Unit
        }
    }
}

/** 写入器内部可变阶段，仅在单次同步调用栈内存活。 */
private data class ReferencedRuleBundleFileState(
    val change: ReferencedRuleBundleFileChange,
    val backupPath: Path,
    val stagingPath: Path,
    val rollbackPath: Path?,
    var oldMoved: Boolean = false,
    var newInstalled: Boolean = false,
) {
    fun recoveryPath(): ReferencedRuleBundleRecoveryPath = ReferencedRuleBundleRecoveryPath(
        targetPath = change.targetPath,
        stagingPath = stagingPath,
        rollbackPath = rollbackPath,
    )
}
