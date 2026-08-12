package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpCliCommandResolver
import com.ttxp.aisync.infrastructure.PlatformMcpCliCommandResolver
import com.ttxp.aisync.infrastructure.ProcessBuilderSafeCommandRunner
import com.ttxp.aisync.infrastructure.SafeCommandRunner
import com.ttxp.aisync.infrastructure.SafeCommandExecutionException
import com.ttxp.aisync.infrastructure.SafeCommandFailureReason
import com.ttxp.aisync.domain.McpConfigValue
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * 使用目标工具自身的 MCP 列表命令验证生成配置是否进入工具有效配置层。
 *
 * Codex、Cursor 和 Claude Code 均使用各自固定的 `mcp list` 命令。验证器先使用应用解析器做语法
 * 检查，再为本次子进程解析 SecretRef 并运行列表命令；除确认目标 Server 名可见外，还会在项目配置
 * 期望启用时拒绝 CLI 报告的 disabled 结果，避免“配置已写入但实际未启用”被记录为成功。项目配置
 * 明确声明 `enabled = false` 时，停用属于预期部署结果。验证过程不登录、不自动授权，也不把 CLI
 * 原始输出或临时环境值写入结果和日志。部分 CLI 会在列表期间按自身实现启动 STDIO Server 或连接
 * 远程 MCP；预览入口必须在用户主动触发前说明该行为。
 */
