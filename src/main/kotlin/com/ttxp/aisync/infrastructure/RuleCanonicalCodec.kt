package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import com.ttxp.aisync.domain.ManagedCursorSettings
import com.ttxp.aisync.domain.ManagedClaudeSettings
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.DEFAULT_RULE_SUPPORTED_TOOLS
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import java.security.MessageDigest

/**
 * 编码旧式内联 Rule 快照，并兼容解码旧式与新版目录式 Rule 快照。
 *
 * 中央快照是应用内部 SSOT，不是 Codex、Cursor 或 Claude 的目标文件格式。编码刻意排除
 * [RuleDocument.sourcePath] 与 Codex 的绝对 [RuleToolOverlay.Codex.directoryScope]：这两项属于来源项目
 * 现场信息，若进入内容 Hash，同一规则复制到不同工作区会被误判成不同 Revision。Codex 的目录作用域
 * 将在创建项目订阅时由用户选择，跨工具转换仍由兼容性服务明确提示风险。[encode] 继续生成
 * schemaVersion 2，供旧调用链和兼容测试使用；[decode] 同时识别 schemaVersion 3，并从同一 Revision
 * 目录读取 `content.md` / `source.mdc`。新版写入统一由 [ManagedRuleSnapshotCodec] 完成。
 */
