package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserMcpSyncAuditRecord
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpConfigurationWriteRequest
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.McpSemanticFingerprint
import com.ttxp.aisync.infrastructure.McpTargetCompatibilityPolicy
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteUserMcpSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.UserMcpSyncAuditRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.io.path.absolute

/**
 * 把一个已发现的用户级 Skill 或 MCP Server 安全补齐到另一个用户级工具。
 *
 * 该服务是用户作用域的独立执行边界，不创建虚拟项目，也不复用项目订阅。当前只处理“目标工具
 * 尚未出现同名逻辑配置”的单目标补齐：
 *
 * - Skill 只允许从目录型 Skill 创建缺失目标，使用同父 staging、双 Hash 和严格原子移动；
 * - MCP 在执行时重新解析来源，只局部新增一个 Server；目标共享配置的其它 Server、未知字段和
 *   Claude 用户状态由 [McpSafeConfigurationWriter] 保留；
 * - 目标已经存在相同内容时幂等返回，存在不同内容时拒绝覆盖，避免把“补齐”悄悄升级成冲突合并；
 * - MCP 保持来源已选择的 Literal/SecretRef 语义：Literal 原样投影，SecretRef 转为目标工具支持的
 *   环境变量表达；服务不会根据字段名擅自改变模式。
 *
 * 一次调用只接受一个目标工具，使每次确认对应一个可独立验证和恢复的物理目标。调用方若需要补齐
 * 两个工具，应在刷新用户环境后再次执行，不能在 UI 中把多个目标伪装成单个原子事务。
 *
 * @param userHome 当前操作系统用户根；测试可注入临时目录。
 * @param codexSkillDirectory Codex 用户 Skill 使用的根目录选项，与设置页保持一致。
 * @param cursorSkillDirectory Cursor 用户 Skill 使用的根目录选项，与设置页保持一致。
 * @param fileHasher Skill/配置文件 Hash 计算器。
 * @param safeDirectories 不跟随链接的复制、删除和路径边界实现。
 * @param atomicMover 严格 `ATOMIC_MOVE` 实现，不允许降级为非原子替换。
 * @param mcpParser 三种工具 MCP 配置解析器；保留官方字段的 Literal/环境变量引用语义。
 * @param mcpCodec MCP Server canonical Hash 编码器。
 * @param mcpWriter 共享配置局部安全写入器。
 */
