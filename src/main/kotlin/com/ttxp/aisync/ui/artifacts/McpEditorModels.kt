package com.ttxp.aisync.ui.artifacts

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.McpSecretPolicy
import com.ttxp.aisync.infrastructure.McpTargetCompatibilityPolicy
import java.util.Locale

/**
 * MCP 编辑器中一条配置写入的位置。
 *
 * [ENVIRONMENT] 对应 STDIO 子进程环境变量，[HEADER] 对应 HTTP/SSE 请求 Header。该类型只服务于
 * UI 编辑状态，保存时会转换回统一领域模型，不会绕过中央 Revision 流程直接写项目文件。
 */
internal enum class McpEditorConfigScope(val displayName: String) {
    /** 写入 [McpServerDefinition.environment]。 */
    ENVIRONMENT("环境变量"),

    /** 写入 [McpServerDefinition.headers]。 */
    HEADER("Header"),
}

/**
 * MCP 编辑器中配置值的安全类型。
 *
 * 普通值按用户输入进入中央快照，包括直接填写的认证 Header；SecretRef 只在用户主动选择
 * “来自环境变量”时保存来源环境变量名。编辑器不再根据字段名擅自改变用户选择。
 */
internal enum class McpEditorValueKind(val displayName: String) {
    /** 非敏感文本，会作为 Literal 进入中央 Revision。 */
    LITERAL("普通值"),

    /** 环境变量来源键，会作为 SecretRef 进入中央 Revision。 */
    SECRET_REF("来自环境变量"),
}

/**
 * 远程 MCP 在编辑器中的认证方式。
 *
 * 标准认证独立于“附加 Header”配置，避免用户把 Bearer Token 误配成值不带 `Bearer ` 前缀的
 * 普通 Authorization Header。自定义认证 Header 不是互斥模式，而是附加 Header 中的一条配置，
 * 因而可以与 Bearer 同时存在。STDIO 不使用该类型，保存时会强制归一为 [NONE]。
 */
internal enum class McpEditorAuthenticationMode(val displayName: String) {
    /** 不生成任何认证字段。 */
    NONE("无认证"),

    /** 使用统一模型的 bearerToken，由目标 writer 生成各工具支持的标准 Bearer 表达。 */
    BEARER_TOKEN("Bearer Token"),
}

/**
 * MCP 编辑器中的单一远程认证配置。
 *
 * @property mode 当前认证方式。
 * @property sourceKey Token 的 SecretRef 来源环境变量名；无认证时为空。
 */
internal data class McpEditorAuthentication(
    val mode: McpEditorAuthenticationMode,
    val sourceKey: String,
) {
    companion object {
        /** 无认证的稳定空值，避免 UI 用空对象或可空状态表示同一语义。 */
        val NONE = McpEditorAuthentication(McpEditorAuthenticationMode.NONE, "")
    }
}

/**
 * 结构化 MCP 配置编辑行。
 *
 * @property id 仅在当前对话框生命周期内稳定的行标识，用于 Compose 保持输入状态；不进入领域模型。
 * @property scope 配置写入环境变量还是 HTTP Header。
 * @property key 目标配置键，例如 `DATABASE_URL` 或 `X-Auth-token`；允许编辑期间暂时为空。
 * @property valueKind 普通值或 SecretRef 声明。
 * @property value 普通值文本，或 SecretRef 的来源环境变量名；SecretRef 模式下不得填写真实 Token。
 */
internal data class McpEditorConfigRow(
    val id: Long,
    val scope: McpEditorConfigScope,
    val key: String,
    val valueKind: McpEditorValueKind,
    val value: String,
)

/**
 * MCP 编辑器的单工具目标预览。
 *
 * @property tool 预览对应的目标工具。
 * @property fileName 该工具项目级配置的标准文件名或相对路径，用于让用户理解实际落点。
 * @property content 可直接投影时的只读生成文本；需转换时为空，禁止展示 writer 不会接受的伪配置。
 * @property compatibilityIssues 目标工具无法无损表达当前草稿的原因；空集合表示可以生成并写入。
 */
internal data class McpEditorTargetPreview(
    val tool: ToolType,
    val fileName: String,
    val content: String,
    val compatibilityIssues: List<String>,
)

