package com.ttxp.aisync.infrastructure

import java.io.File
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * 把 MCP 工具的逻辑入口名解析为 [ProcessBuilder] 可以直接启动的参数数组。
 *
 * Unix 系统通常可以直接启动无扩展名可执行文件；Windows 上 Cursor 当前通过 `agent.cmd`
 * 暴露入口，而 `ProcessBuilder` 不会像 PowerShell 那样自动解释批处理文件。因此 Windows
 * 包装器必须显式交给 `cmd.exe`。解析器只接受调用方提供的固定子命令参数，禁止把 Server 名、
 * 配置正文或其它用户输入作为批处理命令参数，从而把 shell 解释范围限制在受控的启动包装器内。
 */
fun interface McpCliCommandResolver {
    /**
     * 解析可执行入口和固定参数。
     *
     * @param executable 工具入口名或绝对路径，例如 `codex`、`agent`、`agent.cmd`。
     * @param fixedArguments 由应用代码定义的固定参数；仅允许字母、数字、点、下划线和连字符。
     * @return 可直接传给 [ProcessBuilder] 的非空参数数组。
     * @throws IllegalArgumentException 当入口为空或参数包含 shell 元字符时抛出。
     */
    fun resolve(executable: String, fixedArguments: List<String>): List<String>
}

/**
 * 当前操作系统的 MCP CLI 命令解析实现。
 *
 * Windows 首先尊重调用方提供的显式路径，其次使用 PATH 中用户在终端实际调用的 CLI，最后才
 * 回退 Codex Desktop 内置入口。单个 PATH 目录内仍优先原生 `.exe/.com`，随后考虑 `.cmd/.bat`；
 * 批处理参数由白名单约束，避免进入不受控 shell 文本。
 */
object PlatformMcpCliCommandResolver : McpCliCommandResolver {
    private val safeFixedArgument = Regex("^[A-Za-z0-9._-]+$")