class McpToolValidationService(
    private val parser: McpConfigurationParser = McpConfigurationParser(),
    private val commandRunner: SafeCommandRunner = ProcessBuilderSafeCommandRunner,
    private val commandResolver: McpCliCommandResolver = PlatformMcpCliCommandResolver,
    private val codexExecutable: String = "codex",
    private val cursorExecutable: String = "agent",
    private val claudeExecutable: String = "claude",
    private val secretResolver: McpSecretResolver = McpSecretResolver(),
    private val timeout: Duration = Duration.ofSeconds(10),
    private val previewTimeout: Duration = Duration.ofSeconds(30),
) : McpPostWriteValidator, McpPreviewCliValidator {
    /**
     * 验证项目标准 MCP 文件中的指定 Server 能被工具列表命令识别。
     *
     * @param tool Codex、Cursor 或 Claude Code。
     * @param projectRoot 已登记项目根目录，同时作为 CLI 工作目录以触发项目配置发现。
     * @param serverName 必须与配置中的 Server 名精确一致。
     * @return 不含 CLI 原始输出和配置正文的结构化结果。
     */
    override fun validate(tool: ToolType, projectRoot: Path, serverName: String): McpToolValidationResult =
        validateInternal(tool, projectRoot, serverName, emptyMap(), previewMode = false)

    /**
     * 使用目标 CLI 验证预览服务生成的一次性配置。
     *
     * Codex 的项目级配置只会在受信工作区中参与合并，随机临时目录无法稳定满足该条件。预览测试
     * 因此把临时 `.codex` 目录作为本次子进程专用 `CODEX_HOME`，让 `mcp list` 精确读取待测配置，
     * 且不读取或改写用户真实 Codex 配置。Cursor 与 Claude Code 直接从临时工作目录读取各自项目
     * 配置。三种 CLI 都可能根据自身语义探测或连接 MCP，调用方必须先在界面明确说明。
     *
     * @param tool 待验证的 Codex、Cursor 或 Claude Code。
     * @param projectRoot 预览服务创建的一次性隔离目录，不得传入真实项目。
     * @param serverName 生成配置中的目标 Server 名。
     * @return 普通结论不含 CLI 输出；失败诊断保留路径和有界输出，但不包含密钥或认证值。
     */
    override fun validatePreview(
        tool: ToolType,
        projectRoot: Path,
        serverName: String,
    ): McpToolValidationResult {
        val root = projectRoot.toAbsolutePath().normalize()
        val fixedEnvironment = if (tool == ToolType.CODEX) {
            mapOf("CODEX_HOME" to root.resolve(".codex").toString())
        } else {
            emptyMap()
        }
        return validateInternal(tool, root, serverName, fixedEnvironment, previewMode = true)
    }

    /**
     * 共享写后验证与预览验证的解析、环境变量注入和 CLI 输出归类逻辑。
     *
     * @param fixedProcessEnvironment 应用控制的进程环境；当前仅允许预览 Codex 使用 `CODEX_HOME`。
     */
    private fun validateInternal(
        tool: ToolType,
        projectRoot: Path,
        serverName: String,
        fixedProcessEnvironment: Map<String, String>,
        previewMode: Boolean,
    ): McpToolValidationResult {
        val root = projectRoot.toAbsolutePath().normalize()
        require(Files.isDirectory(root)) { "工具验证项目目录不存在：$root" }
        require(serverName.isNotBlank()) { "MCP Server 名不能为空" }
        val target = McpTargetPathPolicy.resolveInsideProject(root, McpTargetPathPolicy.relativePath(tool))
        val syntax = runCatching { parser.parse(tool, target).document }
            .getOrElse { return McpToolValidationResult(McpToolValidationStatus.SYNTAX_INVALID, "生成配置未通过应用语法解析。") }
        val targetServer = syntax.servers.firstOrNull { it.name == serverName }
        if (targetServer == null) {
            return McpToolValidationResult(McpToolValidationStatus.SERVER_NOT_VISIBLE, "生成配置中未找到目标 MCP Server。")
        }
        val secretResolution = runCatching { secretResolver.resolve(targetServer) }
            .getOrElse {
                return McpToolValidationResult(McpToolValidationStatus.SECRET_UNAVAILABLE, "环境变量引用无法解析。")
            }
        if (secretResolution.missingSourceKeys.isNotEmpty()) {
            return McpToolValidationResult(
                McpToolValidationStatus.SECRET_UNAVAILABLE,
                "仍有 ${secretResolution.missingSourceKeys.size} 个环境变量不可用。",
            )
        }

        val executable = when (tool) {
            ToolType.CODEX -> codexExecutable
            ToolType.CURSOR -> cursorExecutable
            ToolType.CLAUDE -> claudeExecutable
        }
        // Server 名只在内存输出中匹配，绝不作为命令参数；外部进程始终只收到固定的 `mcp list`。
        val command = commandResolver.resolve(executable, listOf("mcp", "list"))
        // 固定的 CODEX_HOME 必须覆盖任何同名 SecretRef，避免待测配置改变 CLI 的配置根边界。
        val processEnvironment = secretResolution.environment + fixedProcessEnvironment
        // 用户主动发起的预览允许 CLI 首次初始化最多 30 秒；同步写后校验仍使用较短时限，
        // 防止后台批量作业被单个外部工具长期阻塞。
        val commandTimeout = if (previewMode) previewTimeout else timeout
        val startedAt = System.nanoTime()
        val result = try {
            commandRunner.runWithEnvironment(command, root, commandTimeout, processEnvironment)
        } catch (_: IOException) {
            return McpToolValidationResult(
                McpToolValidationStatus.CLI_UNAVAILABLE,
                "未找到或无法启动 ${tool.displayName} CLI。",
                diagnosticLog = buildCliDiagnosticLog(
                    tool = tool,
                    outcome = "CLI 不可用：未找到可执行文件或进程无法启动",
                    elapsedMillis = elapsedMillis(startedAt),
                    exitCode = null,
                    rawOutput = "",
                    resolvedCommand = command,
                    environmentKeys = processEnvironment.keys,
                    targetServer = targetServer,
                    resolvedSecretValues = secretResolution.environment.values,
                    projectRoot = root,
                    previewMode = previewMode,
                ),
            )
        } catch (_: SecurityException) {
            return McpToolValidationResult(
                McpToolValidationStatus.CLI_UNAVAILABLE,
                "当前系统策略拒绝启动 ${tool.displayName} CLI。",
                diagnosticLog = buildCliDiagnosticLog(
                    tool = tool,
                    outcome = "CLI 不可用：当前系统策略拒绝启动",
                    elapsedMillis = elapsedMillis(startedAt),
                    exitCode = null,
                    rawOutput = "",
                    resolvedCommand = command,
                    environmentKeys = processEnvironment.keys,
                    targetServer = targetServer,
                    resolvedSecretValues = secretResolution.environment.values,
                    projectRoot = root,
                    previewMode = previewMode,
                ),
            )
        } catch (failure: SafeCommandExecutionException) {
            val outcome = when (failure.reason) {
                SafeCommandFailureReason.TIMEOUT -> "执行超时，进程树已终止"
                SafeCommandFailureReason.OUTPUT_READ_FAILED -> "进程已结束，但输出读取异常"
            }
            return McpToolValidationResult(
                McpToolValidationStatus.COMMAND_FAILED,
                if (failure.reason == SafeCommandFailureReason.TIMEOUT) {
                    "${tool.displayName} MCP 列表命令执行超时。"
                } else {
                    "${tool.displayName} MCP 列表命令输出读取异常。"
                },
                diagnosticLog = buildCliDiagnosticLog(
                    tool = tool,
                    outcome = outcome,
                    elapsedMillis = elapsedMillis(startedAt),
                    exitCode = null,
                    rawOutput = failure.retainedOutput,
                    resolvedCommand = command,
                    environmentKeys = processEnvironment.keys,
                    targetServer = targetServer,
                    resolvedSecretValues = secretResolution.environment.values,
                    projectRoot = root,
                    previewMode = previewMode,
                ),
            )
        } catch (_: IllegalStateException) {
            return McpToolValidationResult(
                McpToolValidationStatus.COMMAND_FAILED,
                "${tool.displayName} MCP 列表命令异常终止。",
                diagnosticLog = buildCliDiagnosticLog(
                    tool = tool,
                    outcome = "执行器异常终止",
                    elapsedMillis = elapsedMillis(startedAt),
                    exitCode = null,
                    rawOutput = "",
                    resolvedCommand = command,
                    environmentKeys = processEnvironment.keys,
                    targetServer = targetServer,
                    resolvedSecretValues = secretResolution.environment.values,
                    projectRoot = root,
                    previewMode = previewMode,
                ),
            )
        }
        if (result.exitCode != 0) {
            return McpToolValidationResult(
                McpToolValidationStatus.COMMAND_FAILED,
                "${tool.displayName} MCP 列表命令返回非零退出码。",
                diagnosticLog = buildCliDiagnosticLog(
                    tool = tool,
                    outcome = "进程返回非零退出码",
                    elapsedMillis = elapsedMillis(startedAt),
                    exitCode = result.exitCode,
                    rawOutput = result.output,
                    resolvedCommand = command,
                    environmentKeys = processEnvironment.keys,
                    targetServer = targetServer,
                    resolvedSecretValues = secretResolution.environment.values,
                    projectRoot = root,
                    previewMode = previewMode,
                ),
            )
        }
        val serverLinePattern = Regex("^\\s*${Regex.escape(serverName)}(?:\\s|:|$)", RegexOption.IGNORE_CASE)
        val serverLine = result.output.lineSequence().firstOrNull(serverLinePattern::containsMatchIn)
        if (serverLine != null) {
            // 三类 CLI 的表格细节不同，但停用状态均以独立的 disabled 单词呈现。仅检查目标 Server
            // 所在行，且要求单词边界，避免其它 Server 状态或 `--disabled-feature` 参数造成误判。
            val disabled = Regex("(?<![-\\w])disabled(?![-\\w])", RegexOption.IGNORE_CASE)
                .containsMatchIn(serverLine)
            return if (disabled && targetServer.enabled != false) {
                McpToolValidationResult(
                    McpToolValidationStatus.SERVER_DISABLED,
                    "${tool.displayName} CLI 已识别目标 MCP Server，但当前状态为停用。",
                    diagnosticLog = buildCliDiagnosticLog(
                        tool = tool,
                        outcome = "CLI 已加载 Server，但有效状态为 disabled",
                        elapsedMillis = elapsedMillis(startedAt),
                        exitCode = result.exitCode,
                        rawOutput = result.output,
                        resolvedCommand = command,
                        environmentKeys = processEnvironment.keys,
                        targetServer = targetServer,
                        resolvedSecretValues = secretResolution.environment.values,
                        projectRoot = root,
                        previewMode = previewMode,
                    ),
                )
            } else {
                val stateDescription = if (disabled) "停用状态与项目配置一致" else "已启用"
                McpToolValidationResult(
                    McpToolValidationStatus.VALID,
                    "${tool.displayName} CLI 已识别目标 MCP Server，$stateDescription。",
                )
            }
        } else {
            val hint = when (tool) {
                ToolType.CODEX -> "Codex CLI 未列出目标 Server；请确认项目已被信任且项目级 .codex 配置未被忽略。"
                ToolType.CURSOR -> "Cursor CLI 未列出目标 Server；请确认当前工作区和 MCP 启用状态。"
                ToolType.CLAUDE -> "Claude Code CLI 未列出目标 Server；请在项目内确认并信任 .mcp.json 后重试。"
            }
            return McpToolValidationResult(
                McpToolValidationStatus.SERVER_NOT_VISIBLE,
                hint,
                diagnosticLog = buildCliDiagnosticLog(
                    tool = tool,
                    outcome = "命令执行成功，但输出中未找到目标 Server",
                    elapsedMillis = elapsedMillis(startedAt),
                    exitCode = result.exitCode,
                    rawOutput = result.output,
                    resolvedCommand = command,
                    environmentKeys = processEnvironment.keys,
                    targetServer = targetServer,
                    resolvedSecretValues = secretResolution.environment.values,
                    projectRoot = root,
                    previewMode = previewMode,
                ),
            )
        }
    }

    /**
     * 构造可在预览窗口展开的脱敏 CLI 诊断日志。
     *
     * 日志描述固定逻辑命令、ProcessBuilder 实际参数、完整执行目录、时限、耗时、退出码和有界
     * 输出。环境变量值、配置中的环境/Header Literal、URL 查询参数及常见认证片段会在进入结果模型
     * 前替换；普通路径保留用于复现。同步执行器仍只使用 [McpToolValidationResult.message]，不会把
     * 该日志写入普通作业记录。
     */
    private fun buildCliDiagnosticLog(
        tool: ToolType,
        outcome: String,
        elapsedMillis: Long,
        exitCode: Int?,
        rawOutput: String,
        resolvedCommand: List<String>,
        environmentKeys: Set<String>,
        targetServer: com.ttxp.aisync.domain.McpServerDefinition,
        resolvedSecretValues: Collection<String>,
        projectRoot: Path,
        previewMode: Boolean,
    ): String {
        val sensitiveValues = buildList {
            addAll(resolvedSecretValues)
            targetServer.environment.values.forEach { value ->
                if (value is McpConfigValue.Literal) add(value.value)
            }
            targetServer.headers.values.forEach { value ->
                if (value is McpConfigValue.Literal) add(value.value)
            }
        }
        val output = sanitizeCliDiagnosticOutput(
            raw = rawOutput,
            sensitiveValues = sensitiveValues,
        )
        return buildString {
            appendLine("阶段: CLI 配置检查")
            appendLine("命令: ${logicalMcpListCommand(tool)}")
            appendLine("实际命令: ${displayResolvedCommand(resolvedCommand)}")
            appendLine("执行位置: ${if (previewMode) "隔离预览目录" else "项目目录"} ($projectRoot)")
            appendLine("继承环境: 系统启动/用户目录/代理/厂商登录白名单；Node、Electron、IDE 宿主参数已隔离")
            appendLine("本次注入变量: ${environmentKeys.sorted().joinToString(", ").ifBlank { "<无>" }}（值不展示）")
            appendLine("超时限制: ${(if (previewMode) previewTimeout else timeout).toMillis()} ms")
            appendLine("实际耗时: $elapsedMillis ms")
            appendLine("结果: $outcome")
            appendLine("退出码: ${exitCode ?: "不可用"}")
            append("输出: ")
            append(output.ifBlank { "<无可用输出>" })
        }
    }

    /** 返回不包含解析后包装器绝对路径的稳定逻辑命令。 */
    private fun logicalMcpListCommand(tool: ToolType): String = when (tool) {
        ToolType.CODEX -> "codex mcp list"
        ToolType.CURSOR -> "agent mcp list"
        ToolType.CLAUDE -> "claude mcp list"
    }

    /**
     * 返回便于复制排障的实际 ProcessBuilder 参数。
     *
     * 当前命令只包含应用解析的可执行文件、固定 `mcp list` 参数以及受控 Windows 包装文本，不包含
     * Server 配置、Header 或环境变量值。包含空格的参数加双引号，便于用户辨认参数边界；该字符串
     * 只进入当前预览会话的诊断窗口。
     */
    private fun displayResolvedCommand(command: List<String>): String =
        command.joinToString(" ") { argument ->
            if (argument.any(Char::isWhitespace)) "\"$argument\"" else argument
        }

    /** 计算单调时钟耗时，避免系统时间调整产生负值。 */
    private fun elapsedMillis(startedAt: Long): Long =
        Duration.ofNanos(System.nanoTime() - startedAt).toMillis().coerceAtLeast(0)
}