/**
 * 读取 Cursor 专属的 `envFile` 文本。
 *
 * 该函数只读取中央统一模型中的路径字符串，绝不打开 dotenv 文件。字段不存在时返回空字符串；如果
 * 导入内容不是字符串则拒绝进入可编辑表单，避免用户修改其它字段时顺带把无法展示的原值静默删除。
 */
internal fun mcpEditorCursorEnvFile(server: McpServerDefinition): String {
    val rawValue = server.unknownFields[CURSOR_ENV_FILE_KEY] ?: return ""
    require(rawValue is McpRawValue.StringValue) { "Cursor envFile 必须是字符串路径" }
    return rawValue.value
}

/**
 * 从统一 Server 中提取编辑器的主要认证方式。
 *
 * 只读取显式 [McpServerDefinition.bearerToken]。所有自定义 Header（包括 X-Auth-token、X-API-Key）
 * 都继续作为独立高级配置行展示，从而允许 Bearer 与任意数量附加 Header 同时存在。
 *
 * @param server 当前中央 Revision 中的 Server。
 * @return 不包含真实密钥的认证编辑状态。
 */
internal fun mcpEditorAuthentication(server: McpServerDefinition): McpEditorAuthentication {
    server.bearerToken?.let { reference ->
        return McpEditorAuthentication(
            mode = McpEditorAuthenticationMode.BEARER_TOKEN,
            sourceKey = reference.sourceKey,
        )
    }
    return McpEditorAuthentication.NONE
}

/**
 * 将统一 MCP Server 转换为可编辑行。
 *
 * @param server 当前中央 Revision 中的 Server；读取 environment、headers 以及 Codex env_http_headers 投影。
 * @return 保持原 Map 顺序的编辑行。环境变量引用只返回 sourceKey，不解析实际值。
 */
internal fun mcpEditorRows(server: McpServerDefinition): List<McpEditorConfigRow> = buildList {
    var nextId = 0L
    server.environment.forEach { (key, value) ->
        add(value.toEditorRow(nextId++, McpEditorConfigScope.ENVIRONMENT, key))
    }
    server.headers.forEach { (key, value) ->
        add(value.toEditorRow(nextId++, McpEditorConfigScope.HEADER, key))
    }
    server.environmentHeaders.forEach { (headerName, sourceKey) ->
        // Codex 解析器把 env_http_headers 保存在独立 Map。编辑器将其呈现为普通 Header SecretRef，
        // 让用户看得到也改得了；保存时再归一到跨工具统一的 headers Secret 模型。
        add(
            McpEditorConfigRow(
                id = nextId++,
                scope = McpEditorConfigScope.HEADER,
                key = headerName,
                valueKind = McpEditorValueKind.SECRET_REF,
                value = sourceKey,
            ),
        )
    }
}

/**
 * 把结构化编辑器内容转换回统一 MCP 模型。
 *
 * 此函数只构建待提交给中央制品服务的领域对象，不写数据库、不展开 SecretRef，也不接触项目配置。
 * 编辑界面尚未覆盖的高级字段和 unknownFields 通过 [McpServerDefinition.copy] 原样保留；Codex 专属
 * environmentHeaders 已在表单中作为 Header SecretRef 展示，因此保存时归一进 headers 并清空专属 Map。
 *
 * @param original 编辑前的统一 Server，用于保留未在当前表单中暴露的高级字段。
 * @param rawName 用户输入的 Server 名称，保存时会去除首尾空白且不能为空。
 * @param transport 用户选择的连接方式；UNKNOWN 不能由编辑器创建或保存。
 * @param command STDIO 启动命令；STDIO 时必填，远程传输时清空。
 * @param url HTTP/SSE 服务地址；远程传输时必填，STDIO 时清空。
 * @param arguments STDIO 参数文本，每个非空行作为一个参数；远程传输时清空。
 * @param workingDirectory STDIO 工作目录，可为空；远程传输时清空，避免保留无效跨传输字段。
 * @param cursorEnvironmentFile Cursor 专属 dotenv 路径；空值表示移除，应用只保存路径且绝不读取文件。
 * @param authentication 远程认证配置；STDIO 保存时忽略并清空，避免跨传输保留无效认证。
 * @param rows 结构化配置行；键和值不能为空，同一作用域内不允许重复键。
 * @return 可提交给中央制品服务的新 Server 定义。
 * @throws IllegalArgumentException 当必填字段、配置键、SecretRef 来源键或安全规则不满足时抛出。
 */
