package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
import com.ttxp.aisync.domain.FileDiff
import com.ttxp.aisync.domain.ManagedMcpLibraryItem
import com.ttxp.aisync.domain.McpConfigurationDocument
import com.ttxp.aisync.domain.McpCentralComparison
import com.ttxp.aisync.domain.McpDifference
import com.ttxp.aisync.domain.RuleContentDiff
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserSkillSyncAuditRecord
import com.ttxp.aisync.domain.UserSkillSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import com.ttxp.aisync.domain.UserRuleProtocol
import com.ttxp.aisync.domain.UserRuleActivationState
import com.ttxp.aisync.domain.UserRuleSyncAuditRecord
import com.ttxp.aisync.domain.UserRuleSyncAuditStatus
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
import com.ttxp.aisync.infrastructure.database.SqliteUserRuleSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.UserRuleSyncAuditRepository
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleFileChange
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleFileRole
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleWriteRequest
import com.ttxp.aisync.infrastructure.ReferencedRuleBundleWriter
import com.ttxp.aisync.infrastructure.RuleAgentsEntryCodec
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.UserRuleManifestCodec
import com.ttxp.aisync.infrastructure.UserRuleManifestEntry
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * 把中央 ACTIVE Skill/MCP/Rule 安全投放到当前操作系统用户的 Codex、Cursor 或 Claude 配置。
 *
 * 用户级目标不是项目，不创建 `RegisteredProject`、订阅、项目扫描缓存或同步基线。本服务采用一次
 * 显式计划 + 执行前重规划语义：
 *
 * - Skill 使用同父 staging、来源/目标双 Hash、持久备份、严格原子替换和失败回滚；
 * - MCP 只局部新增或更新一个 Server，共享文件的其它 Server、未知字段与 Claude 状态保持不变；
 * - 已存在不同内容统一标记 [SyncState.UNMANAGED]；用户最终确认整份计划时默认接管，但服务层仍要求
 *   调用方传入当前计划的一次性授权并在写入前完整重规划；
 * - Rule 按宿主隔离协议：Codex 使用 Guidance + AGENTS 引用，Cursor 使用设置选中的专属本地插件，Claude
 *   使用模块化用户规则文件；Cursor 云端 Customize User Rules 始终不在写入范围内。
 *
 * MCP 中央快照可能包含用户明确选择的 Literal Header/环境变量值；执行时按原值投影。SecretRef
 * 仍只包含来源键，其解析出的真实值不得进入计划、结果或错误。
 */
