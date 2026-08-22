package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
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
    cursorPluginName: String = CursorUserRulePluginNamePolicy.DEFAULT_NAME,
    private val userManifestCodec: UserRuleManifestCodec = UserRuleManifestCodec(cursorPluginName = cursorPluginName),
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
        val allowedRoots = (listOf(root) + request.additionalAllowedRoots)
            .map { candidate -> candidate.toAbsolutePath().normalize() }
            .distinct()
            // 目标同时位于宽、窄两个根时优先使用最具体的边界，清理空父目录时不会越过应用数据根。
            .sortedByDescending { candidate -> candidate.nameCount }
        allowedRoots.forEach { allowedRoot ->
            require(Files.isDirectory(allowedRoot, LinkOption.NOFOLLOW_LINKS)) {
                "Rule Bundle 受控根目录不存在：$allowedRoot"
            }
        }
        val changes = request.changes.map { it.normalized(root) }
        require(changes.isNotEmpty()) { "外置 Rule Bundle 不能为空" }
        require(changes.map { it.targetPath }.distinct().size == changes.size) { "外置 Rule Bundle 包含重复目标" }
        changes.forEach { change ->
            safeFiles.validateTarget(boundaryRoot(change.targetPath, allowedRoots), change.targetPath)
            if (change.deleteTarget) {
                require(change.expectedPreviousHash != null) { "Bundle 删除目标必须在预览期存在：${change.targetPath}" }
                require(change.expectedInstalledHash.isEmpty()) { "Bundle 删除目标必须使用空安装 Hash：${change.targetPath}" }
            } else {
                require(hash(change.content) == change.expectedInstalledHash) { "Bundle 内容与期望 Hash 不一致：${change.targetPath}" }
                validateContent(change)
            }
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
                boundaryRoot = boundaryRoot(change.targetPath, allowedRoots),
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
                if (state.change.deleteTarget) return@forEach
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
                if (!state.change.deleteTarget) {
                    mover.move(state.stagingPath, state.change.targetPath)
                    state.newInstalled = true
                }
                observer.fileInstalled(index, state.change.expectedInstalledHash)
            }
            states.forEach { state -> validateInstalledFile(state.change) }
            val result = ReferencedRuleBundleWriteResult(
                projectRoot = root,
                allowedRoots = allowedRoots,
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
            states.forEach { state ->
                val rollback = state.rollbackPath ?: return@forEach
                if (Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
                    runCatching { safeFiles.deleteCreatedPath(rollback, state.boundaryRoot) }
                }
            }
            return result
        } catch (error: Exception) {
            val rollbackError = runCatching { rollbackFailedInstall(states) }.exceptionOrNull()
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
        val allowedRoots = result.allowedRoots.map { candidate -> candidate.toAbsolutePath().normalize() }
            .ifEmpty { listOf(root) }
            .distinct()
            .sortedByDescending { candidate -> candidate.nameCount }
        result.files.forEach { file ->
            safeFiles.validateTarget(boundaryRoot(file.targetPath, allowedRoots), file.targetPath)
            require(installedStateHash(file.targetPath, file.installedHash) == file.installedHash) {
                "Rule Bundle 文件在安装后被修改，拒绝恢复：${file.targetPath}"
            }
            file.previousHash?.let { oldHash ->
                val backup = requireNotNull(file.backupPath) { "Rule Bundle 恢复缺少备份路径" }
                require(Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS) && fileHasher.hashFile(backup) == oldHash) {
                    "Rule Bundle 恢复备份不存在或 Hash 已变化：$backup"
                }
            }
        }
        val restoreId = UUID.randomUUID().toString()
        val installedCopies = mutableListOf<Pair<Path, Path>>()
        val restoredDeletedTargets = mutableListOf<Path>()
        try {
            result.files.forEach { file ->
                if (file.installedHash.isNotEmpty()) {
                    val failed = sibling(file.targetPath, "failed", restoreId)
                    mover.move(file.targetPath, failed)
                    installedCopies += file.targetPath to failed
                }
                if (file.previousHash != null) {
                    val staging = sibling(file.targetPath, "restore", restoreId)
                    Files.copy(requireNotNull(file.backupPath), staging)
                    mover.move(staging, file.targetPath)
                    if (file.installedHash.isEmpty()) restoredDeletedTargets.add(file.targetPath)
                }
            }
            result.files.forEach { file ->
                require(currentHash(file.targetPath) == file.previousHash) { "Rule Bundle 恢复后 Hash 不一致：${file.targetPath}" }
            }
        } catch (error: Exception) {
            restoredDeletedTargets.asReversed().forEach { target ->
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    runCatching {
                        safeFiles.deleteCreatedPath(target, boundaryRoot(target, allowedRoots))
                    }.onFailure(error::addSuppressed)
                }
            }
            installedCopies.asReversed().forEach { (target, failed) ->
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    runCatching {
                        safeFiles.deleteCreatedPath(target, boundaryRoot(target, allowedRoots))
                    }
                }
                if (Files.exists(failed, LinkOption.NOFOLLOW_LINKS)) runCatching { mover.move(failed, target) }.onFailure(error::addSuppressed)
            }
            throw error
        }
        installedCopies.forEach { (target, failed) ->
            safeFiles.deleteCreatedPath(failed, boundaryRoot(target, allowedRoots))
        }
        result.files.forEach { file ->
            safeFiles.deleteEmptyParents(file.targetPath.parent, boundaryRoot(file.targetPath, allowedRoots))
        }
    }

    /** 失败安装按相反顺序删除新文件并放回 rollback，最后复核全部旧 Hash。 */
    private fun rollbackFailedInstall(states: List<ReferencedRuleBundleFileState>) {
        states.asReversed().forEach { state ->
            if (state.newInstalled && Files.exists(state.change.targetPath, LinkOption.NOFOLLOW_LINKS)) {
                safeFiles.deleteCreatedPath(state.change.targetPath, state.boundaryRoot)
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
        if (change.deleteTarget) {
            require(!Files.exists(change.targetPath, LinkOption.NOFOLLOW_LINKS)) {
                "Rule Bundle 删除后目标仍然存在：${change.targetPath}"
            }
            return
        }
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
            ReferencedRuleBundleFileRole.CURSOR_RULE ->
                parser.parseText(ToolType.CURSOR, change.targetPath, change.content.toString(Charsets.UTF_8))
            ReferencedRuleBundleFileRole.CLAUDE_RULE ->
                parser.parseText(ToolType.CLAUDE, change.targetPath, change.content.toString(Charsets.UTF_8))
            ReferencedRuleBundleFileRole.MANIFEST -> manifestCodec.decode(change.content)
            ReferencedRuleBundleFileRole.USER_MANIFEST -> userManifestCodec.decode(change.content)
            ReferencedRuleBundleFileRole.CURSOR_PLUGIN_MANIFEST ->
                userManifestCodec.decodeCursorPluginManifest(change.content)
        }
    }

    /** 文件不存在返回 null；存在的链接、目录和特殊文件一律拒绝管理。 */
    private fun currentHash(path: Path): String? {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Rule Bundle 目标不是普通文件：$path" }
        return fileHasher.hashFile(path)
    }

    /** 删除成员以空串记录安装后身份；普通成员仍返回真实 SHA-256。 */
    private fun installedStateHash(path: Path, installedHash: String): String? =
        if (installedHash.isEmpty() && !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) "" else currentHash(path)

    private fun sibling(target: Path, kind: String, id: String): Path =
        target.resolveSibling(".${target.fileName}.ai-sync-$kind-$id")

    /** 返回目标所属的最具体受控根；没有任何根可证明边界时立即拒绝。 */
    private fun boundaryRoot(target: Path, allowedRoots: List<Path>): Path {
        val normalizedTarget = target.toAbsolutePath().normalize()
        return allowedRoots.firstOrNull { candidate ->
            normalizedTarget.startsWith(candidate) && normalizedTarget != candidate
        } ?: throw IllegalArgumentException("Rule Bundle 目标越过全部受控根：$normalizedTarget")
    }

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        /** 文件名安全的稳定事务 ID；禁止路径分隔符，避免恢复路径逃逸目标父目录。 */
        val TRANSACTION_ID: Regex = Regex("[A-Za-z0-9._-]+")
    }
}