internal fun buildEditedMcpServer(
    original: McpServerDefinition,
    rawName: String,
    transport: McpTransport,
    command: String,
    url: String,
    arguments: String,
    workingDirectory: String,
    cursorEnvironmentFile: String = mcpEditorCursorEnvFile(original),
    authentication: McpEditorAuthentication = McpEditorAuthentication.NONE,
    rows: List<McpEditorConfigRow>,
): McpServerDefinition {
    val name = rawName.trim().also { require(it.isNotEmpty()) { "Server 名称不能为空" } }
    require(transport != McpTransport.UNKNOWN) { "请选择受支持的传输方式" }

    val normalizedCommand = command.trim()
    val normalizedUrl = url.trim()
    val normalizedCursorEnvironmentFile = cursorEnvironmentFile.trim()
    require(normalizedCursorEnvironmentFile.none(Char::isISOControl)) { "Cursor envFile 路径不能包含控制字符" }
    if (transport == McpTransport.STDIO) {
        require(normalizedCommand.isNotEmpty()) { "STDIO Server 的启动命令不能为空" }
    } else {
        require(normalizedUrl.isNotEmpty()) { "HTTP/SSE Server 的服务 URL 不能为空" }
    }

    val environment = linkedMapOf<String, McpConfigValue>()
    val headers = linkedMapOf<String, McpConfigValue>()
    val occupiedKeys = mutableSetOf<String>()

    val normalizedAuthentication = if (transport == McpTransport.STDIO) {
        McpEditorAuthentication.NONE
    } else {
        authentication
    }
    val bearerToken = when (normalizedAuthentication.mode) {
        McpEditorAuthenticationMode.NONE -> null
        McpEditorAuthenticationMode.BEARER_TOKEN -> {
            val sourceKey = normalizedAuthentication.sourceKey.trim()
            require(SECRET_SOURCE_KEY_PATTERN.matches(sourceKey)) {
                "Bearer Token 的环境变量名称格式不正确"
            }
            // 标准 Bearer 会由各目标 writer 生成 Authorization，预占该 Header 防止高级配置再次声明。
            occupiedKeys += "header:authorization"
            // Bearer 使用统一专属字段，writer 才能为 Codex 与 JSON 工具生成各自正确的认证语法。
            McpSecretPolicy.reference(name, "bearer-token", sourceKey)
        }
    }

    rows.forEachIndexed { index, row ->
        val key = row.key.trim().also { require(it.isNotEmpty()) { "第 ${index + 1} 项的配置键不能为空" } }
        require(key.none(Char::isISOControl)) { "第 ${index + 1} 项的配置键不能包含控制字符" }

        // HTTP Header 名大小写不敏感；环境变量名则保留平台语义。分作用域生成占用键，避免同名
        // env/header 互相误判，同时阻止 Authorization 与 authorization 形成不可预测的重复 Header。
        val duplicateKey = when (row.scope) {
            McpEditorConfigScope.ENVIRONMENT -> "env:$key"
            McpEditorConfigScope.HEADER -> "header:${key.lowercase(Locale.ROOT)}"
        }
        require(occupiedKeys.add(duplicateKey)) { "配置键重复：${row.scope.displayName} $key" }

        val configValue = when (row.valueKind) {
            McpEditorValueKind.LITERAL -> {
                require(row.value.isNotEmpty()) { "第 ${index + 1} 项的普通值不能为空" }
                // 与 Codex 原生 MCP 表单保持一致：用户选择“直接保存”后，Header/环境变量值按输入
                // 原样进入统一模型。SecretRef 是下方独立的可选来源方式，不能由字段名猜测强制切换。
                McpConfigValue.Literal(row.value)
            }

            McpEditorValueKind.SECRET_REF -> {
                val sourceKey = row.value.trim()
                require(SECRET_SOURCE_KEY_PATTERN.matches(sourceKey)) {
                    "第 ${index + 1} 项的环境变量名称格式不正确"
                }
                McpConfigValue.Secret(McpSecretPolicy.reference(name, key, sourceKey))
            }
        }
        when (row.scope) {
            McpEditorConfigScope.ENVIRONMENT -> environment[key] = configValue
            McpEditorConfigScope.HEADER -> headers[key] = configValue
        }
    }

    return original.copy(
        name = name,
        transport = transport,
        command = normalizedCommand.takeIf { transport == McpTransport.STDIO },
        arguments = if (transport == McpTransport.STDIO) {
            arguments.lines().map(String::trim).filter(String::isNotEmpty)
        } else {
            emptyList()
        },
        url = normalizedUrl.takeIf { transport != McpTransport.STDIO },
        workingDirectory = workingDirectory.trim().takeIf { transport == McpTransport.STDIO && it.isNotEmpty() },
        environment = environment,
        headers = headers,
        environmentHeaders = emptyMap(),
        bearerToken = bearerToken,
        // envFile 是 Cursor 宿主扩展而不是跨工具统一环境变量。编辑器允许修改或清除路径，但不会
        // 打开文件、枚举变量名或读取其中的值；切换到远程传输时清除无意义的 stdio 专属字段。
        unknownFields = (original.unknownFields - CURSOR_ENV_FILE_KEY) + if (
            transport == McpTransport.STDIO && normalizedCursorEnvironmentFile.isNotEmpty()
        ) {
            mapOf(CURSOR_ENV_FILE_KEY to McpRawValue.StringValue(normalizedCursorEnvironmentFile))
        } else {
            emptyMap()
        },
    )
}

