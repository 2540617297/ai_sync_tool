package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpServerOccurrence
import com.ttxp.aisync.domain.McpRemovalAuditRecord
import com.ttxp.aisync.domain.McpRemovalAuditStatus
import com.ttxp.aisync.domain.McpRemovalScope
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpConfigurationRemovalRequest
import com.ttxp.aisync.infrastructure.McpConfigurationRemovalFailedException
import com.ttxp.aisync.infrastructure.McpConfigurationRemovalResult
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.McpRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteMcpRemovalAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.absolute

/**
 * 一次待确认的 MCP 单 Server 移除计划。
 *
 * 计划只包含路径、名称和 Hash 证据，不包含配置正文或环境变量值。执行阶段仍由安全 writer 复核
 * 双 Hash，不能把确认窗口快照当作覆盖现场的授权。
 */
data class McpScopedRemovalPlan(
    val scope: McpRemovalScope,
    val tool: ToolType,
    val serverName: String,
    val targetPath: Path,
    val rootPath: Path,
    val expectedFileHash: String,
    val expectedServerHash: String,
    /** 确认框 Diff 左侧的当前完整目标文件；只存在于内存，不进入审计、日志或数据库。 */
    val targetFileBeforeText: String,
    /** 使用真实删除渲染器生成的完整目标文件结果；只用于 Diff，真实执行不得直接写入该字符串。 */
    val targetFileAfterText: String,
    /** 删除后仍保留在同一共享配置中的其它 Server 名称，按源文件顺序保存。 */
    val preservedServerNames: List<String>,
    /** 项目级删除对应的登记项目；用户级删除为空。 */
    val projectId: String? = null,
    /** 从中央制品库发起项目级删除时绑定的制品 ID，用于同步清理订阅；用户级删除为空。 */
    val centralArtifactId: String? = null,
    /** 只用于确认窗口展示，不参与路径解析。 */
    val projectName: String? = null,
)

/**
 * 在项目级或用户级标准 MCP 共享配置中安全移除一个 Server。
 *
 * 本服务负责重新建立受信路径身份和双 Hash 计划；实际文件变更委托 [McpSafeConfigurationWriter]
 * 完成备份、staging、严格原子替换、读回验证和失败回滚。文件写入前后通过独立审计仓储记录作用域、
 * 工具、Server、Hash、备份和安全终态，不记录配置正文或密钥。它不删除共享配置文件、不修改中央
 * 制品、不移除其它 Server，也不直接更新项目扫描缓存；项目级成功后由调用方触发指定项目重新扫描。
 */