    /** {@inheritDoc} */
    override fun resolve(executable: String, fixedArguments: List<String>): List<String> {
        require(executable.isNotBlank()) { "CLI 入口不能为空" }
        require(fixedArguments.all { safeFixedArgument.matches(it) }) {
            "CLI 固定参数包含不允许的字符"
        }
        if (!isWindows()) {
            val resolvedEntrypoint = resolveNonWindowsExecutable(executable)
            val npmNative = resolvedEntrypoint
                ?.takeIf { isCodexEntrypoint(executable) }
                ?.let { entrypoint -> codexNpmNativeCandidates(entrypoint).firstOrNull() }
            return listOf(npmNative?.toString() ?: resolvedEntrypoint?.toString() ?: executable) + fixedArguments
        }

        var resolved = resolveWindowsExecutable(executable) ?: executable
        if (isCodexEntrypoint(executable)) {
            val npmNative = safePath(resolved)?.let { entrypoint ->
                codexNpmNativeCandidates(entrypoint).firstOrNull()
            }
            if (npmNative != null) resolved = npmNative.toString()
        }
        if (isCursorAgentEntrypoint(executable)) {
            val directCommand = safePath(resolved)?.let(::cursorAgentDirectCommand)
            if (directCommand != null) return directCommand + fixedArguments
        }
        val extension = runCatching { Path.of(resolved).fileName.toString().substringAfterLast('.', "") }
            .getOrDefault("")
            .lowercase()
        if (extension != "cmd" && extension != "bat") {
            return listOf(resolved) + fixedArguments
        }

        val commandInterpreter = System.getenv("ComSpec")
            ?.takeIf { it.isNotBlank() }
            ?: Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "cmd.exe").toString()
        // `/d` 禁用 AutoRun，`/s` 固定引号解析；命令文本只包含已解析的包装器路径和白名单参数。
        val commandText = "\"\"$resolved\" ${fixedArguments.joinToString(" ")}\""
        return listOf(commandInterpreter, "/d", "/s", "/c", commandText)
    }

    /** Windows 判断集中在一处，避免调用方各自维护大小写和名称差异。 */
    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    /** 逻辑名和显式 npm shim 路径都按文件主名识别为 Codex 入口。 */
    private fun isCodexEntrypoint(executable: String): Boolean =
        safePath(executable)?.fileName?.toString()
            ?.substringBeforeLast('.')
            ?.equals("codex", ignoreCase = true) == true

    /** Cursor 官方同时发布 `agent` 与 `cursor-agent` 两个等价入口，两者共用相同安装布局。 */
    private fun isCursorAgentEntrypoint(executable: String): Boolean =
        safePath(executable)?.fileName?.toString()
            ?.substringBeforeLast('.')
            ?.lowercase() in setOf("agent", "cursor-agent")

    /**
     * 在非 Windows 平台解析显式路径或 PATH 入口。
     *
     * 只接受普通且可执行文件；找不到时保留逻辑名交给 ProcessBuilder 报告标准启动错误。解析结果还会
     * 用于定位 npm 安装包内的原生 Codex，避免 shell/Node 包装层影响非交互检查。
     */
    private fun resolveNonWindowsExecutable(executable: String): Path? {
        val direct = safePath(executable)
        if (
            direct != null &&
            (direct.isAbsolute || direct.parent != null) &&
            Files.isRegularFile(direct) &&
            Files.isExecutable(direct)
        ) {
            return direct.toAbsolutePath().normalize()
        }
        return System.getenv("PATH").orEmpty()
            .split(File.pathSeparatorChar)
            .asSequence()
            .filter(String::isNotBlank)
            .mapNotNull(::safePath)
            .map { directory -> directory.resolve(executable).normalize() }
            .firstOrNull { candidate -> Files.isRegularFile(candidate) && Files.isExecutable(candidate) }
            ?.toAbsolutePath()
            ?.normalize()
    }

    /**
     * 从显式路径或 PATH 中寻找 Windows 可启动文件。
     *
     * 对无扩展名入口主动尝试原生和脚本扩展名；找不到时保留原入口，让 ProcessBuilder 产生标准
     * IOException，随后由验证服务统一转换为 CLI_UNAVAILABLE。
     */
    private fun resolveWindowsExecutable(executable: String): String? {
        val direct = safePath(executable)
        if (direct != null && (direct.isAbsolute || direct.parent != null) && Files.isRegularFile(direct)) {
            return direct.toAbsolutePath().normalize().toString()
        }
        windowsPathCliCandidates(executable, System.getenv("PATH")).firstOrNull()?.let {
            return it.toString()
        }
        windowsKnownInstallCandidates(executable).firstOrNull { Files.isRegularFile(it) }?.let {
            return it.toAbsolutePath().normalize().toString()
        }
        return null
    }

    /**
     * 返回 Codex 桌面版已知 CLI 候选，按“宿主明确入口 → 最新版本目录 → 旧兼容入口”排序。
     *
     * Codex 桌面版升级时会把当前 CLI 放在 `bin/<version-id>/codex.exe`，而 `bin/codex.exe` 可能是
     * 较早安装遗留的兼容副本。若旧副本优先，它可能无法解析新版 `~/.codex/config.toml`，导致只读
     * `mcp list` 被误报为 Server 验证失败。因此不能继续固定优先根目录文件。
     */
    private fun windowsKnownInstallCandidates(executable: String): List<Path> {
        if (!executable.equals("codex", ignoreCase = true)) return emptyList()
        val localAppData = System.getenv("LOCALAPPDATA")
            ?.takeIf { it.isNotBlank() }
            ?.let(::safePath)
            ?: safePath(System.getProperty("user.home"))?.resolve("AppData")?.resolve("Local")
            ?: return emptyList()
        return codexDesktopCliCandidates(
            localAppData = localAppData,
            advertisedCliPath = System.getenv("CODEX_CLI_PATH"),
        )
    }

    /** 非法路径属于“候选不存在”，不允许破坏后续 PATH 搜索。 */
    private fun safePath(value: String): Path? = try {
        Path.of(value)
    } catch (_: InvalidPathException) {
        null
    }
}