/**
 * 判断 MCP 编辑窗口当前输入是否需要保存。
 *
 * 编辑器保存的是统一 [McpServerDefinition]，而不是原始输入框字符串；因此参数末尾空行、URL 前后空格
 * 等会被保存流程规范化掉的差异不应点亮“保存”。但当用户把表单改成无效状态时，仍返回 `true`，
 * 让保存按钮可点击并由同一套校验逻辑给出明确错误，而不是静默置灰。
 *
 * @param initialServer 打开窗口时的统一 Server 快照。
 * @param baselineServer 初始表单按当前编辑器规则重建出的 Server；用于吸收 env_http_headers 等展示归一化。
 * @param currentServer 当前表单可成功构建出的 Server；无效输入时为空。
 * @param rawFormChanged 输入框、认证或结构化行是否相对打开窗口时发生过变化。
 * @return 需要允许保存时为 `true`；完全无变化或仅有可被规范化掉的文本差异时为 `false`。
 */
internal fun hasMcpEditorSaveChanges(
    initialServer: McpServerDefinition,
    baselineServer: McpServerDefinition?,
    currentServer: McpServerDefinition?,
    rawFormChanged: Boolean,
): Boolean {
    if (!rawFormChanged) return false
    if (currentServer == null) return true
    return currentServer != (baselineServer ?: initialServer)
}

/**
 * 为当前 MCP 编辑草稿生成 Codex、Cursor、Claude 的目标配置预览。
 *
 * 该函数只做与 [com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter] 一致的内存投影，不读取目标
 * 配置文件、不合并既有 Server，也不展开环境变量实际值。因此预览展示的是“同步到空目标或新增
 * Server 时会形成的大致片段”，真实执行仍由专用 writer 在规划 Hash 复核后局部写入。
 *
 * @param server 已通过编辑器校验的统一 MCP Server。
 * @return 三种目标工具的只读文本预览，按 Codex、Cursor、Claude 固定排序。
 */
internal fun mcpEditorTargetPreviews(server: McpServerDefinition): List<McpEditorTargetPreview> = listOf(
    ToolType.CODEX to ".codex/config.toml",
    ToolType.CURSOR to ".cursor/mcp.json",
    ToolType.CLAUDE to ".mcp.json",
).map { (tool, fileName) ->
    val issues = McpTargetCompatibilityPolicy.issues(tool, server)
    McpEditorTargetPreview(
        tool = tool,
        fileName = fileName,
        // 预览与 writer 共用兼容性策略。需转换时不调用 renderer，避免展示目标工具不认识的字段，
        // 也避免 renderer 的输出被误认为可以绕过同步安全门手工粘贴。
        content = if (issues.isEmpty()) {
            when (tool) {
                ToolType.CODEX -> renderMcpEditorCodexPreview(server)
                ToolType.CURSOR, ToolType.CLAUDE -> renderMcpEditorJsonPreview(server, tool)
            }
        } else {
            ""
        },
        compatibilityIssues = issues,
    )
}

