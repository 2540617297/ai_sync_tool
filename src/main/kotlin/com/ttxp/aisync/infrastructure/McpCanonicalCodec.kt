package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.SecretRef
import com.ttxp.aisync.domain.SecretSource
import java.security.MessageDigest

/**
 * 把单个统一 MCP Server 编码为确定性、脱敏的中央 JSON 快照。
 *
 * 编码结果不是 Codex/Cursor/Claude 的目标配置格式，而是应用内部 SSOT。所有 Map 按键排序，数组保持
 * 业务顺序；Secret 只写引用来源和键名。该编码保留统一模型的全部字段，目标工具补默认值或转换官方
 * 字段后可能产生不同 Hash；跨工具等价判断必须使用 [McpSemanticFingerprint]，不能削弱 Revision Hash。
 */
class McpCanonicalCodec(
    private val objectMapper: ObjectMapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS),
) {
    /**
     * 编码 Server 并计算 SHA-256。
     *
     * @param server 已完成 SecretRef 保护的统一定义。
     * @return 中央 JSON UTF-8 字节及其小写十六进制 SHA-256。
     */
    fun encode(server: McpServerDefinition): CanonicalMcpContent {
        val root = objectMapper.createObjectNode()
        root.put("schemaVersion", 1)
        root.put("name", server.name)
        root.put("transport", server.transport.name)
        server.command?.let { root.put("command", it) }
        root.set<ArrayNode>("arguments", objectMapper.valueToTree(server.arguments))
        server.url?.let { root.put("url", it) }
        server.workingDirectory?.let { root.put("workingDirectory", it) }
        root.set<ObjectNode>("environment", configMap(server.environment))
        root.set<ArrayNode>("forwardedEnvironmentVariables", objectMapper.valueToTree(server.forwardedEnvironmentVariables))
        root.set<ObjectNode>("headers", configMap(server.headers))
        root.set<ObjectNode>("environmentHeaders", objectMapper.valueToTree(server.environmentHeaders.toSortedMap()))
        server.bearerToken?.let { reference ->
            root.set<ObjectNode>("bearerToken", secretNode(reference.id, reference.source.name, reference.sourceKey))
        }
        server.enabled?.let { root.put("enabled", it) }
        server.required?.let { root.put("required", it) }
        root.set<ArrayNode>("enabledTools", objectMapper.valueToTree(server.enabledTools))
        root.set<ArrayNode>("disabledTools", objectMapper.valueToTree(server.disabledTools))
        val unknown = objectMapper.createObjectNode()
        server.unknownFields.toSortedMap().forEach { (key, value) ->
            unknown.set<com.fasterxml.jackson.databind.JsonNode>(key, rawNode(value))
        }
        root.set<ObjectNode>("unknownFields", unknown)
        val bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return CanonicalMcpContent(bytes, hash)
    }

    /**
     * 从中央 canonical JSON 恢复统一 Server 定义。
     *
     * @param content 由 [encode] 生成的 UTF-8 JSON；不得传入工具原始配置。
     * @return 完整统一 Server。
     * @throws IllegalArgumentException schemaVersion、必填字段或 SecretRef 结构损坏时抛出。
     */
    fun decode(content: ByteArray): McpServerDefinition {
        val root = runCatching { objectMapper.readTree(content) }
            .getOrElse { error -> throw IllegalArgumentException("中央 MCP 快照 JSON 无效", error) }
        require(root.isObject && root.path("schemaVersion").asInt() == 1) { "不支持的中央 MCP 快照版本" }
        val name = root.path("name").takeIf { it.isTextual }?.asText()
            ?: throw IllegalArgumentException("中央 MCP 快照缺少 name")
        val transport = runCatching { McpTransport.valueOf(root.path("transport").asText()) }
            .getOrElse { throw IllegalArgumentException("中央 MCP 快照 transport 无效") }
        return McpServerDefinition(
            name = name,
            transport = transport,
            command = root.textOrNull("command"),
            arguments = root.stringArray("arguments"),
            url = root.textOrNull("url"),
            workingDirectory = root.textOrNull("workingDirectory"),
            environment = decodeConfigMap(root.path("environment")),
            forwardedEnvironmentVariables = root.stringArray("forwardedEnvironmentVariables"),
            headers = decodeConfigMap(root.path("headers")),
            environmentHeaders = root.path("environmentHeaders").properties()
                .filter { it.value.isTextual }
                .associate { it.key to it.value.asText() },
            bearerToken = root.get("bearerToken")?.let(::decodeSecret),
            enabled = root.get("enabled")?.takeIf { it.isBoolean }?.asBoolean(),
            required = root.get("required")?.takeIf { it.isBoolean }?.asBoolean(),
            enabledTools = root.stringArray("enabledTools"),
            disabledTools = root.stringArray("disabledTools"),
            unknownFields = root.path("unknownFields").properties().associate { it.key to decodeRaw(it.value) },
        )
    }

    /** 配置 Map 转 JSON；Literal 和 SecretRef 使用显式不同结构，避免混淆。 */
    private fun configMap(values: Map<String, McpConfigValue>): ObjectNode = objectMapper.createObjectNode().also { node ->
        values.toSortedMap().forEach { (key, value) ->
            when (value) {
                is McpConfigValue.Literal -> node.putObject(key).put("literal", value.value)
                is McpConfigValue.Secret -> node.set<ObjectNode>(
                    key,
                    secretNode(value.reference.id, value.reference.source.name, value.reference.sourceKey),
                )
            }
        }
    }

    /** SecretRef 的中央 JSON 表达；字段中不可能出现真实密钥。 */
    private fun secretNode(id: String, source: String, sourceKey: String): ObjectNode =
        objectMapper.createObjectNode().also { node ->
            node.put("secretRef", id)
            node.put("source", source)
            node.put("sourceKey", sourceKey)
        }

    /** 未知字段递归编码，SecretValue 仍只输出引用。 */
    private fun rawNode(value: McpRawValue): com.fasterxml.jackson.databind.JsonNode = when (value) {
        McpRawValue.NullValue -> objectMapper.nodeFactory.nullNode()
        is McpRawValue.StringValue -> objectMapper.nodeFactory.textNode(value.value)
        is McpRawValue.SecretValue -> secretNode(value.reference.id, value.reference.source.name, value.reference.sourceKey)
        is McpRawValue.IntegerValue -> objectMapper.nodeFactory.numberNode(value.value)
        is McpRawValue.DecimalValue -> objectMapper.nodeFactory.numberNode(value.value)
        is McpRawValue.BooleanValue -> objectMapper.nodeFactory.booleanNode(value.value)
        is McpRawValue.ArrayValue -> objectMapper.createArrayNode().also { array -> value.values.forEach { array.add(rawNode(it)) } }
        is McpRawValue.ObjectValue -> objectMapper.createObjectNode().also { node ->
            value.values.toSortedMap().forEach { (key, child) ->
                node.set<com.fasterxml.jackson.databind.JsonNode>(key, rawNode(child))
            }
        }
    }

    /** 读取 canonical 可选文本字段，不执行数字/布尔到字符串的隐式转换。 */
    private fun com.fasterxml.jackson.databind.JsonNode.textOrNull(fieldName: String): String? =
        get(fieldName)?.takeIf { it.isTextual }?.asText()

    /** 读取 canonical 字符串数组；结构损坏时拒绝快照而不是静默跳过。 */
    private fun com.fasterxml.jackson.databind.JsonNode.stringArray(fieldName: String): List<String> {
        val node = path(fieldName)
        require(node.isArray && node.all { it.isTextual }) { "中央 MCP 快照 $fieldName 必须是字符串数组" }
        return node.map { it.asText() }
    }

    /** 解码 Literal/SecretRef Map；不支持的结构直接失败，防止把 Secret 错当普通值。 */
    private fun decodeConfigMap(node: com.fasterxml.jackson.databind.JsonNode): Map<String, McpConfigValue> {
        require(node.isObject) { "中央 MCP 快照配置 Map 必须是对象" }
        return node.properties().associate { (key, value) ->
            key to when {
                value.has("literal") && value.path("literal").isTextual -> McpConfigValue.Literal(value.path("literal").asText())
                value.has("secretRef") -> McpConfigValue.Secret(decodeSecret(value))
                else -> throw IllegalArgumentException("中央 MCP 快照配置值结构无效：$key")
            }
        }
    }

    /** 解码 SecretRef 三元组；不读取 sourceKey 对应的真实环境变量。 */
    private fun decodeSecret(node: com.fasterxml.jackson.databind.JsonNode): SecretRef {
        val id = node.path("secretRef").takeIf { it.isTextual }?.asText()
            ?: throw IllegalArgumentException("中央 MCP 快照 SecretRef 缺少 id")
        val source = runCatching { SecretSource.valueOf(node.path("source").asText()) }
            .getOrElse { throw IllegalArgumentException("中央 MCP 快照 SecretRef source 无效") }
        val sourceKey = node.path("sourceKey").takeIf { it.isTextual }?.asText()
            ?: throw IllegalArgumentException("中央 MCP 快照 SecretRef 缺少 sourceKey")
        return SecretRef(id, source, sourceKey)
    }

    /** 递归解码未知字段；带 secretRef 的对象优先恢复为 SecretValue。 */
    private fun decodeRaw(node: com.fasterxml.jackson.databind.JsonNode): McpRawValue = when {
        node.isNull -> McpRawValue.NullValue
        node.isTextual -> McpRawValue.StringValue(node.asText())
        node.isIntegralNumber -> McpRawValue.IntegerValue(node.asLong())
        node.isFloatingPointNumber -> McpRawValue.DecimalValue(node.asDouble())
        node.isBoolean -> McpRawValue.BooleanValue(node.asBoolean())
        node.isArray -> McpRawValue.ArrayValue(node.map(::decodeRaw))
        node.isObject && node.has("secretRef") -> McpRawValue.SecretValue(decodeSecret(node))
        node.isObject -> McpRawValue.ObjectValue(node.properties().associate { it.key to decodeRaw(it.value) })
        else -> throw IllegalArgumentException("中央 MCP 快照包含不支持的未知字段值")
    }
}

/**
 * 中央 MCP 编码结果。
 *
 * @property bytes 脱敏后的 canonical JSON UTF-8 内容。
 * @property contentHash [bytes] 的 SHA-256，小写十六进制。
 */
data class CanonicalMcpContent(
    val bytes: ByteArray,
    val contentHash: String,
)
