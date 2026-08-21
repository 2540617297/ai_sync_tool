package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.FileDiff
import com.ttxp.aisync.domain.ManagedMcpLibraryItem
import com.ttxp.aisync.domain.McpConfigurationDocument
import com.ttxp.aisync.domain.McpCentralComparison
import com.ttxp.aisync.domain.McpDifference
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserSkillSyncAuditRecord
import com.ttxp.aisync.domain.UserSkillSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.FileDiffService
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpConfigurationWriteRequest
import com.ttxp.aisync.infrastructure.McpEnvFileConverter
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.McpSemanticFingerprint
import com.ttxp.aisync.infrastructure.McpTargetCompatibilityPolicy
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.SyncBackupLayout
import com.ttxp.aisync.infrastructure.database.UserSkillSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteUserSkillSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteUserMcpSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.UserMcpSyncAuditRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * 把中央 ACTIVE Skill/MCP 安全投放到当前操作系统用户的 Codex、Cursor 或 Claude 配置。
 *
 * 用户级目标不是项目，不创建 `RegisteredProject`、订阅、项目扫描缓存或同步基线。本服务采用一次
 * 显式计划 + 执行前重规划语义：
 *
 * - Skill 使用同父 staging、来源/目标双 Hash、持久备份、严格原子替换和失败回滚；
 * - MCP 只局部新增或更新一个 Server，共享文件的其它 Server、未知字段与 Claude 状态保持不变；
 * - 已存在不同内容统一标记 [SyncState.UNMANAGED]；用户最终确认整份计划时默认接管，但服务层仍要求
 *   调用方传入当前计划的一次性授权并在写入前完整重规划；
 * - Rule 的用户级入口在三种宿主中并不对称，Cursor User Rules 甚至没有独立文件协议，因此当前
 *   返回不支持计划，禁止把项目 Rule 受管区块协议直接套到用户目录。
 *
 * MCP 中央快照可能包含用户明确选择的 Literal Header/环境变量值；执行时按原值投影。SecretRef
 * 仍只包含来源键，其解析出的真实值不得进入计划、结果或错误。
 */
