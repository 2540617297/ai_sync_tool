package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpEnvFileImportPlan
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.McpEnvFileVariable
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * 读取 Cursor `envFile` 并按用户逐项选择转换为跨工具统一模型。
 *
 * dotenv 实际值只存在于短生命周期 [McpEnvFileImportPlan]。只有用户选择“值”时才进入 Literal 和 Hash；
 * 选择“环境变量”时返回待写入项并在中央模型中生成 SecretRef；只要存在“忽略”项，就保留原始
 * `envFile` 声明，使中央编辑器仍能展示 Cursor 来源路径。转换器本身不修改系统环境变量，也不写项目文件。
 */
class McpEnvFileConverter {
    /**
     * 转换一个 Server 的 Cursor dotenv 引用。
     *
     * @param server 待进入中央 Revision 的统一 Server；只接受字符串 `envFile`。
     * @param configurationPath 原始 MCP 配置路径，用于解析相对 envFile；手工编辑绝对路径时可为空。
     * @return 包含短生命周期变量值的交互计划；尚未应用用户选择。
     * @throws IllegalArgumentException 路径不明确、文件不是普通非链接 UTF-8 文件、格式不安全或超过限制。
     */
    fun inspect(server: McpServerDefinition, configurationPath: Path?): McpEnvFileImportPlan? {
        val raw = server.unknownFields[CURSOR_ENV_FILE_KEY] ?: return null
        val pathText = (raw as? McpRawValue.StringValue)?.value?.trim()
            ?: throw IllegalArgumentException("Cursor envFile 必须是字符串路径")
        require(pathText.isNotEmpty()) { "Cursor envFile 路径不能为空" }
        val envPath = resolveEnvFile(pathText, configurationPath)
        val values = readVariables(envPath)
        val shadowed = values.keys.filter(server.environment::containsKey)
        val variables = values
            .filterKeys { it !in server.environment }
            .map { (name, value) -> McpEnvFileVariable(name, value, isSuspectedSecret(name)) }
        return McpEnvFileImportPlan(server, configurationPath, variables, shadowed)
    }

    /** 应用完整用户决策；缺少或多余的键都拒绝，避免 UI 旧状态静默改变导入结果。 */
    fun apply(
        plan: McpEnvFileImportPlan,
        choices: Map<String, McpEnvFileValueChoice>,
    ): McpEnvFileConversionResult {
        val expected = plan.variables.mapTo(linkedSetOf()) { it.name }
        require(choices.keys == expected) { "envFile 变量选择已变化，请重新确认" }
        val environment = LinkedHashMap(plan.server.environment)
        val userEnvironmentValues = mutableListOf<McpUserEnvironmentValue>()
        val ignoredNames = linkedSetOf<String>()
        val convertedNames = linkedSetOf<String>()
        plan.variables.forEach { variable ->
            when (choices.getValue(variable.name)) {
                McpEnvFileValueChoice.LITERAL -> {
                    environment[variable.name] = McpConfigValue.Literal(variable.revealValue())
                    convertedNames += variable.name
                }
                McpEnvFileValueChoice.USER_ENVIRONMENT -> {
                    environment[variable.name] = McpConfigValue.Secret(
                        McpSecretPolicy.reference(plan.server.name, variable.name, variable.name),
                    )
                    userEnvironmentValues += McpUserEnvironmentValue(variable.name, variable.revealValue())
                    convertedNames += variable.name
                }
                McpEnvFileValueChoice.IGNORE -> ignoredNames += variable.name
            }
        }
        return McpEnvFileConversionResult(
            server = plan.server.copy(
                environment = environment,
                // 只移除已经转换成 env/SecretRef 的重复转发项；“忽略”必须保留原显式转发语义。
                forwardedEnvironmentVariables = plan.server.forwardedEnvironmentVariables.filterNot(convertedNames::contains),
                // 任一变量选择忽略时保留 envFile，中央编辑器才能继续展示和修改来源路径。
                unknownFields = if (ignoredNames.isEmpty()) {
                    plan.server.unknownFields - CURSOR_ENV_FILE_KEY
                } else {
                    plan.server.unknownFields
                },
            ),
            userEnvironmentValues = userEnvironmentValues,
        )
    }

