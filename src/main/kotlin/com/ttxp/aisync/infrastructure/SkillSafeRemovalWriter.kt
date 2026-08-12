package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ArtifactType
import java.nio.file.Files
import java.nio.file.AccessDeniedException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID

/**
 * 一次 Skill 目录安全移除请求。
 *
 * [rootPath] 是项目根或用户主目录的受信边界；[targetPath] 必须严格位于其中且保持普通目录形态。
 * [expectedDirectoryHash] 来自刚生成的移除计划，执行时仍会重算，防止确认期间外部修改被误删。
 */
data class SkillDirectoryRemovalRequest(
    val rootPath: Path,
    val targetPath: Path,
    val skillName: String,
    val expectedDirectoryHash: String,
    val auditId: String,
    val scopeDisplayName: String,
)

/** 安全移除成功后的持久证据；目标目录已不存在，备份目录 Hash 与删除前一致。 */
data class SkillDirectoryRemovalResult(
    val targetPath: Path,
    val backupPath: Path,
    val removedDirectoryHash: String,
)

/**
 * 已经形成可信应用备份后发生的 Skill 移除失败。
 *
 * [backupPath] 允许应用服务把仍可人工核对的 before 目录写入 FAILED 审计；异常不携带文件正文，
 * 原始文件系统原因保留在 cause 中但普通日志只会记录有界 message。
 */
class SkillDirectoryRemovalFailedException(
    message: String,
    cause: Throwable,
    val backupPath: Path,
) : IllegalStateException(message, cause)

/**
 * Skill 目录的备份、严格原子移出和失败补偿实现。
 *
 * 流程固定为“复核边界/Hash → 复制并校验应用备份 → 同目录严格 ATOMIC_MOVE 到隔离路径 → 删除隔离
 * 副本”。原子移动不允许降级；移动前失败不改变目标，移动后清理失败则保留已经校验的应用备份并
 * 抛出异常，由审计记录明确提示人工核对。类不访问 SQLite，也不刷新项目扫描缓存。
 */