class McpScopedRemovalService(
    private val projectRepository: ProjectRepository,
    userHome: Path = Path.of(requireNotNull(System.getProperty("user.home")) { "无法确定当前用户主目录。" }),
    private val parser: McpConfigurationParser = McpConfigurationParser(),
    private val codec: McpCanonicalCodec = McpCanonicalCodec(),
    private val fileHasher: FileHasher = FileHasher(),
    private val writer: McpSafeConfigurationWriter = McpSafeConfigurationWriter(),
    private val auditRepository: McpRemovalAuditRepository = McpRemovalAuditRepository.NONE,
    private val now: () -> Instant = Instant::now,
) {
    /** 构造时固定用户根，防止系统属性在确认和执行之间变化。 */
    private val normalizedUserHome = userHome.absolute().normalize()

    /**
     * 为项目扫描缓存中的具体物理来源生成删除计划。
     *
     * @param occurrence 项目页签当前物理来源，必须仍与登记项目、标准目标路径和扫描 Hash 一致。
     * @return 可用于确认和执行的不可变双 Hash 计划。
     * @throws IllegalStateException 项目、缓存文件或同名 Server 已变化时抛出。
     */
    fun planProjectRemoval(occurrence: McpServerOccurrence): McpScopedRemovalPlan {
        val project = projectRepository.findProject(occurrence.projectId)
            ?: error("项目已不在登记列表中，请刷新后重试。")
        val root = project.rootPath.absolute().normalize()
        val expectedTarget = McpTargetPathPolicy.resolveInsideProject(
            root,
            McpTargetPathPolicy.relativePath(occurrence.tool),
        )
        val target = occurrence.sourcePath.absolute().normalize()
        check(target == expectedTarget) { "项目 MCP 来源已变化，请刷新项目后重试。" }
        val current = readCurrentServer(occurrence.tool, target, occurrence.server.name)
        check(current.fileHash == occurrence.sourceChecksum) { "项目 MCP 配置已变化，请刷新项目后重试。" }
        check(current.serverHash == codec.encode(occurrence.server).contentHash) {
            "项目 MCP Server 已变化，请刷新项目后重试。"
        }
        val preview = writer.previewRemoval(current.toRemovalRequest(root, occurrence.tool, target, occurrence.server.name))
        return McpScopedRemovalPlan(
            scope = McpRemovalScope.PROJECT,
            tool = occurrence.tool,
            serverName = occurrence.server.name,
            targetPath = target,
            rootPath = root,
            expectedFileHash = current.fileHash,
            expectedServerHash = current.serverHash,
            targetFileBeforeText = preview.beforeContent,
            targetFileAfterText = preview.afterContent,
            preservedServerNames = current.preservedServerNames,
            projectId = project.id,
            projectName = project.name,
        )
    }

    /**
     * 为当前用户标准工具配置中的同名 Server 生成删除计划。
     *
     * @param tool 目标 Codex、Cursor 或 Claude。
     * @param serverName 要删除的精确 Server 名称，不做忽略大小写猜测。
     */
    fun planUserRemoval(tool: ToolType, serverName: String): McpScopedRemovalPlan {
        val target = userTarget(tool)
        val current = readCurrentServer(tool, target, serverName)
        val preview = writer.previewRemoval(current.toRemovalRequest(normalizedUserHome, tool, target, serverName))
        return McpScopedRemovalPlan(
            scope = McpRemovalScope.USER,
            tool = tool,
            serverName = serverName,
            targetPath = target,
            rootPath = normalizedUserHome,
            expectedFileHash = current.fileHash,
            expectedServerHash = current.serverHash,
            targetFileBeforeText = preview.beforeContent,
            targetFileAfterText = preview.afterContent,
            preservedServerNames = current.preservedServerNames,
        )
    }

    /**
     * 执行确认后的删除计划。
     *
     * 项目级执行前重新确认登记项目根和标准目标路径仍与计划一致；用户级目标重新按固定用户根计算。
     * writer 随后再次复核文件与 Server Hash，确认后的外部修改会安全失败。
     */
    fun execute(plan: McpScopedRemovalPlan): McpConfigurationRemovalResult {
        val auditId = UUID.randomUUID().toString()
        auditRepository.create(
            McpRemovalAuditRecord(
                id = auditId,
                scope = plan.scope,
                tool = plan.tool,
                serverName = plan.serverName,
                targetPath = plan.targetPath,
                projectId = plan.projectId,
                projectName = plan.projectName,
                expectedFileHash = plan.expectedFileHash,
                expectedServerHash = plan.expectedServerHash,
                status = McpRemovalAuditStatus.STARTED,
                createdAt = now(),
                completedAt = null,
                installedFileHash = null,
                backupPath = null,
                errorMessage = null,
            ),
        )

        val result = try {
            when (plan.scope) {
                McpRemovalScope.PROJECT -> {
                    val project = projectRepository.findProject(requireNotNull(plan.projectId))
                        ?: error("项目已不在登记列表中，请刷新后重试。")
                    val root = project.rootPath.absolute().normalize()
                    val target = McpTargetPathPolicy.resolveInsideProject(root, McpTargetPathPolicy.relativePath(plan.tool))
                    check(root == plan.rootPath && target == plan.targetPath) { "项目 MCP 目标在确认后已变化。" }
                }
                McpRemovalScope.USER -> check(userTarget(plan.tool) == plan.targetPath) {
                    "用户级 MCP 目标在确认后已变化。"
                }
            }
            writer.remove(
                McpConfigurationRemovalRequest(
                    rootPath = plan.rootPath,
                    tool = plan.tool,
                    targetPath = plan.targetPath,
                    serverName = plan.serverName,
                    expectedFileHash = plan.expectedFileHash,
                    expectedServerHash = plan.expectedServerHash,
                    // 独立移除以审计 ID 作为单操作批次身份，沿用同步统一备份布局并生成 before.json/toml。
                    backupBatchId = auditId,
                    backupJobId = auditId,
                    backupOperationId = auditId,
                    backupProjectName = plan.projectName ?: USER_ENVIRONMENT_BACKUP_SEGMENT,
                ),
            )
        } catch (error: Exception) {
            // 删除失败时 writer 已负责尝试恢复文件；审计失败不能覆盖原始异常，只作为 suppressed 证据。
            val backupPath = (error as? McpConfigurationRemovalFailedException)?.backupPath
            runCatching { auditRepository.markFailed(auditId, safeAuditError(error), now(), backupPath) }
                .exceptionOrNull()
                ?.let(error::addSuppressed)
            throw error
        }

        try {
            auditRepository.markSucceeded(auditId, result.installedFileHash, result.backupPath, now())
        } catch (auditError: Exception) {
            // 文件已经完成严格原子替换并读回验证，此时不能把结果误报成“删除失败”或尝试二次写盘。
            // STARTED 记录会在操作日志中显示为需要核对，备份仍由 writer 持久保留。
            throw IllegalStateException("MCP 已移除，但操作日志未能完成：${safeAuditError(auditError)}", auditError)
        }
        return result
    }

    /**
     * 生成不含换行且有长度上限的普通日志错误摘要。
     *
     * MCP parser/writer 的异常契约不包含配置正文或密钥；这里仍只取 message 并压平控制字符，避免异常
     * 链或多行第三方诊断被无界写入 SQLite。空消息回退到异常类型，不序列化对象内容。
     */
    private fun safeAuditError(error: Exception): String = (error.message ?: error::class.simpleName ?: "未知错误")
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .take(MAX_AUDIT_ERROR_LENGTH)

    /** 读取并编码精确同名 Server；共享文件或 Server 缺失时拒绝生成删除计划。 */
    private fun readCurrentServer(tool: ToolType, target: Path, serverName: String): CurrentServerSnapshot {
        require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) { "MCP 配置文件不存在：$target" }
        val fileHash = fileHasher.hash(target)
        val document = parser.parse(tool, target).document
        val server = document.servers.firstOrNull { it.name == serverName }
            ?: error("MCP Server $serverName 已不存在，请刷新后重试。")
        val canonical = codec.encode(server)
        return CurrentServerSnapshot(
            fileHash = fileHash,
            serverHash = canonical.contentHash,
            preservedServerNames = document.servers.filterNot { it.name == serverName }.map { it.name },
        )
    }

    /** 三工具用户级标准 MCP 配置入口；所有结果都严格位于固定用户根内。 */
    private fun userTarget(tool: ToolType): Path = when (tool) {
        ToolType.CODEX -> normalizedUserHome.resolve(".codex/config.toml")
        ToolType.CURSOR -> normalizedUserHome.resolve(".cursor/mcp.json")
        ToolType.CLAUDE -> normalizedUserHome.resolve(".claude.json")
    }.absolute().normalize().also { target ->
        require(target.startsWith(normalizedUserHome) && target != normalizedUserHome) { "用户级 MCP 目标越界：$target" }
    }

    /** 文件和单 Server 双 Hash 的短生命周期读取结果。 */
    private data class CurrentServerSnapshot(
        val fileHash: String,
        val serverHash: String,
        val preservedServerNames: List<String>,
    ) {
        /** 把已读取的双 Hash 证据转换为 writer 预览/执行共用请求，不携带配置正文。 */
        fun toRemovalRequest(root: Path, tool: ToolType, target: Path, serverName: String) =
            McpConfigurationRemovalRequest(
                rootPath = root,
                tool = tool,
                targetPath = target,
                serverName = serverName,
                expectedFileHash = fileHash,
                expectedServerHash = serverHash,
            )
    }

    companion object {
        /** 桌面应用默认实例复用同一 SQLite 数据根读取项目登记，不持有 UI 状态。 */
        fun createDefault(): McpScopedRemovalService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return McpScopedRemovalService(
                projectRepository = SqliteProjectRepository(database),
                auditRepository = SqliteMcpRemovalAuditRepository(database),
            )
        }

        /** 普通日志错误摘要上限；与现有操作日志安全摘要规模保持一致。 */
        private const val MAX_AUDIT_ERROR_LENGTH = 500
        /** 用户级移除统一备份使用的 ASCII 稳定目录片段，不对应项目记录或 UI 展示名。 */
        private const val USER_ENVIRONMENT_BACKUP_SEGMENT = "current-user-environment"
    }
}