    /**
     * 判断项目中的原始 `envFile` Server 是否与转换后的中央 Server 等价。
     *
     * 该方法仅用于项目发现关系展示：Literal 必须逐字等于当前 dotenv 值，SecretRef 必须引用同名变量；
     * 中央没有对应 env 时，仅当中央仍保留完全相同的 `envFile` 声明才视为用户曾选择“忽略”。随后仍
     * 使用完整语义指纹比较其它字段，不能用本规则掩盖命令、URL、Header 或未知字段变化。
     * 读取失败返回 false，调用方继续显示“内容不同”，不得猜测一致。
     */
    fun isImportEquivalent(
        source: McpServerDefinition,
        configurationPath: Path,
        central: McpServerDefinition,
        semanticFingerprint: McpSemanticFingerprint,
    ): Boolean = projectForImportComparison(source, configurationPath, central)?.let { projected ->
        semanticFingerprint.calculate(projected) == semanticFingerprint.calculate(central)
    } ?: false

    /**
     * 按中央已保存的用户决策投影项目 envFile，仅供关系判断和只读 Diff 使用。
     *
     * 返回 null 表示当前 dotenv 无法证明中央 Literal/SecretRef/忽略语义；调用方必须保留原始项目
     * Server 并展示真实差异。返回对象不写库、不参与 Revision Hash，也不会修改项目文件。
     */
    fun projectForImportComparison(
        source: McpServerDefinition,
        configurationPath: Path,
        central: McpServerDefinition,
    ): McpServerDefinition? {
        // 先用廉价稳定身份剪枝，避免项目发现为每个无关中央 MCP 重复读取同一 dotenv 文件。
        if (source.name != central.name || source.transport != central.transport) return null
        val plan = runCatching { inspect(source, configurationPath) }.getOrNull() ?: return null
        val sourceEnvFile = source.unknownFields[CURSOR_ENV_FILE_KEY]
        val centralKeepsEnvFile = central.unknownFields[CURSOR_ENV_FILE_KEY] == sourceEnvFile
        val projectedEnvironment = LinkedHashMap(source.environment)
        val convertedNames = linkedSetOf<String>()
        for (variable in plan.variables) {
            when (val centralValue = central.environment[variable.name]) {
                is McpConfigValue.Literal -> {
                    // Literal 值变化仍返回可比较投影，让 Diff 精确定位该键，而不是把其它已转换键也误报。
                    projectedEnvironment[variable.name] = McpConfigValue.Literal(variable.revealValue())
                    convertedNames += variable.name
                }
                is McpConfigValue.Secret -> {
                    if (centralValue.reference.sourceKey != variable.name) return null
                    projectedEnvironment[variable.name] = centralValue
                    convertedNames += variable.name
                }
                null -> if (!centralKeepsEnvFile) return null
            }
        }
        return source.copy(
            environment = projectedEnvironment,
            forwardedEnvironmentVariables = source.forwardedEnvironmentVariables.filterNot(convertedNames::contains),
            unknownFields = if (centralKeepsEnvFile) source.unknownFields else source.unknownFields - CURSOR_ENV_FILE_KEY,
        )
    }

    /** 相对路径按标准 `.cursor/mcp.json` 的工作区根解析；普通显式文件导入则按配置文件同目录解析。 */
    private fun resolveEnvFile(pathText: String, configurationPath: Path?): Path {
        val declared = runCatching { Path.of(pathText) }
            .getOrElse { throw IllegalArgumentException("Cursor envFile 路径格式无效") }
        if (declared.isAbsolute) return declared.toAbsolutePath().normalize()

        val config = configurationPath?.toAbsolutePath()?.normalize()
            ?: throw IllegalArgumentException("相对 envFile 缺少原始 MCP 配置位置，无法安全解析")
        val parent = requireNotNull(config.parent) { "无法确定 MCP 配置所在目录" }
        val base = if (
            config.fileName.toString().equals("mcp.json", ignoreCase = true) &&
            parent.fileName?.toString()?.equals(".cursor", ignoreCase = true) == true
        ) {
            requireNotNull(parent.parent) { "无法确定 Cursor 工作区根目录" }
        } else {
            parent
        }
        return base.resolve(declared).toAbsolutePath().normalize()
    }

