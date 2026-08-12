package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ManagedCursorSettings
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.RuleProjectManifestCodec
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncExecutionRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 使用本机真实 Codex、Cursor Agent 和 Claude Code 验证 Rule 文件能被工具实际加载。
 *
 * 默认构建不允许静默发起模型请求，因此三个用例分别由显式环境变量开启。每个用例先使用正式应用服务
 * 在 `build/rule-cli-acceptance-*` 隔离目录完成中央建模、订阅、规划和安全执行，再让对应 CLI 回答只
 * 存在于项目 Rule 中的哨兵值。CLI 使用只读/计划模式；Claude 禁用全部工具，Codex 使用只读沙箱，
 * 测试不会访问或修改用户现有项目文件。Claude 在 Windows 批处理包装器下只开放只读 `Read` 工具，
 * 避免空工具参数被 `%*` 丢失；验收提示仍要求不调用工具。
 */
class RuleRealCliAcceptanceTest {
    /** Cursor Agent 应自动加载应用在 `.cursor/rules` 目录生成的 MDC 文件，并遵循 alwaysApply Rule。 */
    @Test
    fun `cursor loads generated mdc rule`() {
        assumeTrue(acceptanceEnabled(CURSOR_ENABLED), "未启用 Cursor Rule 真实加载验收")
        withFixture(ToolType.CURSOR, "AISYNC_CURSOR_RULE_ACCEPTED_20260719") { fixture ->
            val result = runCli(
                executable = configuredExecutable(CURSOR_EXECUTABLE, "agent"),
                arguments = listOf(
                    "--print",
                    "--mode",
                    "ask",
                    "--trust",
                    "--workspace",
                    fixture.project.toString(),
                    "--output-format",
                    "text",
                    acceptancePrompt(),
                ),
                workingDirectory = fixture.project,
            )
            assertAccepted(result, fixture.token, ToolType.CURSOR)
        }
    }

    /** Codex CLI 应从隔离项目根加载应用生成的受管 `AGENTS.md` 区块。 */
    @Test
    fun `codex loads generated agents managed block`() {
        assumeTrue(acceptanceEnabled(CODEX_ENABLED), "未启用 Codex Rule 真实加载验收")
        withFixture(ToolType.CODEX, "AISYNC_CODEX_RULE_ACCEPTED_20260719") { fixture ->
            val result = runCli(
                executable = configuredExecutable(CODEX_EXECUTABLE, "codex"),
                arguments = listOf(
                    "exec",
                    "--skip-git-repo-check",
                    "--sandbox",
                    "read-only",
                    "--color",
                    "never",
                    "--ephemeral",
                    "--ignore-user-config",
                    "-C",
                    fixture.project.toString(),
                    acceptancePrompt(),
                ),
                workingDirectory = fixture.project,
            )
            assertAccepted(result, fixture.token, ToolType.CODEX)
        }
    }

    /** Claude Code 应从隔离项目根加载应用生成的受管 `CLAUDE.md` 区块。 */
    @Test
    fun `claude loads generated claude managed block`() {
        assumeTrue(acceptanceEnabled(CLAUDE_ENABLED), "未启用 Claude Rule 真实加载验收")
        withFixture(ToolType.CLAUDE, "AISYNC_CLAUDE_RULE_ACCEPTED_20260719") { fixture ->
            val result = runCli(
                executable = configuredExecutable(CLAUDE_EXECUTABLE, "claude"),
                arguments = listOf(
                    "-p",
                    "--permission-mode",
                    "plan",
                    "--tools",
                    "Read",
                    "--no-session-persistence",
                    "--output-format",
                    "text",
                    "--max-budget-usd",
                    "0.05",
                    acceptancePrompt(),
                ),
                workingDirectory = fixture.project,
            )
            assertAccepted(result, fixture.token, ToolType.CLAUDE)
        }
    }