/** 工具验证状态；语法有效与工具实际加载是两个独立结论。 */
enum class McpToolValidationStatus {
    VALID,
    SYNTAX_INVALID,
    CLI_UNAVAILABLE,
    COMMAND_FAILED,
    SERVER_NOT_VISIBLE,
    /** 项目配置期望启用，但 CLI 合并配置后的目标 Server 仍为停用，不应把本次部署记为成功。 */
    SERVER_DISABLED,
    /** 配置声明的 SecretRef 在环境变量和本地安全存储中均不可解析。 */
    SECRET_UNAVAILABLE,
    NOT_SUPPORTED,
}

/** 普通结果不含外部命令输出；可选诊断仅保留已遮盖认证信息的有界原始输出。 */
data class McpToolValidationResult(
    val status: McpToolValidationStatus,
    val message: String,
    /**
     * 仅供用户主动打开的预览诊断日志；保留普通路径和 CLI 上下文，密钥及认证字段仍会遮盖。
     *
     * 同步执行与普通作业日志不得持久化该字段。
     */
    val diagnosticLog: String? = null,
)

/**
 * 清洗 CLI 诊断输出。
 *
 * 清洗顺序先替换调用方掌握的真实密钥，再处理常见认证格式，最后移除控制符并执行宽松的内存
 * 上限。普通文件路径、用户名和非认证参数原样保留，便于用户复现；该函数不修改验证器用于
 * Server 名匹配的原始内存输出。
 */
