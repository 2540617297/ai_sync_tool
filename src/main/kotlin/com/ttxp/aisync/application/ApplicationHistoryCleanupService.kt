package com.ttxp.aisync.application

import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 设置页支持的历史清理范围。
 *
 * [BEFORE_DAYS] 和 [ALL_HISTORY] 同时删除终态日志及其独占备份；[ALL_BACKUPS] 保留终态日志作为
 * 只读审计，但清空所有不被恢复中记录占用的备份，并撤销这些日志的历史回滚资格。
 */
enum class ApplicationHistoryCleanupMode(val displayName: String) {
    BEFORE_DAYS("清理指定天数前"),
    ALL_HISTORY("清理全部历史"),
    ALL_BACKUPS("仅清空全部备份"),
}

/**
 * 一次历史清理请求。
 *
 * @property mode 封闭清理模式，决定是否删除日志及日期过滤方式。
 * @property retentionDays [BEFORE_DAYS] 使用的保留天数，按执行时刻向前推算，允许 1～3650 天；其它
 * 模式忽略该值但仍保留默认值，避免 UI 使用可空数字产生歧义。
 */
data class ApplicationHistoryCleanupRequest(
    val mode: ApplicationHistoryCleanupMode = ApplicationHistoryCleanupMode.ALL_HISTORY,
    val retentionDays: Int = DEFAULT_HISTORY_RETENTION_DAYS,
) {
    init {
        require(retentionDays in MIN_HISTORY_RETENTION_DAYS..MAX_HISTORY_RETENTION_DAYS) {
            "历史保留天数必须在 $MIN_HISTORY_RETENTION_DAYS 到 $MAX_HISTORY_RETENTION_DAYS 天之间"
        }
    }

    /** 日期模式返回固定 UTC 截止时刻；其它模式不使用时间条件。 */
    internal fun cutoff(referenceTime: Instant): Instant? = when (mode) {
        ApplicationHistoryCleanupMode.BEFORE_DAYS -> referenceTime.minus(Duration.ofDays(retentionDays.toLong()))
        ApplicationHistoryCleanupMode.ALL_HISTORY,
        ApplicationHistoryCleanupMode.ALL_BACKUPS -> null
    }
}

/** 设置页首次展示的历史保留天数。 */
const val DEFAULT_HISTORY_RETENTION_DAYS: Int = 30
/** 日期清理允许的最短保留时间，防止 0 天与“全部历史”语义重叠。 */
const val MIN_HISTORY_RETENTION_DAYS: Int = 1
/** 日期清理允许的最长保留时间，约十年，限制异常输入和时间运算范围。 */
const val MAX_HISTORY_RETENTION_DAYS: Int = 3650

/**
 * 设置页“清空历史信息”的只读预览。
 *
 * 这里只统计已经进入稳定终态、可以放弃历史撤销能力的操作记录。处理中、回滚中、撤销中和需要
 * 人工恢复的数据始终排除在候选之外；中央 Revision、订阅、同步基线、项目扫描缓存和设置也不属于
 * 历史清理范围。
 *
 * @property request 本次预览采用的固定模式和保留天数。
 * @property syncJobCount 将受影响的同步作业数量；仅备份模式保留作业头，只清除其恢复路径。
 * @property syncExecutionCount 受影响作业下的逐项执行日志数量；仅备份模式不会删除这些日志。
 * @property mcpRemovalAuditCount 将删除或清除备份引用的 MCP 移除终态审计数量。
 * @property skillRemovalAuditCount 将删除或清除备份引用的 Skill 移除终态审计数量。
 * @property userSkillSyncAuditCount 将删除或清除备份引用的用户级 Skill 同步终态审计数量。
 * @property userMcpSyncAuditCount 将删除或清除备份引用的用户级 MCP 同步终态审计数量。
 * @property userRuleSyncAuditCount 将删除或清除备份引用的用户级 Rule 同步终态审计数量。
 * @property backupBatchCount 仅由上述候选记录引用、可以一并清除的备份批次目录数量。
 * @property reclaimableBytes 当前可识别备份批次占用的字节数；SQLite `VACUUM` 的收益不提前估算。
 * @property protectedRecordCount 因仍在处理或需要人工恢复而明确保留的记录数量。
 * @property dateRetainedRecordCount 日期模式因位于保留期内而不清理的终态记录数量。
 */