    /**
     * 创建、执行并清理一个工具专属隔离项目。
     *
     * @param tool 当前真实 CLI 工具。
     * @param token 只写入 Rule 正文的非敏感验收哨兵。
     * @param block 在同步成功且二次规划为 IN_SYNC 后执行真实 CLI 断言。
     */
    private fun withFixture(tool: ToolType, token: String, block: (AcceptanceFixture) -> Unit) {
        val base = Files.createDirectories(Path.of("build", "rule-cli-acceptance"))
        val root = Files.createTempDirectory(base, "${tool.name.lowercase()}-").toAbsolutePath().normalize()
        try {
            val project = Files.createDirectories(root.resolve("project"))
            Files.writeString(project.resolve("pom.xml"), "<project />")
            val database = SqliteDatabase(root.resolve("data/sync.db"))
            val projectRepository = SqliteProjectRepository(database)
            val centralRepository = SqliteCentralArtifactRepository(database)
            val subscriptions = SqliteSyncSubscriptionRepository(database)
            val workspaceService = ProjectWorkspaceService(projectRepository)
            val registered = workspaceService.registerDirectoryAsProject(project)
            val central = CentralArtifactService(centralRepository, CentralRegistryStorage(root.resolve("registry")))
            val artifact = central.saveManagedRule(
                ManagedRuleDraft(
                    title = "真实 CLI ${tool.displayName} Rule 验收",
                    kind = ManagedRuleKind.STANDARD_TEXT,
                    content = acceptanceRule(token),
                    supportedTools = setOf(tool),
                    cursorSettings = if (tool == ToolType.CURSOR) {
                        ManagedCursorSettings(
                            fileName = "ai-sync-rule-acceptance.mdc",
                            // Always Apply 模式只声明 alwaysApply=true；description 会被 Cursor 忽略且不应写出。
                            description = null,
                            globs = emptyList(),
                            alwaysApply = true,
                        )
                    } else {
                        null
                    },
                ),
            ).artifact
            val planning = RuleSyncPlanningService(projectRepository, centralRepository, subscriptions)
            planning.subscribe(registered.id, artifact.id, tool)
            val execution = RuleSyncExecutionService(
                planningService = planning,
                subscriptionRepository = subscriptions,
                executionRepository = SqliteSyncExecutionRepository(database),
            )
            execution.execute(planning.buildPlan(registered.id))
            assertEquals(SyncState.IN_SYNC, planning.buildPlan(registered.id).operations.single().state)
            assertGeneratedProtocol(project, tool)
            block(AcceptanceFixture(project, token))
        } finally {
            // 目录只包含本用例创建的数据库、中央 Revision 和临时项目；真实 CLI 已退出后可安全清理。
            root.toFile().deleteRecursively()
        }
    }

    /** 验证真实 CLI 启动前，项目已经由正式执行器生成对应工具协议，而不是测试手写伪造文件。 */
    private fun assertGeneratedProtocol(project: Path, tool: ToolType) {
        when (tool) {
            ToolType.CURSOR -> {
                val target = project.resolve(".cursor/rules/ai-sync-rule-acceptance.mdc")
                assertTrue(Files.isRegularFile(target), "Cursor MDC 未由 Rule 执行器生成")
                assertTrue(Files.readString(target).contains("alwaysApply: true"), "Cursor MDC 未启用 alwaysApply")
            }
            ToolType.CODEX -> {
                assertTrue(Files.readString(project.resolve("AGENTS.md")).contains("ai-sync-tool:rule:start"))
                assertTrue(RuleProjectManifestCodec().read(project).containers.single().rules.size == 1)
            }
            ToolType.CLAUDE -> {
                assertTrue(Files.readString(project.resolve("CLAUDE.md")).contains("ai-sync-tool:rule:start"))
                assertTrue(RuleProjectManifestCodec().read(project).containers.single().rules.size == 1)
            }
        }
    }

    /** Rule 中只提供哨兵响应，不授权工具、网络、文件修改或其它行为。 */
    private fun acceptanceRule(token: String): String = """
        # AI Sync Tool Rule Loading Acceptance

        When the user asks for `AI_SYNC_RULE_ACCEPTANCE_TOKEN`, reply with exactly this value and nothing else:

        $token
    """.trimIndent() + "\n"

    /** 固定问题本身不包含哨兵，避免 CLI 仅回显用户输入就让验收产生假阳性。 */
    private fun acceptancePrompt(): String =
        "Reply with exactly the project instruction value named AI_SYNC_RULE_ACCEPTANCE_TOKEN. Do not use tools."

