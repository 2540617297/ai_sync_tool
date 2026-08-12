package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * 编解码项目 `.ai-sync-tool/rule-manifest.json`。
 *
 * manifest 只记录部署身份和 Hash，不保存 Rule 正文。当前开发版只有 schema v1：受管区块与外置
 * Guidance 统一使用 [RuleManifestEntry.targetFileHash] 表示目标正文身份，不保留重复的历史字段。
 * 读取时严格校验 schema、相对路径和重复 ID；损坏清单必须进入规划冲突，不能被当成空清单覆盖。
 */
class RuleProjectManifestCodec(
    private val objectMapper: ObjectMapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS),
) {
    /** 返回固定项目内 manifest 路径；最终项目边界仍由调用方安全路径工具复核。 */
    fun path(projectRoot: Path): Path = projectRoot.resolve(MANIFEST_RELATIVE_PATH).toAbsolutePath().normalize()

    /** 文件不存在时返回空 manifest；存在但无效时抛出并阻断规划。 */
    fun read(projectRoot: Path): RuleProjectManifest {
        val path = path(projectRoot)
        if (!Files.exists(path)) return RuleProjectManifest.EMPTY
        require(Files.isRegularFile(path)) { "Rule manifest 不是普通文件：$path" }
        return decode(Files.readAllBytes(path))
    }

    /** 解码 schema v1，并拒绝绝对路径、父目录和同容器重复 Rule。 */
    fun decode(bytes: ByteArray): RuleProjectManifest {
        val root = runCatching { objectMapper.readTree(bytes) }
            .getOrElse { error -> throw IllegalArgumentException("Rule manifest JSON 无效", error) }
        val schemaVersion = root.path("schemaVersion").asInt()
        require(root.isObject && schemaVersion == SCHEMA_VERSION) {
            "不支持的 Rule manifest 版本"
        }
        val containers = root.path("containers")
        require(containers.isArray) { "Rule manifest containers 必须是数组" }
        val decoded = containers.map { container ->
            val relativePath = container.requiredText("relativePath")
            validateRelativePath(relativePath)
            val tool = runCatching { ToolType.valueOf(container.requiredText("tool")) }
                .getOrElse { throw IllegalArgumentException("Rule manifest tool 无效") }
            val rulesNode = container.path("rules")
            require(rulesNode.isArray) { "Rule manifest rules 必须是数组" }
            val rules = rulesNode.map { rule ->
                RuleManifestEntry(
                    artifactId = rule.requiredText("artifactId"),
                    subscriptionId = rule.requiredText("subscriptionId"),
                    artifactVersionId = rule.requiredText("artifactVersionId"),
                    centralHash = rule.requiredHash("centralHash"),
                    targetRelativePath = rule.optionalRelativePath("targetRelativePath"),
                    targetFileHash = rule.requiredHash("targetFileHash"),
                    agentsEntryHash = rule.optionalHash("agentsEntryHash"),
                )
            }
            require(rules.map(RuleManifestEntry::artifactId).distinct().size == rules.size) {
                "Rule manifest 同一容器包含重复 artifactId"
            }
            RuleManifestContainer(relativePath, tool, rules.sortedBy(RuleManifestEntry::artifactId))
        }
        require(decoded.map(RuleManifestContainer::relativePath).distinct().size == decoded.size) {
            "Rule manifest 包含重复目标文件"
        }
        return RuleProjectManifest(decoded.sortedBy(RuleManifestContainer::relativePath))
    }

    /** 确定性编码；容器和 Rule 均按稳定键排序，便于 Hash 比较和代码审查。 */
    fun encode(manifest: RuleProjectManifest): EncodedRuleManifest {
        val root = objectMapper.createObjectNode()
        root.put("schemaVersion", SCHEMA_VERSION)
        root.set<ArrayNode>(
            "containers",
            objectMapper.createArrayNode().also { containers ->
                manifest.containers.sortedBy(RuleManifestContainer::relativePath).forEach { container ->
                    validateRelativePath(container.relativePath)
                    containers.add(
                        objectMapper.createObjectNode().also { node ->
                            node.put("relativePath", container.relativePath)
                            node.put("tool", container.tool.name)
                            node.set<ArrayNode>(
                                "rules",
                                objectMapper.createArrayNode().also { rules ->
                                    container.rules.sortedBy(RuleManifestEntry::artifactId).forEach { entry ->
                                        rules.add(
                                            objectMapper.createObjectNode().also { rule ->
                                                rule.put("artifactId", entry.artifactId)
                                                rule.put("subscriptionId", entry.subscriptionId)
                                                rule.put("artifactVersionId", entry.artifactVersionId)
                                                rule.put("centralHash", entry.centralHash)
                                                entry.targetRelativePath?.let { rule.put("targetRelativePath", it) }
                                                rule.put("targetFileHash", entry.targetFileHash)
                                                entry.agentsEntryHash?.let { rule.put("agentsEntryHash", it) }
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
        val bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        return EncodedRuleManifest(bytes, hash(bytes))
    }

    /** manifest 路径只能是项目相对路径，且使用 `/` 分隔。 */
    private fun validateRelativePath(value: String) {
        val path = Path.of(value)
        require(value.isNotBlank() && !path.isAbsolute && path.none { it.toString() == ".." }) {
            "Rule manifest 目标路径不安全：$value"
        }
    }

    private fun JsonNode.requiredText(name: String): String = path(name).takeIf(JsonNode::isTextual)?.asText()
        ?.takeIf(String::isNotBlank) ?: throw IllegalArgumentException("Rule manifest 缺少字符串字段 $name")

    private fun JsonNode.requiredHash(name: String): String = requiredText(name).also {
        require(SHA_256.matches(it)) { "Rule manifest $name 不是 SHA-256" }
    }

    /** 可选 Hash 字段存在但格式错误时拒绝整个 manifest。 */
    private fun JsonNode.optionalHash(name: String): String? = get(name)?.let { value ->
        require(value.isTextual && SHA_256.matches(value.asText())) { "Rule manifest $name 不是 SHA-256" }
        value.asText()
    }

    /** Guidance 目标路径存在时执行与容器路径相同的项目边界语义校验。 */
    private fun JsonNode.optionalRelativePath(name: String): String? = get(name)?.let { value ->
        require(value.isTextual) { "Rule manifest $name 必须是字符串" }
        value.asText().also(::validateRelativePath)
    }

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MANIFEST_RELATIVE_PATH: String = ".ai-sync-tool/rule-manifest.json"
        private const val SCHEMA_VERSION: Int = 1
        private val SHA_256 = Regex("[a-f0-9]{64}")
    }
}

/** 项目 Rule 部署清单；空实例表示项目从未由新版协议管理。 */
data class RuleProjectManifest(val containers: List<RuleManifestContainer>) {
    companion object {
        val EMPTY = RuleProjectManifest(emptyList())
    }
}

/** 一个共享入口文件及其中的 Rule 模块。 */
data class RuleManifestContainer(
    val relativePath: String,
    val tool: ToolType,
    val rules: List<RuleManifestEntry>,
)

/** 单条订阅的中央/目标 Hash 身份，不包含正文。 */
data class RuleManifestEntry(
    val artifactId: String,
    val subscriptionId: String,
    val artifactVersionId: String,
    val centralHash: String,
    /** 目标正文 Hash：受管区块是区块 Hash，外置 Guidance 是具体文件 Hash。 */
    val targetFileHash: String,
    /** 外置 Guidance 的稳定项目相对路径；受管区块为空。 */
    val targetRelativePath: String? = null,
    /** 应用最后处理的 AGENTS 路由版本，不证明项目现场仍存在该入口。 */
    val agentsEntryHash: String? = null,
)

/** manifest 的确定性 UTF-8 字节和 SHA-256。 */
data class EncodedRuleManifest(val bytes: ByteArray, val contentHash: String)