data class ApplicationHistoryCleanupPreview(
    val request: ApplicationHistoryCleanupRequest,
    val syncJobCount: Int,
    val syncExecutionCount: Int,
    val mcpRemovalAuditCount: Int,
    val skillRemovalAuditCount: Int,
    val userSkillSyncAuditCount: Int,
    val userMcpSyncAuditCount: Int,
    val userRuleSyncAuditCount: Int,
    val backupBatchCount: Int,
    val reclaimableBytes: Long,
    val protectedRecordCount: Int,
    val dateRetainedRecordCount: Int,
) {
    /** 是否至少存在一条数据库历史或一个可识别备份目录可清理。 */
    val hasClearableData: Boolean
        get() = syncJobCount + mcpRemovalAuditCount + skillRemovalAuditCount +
            userSkillSyncAuditCount + userMcpSyncAuditCount + userRuleSyncAuditCount + backupBatchCount > 0
}

/**
 * 一次历史清理的实际结果。
 *
 * 所有计数都来自本次固定候选 ID，不能用清理前预览冒充最终结果。仅备份模式中的日志计数表示已
 * 清除恢复引用但仍保留的审计记录。备份目录先严格原子移入应用备份根内的隔离区，数据库事务成功
 * 后才递归删除；若事务失败会原子移回原位置。
 *
 * @property databaseBytesReclaimed `VACUUM` 前后 SQLite 主文件缩小的字节数，文件未缩小时为 0。
 * @property warnings 非致命收尾问题；例如隔离目录已不再用于恢复，但因 Windows 文件占用未能释放。
 */
data class ApplicationHistoryCleanupResult(
    val request: ApplicationHistoryCleanupRequest,
    val syncJobCount: Int,
    val syncExecutionCount: Int,
    val mcpRemovalAuditCount: Int,
    val skillRemovalAuditCount: Int,
    val userSkillSyncAuditCount: Int,
    val userMcpSyncAuditCount: Int,
    /** 本次已删除或已清除备份引用的用户级 Rule 审计数量。 */
    val userRuleSyncAuditCount: Int,
    val backupBatchCount: Int,
    val backupBytesReclaimed: Long,
    val databaseBytesReclaimed: Long,
    val protectedRecordCount: Int,
    val dateRetainedRecordCount: Int,
    val warnings: List<String> = emptyList(),
)

/**
 * 清理当前应用数据根中的已完成操作历史和对应备份。
 *
 * 服务直接持有 SQLite 与应用备份根，确保 UI 只能触发一个封闭用例，不能传入任意表名、状态、路径
 * 或删除范围。清理保留所有非终态和 `RECOVERY_REQUIRED` 记录，因此不会破坏异常恢复入口；日期或
 * 全部历史模式删除终态记录，仅备份模式保留其审计正文但永久移除历史撤销能力。
 */
