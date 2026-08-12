package com.ttxp.aisync.infrastructure

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * 验证生产外部命令执行器的进程生命周期约束。
 *
 * 测试只启动操作系统自带、不会访问网络或用户配置的固定命令；工作目录位于独立临时目录，结束后
 * 立即删除。这里重点覆盖 stdout 并发排空之外容易被忽略的 stdin EOF 行为。
 */
class SafeCommandRunnerTest {
    /**
     * 场景：GUI 宿主环境包含 Node 调试参数、Electron 标志、PATH、认证变量和普通业务变量。
     * 预期：只继承启动/登录白名单，剔除可能让 `codex.cmd` 等待调试器的宿主参数；当前 MCP 明确
     * 请求的业务变量仍通过 overrides 注入，并覆盖继承的同名认证值。
     */
    @Test
    fun `isolated environment removes host node and electron flags`() {
        val isolated = isolateSafeCommandEnvironment(
            inherited = mapOf(
                "PATH" to "D:\\nodejs",
                "NODE_OPTIONS" to "--inspect-brk",
                "NODE_PATH" to "D:\\host-modules",
                "ELECTRON_RUN_AS_NODE" to "1",
                "OPENAI_API_KEY" to "inherited-login",
                "OPENAI_CODEX_APP_SERVER_PIPE" to "\\\\.\\pipe\\host-control",
                "FLUX_MCP_TOKEN" to "unrequested-host-value",
                "UNRELATED_BUSINESS_KEY" to "must-not-inherit",
            ),
            overrides = mapOf(
                "CODEX_HOME" to "D:\\isolated-codex",
                "FLUX_MCP_TOKEN" to "current-preview-value",
            ),
        )

        assertEquals("D:\\nodejs", isolated["PATH"])
        assertEquals("inherited-login", isolated["OPENAI_API_KEY"])
        assertEquals("D:\\isolated-codex", isolated["CODEX_HOME"])
        assertEquals("current-preview-value", isolated["FLUX_MCP_TOKEN"])
        assertFalse(isolated.containsKey("NODE_OPTIONS"))
        assertFalse(isolated.containsKey("NODE_PATH"))
        assertFalse(isolated.containsKey("ELECTRON_RUN_AS_NODE"))
        assertFalse(isolated.containsKey("OPENAI_CODEX_APP_SERVER_PIPE"))
        assertFalse(isolated.containsKey("UNRELATED_BUSINESS_KEY"))
    }

    /**
     * 场景：子进程持续读取标准输入，直到收到 EOF 才退出。
     * 预期：执行器启动非交互命令后立即关闭 stdin，进程应在 3 秒内以退出码 0 结束，而不是等待
     * 外层超时。Windows 使用系统 `more`，其它平台使用系统 `cat`，两者都不读取文件或网络。
     */
    @Test
    fun `non interactive runner closes child stdin`() {
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val command = if (windows) {
            listOf("cmd.exe", "/d", "/s", "/c", "more > nul")
        } else {
            listOf("sh", "-c", "cat >/dev/null")
        }
        assumeTrue(command.isNotEmpty(), "当前平台没有可用的固定 EOF 测试命令")
        val workingDirectory = Files.createTempDirectory("safe-command-stdin-eof-test-")
        try {
            val result = ProcessBuilderSafeCommandRunner.run(
                command = command,
                workingDirectory = workingDirectory,
                timeout = Duration.ofSeconds(3),
            )

            assertEquals(0, result.exitCode)
        } finally {
            workingDirectory.toFile().deleteRecursively()
        }
    }
}