/**
 * 生成 Codex TOML 预览。
 *
 * Codex 与 JSON 工具的 SecretRef 表达不同：环境变量 SecretRef 进入 `env_vars`，Header SecretRef 进入
 * `env_http_headers`，Bearer 进入 `bearer_token_env_var`。这里保持同样投影，帮助用户在保存前看见
 * 目标文件不会包含真实 Token。
 */
private fun renderMcpEditorCodexPreview(server: McpServerDefinition): String = buildList {
    val literalEnvironment = server.environment.filterValues { it is McpConfigValue.Literal }
    val literalHeaders = server.headers.filterValues { it is McpConfigValue.Literal }
    val forwardedEnvironment = (
        server.forwardedEnvironmentVariables +
            server.environment.values.mapNotNull { (it as? McpConfigValue.Secret)?.reference?.sourceKey }
        ).distinct()
    val secretEnvironmentHeaders = server.headers.mapNotNull { (headerName, value) ->
        val secret = value as? McpConfigValue.Secret ?: return@mapNotNull null
        headerName to secret.reference.sourceKey
    }.toMap()
    val projectedEnvironmentHeaders = server.environmentHeaders + secretEnvironmentHeaders

    add("[mcp_servers.${mcpPreviewTomlKey(server.name)}]")
    server.command?.let { add("command = ${mcpPreviewTomlString(it)}") }
    if (server.arguments.isNotEmpty()) add("args = ${mcpPreviewTomlStringArray(server.arguments)}")
    server.url?.let { add("url = ${mcpPreviewTomlString(it)}") }
    server.workingDirectory?.let { add("cwd = ${mcpPreviewTomlString(it)}") }
    if (literalEnvironment.isNotEmpty()) add("env = ${mcpPreviewTomlConfigMap(literalEnvironment)}")
    if (forwardedEnvironment.isNotEmpty()) add("env_vars = ${mcpPreviewTomlStringArray(forwardedEnvironment)}")
    if (literalHeaders.isNotEmpty()) add("http_headers = ${mcpPreviewTomlConfigMap(literalHeaders)}")
    if (projectedEnvironmentHeaders.isNotEmpty()) add("env_http_headers = ${mcpPreviewTomlPlainMap(projectedEnvironmentHeaders)}")
    server.bearerToken?.let { add("bearer_token_env_var = ${mcpPreviewTomlString(it.sourceKey)}") }
    add("enabled = ${server.enabled ?: true}")
    server.required?.let { add("required = $it") }
    if (server.enabledTools.isNotEmpty()) add("enabled_tools = ${mcpPreviewTomlStringArray(server.enabledTools)}")
    if (server.disabledTools.isNotEmpty()) add("disabled_tools = ${mcpPreviewTomlStringArray(server.disabledTools)}")
    server.unknownFields.toSortedMap().forEach { (key, value) ->
        add("${mcpPreviewTomlKey(key)} = ${mcpPreviewRawToToml(value)}")
    }
}.joinToString("\n") + "\n"

/**
 * 生成 Cursor / Claude JSON 预览。
 *
 * 两者都是 `mcpServers.<name>` 结构，但 SecretRef 占位符不同：Cursor 使用 `${env:VAR}`，Claude 使用
 * `${VAR}`。Bearer 统一投影为 Authorization Header，避免用户误以为目标 JSON 会保存专属字段。
 */
private fun renderMcpEditorJsonPreview(server: McpServerDefinition, tool: ToolType): String {
    require(tool == ToolType.CURSOR || tool == ToolType.CLAUDE) { "JSON MCP 预览只支持 Cursor/Claude。" }
    val root = MCP_PREVIEW_OBJECT_MAPPER.createObjectNode()
    root.putObject("mcpServers").set<ObjectNode>(server.name, renderMcpEditorJsonServer(server, tool))
    return MCP_PREVIEW_OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n"
}