class ApplicationHistoryCleanupService(
    private val database: SqliteDatabase = SqliteDatabase(AppPaths.databasePath()),
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val atomicMover: AtomicPathMover = NioAtomicPathMover,
    private val safeDirectories: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val now: () -> Instant = Instant::now,
) {
    /**
     * 读取当前可清理范围和占用量，不修改数据库或文件系统。
     *
     * @return 固定清理语义下的实时预览；目录大小读取失败会抛出异常，避免确认框展示虚假空间数字。
     */
    fun preview(request: ApplicationHistoryCleanupRequest = ApplicationHistoryCleanupRequest()): ApplicationHistoryCleanupPreview {
        val candidates = database.connect().use { connection -> loadCandidates(connection, request, now()) }
        val backupDirectories = clearableBatchDirectories(candidates)
        return ApplicationHistoryCleanupPreview(
            request = request,
            syncJobCount = candidates.syncJobIds.size,
            syncExecutionCount = candidates.syncExecutionCount,
            mcpRemovalAuditCount = candidates.mcpAuditIds.size,
            skillRemovalAuditCount = candidates.skillAuditIds.size,
            userSkillSyncAuditCount = candidates.userSkillSyncAuditIds.size,
            userMcpSyncAuditCount = candidates.userMcpSyncAuditIds.size,
            userRuleSyncAuditCount = candidates.userRuleSyncAuditIds.size,
            backupBatchCount = backupDirectories.size,
            reclaimableBytes = backupDirectories.sumOf(::directorySizeWithoutFollowingLinks),
            protectedRecordCount = candidates.protectedRecordCount,
            dateRetainedRecordCount = candidates.dateRetainedRecordCount,
        )
    }

    /**
     * 清除调用瞬间已经处于稳定终态的操作历史，并压缩 SQLite 文件。
     *
     * 候选身份在方法开始时固定；并发中新完成的作业留待下一次清理。备份批次只有在没有任何保留
     * 记录共享该批次时才会移动。移动必须使用同盘 `ATOMIC_MOVE`，不支持时整次失败且数据库不变。
     *
     * @return 实际删除计数、释放空间和非致命收尾警告。
     * @throws IllegalStateException 候选备份路径不可信、原子隔离失败、数据库事务失败或回退失败。
     */
    fun clear(request: ApplicationHistoryCleanupRequest = ApplicationHistoryCleanupRequest()): ApplicationHistoryCleanupResult {
        val candidates = database.connect().use { connection -> loadCandidates(connection, request, now()) }
        val batchDirectories = clearableBatchDirectories(candidates)
        val backupBytes = batchDirectories.sumOf(::directorySizeWithoutFollowingLinks)
        val normalizedBackupRoot = backupRoot.toAbsolutePath().normalize()
        val quarantine = normalizedBackupRoot.resolve(".history-cleanup-${UUID.randomUUID()}")
        val moved = mutableListOf<Pair<Path, Path>>()

        try {
            if (batchDirectories.isNotEmpty()) {
                Files.createDirectories(quarantine)
                batchDirectories.forEach { source ->
                    val target = quarantine.resolve(source.fileName.toString())
                    require(!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { "历史清理隔离目标已存在：$target" }
                    atomicMover.move(source, target)
                    moved += source to target
                }
            }
            updateCandidateRows(candidates)
        } catch (error: Exception) {
            val restoreFailures = moved.asReversed().mapNotNull { (source, target) ->
                runCatching { atomicMover.move(target, source) }.exceptionOrNull()
            }
            if (restoreFailures.isNotEmpty()) {
                /*
                 * 未恢复的隔离目录是仅存的 before 备份，绝不能为了收尾整洁继续删除 quarantine。
                 * 错误消息给出受信应用目录内的精确位置，供用户保留现场后人工处理。
                 */
                throw IllegalStateException(
                    "历史清理失败，且 ${restoreFailures.size} 个备份批次未能移回原位置；请保留现场并检查 $quarantine。",
                    error,
                )
            }
            runCatching {
                if (Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)) {
                    safeDirectories.deleteCreatedPath(quarantine, normalizedBackupRoot)
                }
            }
            throw IllegalStateException("历史信息未清除：${error.message ?: "未知错误"}", error)
        }

        val warnings = mutableListOf<String>()
        if (Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)) {
            runCatching { safeDirectories.deleteCreatedPath(quarantine, normalizedBackupRoot) }
                .onFailure { error ->
                    warnings += "历史记录已清除，但部分隔离备份因文件占用未释放：$quarantine（${error.message ?: "未知错误"}）"
                }
        }

        val databaseBytesBeforeVacuum = regularFileSize(database.databasePath)
        runCatching {
            database.connect().use { connection ->
                connection.createStatement().use { statement -> statement.execute("VACUUM") }
            }
        }.onFailure { error ->
            warnings += "历史记录已清除，但 SQLite 压缩失败：${error.message ?: "未知错误"}"
        }
        val databaseBytesAfterVacuum = regularFileSize(database.databasePath)
        return ApplicationHistoryCleanupResult(
            request = request,
            syncJobCount = candidates.syncJobIds.size,
            syncExecutionCount = candidates.syncExecutionCount,
            mcpRemovalAuditCount = candidates.mcpAuditIds.size,
            skillRemovalAuditCount = candidates.skillAuditIds.size,
            userSkillSyncAuditCount = candidates.userSkillSyncAuditIds.size,
            userMcpSyncAuditCount = candidates.userMcpSyncAuditIds.size,
            userRuleSyncAuditCount = candidates.userRuleSyncAuditIds.size,
            backupBatchCount = moved.size,
            backupBytesReclaimed = if (Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS)) 0L else backupBytes,
            databaseBytesReclaimed = (databaseBytesBeforeVacuum - databaseBytesAfterVacuum).coerceAtLeast(0L),
            protectedRecordCount = candidates.protectedRecordCount,
            dateRetainedRecordCount = candidates.dateRetainedRecordCount,
            warnings = warnings,
        )
    }

    /** 在同一只读连接中按请求固定候选 ID、逐项日志数量和明确保留的记录数量。 */
    private fun loadCandidates(
        connection: Connection,
        request: ApplicationHistoryCleanupRequest,
        referenceTime: Instant,
    ): CleanupCandidates {
        val cutoff = request.cutoff(referenceTime)
        val syncJobs = connection.prepareStatement(
            buildString {
                append("SELECT id, batch_id FROM sync_job ")
                append("WHERE status IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')")
                if (cutoff != null) append(" AND COALESCE(completed_at, created_at) < ?")
                if (request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                    append(
                        """ AND EXISTS (
                            SELECT 1 FROM sync_execution e
                            WHERE e.job_id = sync_job.id AND (
                                e.backup_path IS NOT NULL OR e.rollback_path IS NOT NULL OR e.staging_path IS NOT NULL OR
                                e.manifest_rollback_path IS NOT NULL OR e.manifest_staging_path IS NOT NULL OR
                                e.rollback_metadata_captured = 1
                            )
                        )""".trimIndent(),
                    )
                }
            },
        ).use { statement ->
            if (cutoff != null) statement.setString(1, cutoff.toString())
            statement.executeQuery().use { result ->
                buildList {
                    while (result.next()) add(result.getString("id") to result.getString("batch_id"))
                }
            }
        }
        val syncJobIds = syncJobs.mapTo(linkedSetOf()) { it.first }
        val syncExecutionCount = syncJobIds.sumOf { jobId ->
            connection.prepareStatement("SELECT COUNT(*) FROM sync_execution WHERE job_id = ?").use { statement ->
                statement.setString(1, jobId)
                statement.executeQuery().use { result -> result.next(); result.getInt(1) }
            }
        }
        val requireBackupReference = request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS
        val mcpIds = terminalAuditIds(connection, "mcp_removal_audit", cutoff, requireBackupReference)
        val skillIds = terminalAuditIds(connection, "skill_removal_audit", cutoff, requireBackupReference)
        val userSkillRows = terminalUserConfigurationSyncAudits(
            connection, "user_skill_sync_audit", cutoff, requireBackupReference,
        )
        val userSkillIds = userSkillRows.mapTo(linkedSetOf()) { row -> row.first }
        val userMcpRows = terminalUserConfigurationSyncAudits(
            connection, "user_mcp_sync_audit", cutoff, requireBackupReference,
        )
        val userMcpIds = userMcpRows.mapTo(linkedSetOf()) { row -> row.first }
        val userRuleRows = terminalUserConfigurationSyncAudits(
            connection, "user_rule_sync_audit", cutoff, requireBackupReference,
        )
        val userRuleIds = userRuleRows.mapTo(linkedSetOf()) { row -> row.first }
        val protectedSyncCount = scalarCount(
            connection,
            "SELECT COUNT(*) FROM sync_job WHERE status NOT IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')",
        )
        val protectedAuditCount = scalarCount(connection, "SELECT COUNT(*) FROM mcp_removal_audit WHERE status = 'STARTED'") +
            scalarCount(connection, "SELECT COUNT(*) FROM skill_removal_audit WHERE status = 'STARTED'") +
            scalarCount(connection, "SELECT COUNT(*) FROM user_skill_sync_audit WHERE status = 'STARTED'") +
            scalarCount(connection, "SELECT COUNT(*) FROM user_mcp_sync_audit WHERE status = 'STARTED'") +
            scalarCount(connection, "SELECT COUNT(*) FROM user_rule_sync_audit WHERE status = 'STARTED'")
        val dateRetainedRecordCount = if (cutoff == null) {
            0
        } else {
            countRecentTerminalRows(connection, "sync_job", cutoff) +
                countRecentTerminalRows(connection, "mcp_removal_audit", cutoff) +
                countRecentTerminalRows(connection, "skill_removal_audit", cutoff) +
                countRecentTerminalRows(connection, "user_skill_sync_audit", cutoff) +
                countRecentTerminalRows(connection, "user_mcp_sync_audit", cutoff) +
                countRecentTerminalRows(connection, "user_rule_sync_audit", cutoff)
        }
        val candidateSyncIds = syncJobs.mapTo(linkedSetOf()) { it.first }
        val preservedSyncBatchIds = connection.createStatement().use { statement ->
            val sql = if (request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                "SELECT id, batch_id FROM sync_job WHERE status NOT IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')"
            } else {
                "SELECT id, batch_id FROM sync_job"
            }
            statement.executeQuery(sql).use { result ->
                buildSet {
                    while (result.next()) {
                        if (result.getString("id") !in candidateSyncIds) add(result.getString("batch_id"))
                    }
                }
            }
        }
        val preservedUserSkillBatchIds = connection.createStatement().use { statement ->
            val sql = if (request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                "SELECT id, batch_id FROM user_skill_sync_audit WHERE status = 'STARTED'"
            } else {
                "SELECT id, batch_id FROM user_skill_sync_audit"
            }
            statement.executeQuery(sql).use { result ->
                buildSet {
                    while (result.next()) {
                        if (result.getString("id") !in userSkillIds) add(result.getString("batch_id"))
                    }
                }
            }
        }
        val preservedUserMcpBatchIds = connection.createStatement().use { statement ->
            val sql = if (request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                "SELECT id, batch_id FROM user_mcp_sync_audit WHERE status = 'STARTED'"
            } else {
                "SELECT id, batch_id FROM user_mcp_sync_audit"
            }
            statement.executeQuery(sql).use { result ->
                buildSet {
                    while (result.next()) {
                        if (result.getString("id") !in userMcpIds) add(result.getString("batch_id"))
                    }
                }
            }
        }
        val preservedUserRuleBatchIds = connection.createStatement().use { statement ->
            val sql = if (request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                "SELECT id, batch_id FROM user_rule_sync_audit WHERE status = 'STARTED'"
            } else {
                "SELECT id, batch_id FROM user_rule_sync_audit"
            }
            statement.executeQuery(sql).use { result ->
                buildSet {
                    while (result.next()) {
                        if (result.getString("id") !in userRuleIds) add(result.getString("batch_id"))
                    }
                }
            }
        }
        return CleanupCandidates(
            request = request,
            cutoff = cutoff,
            syncJobIds = syncJobIds,
            candidateBatchIds = (
                syncJobs.map { it.second } + mcpIds + skillIds + userSkillRows.map { it.second } +
                    userMcpRows.map { it.second } + userRuleRows.map { it.second }
                ).toSet(),
            preservedBatchIds = preservedSyncBatchIds + preservedUserSkillBatchIds + preservedUserMcpBatchIds +
                preservedUserRuleBatchIds,
            mcpAuditIds = mcpIds,
            skillAuditIds = skillIds,
            userSkillSyncAuditIds = userSkillIds,
            userMcpSyncAuditIds = userMcpIds,
            userRuleSyncAuditIds = userRuleIds,
            syncExecutionCount = syncExecutionCount,
            protectedRecordCount = protectedSyncCount + protectedAuditCount,
            dateRetainedRecordCount = dateRetainedRecordCount,
        )
    }

    /** 移除审计只有 SUCCEEDED/FAILED 是稳定终态；STARTED 必须继续留给人工核对。 */
    private fun terminalAuditIds(
        connection: Connection,
        table: String,
        cutoff: Instant?,
        requireBackupReference: Boolean,
    ): Set<String> {
        require(table in setOf("mcp_removal_audit", "skill_removal_audit")) { "不支持的历史审计表：$table" }
        val sql = buildString {
            append("SELECT id FROM $table WHERE status IN ('SUCCEEDED', 'FAILED')")
            if (cutoff != null) append(" AND COALESCE(completed_at, created_at) < ?")
            if (requireBackupReference) append(" AND backup_path IS NOT NULL")
        }
        return connection.prepareStatement(sql).use { statement ->
            if (cutoff != null) statement.setString(1, cutoff.toString())
            statement.executeQuery().use { result -> buildSet { while (result.next()) add(result.getString(1)) } }
        }
    }

    /** 用户级 Skill 同步审计使用真实 batch_id 聚合，候选查询必须同时固定记录 ID 与批次 ID。 */
    private fun terminalUserConfigurationSyncAudits(
        connection: Connection,
        table: String,
        cutoff: Instant?,
        requireBackupReference: Boolean,
    ): List<Pair<String, String>> {
        require(table in setOf("user_skill_sync_audit", "user_mcp_sync_audit", "user_rule_sync_audit")) {
            "不支持的用户级同步审计表：$table"
        }
        val sql = buildString {
            append("SELECT id, batch_id FROM $table WHERE status IN ('SUCCEEDED', 'FAILED')")
            if (cutoff != null) append(" AND COALESCE(completed_at, created_at) < ?")
            if (requireBackupReference) append(" AND backup_path IS NOT NULL")
        }
        return connection.prepareStatement(sql).use { statement ->
            if (cutoff != null) statement.setString(1, cutoff.toString())
            statement.executeQuery().use { result ->
                buildList { while (result.next()) add(result.getString("id") to result.getString("batch_id")) }
            }
        }
    }

    /** 统计日期截止线之后仍保留的终态记录，供确认框明确解释未清理数量。 */
    private fun countRecentTerminalRows(connection: Connection, table: String, cutoff: Instant): Int {
        require(
            table in setOf(
                "sync_job", "mcp_removal_audit", "skill_removal_audit",
                "user_skill_sync_audit", "user_mcp_sync_audit", "user_rule_sync_audit",
            ),
        ) {
            "不支持的历史表：$table"
        }
        val terminalCondition = if (table == "sync_job") {
            "status IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')"
        } else {
            "status IN ('SUCCEEDED', 'FAILED')"
        }
        return connection.prepareStatement(
            "SELECT COUNT(*) FROM $table WHERE $terminalCondition AND COALESCE(completed_at, created_at) >= ?",
        ).use { statement ->
            statement.setString(1, cutoff.toString())
            statement.executeQuery().use { result -> result.next(); result.getInt(1) }
        }
    }

    /** 仅保留完全没有受保护记录共享的批次目录，并重新验证其规范路径和真实路径边界。 */
    private fun clearableBatchDirectories(candidates: CleanupCandidates): List<Path> {
        val trustedRoot = backupRoot.toAbsolutePath().normalize()
        val operationsRoot = trustedRoot.resolve("operations")
        val preservedPaths = candidates.preservedBatchIds.mapTo(hashSetOf()) { batchId ->
            SyncBackupLayout.batchDirectory(trustedRoot, batchId)
        }
        if (candidates.request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
            if (!Files.isDirectory(operationsRoot, LinkOption.NOFOLLOW_LINKS)) return emptyList()
            return Files.list(operationsRoot).use { children ->
                children
                    .filter { path -> path !in preservedPaths && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) }
                    .toList()
                    .onEach { path -> validateBatchDirectory(operationsRoot, path) }
            }
        }
        return candidates.candidateBatchIds.map { batchId -> SyncBackupLayout.batchDirectory(trustedRoot, batchId) }
            .filterNot(preservedPaths::contains)
            .filter { path -> Files.exists(path, LinkOption.NOFOLLOW_LINKS) }
            .onEach { path -> validateBatchDirectory(operationsRoot, path) }
            .distinct()
    }

    /**
     * 按模式删除终态历史，或仅清除备份引用并撤销历史回滚资格。
     *
     * 数据库更新始终按预先固定的主键逐条执行，禁止把清理期间刚进入终态的新作业一并带走。
     */
    private fun updateCandidateRows(candidates: CleanupCandidates) {
        database.connect().use { connection ->
            connection.autoCommit = false
            try {
                /*
                 * 预览与执行之间，成功作业可能被操作日志入口切换为 REVERTING。删除前在本事务内再次
                 * 校验候选状态，并让 DELETE 自身携带相同状态条件；任一身份变化都会回滚数据库并
                 * 触发上层把已隔离备份移回，不能清掉正在使用的恢复证据。
                 */
                verifyCandidateRows(connection, candidates)
                if (candidates.request.mode == ApplicationHistoryCleanupMode.ALL_BACKUPS) {
                    detachBackupReferences(connection, candidates)
                } else {
                    deleteIds(
                        connection,
                        table = "sync_job",
                        ids = candidates.syncJobIds,
                        terminalCondition = "status IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')",
                        cutoff = candidates.cutoff,
                    )
                    deleteIds(
                        connection,
                        table = "user_skill_sync_audit",
                        ids = candidates.userSkillSyncAuditIds,
                        terminalCondition = "status IN ('SUCCEEDED', 'FAILED')",
                        cutoff = candidates.cutoff,
                    )
                    deleteIds(
                        connection,
                        table = "user_mcp_sync_audit",
                        ids = candidates.userMcpSyncAuditIds,
                        terminalCondition = "status IN ('SUCCEEDED', 'FAILED')",
                        cutoff = candidates.cutoff,
                    )
                    deleteIds(
                        connection,
                        table = "user_rule_sync_audit",
                        ids = candidates.userRuleSyncAuditIds,
                        terminalCondition = "status IN ('SUCCEEDED', 'FAILED')",
                        cutoff = candidates.cutoff,
                    )
                    deleteIds(
                        connection,
                        table = "mcp_removal_audit",
                        ids = candidates.mcpAuditIds,
                        terminalCondition = "status IN ('SUCCEEDED', 'FAILED')",
                        cutoff = candidates.cutoff,
                    )
                    deleteIds(
                        connection,
                        table = "skill_removal_audit",
                        ids = candidates.skillAuditIds,
                        terminalCondition = "status IN ('SUCCEEDED', 'FAILED')",
                        cutoff = candidates.cutoff,
                    )
                }
                connection.commit()
            } catch (error: Exception) {
                runCatching { connection.rollback() }
                throw error
            } finally {
                connection.autoCommit = true
            }
        }
    }

    /** 事务内重新证明全部候选仍符合终态和可选日期边界；任一漂移都会恢复已隔离备份。 */
    private fun verifyCandidateRows(connection: Connection, candidates: CleanupCandidates) {
        verifyIds(connection, "sync_job", candidates.syncJobIds, candidates.cutoff)
        verifyIds(connection, "mcp_removal_audit", candidates.mcpAuditIds, candidates.cutoff)
        verifyIds(connection, "skill_removal_audit", candidates.skillAuditIds, candidates.cutoff)
        verifyIds(connection, "user_skill_sync_audit", candidates.userSkillSyncAuditIds, candidates.cutoff)
        verifyIds(connection, "user_mcp_sync_audit", candidates.userMcpSyncAuditIds, candidates.cutoff)
        verifyIds(connection, "user_rule_sync_audit", candidates.userRuleSyncAuditIds, candidates.cutoff)
        candidates.candidateBatchIds.forEach { batchId ->
            connection.prepareStatement(
                "SELECT COUNT(*) FROM sync_job WHERE batch_id = ? AND status NOT IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result ->
                    result.next()
                    require(result.getInt(1) == 0) { "历史批次状态在清理期间发生变化：$batchId" }
                }
            }
            connection.prepareStatement(
                "SELECT COUNT(*) FROM user_skill_sync_audit WHERE batch_id = ? AND status = 'STARTED'",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result ->
                    result.next()
                    require(result.getInt(1) == 0) { "用户级 Skill 历史批次状态在清理期间发生变化：$batchId" }
                }
            }
            connection.prepareStatement(
                "SELECT COUNT(*) FROM user_mcp_sync_audit WHERE batch_id = ? AND status = 'STARTED'",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result ->
                    result.next()
                    require(result.getInt(1) == 0) { "用户级 MCP 历史批次状态在清理期间发生变化：$batchId" }
                }
            }
            connection.prepareStatement(
                "SELECT COUNT(*) FROM user_rule_sync_audit WHERE batch_id = ? AND status = 'STARTED'",
            ).use { statement ->
                statement.setString(1, batchId)
                statement.executeQuery().use { result ->
                    result.next()
                    require(result.getInt(1) == 0) { "用户级 Rule 历史批次状态在清理期间发生变化：$batchId" }
                }
            }
        }
    }

    /** 查询固定候选当前是否仍满足表对应终态；日期模式同时复核完成时间没有越过截止线。 */
    private fun verifyIds(connection: Connection, table: String, ids: Set<String>, cutoff: Instant?) {
        val terminalCondition = terminalConditionFor(table)
        val sql = buildString {
            append("SELECT COUNT(*) FROM $table WHERE id = ? AND $terminalCondition")
            if (cutoff != null) append(" AND COALESCE(completed_at, created_at) < ?")
        }
        connection.prepareStatement(sql).use { statement ->
            ids.forEach { id ->
                statement.setString(1, id)
                if (cutoff != null) statement.setString(2, cutoff.toString())
                statement.executeQuery().use { result ->
                    result.next()
                    require(result.getInt(1) == 1) { "历史记录状态或日期在清理期间发生变化：$table/$id" }
                }
            }
        }
    }

    /**
     * “仅备份”模式保留日志正文，但清空所有恢复路径并关闭 rollbackMetadataCaptured。
     *
     * 操作日志页面据此不再展示“备份文件夹/回滚”入口；独立 Skill/MCP 移除审计同样清除 backup_path，
     * 避免数据库继续声称一个已经删除的 before 备份存在。
     */
    private fun detachBackupReferences(connection: Connection, candidates: CleanupCandidates) {
        connection.prepareStatement(
            """
            UPDATE sync_execution
            SET backup_path = NULL,
                rollback_path = NULL,
                staging_path = NULL,
                manifest_rollback_path = NULL,
                manifest_staging_path = NULL,
                rollback_metadata_captured = 0
            WHERE job_id = ?
            """.trimIndent(),
        ).use { statement ->
            candidates.syncJobIds.forEach { jobId -> statement.setString(1, jobId); statement.executeUpdate() }
        }
        clearAuditBackupPaths(connection, "mcp_removal_audit", candidates.mcpAuditIds)
        clearAuditBackupPaths(connection, "skill_removal_audit", candidates.skillAuditIds)
        clearAuditBackupPaths(connection, "user_skill_sync_audit", candidates.userSkillSyncAuditIds)
        clearAuditBackupPaths(connection, "user_mcp_sync_audit", candidates.userMcpSyncAuditIds)
        clearAuditBackupPaths(connection, "user_rule_sync_audit", candidates.userRuleSyncAuditIds)
    }

    /** 表名来自封闭白名单；每个终态审计只把已失效的备份路径置空，保留其它审计事实。 */
    private fun clearAuditBackupPaths(connection: Connection, table: String, ids: Set<String>) {
        require(
            table in setOf(
                "mcp_removal_audit", "skill_removal_audit", "user_skill_sync_audit", "user_mcp_sync_audit",
                "user_rule_sync_audit",
            ),
        ) {
            "不支持的独立审计表：$table"
        }
        connection.prepareStatement("UPDATE $table SET backup_path = NULL WHERE id = ?").use { statement ->
            ids.forEach { id -> statement.setString(1, id); statement.executeUpdate() }
        }
    }

    /** 表名来自封闭白名单，ID 始终使用参数绑定；sync_execution 由外键级联清理。 */
    private fun deleteIds(
        connection: Connection,
        table: String,
        ids: Set<String>,
        terminalCondition: String,
        cutoff: Instant?,
    ) {
        require(
            table in setOf(
                "sync_job", "mcp_removal_audit", "skill_removal_audit",
                "user_skill_sync_audit", "user_mcp_sync_audit", "user_rule_sync_audit",
            ),
        ) {
            "不支持的历史表：$table"
        }
        val allowedCondition = terminalConditionFor(table)
        require(terminalCondition == allowedCondition) { "历史清理状态条件与表类型不一致：$table" }
        val sql = buildString {
            append("DELETE FROM $table WHERE id = ? AND $terminalCondition")
            if (cutoff != null) append(" AND COALESCE(completed_at, created_at) < ?")
        }
        connection.prepareStatement(sql).use { statement ->
            // 逐条 executeUpdate 能得到确定的 0/1 行数；JDBC 批处理允许返回 SUCCESS_NO_INFO，无法
            // 用于判断某一候选是否在清理期间脱离终态。
            val affected = ids.sumOf { id ->
                statement.setString(1, id)
                if (cutoff != null) statement.setString(2, cutoff.toString())
                statement.executeUpdate()
            }
            require(affected == ids.size) { "历史记录状态在清理期间发生变化：$table" }
        }
    }

    /** 返回封闭表对应的稳定终态 SQL，禁止调用方自行拼接其它状态集合。 */
    private fun terminalConditionFor(table: String): String = when (table) {
        "sync_job" -> "status IN ('SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'REVERTED')"
        "mcp_removal_audit", "skill_removal_audit", "user_skill_sync_audit", "user_mcp_sync_audit",
        "user_rule_sync_audit",
        ->
            "status IN ('SUCCEEDED', 'FAILED')"
        else -> error("不支持的历史表：$table")
    }

    /** 候选批次必须是 operations 的普通直接子目录，且真实路径不能通过 junction 越界。 */
    private fun validateBatchDirectory(operationsRoot: Path, candidate: Path) {
        val normalizedRoot = operationsRoot.toAbsolutePath().normalize()
        val normalized = candidate.toAbsolutePath().normalize()
        require(normalized.parent == normalizedRoot) { "历史备份不是受信批次目录：$normalized" }
        require(Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(normalized)) {
            "历史备份不是普通目录：$normalized"
        }
        require(normalized.toRealPath(LinkOption.NOFOLLOW_LINKS).parent == normalizedRoot.toRealPath()) {
            "历史备份真实路径越过应用备份目录：$normalized"
        }
    }

    /** 统计目录树占用但不跟随符号链接；符号链接自身按 0 字节计，清理时只删除链接节点。 */
    private fun directorySizeWithoutFollowingLinks(root: Path): Long {
        var total = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) total += attrs.size()
                return FileVisitResult.CONTINUE
            }
        })
        return total
    }

    /** 文件不存在或不是普通文件时按 0 处理，仅用于展示实际空间收益。 */
    private fun regularFileSize(path: Path): Long =
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) Files.size(path) else 0L

    /** 执行不带用户输入的固定 COUNT 查询。 */
    private fun scalarCount(connection: Connection, sql: String): Int = connection.createStatement().use { statement ->
        statement.executeQuery(sql).use { result -> result.next(); result.getInt(1) }
    }

    /** 一次清理调用固定的数据库身份集合，不携带正文、Hash 或项目路径。 */
    private data class CleanupCandidates(
        val request: ApplicationHistoryCleanupRequest,
        val cutoff: Instant?,
        val syncJobIds: Set<String>,
        val candidateBatchIds: Set<String>,
        val preservedBatchIds: Set<String>,
        val mcpAuditIds: Set<String>,
        val skillAuditIds: Set<String>,
        val userSkillSyncAuditIds: Set<String>,
        val userMcpSyncAuditIds: Set<String>,
        val userRuleSyncAuditIds: Set<String>,
        val syncExecutionCount: Int,
        val protectedRecordCount: Int,
        val dateRetainedRecordCount: Int,
    )
}
