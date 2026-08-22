package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ArrayNode
import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
import com.ttxp.aisync.domain.UserRuleProtocol
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * 编解码用户级 Rule 所有权清单和 Cursor 本地插件 manifest。
 *
 * 两类 JSON 都只含稳定身份、路径与 Hash，不保存 Rule 正文。所有相对路径都会拒绝绝对路径和 `..`，
 * 防止损坏清单在后续规划中把写入范围扩出固定用户协议目录。
 */
class UserRuleManifestCodec(
    private val objectMapper: ObjectMapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS),
    cursorPluginName: String = CursorUserRulePluginNamePolicy.DEFAULT_NAME,
) {
    /** 构造时固定并校验插件身份，确保规划编码与写后校验不会在同一进程内使用不同名称。 */
    private val normalizedCursorPluginName = CursorUserRulePluginNamePolicy.normalize(cursorPluginName)

    /** 读取所有权清单；文件缺失返回空清单，格式损坏则阻断规划。 */
    fun read(path: Path, protocol: UserRuleProtocol): UserRuleManifest {
        if (!Files.exists(path)) return UserRuleManifest(protocol, emptyList())
        require(Files.isRegularFile(path) && !Files.isSymbolicLink(path)) { "用户级 Rule manifest 不是普通文件：$path" }
        return decode(Files.readAllBytes(path)).also { manifest ->
            require(manifest.protocol == protocol) { "用户级 Rule manifest 协议与目标不一致" }
        }
    }

    /** 严格解码 schema v1，并拒绝重复制品和不安全路径。 */
    fun decode(bytes: ByteArray): UserRuleManifest {
        val root = runCatching { objectMapper.readTree(bytes) }
            .getOrElse { error -> throw IllegalArgumentException("用户级 Rule manifest JSON 无效", error) }
        require(root.isObject && root.path("schemaVersion").asInt() == SCHEMA_VERSION) {
            "不支持的用户级 Rule manifest 版本"
        }
        val protocol = runCatching { UserRuleProtocol.valueOf(root.requiredText("protocol")) }
            .getOrElse { throw IllegalArgumentException("用户级 Rule manifest 协议无效") }
        val entriesNode = root.path("entries")
        require(entriesNode.isArray) { "用户级 Rule manifest entries 必须是数组" }
        val entries = entriesNode.map { node ->
            UserRuleManifestEntry(
                artifactId = node.requiredText("artifactId"),
                activeVersionId = node.requiredText("activeVersionId"),
                targetRelativePath = node.requiredText("targetRelativePath").also(::validateRelativePath),
                targetFileHash = node.requiredText("targetFileHash").also(::validateHash),
                auxiliaryEntryHash = node.get("auxiliaryEntryHash")?.let { value ->
                    require(value.isTextual) { "用户级 Rule auxiliaryEntryHash 必须是字符串" }
                    value.asText().also(::validateHash)
                },
            )
        }.sortedBy(UserRuleManifestEntry::artifactId)
        require(entries.map(UserRuleManifestEntry::artifactId).distinct().size == entries.size) {
            "用户级 Rule manifest 包含重复 artifactId"
        }
        return UserRuleManifest(protocol, entries)
    }

    /** 确定性编码清单，便于规划期和执行期复算同一 Hash。 */
    fun encode(manifest: UserRuleManifest): EncodedUserRuleManifest {
        require(manifest.entries.map(UserRuleManifestEntry::artifactId).distinct().size == manifest.entries.size) {
            "用户级 Rule manifest 包含重复 artifactId"
        }
        val root = objectMapper.createObjectNode()
        root.put("schemaVersion", SCHEMA_VERSION)
        root.put("protocol", manifest.protocol.name)
        root.set<ArrayNode>(
            "entries",
            objectMapper.createArrayNode().also { array ->
                manifest.entries.sortedBy(UserRuleManifestEntry::artifactId).forEach { entry ->
                    validateRelativePath(entry.targetRelativePath)
                    validateHash(entry.targetFileHash)
                    entry.auxiliaryEntryHash?.let(::validateHash)
                    array.add(objectMapper.createObjectNode().also { node ->
                        node.put("artifactId", entry.artifactId)
                        node.put("activeVersionId", entry.activeVersionId)
                        node.put("targetRelativePath", entry.targetRelativePath)
                        node.put("targetFileHash", entry.targetFileHash)
                        entry.auxiliaryEntryHash?.let { node.put("auxiliaryEntryHash", it) }
                    })
                }
            },
        )
        val bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        return EncodedUserRuleManifest(bytes, hash(bytes))
    }

    /** 生成当前设置对应的 Cursor 本地插件 manifest；规则目录只能是插件内的 `./rules`。 */
    fun encodeCursorPluginManifest(): EncodedUserRuleManifest {
        val root = objectMapper.createObjectNode().also { node ->
            node.put("name", normalizedCursorPluginName)
            node.put("version", "1.0.0")
            node.put("description", "AI Sync Tool managed user-level rules")
            node.put("rules", "./rules")
        }
        val bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        return EncodedUserRuleManifest(bytes, hash(bytes))
    }

    /** 校验 Cursor 插件 manifest 的设置身份字段；不同名称的插件不得被自动接管。 */
    fun decodeCursorPluginManifest(bytes: ByteArray) {
        val root = runCatching { objectMapper.readTree(bytes) }
            .getOrElse { error -> throw IllegalArgumentException("Cursor 本地插件 manifest JSON 无效", error) }
        require(
            root.isObject &&
                root.requiredText("name") == normalizedCursorPluginName &&
                root.requiredText("rules") == "./rules",
        ) {
            "Cursor 本地插件 manifest 不属于 AI Sync Tool"
        }
    }

    private fun JsonNode.requiredText(name: String): String = path(name).takeIf(JsonNode::isTextual)?.asText()
        ?.takeIf(String::isNotBlank) ?: throw IllegalArgumentException("用户级 Rule manifest 缺少字段 $name")

    private fun validateRelativePath(value: String) {
        val path = Path.of(value.replace('/', java.io.File.separatorChar))
        require(value.isNotBlank() && !path.isAbsolute && path.none { it.toString() == ".." }) {
            "用户级 Rule manifest 路径不安全：$value"
        }
    }

    private fun validateHash(value: String) = require(SHA_256.matches(value)) { "用户级 Rule manifest Hash 无效" }

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val SCHEMA_VERSION: Int = 1
        private val SHA_256 = Regex("[a-f0-9]{64}")
    }
}

/** 一个工具协议下由应用拥有的全部用户级 Rule 身份。 */
data class UserRuleManifest(val protocol: UserRuleProtocol, val entries: List<UserRuleManifestEntry>)

/** 单条用户级 Rule 的文件身份；辅助 Hash 对 Codex 表示 AGENTS 路由条目的逻辑身份。 */
data class UserRuleManifestEntry(
    val artifactId: String,
    val activeVersionId: String,
    val targetRelativePath: String,
    val targetFileHash: String,
    val auxiliaryEntryHash: String? = null,
)

/** manifest 编码字节及其 SHA-256。 */
data class EncodedUserRuleManifest(val bytes: ByteArray, val contentHash: String)