/** 构造单个 JSON Server 节点；字段投影保持与安全 writer 的新增 Server 输出一致。 */
private fun renderMcpEditorJsonServer(server: McpServerDefinition, tool: ToolType): ObjectNode {
    val node = MCP_PREVIEW_OBJECT_MAPPER.createObjectNode()
    server.command?.let { node.put("command", it) }
    if (server.arguments.isNotEmpty()) node.set<ArrayNode>("args", MCP_PREVIEW_OBJECT_MAPPER.valueToTree(server.arguments))
    server.url?.let { node.put("url", it) }
    if (tool == ToolType.CLAUDE || server.transport != McpTransport.STDIO) {
        node.put(
            "type",
            when (server.transport) {
                McpTransport.STDIO -> "stdio"
                McpTransport.HTTP -> "http"
                McpTransport.SSE -> "sse"
                McpTransport.UNKNOWN -> error("编辑器校验已阻止未知 transport")
            },
        )
    }
    server.workingDirectory?.let { node.put("cwd", it) }
    mcpPreviewPutJsonConfigMap(node, "env", server.environment, tool)
    if (server.forwardedEnvironmentVariables.isNotEmpty()) {
        node.set<ArrayNode>("envVars", MCP_PREVIEW_OBJECT_MAPPER.valueToTree(server.forwardedEnvironmentVariables))
    }
    mcpPreviewPutJsonConfigMap(node, "headers", server.headers, tool)
    server.bearerToken?.let { reference ->
        val headers = (node.get("headers") as? ObjectNode) ?: node.putObject("headers")
        headers.put("Authorization", "Bearer ${mcpPreviewJsonSecretPlaceholder(tool, reference.sourceKey)}")
    }
    if (server.environmentHeaders.isNotEmpty()) {
        node.set<ObjectNode>("envHeaders", MCP_PREVIEW_OBJECT_MAPPER.valueToTree(server.environmentHeaders))
    }
    server.enabled?.let { node.put("enabled", it) }
    server.required?.let { node.put("required", it) }
    if (server.enabledTools.isNotEmpty()) node.set<ArrayNode>("enabledTools", MCP_PREVIEW_OBJECT_MAPPER.valueToTree(server.enabledTools))
    if (server.disabledTools.isNotEmpty()) node.set<ArrayNode>("disabledTools", MCP_PREVIEW_OBJECT_MAPPER.valueToTree(server.disabledTools))
    server.unknownFields.forEach { (key, value) -> node.set<JsonNode>(key, mcpPreviewRawToJson(value, tool)) }
    return node
}

/** JSON Map 预览：Literal 原样展示，SecretRef 只展示目标工具支持的环境变量占位符。 */
private fun mcpPreviewPutJsonConfigMap(
    target: ObjectNode,
    fieldName: String,
    values: Map<String, McpConfigValue>,
    tool: ToolType,
) {
    if (values.isEmpty()) return
    val map = target.putObject(fieldName)
    values.forEach { (key, value) ->
        map.put(
            key,
            when (value) {
                is McpConfigValue.Literal -> value.value
                is McpConfigValue.Secret -> mcpPreviewJsonSecretPlaceholder(tool, value.reference.sourceKey)
            },
        )
    }
}

/** Claude 使用 `${VAR}`，Cursor 使用 `${env:VAR}`；两者都不是密钥真实值。 */
private fun mcpPreviewJsonSecretPlaceholder(tool: ToolType, sourceKey: String): String = when (tool) {
    ToolType.CLAUDE -> "\${$sourceKey}"
    ToolType.CURSOR -> "\${env:$sourceKey}"
    ToolType.CODEX -> error("Codex 环境变量引用预览必须由 TOML 分支处理。")
}

/** TOML inline table 预览；SecretRef 仅显示来源键占位符，方便识别其不是 Literal。 */
private fun mcpPreviewTomlConfigMap(values: Map<String, McpConfigValue>): String =
    values.entries.joinToString(", ", "{ ", " }") { (key, value) ->
        val text = when (value) {
            is McpConfigValue.Literal -> value.value
            is McpConfigValue.Secret -> "\${env:${value.reference.sourceKey}}"
        }
        "${mcpPreviewTomlKey(key)} = ${mcpPreviewTomlString(text)}"
    }

/** 普通字符串 Map 的 TOML 预览。 */
private fun mcpPreviewTomlPlainMap(values: Map<String, String>): String =
    values.entries.joinToString(", ", "{ ", " }") { (key, value) ->
        "${mcpPreviewTomlKey(key)} = ${mcpPreviewTomlString(value)}"
    }