class RuleCanonicalCodec(
    private val objectMapper: ObjectMapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS),
) {
    /**
     * 编码 Rule 并计算 SHA-256。
     *
     * @param document 已完成解析的统一 Rule；正文不会被执行或改写。
     * @return 稳定 UTF-8 JSON 字节及对应小写十六进制 Hash。
     */
    fun encode(document: RuleDocument): CanonicalRuleContent {
        val root = objectMapper.createObjectNode()
        root.put("schemaVersion", LEGACY_INLINE_SCHEMA_VERSION)
        root.put("name", document.name)
        root.put("sourceTool", document.tool.name)
        root.put("commonBody", document.commonBody)
        root.put("applicationScope", document.applicationScope.name)
        document.originalText?.let { root.put("originalText", it) }
        root.set<ObjectNode>("overlay", encodeOverlay(document.overlay))
        val bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        // Rule 不需要 MCP 式脱敏；有来源原文时让中央 Revision Hash 与扫描文件 Hash 完全一致。
        // 手工构造或旧快照没有原文时退回 canonical JSON Hash，保持测试和兼容读取可用。
        val identityBytes = document.originalText?.toByteArray(Charsets.UTF_8) ?: bytes
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(identityBytes)
            .joinToString("") { "%02x".format(it) }
        return CanonicalRuleContent(bytes, hash)
    }

    /**
     * 从中央 canonical JSON 恢复统一 Rule。
     *
     * @param content 旧式 [encode] 结果或新版 Revision 目录中的 `rule.json`。
     * @param sourcePath 调用方用于追溯的虚拟或实际来源路径；快照自身不保存绝对路径。
     * @return 可供兼容性评估和目标格式生成使用的统一文档。
     * @throws IllegalArgumentException JSON、版本、枚举或 Overlay 结构损坏时抛出。
     */
    fun decode(content: ByteArray, sourcePath: Path): RuleDocument {
        val root = runCatching { objectMapper.readTree(content) }
            .getOrElse { error -> throw IllegalArgumentException("中央 Rule 快照 JSON 无效", error) }
        val schemaVersion = root.path("schemaVersion").asInt()
        require(root.isObject && schemaVersion in SUPPORTED_SCHEMA_VERSIONS) {
            "不支持的中央 Rule 快照版本"
        }
        val name = root.optionalText("name") ?: sourcePath.fileName.toString().substringBeforeLast('.')
        val tool = runCatching { ToolType.valueOf(root.requiredText("sourceTool")) }
            .getOrElse { throw IllegalArgumentException("中央 Rule 快照 sourceTool 无效") }
        val body = if (schemaVersion >= FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            val contentFile = root.requiredSafeFileName("contentFile")
            val contentPath = sourcePath.toAbsolutePath().normalize().parent.resolve(contentFile).normalize()
            require(contentPath.parent == sourcePath.toAbsolutePath().normalize().parent) { "中央 Rule contentFile 路径越界" }
            runCatching { java.nio.file.Files.readString(contentPath, Charsets.UTF_8) }
                .getOrElse { error -> throw IllegalArgumentException("中央 Rule content.md 不可读", error) }
        } else {
            root.requiredText("commonBody")
        }
        val overlay = decodeOverlay(tool, root.path("overlay"), sourcePath.toAbsolutePath().normalize())
        val supportedTools = if (schemaVersion >= FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            root.path("supportedTools").also { tools ->
                require(tools.isArray && tools.all(JsonNode::isTextual)) {
                    "中央 Rule supportedTools 必须是字符串数组"
                }
            }.map { node ->
                runCatching { ToolType.valueOf(node.asText()) }
                    .getOrElse { throw IllegalArgumentException("中央 Rule supportedTools 包含未知工具") }
            }.toSet()
        } else {
            // v1/v2 没有显式 supportedTools；必须冻结为当时真实存在的三端，不能随新枚举自动扩张。
            DEFAULT_RULE_SUPPORTED_TOOLS
        }
        val managedKind = if (schemaVersion >= FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            runCatching { ManagedRuleKind.valueOf(root.requiredText("kind")) }
                .getOrElse { throw IllegalArgumentException("中央 Rule kind 无效") }
        } else null
        val managedCursorSettings = if (schemaVersion >= FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            root.get("cursorSettings")?.let(::decodeManagedCursorSettings)
        } else null
        val managedClaudeSettings = if (schemaVersion >= FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            root.get("claudeSettings")?.let(::decodeManagedClaudeSettings)
        } else null
        val originalText = if (schemaVersion >= FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            root.optionalText("sourceFile")?.let { sourceFile ->
                val safeSourceFile = root.requiredSafeFileName("sourceFile")
                val originalPath = sourcePath.toAbsolutePath().normalize().parent.resolve(safeSourceFile).normalize()
                require(originalPath.parent == sourcePath.toAbsolutePath().normalize().parent) { "中央 Rule sourceFile 路径越界" }
                runCatching { java.nio.file.Files.readString(originalPath, Charsets.UTF_8) }
                    .getOrElse { error -> throw IllegalArgumentException("中央 Rule 原始来源文件不可读", error) }
            } ?: body.takeIf { tool == ToolType.CODEX }
        } else {
            root.optionalText("originalText")
        }
        return RuleDocument(
            name,
            tool,
            sourcePath.toAbsolutePath().normalize(),
            body,
            overlay,
            originalText = originalText,
            supportedTools = supportedTools,
            managedKind = managedKind,
            managedCursorSettings = managedCursorSettings,
            managedClaudeSettings = managedClaudeSettings,
            targetFileStem = root.optionalText("targetFileStem"),
            routingTitle = root.optionalText("routingTitle"),
            routingHeadingLevel = root.optionalText("routingHeadingLevel")?.let { value ->
                runCatching { RuleRoutingHeadingLevel.valueOf(value) }
                    .getOrElse { throw IllegalArgumentException("中央 Rule routingHeadingLevel 无效") }
            } ?: RuleRoutingHeadingLevel.LEVEL_1,
            routingSummary = root.optionalText("routingSummary"),
            applicationScope = root.optionalText("applicationScope")?.let { value ->
                runCatching { RuleApplicationScope.valueOf(value) }
                    .getOrElse { throw IllegalArgumentException("中央 Rule applicationScope 无效") }
            } ?: RuleApplicationScope.DEFAULT,
        )
    }

    /** 工具 Overlay 使用显式 kind，避免依赖 Kotlin sealed class 的不稳定序列化细节。 */
    private fun encodeOverlay(overlay: RuleToolOverlay): ObjectNode = objectMapper.createObjectNode().also { node ->
        when (overlay) {
            is RuleToolOverlay.Codex -> node.put("kind", ToolType.CODEX.name)
            is RuleToolOverlay.Cursor -> {
                node.put("kind", ToolType.CURSOR.name)
                overlay.description?.let { node.put("description", it) }
                node.set<ArrayNode>("globs", objectMapper.valueToTree(overlay.globs))
                overlay.alwaysApply?.let { node.put("alwaysApply", it) }
                node.set<ObjectNode>("unknownFrontmatter", stringMapNode(overlay.unknownFrontmatter))
            }
            is RuleToolOverlay.Claude -> {
                node.put("kind", ToolType.CLAUDE.name)
                node.put("localOnly", overlay.localOnly)
                node.set<ArrayNode>("paths", objectMapper.valueToTree(overlay.paths))
                node.set<ObjectNode>("unknownFrontmatter", stringMapNode(overlay.unknownFrontmatter))
            }
        }
    }

    /** 解码时同时校验 sourceTool 与 Overlay kind 一致，防止损坏快照产生错误转换。 */
    private fun decodeOverlay(tool: ToolType, node: JsonNode, sourcePath: Path): RuleToolOverlay {
        require(node.isObject && node.requiredText("kind") == tool.name) { "中央 Rule 快照 Overlay 类型不一致" }
        return when (tool) {
            ToolType.CODEX -> RuleToolOverlay.Codex(sourcePath.parent ?: sourcePath)
            ToolType.CURSOR -> RuleToolOverlay.Cursor(
                description = node.optionalText("description"),
                globs = node.stringArray("globs"),
                alwaysApply = node.get("alwaysApply")?.let {
                    require(it.isBoolean) { "中央 Rule 快照 alwaysApply 必须是布尔值" }
                    it.asBoolean()
                },
                unknownFrontmatter = node.stringMap("unknownFrontmatter"),
            )
            ToolType.CLAUDE -> RuleToolOverlay.Claude(
                localOnly = node.path("localOnly").also {
                    require(it.isBoolean) { "中央 Rule 快照 localOnly 必须是布尔值" }
                }.asBoolean(),
                paths = node.stringArray("paths"),
                unknownFrontmatter = node.stringMap("unknownFrontmatter"),
            )
        }
    }

    /** Map 按键排序后写入，保证来源字段声明顺序变化不会影响中央 Hash。 */
    private fun stringMapNode(values: Map<String, String>): ObjectNode = objectMapper.createObjectNode().also { node ->
        values.toSortedMap().forEach(node::put)
    }

    /** 读取必填字符串，不允许数字或布尔值被隐式转换。 */
    private fun JsonNode.requiredText(fieldName: String): String = path(fieldName)
        .takeIf { it.isTextual }
        ?.asText()
        ?: throw IllegalArgumentException("中央 Rule 快照缺少字符串字段 $fieldName")

    /** 读取可选字符串；字段存在但类型错误时拒绝快照。 */
    private fun JsonNode.optionalText(fieldName: String): String? = get(fieldName)?.let {
        require(it.isTextual) { "中央 Rule 快照 $fieldName 必须是字符串" }
        it.asText()
    }

    /** 外部正文和来源文件只能是快照根下的普通文件名，禁止绝对路径与父目录跳转。 */
    private fun JsonNode.requiredSafeFileName(fieldName: String): String = requiredText(fieldName).also { fileName ->
        val path = Path.of(fileName)
        require(path.nameCount == 1 && !path.isAbsolute && fileName !in setOf(".", "..")) {
            "中央 Rule $fieldName 不是安全文件名"
        }
    }

    /** 读取字符串数组；数组缺失或包含非字符串元素均视为快照损坏。 */
    private fun JsonNode.stringArray(fieldName: String): List<String> = path(fieldName).also {
        require(it.isArray && it.all(JsonNode::isTextual)) { "中央 Rule 快照 $fieldName 必须是字符串数组" }
    }.map(JsonNode::asText)

    /** 读取未知 frontmatter 字符串 Map，确保未来同格式写回不会静默丢字段。 */
    private fun JsonNode.stringMap(fieldName: String): Map<String, String> = path(fieldName).also {
        require(it.isObject && it.all { child -> child.isTextual }) {
            "中央 Rule 快照 $fieldName 必须是字符串对象"
        }
    }.properties().associate { it.key to it.value.asText() }

    /** 解码标准正文的 Cursor 目标设置；结构损坏时在规划前立即拒绝。 */
    private fun decodeManagedCursorSettings(node: JsonNode): ManagedCursorSettings {
        require(node.isObject) { "中央 Rule cursorSettings 必须是对象" }
        val globs = node.path("globs").also {
            require(it.isArray && it.all(JsonNode::isTextual)) { "中央 Rule cursorSettings.globs 必须是字符串数组" }
        }.map(JsonNode::asText)
        val fileName = node.requiredText("fileName")
        val filePath = Path.of(fileName)
        require(filePath.nameCount == 1 && !filePath.isAbsolute && fileName.endsWith(".mdc", ignoreCase = true)) {
            "中央 Rule Cursor 文件名无效"
        }
        return ManagedCursorSettings(
            fileName = fileName,
            // 标准 Rule 的手动/指定文件/始终应用模式会省略 description；旧快照仍可照常读取。
            description = node.optionalText("description"),
            globs = globs,
            alwaysApply = node.path("alwaysApply").also {
                require(it.isBoolean) { "中央 Rule cursorSettings.alwaysApply 必须是布尔值" }
            }.asBoolean(),
        ).normalizedForApplicationMode()
    }

    /** 解码 schema v6 起保存的 Claude 独立 Rule 文件设置。 */
    private fun decodeManagedClaudeSettings(node: JsonNode): ManagedClaudeSettings {
        require(node.isObject) { "中央 Rule claudeSettings 必须是对象" }
        val fileName = node.requiredText("fileName")
        val filePath = Path.of(fileName)
        require(filePath.nameCount == 1 && !filePath.isAbsolute && fileName.endsWith(".md", ignoreCase = true)) {
            "中央 Rule Claude 文件名无效"
        }
        return ManagedClaudeSettings(
            fileName = fileName,
            paths = node.stringArray("paths").also { paths ->
                require(paths.none(String::isBlank)) { "中央 Rule Claude paths 不能包含空白项" }
            },
        )
    }

    private companion object {
        /** 当前中央 Rule 快照结构版本；结构不兼容变更时必须递增。 */
        const val LEGACY_INLINE_SCHEMA_VERSION: Int = 2

        /** v3 把 Markdown 正文和原始 MDC 移出 JSON，便于直接查看并保留文件字节。 */
        const val FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION: Int = 3

        /** v8 增加 Codex AGENTS 引用标题的一至三级选择。 */
        const val EXTERNAL_CONTENT_SCHEMA_VERSION: Int = 8

        /** v1 没有 originalText；保留读取能力以便已有中央 Revision 可查看和重新导入。 */
        val SUPPORTED_SCHEMA_VERSIONS: IntRange = 1..EXTERNAL_CONTENT_SCHEMA_VERSION
    }
}

/**
 * 中央 Rule 编码结果。
 *
 * @property bytes 规范化 JSON UTF-8 内容，不包含项目绝对路径。
 * @property contentHash 有来源原文时为原文 UTF-8 字节 SHA-256；否则为 [bytes] 的 SHA-256。
 */
data class CanonicalRuleContent(
    val bytes: ByteArray,
    val contentHash: String,
)
