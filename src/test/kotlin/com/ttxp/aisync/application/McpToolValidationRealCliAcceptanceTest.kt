package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.PlatformMcpCliCommandResolver
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 选择性调用本机真实 CLI 的 MCP 只读验收测试。
 *
 * 默认构建必须能在未安装任何 AI CLI 的机器上稳定运行，因此用例只有在调用方显式设置对应系统
 * 环境变量后才执行。测试使用无密钥夹具且仅运行 `mcp list`，不会修改用户级配置或启动 Server。
 */
class McpToolValidationRealCliAcceptanceTest {
    /**
     * 验证 Windows `agent.cmd` 等真实包装器可被平台解析器启动，并识别项目级 Cursor Server。
     *
     * 运行方式：先设置 `AI_SYNC_MCP_ACCEPTANCE_CURSOR=true`，再执行指定测试。未显式启用时记录为
     * 跳过，而不是伪造成功。
     */
    @Test
    fun `cursor cli recognizes project server`() {
        assumeTrue(acceptanceEnabled("AI_SYNC_MCP_ACCEPTANCE_CURSOR"), "未启用本机 Cursor CLI 验收")
        val project = fixture("mcp-cli-acceptance/cursor-project")

        val result = McpToolValidationService().validate(ToolType.CURSOR, project, "ai-sync-acceptance")

        assertEquals(McpToolValidationStatus.VALID, result.status, result.message)
    }

    /**
     * 验证真实 Codex CLI 在未信任项目中不会加载项目级 MCP 配置。
     *
     * 该用例依赖调用机器保持夹具目录未信任；如果环境已经信任工作区，调用方不应启用本用例。
     * 可以通过 `AI_SYNC_MCP_ACCEPTANCE_CODEX_EXECUTABLE` 指定隔离安装的官方 CLI；未指定时使用 PATH
     * 中的 `codex`。若入口无法执行，用例会失败并如实暴露环境阻断。
     */
    @Test
    fun `codex cli ignores project server when project is untrusted`() {
        assumeTrue(acceptanceEnabled("AI_SYNC_MCP_ACCEPTANCE_CODEX_UNTRUSTED"), "未启用本机 Codex 未信任项目验收")
        val project = fixture("mcp-cli-acceptance/codex-untrusted-project")

        val result = McpToolValidationService(codexExecutable = codexExecutable())
            .validate(ToolType.CODEX, project, "ai-sync-acceptance")

        assertEquals(McpToolValidationStatus.SERVER_NOT_VISIBLE, result.status, result.message)
    }

    /**
     * 验证调用方明确提供的可信项目能被真实 Codex CLI 读取。
     *
     * 信任状态属于用户级安全决策，测试不得自动修改 `~/.codex/config.toml`。调用方需要先在 Codex 中
     * 信任一个包含 `.codex/config.toml` 和 `ai-sync-acceptance` Server 的项目，再设置
     * `AI_SYNC_MCP_ACCEPTANCE_CODEX_TRUSTED=true` 与 `AI_SYNC_MCP_ACCEPTANCE_CODEX_TRUSTED_PROJECT`。
     */
    @Test
    fun `codex cli recognizes project server when project is trusted`() {
        assumeTrue(acceptanceEnabled("AI_SYNC_MCP_ACCEPTANCE_CODEX_TRUSTED"), "未启用本机 Codex 可信项目验收")
        val configuredProject = System.getenv("AI_SYNC_MCP_ACCEPTANCE_CODEX_TRUSTED_PROJECT").orEmpty()
        assumeTrue(configuredProject.isNotBlank(), "未提供 Codex 可信项目目录")
        val project = Path.of(configuredProject).toAbsolutePath().normalize()
        require(Files.isDirectory(project)) { "Codex 可信项目目录不存在：$project" }

        val result = McpToolValidationService(codexExecutable = codexExecutable())
            .validate(ToolType.CODEX, project, "ai-sync-acceptance")

        assertEquals(McpToolValidationStatus.VALID, result.status, result.message)
    }

    /**
     * 验证真实 Codex CLI 能通过生产进程执行器读取独立 `CODEX_HOME` 中的预览配置。
     *
     * 该用例用于区分“CLI 自身可执行”与“应用的 ProcessBuilder 调用可完成”。调用方必须提供已经
     * 生成 `.codex/config.toml` 的一次性目录及其中的 Server 名；测试只读取该目录，不创建、修改
     * 或删除用户配置。可选的 `AI_SYNC_MCP_ACCEPTANCE_CODEX_EXPECTED_COMMAND` 用于断言解析入口确实
     * 与用户终端一致。默认不启用，避免普通构建依赖本机 Codex 安装。
     */
    @Test
    fun `codex cli reads isolated preview through production runner`() {
        assumeTrue(acceptanceEnabled("AI_SYNC_MCP_ACCEPTANCE_CODEX_PREVIEW"), "未启用本机 Codex 预览验收")
        val configuredRoot = System.getenv("AI_SYNC_MCP_ACCEPTANCE_CODEX_PREVIEW_ROOT").orEmpty()
        val serverName = System.getenv("AI_SYNC_MCP_ACCEPTANCE_CODEX_PREVIEW_SERVER").orEmpty()
        assumeTrue(configuredRoot.isNotBlank(), "未提供 Codex 隔离预览目录")
        assumeTrue(serverName.isNotBlank(), "未提供 Codex 隔离预览 Server 名")
        val previewRoot = Path.of(configuredRoot).toAbsolutePath().normalize()
        require(Files.isRegularFile(previewRoot.resolve(".codex").resolve("config.toml"))) {
            "Codex 隔离预览配置不存在"
        }
        System.getenv("AI_SYNC_MCP_ACCEPTANCE_CODEX_EXPECTED_COMMAND")
            ?.takeIf(String::isNotBlank)
            ?.let { expectedCommandFragment ->
                val resolvedCommand = PlatformMcpCliCommandResolver.resolve(codexExecutable(), listOf("mcp", "list"))
                assertTrue(
                    resolvedCommand.joinToString(" ").contains(expectedCommandFragment, ignoreCase = true),
                    "实际解析命令不是预期入口：${resolvedCommand.joinToString(" ")}",
                )
            }

        val result = McpToolValidationService(codexExecutable = codexExecutable())
            .validatePreview(ToolType.CODEX, previewRoot, serverName)

        assertEquals(McpToolValidationStatus.VALID, result.status, result.diagnosticLog ?: result.message)
    }

    /** 根据类路径资源解析真实目录；资源缺失属于测试工程错误并立即失败。 */
    private fun fixture(resource: String): Path {
        val url = requireNotNull(javaClass.classLoader.getResource(resource)) { "验收夹具不存在：$resource" }
        return url.toURI().toPath()
    }

    /** 仅将明确的 true 视为授权，避免任意非空环境变量意外启动外部 CLI。 */
    private fun acceptanceEnabled(environmentName: String): Boolean =
        System.getenv(environmentName)?.equals("true", ignoreCase = true) == true

    /** 返回显式隔离入口或默认逻辑名；空环境变量不能覆盖默认值。 */
    private fun codexExecutable(): String =
        System.getenv("AI_SYNC_MCP_ACCEPTANCE_CODEX_EXECUTABLE")?.takeIf { it.isNotBlank() } ?: "codex"
}