/**
 * 按 Windows PATH 顺序枚举指定 CLI 的可启动文件。
 *
 * @param executable 不含 shell 参数的逻辑入口名或带扩展名文件名。
 * @param pathValue Windows 分号分隔 PATH；测试可传入完全隔离的目录串。
 * @return 已存在的规范化绝对文件，先保持 PATH 目录顺序，再按 `.exe/.com/.cmd/.bat` 排序。
 *
 * 该函数不执行文件，也不解析 PowerShell `.ps1`；`.cmd/.bat` 会由上层使用固定 `cmd.exe` 包装。
 * 无效 PATH 片段只跳过，不能阻断后续目录和 Codex Desktop 兜底。
 */
internal fun windowsPathCliCandidates(executable: String, pathValue: String?): List<Path> {
    val hasExtension = safeCandidatePath(executable)?.fileName?.toString()?.contains('.') == true
    val fileNames = if (hasExtension) {
        listOf(executable)
    } else {
        listOf("$executable.exe", "$executable.com", "$executable.cmd", "$executable.bat")
    }
    return pathValue.orEmpty()
        .split(';')
        .asSequence()
        .filter(String::isNotBlank)
        .mapNotNull(::safeCandidatePath)
        .flatMap { directory -> fileNames.asSequence().map { fileName -> directory.resolve(fileName).normalize() } }
        .filter { candidate -> Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) }
        .map { candidate -> candidate.toAbsolutePath().normalize() }
        .distinct()
        .toList()
}

/**
 * 将 Windows Cursor Agent 包装入口解析为同版本的 Node 运行时和 JavaScript 主文件。
 *
 * Cursor 的标准 `agent.cmd` 会依次启动 `cmd.exe`、Windows PowerShell，再由 PowerShell 启动安装
 * 目录中的 `node.exe index.js`。部分版本在非交互 `mcp list` 退出阶段会随机触发 libuv
 * `UV_HANDLE_CLOSING` 断言，使已经成功列出 Server 的命令仍返回异常退出码。直接启动官方安装包
 * 内同版本的 Node 和入口文件，可以移除两层包装及其额外管道句柄，同时不改变 CLI 参数、工作目录、
 * 配置发现或认证环境语义。
 *
 * @param entrypoint PATH 或调用方显式指定的 `agent.cmd`、`cursor-agent.cmd`；只使用其父目录定位文件。
 * @return `[node.exe, index.js]`；标准布局无法被完整证明时返回 null，由调用方继续使用原包装器。
 *
 * 函数只接受真实普通文件，不跟随目录符号链接。优先支持安装根直接包含运行时的布局；版本化布局
 * 则按版本日期降序选择首个同时包含两个文件的目录。版本名之外的目录一律忽略，避免猜测执行用户
 * 投放的脚本。该函数不启动进程，也不读取配置或密钥。
 */
