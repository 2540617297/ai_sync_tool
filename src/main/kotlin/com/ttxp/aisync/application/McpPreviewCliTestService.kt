package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.McpConfigurationWriteRequest
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.McpTargetCompatibilityPolicy
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Comparator

/**
 * 在保存前使用三方 CLI 验证 MCP 草稿的应用服务。
 *
 * 每个工具使用独立的一次性工作目录，先通过正式 [McpSafeConfigurationWriter] 生成与同步阶段一致的
 * 配置，再分别调用工具 CLI 检查配置可见性、通过 [McpPreviewServerProbe] 执行协议连通性探测。
 * 两项检查互相独立：CLI 缺失、超时或版本不兼容时仍必须执行 initialize/tools/list，避免把厂商
 * CLI 故障误报成 MCP Server 不可用。服务不触碰真实项目、用户 MCP 配置、SQLite 或中央 Revision；
 * 临时配置和 writer 操作目录在测试返回后立即删除。
 *
 * 环境变量引用的实际值只从当前应用进程环境读取，不由编辑器或调用参数传入，也不进入返回结果、
 * Hash、普通日志或临时配置正文。
 */
class McpPreviewCliTestService(
    private val validator: McpPreviewCliValidator = McpToolValidationService(),
    private val serverProbe: McpPreviewServerProbe = McpInitializeProbe(),
    private val writerFactory: (Path) -> McpSafeConfigurationWriter = { backupRoot ->
        McpSafeConfigurationWriter(backupRoot = backupRoot)
    },
    private val previewWorkspaceDirectory: Path = AppPaths.mcpPreviewWorkspaceDirectory(),
    private val tempDirectoryFactory: (Path) -> Path = ::createPreviewDirectory,
    private val tempDirectoryCleaner: (Path, Path) -> Unit = ::deletePreviewDirectory,
) {
    /**
     * 测试当前草稿在单个目标工具中的真实 CLI 可见性。
     *
     * 不兼容配置在创建临时目录前直接返回，避免启动必然失败的 CLI。其它异常只归类为稳定摘要；
     * CLI 失败诊断可包含路径和有界原始输出，但认证值仍必须在验证器内遮盖。
     *
     * @param tool 当前目标工具；调用方可并行测试三个不同工具。
     * @param server 已通过编辑器基础校验的统一 MCP Server。
     * @return 单工具测试结果。CLI 与协议都成功时返回 [McpPreviewCliTestStatus.PASSED]；协议成功但
     * CLI 检查失败时返回 [McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING] 并保留工具列表。
     */
    fun test(
        tool: ToolType,
        server: McpServerDefinition,
    ): McpPreviewCliTestResult {
        val compatibilityIssues = McpTargetCompatibilityPolicy.issues(tool, server)
        if (compatibilityIssues.isNotEmpty()) {
            return McpPreviewCliTestResult(
                tool = tool,
                status = McpPreviewCliTestStatus.INCOMPATIBLE,
                message = compatibilityIssues.joinToString("；"),
            )
        }

        var previewRoot: Path? = null
        return try {
            previewRoot = tempDirectoryFactory(previewWorkspaceDirectory).toAbsolutePath().normalize()
            require(Files.isDirectory(previewRoot, LinkOption.NOFOLLOW_LINKS)) {
                "CLI 预览临时目录不可用"
            }
            val target = McpTargetPathPolicy.resolveInsideProject(
                previewRoot,
                McpTargetPathPolicy.relativePath(tool),
            )
            writerFactory(previewRoot.resolve(".ai-sync-preview-backups")).update(
                McpConfigurationWriteRequest(
                    projectRoot = previewRoot,
                    tool = tool,
                    targetPath = target,
                    server = server,
                    expectedFileHash = null,
                    expectedServerHash = null,
                ),
            )
            val validation = validator.validatePreview(tool, previewRoot, server.name)
            if (server.enabled == false) {
                McpPreviewCliTestResult(
                    tool = tool,
                    status = McpPreviewCliTestStatus.SERVER_DISABLED,
                    message = if (validation.status == McpToolValidationStatus.VALID) {
                        "${tool.displayName} CLI 已加载配置，但当前 Server 已停用，未执行协议探测。"
                    } else {
                        "当前 Server 已停用，未执行协议探测；CLI 配置检查同时需要处理。"
                    },
                    diagnosticLog = validation.diagnosticLog,
                    cliValidationStatus = validation.status,
                    cliValidationMessage = validation.message,
                )
            } else {
                val probe = serverProbe.probe(server, previewRoot)
                combinePreviewResults(tool, validation, probe)
            }
        } catch (_: Exception) {
            McpPreviewCliTestResult(
                tool = tool,
                status = McpPreviewCliTestStatus.PREPARATION_FAILED,
                message = "临时配置生成或 CLI 测试准备失败；真实项目未被修改。",
            )
        } finally {
            previewRoot?.let { root ->
                runCatching { tempDirectoryCleaner(previewWorkspaceDirectory, root) }
                    // 进程退出时再尝试清理被 Windows 短暂占用的文件；不记录可能含用户名的临时路径。
                    .onFailure { root.toFile().deleteOnExit() }
            }
        }
    }

    companion object {
        /** 固定前缀既方便诊断，也作为默认清理器拒绝越界删除的身份标记。 */
        internal const val TEMP_DIRECTORY_PREFIX = "ai-sync-mcp-cli-preview-"
    }
}