/** 未知字段的 TOML 预览，沿用 writer 约束：TOML 无法表达 null 时直接拒绝保存/预览。 */
private fun mcpPreviewRawToToml(value: McpRawValue): String = when (value) {
    McpRawValue.NullValue -> throw IllegalArgumentException("Codex TOML 无法表达 null 未知字段")
    is McpRawValue.StringValue -> mcpPreviewTomlString(value.value)
    is McpRawValue.SecretValue -> mcpPreviewTomlString("\${env:${value.reference.sourceKey}}")
    is McpRawValue.IntegerValue -> value.value.toString()
    is McpRawValue.DecimalValue -> value.value.toString()
    is McpRawValue.BooleanValue -> value.value.toString()
    is McpRawValue.ArrayValue -> value.values.joinToString(", ", "[", "]", transform = ::mcpPreviewRawToToml)
    is McpRawValue.ObjectValue -> value.values.entries.joinToString(", ", "{ ", " }") { (key, child) ->
        "${mcpPreviewTomlKey(key)} = ${mcpPreviewRawToToml(child)}"
    }
}

/** 未知字段 JSON 预览；未知 Secret 同样只转换成目标工具环境变量占位符。 */
private fun mcpPreviewRawToJson(value: McpRawValue, tool: ToolType): JsonNode = when (value) {
    McpRawValue.NullValue -> MCP_PREVIEW_OBJECT_MAPPER.nodeFactory.nullNode()
    is McpRawValue.StringValue -> MCP_PREVIEW_OBJECT_MAPPER.nodeFactory.textNode(value.value)
    is McpRawValue.SecretValue -> MCP_PREVIEW_OBJECT_MAPPER.nodeFactory.textNode(
        mcpPreviewJsonSecretPlaceholder(tool, value.reference.sourceKey),
    )
    is McpRawValue.IntegerValue -> MCP_PREVIEW_OBJECT_MAPPER.nodeFactory.numberNode(value.value)
    is McpRawValue.DecimalValue -> MCP_PREVIEW_OBJECT_MAPPER.nodeFactory.numberNode(value.value)
    is McpRawValue.BooleanValue -> MCP_PREVIEW_OBJECT_MAPPER.nodeFactory.booleanNode(value.value)
    is McpRawValue.ArrayValue -> MCP_PREVIEW_OBJECT_MAPPER.createArrayNode().also { array ->
        value.values.forEach { array.add(mcpPreviewRawToJson(it, tool)) }
    }
    is McpRawValue.ObjectValue -> MCP_PREVIEW_OBJECT_MAPPER.createObjectNode().also { node ->
        value.values.forEach { (key, child) -> node.set<JsonNode>(key, mcpPreviewRawToJson(child, tool)) }
    }
}

/** 使用 JSON 字符串转义生成 TOML basic string；与 writer 的受管字段转义方式保持一致。 */
private fun mcpPreviewTomlString(value: String): String = MCP_PREVIEW_OBJECT_MAPPER.writeValueAsString(value)

/** 统一双引号 TOML key，避免点号、空格或大小写在预览中产生歧义。 */
private fun mcpPreviewTomlKey(value: String): String = mcpPreviewTomlString(value)

/** TOML 字符串数组预览。 */
private fun mcpPreviewTomlStringArray(values: List<String>): String =
    values.joinToString(", ", "[", "]", transform = ::mcpPreviewTomlString)

/** 将一个安全配置值转换成编辑行；Secret 分支只暴露引用键，不读取或回显真实密钥。 */
private fun McpConfigValue.toEditorRow(
    id: Long,
    scope: McpEditorConfigScope,
    key: String,
): McpEditorConfigRow = when (this) {
    is McpConfigValue.Literal -> McpEditorConfigRow(id, scope, key, McpEditorValueKind.LITERAL, value)
    is McpConfigValue.Secret -> McpEditorConfigRow(id, scope, key, McpEditorValueKind.SECRET_REF, reference.sourceKey)
}

/**
 * SecretRef 最终会进入进程环境或 Codex env_http_headers，因此来源键必须满足跨平台环境变量安全子集。
 * 首字符仅允许字母或下划线，后续允许数字，避免执行期才因无法注入而失败。
 */
private val SECRET_SOURCE_KEY_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

/** Cursor MCP 单 Server dotenv 路径键；只编辑路径，不读取文件内容。 */
private const val CURSOR_ENV_FILE_KEY = "envFile"

/** MCP 预览专用 ObjectMapper；只在内存中序列化脱敏配置，不解析项目文件。 */
private val MCP_PREVIEW_OBJECT_MAPPER = ObjectMapper()