class CentralUserConfigurationSyncService(
    private val centralArtifactService: CentralArtifactService,
    userHome: Path = Path.of(requireNotNull(System.getProperty("user.home")) { "无法确定当前用户主目录。" }),
    private val codexSkillDirectory: CodexSkillDirectory = AppPaths.codexSkillDirectory(),
    private val cursorSkillDirectory: CursorSkillDirectory = AppPaths.cursorSkillDirectory(),
    private val backupsRoot: Path = AppPaths.backupsDirectory(),
    private val fileHasher: FileHasher = FileHasher(),
    private val fileDiffService: FileDiffService = FileDiffService(fileHasher),
    private val skillVariantComparisonService: SkillVariantComparisonService =
        SkillVariantComparisonService(fileHasher, fileDiffService),
    private val safeDirectories: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val atomicMover: AtomicPathMover = NioAtomicPathMover,
    private val mcpParser: McpConfigurationParser = McpConfigurationParser(),
    private val mcpCodec: McpCanonicalCodec = McpCanonicalCodec(),
    private val mcpSemanticFingerprint: McpSemanticFingerprint = McpSemanticFingerprint(mcpCodec),
    private val mcpEnvFileConverter: McpEnvFileConverter = McpEnvFileConverter(),
    private val mcpDifferenceService: McpDifferenceService = McpDifferenceService(),
    private val mcpWriter: McpSafeConfigurationWriter = McpSafeConfigurationWriter(),
    private val userSkillSyncAuditRepository: UserSkillSyncAuditRepository = UserSkillSyncAuditRepository.NONE,
    private val userMcpSyncAuditRepository: UserMcpSyncAuditRepository = UserMcpSyncAuditRepository.NONE,
    private val now: () -> Instant = Instant::now,
) {
    /** 构造时固定规范化用户根，避免执行期间系统属性变化扩大路径边界。 */
    private val normalizedUserHome = userHome.toAbsolutePath().normalize()

    /**
     * 批量检查全部中央 MCP 在 Codex、Cursor、Claude 用户级配置中的实际内容状态。
     *
     * 三种用户级 MCP 都是可容纳多个 Server 的共享文件。这里先对每个工具的标准入口最多解析一次，
     * 再用“Server 精确名称 + 跨工具语义指纹”与每条中央 ACTIVE Revision 比较，避免中央 MCP 数量
     * 增长后按行重复读取同一文件。检查全程只读，不计算或保存共享配置整文件 Hash；单 Server Hash
     * 仅存在于本次返回快照中，不包含在普通日志或界面文本中。
     *
     * 单个工具配置损坏、权限不足或不是普通文件时，只把该工具标记为
     * [CentralUserMcpSyncState.UNAVAILABLE]，不会阻止其它工具和中央列表展示。ACTIVE 快照自身不一致
     * 时同样返回“无法判断”，防止用损坏中央内容得出错误的“已同步”。
     *
     * @return 以中央制品 ID 和目标工具为键的同步状态，以及不含配置正文的工具级安全提示。
     * @throws java.sql.SQLException 读取中央制品数据库失败时抛出；调用方应保留上一份成功快照。
     */
    fun inspectMcpUserSyncStates(): CentralUserMcpSyncSnapshot {
        val managed = centralArtifactService.listManagedMcps()
        if (managed.isEmpty()) return CentralUserMcpSyncSnapshot(emptyMap(), emptyList())

        val warnings = mutableListOf<String>()
        val targets = ToolType.entries.associateWith { tool ->
            runCatching { readUserMcpTarget(tool) }.getOrElse {
                // 解析异常可能来自包含敏感正文的第三方错误；摘要只标出工具，不拼接原始异常消息。
                warnings += "${tool.displayName} 用户级 MCP 配置暂时无法比较，请检查文件格式和读取权限。"
                UserMcpTargetSnapshot.Unavailable
            }
        }
        val states = managed.associate { item ->
            item.artifact.id to ToolType.entries.associateWith { tool ->
                compareManagedMcpWithUserTarget(item, tool, targets.getValue(tool))
            }
        }
        return CentralUserMcpSyncSnapshot(states, warnings)
    }

    /**
     * 读取一个工具的标准用户级 MCP 入口并按精确 Server 名称建立内存索引。
     *
     * @param tool Codex、Cursor 或 Claude；路径由 [userMcpTarget] 统一解析并限制在用户目录内。
     * @return 目标缺失或已解析 Server 索引；不会返回共享文件正文。
     * @throws IllegalArgumentException 目标存在但不是普通非链接文件时抛出。
     * @throws java.io.IOException 文件读取失败时抛出。
     */
    private fun readUserMcpTarget(tool: ToolType): UserMcpTargetSnapshot {
        val target = userMcpTarget(tool)
        safeDirectories.validateTarget(normalizedUserHome, target)
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return UserMcpTargetSnapshot.Missing
        require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
            "${tool.displayName} 用户级 MCP 目标不是普通文件：$target"
        }
        val servers = mcpParser.parse(tool, target).document.servers.associateBy { server -> server.name }
        return UserMcpTargetSnapshot.Available(sourcePath = target, serversByName = servers)
    }

    /**
     * 比较一条中央 MCP 与一个已读取用户目标。
     *
     * 名称采用与安全写入器一致的精确键语义；大小写不同表示两个目标键，不能误报为已同步。
     * 完整 canonical 编码异常或 ACTIVE Hash 不一致时返回无法判断，不尝试修复中央快照；中央完整
     * Hash 验证通过后再比较语义指纹，使 Codex 为协议补出的默认值不会被误报为用户修改。
     */
    private fun compareManagedMcpWithUserTarget(
        item: ManagedMcpLibraryItem,
        targetTool: ToolType,
        target: UserMcpTargetSnapshot,
    ): CentralUserMcpSyncState {
        val server = item.server ?: return CentralUserMcpSyncState.INACTIVE
        val activeHash = item.activeRevision?.contentHash ?: return CentralUserMcpSyncState.INACTIVE
        val centralHash = runCatching { mcpCodec.encode(server).contentHash }.getOrNull()
            ?: return CentralUserMcpSyncState.UNAVAILABLE
        if (centralHash != activeHash) return CentralUserMcpSyncState.UNAVAILABLE
        // “内容相同”必须建立在目标工具能够解释该内容的前提上。否则旧版本曾写入的未知字段可能
        // 让 canonical/语义指纹相同，却被错误展示为已同步；envFile 对 Codex/Claude 即属此类。
        if (McpTargetCompatibilityPolicy.issues(targetTool, server).isNotEmpty()) {
            return CentralUserMcpSyncState.UNSUPPORTED
        }

        return when (target) {
            UserMcpTargetSnapshot.Missing -> CentralUserMcpSyncState.NOT_SYNCED
            UserMcpTargetSnapshot.Unavailable -> CentralUserMcpSyncState.UNAVAILABLE
            is UserMcpTargetSnapshot.Available -> {
                val current = target.serversByName[server.name]
                    ?: return CentralUserMcpSyncState.NOT_SYNCED
                val comparableCurrent = projectCursorEnvFileForComparison(
                    targetTool = targetTool,
                    sourcePath = target.sourcePath,
                    currentServer = current,
                    centralServer = server,
                )
                val targetHash = runCatching { mcpSemanticFingerprint.calculate(comparableCurrent) }.getOrNull()
                    ?: return CentralUserMcpSyncState.UNAVAILABLE
                val centralSemanticHash = runCatching { mcpSemanticFingerprint.calculate(server) }.getOrNull()
                    ?: return CentralUserMcpSyncState.UNAVAILABLE
                if (targetHash == centralSemanticHash) {
                    CentralUserMcpSyncState.SYNCED
                } else {
                    CentralUserMcpSyncState.DIFFERENT
                }
            }
        }
    }

    /**
     * 为一个中央制品和固定用户工具生成只读计划。
     *
     * @param artifactId ACTIVE 中央制品 ID。
     * @param artifactType 调用方快照中的类型；服务会与实时中央记录交叉校验。
     * @param targetTool 用户明确选择的目标工具。
     * @return 包含目标路径、双 Hash、状态和操作的安全计划。
     */
    fun plan(
        artifactId: String,
        artifactType: ArtifactType,
        targetTool: ToolType,
    ): CentralUserSyncPlan {
        val artifact = centralArtifactService.validateArtifactForSyncNavigation(artifactId, artifactType)
        return when (artifact.type) {
            ArtifactType.SKILL -> planSkill(
                artifact.id,
                artifact.name,
                artifact.activeVersionId,
                artifact.activeContentHash,
                artifact.workingPath,
                targetTool,
            )
            ArtifactType.MCP -> planMcp(
                artifact.id,
                artifact.name,
                artifact.activeVersionId,
                artifact.activeContentHash,
                targetTool,
            )
            ArtifactType.RULE -> CentralUserSyncPlan(
                artifactId = artifact.id,
                artifactName = artifact.name,
                artifactType = ArtifactType.RULE,
                targetTool = targetTool,
                targetPath = null,
                centralContentHash = requireNotNull(artifact.activeContentHash),
                targetContentHash = null,
                targetFileHash = null,
                state = SyncState.CONFLICT,
                operationType = SyncOperationType.CONFLICT,
                explanation = "Rule 暂不支持中央制品同步到用户级；三种工具的用户规则入口无法使用同一安全协议表达。",
                executionSupported = false,
                activeVersionId = artifact.activeVersionId,
            )
        }
    }

    /**
     * 执行一条用户级计划。
     *
     * 执行前按中央 ID、类型和目标工具完整重规划，所有安全字段必须与确认计划一致。目标不同内容只
     * 在 [allowUnmanagedOverwrite] 为 true 时接管；Rule 或其它不支持项始终拒绝。
     */
    fun execute(
        approvedPlan: CentralUserSyncPlan,
        allowUnmanagedOverwrite: Boolean,
        batchId: String = UUID.randomUUID().toString(),
    ): CentralUserSyncResult {
        val fresh = plan(approvedPlan.artifactId, approvedPlan.artifactType, approvedPlan.targetTool)
        require(fresh == approvedPlan) { "用户级目标或中央制品已变化，请重新生成同步计划。" }
        require(fresh.executionSupported) { fresh.explanation }
        require(
            fresh.operationType != SyncOperationType.CONFLICT ||
                (fresh.state == SyncState.UNMANAGED && allowUnmanagedOverwrite),
        ) {
            "用户级目标已有不同内容，但本次执行未携带接管授权。"
        }
        return when (fresh.artifactType) {
            ArtifactType.SKILL -> executeAuditedSkill(fresh, batchId)
            ArtifactType.MCP -> executeAuditedMcp(fresh, batchId)
            ArtifactType.RULE -> error(fresh.explanation)
        }
    }

    /**
     * 在中央 MCP 改写用户共享配置前创建独立审计，并把 writer 返回的 before 备份写入终态。
     *
     * 审计刻意不保存目标文件 Hash、Server canonical 或 Diff，因为其中可能包含用户明确选择的
     * Literal 密钥值；STARTED 中断只提示人工核对，不能借用项目 MCP 的双 Hash 恢复协议。
     */
    private fun executeAuditedMcp(plan: CentralUserSyncPlan, batchId: String): CentralUserSyncResult {
        require(batchId.isNotBlank()) { "用户级 MCP 同步批次 ID 不能为空。" }
        val auditId = UUID.randomUUID().toString()
        userMcpSyncAuditRepository.create(
            UserMcpSyncAuditRecord(
                id = auditId,
                batchId = batchId,
                sourceKind = UserMcpSyncSourceKind.CENTRAL,
                artifactId = plan.artifactId,
                activeVersionId = requireNotNull(plan.activeVersionId) { "用户级 MCP 计划缺少 ACTIVE Revision。" },
                serverName = plan.artifactName,
                sourceTool = null,
                targetTool = plan.targetTool,
                targetPath = requireNotNull(plan.targetPath) { "用户级 MCP 计划缺少目标路径。" },
                operationType = plan.operationType,
                status = UserMcpSyncAuditStatus.STARTED,
                createdAt = now(),
                completedAt = null,
                backupPath = null,
                errorMessage = null,
            ),
        )
        val result = try {
            executeMcp(plan, batchId, auditId)
        } catch (error: Exception) {
            runCatching { userMcpSyncAuditRepository.markFailed(auditId, safeAuditError(error), null, now()) }
            throw error
        }
        try {
            userMcpSyncAuditRepository.markSucceeded(auditId, result.backupPath, now())
        } catch (auditError: Exception) {
            throw IllegalStateException(
                "用户级 MCP 已同步，但操作日志未能完成：${safeAuditError(auditError)}",
                auditError,
            )
        }
        return result
    }

    /**
     * 在任何目标变更前创建独立用户级审计，并把成功或失败终态写回同一记录。
     *
     * 审计只复用界面批次 ID 做展示聚合，不创建项目、订阅或同步基线。终态落库失败时保留 STARTED，
     * 让操作日志明确提示人工核对；不能把已经发生的文件变更伪报为没有执行。
     */
    private fun executeAuditedSkill(plan: CentralUserSyncPlan, batchId: String): CentralUserSyncResult {
        require(batchId.isNotBlank()) { "用户级 Skill 同步批次 ID 不能为空。" }
        val auditId = UUID.randomUUID().toString()
        val target = requireNotNull(plan.targetPath) { "用户级 Skill 计划缺少目标路径。" }
        userSkillSyncAuditRepository.create(
            UserSkillSyncAuditRecord(
                id = auditId,
                batchId = batchId,
                artifactId = plan.artifactId,
                activeVersionId = requireNotNull(plan.activeVersionId) { "用户级 Skill 计划缺少 ACTIVE Revision。" },
                skillName = plan.artifactName,
                targetTool = plan.targetTool,
                targetPath = target,
                operationType = plan.operationType,
                expectedCentralHash = plan.centralContentHash,
                expectedTargetHash = plan.targetContentHash,
                status = UserSkillSyncAuditStatus.STARTED,
                createdAt = now(),
                completedAt = null,
                actualTargetHash = null,
                backupPath = null,
                errorMessage = null,
            ),
        )
        val expectedBackup = skillBackupPath(batchId, auditId)
        val result = try {
            executeSkill(plan, expectedBackup)
        } catch (error: Exception) {
            val retainedBackup = expectedBackup.takeIf { path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) }
            runCatching {
                userSkillSyncAuditRepository.markFailed(auditId, safeAuditError(error), retainedBackup, now())
            }
            throw error
        }
        try {
            userSkillSyncAuditRepository.markSucceeded(
                id = auditId,
                actualTargetHash = plan.centralContentHash,
                backupPath = result.backupPath,
                completedAt = now(),
            )
        } catch (auditError: Exception) {
            throw IllegalStateException(
                "用户级 Skill 已同步，但操作日志未能完成：${safeAuditError(auditError)}",
                auditError,
            )
        }
        return result
    }

    /** Skill 计划只比较中央工作目录与目标目录 Hash，不读取或执行其中脚本。 */
    private fun planSkill(
        artifactId: String,
        artifactName: String,
        activeVersionId: String?,
        centralHash: String?,
        workingPath: Path?,
        targetTool: ToolType,
    ): CentralUserSyncPlan {
        val source = requireNotNull(workingPath) { "中央 Skill 缺少工作目录：$artifactName" }
            .toAbsolutePath().normalize()
        val expectedCentralHash = requireNotNull(centralHash) { "中央 Skill 没有 ACTIVE Hash：$artifactName" }
        require(Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(source)) {
            "中央 Skill 工作目录不存在或是链接：$source"
        }
        require(fileHasher.hash(source) == expectedCentralHash) {
            "中央 Skill 工作目录尚未刷新或已损坏：$source"
        }
        val target = userSkillTarget(artifactName, targetTool)
        safeDirectories.validateTarget(normalizedUserHome, target)
        val targetHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
                "用户级 Skill 目标不是普通目录：$target"
            }
            fileHasher.hash(target)
        } else {
            null
        }
        val state = when (targetHash) {
            null -> SyncState.MISSING
            expectedCentralHash -> SyncState.IN_SYNC
            else -> SyncState.UNMANAGED
        }
        // 用户级 Skill 与项目级 Skill 使用同一文件清单算法，保证卡片中的新增、修改、删除含义一致。
        val fileDiffs = fileDiffService.compare(source, target)
        return CentralUserSyncPlan(
            artifactId = artifactId,
            artifactName = artifactName,
            artifactType = ArtifactType.SKILL,
            targetTool = targetTool,
            targetPath = target,
            centralContentHash = expectedCentralHash,
            targetContentHash = targetHash,
            targetFileHash = targetHash,
            state = state,
            operationType = when (state) {
                SyncState.MISSING -> SyncOperationType.CREATE
                SyncState.IN_SYNC -> SyncOperationType.NO_CHANGE
                else -> SyncOperationType.CONFLICT
            },
            explanation = when (state) {
                SyncState.MISSING -> "用户级目标缺失，将创建目录。"
                SyncState.IN_SYNC -> "用户级 Skill 与中央 ACTIVE 内容一致。"
                else -> "用户级目标已有不同内容；执行本次计划将默认备份、接管并原子替换。"
            },
            activeVersionId = activeVersionId,
            fileDiffs = fileDiffs,
        )
    }

    /**
     * 为用户级 Skill 计划按需生成与项目级相同的文件级和逐行文本 Diff。
     *
     * @param approvedPlan 当前确认窗持有的用户级只读计划，必须属于 Skill。
     * @return 中央 ACTIVE 在左、当前用户目标在右的有限安全预览。
     * @throws IllegalStateException 中央 Revision、目标路径或任一侧 Hash 已变化时抛出。
     * @throws IllegalArgumentException 计划类型、路径或 Hash 证据不合法时抛出。
     * @throws java.io.IOException 文件读取失败时抛出；方法没有写入副作用。
     */
    fun buildSkillDiffPreview(approvedPlan: CentralUserSyncPlan): List<SkillVariantFileDiff> {
        require(approvedPlan.artifactType == ArtifactType.SKILL) { "只有用户级 Skill 支持文件 Diff。" }
        val fresh = plan(approvedPlan.artifactId, approvedPlan.artifactType, approvedPlan.targetTool)
        check(fresh == approvedPlan) { "用户级目标或中央 Skill 已变化，请重新生成同步计划。" }
        val artifact = centralArtifactService.validateArtifactForSyncNavigation(
            approvedPlan.artifactId,
            ArtifactType.SKILL,
        )
        val source = requireNotNull(artifact.workingPath).toAbsolutePath().normalize()
        val target = requireNotNull(approvedPlan.targetPath).toAbsolutePath().normalize()
        return skillVariantComparisonService.comparePaths(
            leftPath = source,
            rightPath = target,
            expectedLeftHash = approvedPlan.centralContentHash,
            expectedRightHash = approvedPlan.targetContentHash,
        )
    }

    /**
     * 为用户级 MCP 计划按需生成单 Server 双栏 Diff。
     *
     * 方法先完整重规划并要求结果仍等于确认窗中的旧计划，因此中央 ACTIVE Revision、共享配置整文件
     * Hash、单 Server Hash、兼容性和目标路径任一变化都会拒绝预览。返回正文只包含目标工具当前的
     * 同名 Server 与中央 Server；Cursor envFile 仍按规划阶段的可证明转换规则比较，SecretRef 不解析
     * 实际环境变量值。Literal 属于用户明确保留的配置语义，可能显示在窗口中但不会持久化或写日志。
     *
     * @param approvedPlan 当前确认窗持有的用户级 MCP 只读计划，目标路径必须位于构造时固定的用户根。
     * @return 左侧为用户级当前 Server、右侧为中央 ACTIVE Server 的 canonical JSON 与字段差异。
     * @throws IllegalStateException 中央或用户级目标在计划生成后变化、ACTIVE 内容损坏时抛出。
     * @throws IllegalArgumentException 计划不是 MCP、目标路径不安全或配置格式不合法时抛出。
     * @throws java.io.IOException 文件读取失败时抛出；方法不写配置、数据库或审计日志。
     */
    fun buildMcpDiffPreview(approvedPlan: CentralUserSyncPlan): McpCentralComparison {
        require(approvedPlan.artifactType == ArtifactType.MCP) { "只有用户级 MCP 支持 MCP canonical Diff。" }
        val fresh = plan(approvedPlan.artifactId, approvedPlan.artifactType, approvedPlan.targetTool)
        check(fresh == approvedPlan) { "用户级目标或中央 MCP 已变化，请重新生成同步计划。" }

        val item = centralArtifactService.listManagedMcps().firstOrNull { candidate ->
            candidate.artifact.id == approvedPlan.artifactId
        } ?: error("找不到中央 MCP：${approvedPlan.artifactId}")
        val centralServer = requireNotNull(item.server) { "中央 MCP 已停用或快照损坏：${approvedPlan.artifactName}" }
        check(mcpCodec.encode(centralServer).contentHash == approvedPlan.centralContentHash) {
            "中央 MCP canonical 内容已变化，请重新生成同步计划。"
        }

        val target = requireNotNull(approvedPlan.targetPath).toAbsolutePath().normalize()
        safeDirectories.validateTarget(normalizedUserHome, target)
        val currentServer = if (approvedPlan.targetFileHash == null) {
            null
        } else {
            mcpParser.parse(approvedPlan.targetTool, target).document.servers
                .firstOrNull { candidate -> candidate.name == centralServer.name }
        }
        val comparableCurrent = currentServer?.let { current ->
            projectCursorEnvFileForComparison(approvedPlan.targetTool, target, current, centralServer)
        }

        // 视觉 Diff 与状态判断采用同一语义归一化；原始 Server/整文件 Hash 已由 fresh == approvedPlan
        // 完整证明，不能用这里的归一化 canonical 替代 writer 的并发校验依据。
        val normalizedCentral = mcpSemanticFingerprint.normalizeForComparison(centralServer)
        val normalizedCurrent = comparableCurrent?.let(mcpSemanticFingerprint::normalizeForComparison)
        val currentDocument = McpConfigurationDocument(
            tool = approvedPlan.targetTool,
            sourcePath = target,
            servers = normalizedCurrent?.let(::listOf).orEmpty(),
            unknownTopLevelFields = emptyMap(),
        )
        val centralDocument = currentDocument.copy(servers = listOf(normalizedCentral))
        return McpCentralComparison(
            differences = mcpDifferenceService.compare(currentDocument, centralDocument),
            sourceCanonicalText = normalizedCurrent
                ?.let { server -> String(mcpCodec.encode(server).bytes, StandardCharsets.UTF_8) }
                .orEmpty(),
            centralCanonicalText = String(mcpCodec.encode(normalizedCentral).bytes, StandardCharsets.UTF_8),
        )
    }

    /**
     * MCP 计划按单 Server 跨工具语义指纹判断状态，不把整个共享配置文件纳入普通内容 Hash。
     *
     * [CentralUserSyncPlan.targetContentHash] 仍保存目标原始 canonical Hash，供 writer 执行前进行精确
     * 乐观并发校验；状态比较单独使用语义指纹，二者不能混用。
     */
    private fun planMcp(
        artifactId: String,
        artifactName: String,
        activeVersionId: String?,
        centralHash: String?,
        targetTool: ToolType,
    ): CentralUserSyncPlan {
        val item = centralArtifactService.listManagedMcps().firstOrNull { candidate ->
            candidate.artifact.id == artifactId
        } ?: error("找不到中央 MCP：$artifactId")
        val server = requireNotNull(item.server) { "中央 MCP 已停用或快照损坏：$artifactName" }
        val canonical = mcpCodec.encode(server)
        val expectedCentralHash = requireNotNull(centralHash)
        require(canonical.contentHash == expectedCentralHash) { "中央 MCP ACTIVE Hash 与快照不一致：$artifactName" }
        val target = userMcpTarget(targetTool)
        safeDirectories.validateTarget(normalizedUserHome, target)
        val targetFileHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
                "用户级 MCP 目标不是普通文件：$target"
            }
            fileHasher.hash(target)
        } else {
            null
        }
        val currentServer = if (targetFileHash != null) {
            mcpParser.parse(targetTool, target).document.servers.firstOrNull { candidate ->
                // MCP Server 名称是 JSON/TOML 映射键，写入器按精确键替换；这里必须采用相同语义。
                // 忽略大小写会把另一个合法键误报成“可接管”，随后写入器又因精确键不符拒绝执行。
                candidate.name == server.name
            }
        } else {
            null
        }
        val targetServerHash = currentServer?.let { current -> mcpCodec.encode(current).contentHash }
        val comparableCurrentServer = currentServer?.let { current ->
            projectCursorEnvFileForComparison(targetTool, target, current, server)
        }
        val compatibilityIssues = McpTargetCompatibilityPolicy.issues(targetTool, server)
        val state = when {
            compatibilityIssues.isNotEmpty() -> SyncState.CONFLICT
            currentServer == null -> SyncState.MISSING
            mcpSemanticFingerprint.equivalent(server, requireNotNull(comparableCurrentServer)) -> SyncState.IN_SYNC
            else -> SyncState.UNMANAGED
        }
        val centralDocument = McpConfigurationDocument(
            tool = targetTool,
            sourcePath = target,
            servers = listOf(server),
            unknownTopLevelFields = emptyMap(),
        )
        val targetDocument = centralDocument.copy(servers = comparableCurrentServer?.let(::listOf).orEmpty())
        val differences = if (state == SyncState.IN_SYNC) {
            emptyList()
        } else {
            mcpDifferenceService.compare(targetDocument, centralDocument)
        }
        return CentralUserSyncPlan(
            artifactId = artifactId,
            artifactName = artifactName,
            artifactType = ArtifactType.MCP,
            targetTool = targetTool,
            targetPath = target,
            centralContentHash = expectedCentralHash,
            targetContentHash = targetServerHash,
            targetFileHash = targetFileHash,
            state = state,
            operationType = when (state) {
                SyncState.MISSING -> SyncOperationType.CREATE
                SyncState.IN_SYNC -> SyncOperationType.NO_CHANGE
                else -> SyncOperationType.CONFLICT
            },
            explanation = when (state) {
                SyncState.MISSING -> "用户级配置中没有该 MCP Server，将局部新增。"
                SyncState.IN_SYNC -> "用户级 MCP Server 与中央 ACTIVE 内容一致。"
                SyncState.CONFLICT -> compatibilityIssues.joinToString("；")
                else -> "用户级配置存在不同内容的同名 MCP Server；执行本次计划将默认接管并局部更新。"
            },
            executionSupported = compatibilityIssues.isEmpty(),
            activeVersionId = activeVersionId,
            mcpDifferences = differences,
        )
    }

    /** Skill 执行保留成功前备份，并通过同父原子移动实现创建或替换。 */
    private fun executeSkill(plan: CentralUserSyncPlan, expectedBackup: Path): CentralUserSyncResult {
        if (plan.operationType == SyncOperationType.NO_CHANGE) {
            return CentralUserSyncResult(plan, changed = false, backupPath = null)
        }
        val source = centralArtifactService
            .validateArtifactForSyncNavigation(plan.artifactId, ArtifactType.SKILL)
            .workingPath
            ?.toAbsolutePath()
            ?.normalize()
            ?: error("中央 Skill 缺少工作目录：${plan.artifactName}")
        val target = requireNotNull(plan.targetPath)
        val token = UUID.randomUUID().toString()
        Files.createDirectories(target.parent)
        safeDirectories.validateTarget(normalizedUserHome, target)
        val staging = target.resolveSibling(".${target.fileName}.central-user-staging-$token")
        val rollback = target.resolveSibling(".${target.fileName}.central-user-rollback-$token")
        val targetExisted = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        val backup = expectedBackup.takeIf { targetExisted }
        try {
            safeDirectories.copyTree(source, staging)
            require(fileHasher.hash(staging) == plan.centralContentHash) { "用户级 Skill staging Hash 不一致。" }
            require(fileHasher.hash(source) == plan.centralContentHash) { "中央 Skill 在复制期间发生变化。" }
            if (targetExisted) {
                require(fileHasher.hash(target) == plan.targetContentHash) { "用户级 Skill 目标在执行前发生变化。" }
                safeDirectories.copyTree(target, requireNotNull(backup))
                atomicMover.move(target, rollback)
            }
            try {
                atomicMover.move(staging, target)
                require(fileHasher.hash(target) == plan.centralContentHash) { "用户级 Skill 写后 Hash 校验失败。" }
            } catch (error: Exception) {
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    runCatching { safeDirectories.deleteCreatedPath(target, normalizedUserHome) }
                        .exceptionOrNull()
                        ?.let(error::addSuppressed)
                }
                if (Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
                    runCatching { atomicMover.move(rollback, target) }.exceptionOrNull()?.let(error::addSuppressed)
                }
                throw error
            }
            if (Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) {
                safeDirectories.deleteCreatedPath(rollback, normalizedUserHome)
            }
            return CentralUserSyncResult(plan, changed = true, backupPath = backup)
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                safeDirectories.deleteCreatedPath(staging, normalizedUserHome)
            }
            // rollback 在正常完成时已删除，失败恢复后也应不存在；若仍保留则不能猜测删除，以便人工恢复。
        }
    }

    /** 按统一操作批次布局生成完整 before 目录；审计 ID 保证同一批次内多目标互不碰撞。 */
    private fun skillBackupPath(batchId: String, auditId: String): Path =
        SyncBackupLayout.batchDirectory(backupsRoot, batchId)
            .resolve("user-skill-$auditId")
            .resolve("before")
            .toAbsolutePath()
            .normalize()

    /** 错误审计只保留有界摘要，避免第三方异常正文或路径内容无限进入 SQLite。 */
    private fun safeAuditError(error: Throwable): String =
        (error.message ?: error::class.simpleName ?: "未知错误").take(MAX_SAFE_AUDIT_ERROR_LENGTH)

    /** MCP 执行通过共享安全写入器局部新增/更新 Server，并保留其它配置。 */
    private fun executeMcp(plan: CentralUserSyncPlan, batchId: String, auditId: String): CentralUserSyncResult {
        if (plan.operationType == SyncOperationType.NO_CHANGE) {
            return CentralUserSyncResult(plan, changed = false, backupPath = null)
        }
        val item = centralArtifactService.listManagedMcps().firstOrNull { candidate ->
            candidate.artifact.id == plan.artifactId
        } ?: error("找不到中央 MCP：${plan.artifactId}")
        val server = requireNotNull(item.server)
        val write = mcpWriter.update(
            McpConfigurationWriteRequest(
                projectRoot = normalizedUserHome,
                tool = plan.targetTool,
                targetPath = requireNotNull(plan.targetPath),
                server = server,
                expectedFileHash = plan.targetFileHash,
                expectedServerHash = plan.targetContentHash,
                backupBatchId = batchId,
                backupJobId = batchId,
                backupOperationId = auditId,
                backupProjectName = "用户级-${plan.targetTool.displayName}",
            ),
        )
        return CentralUserSyncResult(plan, changed = true, backupPath = write.backupPath)
    }

    /** 根据启动设置解析用户 Skill 目标；结果必须严格位于当前用户目录下。 */
    private fun userSkillTarget(name: String, tool: ToolType): Path {
        val relative = SkillTargetPathPolicy.relativePath(
            tool = tool,
            normalizedArtifactName = name.trim().lowercase(Locale.ROOT),
            codexDirectory = codexSkillDirectory,
            cursorDirectory = cursorSkillDirectory,
        )
        return normalizedUserHome.resolve(relative.replace('/', java.io.File.separatorChar)).toAbsolutePath().normalize()
            .also { target ->
                require(target.startsWith(normalizedUserHome) && target != normalizedUserHome) {
                    "用户级 Skill 目标越过当前用户目录：$target"
                }
            }
    }

    /** 三种工具的用户级 MCP 共享配置入口。 */
    private fun userMcpTarget(tool: ToolType): Path = when (tool) {
        ToolType.CODEX -> normalizedUserHome.resolve(".codex/config.toml")
        ToolType.CURSOR -> normalizedUserHome.resolve(".cursor/mcp.json")
        ToolType.CLAUDE -> normalizedUserHome.resolve(".claude.json")
    }.toAbsolutePath().normalize()

    /**
     * 把 Cursor 用户级 `envFile` 按中央已保存的显式选择投影为只读可比较模型。
     *
     * 该投影与项目发现使用同一个 [McpEnvFileConverter] 协议：当前 dotenv Literal 必须逐字匹配，
     * SecretRef 必须引用同名变量，忽略项必须由中央保留相同 envFile。读取失败或证据不足时返回原始
     * Server，使状态继续显示“有差异”，绝不因一次导入永久记忆等价关系。Codex/Claude 即使残留
     * envFile 也不能使用该兼容路径，因为目标宿主本身无法解释此字段。
     */
    private fun projectCursorEnvFileForComparison(
        targetTool: ToolType,
        sourcePath: Path,
        currentServer: com.ttxp.aisync.domain.McpServerDefinition,
        centralServer: com.ttxp.aisync.domain.McpServerDefinition,
    ): com.ttxp.aisync.domain.McpServerDefinition {
        if (targetTool != ToolType.CURSOR) return currentServer
        return mcpEnvFileConverter.projectForImportComparison(
            source = currentServer,
            configurationPath = sourcePath,
            central = centralServer,
        ) ?: currentServer
    }

    companion object {
        /** 独立审计错误摘要上限；与其它操作审计保持同一数量级。 */
        private const val MAX_SAFE_AUDIT_ERROR_LENGTH = 500

        /**
         * 使用当前应用数据根构造生产服务。
         *
         * 中央服务实例由应用根复用；这里只为用户级 Skill/MCP 注入独立审计仓储，不改变中央仓储身份，
         * 也不让用户级操作进入项目同步作业表。
         */
        fun createDefault(centralArtifactService: CentralArtifactService): CentralUserConfigurationSyncService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return CentralUserConfigurationSyncService(
                centralArtifactService = centralArtifactService,
                userSkillSyncAuditRepository = SqliteUserSkillSyncAuditRepository(database),
                userMcpSyncAuditRepository = SqliteUserMcpSyncAuditRepository(database),
            )
        }
    }
}