internal fun cursorAgentDirectCommand(entrypoint: Path): List<String>? {
    val normalizedEntrypoint = entrypoint.toAbsolutePath().normalize()
    if (!Files.isRegularFile(normalizedEntrypoint, LinkOption.NOFOLLOW_LINKS)) return null
    val installRoot = normalizedEntrypoint.parent ?: return null

    fun commandFrom(directory: Path): List<String>? {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) return null
        val node = directory.resolve("node.exe")
        val index = directory.resolve("index.js")
        if (
            !Files.isRegularFile(node, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS)
        ) {
            return null
        }
        return listOf(node, index).map { it.toAbsolutePath().normalize().toString() }
    }

    commandFrom(installRoot)?.let { return it }
    val versionsRoot = installRoot.resolve("versions")
    if (!Files.isDirectory(versionsRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(versionsRoot)) return null
    val versionPattern = Regex("^(\\d{4})\\.(\\d{1,2})\\.(\\d{1,2})-([a-f0-9]+)$", RegexOption.IGNORE_CASE)
    return runCatching {
        Files.list(versionsRoot).use { children ->
            children
                .filter { child ->
                    Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isSymbolicLink(child) &&
                        versionPattern.matches(child.fileName.toString())
                }
                .sorted { left, right ->
                    val leftMatch = requireNotNull(versionPattern.matchEntire(left.fileName.toString()))
                    val rightMatch = requireNotNull(versionPattern.matchEntire(right.fileName.toString()))
                    val leftDate = leftMatch.groupValues.drop(1).take(3).joinToString("") { it.padStart(2, '0') }
                    val rightDate = rightMatch.groupValues.drop(1).take(3).joinToString("") { it.padStart(2, '0') }
                    rightDate.compareTo(leftDate)
                }
                .toList()
                .asSequence()
                .mapNotNull(::commandFrom)
                .firstOrNull()
        }
    }.getOrNull()
}

/**
 * 枚举官方 npm Codex 包中与当前平台匹配的原生可执行文件。
 *
 * @param entrypoint PATH 命中的 `codex.cmd`、Unix shim/symlink 或包内 `codex.js`。
 * @param osName JVM 操作系统名；生产使用当前系统，测试可覆盖 Windows/macOS/Linux。
 * @param osArch JVM 架构名；支持 x64/amd64 与 arm64/aarch64。
 * @return 已存在的原生二进制，按“可选依赖嵌套安装 → 同级安装 → 包内 vendor”排序。
 *
 * 官方 npm 入口最终也会启动这些原生文件。直接执行原生文件可以移除 Windows
 * `cmd.exe → node.exe → codex.exe` 以及 Unix shell/Node 两层包装，减少控制台、信号和宿主环境
 * 差异；包布局未知或文件缺失时返回空列表，上层继续使用标准 shim，不猜测其它路径。
 */
internal fun codexNpmNativeCandidates(
    entrypoint: Path,
    osName: String = System.getProperty("os.name"),
    osArch: String = System.getProperty("os.arch"),
): List<Path> {
    val target = codexNpmTarget(osName, osArch) ?: return emptyList()
    val lexicalEntrypoint = entrypoint.toAbsolutePath().normalize()
    val realEntrypoint = runCatching { lexicalEntrypoint.toRealPath() }.getOrNull()
    val packageRoots = buildList {
        lexicalEntrypoint.parent?.let { shimDirectory ->
            add(shimDirectory.resolve("node_modules").resolve("@openai").resolve("codex"))
        }
        listOfNotNull(lexicalEntrypoint, realEntrypoint).forEach { candidate ->
            if (candidate.fileName.toString().equals("codex.js", ignoreCase = true)) {
                candidate.parent?.parent?.let(::add)
            }
        }
    }.map { root -> root.toAbsolutePath().normalize() }.distinct()
    val executableName = if (target.windows) "codex.exe" else "codex"
    return packageRoots
        .flatMap { packageRoot ->
            val vendorPackages = listOfNotNull(
                packageRoot.resolve("node_modules").resolve("@openai").resolve(target.packageDirectoryName),
                packageRoot.parent?.resolve(target.packageDirectoryName),
                packageRoot,
            )
            vendorPackages.map { vendorPackage ->
                vendorPackage.resolve("vendor").resolve(target.triple).resolve("bin").resolve(executableName)
            }
        }
        .map { candidate -> candidate.toAbsolutePath().normalize() }
        .distinct()
        .filter { candidate -> Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) }
}

/** 官方 npm 平台包和 vendor target 的稳定映射。 */
private data class CodexNpmTarget(
    val packageDirectoryName: String,
    val triple: String,
    val windows: Boolean,
)