private fun sanitizeCliDiagnosticOutput(
    raw: String,
    sensitiveValues: Collection<String>,
): String {
    var sanitized = raw
        .replace(ANSI_ESCAPE_SEQUENCE, "")
        .replace("\r\n", "\n")
        .replace('\r', '\n')
    sensitiveValues
        .asSequence()
        .filter { value -> value.length >= MIN_REDACTABLE_VALUE_LENGTH }
        .distinct()
        .sortedByDescending(String::length)
        .forEach { value -> sanitized = sanitized.replace(value, "<redacted>") }

    sanitized = sanitized
        .replace(URL_QUERY_PATTERN) { match -> "${match.groupValues[1]}?<redacted>" }
        .replace(CREDENTIAL_ASSIGNMENT_PATTERN) { match -> "${match.groupValues[1]}<redacted>" }
        .replace(SENSITIVE_TOKEN_PATTERN, "<redacted>")
        .filter { character -> character == '\n' || character == '\t' || !character.isISOControl() }

    val allLines = sanitized.lineSequence().toList()
    val limitedLines = allLines.take(MAX_DIAGNOSTIC_LINES)
    val joined = limitedLines.joinToString("\n").take(MAX_DIAGNOSTIC_CHARACTERS).trim()
    val truncated = allLines.size > limitedLines.size ||
        limitedLines.sumOf { line -> line.length + 1 } > MAX_DIAGNOSTIC_CHARACTERS
    return if (truncated) {
        "$joined\n<输出已截断>"
    } else {
        joined
    }
}

