package com.ttxp.aisync.adapter

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.RecognitionOwnership
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetMember
import com.ttxp.aisync.domain.ToolType
import java.util.UUID

/**
 * AI 最终 JSON 的 Schema、任务提示和严格解析器。
 *
 * CLI 原生 Schema 只能约束模型输出形状，不能证明路径安全。本解析器会再次限制数量、字符串长度、
 * 枚举和项目内相对路径，并为资产重新生成 UUID，拒绝让模型控制数据库身份。
 */
class AiRecognitionJsonCodec(private val mapper: ObjectMapper = ObjectMapper()) {
    /** 返回传给支持原生 Schema 的 CLI 的 JSON Schema。 */
    fun schemaJson(): String {
        /*
         * RUNTIME_STATE/LOCAL_STATE 仅为读取旧 SQLite 草稿保留，不再允许模型生成。运行参数文件
         * 应作为所属 Skill、工具包或其它逻辑资产的普通成员返回，不能仅凭文件名创建独立资产。
         */
        val kinds = RecognizedAssetKind.entries
            .filterNot { kind -> kind == RecognizedAssetKind.RUNTIME_STATE }
            .map(RecognizedAssetKind::name)
        val roles = RecognitionPathRole.entries
            .filterNot { role -> role == RecognitionPathRole.LOCAL_STATE }
            .map(RecognitionPathRole::name)
        val ownership = RecognitionOwnership.entries.map(RecognitionOwnership::name)
        val tools = ToolType.entries.map(ToolType::name)
        val schema = mapper.createObjectNode().apply {
            put("type", "object")
            put("additionalProperties", false)
            set<ObjectNode>("properties", mapper.createObjectNode().apply {
                set<ObjectNode>("projectFingerprint", textSchema())
                set<ObjectNode>("assetGroups", mapper.createObjectNode().apply {
                    put("type", "array")
                    put("maxItems", MAX_ASSETS)
                    set<ObjectNode>("items", mapper.createObjectNode().apply {
                        put("type", "object")
                        put("additionalProperties", false)
                        set<ObjectNode>("properties", mapper.createObjectNode().apply {
                            set<ObjectNode>("name", textSchema())
                            set<ObjectNode>("kind", enumSchema(kinds))
                            set<ObjectNode>("rootPath", nullableTextSchema())
                            set<ObjectNode>("members", mapper.createObjectNode().apply {
                                put("type", "array")
                                put("maxItems", MAX_MEMBERS_PER_ASSET)
                                set<ObjectNode>("items", mapper.createObjectNode().apply {
                                    put("type", "object")
                                    put("additionalProperties", false)
                                    set<ObjectNode>("properties", mapper.createObjectNode().apply {
                                        set<ObjectNode>("path", textSchema())
                                        set<ObjectNode>("role", enumSchema(roles))
                                        set<ObjectNode>("ownership", enumSchema(ownership))
                                        set<ObjectNode>("entryPoint", booleanSchema())
                                    })
                                    set<JsonNode>("required", mapper.valueToTree(listOf("path", "role", "ownership", "entryPoint")))
                                })
                            })
                            set<ObjectNode>("supportedTools", stringArraySchema(tools, 3))
                            set<ObjectNode>("confidence", mapper.createObjectNode().apply {
                                put("type", "number")
                                put("minimum", 0.0)
                                put("maximum", 1.0)
                            })
                            set<ObjectNode>("evidence", stringArraySchema(null, MAX_NOTES))
                            set<ObjectNode>("warnings", stringArraySchema(null, MAX_NOTES))
                        })
                        set<JsonNode>(
                            "required",
                            mapper.valueToTree(
                                listOf("name", "kind", "rootPath", "members", "supportedTools", "confidence", "evidence", "warnings"),
                            ),
                        )
                    })
                })
            })
            set<JsonNode>("required", mapper.valueToTree(listOf("projectFingerprint", "assetGroups")))
        }
        return mapper.writeValueAsString(schema)
    }