class CentralUserConfigurationSyncService(
    private val centralArtifactService: CentralArtifactService,
    userHome: Path = Path.of(requireNotNull(System.getProperty("user.home")) { "无法确定当前用户主目录。" }),
    private val codexSkillDirectory: CodexSkillDirectory = AppPaths.codexSkillDirectory(),
    private val cursorSkillDirectory: CursorSkillDirectory = AppPaths.cursorSkillDirectory(),
    cursorUserRulePluginName: String = AppPaths.cursorUserRulePluginName(),
    applicationDataRoot: Path = AppPaths.dataDirectory(),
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
    private val userRuleSyncAuditRepository: UserRuleSyncAuditRepository = UserRuleSyncAuditRepository.NONE,
    private val ruleRenderer: RuleTargetFormatRenderer = RuleTargetFormatRenderer(),
    private val ruleContentDiffService: RuleContentDiffService = RuleContentDiffService(
        contextLines = 3,
        maxPreviewLines = 600,
    ),
    private val referencedRuleWriter: ReferencedRuleBundleWriter = ReferencedRuleBundleWriter(
        cursorPluginName = cursorUserRulePluginName,
    ),
    private val ruleAgentsEntryCodec: RuleAgentsEntryCodec = RuleAgentsEntryCodec(),
    private val userRuleManifestCodec: UserRuleManifestCodec = UserRuleManifestCodec(
        cursorPluginName = cursorUserRulePluginName,
    ),
    private val now: () -> Instant = Instant::now,
) {
    /** 构造时固定规范化用户根，避免执行期间系统属性变化扩大路径边界。 */
    private val normalizedUserHome = userHome.toAbsolutePath().normalize()

    /**
     * 用户级 Rule 所有权证据统一归档到应用数据根；该根可位于用户目录外或其它磁盘，因此不能用
     * [normalizedUserHome] 代替其路径边界。
     */
    private val normalizedApplicationDataRoot = applicationDataRoot.toAbsolutePath().normalize()

    /** 所有权与激活清单的统一状态根；宿主目录不再创建应用私有 `.ai-sync-tool` 子目录。 */
    private val userRuleStateRoot = AppPaths.resolveUserRuleStateDirectory(normalizedApplicationDataRoot)

    /** 构造时固定安全插件名，使计划、执行前重规划与 manifest 校验共享同一身份。 */
    private val normalizedCursorUserRulePluginName =
        CursorUserRulePluginNamePolicy.normalize(cursorUserRulePluginName)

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
     * 批量检查全部中央 Rule 在 Codex、Cursor、Claude 用户级协议目标中的实际状态。
     *
     * 检查复用用户级 Rule 的生产规划器，因此 Codex 的 Guidance、活动 AGENTS 引用和所有权清单，
     * Cursor 的本地插件清单与 ownership，以及 Claude 的独立规则文件都会进入同一判断口径。该方法
     * 只读取目标并生成内存状态，不创建订阅、审计或用户文件；单条 Rule/工具读取失败时仅把对应项
     * 标记为 [CentralUserRuleSyncState.UNAVAILABLE]，避免阻断其它中央行展示。
     *
     * @return 以中央制品 ID 和固定三端工具为键的状态、精确目标路径，以及不含 Rule 正文或 Hash 的
     * 安全提示。目标路径只用于把发现来源绑定到真实协议目标，不进入普通日志。
     * @throws java.sql.SQLException 读取中央制品数据库失败时抛出；调用方应保留上一份成功快照。
     */
    fun inspectRuleUserSyncStates(): CentralUserRuleSyncSnapshot {
        val managed = centralArtifactService.listManagedRules()
        if (managed.isEmpty()) return CentralUserRuleSyncSnapshot(emptyMap(), emptyMap(), emptyList())

        val failedTools = linkedSetOf<ToolType>()
        val targetTools = listOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE)
        val targets = managed.associate { item ->
            item.artifact.id to targetTools.associateWith { tool ->
                if (item.artifact.activeVersionId == null || item.activeContent == null) {
                    CentralUserRuleSyncTarget(CentralUserRuleSyncState.INACTIVE, targetPath = null)
                } else {
                    runCatching {
                        val plan = planRule(
                            artifactId = item.artifact.id,
                            artifactName = item.artifact.name,
                            activeVersionId = item.artifact.activeVersionId,
                            centralHash = item.artifact.activeContentHash,
                            targetTool = tool,
                        )
                        CentralUserRuleSyncTarget(centralUserRuleSyncState(plan), plan.targetPath)
                    }.getOrElse {
                        // 文件异常可能携带用户 Rule 正文或本机路径，列表提示只保留安全身份。
                        failedTools += tool
                        CentralUserRuleSyncTarget(CentralUserRuleSyncState.UNAVAILABLE, targetPath = null)
                    }
                }
            }
        }
        val states = targets.mapValues { (_, byTool) ->
            byTool.mapValues { (_, target) -> target.state }
        }
        val warnings = failedTools.map { tool ->
            "${tool.displayName} 的部分用户级 Rule 暂时无法比较，请检查标准目标和中央快照。"
        }
        return CentralUserRuleSyncSnapshot(states, targets, warnings)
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
            ArtifactType.RULE -> planRule(artifact.id, artifact.name, artifact.activeVersionId, artifact.activeContentHash, targetTool)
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
            ArtifactType.RULE -> executeAuditedRule(fresh, batchId)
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

    /**
     * 把中央 ACTIVE Rule 规划为目标宿主真实支持的用户级协议。
     *
     * Cursor 使用固定父目录下设置选中的本地插件而不是云端 Customize User Rules；Codex 把正文放入 Guidance，并在
     * 当前生效的用户 AGENTS 文件中维护引用；Claude 使用官方模块化用户规则目录。方法只读现场文件，
     * 多文件协议把每个旧/新 Hash 一并放入计划，执行前由 [execute] 完整重规划。
     */
    private fun planRule(
        artifactId: String,
        artifactName: String,
        activeVersionId: String?,
        centralHash: String?,
        targetTool: ToolType,
    ): CentralUserSyncPlan {
        val item = centralArtifactService.listManagedRules().firstOrNull { candidate ->
            candidate.artifact.id == artifactId
        } ?: error("找不到中央 Rule：$artifactId")
        val content = requireNotNull(item.activeContent) { "中央 Rule 已停用或快照损坏：$artifactName" }
        val expectedCentralHash = requireNotNull(centralHash) { "中央 Rule 没有 ACTIVE Hash：$artifactName" }
        val versionId = requireNotNull(activeVersionId) { "中央 Rule 没有 ACTIVE Revision：$artifactName" }
        if (targetTool !in content.supportedTools) {
            return CentralUserSyncPlan(
                artifactId = artifactId,
                artifactName = artifactName,
                artifactType = ArtifactType.RULE,
                targetTool = targetTool,
                targetPath = null,
                centralContentHash = expectedCentralHash,
                targetContentHash = null,
                targetFileHash = null,
                state = SyncState.CONFLICT,
                operationType = SyncOperationType.CONFLICT,
                explanation = "中央 Rule 当前 Revision 未启用 ${targetTool.displayName} 目标。",
                executionSupported = false,
                activeVersionId = versionId,
                ruleProtocol = userRuleProtocol(targetTool),
                ruleActivationState = UserRuleActivationState.UNAVAILABLE,
            )
        }

        val payload = buildUserRulePayload(item.metadata.title, artifactId, versionId, content, targetTool)
        val plannedFiles = payload.files.map { file ->
            safeDirectories.validateTarget(userRuleBoundaryRoot(file.path), file.path)
            val previousHash = currentRegularFileHash(file.path)
            UserRulePlannedFile(file.role.name, file.path, previousHash, file.hash)
        }
        val primary = plannedFiles.first { file -> file.path == payload.primaryPath }
        val allMatch = plannedFiles.all { file -> file.previousHash == file.desiredHash }
        /*
         * Codex AGENTS 和两个用户清单的期望字节均由“当前完整内容 + 安全增量”生成，Hash 不同表示
         * 本次需要追加引用或刷新所有权证据，并不表示应用要覆盖人工正文。Cursor plugin.json 例外：
         * 它是当前设置插件的所有权边界，已有不同字节必须继续按未受管冲突处理，禁止借“补全入口”接管。
         */
        val unsafeAuxiliaryConflict = plannedFiles.any { file ->
            file.role == ReferencedRuleBundleFileRole.CURSOR_PLUGIN_MANIFEST.name &&
                file.previousHash != null && file.previousHash != file.desiredHash
        }
        val state = when {
            primary.previousHash == null && unsafeAuxiliaryConflict -> SyncState.UNMANAGED
            primary.previousHash == null -> SyncState.MISSING
            primary.previousHash != primary.desiredHash -> SyncState.UNMANAGED
            allMatch -> SyncState.IN_SYNC
            unsafeAuxiliaryConflict -> SyncState.UNMANAGED
            else -> SyncState.OUTDATED
        }
        return CentralUserSyncPlan(
            artifactId = artifactId,
            artifactName = item.metadata.title,
            artifactType = ArtifactType.RULE,
            targetTool = targetTool,
            targetPath = payload.primaryPath,
            centralContentHash = expectedCentralHash,
            targetContentHash = primary.previousHash,
            targetFileHash = primary.previousHash,
            state = state,
            operationType = when (state) {
                SyncState.MISSING -> SyncOperationType.CREATE
                SyncState.OUTDATED -> SyncOperationType.UPDATE
                SyncState.IN_SYNC -> SyncOperationType.NO_CHANGE
                else -> SyncOperationType.CONFLICT
            },
            explanation = when (state) {
                SyncState.MISSING -> when (targetTool) {
                    ToolType.CODEX -> "将创建 Codex 用户 Guidance，并在当前生效的用户 AGENTS 文件中维护引用；通常从新任务开始使用最新规则。"
                    ToolType.CURSOR -> "将创建 AI Sync Tool 的 Cursor 本地插件 Rule；不会修改云端 Customize User Rules，执行后可能需要 Reload Window/重启。"
                    ToolType.CLAUDE -> "将创建 Claude Code 模块化用户规则文件，不会整体覆盖 ~/.claude/CLAUDE.md。"
                }
                SyncState.IN_SYNC -> if (targetTool == ToolType.CURSOR) {
                    "Cursor 本地插件文件与中央 ACTIVE 内容一致；若当前会话未生效，请重启或重载 Cursor。"
                } else {
                    "用户级 Rule 正文和协议辅助文件均与中央 ACTIVE 内容一致。"
                }
                SyncState.OUTDATED -> when (targetTool) {
                    ToolType.CODEX -> "Guidance 正文已一致，但用户 AGENTS 引用或管理清单需要补全；将保留现有 AGENTS 内容并安全更新，不会覆盖 Rule 正文。"
                    ToolType.CURSOR -> "Cursor 本地插件 Rule 正文已一致，但应用所有权清单需要刷新；不会修改云端 Customize User Rules。"
                    ToolType.CLAUDE -> "Claude 用户 Rule 正文已一致，但协议辅助信息需要刷新。"
                }
                else -> buildString {
                    append("用户级 Rule 正文或固定协议入口已有不同内容；确认后将先备份并按目标协议接管。")
                    if (targetTool == ToolType.CURSOR) {
                        append(" 目标仍是本地插件，不会修改云端 Customize User Rules；执行后可能需要重载 Cursor。")
                    }
                }
            },
            activeVersionId = versionId,
            ruleFiles = plannedFiles,
            ruleProtocol = userRuleProtocol(targetTool),
            ruleActivationState = ruleActivationState(targetTool, state, plannedFiles),
        )
    }

    /**
     * 为用户级 Rule 计划按需生成每个协议文件的完整只读逐行 Diff。
     *
     * 方法先完整重规划并要求结果仍等于确认窗旧计划，再从同一 ACTIVE Revision 重建目标协议字节。
     * Codex 因而会分别返回 Guidance、当前活动 AGENTS 和用户清单，Cursor 会返回本地插件 Rule、插件
     * 清单与 ownership；Claude 返回独立 Markdown 文件。正文只在调用栈和二级预览窗口中存活，不写
     * SQLite、审计或普通日志。
     *
     * @param approvedPlan 当前同步确认窗持有的用户级 Rule 计划。
     * @return 按协议安装顺序排列的文件 Diff；包括无变化文件，便于用户核对多文件 Bundle 的完整影响。
     * @throws IllegalArgumentException 计划不是 Rule、缺少目标协议或文件身份不一致时抛出。
     * @throws IllegalStateException 中央 Revision、目标 Hash、活动 AGENTS 路由或清单已变化时抛出。
     * 方法没有写盘、审计或执行副作用。
     */
    fun buildRuleDiffPreview(approvedPlan: CentralUserSyncPlan): List<UserRuleFileDiffPreview> {
        require(approvedPlan.artifactType == ArtifactType.RULE) { "只有用户级 Rule 支持 Rule 文件 Diff。" }
        val fresh = plan(approvedPlan.artifactId, approvedPlan.artifactType, approvedPlan.targetTool)
        check(fresh == approvedPlan) { "用户级目标或中央 Rule 已变化，请重新生成同步计划。" }

        val item = centralArtifactService.listManagedRules().firstOrNull { candidate ->
            candidate.artifact.id == approvedPlan.artifactId
        } ?: error("找不到中央 Rule：${approvedPlan.artifactId}")
        val payload = buildUserRulePayload(
            artifactName = item.metadata.title,
            artifactId = approvedPlan.artifactId,
            activeVersionId = requireNotNull(approvedPlan.activeVersionId) { "用户级 Rule 计划缺少 ACTIVE Revision。" },
            content = requireNotNull(item.activeContent) { "中央 Rule 已停用或快照损坏：${approvedPlan.artifactName}" },
            targetTool = approvedPlan.targetTool,
        )
        val plannedByPath = approvedPlan.ruleFiles.associateBy { file -> file.path.toAbsolutePath().normalize() }
        require(payload.files.size == plannedByPath.size) { "用户级 Rule 协议文件集合已变化，请重新生成计划。" }

        return payload.files.map { file ->
            val normalizedPath = file.path.toAbsolutePath().normalize()
            val planned = plannedByPath[normalizedPath]
                ?: throw IllegalArgumentException("用户级 Rule 协议文件路径已变化：$normalizedPath")
            require(planned.role == file.role.name && planned.desiredHash == file.hash) {
                "用户级 Rule 协议文件身份已变化，请重新生成计划。"
            }
            val currentBytes = if (planned.previousHash == null) {
                null
            } else {
                require(Files.isRegularFile(normalizedPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(normalizedPath)) {
                    "用户级 Rule 目标不再是普通文件：$normalizedPath"
                }
                Files.readAllBytes(normalizedPath).also { bytes ->
                    check(sha256(bytes) == planned.previousHash) {
                        "用户级 Rule 目标内容已变化，请重新生成同步计划。"
                    }
                }
            }
            UserRuleFileDiffPreview(
                role = file.role.name,
                path = normalizedPath,
                diff = ruleContentDiffService.compare(currentBytes, file.bytes),
            )
        }
    }

    /**
     * 根据正文和真正影响宿主加载的辅助入口计算激活状态，管理清单漂移不会被冒充为加载失败。
     *
     * @param tool 当前用户级目标工具。
     * @param state 主要正文与协议文件的综合内容状态。
     * @param files 规划期逐文件 Hash，只用于判断 AGENTS/plugin manifest 是否已安装。
     * @return 不探测运行中进程的保守激活状态；Cursor 文件就位后仍提示可能需要重载。
     */
    private fun ruleActivationState(
        tool: ToolType,
        state: SyncState,
        files: List<UserRulePlannedFile>,
    ): UserRuleActivationState {
        if (state == SyncState.MISSING) return UserRuleActivationState.NOT_INSTALLED
        if (state == SyncState.UNMANAGED || state == SyncState.CONFLICT) return UserRuleActivationState.UNAVAILABLE
        val roleInSync: (ReferencedRuleBundleFileRole) -> Boolean = { role ->
            files.firstOrNull { file -> file.role == role.name }
                ?.let { file -> file.previousHash == file.desiredHash }
                ?: false
        }
        return when (tool) {
            ToolType.CODEX -> if (roleInSync(ReferencedRuleBundleFileRole.AGENTS)) {
                UserRuleActivationState.ACTIVE
            } else {
                UserRuleActivationState.ACTIVATION_REPAIR_REQUIRED
            }
            ToolType.CURSOR -> if (roleInSync(ReferencedRuleBundleFileRole.CURSOR_PLUGIN_MANIFEST)) {
                UserRuleActivationState.RESTART_REQUIRED
            } else {
                UserRuleActivationState.ACTIVATION_REPAIR_REQUIRED
            }
            ToolType.CLAUDE -> UserRuleActivationState.ACTIVE
        }
    }

    /**
     * 为审计包裹一次 Rule 写入；审计落库失败会在任何用户文件变化前终止。
     *
     * @param plan 执行前刚完成相等性复核的 Rule 计划。
     * @param batchId 同一确认窗共享的非空批次 ID。
     * @return 单目标执行结果；备份位置是 before 文件或多文件 Bundle 目录。
     */
    private fun executeAuditedRule(plan: CentralUserSyncPlan, batchId: String): CentralUserSyncResult {
        require(batchId.isNotBlank()) { "用户级 Rule 同步批次 ID 不能为空。" }
        val auditId = UUID.randomUUID().toString()
        val protocol = requireNotNull(plan.ruleProtocol) { "用户级 Rule 计划缺少协议身份。" }
        userRuleSyncAuditRepository.create(
            UserRuleSyncAuditRecord(
                id = auditId,
                batchId = batchId,
                artifactId = plan.artifactId,
                activeVersionId = requireNotNull(plan.activeVersionId),
                ruleName = plan.artifactName,
                targetTool = plan.targetTool,
                protocol = protocol,
                targetPath = requireNotNull(plan.targetPath),
                operationType = plan.operationType,
                expectedCentralHash = plan.centralContentHash,
                expectedTargetHash = plan.targetContentHash,
                actualTargetHash = null,
                status = UserRuleSyncAuditStatus.STARTED,
                createdAt = now(),
                completedAt = null,
                backupPath = null,
                errorMessage = null,
            ),
        )
        val expectedBackup = SyncBackupLayout.batchDirectory(backupsRoot, batchId)
            .resolve("user-rule-$auditId").resolve("before").toAbsolutePath().normalize()
        val result = try {
            executeRule(plan, auditId, expectedBackup)
        } catch (error: Exception) {
            val retained = expectedBackup.takeIf { path -> Files.exists(path, LinkOption.NOFOLLOW_LINKS) }
            runCatching { userRuleSyncAuditRepository.markFailed(auditId, safeAuditError(error), retained, now()) }
            throw error
        }
        try {
            userRuleSyncAuditRepository.markSucceeded(
                auditId,
                plan.ruleFiles.first { file -> file.path == plan.targetPath }.desiredHash,
                result.backupPath,
                now(),
            )
        } catch (auditError: Exception) {
            throw IllegalStateException("用户级 Rule 已同步，但操作日志未能完成：${safeAuditError(auditError)}", auditError)
        }
        return result
    }

    /**
     * 按宿主协议执行单文件原子替换或多文件补偿事务。
     *
     * 执行期重新从已验证 ACTIVE 内容生成字节，并逐项核对计划 Hash；任何重建漂移都会在创建备份前
     * 失败。Codex/Cursor 只提交实际变化的文件，但 Bundle 中任一失败会恢复所有已经移动的目标。
     */
    private fun executeRule(plan: CentralUserSyncPlan, auditId: String, backupDirectory: Path): CentralUserSyncResult {
        if (plan.operationType == SyncOperationType.NO_CHANGE) {
            return CentralUserSyncResult(plan, changed = false, backupPath = null)
        }
        val item = centralArtifactService.listManagedRules().first { candidate -> candidate.artifact.id == plan.artifactId }
        val content = requireNotNull(item.activeContent)
        val payload = buildUserRulePayload(
            item.metadata.title,
            plan.artifactId,
            requireNotNull(plan.activeVersionId),
            content,
            plan.targetTool,
        )
        val expected = plan.ruleFiles.associateBy(UserRulePlannedFile::path)
        require(payload.files.size == expected.size && payload.files.all { file ->
            expected[file.path]?.let { it.desiredHash == file.hash && it.role == file.role.name } == true
        }) { "用户级 Rule 协议文件在执行前发生变化，请重新生成计划。" }

        val changes = payload.files.mapNotNull { file ->
            val planned = expected.getValue(file.path)
            if (planned.previousHash == planned.desiredHash) null else ReferencedRuleBundleFileChange(
                role = file.role,
                targetPath = file.path,
                content = file.bytes,
                expectedPreviousHash = planned.previousHash,
                expectedInstalledHash = planned.desiredHash,
            )
        }
        val write = referencedRuleWriter.install(
            ReferencedRuleBundleWriteRequest(
                projectRoot = normalizedUserHome,
                changes = changes,
                backupDirectory = backupDirectory,
                transactionId = auditId,
                additionalAllowedRoots = listOf(normalizedApplicationDataRoot),
            ),
        )
        return CentralUserSyncResult(plan, changed = true, backupPath = write.backupDirectory)
    }

    /** 纯内存构造三种用户协议的确定性文件集合；除读取既有清单/AGENTS 外不产生副作用。 */
    private fun buildUserRulePayload(
        artifactName: String,
        artifactId: String,
        activeVersionId: String,
        content: com.ttxp.aisync.domain.ManagedRuleContent,
        targetTool: ToolType,
    ): UserRulePayload {
        val stem = RuleTargetPathPolicy.sharedFileStem(artifactName)
        return when (targetTool) {
            ToolType.CLAUDE -> {
                val target = normalizedUserHome.resolve(".claude/rules/$stem.md").toAbsolutePath().normalize()
                val rendered = ruleRenderer.render(content.document, ToolType.CLAUDE)
                UserRulePayload(
                    target,
                    listOf(UserRulePayloadFile(ReferencedRuleBundleFileRole.CLAUDE_RULE, target, rendered.bytes, rendered.contentHash)),
                )
            }
            ToolType.CURSOR -> buildCursorUserRulePayload(stem, artifactId, activeVersionId, content)
            ToolType.CODEX -> buildCodexUserRulePayload(stem, artifactName, artifactId, activeVersionId, content)
        }
    }

    /** Cursor 当前设置插件的 manifest、所有权清单与 MDC 作为同一个补偿事务生成。 */
    private fun buildCursorUserRulePayload(
        stem: String,
        artifactId: String,
        activeVersionId: String,
        content: com.ttxp.aisync.domain.ManagedRuleContent,
    ): UserRulePayload {
        val pluginRoot = normalizedUserHome.resolve(
            ".cursor/plugins/local/$normalizedCursorUserRulePluginName",
        )
            .toAbsolutePath().normalize()
        val pluginPath = pluginRoot.resolve(".cursor-plugin/plugin.json")
        val ownershipPath = userRuleStateRoot.resolve(
            "cursor/$normalizedCursorUserRulePluginName/ownership.json",
        )
        val rulePath = pluginRoot.resolve("rules/$stem.mdc")
        val rendered = ruleRenderer.render(content.document, ToolType.CURSOR)
        val plugin = userRuleManifestCodec.encodeCursorPluginManifest()
        val current = userRuleManifestCodec.read(ownershipPath, UserRuleProtocol.CURSOR_LOCAL_PLUGIN_MDC)
        require(current.entries.none { entry ->
            entry.artifactId != artifactId && entry.targetRelativePath.equals("rules/$stem.mdc", ignoreCase = true)
        }) { "Cursor 用户插件已有其它中央 Rule 占用目标文件名：$stem.mdc" }
        val desiredEntry = UserRuleManifestEntry(artifactId, activeVersionId, "rules/$stem.mdc", rendered.contentHash)
        val ownership = userRuleManifestCodec.encode(
            current.copy(entries = current.entries.filterNot { it.artifactId == artifactId } + desiredEntry),
        )
        return UserRulePayload(
            primaryPath = rulePath,
            files = listOf(
                UserRulePayloadFile(ReferencedRuleBundleFileRole.CURSOR_PLUGIN_MANIFEST, pluginPath, plugin.bytes, plugin.contentHash),
                UserRulePayloadFile(ReferencedRuleBundleFileRole.CURSOR_RULE, rulePath, rendered.bytes, rendered.contentHash),
                UserRulePayloadFile(ReferencedRuleBundleFileRole.USER_MANIFEST, ownershipPath, ownership.bytes, ownership.contentHash),
            ),
        )
    }

    /** Codex Guidance、当前生效 AGENTS 入口与用户清单作为同一个补偿事务生成。 */
    private fun buildCodexUserRulePayload(
        stem: String,
        artifactName: String,
        artifactId: String,
        activeVersionId: String,
        content: com.ttxp.aisync.domain.ManagedRuleContent,
    ): UserRulePayload {
        val codexRoot = normalizedUserHome.resolve(".codex").toAbsolutePath().normalize()
        val guidancePath = codexRoot.resolve("guidance/$stem.md")
        val overridePath = codexRoot.resolve("AGENTS.override.md")
        val agentsPath = if (Files.isRegularFile(overridePath, LinkOption.NOFOLLOW_LINKS)) overridePath else codexRoot.resolve("AGENTS.md")
        val manifestPath = userRuleStateRoot.resolve("codex/manifest.json")
        val rendered = ruleRenderer.renderManagedBlock(content.document, ToolType.CODEX)
        val entry = ruleAgentsEntryCodec.encode(
            title = content.routingTitle?.takeIf(String::isNotBlank) ?: artifactName,
            summary = content.routingSummary.orEmpty(),
            referencePath = "guidance/$stem.md",
            applicationScope = content.applicationScope,
            headingLevel = content.routingHeadingLevel,
        )
        val currentManifest = userRuleManifestCodec.read(manifestPath, UserRuleProtocol.CODEX_USER_REFERENCED_GUIDANCE)
        require(currentManifest.entries.none { existing ->
            existing.artifactId != artifactId &&
                existing.targetRelativePath.equals(".codex/guidance/$stem.md", ignoreCase = true)
        }) { "Codex 用户 Guidance 已有其它中央 Rule 占用目标文件名：$stem.md" }
        val prior = currentManifest.entries.firstOrNull { it.artifactId == artifactId }
        val agentsText = if (Files.exists(agentsPath, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(agentsPath)) {
                "Codex 用户级 AGENTS 入口不是普通文件：$agentsPath"
            }
            Files.readString(agentsPath, StandardCharsets.UTF_8)
        } else ""
        // 只有 manifest 能证明当前逻辑入口仍是同一版本时，才允许编解码器自动补回被删除的引用；
        // 路由字段已经变化但旧文本无法从历史 Revision 证明时，保留人工现场并避免猜测替换。
        val previousEntry = entry.takeIf { prior?.auxiliaryEntryHash == entry.contentHash }
        val mutation = ruleAgentsEntryCodec.planMutation(agentsText, previousEntry, entry)
        val agentsBytes = mutation.desiredText.toByteArray(StandardCharsets.UTF_8)
        val agentsHash = sha256(agentsBytes)
        val desiredManifestEntry = UserRuleManifestEntry(
            artifactId,
            activeVersionId,
            ".codex/guidance/$stem.md",
            rendered.contentHash,
            entry.contentHash,
        )
        val manifest = userRuleManifestCodec.encode(
            currentManifest.copy(entries = currentManifest.entries.filterNot { it.artifactId == artifactId } + desiredManifestEntry),
        )
        return UserRulePayload(
            primaryPath = guidancePath,
            files = listOf(
                UserRulePayloadFile(ReferencedRuleBundleFileRole.GUIDANCE, guidancePath, rendered.bytes, rendered.contentHash),
                UserRulePayloadFile(ReferencedRuleBundleFileRole.AGENTS, agentsPath, agentsBytes, agentsHash),
                UserRulePayloadFile(ReferencedRuleBundleFileRole.USER_MANIFEST, manifestPath, manifest.bytes, manifest.contentHash),
            ),
        )
    }

    /** 读取普通非链接文件 Hash；缺失返回 null，目录、链接和特殊文件必须阻断规划。 */
    private fun currentRegularFileHash(path: Path): String? {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) {
            "用户级 Rule 目标不是普通文件：$path"
        }
        return fileHasher.hashFile(path)
    }

    /**
     * 返回用户级 Rule 文件所属的最具体受控根。
     *
     * 应用数据根可能位于用户主目录内，也可能由设置切换到其它磁盘；优先识别应用数据根，避免失败
     * 补偿清理空父目录时使用过宽的用户目录边界。其它目标必须严格位于当前用户目录。
     */
    private fun userRuleBoundaryRoot(path: Path): Path {
        val normalized = path.toAbsolutePath().normalize()
        return when {
            normalized.startsWith(normalizedApplicationDataRoot) && normalized != normalizedApplicationDataRoot ->
                normalizedApplicationDataRoot
            normalized.startsWith(normalizedUserHome) && normalized != normalizedUserHome -> normalizedUserHome
            else -> throw IllegalArgumentException("用户级 Rule 目标越过受控目录：$normalized")
        }
    }

    /** 三种工具到显式用户级 Rule 协议的一对一映射。 */
    private fun userRuleProtocol(tool: ToolType): UserRuleProtocol = when (tool) {
        ToolType.CODEX -> UserRuleProtocol.CODEX_USER_REFERENCED_GUIDANCE
        ToolType.CURSOR -> UserRuleProtocol.CURSOR_LOCAL_PLUGIN_MDC
        ToolType.CLAUDE -> UserRuleProtocol.CLAUDE_USER_RULE_FILE
    }

    /** 对已确定字节计算小写 SHA-256；不执行换行或编码规范化。 */
    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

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
                userRuleSyncAuditRepository = SqliteUserRuleSyncAuditRepository(database),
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

/**
 * 中央 Rule 相对某个用户级工具协议目标的只读状态。
 *
 * 内容状态与激活状态保持分离：正文一致但 AGENTS、manifest 或 ownership 需要补齐时显示“待更新”，
 * 只有正文或当前设置插件的所有权冲突才显示“内容不同”。该状态不表示宿主进程已经重新加载 Rule，也不
 * 授予接管权限。
 */
enum class CentralUserRuleSyncState(val displayName: String) {
    /** 正文和全部协议辅助文件均与中央 ACTIVE Revision 一致。 */
    SYNCED("已同步"),

    /** 目标正文不存在，执行安全计划时将创建目标及必要的协议入口。 */
    PENDING_CREATE("待创建"),

    /** 正文一致，但加载入口、清单或所有权证据需要安全补齐。 */
    PENDING_UPDATE("待更新"),

    /** 目标正文或当前设置插件所有权与中央内容不同，需要显式接管确认。 */
    DIFFERENT("内容不同"),

    /** 中央 Revision 未启用该目标工具，不能生成用户级投影。 */
    UNSUPPORTED("不支持"),

    /** 目标或中央快照无法安全读取、解析、编码或验证。 */
    UNAVAILABLE("无法判断"),

    /** 中央制品没有 ACTIVE Revision，不能与用户级内容比较。 */
    INACTIVE("已停用"),
}

/**
 * 把生产用户级 Rule 计划压缩为制品库主列表状态。
 *
 * @param plan 已完成全部协议文件 Hash 检查的只读计划。
 * @return 不携带路径、正文或 Hash 的稳定展示状态。
 */
private fun centralUserRuleSyncState(plan: CentralUserSyncPlan): CentralUserRuleSyncState = when {
    !plan.executionSupported -> CentralUserRuleSyncState.UNSUPPORTED
    plan.state == SyncState.IN_SYNC -> CentralUserRuleSyncState.SYNCED
    plan.state == SyncState.MISSING -> CentralUserRuleSyncState.PENDING_CREATE
    plan.state == SyncState.OUTDATED -> CentralUserRuleSyncState.PENDING_UPDATE
    plan.state == SyncState.UNMANAGED -> CentralUserRuleSyncState.DIFFERENT
    else -> CentralUserRuleSyncState.UNAVAILABLE
}

/**
 * 一次用户级 Rule 批量检查结果。
 *
 * @property statesByArtifact 第一层键为中央 Rule ID，第二层固定包含 Codex、Cursor、Claude 三端。
 * @property targetsByArtifact 同一状态对应的精确物理目标；用于来源级按钮，不能按同名替代路径校验。
 * @property warnings 单条目标无法安全检查时的摘要；不包含用户正文、绝对路径或 Hash。
 */
data class CentralUserRuleSyncSnapshot(
    val statesByArtifact: Map<String, Map<ToolType, CentralUserRuleSyncState>>,
    /** 精确目标路径与状态；用户级发现只能用路径相同的物理来源消费该结论。 */
    val targetsByArtifact: Map<String, Map<ToolType, CentralUserRuleSyncTarget>>,
    val warnings: List<String>,
)

/** Rule 用户级协议的只读目标身份；路径为空表示中央未生效、协议不支持或状态无法安全取得。 */
data class CentralUserRuleSyncTarget(
    val state: CentralUserRuleSyncState,
    val targetPath: Path?,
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
    /** Rule 多文件协议的逐文件旧/新 Hash；正文不进入计划，执行时从 ACTIVE Revision 确定性重建。 */
    val ruleFiles: List<UserRulePlannedFile> = emptyList(),
    /** 仅 Rule 使用的宿主协议；Skill/MCP 保持为空，避免按路径猜测协议。 */
    val ruleProtocol: UserRuleProtocol? = null,
    /** Rule 宿主加载状态独立于内容 Hash；Cursor 本地插件可能需要重启/重载后才生效。 */
    val ruleActivationState: UserRuleActivationState? = null,
)

/** 用户级 Rule 计划中的一个物理文件身份；[role] 只用于预览和执行重建时交叉校验。 */
data class UserRulePlannedFile(
    val role: String,
    val path: Path,
    val previousHash: String?,
    val desiredHash: String,
)

/**
 * 用户级 Rule 二级窗口中的一个协议文件 Diff。
 *
 * [role] 使用 [ReferencedRuleBundleFileRole] 的稳定名称，UI 只据此生成友好页签；[path] 和 [diff]
 * 仅存在于当前预览内存，不进入用户级审计或中央 Revision。
 */
data class UserRuleFileDiffPreview(
    val role: String,
    val path: Path,
    val diff: RuleContentDiff,
)

/** 用户级单目标执行结果；不包含配置正文、密钥或用户文件内容。 */
data class CentralUserSyncResult(
    val plan: CentralUserSyncPlan,
    val changed: Boolean,
    val backupPath: Path?,
)

/** 执行期重建的用户级 Rule 协议文件；字节只在调用栈内存活，不进入审计或 UI 模型。 */
private data class UserRulePayloadFile(
    val role: ReferencedRuleBundleFileRole,
    val path: Path,
    val bytes: ByteArray,
    val hash: String,
)

/** 一次宿主协议的完整文件集合；[primaryPath] 是用于用户卡片和内容状态的 Rule 正文。 */
private data class UserRulePayload(
    val primaryPath: Path,
    val files: List<UserRulePayloadFile>,
)