/**
 * CLI 预览测试状态。
 *
 * 状态刻意区分“配置不兼容”“CLI 不可用”和“CLI 未加载 Server”，避免把所有失败压缩成一个红色
 * 结论。PASSED 表示 CLI 已加载隔离配置，并且协议级连通性探测已完成；它仍不代表每个业务 MCP
 * tool 的调用语义都已验收。
 */
enum class McpPreviewCliTestStatus {
    PASSED,
    /** MCP 协议真实连接成功，但所选厂商 CLI 的配置可见性检查失败或不可用。 */
    CONNECTED_WITH_CLI_WARNING,
    INCOMPATIBLE,
    SECRET_UNAVAILABLE,
    CLI_UNAVAILABLE,
    CLI_FAILED,
    SERVER_NOT_VISIBLE,
    SERVER_DISABLED,
    CONNECTION_FAILED,
    PROBE_UNSUPPORTED,
    PREPARATION_FAILED,
}

/**
 * 单工具 CLI 预览测试结果。
 *
 * @property tool 被测试的目标工具。
 * @property status 稳定、可展示的测试状态。
 * @property message 不包含原始 CLI 输出、配置正文或认证明文的稳定说明；路径只存在于诊断字段。
 */
data class McpPreviewCliTestResult(
    val tool: ToolType,
    val status: McpPreviewCliTestStatus,
    val message: String,
    /** CLI 配置检查失败时可由用户主动展开的脱敏诊断日志；协议探测失败通常为空。 */
    val diagnosticLog: String? = null,
    /** 所选厂商 CLI 对生成配置的检查状态；准备失败或尚未执行时为 null。 */
    val cliValidationStatus: McpToolValidationStatus? = null,
    /** CLI 配置检查的稳定说明，不包含认证值。 */
    val cliValidationMessage: String? = null,
    /** 真实 initialize/tools/list 探测状态；Server 停用或准备失败时为 null。 */
    val protocolProbeStatus: McpPreviewServerProbeStatus? = null,
    /** 协议探测的稳定说明，不包含响应正文和认证值。 */
    val protocolProbeMessage: String? = null,
    /** 协议探测通过后由 tools/list 返回的工具名；不会来自 CLI 文本匹配。 */
    val toolNames: List<String> = emptyList(),
    /** false 表示 Server 未声明 tools；true 表示已执行 tools/list；未探测时为 null。 */
    val toolsCapabilityDeclared: Boolean? = null,
    /** 工具列表只展示首批或因安全上限被截断时为 true。 */
    val toolListTruncated: Boolean = false,
) {
    /** 只有 CLI 配置检查与协议连通性探测都成功时为 true。 */
    val passed: Boolean get() = status == McpPreviewCliTestStatus.PASSED

    /** 协议握手成功即为 true，不受本机是否安装或能否正常启动目标 CLI 影响。 */
    val protocolConnected: Boolean get() = protocolProbeStatus == McpPreviewServerProbeStatus.CONNECTED
}

