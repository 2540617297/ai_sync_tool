package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** 把 AI 工具类型和应用生成的参数数组解析为可由 [ProcessBuilder] 启动的命令。 */
fun interface AiCliCommandResolver {
    /**
     * @param tool 目标 CLI。
     * @param arguments 全部由应用生成的参数；不得包含用户输入的命令文本、换行或 NUL。
     * @return ProcessBuilder 参数数组；找不到入口时仍返回逻辑名称，由启动异常统一报告未安装。
     */
    fun resolve(tool: ToolType, arguments: List<String>): List<String>
}

/**
 * 当前平台的 AI CLI 入口解析器。
 *
 * Windows 上 Cursor/Claude 常由 `.cmd` 包装器提供。只有已经从 PATH/已知安装目录解析出的包装器
 * 和应用生成参数才允许进入 `cmd.exe`；参数包含 `%`、`!`、引号或控制字符时拒绝启动，防止环境变量
 * 展开或命令拼接。项目源码和 AI 提示通过 stdin 传递，不进入命令行。
 */
object PlatformAiCliCommandResolver : AiCliCommandResolver {
    override fun resolve(tool: ToolType, arguments: List<String>): List<String> {
        require(arguments.none { argument -> argument.any { it == '\u0000' || it == '\r' || it == '\n' } }) {
            "AI CLI 参数不能包含控制字符"
        }
        val logicalName = when (tool) {
            ToolType.CODEX -> "codex"
            ToolType.CURSOR -> "cursor-agent"
            ToolType.CLAUDE -> "claude"
        }
        if (!isWindows()) return listOf(logicalName) + arguments
        val resolved = explicitOverride(tool)?.toString()
            ?: resolveWindowsExecutable(logicalName)
            ?: logicalName
        val extension = safePath(resolved)?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (extension !in setOf("cmd", "bat")) return listOf(resolved) + arguments

        require((listOf(resolved) + arguments).none { value -> value.any { it == '%' || it == '!' || it == '"' } }) {
            "Windows CLI 包装器路径或参数包含不安全字符，无法受控启动"
        }
        val commandInterpreter = System.getenv("ComSpec")?.takeIf(String::isNotBlank)
            ?: Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "cmd.exe").toString()
        val commandText = "\"\"$resolved\" ${arguments.joinToString(" ") { argument -> "\"$argument\"" }}\""
        return listOf(commandInterpreter, "/d", "/s", "/c", commandText)
    }

    /**
     * 从 PATH 和 Codex 桌面已知目录寻找真实入口；不启动 shell 执行 `where`。
     *
     * PATH 必须优先于兜底目录。否则用户已经升级或自行安装的新 CLI 仍可能被桌面应用遗留的旧
     * shim 抢占，最终表现为“当前模型要求更高版本”。
     */
    private fun resolveWindowsExecutable(executable: String): String? {
        val pathEntries = System.getenv("PATH").orEmpty().split(';').filter(String::isNotBlank)
        val candidates = listOf("$executable.exe", "$executable.com", "$executable.cmd", "$executable.bat")
        pathEntries.forEach { directory ->
            val base = safePath(directory) ?: return@forEach
            candidates.forEach { candidate ->
                val path = base.resolve(candidate).normalize()
                if (Files.isRegularFile(path)) return path.toAbsolutePath().toString()
            }
        }
        knownCandidates(executable).firstOrNull(Files::isRegularFile)?.let { return it.toAbsolutePath().normalize().toString() }
        return null
    }

    /**
     * 返回用户或部署脚本显式指定的 CLI 普通文件。
     *
     * JVM 属性用于桌面启动参数和自动化测试，环境变量用于安装包/企业部署。目标必须是绝对普通
     * 文件且不能是符号链接，避免相对工作目录或链接在授权后把实际执行入口切换到其它位置。
     */
    private fun explicitOverride(tool: ToolType): Path? {
        val suffix = when (tool) {
            ToolType.CODEX -> "codex"
            ToolType.CURSOR -> "cursor"
            ToolType.CLAUDE -> "claude"
        }
        val configured = System.getProperty("ai.sync.cli.$suffix.path")
            ?.takeIf(String::isNotBlank)
            ?: System.getenv("AI_SYNC_${suffix.uppercase()}_CLI")?.takeIf(String::isNotBlank)
            ?: return null
        val path = safePath(configured)?.toAbsolutePath()?.normalize()
            ?: throw IllegalArgumentException("${tool.displayName} CLI 显式路径格式无效")
        require(path.isAbsolute && Files.isRegularFile(path) && !Files.isSymbolicLink(path)) {
            "${tool.displayName} CLI 显式路径不是可执行普通文件：$path"
        }
        return path
    }

    private fun knownCandidates(executable: String): List<Path> {
        val userHome = safePath(System.getProperty("user.home")) ?: return emptyList()
        val localAppData = safePath(System.getenv("LOCALAPPDATA").orEmpty())
            ?: userHome.resolve("AppData").resolve("Local")
        return when (executable) {
            "codex" -> listOf(localAppData.resolve("OpenAI/Codex/bin/codex.exe"))
            else -> emptyList()
        }
    }

    private fun safePath(value: String): Path? = try {
        if (value.isBlank()) null else Path.of(value)
    } catch (_: InvalidPathException) {
        null
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
}