class UserConfigurationSyncService(
    userHome: Path = Path.of(requireNotNull(System.getProperty("user.home")) { "无法确定当前用户主目录。" }),
    private val codexSkillDirectory: CodexSkillDirectory = AppPaths.codexSkillDirectory(),
    private val cursorSkillDirectory: CursorSkillDirectory = AppPaths.cursorSkillDirectory(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeDirectories: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val atomicMover: AtomicPathMover = NioAtomicPathMover,
    private val mcpParser: McpConfigurationParser = McpConfigurationParser(),
    private val mcpCodec: McpCanonicalCodec = McpCanonicalCodec(),
    private val mcpSemanticFingerprint: McpSemanticFingerprint = McpSemanticFingerprint(mcpCodec),
    private val mcpWriter: McpSafeConfigurationWriter = McpSafeConfigurationWriter(),
    private val userMcpSyncAuditRepository: UserMcpSyncAuditRepository = UserMcpSyncAuditRepository.NONE,
    private val now: () -> Instant = Instant::now,
) {
    /** 构造时固定规范化用户根，避免执行期间系统属性变化导致路径边界漂移。 */
    private val normalizedUserHome = userHome.absolute().normalize()

    /**
     * 计算补齐到指定工具时将要使用的物理目标。
     *
     * @param source 用户环境扫描快照中的物理来源。
     * @param targetTool 尚未拥有该逻辑配置的目标工具。
     * @return 位于当前用户根内的 Skill 目录或 MCP 配置文件。
     * @throws IllegalArgumentException Rule 不支持跨工具猜测转换，或来源/目标工具关系非法时抛出。
     * 本方法不访问或修改文件系统，可直接用于确认框预览。
     */
    fun previewTargetPath(source: UserConfigurationArtifact, targetTool: ToolType): Path {
        validateSourceAndTarget(source, targetTool, requireSourceOnDisk = false)
        val target = when (source.type) {
            ArtifactType.SKILL -> normalizedUserHome.resolve(
                SkillTargetPathPolicy.relativePath(
                    tool = targetTool,
                    normalizedArtifactName = source.name.trim().lowercase(Locale.ROOT),
                    codexDirectory = codexSkillDirectory,
                    cursorDirectory = cursorSkillDirectory,
                ).replace('/', java.io.File.separatorChar),
            )
            ArtifactType.MCP -> when (targetTool) {
                ToolType.CODEX -> normalizedUserHome.resolve(".codex/config.toml")
                ToolType.CURSOR -> normalizedUserHome.resolve(".cursor/mcp.json")
                ToolType.CLAUDE -> normalizedUserHome.resolve(".claude.json")
            }
            ArtifactType.RULE -> error("Rule 不支持用户级跨工具补齐。")
        }.absolute().normalize()
        require(target.startsWith(normalizedUserHome) && target != normalizedUserHome) {
            "用户级同步目标越过当前用户目录：$target"
        }
        return target
    }

    /**
     * 执行一次单目标用户级补齐。
     *
     * @param source 用户在详情中明确选择的物理来源；执行时会重新读取并校验。
     * @param targetTool 用户明确选择的一个缺失工具。
     * @param batchId 操作日志展示批次；调用方未参与混合编排时由服务生成。
     * @return 安装路径、动作和不会包含密钥值的提示。
     * @throws IllegalArgumentException 来源越界、协议不支持、目标工具已由来源消费或结构不合法时抛出。
     * @throws IllegalStateException 来源已变化、目标存在冲突、原子安装或 MCP 安全写入失败时抛出。
     * 副作用严格限制在 [previewTargetPath] 返回的单个目标和应用备份目录。
     */
    fun synchronize(
        source: UserConfigurationArtifact,
        targetTool: ToolType,
        batchId: String = UUID.randomUUID().toString(),
    ): UserConfigurationSyncResult {
        validateSourceAndTarget(source, targetTool, requireSourceOnDisk = true)
        return when (source.type) {
            ArtifactType.SKILL -> synchronizeSkill(source, targetTool)
            ArtifactType.MCP -> synchronizeMcp(source, targetTool, batchId)
            ArtifactType.RULE -> error("Rule 不支持用户级跨工具补齐。")
        }
    }

    /** 使用目录 staging 创建缺失 Skill；不同内容同名目标必须交给未来冲突流程处理。 */
    private fun synchronizeSkill(
        source: UserConfigurationArtifact,
        targetTool: ToolType,
    ): UserConfigurationSyncResult {
        val sourcePath = source.path.absolute().normalize()
        require(Files.isDirectory(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
            "只有包含 SKILL.md 的目录型 Skill 可以跨工具补齐：$sourcePath"
        }
        require(Files.isRegularFile(sourcePath.resolve(SKILL_DESCRIPTOR), LinkOption.NOFOLLOW_LINKS)) {
            "用户 Skill 缺少 $SKILL_DESCRIPTOR：$sourcePath"
        }
        val snapshotHash = requireNotNull(source.contentFingerprint) { "用户 Skill 快照缺少内容指纹。" }
        val actualSourceHash = fileHasher.hash(sourcePath)
        check(actualSourceHash == snapshotHash) { "来源 Skill 在扫描后发生变化，请刷新用户环境后重试。" }

        val target = previewTargetPath(source, targetTool)
        safeDirectories.validateTarget(normalizedUserHome, target)
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
                "目标路径存在同名文件或链接：$target"
            }
            check(fileHasher.hash(target) == actualSourceHash) {
                "目标工具已经存在内容不同的同名 Skill，拒绝自动覆盖：$target"
            }
            return UserConfigurationSyncResult(
                targetTool = targetTool,
                targetPath = target,
                action = UserConfigurationSyncAction.ALREADY_CURRENT,
                secretReferenceCount = 0,
            )
        }

        Files.createDirectories(target.parent)
        safeDirectories.validateTarget(normalizedUserHome, target)
        val staging = target.resolveSibling(".${target.fileName}.user-sync-staging-${UUID.randomUUID()}")
        try {
            safeDirectories.copyTree(sourcePath, staging)
            check(fileHasher.hash(staging) == actualSourceHash) { "用户 Skill staging Hash 与来源不一致。" }
            check(fileHasher.hash(sourcePath) == actualSourceHash) {
                "来源 Skill 在复制期间发生变化，已取消安装。"
            }
            // 目标不存在是本流程的业务前提；不使用 REPLACE_EXISTING，竞争写入会安全失败。
            atomicMover.move(staging, target)
            check(fileHasher.hash(target) == actualSourceHash) { "用户 Skill 安装后 Hash 校验失败：$target" }
            return UserConfigurationSyncResult(
                targetTool = targetTool,
                targetPath = target,
                action = UserConfigurationSyncAction.CREATED,
                secretReferenceCount = 0,
            )
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                safeDirectories.deleteCreatedPath(staging, normalizedUserHome)
            }
            safeDirectories.deleteEmptyParents(staging.parent, normalizedUserHome)
        }
    }

    /** 重新解析来源 Server，并通过共享配置安全写入器局部新增到目标用户配置。 */
    private fun synchronizeMcp(
        source: UserConfigurationArtifact,
        targetTool: ToolType,
        batchId: String,
    ): UserConfigurationSyncResult {
        require(batchId.isNotBlank()) { "用户级 MCP 补齐批次 ID 不能为空。" }
        val sourceTool = source.tools.singleOrNull()
            ?: throw IllegalArgumentException("MCP 物理来源必须唯一归属一个工具。")
        val sourceParse = mcpParser.parse(sourceTool, source.path)
        val server = sourceParse.document.servers.firstOrNull { candidate ->
            candidate.name.equals(source.name, ignoreCase = true)
        } ?: error("来源 MCP Server 在扫描后已不存在，请刷新用户环境后重试。")
        val compatibilityIssues = McpTargetCompatibilityPolicy.issues(targetTool, server)
        require(compatibilityIssues.isEmpty()) {
            "来源 MCP 无法无损补齐到 ${targetTool.displayName}：${compatibilityIssues.joinToString("；")}"
        }

        val target = previewTargetPath(source, targetTool)
        safeDirectories.validateTarget(normalizedUserHome, target)
        val targetExists = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        val expectedFileHash = if (targetExists) fileHasher.hash(target) else null
        val currentServer = if (targetExists) {
            mcpParser.parse(targetTool, target).document.servers.firstOrNull { candidate ->
                candidate.name.equals(server.name, ignoreCase = true)
            }
        } else {
            null
        }
        val currentServerHash = currentServer?.let { existing -> mcpCodec.encode(existing).contentHash }
        if (currentServerHash != null) {
            // Codex 会把“默认启用”和 SecretRef 投影到自己的官方字段，完整 canonical Hash 因而可能
            // 与 Cursor/Claude 不同。这里只判断是否需要补齐，必须按跨工具语义比较；writer 的精确
            // expectedServerHash 仍用于真正写入时的并发保护，不能替换成语义指纹。
            val equivalent = mcpSemanticFingerprint.equivalent(server, requireNotNull(currentServer))
            val auditId = createMcpAudit(
                source = source,
                sourceTool = sourceTool,
                targetTool = targetTool,
                target = target,
                operationType = if (equivalent) SyncOperationType.NO_CHANGE else SyncOperationType.CONFLICT,
                batchId = batchId,
            )
            if (!equivalent) {
                val error = "目标工具已经存在内容不同的同名 MCP Server，拒绝自动覆盖：${server.name}"
                runCatching { userMcpSyncAuditRepository.markFailed(auditId, error, null, now()) }
                error(error)
            }
            userMcpSyncAuditRepository.markSucceeded(auditId, null, now())
            return UserConfigurationSyncResult(
                targetTool = targetTool,
                targetPath = target,
                action = UserConfigurationSyncAction.ALREADY_CURRENT,
                secretReferenceCount = McpSecretRefInspector().references(server).size,
            )
        }

        val auditId = createMcpAudit(
            source = source,
            sourceTool = sourceTool,
            targetTool = targetTool,
            target = target,
            operationType = SyncOperationType.CREATE,
            batchId = batchId,
        )
        val write = try {
            mcpWriter.update(
                McpConfigurationWriteRequest(
                    // 底层写入器按受控根做路径校验；用户级流程明确使用用户根而不是虚拟项目。
                    projectRoot = normalizedUserHome,
                    tool = targetTool,
                    targetPath = target,
                    server = server,
                    expectedFileHash = expectedFileHash,
                    expectedServerHash = null,
                    backupBatchId = batchId,
                    backupJobId = batchId,
                    backupOperationId = auditId,
                    backupProjectName = "当前用户环境",
                ),
            )
        } catch (error: Exception) {
            runCatching { userMcpSyncAuditRepository.markFailed(auditId, safeAuditError(error), null, now()) }
            throw error
        }
        try {
            userMcpSyncAuditRepository.markSucceeded(auditId, write.backupPath, now())
        } catch (auditError: Exception) {
            throw IllegalStateException(
                "用户级 MCP 已补齐，但操作日志未能完成：${safeAuditError(auditError)}",
                auditError,
            )
        }
        return UserConfigurationSyncResult(
            targetTool = targetTool,
            targetPath = target,
            action = UserConfigurationSyncAction.CREATED,
            secretReferenceCount = McpSecretRefInspector().references(server).size,
        )
    }

    /** 在用户工具间 MCP 补齐发生任何写入前保存不含正文、密钥和 Hash 的 STARTED 审计。 */
    private fun createMcpAudit(
        source: UserConfigurationArtifact,
        sourceTool: ToolType,
        targetTool: ToolType,
        target: Path,
        operationType: SyncOperationType,
        batchId: String,
    ): String {
        val auditId = UUID.randomUUID().toString()
        userMcpSyncAuditRepository.create(
            UserMcpSyncAuditRecord(
                id = auditId,
                batchId = batchId,
                sourceKind = UserMcpSyncSourceKind.USER_TOOL,
                artifactId = null,
                activeVersionId = null,
                serverName = source.name,
                sourceTool = sourceTool,
                targetTool = targetTool,
                targetPath = target,
                operationType = operationType,
                status = UserMcpSyncAuditStatus.STARTED,
                createdAt = now(),
                completedAt = null,
                backupPath = null,
                errorMessage = null,
            ),
        )
        return auditId
    }

    /** 错误审计只保留有界摘要，禁止第三方解析异常或路径内容无限进入 SQLite。 */
    private fun safeAuditError(error: Throwable): String =
        (error.message ?: error::class.simpleName ?: "未知错误").take(MAX_SAFE_AUDIT_ERROR_LENGTH)

    /** 在任何 IO 前检查来源类型、工具关系和用户目录边界。 */
    private fun validateSourceAndTarget(
        source: UserConfigurationArtifact,
        targetTool: ToolType,
        requireSourceOnDisk: Boolean,
    ) {
        require(source.type in setOf(ArtifactType.SKILL, ArtifactType.MCP)) {
            "当前只支持用户级 Skill 和 MCP 跨工具补齐。"
        }
        require(targetTool !in source.tools) { "${targetTool.displayName} 已经可以读取所选物理来源。" }
        val normalizedSource = source.path.absolute().normalize()
        require(normalizedSource.startsWith(normalizedUserHome) && normalizedSource != normalizedUserHome) {
            "用户级同步来源越过当前用户目录：$normalizedSource"
        }
        if (requireSourceOnDisk) {
            require(Files.exists(normalizedSource, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(normalizedSource)) {
                "用户级同步来源已不存在或是符号链接：$normalizedSource"
            }
            safeDirectories.validateTarget(normalizedUserHome, normalizedSource)
        }
    }

    companion object {
        /** 目录型 Agent Skill 的协议入口。 */
        private const val SKILL_DESCRIPTOR = "SKILL.md"

        /** 与其它独立操作审计一致的安全错误摘要长度上限。 */
        private const val MAX_SAFE_AUDIT_ERROR_LENGTH = 500

        /** 使用当前应用数据库构造生产服务；用户级 MCP 操作必须持久化到独立审计表。 */
        fun createDefault(): UserConfigurationSyncService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return UserConfigurationSyncService(
                userMcpSyncAuditRepository = SqliteUserMcpSyncAuditRepository(database),
            )
        }
    }
}

/** 用户级单目标补齐的物理动作。 */
enum class UserConfigurationSyncAction {
    /** 目标此前缺失，本次已安全创建或局部新增。 */
    CREATED,

    /** 执行前重检发现目标已存在相同内容，没有产生写入。 */
    ALREADY_CURRENT,
}

/**
 * 用户级单目标补齐结果。
 *
 * @param targetTool 实际目标工具。
 * @param targetPath 实际创建或验证的用户级路径。
 * @param action 本次是否产生创建。
 * @param secretReferenceCount MCP 中投影为环境变量引用的敏感字段数量；永不包含密钥值。
 */
data class UserConfigurationSyncResult(
    val targetTool: ToolType,
    val targetPath: Path,
    val action: UserConfigurationSyncAction,
    val secretReferenceCount: Int,
)