/**
 * 合并互相独立的 CLI 配置检查与协议探测。
 *
 * 协议结果决定 Server 是否真实可连接；CLI 结果只决定生成配置在目标工具中的兼容性。协议成功但
 * CLI 失败时保留 tools/list 证据并返回警告状态，不能再把协议结果丢弃。
 */
private fun combinePreviewResults(
    tool: ToolType,
    validation: McpToolValidationResult,
    probe: McpPreviewServerProbeResult,
): McpPreviewCliTestResult {
    val cliPassed = validation.status == McpToolValidationStatus.VALID
    val protocolConnected = probe.status == McpPreviewServerProbeStatus.CONNECTED
    val status = when {
        protocolConnected && cliPassed -> McpPreviewCliTestStatus.PASSED
        protocolConnected -> McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING
        probe.status == McpPreviewServerProbeStatus.SECRET_UNAVAILABLE -> McpPreviewCliTestStatus.SECRET_UNAVAILABLE
        probe.status == McpPreviewServerProbeStatus.UNSUPPORTED -> McpPreviewCliTestStatus.PROBE_UNSUPPORTED
        else -> McpPreviewCliTestStatus.CONNECTION_FAILED
    }
    val message = when {
        protocolConnected && cliPassed -> "${validation.message} ${probe.message}"
        protocolConnected -> "${probe.message}；但 ${validation.message}"
        cliPassed -> probe.message
        else -> "CLI 配置检查：${validation.message} 协议检查：${probe.message}"
    }
    return McpPreviewCliTestResult(
        tool = tool,
        status = status,
        message = message,
        diagnosticLog = validation.diagnosticLog,
        cliValidationStatus = validation.status,
        cliValidationMessage = validation.message,
        protocolProbeStatus = probe.status,
        protocolProbeMessage = probe.message,
        toolNames = probe.toolNames,
        toolsCapabilityDeclared = probe.toolsCapabilityDeclared,
        toolListTruncated = probe.toolListTruncated,
    )
}

/**
 * 在应用私有父目录下创建单次预览工作区。
 *
 * @param rawWorkspaceDirectory 应用数据根下的运行时目录；不得传入真实项目或用户工具配置目录。
 * @return 名称带固定所有权前缀的新建空目录。
 *
 * 父目录由本方法按需创建。使用应用数据目录而非系统临时目录，是为了允许 Codex 在隔离
 * `CODEX_HOME` 内创建其运行所需的 PATH 辅助程序，同时继续与用户真实配置完全隔离。
 */
private fun createPreviewDirectory(rawWorkspaceDirectory: Path): Path {
    val workspaceDirectory = rawWorkspaceDirectory.toAbsolutePath().normalize()
    Files.createDirectories(workspaceDirectory)
    require(Files.isDirectory(workspaceDirectory, LinkOption.NOFOLLOW_LINKS)) {
        "MCP CLI 预览工作区父目录不可用"
    }
    return Files.createTempDirectory(workspaceDirectory, McpPreviewCliTestService.TEMP_DIRECTORY_PREFIX)
}

/**
 * 删除服务自身创建的一次性预览目录。
 *
 * @param rawWorkspaceDirectory 应用私有的预览父目录；允许生产使用数据根，也允许测试注入隔离目录。
 * @param rawRoot 本轮创建的随机子目录。
 *
 * 仅当子目录的直属父级与预览父目录一致且名称带固定前缀时才递归删除；目录树中的符号链接按链接
 * 本身处理，不跟随到工作区之外。任何边界不明或删除失败都会抛出，由调用方安排 JVM 退出时重试。
 */
private fun deletePreviewDirectory(rawWorkspaceDirectory: Path, rawRoot: Path) {
    val root = rawRoot.toAbsolutePath().normalize()
    val workspaceDirectory = rawWorkspaceDirectory.toAbsolutePath().normalize()
    require(
        root.parent == workspaceDirectory &&
            root.fileName.toString().startsWith(McpPreviewCliTestService.TEMP_DIRECTORY_PREFIX),
    ) {
        "拒绝清理不属于 MCP CLI 预览的目录"
    }
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
    Files.walk(root).use { paths ->
        paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
    }
}