    /** 构造不包含密钥正文的识别任务。源码直读由 CLI 自己按需 Read/Grep，应用不先复制完整源码。 */
    fun buildPrompt(request: AiRecognitionCliRequest): String {
        val candidates = request.deterministicAssets.joinToString("\n") { asset ->
            "- ${asset.kind.name} | ${asset.rootRelativePath ?: "<cross-directory>"} | ${asset.name}"
        }
        val pathIndex = request.snapshotPaths.take(MAX_PROMPT_PATHS).joinToString("\n") { "- $it" }
        val accessInstruction = if (request.accessMode == com.ttxp.aisync.domain.AiAccessMode.DIRECT_SOURCE_READ) {
            "你必须使用 CLI 提供的只读文件工具或受只读沙箱约束的列举、搜索、读取命令，实际检查候选入口、清单和关键脚本/配置；不得只根据路径名称或本提示中的路径索引完成分类。"
        } else {
            "你只能依据本提示中的有界目录候选分析，不得尝试访问提示之外的项目路径。"
        }
        val scanScopeInstruction = request.scanScope.promptInstruction
        return """
            你正在为 AI Sync Tool 执行只读项目资产识别。
            $accessInstruction
            扫描范围要求：$scanScopeInstruction

            强制边界：
            1. 只允许读取文件、列举目录、搜索文本和读取元数据；源码直读模式可使用只读 shell 命令完成这些动作。
            2. 禁止修改或生成文件，禁止执行项目脚本、构建、测试、安装依赖、Git 写操作、网络、MCP、Hook 和外部业务工具。
            3. 每项结论必须使用项目根内 `/` 分隔的相对路径；禁止绝对路径、..、符号链接目标和项目根外路径。
            4. 区分 SKILL、MCP_CONFIG、MCP_RUNTIME、RULE、KNOWLEDGE、PROMPT、AGENT、TOOL_BUNDLE、OTHER、IGNORE。
            5. runtime-state.json、state.json、local-state.json、.env 等文件没有独立资产类型；位于 Skill、工具包或其它资产目录内时作为该资产普通成员，位于任何资产外时不要仅凭文件名创建资产组。
            6. 不要输出密钥、Token、密码、Authorization Header 或 .env 正文。
            7. 任意目录只要直接包含 SKILL.md，就优先识别为一个完整 SKILL，不受其上层目录命名影响。
            8. Skill 根内直属的 agents/openai.yaml 是 Skill 的展示与工具元数据，不是独立 AGENT；同根的 scripts、references、assets、evals 也默认属于该 Skill。只有存在独立编排入口且不属于任何 Skill 包时才识别 AGENT。
            9. 对每个候选至少核对其入口或清单；脚本/工具包必须阅读入口与代表性实现后再判断用途，证据中写明实际读取的相对路径。
            10. 最终只返回符合给定 JSON Schema 的对象，不要添加 Markdown 代码块或解释文字。

            扫描前项目指纹：${request.projectFingerprint}
            确定性候选：
            ${candidates.ifBlank { "- 无标准候选，请根据目录结构谨慎识别。" }}

            有界物理路径索引：
            ${pathIndex.ifBlank { "- 无" }}
        """.trimIndent()
    }

    /**
     * 解析直接模型 JSON 或 Cursor/Claude 的 JSON 外壳。
     *
     * @param rawText Adapter 取得的最终模型正文或 CLI JSON；最多解析调用方已保留的 8 MiB。
     * @param source 当前 CLI 对应来源。
     */
    fun parse(
        rawText: String,
        source: RecognitionSource,
        expectedProjectFingerprint: String? = null,
    ): List<RecognizedAsset> {
        require(rawText.isNotBlank()) { "AI CLI 没有返回结构化结果" }
        val root = parsePossiblyWrapped(rawText)
        expectedProjectFingerprint?.let { expected ->
            require(root.requiredText("projectFingerprint", 256) == expected) {
                "AI 结果项目指纹与本轮请求不一致"
            }
        }
        val groups = root.path("assetGroups")
        require(groups.isArray) { "AI 结果缺少 assetGroups 数组" }
        require(groups.size() <= MAX_ASSETS) { "AI 结果资产数量超过上限" }
        return groups.map { node -> parseAsset(node, source) }
    }

    private fun parseAsset(node: JsonNode, source: RecognitionSource): RecognizedAsset {
        require(node.isObject) { "AI 资产必须是对象" }
        val name = node.requiredText("name", MAX_NAME_LENGTH)
        val kind = enumValue<RecognizedAssetKind>(node.requiredText("kind", 64), "资产类型")
        val rootPath = node.get("rootPath")?.takeUnless(JsonNode::isNull)?.let { value ->
            require(value.isTextual) { "AI 资产 rootPath 必须是字符串或 null" }
            normalizeRelativePath(value.asText())
        }
        val membersNode = node.path("members")
        require(membersNode.isArray && membersNode.size() <= MAX_MEMBERS_PER_ASSET) { "AI 资产 members 无效或超过上限" }
        val members = membersNode.map { member ->
            require(member.isObject) { "AI 资产成员必须是对象" }
            RecognizedAssetMember(
                relativePath = normalizeRelativePath(member.requiredText("path", MAX_PATH_LENGTH)),
                role = enumValue(member.requiredText("role", 64), "路径角色"),
                ownership = enumValue(member.requiredText("ownership", 64), "所有权"),
                entryPoint = member.path("entryPoint").takeIf(JsonNode::isBoolean)?.asBoolean()
                    ?: throw IllegalArgumentException("AI 资产成员 entryPoint 必须是布尔值"),
            )
        }.distinctBy(RecognizedAssetMember::relativePath)
        require(members.isNotEmpty()) { "AI 资产必须至少包含一个成员路径" }
        rootPath?.let { root -> require(members.any { it.relativePath == root }) { "AI 资产根路径未出现在成员列表中" } }
        val confidence = node.path("confidence").takeIf(JsonNode::isNumber)?.asDouble()
            ?: throw IllegalArgumentException("AI 资产 confidence 必须是数字")
        require(confidence in 0.0..1.0) { "AI 资产 confidence 超出 0 到 1" }
        return RecognizedAsset(
            id = UUID.randomUUID().toString(),
            name = name,
            kind = kind,
            rootRelativePath = rootPath,
            members = members,
            supportedTools = parseStringArray(node.path("supportedTools"), 3).mapTo(linkedSetOf()) {
                enumValue<ToolType>(it, "目标工具")
            },
            source = source,
            confidence = confidence,
            evidence = parseStringArray(node.path("evidence"), MAX_NOTES),
            warnings = parseStringArray(node.path("warnings"), MAX_NOTES),
        )
    }

