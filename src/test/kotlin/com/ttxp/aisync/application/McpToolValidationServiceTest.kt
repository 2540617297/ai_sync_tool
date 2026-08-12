package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.SafeCommandResult
import com.ttxp.aisync.infrastructure.SafeCommandRunner
import com.ttxp.aisync.infrastructure.SafeCommandExecutionException
import com.ttxp.aisync.infrastructure.SafeCommandFailureReason
import com.ttxp.aisync.infrastructure.McpCliCommandResolver
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证工具校验器只调用只读列表命令，并把原始 CLI 输出隔离在安全结果之外。 */
class McpToolValidationServiceTest {
    /**
     * 场景：保存前测试 Codex 草稿，当前应用进程环境提供 Bearer 引用值。
     * 预期：固定 `CODEX_HOME` 指向临时 `.codex`，环境值只进入本次子进程，安全结果不回显明文。
     */
    @Test
    fun `preview validation isolates codex home and injects process environment value`() {
        val project = Files.createTempDirectory("mcp-codex-preview-validation-test")
        try {
            val config = project.resolve(".codex/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(
                config,
                "[mcp_servers.docs]\nurl = \"https://example.invalid/mcp\"\nbearer_token_env_var = \"DOCS_TOKEN\"\n",
            )
            var capturedEnvironment: Map<String, String> = emptyMap()
            var capturedTimeout: Duration? = null
            val runner = object : SafeCommandRunner {
                /** 预览路径始终需要携带隔离 CODEX_HOME，因此普通入口不应被调用。 */
                override fun run(command: List<String>, workingDirectory: Path, timeout: Duration): SafeCommandResult =
                    error("expected environment-aware runner")

                /** 捕获本轮子进程环境并模拟 Codex 列出目标 Server。 */
                override fun runWithEnvironment(
                    command: List<String>,
                    workingDirectory: Path,
                    timeout: Duration,
                    environmentOverrides: Map<String, String>,
                ): SafeCommandResult {
                    capturedEnvironment = environmentOverrides.toMap()
                    capturedTimeout = timeout
                    return SafeCommandResult(0, "docs  https://example.invalid/mcp")
                }
            }
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }

            val result = McpToolValidationService(
                commandRunner = runner,
                commandResolver = identityResolver,
                secretResolver = McpSecretResolver(environmentLookup = { key ->
                    if (key == "DOCS_TOKEN") "preview-only-secret" else null
                }),
            ).validatePreview(
                tool = ToolType.CODEX,
                projectRoot = project,
                serverName = "docs",
            )

            assertEquals(project.resolve(".codex").toAbsolutePath().normalize().toString(), capturedEnvironment["CODEX_HOME"])
            assertEquals("preview-only-secret", capturedEnvironment["DOCS_TOKEN"])
            assertEquals(Duration.ofSeconds(30), capturedTimeout)
            assertEquals(McpToolValidationStatus.VALID, result.status)
            assertFalse(result.toString().contains("preview-only-secret"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /** Codex 列表中出现目标 Server 时返回 VALID，且命令参数不经过 shell 拼接。 */
    @Test
    fun `validates codex server through read-only list command`() {
        val project = Files.createTempDirectory("mcp-codex-validation-test")
        try {
            val config = project.resolve(".codex/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, "[mcp_servers.docs]\ncommand = \"docs-mcp\"\n")
            var captured: List<String> = emptyList()
            val runner = SafeCommandRunner { command, workingDirectory, timeout ->
                captured = command
                assertEquals(project.toAbsolutePath().normalize(), workingDirectory)
                assertEquals(Duration.ofSeconds(10), timeout)
                SafeCommandResult(0, "Name  Command\ndocs  docs-mcp\nsecret-output-that-must-not-escape")
            }
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }
            val result = McpToolValidationService(commandRunner = runner, commandResolver = identityResolver)
                .validate(ToolType.CODEX, project, "docs")

            assertEquals(listOf("codex", "mcp", "list"), captured)
            assertEquals(McpToolValidationStatus.VALID, result.status)
            assertFalse(result.toString().contains("secret-output"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Codex 已加载项目配置并列出目标 Server，但合并后的有效状态是 disabled。
     * 预期：校验器返回 SERVER_DISABLED 而不是 VALID，使执行服务回滚并提示部署没有真正启用。
     */
    @Test
    fun `rejects codex server reported as disabled`() {
        val project = Files.createTempDirectory("mcp-codex-disabled-validation-test")
        try {
            val config = project.resolve(".codex/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, "[mcp_servers.docs]\ncommand = \"docs-mcp\"\nenabled = true\n")
            val runner = SafeCommandRunner { _, _, _ ->
                SafeCommandResult(0, "Name  Command   Status    Auth\ndocs  docs-mcp  disabled  Unsupported")
            }
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }

            val result = McpToolValidationService(commandRunner = runner, commandResolver = identityResolver)
                .validate(ToolType.CODEX, project, "docs")

            assertEquals(McpToolValidationStatus.SERVER_DISABLED, result.status)
            assertFalse(result.message.contains("docs-mcp"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目配置明确要求 Codex Server 保持停用，CLI 返回 disabled。
     * 预期：校验结果为 VALID，因为此时工具有效状态与项目配置一致，不应触发同步回滚。
     */
    @Test
    fun `accepts codex disabled status when explicitly configured`() {
        val project = Files.createTempDirectory("mcp-codex-explicit-disabled-validation-test")
        try {
            val config = project.resolve(".codex/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, "[mcp_servers.docs]\ncommand = \"docs-mcp\"\nenabled = false\n")
            val runner = SafeCommandRunner { _, _, _ ->
                SafeCommandResult(0, "Name  Command   Status    Auth\ndocs  docs-mcp  disabled  Unsupported")
            }
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }

            val result = McpToolValidationService(commandRunner = runner, commandResolver = identityResolver)
                .validate(ToolType.CODEX, project, "docs")

            assertEquals(McpToolValidationStatus.VALID, result.status)
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /** Cursor 命令成功但未列出目标时给出不可见状态，不误报为语法失败。 */
    @Test
    fun `distinguishes cursor configuration visibility from syntax validity`() {
        val project = Files.createTempDirectory("mcp-cursor-validation-test")
        try {
            val config = project.resolve(".cursor/mcp.json")
            Files.createDirectories(config.parent)
            Files.writeString(config, "{\"mcpServers\":{\"docs\":{\"command\":\"docs-mcp\"}}}")
            val runner = SafeCommandRunner { _, _, _ -> SafeCommandResult(0, "other: loaded") }
            val result = McpToolValidationService(commandRunner = runner).validate(ToolType.CURSOR, project, "docs")

            assertEquals(McpToolValidationStatus.SERVER_NOT_VISIBLE, result.status)
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Claude 项目配置声明 `${CLAUDE_TOKEN}`，当前进程解析器提供对应 SecretRef。
     * 预期：验证器只运行固定 `claude mcp list`，把值注入单次子进程环境且结果不回显密钥。
     */
    @Test
    fun `validates claude server with fixed list command and scoped secret environment`() {
        val project = Files.createTempDirectory("mcp-claude-validation-test")
        try {
            Files.writeString(
                project.resolve(".mcp.json"),
                """{"mcpServers":{"docs":{"type":"stdio","command":"docs-mcp","env":{"TOKEN":"${'$'}{CLAUDE_TOKEN}"}}}}""",
            )
            var capturedCommand: List<String> = emptyList()
            var capturedEnvironment: Map<String, String> = emptyMap()
            val runner = object : SafeCommandRunner {
                /** 不带环境的入口不应被 SecretRef 验证路径调用。 */
                override fun run(command: List<String>, workingDirectory: Path, timeout: Duration): SafeCommandResult =
                    error("expected environment-aware runner")

                /** 捕获单次注入值并模拟 Claude CLI 列出目标 Server。 */
                override fun runWithEnvironment(
                    command: List<String>,
                    workingDirectory: Path,
                    timeout: Duration,
                    environmentOverrides: Map<String, String>,
                ): SafeCommandResult {
                    capturedCommand = command
                    capturedEnvironment = environmentOverrides.toMap()
                    return SafeCommandResult(0, "docs: connected")
                }
            }
            val resolver = McpSecretResolver(environmentLookup = { key ->
                if (key == "CLAUDE_TOKEN") "high-risk-claude-secret" else null
            })
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }

            val result = McpToolValidationService(
                commandRunner = runner,
                commandResolver = identityResolver,
                secretResolver = resolver,
            ).validate(ToolType.CLAUDE, project, "docs")

            assertEquals(listOf("claude", "mcp", "list"), capturedCommand)
            assertEquals("high-risk-claude-secret", capturedEnvironment["CLAUDE_TOKEN"])
            assertEquals(McpToolValidationStatus.VALID, result.status)
            assertFalse(result.toString().contains("high-risk-claude-secret"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /** 损坏配置在启动 CLI 前被应用解析器阻断，避免把无效文件交给外部进程。 */
    @Test
    fun `rejects invalid syntax without starting cli`() {
        val project = Files.createTempDirectory("mcp-invalid-validation-test")
        try {
            val config = project.resolve(".cursor/mcp.json")
            Files.createDirectories(config.parent)
            Files.writeString(config, "{\"mcpServers\":")
            var called = false
            val runner = SafeCommandRunner { _, _, _ ->
                called = true
                SafeCommandResult(0, "")
            }
            val result = McpToolValidationService(commandRunner = runner).validate(ToolType.CURSOR, project, "docs")

            assertEquals(McpToolValidationStatus.SYNTAX_INVALID, result.status)
            assertFalse(called)
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /** CLI 文件不存在或无法启动时返回 CLI_UNAVAILABLE，不把操作系统异常文本泄露到结果。 */
    @Test
    fun `reports unavailable cli with a safe message`() {
        val project = Files.createTempDirectory("mcp-cli-unavailable-test")
        try {
            val config = project.resolve(".cursor/mcp.json")
            Files.createDirectories(config.parent)
            Files.writeString(config, "{\"mcpServers\":{\"docs\":{\"command\":\"docs-mcp\"}}}")
            val runner = SafeCommandRunner { _, _, _ -> throw IOException("sensitive-machine-path") }

            val result = McpToolValidationService(commandRunner = runner).validate(ToolType.CURSOR, project, "docs")

            assertEquals(McpToolValidationStatus.CLI_UNAVAILABLE, result.status)
            assertFalse(result.message.contains("sensitive-machine-path"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /** 真实 CLI 风格的非零退出码归类为 COMMAND_FAILED，原始标准输出不会进入安全结果。 */
    @Test
    fun `reports non-zero cli exit without exposing output`() {
        val project = Files.createTempDirectory("mcp-cli-nonzero-test")
        try {
            val config = project.resolve(".codex/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, "[mcp_servers.docs]\ncommand = \"docs-mcp\"\n")
            val runner = SafeCommandRunner { _, _, _ -> SafeCommandResult(7, "secret-cli-diagnostic") }
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }

            val result = McpToolValidationService(commandRunner = runner, commandResolver = identityResolver)
                .validate(ToolType.CODEX, project, "docs")

            assertEquals(McpToolValidationStatus.COMMAND_FAILED, result.status)
            assertFalse(result.message.contains("secret-cli-diagnostic"))
            assertFalse(result.toString().contains("secret-cli-diagnostic"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：CLI 列表命令超时，执行器返回终止前的有界输出，其中包含项目路径和认证字段。
     * 预期：结果提供阶段、实际命令、路径、时限和输出摘要；普通路径保留用于复现，认证值必须在
     * 进入 UI 模型前遮盖。
     */
    @Test
    fun `provides redacted diagnostic log when cli list times out`() {
        val project = Files.createTempDirectory("mcp-cli-timeout-diagnostic-test")
        try {
            val config = project.resolve(".codex/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, "[mcp_servers.docs]\ncommand = \"docs-mcp\"\n")
            val escapedProjectPath = project.toAbsolutePath().toString().replace("\\", "\\\\")
            val runner = SafeCommandRunner { _, _, timeout ->
                throw SafeCommandExecutionException(
                    reason = SafeCommandFailureReason.TIMEOUT,
                    retainedOutput = "loading \"$escapedProjectPath\"\nAuthorization: Bearer timeout-secret-value\nwaiting",
                    timeout = timeout,
                )
            }
            val identityResolver = McpCliCommandResolver { executable, arguments -> listOf(executable) + arguments }

            val result = McpToolValidationService(commandRunner = runner, commandResolver = identityResolver)
                .validate(ToolType.CODEX, project, "docs")

            assertEquals(McpToolValidationStatus.COMMAND_FAILED, result.status)
            assertTrue(result.message.contains("执行超时"))
            val diagnostic = assertNotNull(result.diagnosticLog)
            assertTrue(diagnostic.contains("阶段: CLI 配置检查"))
            assertTrue(diagnostic.contains("命令: codex mcp list"))
            assertTrue(diagnostic.contains("实际命令: codex mcp list"))
            assertTrue(diagnostic.contains("进程树已终止"))
            assertTrue(diagnostic.contains("waiting"))
            assertTrue(diagnostic.contains(project.toString()))
            assertTrue(diagnostic.contains(escapedProjectPath))
            assertFalse(diagnostic.contains("timeout-secret-value"))
            assertTrue(diagnostic.contains("<redacted>"))
            assertFalse(diagnostic.contains("<hidden-path>"))
        } finally {
            project.toFile().deleteRecursively()
        }
    }
}