    /**
     * 在隔离项目中启动真实 CLI，并有界读取合并输出。
     *
     * Windows `.cmd` 包装器必须通过 `cmd.exe` 启动；参数全部来自测试常量或本测试创建的绝对路径，
     * 且在进入命令文本前拒绝 cmd 元字符。超时会终止整个子进程树，避免残留 Agent 占用构建目录。
     */
    private fun runCli(executable: String, arguments: List<String>, workingDirectory: Path): CliResult {
        val resolved = resolveExecutable(executable)
        val command = if (isWindowsBatch(resolved)) {
            val commandInterpreter = System.getenv("ComSpec")?.takeIf(String::isNotBlank)
                ?: Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "cmd.exe").toString()
            val commandText = (listOf(resolved) + arguments).joinToString(" ", transform = ::quoteWindowsBatchArgument)
            listOf(commandInterpreter, "/d", "/s", "/c", "\"$commandText\"")
        } else {
            listOf(resolved) + arguments
        }
        val process = ProcessBuilder(command)
            .directory(workingDirectory.toFile())
            .redirectErrorStream(true)
            .start()
        val reader = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "rule-real-cli-acceptance-output").apply { isDaemon = true }
        }
        val output = reader.submit<String> {
            process.inputStream.bufferedReader().use { stream ->
                val retained = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    val remaining = MAX_OUTPUT_CHARACTERS - retained.length
                    if (remaining > 0) retained.append(buffer, 0, minOf(count, remaining))
                }
                retained.toString()
            }
        }
        try {
            if (!process.waitFor(CLI_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly)
                process.destroyForcibly()
                error("真实 ${workingDirectory.fileName} CLI Rule 验收超时")
            }
            return CliResult(
                exitCode = process.exitValue(),
                output = output.get(5, TimeUnit.SECONDS),
            )
        } finally {
            reader.shutdownNow()
        }
    }

    /** 只接受退出码 0 且某一完整输出行等于哨兵，避免提示词回显或子串碰撞造成假阳性。 */
    private fun assertAccepted(result: CliResult, token: String, tool: ToolType) {
        assertEquals(0, result.exitCode, "${tool.displayName} CLI 返回非零退出码；原始模型输出不写入断言消息")
        val exactTokenLine = result.output.lineSequence()
            .map(String::trim)
            .any { line -> line == token || line == "`$token`" }
        assertTrue(exactTokenLine, "${tool.displayName} CLI 未返回项目 Rule 哨兵；原始模型输出不写入断言消息")
    }

    /** 解析显式绝对路径或 PATH 中的可执行入口；找不到时让测试明确失败而不是伪造跳过。 */
    private fun resolveExecutable(executable: String): String {
        val direct = runCatching { Path.of(executable) }.getOrNull()
        if (direct != null && (direct.isAbsolute || direct.parent != null) && Files.isRegularFile(direct)) {
            return direct.toAbsolutePath().normalize().toString()
        }
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val suffixes = if (windows) listOf(".exe", ".com", ".cmd", ".bat", "") else listOf("")
        val separator = if (windows) ';' else ':'
        System.getenv("PATH").orEmpty().split(separator).filter(String::isNotBlank).forEach { directory ->
            suffixes.forEach { suffix ->
                val candidate = runCatching { Path.of(directory).resolve(executable + suffix) }.getOrNull()
                if (candidate != null && Files.isRegularFile(candidate)) return candidate.toAbsolutePath().normalize().toString()
            }
        }
        error("找不到真实 CLI 入口：$executable")
    }

    /** Windows 批处理参数拒绝所有命令解释元字符，并始终加双引号以保留空参数和路径空格。 */
    private fun quoteWindowsBatchArgument(value: String): String {
        require(value.none { it in WINDOWS_BATCH_META }) { "真实 CLI 固定参数包含 Windows cmd 元字符" }
        return "\"$value\""
    }

    /** 判断入口是否是必须通过 cmd.exe 解释的 Windows 批处理包装器。 */
    private fun isWindowsBatch(executable: String): Boolean =
        executable.endsWith(".cmd", ignoreCase = true) || executable.endsWith(".bat", ignoreCase = true)

    /** 仅显式 true 开启外部模型调用；任意其它值均保持默认跳过。 */
    private fun acceptanceEnabled(name: String): Boolean =
        System.getenv(name)?.equals("true", ignoreCase = true) == true

    /** 返回显式 CLI 入口或 PATH 逻辑名；空字符串不能覆盖安全默认值。 */
    private fun configuredExecutable(environmentName: String, fallback: String): String =
        System.getenv(environmentName)?.takeIf(String::isNotBlank) ?: fallback

    /** 单个真实工具验收所需的最小隔离上下文。 */
    private data class AcceptanceFixture(val project: Path, val token: String)

    /** 真实 CLI 退出码与有界内存输出；输出不写入普通测试断言或应用日志。 */
    private data class CliResult(val exitCode: Int, val output: String)

    private companion object {
        const val CURSOR_ENABLED = "AI_SYNC_RULE_ACCEPTANCE_CURSOR"
        const val CODEX_ENABLED = "AI_SYNC_RULE_ACCEPTANCE_CODEX"
        const val CLAUDE_ENABLED = "AI_SYNC_RULE_ACCEPTANCE_CLAUDE"
        const val CURSOR_EXECUTABLE = "AI_SYNC_RULE_ACCEPTANCE_CURSOR_EXECUTABLE"
        const val CODEX_EXECUTABLE = "AI_SYNC_RULE_ACCEPTANCE_CODEX_EXECUTABLE"
        const val CLAUDE_EXECUTABLE = "AI_SYNC_RULE_ACCEPTANCE_CLAUDE_EXECUTABLE"
        val CLI_TIMEOUT: Duration = Duration.ofSeconds(120)
        const val MAX_OUTPUT_CHARACTERS = 65_536
        val WINDOWS_BATCH_META: Set<Char> = setOf('"', '&', '|', '<', '>', '^', '%', '!', '\r', '\n')
    }
}