/**
 * 中央 MCP 相对某个用户级工具的只读内容状态。
 *
 * 该状态不表示 CLI 是否安装、Server 是否联通，也不授予覆盖权限；它只回答中央 ACTIVE Server
 * 与当前用户标准配置中的同名 Server 是否具有相同跨工具运行语义。
 */
enum class CentralUserMcpSyncState(val displayName: String) {
    /** 精确同名 Server 的跨工具语义指纹与中央 ACTIVE Revision 相同。 */
    SYNCED("已同步"),

    /** 用户配置存在精确同名 Server，但跨工具语义不同。 */
    DIFFERENT("有差异"),

    /** 中央 Server 含目标工具无法无损表达的字段，不能把 Hash 相同冒充为已同步。 */
    UNSUPPORTED("需转换"),

    /** 用户配置文件或精确同名 Server 不存在。 */
    NOT_SYNCED("未同步"),

    /** 用户配置或中央快照无法安全读取、解析、编码或验证。 */
    UNAVAILABLE("无法判断"),

    /** 中央制品没有 ACTIVE Revision，不能与用户级内容比较。 */
    INACTIVE("已停用"),
}

/**
 * 一次用户级 MCP 批量检查结果。
 *
 * @property statesByArtifact 第一层键为中央制品 ID，第二层键为目标工具；每个中央 MCP 固定包含
 * Codex、Cursor、Claude 三项状态。
 * @property warnings 工具级安全摘要，不包含路径正文、配置值、Header、环境变量值或 Hash。
 */