/** Bundle 文件角色决定写前/写后解析器，禁止调用方用扩展名猜测。 */
enum class ReferencedRuleBundleFileRole {
    GUIDANCE,
    AGENTS,
    MANIFEST,
    USER_MANIFEST,
    CURSOR_PLUGIN_MANIFEST,
    CURSOR_RULE,
    CLAUDE_RULE,
}

/** 一个 Bundle 文件的全部预览期证据；旧 Hash 为 null 表示目标必须不存在。 */
data class ReferencedRuleBundleFileChange(
    val role: ReferencedRuleBundleFileRole,
    val targetPath: Path,
    val content: ByteArray,
    val expectedPreviousHash: String?,
    val expectedInstalledHash: String,
    /** true 表示本事务成员的期望终态是“不存在”，此时 [content] 不会写盘且安装 Hash 必须为空串。 */
    val deleteTarget: Boolean = false,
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
    /**
     * 除项目/用户根以外允许参与同一补偿事务的封闭根目录。
     *
     * 仅用于用户级 Rule 把所有权证据写入应用数据目录；调用方必须传绝对、已存在目录。每个目标仍
     * 由最具体根执行链接、越界和清理校验，不能借此开放任意路径。
     */
    val additionalAllowedRoots: List<Path> = emptyList(),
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
    /** 安装时实际使用的全部受控根，恢复时必须复用，禁止重新推断更宽边界。 */
    val allowedRoots: List<Path> = listOf(projectRoot),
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
    /** 当前文件所属的最具体受控根，用于失败补偿和临时文件清理。 */
    val boundaryRoot: Path,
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