/** ANSI CSI 转义序列；颜色和光标控制不应进入 Compose 文本。 */
private val ANSI_ESCAPE_SEQUENCE = Regex("""\u001B\[[0-?]*[ -/]*[@-~]""")

/** URL 查询参数可能携带 Token，诊断只保留 scheme、host 和 path。 */
private val URL_QUERY_PATTERN = Regex("""(?i)(https?://[^\s?]+)\?[^\s]+""")

/** 常见 `key=value` / `Header: value` 认证格式；保留键名以帮助定位，隐藏整个值。 */
private val CREDENTIAL_ASSIGNMENT_PATTERN = Regex(
    """(?i)((?:authorization|token|password|passwd|secret|credential|api[_-]?key)[A-Za-z0-9_.-]*\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s,;]+)""",
)

/** 没有分隔符但名称本身明显包含认证语义的连续文本也整体隐藏。 */
private val SENSITIVE_TOKEN_PATTERN = Regex(
    """(?i)\b[^\s]*?(?:token|password|passwd|secret|credential|api[_-]?key)[^\s]*\b""",
)

private const val MIN_REDACTABLE_VALUE_LENGTH = 3
/** 诊断最多展示 400 行，避免单行较短时过早截断关键尾部错误。 */
private const val MAX_DIAGNOSTIC_LINES = 400

/** 与进程执行器的原始输出保留上限一致；防止异常 CLI 无限占用 Compose 内存。 */
private const val MAX_DIAGNOSTIC_CHARACTERS = 64 * 1024

/**
 * MCP 执行服务依赖的写后工具验证边界。
 *
 * 抽象用于自动化测试稳定模拟 CLI 可用、项目未信任和命令失败；生产实现是
 * [McpToolValidationService]。实现只能执行固定列表命令，不得登录、授权或启动应用同步脚本；列表
 * 命令是否探测 MCP 连接由目标 CLI 自身决定。
 */
fun interface McpPostWriteValidator {
    /** 返回不含原始命令输出和密钥的结构化验证结果。 */
    fun validate(tool: ToolType, projectRoot: Path, serverName: String): McpToolValidationResult
}

/**
 * 保存前预览测试使用的 CLI 验证边界。
 *
 * 该接口与写后验证分离，避免同步执行器意外接收编辑窗口状态。实现只能读取调用方创建的
 * 一次性配置并运行固定 `mcp list`，不得登录、授权、修改真实项目或返回 CLI 原始输出。
 */
fun interface McpPreviewCliValidator {
    /**
     * @param tool 待验证工具。
     * @param projectRoot 一次性预览工作目录。
     * @param serverName 目标 Server 名。
     */
    fun validatePreview(
        tool: ToolType,
        projectRoot: Path,
        serverName: String,
    ): McpToolValidationResult
}