class SkillSafeRemovalWriter(
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val fileHasher: FileHasher = FileHasher(),
    private val files: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val atomicMover: AtomicPathMover = NioAtomicPathMover,
    /** 测试可注入无等待实现；生产只在 Windows 明确返回 AccessDenied 时进行两次短暂退避。 */
    private val retryDelay: (Long) -> Unit = Thread::sleep,
) {
    /**
     * 执行单个物理 Skill 目录移除。
     *
     * @return 可供操作日志定位的应用备份目录；成功时目标目录已经不存在。
     * @throws IllegalArgumentException 路径越界、目标不是普通目录或 Hash 证据失效时抛出。
     * @throws IllegalStateException 文件系统不支持严格原子移动、备份校验失败或写后状态不一致时抛出。
     */
    fun remove(request: SkillDirectoryRemovalRequest): SkillDirectoryRemovalResult {
        require(request.skillName.isNotBlank()) { "待移除 Skill 名称不能为空" }
        require(request.expectedDirectoryHash.isNotBlank()) { "待移除 Skill Hash 不能为空" }
        val root = request.rootPath.toAbsolutePath().normalize()
        val target = request.targetPath.toAbsolutePath().normalize()
        files.validateTarget(root, target)
        require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
            "待移除 Skill 不是普通目录：$target"
        }
        val liveHash = fileHasher.hash(target)
        check(liveHash == request.expectedDirectoryHash) { "Skill 内容已变化，请刷新后重试：$target" }

        val operationDirectory = SyncBackupLayout.operationDirectory(
            backupRoot = backupRoot,
            batchId = request.auditId,
            jobId = request.auditId,
            projectName = request.scopeDisplayName,
            artifactType = ArtifactType.SKILL,
            artifactName = request.skillName,
            operationId = request.auditId,
        )
        val backup = operationDirectory.resolve("before")
        files.copyTree(target, backup)
        try {
            check(fileHasher.hash(backup) == liveHash) { "Skill 移除备份 Hash 校验失败：$backup" }
        } catch (error: Exception) {
            runCatching { files.deleteCreatedPath(operationDirectory, backupRoot) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }

        // 隔离路径与目标同父目录，保证严格 ATOMIC_MOVE 不会因跨盘备份位置而被迫降级。
        val quarantine = target.parent.resolve(".ai-sync-tool-remove-${UUID.randomUUID()}").normalize()
        require(quarantine.parent == target.parent && !Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)) {
            "Skill 移除隔离路径不可用：$quarantine"
        }
        try {
            moveTargetToQuarantine(target, quarantine)
            check(!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "Skill 原子移出后目标仍存在：$target" }
            check(fileHasher.hash(quarantine) == liveHash) { "Skill 原子移出后 Hash 不一致：$quarantine" }
            files.deleteCreatedPath(quarantine, root)
        } catch (error: Exception) {
            // 只有隔离副本仍完整且目标仍为空时才允许原子恢复；删除已部分发生时不得猜测覆盖现场。
            if (Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS) &&
                !Files.exists(target, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hash(quarantine) }.getOrNull() == liveHash
            ) {
                runCatching { atomicMover.move(quarantine, target) }.exceptionOrNull()?.let(error::addSuppressed)
            }
            throw SkillDirectoryRemovalFailedException(
                message = error.message ?: "Skill 目录移除失败：$target",
                cause = error,
                backupPath = backup,
            )
        }
        return SkillDirectoryRemovalResult(target, backup, liveHash)
    }

    /**
     * 对 Windows 临时目录占用执行有限重试，同时保持严格 ATOMIC_MOVE 语义。
     *
     * 杀毒扫描、文件索引或刚关闭的编辑器可能短暂持有不共享删除权限的目录句柄，JDK 会以
     * [AccessDeniedException] 报告。这里只在“源仍完整存在且隔离目标仍不存在”这个可证明未移动的
     * 状态下退避重试；其它异常或状态含糊时立即失败，绝不降级为复制删除。最后一次失败会转换为
     * 可操作的中文摘要，避免 UI 只显示 `source -> target` 而看不出是占用/权限问题。
     *
     * @param source 当前真实 Skill 目录。
     * @param quarantine 与 source 同父目录的唯一隔离路径，调用前必须不存在。
     * @throws IllegalStateException 重试后仍被拒绝时抛出，并保留原始 AccessDeniedException 为 cause。
     */
    private fun moveTargetToQuarantine(source: Path, quarantine: Path) {
        repeat(ATOMIC_MOVE_MAX_ATTEMPTS) { attemptIndex ->
            try {
                atomicMover.move(source, quarantine)
                return
            } catch (denied: AccessDeniedException) {
                val attemptNumber = attemptIndex + 1
                val stateStillRetryable = Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)
                if (attemptNumber >= ATOMIC_MOVE_MAX_ATTEMPTS || !stateStillRetryable) {
                    val systemReason = denied.reason?.takeIf(String::isNotBlank)?.let { " 系统原因：$it" }.orEmpty()
                    throw IllegalStateException(
                        "Windows 拒绝原子移除 Skill 目录，目录可能正被 Codex、IDE、终端、文件管理器或杀毒软件占用，也可能缺少重命名权限。" +
                            "请关闭正在使用该 Skill 的程序后重试。目标：$source。$systemReason",
                        denied,
                    )
                }
                // 退避总时长小于 1 秒，只吸收瞬时句柄；持久占用会快速返回明确错误，不阻塞 UI 线程。
                retryDelay(ATOMIC_MOVE_RETRY_DELAYS_MILLIS[attemptIndex])
            }
        }
    }

    companion object {
        /** 首次尝试加两次重试；次数固定，避免文件持续占用时无界等待。 */
        private const val ATOMIC_MOVE_MAX_ATTEMPTS = 3
        /** 两次退避合计 400ms，足以覆盖常见瞬时索引句柄且不会形成长时间后台卡顿。 */
        private val ATOMIC_MOVE_RETRY_DELAYS_MILLIS = longArrayOf(100L, 300L)
    }
}
