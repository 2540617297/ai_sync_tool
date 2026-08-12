package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpConfigurationDocument
import com.ttxp.aisync.domain.McpParseResult
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.ToolType
import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * 把 Codex TOML、Cursor JSON 与 Claude Code JSON 解析为统一 MCP 模型。
 *
 * 解析器只读取指定文件，不读取环境变量、不连接 MCP Server，也不修改项目配置。语法损坏会抛出
 * [IllegalArgumentException]；上层扫描服务应把异常转换为单文件 ScanIssue，并继续其他项目扫描。
 * 未建模字段会转换成 [McpRawValue]，疑似密钥字段仍保守替换为 SecretRef。官方环境变量和 Header
 * 字段遵循原生配置语义：普通字符串原样保留，只有显式环境变量占位符才转换为 SecretRef。
 */
class McpConfigurationParser(
    private val objectMapper: ObjectMapper = ObjectMapper(),
) {
    /**
     * 按工具格式解析项目级 MCP 文件。
     *
     * @param tool 配置所属工具；Codex 使用 TOML，Cursor/Claude 使用 JSON。
     * @param sourcePath 必须存在且可读的项目级配置文件。
     * @return 统一 MCP 文档和不阻断解析的兼容性警告。
     * @throws IllegalArgumentException 文件语法损坏、根结构错误或工具不受支持时抛出；错误信息不包含文件正文。
     */
    fun parse(
        tool: ToolType,
        sourcePath: Path,
    ): McpParseResult {
        val normalizedPath = sourcePath.toAbsolutePath().normalize()
        require(Files.isRegularFile(normalizedPath)) { "MCP 配置不是可读普通文件：$normalizedPath" }
        return when (tool) {
            ToolType.CODEX -> parseCodex(normalizedPath)
            ToolType.CURSOR, ToolType.CLAUDE -> parseJson(tool, normalizedPath)
        }
    }

    /** 解析 Cursor/Claude Code 的 `mcpServers` JSON 对象，并保留其它顶层字段。 */
    private fun parseJson(
        tool: ToolType,
        sourcePath: Path,
    ): McpParseResult {
        val raw = Files.readString(sourcePath)
        if (raw.isBlank()) {
            /*
             * Cursor/Claude 用户级配置文件可能由用户或工具预先创建为空文件。对“用户级是否已同步”
             * 和后续局部写入来说，空白文件的业务语义等同于尚未声明任何 MCP Server；把它归类为
             * 语法错误会让整列显示“无法判断”，也会阻止应用把中央 Server 安全写入这个占位文件。
             * [McpSafeConfigurationWriter] 对空白目标采用相同约定（按空对象根渲染），非空但损坏的
             * JSON 仍继续抛错，避免掩盖真实格式问题。
             */
            return McpParseResult(
                document = McpConfigurationDocument(tool, sourcePath, emptyList(), emptyMap()),
                warnings = emptyList(),
            )
        }
        val root = runCatching { objectMapper.readTree(raw) }
            .getOrElse { error -> throw IllegalArgumentException("MCP JSON 语法无效：${safeMessage(error)}", error) }
        require(root != null && root.isObject) { "MCP JSON 根节点必须是对象" }
        val warnings = mutableListOf<String>()
        val serversNode = root.get(JSON_SERVERS_KEY)
        require(serversNode == null || serversNode.isObject) { "MCP JSON 的 $JSON_SERVERS_KEY 必须是对象" }

        val servers = buildList {
            serversNode?.properties()?.forEach { (serverName, serverNode) ->
                add(parseJsonServer(serverName, serverNode, warnings))
            }
        }
        val unknownTopLevel = linkedMapOf<String, McpRawValue>()
        root.properties().forEach { (key, value) ->
            if (key != JSON_SERVERS_KEY) unknownTopLevel[key] = value.toRawValue("document", key)
        }
        return McpParseResult(
            document = McpConfigurationDocument(tool, sourcePath, servers, unknownTopLevel),
            warnings = warnings.toList(),
        )
    }

    /** 将单个 JSON Server 节点转换为统一字段；非对象节点保守保留并标记未知传输。 */
    private fun parseJsonServer(
        serverName: String,
        node: JsonNode,
        warnings: MutableList<String>,
    ): McpServerDefinition {
        if (!node.isObject) {
            warnings += "MCP Server $serverName 不是对象，已作为未知配置保留。"
            return emptyServer(serverName).copy(
                unknownFields = mapOf("raw" to node.toRawValue(serverName, "raw")),
            )
        }
        val command = node.textOrNull("command")
        val url = node.textOrNull("url")
        val explicitType = node.textOrNull("type") ?: node.textOrNull("transport")
        val transport = inferTransport(command, url, explicitType, serverName, warnings)
        val knownKeys = JSON_SERVER_KNOWN_KEYS
        val unknown = linkedMapOf<String, McpRawValue>()
        node.properties().forEach { (key, value) ->
            if (key !in knownKeys) unknown[key] = value.toRawValue(serverName, key)
        }
        val parsedHeaders = node.stringMap(
            "headers",
            serverName,
            warnings,
        )
        val bearerHeader = node.path("headers")
            .takeIf(JsonNode::isObject)
            ?.properties()
            ?.firstOrNull { (key, value) ->
                key.equals("Authorization", ignoreCase = true) &&
                    value.isTextual &&
                    BEARER_PLACEHOLDER_PATTERN.matches(value.asText().trim())
            }
        val bearerHeaderSourceKey = bearerHeader?.value?.asText()?.trim()?.let { value ->
            BEARER_PLACEHOLDER_PATTERN.matchEntire(value)?.groupValues?.get(1)
        }
        val explicitBearerSourceKey = node.textOrNull("bearerTokenEnvVar")
        if (explicitBearerSourceKey != null && bearerHeaderSourceKey != null) {
            // 两种表达同时出现时保留显式兼容字段，并把 Authorization 留在 headers，避免静默吞掉
            // 可能具有不同来源键的用户配置；后续兼容性策略会阻止重复认证写回。
            warnings += "MCP Server $serverName 同时声明 bearerTokenEnvVar 与 Bearer Authorization Header，请在编辑器中保留一种认证方式。"
        }
        val useBearerHeader = explicitBearerSourceKey == null && bearerHeaderSourceKey != null
        return McpServerDefinition(
            name = serverName,
            transport = transport,
            command = command,
            arguments = node.stringArray("args", serverName, warnings),
            url = url,
            workingDirectory = node.textOrNull("cwd") ?: node.textOrNull("workingDirectory"),
            environment = node.stringMap(
                "env",
                serverName,
                warnings,
            ),
            forwardedEnvironmentVariables = node.stringArray("envVars", serverName, warnings),
            headers = if (useBearerHeader) {
                parsedHeaders.filterKeys { !it.equals("Authorization", ignoreCase = true) }
            } else {
                parsedHeaders
            },
            environmentHeaders = node.plainStringMap("envHeaders", serverName, warnings),
            bearerToken = (explicitBearerSourceKey ?: bearerHeaderSourceKey)?.let { sourceKey ->
                McpSecretPolicy.reference(serverName, "bearer-token", sourceKey)
            },
            enabled = node.booleanOrNull("enabled"),
            required = node.booleanOrNull("required"),
            enabledTools = node.stringArray("enabledTools", serverName, warnings),
            disabledTools = node.stringArray("disabledTools", serverName, warnings),
            unknownFields = unknown,
        )
    }

    /** 解析 Codex `[mcp_servers.<name>]` 表；其它 config.toml 设置仅作为脱敏未知字段保留。 */
    private fun parseCodex(sourcePath: Path): McpParseResult {
        val parsed = Toml.parse(sourcePath)
        if (parsed.hasErrors()) {
            val summary = parsed.errors().joinToString("；") { error -> error.toString().lineSequence().first() }
            throw IllegalArgumentException("Codex MCP TOML 语法无效：$summary")
        }
        val warnings = mutableListOf<String>()
        val serversTable = parsed.getTable(CODEX_SERVERS_KEY)
        val servers = buildList {
            serversTable?.keySet()?.forEach { serverName ->
                val value = serversTable.get(serverName)
                if (value is TomlTable) {
                    add(parseCodexServer(serverName, value, warnings))
                } else {
                    warnings += "Codex MCP Server $serverName 不是 TOML table，已作为未知配置保留。"
                    add(
                        emptyServer(serverName).copy(
                            unknownFields = mapOf("raw" to value.toRawValue(serverName, "raw")),
                        ),
                    )
                }
            }
        }
        val unknownTopLevel = linkedMapOf<String, McpRawValue>()
        parsed.keySet().forEach { key ->
            if (key != CODEX_SERVERS_KEY) {
                unknownTopLevel[key] = parsed.get(key).toRawValue("document", key)
            }
        }
        return McpParseResult(
            document = McpConfigurationDocument(ToolType.CODEX, sourcePath, servers, unknownTopLevel),
            warnings = warnings.toList(),
        )
    }

    /** 将 Codex Server table 的官方字段归一化，并保留未来新增字段。 */
    private fun parseCodexServer(
        serverName: String,
        table: TomlTable,
        warnings: MutableList<String>,
    ): McpServerDefinition {
        val command = table.getString("command")
        val url = table.getString("url")
        // 显式声明可空 String，避免 TomlJ 的 Checker Framework @Nullable 在 Kotlin lambda
        // 参数推断阶段泄漏成不可访问的注解类型。
        val bearerTokenEnvironment: String? = table.getString("bearer_token_env_var")
        val transport = inferTransport(command, url, null, serverName, warnings)
        val codexEnvironment = table.getTable("env").toCodexEnvironment(serverName)
        val unknown = linkedMapOf<String, McpRawValue>()
        table.keySet().forEach { key ->
            if (key !in CODEX_SERVER_KNOWN_KEYS) {
                unknown[key] = table.get(key).toRawValue(serverName, key)
            }
        }
        return McpServerDefinition(
            name = serverName,
            transport = transport,
            command = command,
            arguments = table.getArray("args").toStringList(serverName, "args", warnings),
            url = url,
            workingDirectory = table.getString("cwd"),
            environment = codexEnvironment.first,
            forwardedEnvironmentVariables = (
                table.getArray("env_vars").toEnvironmentNameList(serverName, warnings) + codexEnvironment.second
                ).distinct(),
            headers = table.getTable("http_headers").toProtectedMap(serverName),
            environmentHeaders = table.getTable("env_http_headers").toPlainStringMap(serverName, warnings),
            bearerToken = bearerTokenEnvironment?.let { sourceKey ->
                McpSecretPolicy.reference(serverName, "bearer-token", sourceKey)
            },
            enabled = table.getBoolean("enabled"),
            required = table.getBoolean("required"),
            enabledTools = table.getArray("enabled_tools").toStringList(serverName, "enabled_tools", warnings),
            disabledTools = table.getArray("disabled_tools").toStringList(serverName, "disabled_tools", warnings),
            unknownFields = unknown,
        )
    }

    /** 根据显式类型和互斥必填字段判断传输方式；不确定时保守返回 UNKNOWN 并给出警告。 */
    private fun inferTransport(
        command: String?,
        url: String?,
        explicitType: String?,
        serverName: String,
        warnings: MutableList<String>,
    ): McpTransport {
        val normalizedType = explicitType?.lowercase(Locale.ROOT)
        return when {
            normalizedType == "stdio" -> McpTransport.STDIO
            normalizedType == "sse" -> McpTransport.SSE
            normalizedType in setOf("http", "streamable-http", "streamable_http") -> McpTransport.HTTP
            command != null && url == null -> McpTransport.STDIO
            url != null && command == null -> if (url.trimEnd('/').endsWith("/sse", ignoreCase = true)) {
                McpTransport.SSE
            } else {
                McpTransport.HTTP
            }
            else -> {
                warnings += "MCP Server $serverName 无法唯一判断 transport，写入前需要人工确认。"
                McpTransport.UNKNOWN
            }
        }
    }

    /** 生成结构无效 Server 的安全占位模型，确保解析其它 Server 不受影响。 */
    private fun emptyServer(serverName: String): McpServerDefinition = McpServerDefinition(
        name = serverName,
        transport = McpTransport.UNKNOWN,
        command = null,
        arguments = emptyList(),
        url = null,
        workingDirectory = null,
        environment = emptyMap(),
        forwardedEnvironmentVariables = emptyList(),
        headers = emptyMap(),
        environmentHeaders = emptyMap(),
        bearerToken = null,
        enabled = null,
        required = null,
        enabledTools = emptyList(),
        disabledTools = emptyList(),
        unknownFields = emptyMap(),
    )

    /** Jackson 文本字段读取；字段缺失、null 或非文本时返回 null，不做隐式类型转换。 */
    private fun JsonNode.textOrNull(fieldName: String): String? = get(fieldName)?.takeIf(JsonNode::isTextual)?.asText()

    /** Jackson 布尔字段读取；非布尔值保留在原文但不强制转换。 */
    private fun JsonNode.booleanOrNull(fieldName: String): Boolean? = get(fieldName)?.takeIf(JsonNode::isBoolean)?.asBoolean()

    /** 读取字符串数组；非法元素产生脱敏警告并被跳过。 */
    private fun JsonNode.stringArray(
        fieldName: String,
        serverName: String,
        warnings: MutableList<String>,
    ): List<String> {
        val value = get(fieldName) ?: return emptyList()
        if (!value.isArray) {
            warnings += "MCP Server $serverName 的 $fieldName 必须是字符串数组。"
            return emptyList()
        }
        return value.mapNotNull { element ->
            element.takeIf(JsonNode::isTextual)?.asText() ?: run {
                warnings += "MCP Server $serverName 的 $fieldName 包含非字符串元素，已跳过。"
                null
            }
        }
    }

    /** 读取官方字符串 Map；直接值原样保留，只有显式环境变量占位符转换为 SecretRef。 */
    private fun JsonNode.stringMap(
        fieldName: String,
        serverName: String,
        warnings: MutableList<String>,
    ): Map<String, McpConfigValue> {
        val value = get(fieldName) ?: return emptyMap()
        if (!value.isObject) {
            warnings += "MCP Server $serverName 的 $fieldName 必须是字符串对象。"
            return emptyMap()
        }
        return buildMap {
            value.properties().forEach { (key, element) ->
                if (element.isTextual) {
                    put(
                        key,
                        McpSecretPolicy.protect(
                            serverName = serverName,
                            fieldName = key,
                            value = element.asText(),
                        ),
                    )
                } else {
                    warnings += "MCP Server $serverName 的 $fieldName.$key 不是字符串，已跳过。"
                }
            }
        }
    }

    /** 读取只包含普通字符串的 Map，例如 Header 到环境变量名映射。 */
    private fun JsonNode.plainStringMap(
        fieldName: String,
        serverName: String,
        warnings: MutableList<String>,
    ): Map<String, String> {
        val value = get(fieldName) ?: return emptyMap()
        if (!value.isObject) {
            warnings += "MCP Server $serverName 的 $fieldName 必须是字符串对象。"
            return emptyMap()
        }
        return buildMap {
            value.properties().forEach { (key, element) ->
                if (element.isTextual) put(key, element.asText()) else warnings +=
                    "MCP Server $serverName 的 $fieldName.$key 不是字符串，已跳过。"
            }
        }
    }

    /** Jackson 节点递归转换为库无关原始值；敏感键使用 SecretValue 替代正文。 */
    private fun JsonNode.toRawValue(
        serverName: String,
        fieldName: String,
    ): McpRawValue = when {
        isNull -> McpRawValue.NullValue
        isTextual && McpSecretPolicy.isSensitiveField(fieldName) -> {
            val protected = McpSecretPolicy.protect(
                serverName,
                fieldName,
                asText(),
                forceSecret = true,
            ) as McpConfigValue.Secret
            McpRawValue.SecretValue(protected.reference)
        }
        isTextual -> McpRawValue.StringValue(asText())
        isIntegralNumber -> McpRawValue.IntegerValue(asLong())
        isFloatingPointNumber -> McpRawValue.DecimalValue(asDouble())
        isBoolean -> McpRawValue.BooleanValue(asBoolean())
        isArray -> McpRawValue.ArrayValue(
            mapIndexed { index, child -> child.toRawValue(serverName, "$fieldName.$index") },
        )
        isObject -> McpRawValue.ObjectValue(
            buildMap {
                properties().forEach { (key, value) ->
                    put(key, value.toRawValue(serverName, key))
                }
            },
        )
        else -> McpRawValue.StringValue(asText())
    }

    /** TOML 官方字符串 table 转换；直接值原样保留，环境变量占位符转换为 SecretRef。 */
    private fun TomlTable?.toProtectedMap(
        serverName: String,
    ): Map<String, McpConfigValue> {
        if (this == null) return emptyMap()
        return buildMap {
            keySet().forEach { key ->
                val value: String? = getString(key)
                if (value != null) {
                    put(
                        key,
                        McpSecretPolicy.protect(
                            serverName,
                            key,
                            value,
                        ),
                    )
                }
            }
        }
    }

    /** Codex SecretRef 环境变量使用 env_vars 表达；兼容读取旧的 env = { KEY = "${env:KEY}" } 写法。 */
    private fun TomlTable?.toCodexEnvironment(
        serverName: String,
    ): Pair<Map<String, McpConfigValue>, List<String>> {
        if (this == null) return emptyMap<String, McpConfigValue>() to emptyList()
        val environment = linkedMapOf<String, McpConfigValue>()
        val forwarded = mutableListOf<String>()
        keySet().forEach { key ->
            val value: String? = getString(key)
            if (value != null) {
                val placeholderKey = McpSecretPolicy.environmentPlaceholderKey(value)
                if (placeholderKey != null) {
                    forwarded += placeholderKey
                } else {
                    environment[key] = McpSecretPolicy.protect(serverName, key, value)
                }
            }
        }
        return environment to forwarded.distinct()
    }

    /** TOML table 转换为普通字符串 Map；用于只存环境变量名的字段。 */
    private fun TomlTable?.toPlainStringMap(
        serverName: String,
        warnings: MutableList<String>,
    ): Map<String, String> {
        if (this == null) return emptyMap()
        return buildMap {
            keySet().forEach { key ->
                val value: String? = getString(key)
                if (value != null) put(key, value) else warnings +=
                    "MCP Server $serverName 的 env_http_headers.$key 不是字符串，已跳过。"
            }
        }
    }

    /** TOML 数组转换为字符串列表；非字符串元素只产生脱敏警告。 */
    private fun TomlArray?.toStringList(
        serverName: String,
        fieldName: String,
        warnings: MutableList<String>,
    ): List<String> {
        if (this == null) return emptyList()
        return (0 until size()).mapNotNull { index ->
            val value = get(index)
            if (value is String) value else {
                warnings += "MCP Server $serverName 的 $fieldName 包含非字符串元素，已跳过。"
                null
            }
        }
    }

    /** Codex env_vars 允许字符串或 `{name=...}` 表；统一只保留变量名。 */
    private fun TomlArray?.toEnvironmentNameList(
        serverName: String,
        warnings: MutableList<String>,
    ): List<String> {
        if (this == null) return emptyList()
        return (0 until size()).mapNotNull { index ->
            when (val value = get(index)) {
                is String -> value
                is TomlTable -> value.getString("name") ?: run {
                    warnings += "MCP Server $serverName 的 env_vars table 缺少 name，已跳过。"
                    null
                }
                else -> {
                    warnings += "MCP Server $serverName 的 env_vars 包含非法元素，已跳过。"
                    null
                }
            }
        }
    }

    /** TOML 任意值递归转换；敏感键不保留明文。 */
    private fun Any?.toRawValue(
        serverName: String,
        fieldName: String,
    ): McpRawValue = when (this) {
        null -> McpRawValue.NullValue
        is String -> if (McpSecretPolicy.isSensitiveField(fieldName)) {
            val protected = McpSecretPolicy.protect(
                serverName,
                fieldName,
                this,
                forceSecret = true,
            ) as McpConfigValue.Secret
            McpRawValue.SecretValue(protected.reference)
        } else {
            McpRawValue.StringValue(this)
        }
        is Long -> McpRawValue.IntegerValue(this)
        is Double -> McpRawValue.DecimalValue(this)
        is Boolean -> McpRawValue.BooleanValue(this)
        is TomlArray -> McpRawValue.ArrayValue(
            (0 until size()).map { index -> get(index).toRawValue(serverName, "$fieldName.$index") },
        )
        is TomlTable -> McpRawValue.ObjectValue(
            buildMap {
                keySet().forEach { key -> put(key, get(key).toRawValue(serverName, key)) }
            },
        )
        else -> McpRawValue.StringValue(toString())
    }

    /** 异常消息只保留第一行，避免第三方解析器把大段源配置带入扫描问题或日志。 */
    private fun safeMessage(error: Throwable): String = error.message?.lineSequence()?.firstOrNull()?.take(240)
        ?: error::class.simpleName.orEmpty()

    private companion object {
        const val JSON_SERVERS_KEY = "mcpServers"
        const val CODEX_SERVERS_KEY = "mcp_servers"

        val JSON_SERVER_KNOWN_KEYS = setOf(
            "command", "args", "url", "type", "transport", "cwd", "workingDirectory", "env", "envVars",
            "headers", "envHeaders", "bearerTokenEnvVar", "enabled", "required", "enabledTools", "disabledTools",
        )

        val CODEX_SERVER_KNOWN_KEYS = setOf(
            "command", "args", "url", "cwd", "env", "env_vars", "http_headers", "env_http_headers",
            "bearer_token_env_var", "enabled", "required", "enabled_tools", "disabled_tools",
        )

        /**
         * Cursor 使用 `${env:VAR}`，Claude 使用 `${VAR}`；只识别完整的 Bearer 占位符，
         * 不把真实 Authorization 内容拆分或写入模型。
         */
        val BEARER_PLACEHOLDER_PATTERN =
            Regex("^Bearer\\s+\\$\\{(?:env:)?([A-Za-z_][A-Za-z0-9_]*)}$", RegexOption.IGNORE_CASE)
    }
}