    /** 有界读取 dotenv；值只进入短生命周期交互对象，错误消息永远不包含行正文。 */
    private fun readVariables(envPath: Path): Map<String, String> {
        require(Files.isRegularFile(envPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(envPath)) {
            "Cursor envFile 不存在或不是普通非链接文件"
        }
        val size = Files.size(envPath)
        require(size <= MAX_ENV_FILE_BYTES) { "Cursor envFile 超过 ${MAX_ENV_FILE_BYTES / 1024} KiB 限制" }

        val values = linkedMapOf<String, String>()
        var openQuote: Char? = null
        var openName: String? = null
        var openValue = StringBuilder()
        Files.newBufferedReader(envPath, StandardCharsets.UTF_8).useLines { lines ->
            lines.forEachIndexed { index, line ->
                val lineNumber = index + 1
                if (openQuote != null) {
                    val quote = requireNotNull(openQuote)
                    val closing = closingQuoteIndex(line, quote)
                    if (closing >= 0) {
                        requireValidQuotedSuffix(line.substring(closing + 1), lineNumber)
                        openValue.append('\n').append(line.substring(0, closing))
                        values[requireNotNull(openName)] = decodeQuoted(openValue.toString(), quote)
                        openQuote = null
                        openName = null
                        openValue = StringBuilder()
                    } else {
                        openValue.append('\n').append(line)
                    }
                    return@forEachIndexed
                }
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('#')) return@forEachIndexed
                val match = DOTENV_ASSIGNMENT.matchEntire(line)
                    ?: throw IllegalArgumentException("Cursor envFile 第 $lineNumber 行不是受支持的 KEY=VALUE 声明")
                val name = match.groupValues[1]
                require(name !in values) { "Cursor envFile 包含重复变量名：$name" }
                require(values.size < MAX_ENV_VARIABLES) { "Cursor envFile 变量数量超过 $MAX_ENV_VARIABLES 个限制" }
                val rawValue = match.groupValues[2].trimStart()
                val quote = rawValue.firstOrNull()?.takeIf { it == '\'' || it == '"' }
                if (quote == null) {
                    values[name] = rawValue.substringBefore(" #").trimEnd()
                } else {
                    val body = rawValue.drop(1)
                    val closing = closingQuoteIndex(body, quote)
                    if (closing >= 0) {
                        requireValidQuotedSuffix(body.substring(closing + 1), lineNumber)
                        values[name] = decodeQuoted(body.substring(0, closing), quote)
                    } else {
                        openQuote = quote
                        openName = name
                        openValue.append(body)
                    }
                }
            }
        }
        require(openQuote == null) { "Cursor envFile 存在未闭合的多行引号值" }
        require(values.isNotEmpty()) { "Cursor envFile 中没有可转换的环境变量声明" }
        return values
    }

    /** 返回首个未转义闭合引号位置；单引号内容按字面处理。 */
    private fun closingQuoteIndex(value: String, quote: Char): Int {
        var escaped = false
        value.forEachIndexed { index, character ->
            if (quote == '"' && character == '\\' && !escaped) {
                escaped = true
            } else {
                if (character == quote && !escaped) return index
                escaped = false
            }
        }
        return -1
    }

    /** dotenv 双引号支持常见转义；单引号及未识别转义保持原文本，避免猜测变量展开。 */
    private fun decodeQuoted(value: String, quote: Char): String = if (quote == '\'') value else value
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\t", "\t")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")

    /** 闭合引号后只允许空白或注释；错误只报告行号，绝不回显可能含密钥的正文。 */
    private fun requireValidQuotedSuffix(suffix: String, lineNumber: Int) {
        val trimmed = suffix.trimStart()
        require(trimmed.isEmpty() || trimmed.startsWith('#')) {
            "Cursor envFile 第 $lineNumber 行的引号值后包含不受支持的内容"
        }
    }

    /** 仅用于 UI 警告，不参与限制或默认决策。 */
    private fun isSuspectedSecret(name: String): Boolean =
        SECRET_NAME_MARKERS.any { marker -> name.contains(marker, ignoreCase = true) }

    private companion object {
        const val CURSOR_ENV_FILE_KEY = "envFile"
        const val MAX_ENV_FILE_BYTES = 1024L * 1024L
        const val MAX_ENV_VARIABLES = 256
        val DOTENV_ASSIGNMENT = Regex("^\\s*(?:export\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s*=(.*)$")
        val SECRET_NAME_MARKERS = listOf("TOKEN", "SECRET", "PASSWORD", "PASSWD", "API_KEY", "PRIVATE_KEY", "CREDENTIAL")
    }
}

/** 转换后的统一 Server，以及必须在同次确认中写入 Windows 用户环境的短生命周期实际值。 */
class McpEnvFileConversionResult(
    val server: McpServerDefinition,
    val userEnvironmentValues: List<McpUserEnvironmentValue>,
)

/** 实际值默认脱敏，禁止放入日志、异常和持久化模型。 */
class McpUserEnvironmentValue(val name: String, private val value: String) {
    fun revealValue(): String = value
    override fun toString(): String = "McpUserEnvironmentValue(name=$name, value=<redacted>)"
}