/** 将 JVM 平台名称规范化为官方 npm Codex 当前发布的六种 target；未知组合明确降级到 shim。 */
private fun codexNpmTarget(osName: String, osArch: String): CodexNpmTarget? {
    val arch = when (osArch.lowercase()) {
        "amd64", "x86_64", "x64" -> "x64"
        "aarch64", "arm64" -> "arm64"
        else -> return null
    }
    return when {
        osName.startsWith("Windows", ignoreCase = true) -> {
            val triple = if (arch == "x64") "x86_64-pc-windows-msvc" else "aarch64-pc-windows-msvc"
            CodexNpmTarget("codex-win32-$arch", triple, windows = true)
        }
        osName.startsWith("Mac", ignoreCase = true) || osName.startsWith("Darwin", ignoreCase = true) -> {
            val triple = if (arch == "x64") "x86_64-apple-darwin" else "aarch64-apple-darwin"
            CodexNpmTarget("codex-darwin-$arch", triple, windows = false)
        }
        osName.startsWith("Linux", ignoreCase = true) -> {
            val triple = if (arch == "x64") "x86_64-unknown-linux-musl" else "aarch64-unknown-linux-musl"
            CodexNpmTarget("codex-linux-$arch", triple, windows = false)
        }
        else -> null
    }
}

/**
 * 枚举 Codex 桌面版 CLI 候选，并避免旧根目录副本覆盖当前版本。
 *
 * 该函数独立接收目录和宿主声明路径，便于用临时目录验证升级布局，不依赖测试修改进程环境变量。
 * 目录枚举不跟随符号链接；单个版本目录损坏或不可读时跳过该目录，不阻断 PATH 后续兜底。
 *
 * @param localAppData Windows LocalAppData 根目录。
 * @param advertisedCliPath Codex 宿主通过 `CODEX_CLI_PATH` 明确提供的入口；空白表示未提供。
 * @return 已规范化并按优先级去重的候选路径；函数不启动任何进程。
 */
internal fun codexDesktopCliCandidates(
    localAppData: Path,
    advertisedCliPath: String?,
): List<Path> {
    val binRoot = localAppData.toAbsolutePath().normalize()
        .resolve("OpenAI")
        .resolve("Codex")
        .resolve("bin")
    val advertised = advertisedCliPath
        ?.takeIf(String::isNotBlank)
        ?.let(::safeCandidatePath)
        ?.takeIf { candidate -> Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) }
    val versioned = runCatching {
        if (!Files.isDirectory(binRoot, LinkOption.NOFOLLOW_LINKS)) {
            emptyList()
        } else {
            Files.list(binRoot).use { children ->
                children
                    .filter { child ->
                        Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS) &&
                            !Files.isSymbolicLink(child)
                    }
                    .map { directory -> directory.resolve("codex.exe") }
                    .filter { candidate -> Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) }
                    .sorted { left, right ->
                        val leftModified = Files.getLastModifiedTime(left, LinkOption.NOFOLLOW_LINKS).toMillis()
                        val rightModified = Files.getLastModifiedTime(right, LinkOption.NOFOLLOW_LINKS).toMillis()
                        rightModified.compareTo(leftModified)
                    }
                    .toList()
            }
        }
    }.getOrDefault(emptyList())
    val legacy = binRoot.resolve("codex.exe")
        .takeIf { candidate -> Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) }
    return listOfNotNull(advertised)
        .plus(versioned)
        .plus(listOfNotNull(legacy))
        .map { candidate -> candidate.toAbsolutePath().normalize() }
        .distinct()
}

/** 非法的宿主声明路径视为未提供，由版本目录和 PATH 继续兜底。 */
private fun safeCandidatePath(value: String): Path? = try {
    Path.of(value)
} catch (_: InvalidPathException) {
    null
}