data class CentralUserMcpSyncSnapshot(
    val statesByArtifact: Map<String, Map<ToolType, CentralUserMcpSyncState>>,
    val warnings: List<String>,
)

/** 单个用户级共享配置的一次内存读取结果；作用域严格限制在批量检查调用内。 */
private sealed interface UserMcpTargetSnapshot {
    /** 标准目标文件不存在。 */
    data object Missing : UserMcpTargetSnapshot

    /** 目标存在但无法安全读取或解析。 */
    data object Unavailable : UserMcpTargetSnapshot

    /** 已解析的 Server 仅按精确名称索引，不携带原始共享文件正文。 */
    data class Available(
        /** 已验证的标准配置绝对路径，仅用于安全解析相对 envFile。 */
        val sourcePath: Path,
        val serversByName: Map<String, com.ttxp.aisync.domain.McpServerDefinition>,
    ) : UserMcpTargetSnapshot
}

/**
 * 中央制品到一个用户级工具的只读计划。
 *
 * `targetFileHash` 仅用于 MCP 共享配置的并发保护；MCP 的 `targetContentHash` 是单 Server canonical
 * Hash，绝不能改为整文件正文 Hash 后展示或记录。
 */
data class CentralUserSyncPlan(
    val artifactId: String,
    val artifactName: String,
    val artifactType: ArtifactType,
    val targetTool: ToolType,
    val targetPath: Path?,
    val centralContentHash: String,
    val targetContentHash: String?,
    val targetFileHash: String?,
    val state: SyncState,
    val operationType: SyncOperationType,
    val explanation: String,
    val executionSupported: Boolean = true,
    /** 中央 ACTIVE Revision，用于用户级卡片和按需 Diff 预览证明当前来源版本。 */
    val activeVersionId: String? = null,
    /** Skill 文件级变化；MCP/Rule 固定为空，顺序与项目级 [FileDiff] 完全一致。 */
    val fileDiffs: List<FileDiff> = emptyList(),
    /** MCP 单 Server 结构化差异；Skill/Rule 固定为空，不包含共享配置其它 Server。 */
    val mcpDifferences: List<McpDifference> = emptyList(),
)

/** 用户级单目标执行结果；不包含配置正文、密钥或用户文件内容。 */
data class CentralUserSyncResult(
    val plan: CentralUserSyncPlan,
    val changed: Boolean,
    val backupPath: Path?,
)
