package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证 CLI 命令解析边界不会把动态业务文本带入外部命令。 */
class McpCliCommandResolverTest {
    /** 固定参数白名单拒绝空格和 shell 元字符，防止调用方误传 Server 名或拼接命令。 */
    @Test
    fun `rejects dynamic or shell-sensitive command arguments`() {
        assertFailsWith<IllegalArgumentException> {
            PlatformMcpCliCommandResolver.resolve("agent", listOf("mcp", "list & whoami"))
        }
    }

    /** 非 Windows 环境保持入口和参数边界；Windows 实机解析则仍必须只包含固定子命令。 */
    @Test
    fun `resolves only the fixed mcp list command`() {
        val command = PlatformMcpCliCommandResolver.resolve("agent", listOf("mcp", "list"))

        assertTrue(command.isNotEmpty())
        assertTrue(command.joinToString(" ").contains("mcp list"))
        assertTrue(command.none { it.contains("server-from-user") })
        if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
            assertEquals(listOf("agent", "mcp", "list"), command)
        }
    }

    /**
     * 场景：PATH 第一目录提供用户稳定版 `codex.cmd`，后续目录提供另一个 `codex.exe`。
     * 预期：解析保持 PATH 目录优先级，先返回用户终端会命中的 cmd；同一目录存在多种扩展名时仍按
     * exe、com、cmd、bat 排序。该测试只创建空文件，不启动命令解释器或 Codex。
     */
    @Test
    fun `keeps windows path directory priority for user selected codex cli`() {
        val temp = Files.createTempDirectory("codex-path-candidate-order-test")
        try {
            val userBin = Files.createDirectories(temp.resolve("user-bin"))
            val desktopLikeBin = Files.createDirectories(temp.resolve("desktop-like-bin"))
            val userCmd = Files.createFile(userBin.resolve("codex.cmd"))
            val laterExe = Files.createFile(desktopLikeBin.resolve("codex.exe"))

            assertEquals(
                listOf(userCmd, laterExe).map { it.toAbsolutePath().normalize() },
                windowsPathCliCandidates("codex", "${userBin};${desktopLikeBin}"),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Windows Cursor Agent 使用官方版本化目录，包装入口位于安装根，运行时位于 versions 下。
     * 预期：选择日期最新且文件完整的版本，直接返回 Node 与 index.js，避免 cmd 和 PowerShell 包装层
     * 在 `mcp list` 退出阶段随机触发 libuv 句柄断言。
     */
    @Test
    fun `resolves direct cursor agent runtime from newest complete version`() {
        val temp = Files.createTempDirectory("cursor-agent-direct-command-test")
        try {
            val entrypoint = Files.createFile(temp.resolve("agent.cmd"))
            val older = Files.createDirectories(temp.resolve("versions/2026.4.9-aaaa"))
            val incompleteNewest = Files.createDirectories(temp.resolve("versions/2026.05.10-bbbb"))
            val expected = Files.createDirectories(temp.resolve("versions/2026.05.02-cccc"))
            Files.createFile(older.resolve("node.exe"))
            Files.createFile(older.resolve("index.js"))
            Files.createFile(incompleteNewest.resolve("node.exe"))
            Files.createFile(expected.resolve("node.exe"))
            Files.createFile(expected.resolve("index.js"))

            assertEquals(
                listOf(expected.resolve("node.exe"), expected.resolve("index.js"))
                    .map { it.toAbsolutePath().normalize().toString() },
                cursorAgentDirectCommand(entrypoint),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：部分 Cursor Agent 安装包把 node.exe 与 index.js 直接放在包装入口同目录，不使用 versions。
     * 预期：优先采用这组同目录文件；该布局判断只依赖官方文件关系，不依赖用户名、盘符或 CPU 架构。
     */
    @Test
    fun `resolves direct cursor agent runtime from flat installation layout`() {
        val temp = Files.createTempDirectory("cursor-agent-flat-command-test")
        try {
            val entrypoint = Files.createFile(temp.resolve("cursor-agent.cmd"))
            val node = Files.createFile(temp.resolve("node.exe"))
            val index = Files.createFile(temp.resolve("index.js"))

            assertEquals(
                listOf(node, index).map { it.toAbsolutePath().normalize().toString() },
                cursorAgentDirectCommand(entrypoint),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 非官方或不完整布局不能被猜测执行，必须返回 null 让解析器保留既有包装器回退。 */
    @Test
    fun `keeps cursor wrapper fallback when direct runtime layout is incomplete`() {
        val temp = Files.createTempDirectory("cursor-agent-wrapper-fallback-test")
        try {
            val entrypoint = Files.createFile(temp.resolve("cursor-agent.cmd"))
            val version = Files.createDirectories(temp.resolve("versions/not-a-supported-version"))
            Files.createFile(version.resolve("node.exe"))
            Files.createFile(version.resolve("index.js"))

            assertEquals(null, cursorAgentDirectCommand(entrypoint))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Windows x64 的全局 npm shim 旁存在官方嵌套可选依赖。
     * 预期：直接定位 `codex-win32-x64` 内原生 exe，避免运行 cmd 和 Node 包装层。
     */
    @Test
    fun `resolves native codex from windows npm layout`() {
        val temp = Files.createTempDirectory("codex-windows-npm-native-test")
        try {
            val shim = Files.createFile(temp.resolve("codex.cmd"))
            val native = temp.resolve(
                "node_modules/@openai/codex/node_modules/@openai/codex-win32-x64/" +
                    "vendor/x86_64-pc-windows-msvc/bin/codex.exe",
            )
            Files.createDirectories(native.parent)
            Files.createFile(native)

            assertEquals(
                listOf(native.toAbsolutePath().normalize()),
                codexNpmNativeCandidates(shim, osName = "Windows 11", osArch = "amd64"),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：macOS arm64 npm 包把平台可选依赖安装在 `@openai/codex` 同级。
     * 预期：按 Darwin arm64 target 找到无扩展名原生文件，不依赖当前测试机操作系统。
     */
    @Test
    fun `resolves native codex from macos arm npm layout`() {
        val temp = Files.createTempDirectory("codex-macos-npm-native-test")
        try {
            val shim = Files.createFile(temp.resolve("codex"))
            val native = temp.resolve(
                "node_modules/@openai/codex-darwin-arm64/vendor/aarch64-apple-darwin/bin/codex",
            )
            Files.createDirectories(native.parent)
            Files.createFile(native)

            assertEquals(
                listOf(native.toAbsolutePath().normalize()),
                codexNpmNativeCandidates(shim, osName = "Mac OS X", osArch = "aarch64"),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Linux x64 的旧 npm 包把 vendor 直接放在 `@openai/codex` 包内。
     * 预期：仍能定位 musl target；未知架构则返回空列表并由上层安全降级到标准 shim。
     */
    @Test
    fun `resolves native codex from linux bundled vendor and rejects unknown architecture`() {
        val temp = Files.createTempDirectory("codex-linux-npm-native-test")
        try {
            val shim = Files.createFile(temp.resolve("codex"))
            val native = temp.resolve(
                "node_modules/@openai/codex/vendor/x86_64-unknown-linux-musl/bin/codex",
            )
            Files.createDirectories(native.parent)
            Files.createFile(native)

            assertEquals(
                listOf(native.toAbsolutePath().normalize()),
                codexNpmNativeCandidates(shim, osName = "Linux", osArch = "x86_64"),
            )
            assertTrue(codexNpmNativeCandidates(shim, osName = "Linux", osArch = "riscv64").isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Codex 桌面版目录同时保留旧的 `bin/codex.exe` 和两个版本目录，宿主还可明确声明入口。
     *
     * 预期：宿主声明始终第一，版本目录按文件更新时间从新到旧，根目录旧副本最后；这样新版配置
     * 不会再被旧 CLI 抢先解析。测试只创建普通空文件，不启动任何真实 Codex 进程。
     */
    @Test
    fun `prefers advertised and newest versioned codex desktop cli over legacy root copy`() {
        val temp = Files.createTempDirectory("codex-cli-candidate-order-test")
        try {
            val bin = Files.createDirectories(temp.resolve("OpenAI/Codex/bin"))
            val legacy = Files.createFile(bin.resolve("codex.exe"))
            val older = Files.createDirectories(bin.resolve("older")).resolve("codex.exe")
            val newer = Files.createDirectories(bin.resolve("newer")).resolve("codex.exe")
            val advertised = Files.createDirectories(temp.resolve("host")).resolve("codex.exe")
            Files.createFile(older)
            Files.createFile(newer)
            Files.createFile(advertised)
            Files.setLastModifiedTime(older, FileTime.fromMillis(1_000))
            Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000))

            val candidates = codexDesktopCliCandidates(temp, advertised.toString())

            assertEquals(
                listOf(advertised, newer, older, legacy).map { it.toAbsolutePath().normalize() },
                candidates,
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：宿主声明路径无效且 Codex 桌面版只有旧根目录副本。
     *
     * 预期：无效声明被忽略，旧入口仍作为最后兼容兜底，避免没有版本目录的老安装完全不可用。
     */
    @Test
    fun `keeps legacy codex cli as fallback when no versioned candidate exists`() {
        val temp = Files.createTempDirectory("codex-cli-legacy-fallback-test")
        try {
            val legacy = Files.createDirectories(temp.resolve("OpenAI/Codex/bin")).resolve("codex.exe")
            Files.createFile(legacy)

            assertEquals(
                listOf(legacy.toAbsolutePath().normalize()),
                codexDesktopCliCandidates(temp, "\u0000-invalid-path"),
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