    private fun parsePossiblyWrapped(rawText: String): JsonNode {
        val cleaned = rawText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        runCatching { mapper.readTree(cleaned) }.getOrNull()?.let { parsed ->
            extractStructuredNode(parsed)?.let { return it }
        }
        // Cursor stream-json 和部分 Codex 输出是一行一个独立 JSON 事件；从末尾反查可优先命中终态。
        cleaned.lineSequence().toList().asReversed().forEach { line ->
            val parsedLine = runCatching { mapper.readTree(line.trim()) }.getOrNull() ?: return@forEach
            extractStructuredNode(parsedLine)?.let { return it }
        }
        throw IllegalArgumentException("AI CLI JSON 外壳中没有找到结构化结果")
    }

    private fun extractStructuredNode(node: JsonNode): JsonNode? {
        if (node.isObject && node.path("assetGroups").isArray) return node
        for (field in listOf("structured_output", "structuredOutput", "result")) {
            val child = node.get(field) ?: continue
            if (child.isObject) extractStructuredNode(child)?.let { return it }
            if (child.isTextual) runCatching { parsePossiblyWrapped(child.asText()) }.getOrNull()?.let { return it }
        }
        if (node.isArray) node.reversed().forEach { child -> extractStructuredNode(child)?.let { return it } }
        return null
    }

    private fun normalizeRelativePath(value: String): String {
        val normalized = value.trim().replace('\\', '/')
        require(normalized == "." || normalized.isNotBlank()) { "AI 路径不能为空" }
        if (normalized == ".") return normalized
        require(!normalized.startsWith('/') && !DRIVE_PREFIX.matches(normalized)) { "AI 路径不能是绝对路径：$normalized" }
        require(normalized.split('/').none { it.isBlank() || it == ".." || it == "." }) {
            "AI 路径包含越界或空片段：$normalized"
        }
        require(normalized.length <= MAX_PATH_LENGTH) { "AI 路径超过长度上限" }
        return normalized
    }

    private fun parseStringArray(node: JsonNode, maxItems: Int): List<String> {
        require(node.isArray && node.size() <= maxItems) { "AI 字符串数组无效或超过上限" }
        return node.map { value ->
            require(value.isTextual && value.asText().length <= MAX_NOTE_LENGTH) { "AI 字符串数组包含无效内容" }
            value.asText()
        }
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String, label: String): T =
        enumValues<T>().firstOrNull { it.name == value } ?: throw IllegalArgumentException("AI $label 不支持：$value")

    private fun JsonNode.requiredText(field: String, maxLength: Int): String {
        val value = path(field)
        require(value.isTextual && value.asText().isNotBlank() && value.asText().length <= maxLength) {
            "AI 字段 $field 不是有效字符串"
        }
        return value.asText()
    }

    private fun textSchema(): ObjectNode = mapper.createObjectNode().apply { put("type", "string") }
    private fun booleanSchema(): ObjectNode = mapper.createObjectNode().apply { put("type", "boolean") }
    private fun nullableTextSchema(): ObjectNode = mapper.createObjectNode().apply {
        set<JsonNode>("type", mapper.valueToTree(listOf("string", "null")))
    }
    private fun enumSchema(values: List<String>): ObjectNode = textSchema().apply {
        set<JsonNode>("enum", mapper.valueToTree(values))
    }
    private fun stringArraySchema(enumValues: List<String>?, maxItems: Int): ObjectNode = mapper.createObjectNode().apply {
        put("type", "array")
        put("maxItems", maxItems)
        set<ObjectNode>("items", if (enumValues == null) textSchema() else enumSchema(enumValues))
    }

    private companion object {
        const val MAX_ASSETS = 500
        const val MAX_MEMBERS_PER_ASSET = 500
        const val MAX_NOTES = 50
        const val MAX_NAME_LENGTH = 200
        const val MAX_PATH_LENGTH = 2_000
        const val MAX_NOTE_LENGTH = 2_000
        const val MAX_PROMPT_PATHS = 4_000
        val DRIVE_PREFIX = Regex("^[A-Za-z]:.*")
    }
}
