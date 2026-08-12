package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.CursorRuleApplicationMode
import com.ttxp.aisync.domain.DEFAULT_RULE_SUPPORTED_TOOLS
import com.ttxp.aisync.domain.ManagedCursorSettings
import com.ttxp.aisync.domain.ManagedClaudeSettings
import com.ttxp.aisync.domain.ManagedRuleContent
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale

/**
 * 编解码新版目录式 Rule Revision：结构写入 `rule.json`，Markdown 正文写入 `content.md`。
 *
 * 原始 Cursor MDC 额外保存 `source.mdc`；schema v4 起它与标准 Rule 一样，把规范化 `rule.json`
 * 纳入 Revision 身份；schema v5 再纳入 Codex 应用范围。`source.mdc` 本身仍逐字节保存，
 * 写回 Cursor 时不会因跨工具配置而被重写。制品库不再维护独立 Rule 标签。
 */
class ManagedRuleSnapshotCodec(
    private val parser: RuleConfigurationParser = RuleConfigurationParser(),
    private val legacyCodec: RuleCanonicalCodec = RuleCanonicalCodec(),
    private val objectMapper: ObjectMapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS),
) {
    /**
     * 从已落盘 Revision 重新计算中央 Rule 的内容身份。
     *
     * schema v4 的 Hash 覆盖 `rule.json + NUL + 权威内容`；schema v3 原始 MDC 保持只覆盖 `source.mdc`
     * 的兼容算法，旧版继续按 canonical JSON 重编码计算。执行器在写项目之前调用本方法，可发现中央
     * 目录或跨工具配置被外部修改。
     *
     * @param storagePath 单个不可变 Revision 目录，必须包含合法 `rule.json` 及其声明的内容文件。
     * @return 与 [encode] 创建 Revision 时完全相同的小写 SHA-256。
     */
    fun calculateContentHash(storagePath: Path): String {
        val normalized = storagePath.toAbsolutePath().normalize()
        val rulePath = normalized.resolve(RULE_FILE_NAME)
        require(Files.isRegularFile(rulePath)) { "中央 Rule 快照缺少 $RULE_FILE_NAME：$normalized" }
        val ruleBytes = Files.readAllBytes(rulePath)
        val root = runCatching { objectMapper.readTree(ruleBytes) }
            .getOrElse { error -> throw IllegalArgumentException("中央 Rule 快照 JSON 无效", error) }
        val schemaVersion = root.path("schemaVersion").asInt()
        if (schemaVersion < FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            return legacyCodec.encode(legacyCodec.decode(ruleBytes, rulePath)).contentHash
        }
        require(schemaVersion in SUPPORTED_EXTERNAL_SCHEMA_VERSIONS) {
            "不支持的中央 Rule 管理快照版本：$schemaVersion"
        }
        val kind = runCatching { ManagedRuleKind.valueOf(root.requiredText("kind")) }
            .getOrElse { throw IllegalArgumentException("中央 Rule kind 无效") }
        return when (kind) {
            ManagedRuleKind.CURSOR_MDC -> {
                val source = normalized.resolve(SOURCE_MDC_FILE_NAME)
                require(Files.isRegularFile(source)) { "中央 Cursor Rule 快照缺少 $SOURCE_MDC_FILE_NAME" }
                val sourceBytes = Files.readAllBytes(source)
                // v3 的持久化身份已经进入数据库，读取时必须保留旧算法；v4 才把跨工具配置纳入身份。
                if (schemaVersion == FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) hash(sourceBytes)
                else hash(ruleBytes + byteArrayOf(0) + sourceBytes)
            }
            ManagedRuleKind.STANDARD_TEXT -> {
                val content = normalized.resolve(CONTENT_FILE_NAME)
                require(Files.isRegularFile(content)) { "中央标准 Rule 快照缺少 $CONTENT_FILE_NAME" }
                hash(ruleBytes + byteArrayOf(0) + Files.readAllBytes(content))
            }
        }
    }

    /**
     * 将编辑草稿编码成可以整体写入中央对象目录的文件集合。
     *
     * @param draft 已由界面收集的草稿；方法仍执行全部业务校验，不能信任 UI。
     * @return 文件字节、Revision Hash 和可供后续兼容规划使用的统一文档。
     * @throws IllegalArgumentException 标题/正文/目标工具、MDC 语法或 Cursor 文件名无效时抛出。
     */
    fun encode(draft: ManagedRuleDraft): EncodedManagedRuleSnapshot {
        require(draft.title.isNotBlank()) { "Rule 名称不能为空" }
        require(draft.content.isNotBlank()) { "Rule 内容不能为空" }
        require(draft.supportedTools.isNotEmpty()) { "至少选择一个适用工具" }
        require('\u0000' !in draft.routingTitle && '\n' !in draft.routingTitle && '\r' !in draft.routingTitle &&
            draft.routingTitle.trim().length <= MAX_ROUTING_TITLE_LENGTH
        ) {
            "AGENTS 标题不能包含换行或 NUL，且最多 $MAX_ROUTING_TITLE_LENGTH 个字符"
        }
        require('\u0000' !in draft.routingSummary && draft.routingSummary.trim().length <= MAX_ROUTING_SUMMARY_LENGTH) {
            "AGENTS 概要不能包含 NUL，且最多 $MAX_ROUTING_SUMMARY_LENGTH 个字符"
        }
        validateTargetFileStem(resolveTargetFileStem(draft))

        return when (draft.kind) {
            ManagedRuleKind.CURSOR_MDC -> encodeCursorSource(draft)
            ManagedRuleKind.STANDARD_TEXT -> encodeStandardText(draft)
        }
    }

    /**
     * 读取新版 v3 或既有 v1/v2 Revision。
     *
     * 旧快照没有路由标题和 supportedTools，调用方应结合制品元数据展示；这里沿用旧版三端兼容策略，
     * 返回全部工具作为候选，但真正能否转换仍由 RuleCompatibilityService 判断。
     */
    fun decode(revision: ArtifactRevision): ManagedRuleContent {
        val ruleFile = revision.storagePath.resolve(RULE_FILE_NAME)
        require(Files.isRegularFile(ruleFile)) { "中央 Rule 快照缺少 $RULE_FILE_NAME：${revision.storagePath}" }
        val root = runCatching { objectMapper.readTree(Files.readAllBytes(ruleFile)) }
            .getOrElse { error -> throw IllegalArgumentException("中央 Rule 快照 JSON 无效", error) }
        val schemaVersion = root.path("schemaVersion").asInt()
        val document = legacyCodec.decode(Files.readAllBytes(ruleFile), ruleFile)
        if (schemaVersion < FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION) {
            val kind = if (document.tool == ToolType.CURSOR) ManagedRuleKind.CURSOR_MDC else ManagedRuleKind.STANDARD_TEXT
            return ManagedRuleContent(
                kind = kind,
                content = document.originalText ?: document.commonBody,
                document = document,
                // 旧快照缺少显式目标集合；新增 Agent 后仍只能保留原三端语义，禁止升级时自动扩张。
                supportedTools = DEFAULT_RULE_SUPPORTED_TOOLS,
                cursorSettings = (document.overlay as? RuleToolOverlay.Cursor)?.let { overlay ->
                    ManagedCursorSettings(
                        fileName = "${document.name}.mdc",
                        description = overlay.description,
                        globs = overlay.globs,
                        alwaysApply = overlay.alwaysApply ?: false,
                    )
                },
                claudeSettings = (document.overlay as? RuleToolOverlay.Claude)?.let { overlay ->
                    ManagedClaudeSettings("${document.name}.md", overlay.paths)
                },
            )
        }

        require(schemaVersion in SUPPORTED_EXTERNAL_SCHEMA_VERSIONS) {
            "不支持的中央 Rule 管理快照版本：$schemaVersion"
        }
        val kind = runCatching { ManagedRuleKind.valueOf(root.requiredText("kind")) }
            .getOrElse { throw IllegalArgumentException("中央 Rule kind 无效") }
        val supportedToolsNode = root.path("supportedTools")
        require(supportedToolsNode.isArray && supportedToolsNode.all(JsonNode::isTextual)) {
            "中央 Rule supportedTools 必须是字符串数组"
        }
        val supportedTools = supportedToolsNode.map { node ->
            runCatching { ToolType.valueOf(node.asText()) }
                .getOrElse { throw IllegalArgumentException("中央 Rule supportedTools 包含未知工具") }
        }.toSet()
        val contentFile = if (kind == ManagedRuleKind.CURSOR_MDC) SOURCE_MDC_FILE_NAME else CONTENT_FILE_NAME
        val contentPath = revision.storagePath.resolve(contentFile).normalize()
        require(contentPath.parent == revision.storagePath.toAbsolutePath().normalize()) { "中央 Rule 内容路径越界" }
        val content = Files.readString(contentPath, StandardCharsets.UTF_8)
        return ManagedRuleContent(
            kind = kind,
            content = content,
            document = document,
            supportedTools = supportedTools,
            cursorSettings = root.get("cursorSettings")?.let(::decodeCursorSettings),
            claudeSettings = root.get("claudeSettings")?.let(::decodeClaudeSettings),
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

    /**
     * 原始 MDC 保持原始字节和 frontmatter，并允许把统一正文投影到其它工具。
     *
     * Cursor 始终是必选目标，因为该维护形态以 Cursor 源码为权威；Codex/Claude 仅消费解析后的正文和
     * 可映射作用域，不得反向改写 [ManagedRuleDraft.content] 中的原始 MDC 表达。
     */
    private fun encodeCursorSource(draft: ManagedRuleDraft): EncodedManagedRuleSnapshot {
        require(ToolType.CURSOR in draft.supportedTools) { "原始 Cursor MDC 必须保留 Cursor 目标" }
        require(draft.cursorSettings == null) { "原始 MDC 的 Cursor 设置必须直接编辑源码 frontmatter" }
        require(draft.claudeSettings == null) { "原始 MDC 的 Claude 设置由来源 frontmatter 转换，不单独维护" }
        val logicalPath = draft.sourcePath ?: Path.of("imported-rule.mdc")
        val parsed = parser.parseText(ToolType.CURSOR, logicalPath, draft.content)
        val cursorOverlay = parsed.document.overlay as RuleToolOverlay.Cursor
        // 原始 MDC 的智能说明是 Cursor 与 Codex 可以安全共享的同一条自然语言路由语义。源码编辑后
        // 必须重新解析，而不能继续沿用导入时缓存的旧概要；其它三种 Cursor 模式仍保留用户的 Codex 概要。
        val routingSummary = cursorOverlay.intelligentApplicationDescription() ?: draft.routingSummary.trim()
        val routingTitle = resolveRoutingTitle(draft)
        val sourceBytes = draft.content.toByteArray(StandardCharsets.UTF_8)
        val bodyBytes = parsed.document.commonBody.toByteArray(StandardCharsets.UTF_8)
        val root = baseRoot(
            kind = ManagedRuleKind.CURSOR_MDC,
            sourceTool = ToolType.CURSOR,
            supportedTools = draft.supportedTools,
            contentFile = CONTENT_FILE_NAME,
            routingTitle = routingTitle,
            routingHeadingLevel = draft.routingHeadingLevel,
            routingSummary = routingSummary,
            applicationScope = draft.applicationScope,
            targetFileStem = resolveTargetFileStem(draft),
        )
        root.put("sourceFile", SOURCE_MDC_FILE_NAME)
        root.set<ObjectNode>("overlay", encodeOverlay(parsed.document.overlay))
        val ruleBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        return EncodedManagedRuleSnapshot(
            files = linkedMapOf(
                RULE_FILE_NAME to ruleBytes,
                CONTENT_FILE_NAME to bodyBytes,
                SOURCE_MDC_FILE_NAME to sourceBytes,
            ),
            contentHash = hash(ruleBytes + byteArrayOf(0) + sourceBytes),
            document = parsed.document.copy(
                supportedTools = draft.supportedTools,
                managedKind = ManagedRuleKind.CURSOR_MDC,
                routingTitle = routingTitle,
                routingHeadingLevel = draft.routingHeadingLevel,
                routingSummary = routingSummary,
                applicationScope = draft.applicationScope,
                targetFileStem = resolveTargetFileStem(draft),
            ),
        )
    }

    /** 标准正文保持 Markdown 原文；目标工具设置写入结构 JSON 并参与 Revision Hash。 */
    private fun encodeStandardText(draft: ManagedRuleDraft): EncodedManagedRuleSnapshot {
        val targetFileStem = resolveTargetFileStem(draft)
        val routingTitle = resolveRoutingTitle(draft)
        val cursorSettings = if (ToolType.CURSOR in draft.supportedTools) {
            requireNotNull(draft.cursorSettings) { "适用 Cursor 时必须填写 Cursor 设置" }
                .copy(fileName = "$targetFileStem.mdc")
                .also(::validateCursorSettings)
        } else {
            require(draft.cursorSettings == null) { "未选择 Cursor 时不能保存 Cursor 设置" }
            null
        }
        val claudeSettings = if (ToolType.CLAUDE in draft.supportedTools) {
            draft.claudeSettings?.copy(fileName = "$targetFileStem.md")?.also(::validateClaudeSettings)
        } else {
            require(draft.claudeSettings == null) { "未选择 Claude Code 时不能保存 Claude 设置" }
            null
        }
        val logicalPath = draft.sourcePath ?: Path.of("content.md")
        // 从 CLAUDE.md/CLAUDE.local.md 导入时保留 Claude 的 localOnly 与 paths 语义；其它普通 Markdown
        // 采用 Codex 形态作为无 frontmatter 的中性正文。这样重构管理格式不会削弱既有本地规则边界。
        val sourceTool = if (logicalPath.fileName.toString().startsWith("CLAUDE", ignoreCase = true)) {
            ToolType.CLAUDE
        } else {
            ToolType.CODEX
        }
        val document = parser.parseText(sourceTool, logicalPath, draft.content).document.copy(name = "managed-rule")
        val root = baseRoot(
            kind = ManagedRuleKind.STANDARD_TEXT,
            sourceTool = sourceTool,
            supportedTools = draft.supportedTools,
            contentFile = CONTENT_FILE_NAME,
            routingTitle = routingTitle,
            routingHeadingLevel = draft.routingHeadingLevel,
            routingSummary = draft.routingSummary.trim(),
            applicationScope = draft.applicationScope,
            targetFileStem = targetFileStem,
        )
        root.set<ObjectNode>("overlay", encodeOverlay(document.overlay))
        cursorSettings?.let { root.set<ObjectNode>("cursorSettings", encodeCursorSettings(it)) }
        claudeSettings?.let { root.set<ObjectNode>("claudeSettings", encodeClaudeSettings(it)) }
        val ruleBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
        val contentBytes = draft.content.toByteArray(StandardCharsets.UTF_8)
        val identityBytes = ruleBytes + byteArrayOf(0) + contentBytes
        return EncodedManagedRuleSnapshot(
            files = linkedMapOf(RULE_FILE_NAME to ruleBytes, CONTENT_FILE_NAME to contentBytes),
            contentHash = hash(identityBytes),
            document = document.copy(
                supportedTools = draft.supportedTools,
                managedKind = ManagedRuleKind.STANDARD_TEXT,
                managedCursorSettings = cursorSettings,
                managedClaudeSettings = claudeSettings,
                targetFileStem = targetFileStem,
                routingTitle = routingTitle,
                routingHeadingLevel = draft.routingHeadingLevel,
                routingSummary = draft.routingSummary.trim(),
                applicationScope = draft.applicationScope,
            ),
        )
    }

    /** 构造当前版本公共 JSON；文件名固定且不接受用户路径，降低快照读取时的路径攻击面。 */
    private fun baseRoot(
        kind: ManagedRuleKind,
        sourceTool: ToolType,
        supportedTools: Set<ToolType>,
        contentFile: String,
        routingTitle: String?,
        routingHeadingLevel: RuleRoutingHeadingLevel,
        routingSummary: String?,
        applicationScope: RuleApplicationScope,
        targetFileStem: String,
    ): ObjectNode = objectMapper.createObjectNode().also { root ->
        root.put("schemaVersion", EXTERNAL_CONTENT_SCHEMA_VERSION)
        root.put("kind", kind.name)
        root.put("sourceTool", sourceTool.name)
        root.put("contentFile", contentFile)
        routingTitle?.let { root.put("routingTitle", it) }
        root.put("routingHeadingLevel", routingHeadingLevel.name)
        routingSummary?.let { root.put("routingSummary", it) }
        root.put("applicationScope", applicationScope.name)
        root.put("targetFileStem", targetFileStem)
        root.set<ArrayNode>(
            "supportedTools",
            objectMapper.createArrayNode().also { array ->
                supportedTools.sortedBy(ToolType::ordinal).forEach { array.add(it.name) }
            },
        )
    }

    /** 编码旧规划器仍需理解的强类型 Overlay。 */
    private fun encodeOverlay(overlay: RuleToolOverlay): ObjectNode = objectMapper.createObjectNode().also { node ->
        when (overlay) {
            is RuleToolOverlay.Codex -> node.put("kind", ToolType.CODEX.name)
            is RuleToolOverlay.Cursor -> {
                node.put("kind", ToolType.CURSOR.name)
                overlay.description?.let { node.put("description", it) }
                node.set<ArrayNode>("globs", objectMapper.valueToTree(overlay.globs))
                overlay.alwaysApply?.let { node.put("alwaysApply", it) }
                node.set<ObjectNode>(
                    "unknownFrontmatter",
                    objectMapper.createObjectNode().also { unknown ->
                        overlay.unknownFrontmatter.toSortedMap().forEach(unknown::put)
                    },
                )
            }
            is RuleToolOverlay.Claude -> {
                node.put("kind", ToolType.CLAUDE.name)
                node.put("localOnly", overlay.localOnly)
                node.set<ArrayNode>("paths", objectMapper.valueToTree(overlay.paths))
                node.set<ObjectNode>("unknownFrontmatter", objectMapper.createObjectNode())
            }
        }
    }

    /** Cursor 设置使用显式字段，避免 UI 文案或 Kotlin 序列化实现变化破坏快照格式。 */
    private fun encodeCursorSettings(settings: ManagedCursorSettings): ObjectNode =
        objectMapper.createObjectNode().also { node ->
            node.put("fileName", settings.fileName)
            // 手动、指定文件和始终应用模式必须省略 description；写空字符串仍会改变 Cursor 的模式判断。
            settings.description?.let { node.put("description", it) }
            node.set<ArrayNode>("globs", objectMapper.valueToTree(settings.globs))
            node.put("alwaysApply", settings.alwaysApply)
        }

    /** 解码并校验 Cursor 设置；损坏快照不能进入后续同步规划。 */
    private fun decodeCursorSettings(node: JsonNode): ManagedCursorSettings {
        require(node.isObject) { "中央 Rule cursorSettings 必须是对象" }
        val globsNode = node.path("globs")
        require(globsNode.isArray && globsNode.all(JsonNode::isTextual)) { "中央 Rule globs 必须是字符串数组" }
        val settings = ManagedCursorSettings(
            fileName = node.requiredText("fileName"),
            // schema v3-v5 的旧快照始终有 description；新快照按 Cursor 模式省略时仍可兼容读取。
            description = node.optionalText("description"),
            globs = globsNode.map(JsonNode::asText),
            alwaysApply = node.path("alwaysApply").also {
                require(it.isBoolean) { "中央 Rule alwaysApply 必须是布尔值" }
            }.asBoolean(),
        ).normalizedForApplicationMode()
        validateCursorSettings(settings)
        return settings
    }

    /** Claude 设置显式编码文件名与 paths，保证目标路径和作用域进入 Revision Hash。 */
    private fun encodeClaudeSettings(settings: ManagedClaudeSettings): ObjectNode =
        objectMapper.createObjectNode().also { node ->
            node.put("fileName", settings.fileName)
            node.set<ArrayNode>("paths", objectMapper.valueToTree(settings.paths))
        }

    /** 解码并校验 Claude 独立 Rule 设置；损坏路径不得进入同步规划。 */
    private fun decodeClaudeSettings(node: JsonNode): ManagedClaudeSettings {
        require(node.isObject) { "中央 Rule claudeSettings 必须是对象" }
        val pathsNode = node.path("paths")
        require(pathsNode.isArray && pathsNode.all(JsonNode::isTextual)) { "中央 Rule Claude paths 必须是字符串数组" }
        return ManagedClaudeSettings(
            fileName = node.requiredText("fileName"),
            paths = pathsNode.map(JsonNode::asText),
        ).also(::validateClaudeSettings)
    }

    /**
     * 解析三端共用文件主体。新编辑器显式提交；测试夹具或导入旧草稿缺失时优先沿用已有目标文件名，
     * 最后才由内部 title 兼容字段生成安全值。返回值不含扩展名，后续由各工具协议补齐。
     */
    private fun resolveTargetFileStem(draft: ManagedRuleDraft): String {
        val explicit = draft.targetFileStem?.trim()?.takeIf(String::isNotEmpty)
        val existing = draft.cursorSettings?.fileName?.substringBeforeLast('.')
            ?: draft.claudeSettings?.fileName?.substringBeforeLast('.')
        val source = explicit ?: existing ?: draft.title
        val normalized = source.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('.', '-', '_')
            .take(MAX_TARGET_FILE_STEM_LENGTH)
        return normalized.ifEmpty { "rule-${hash(source.toByteArray()).take(12)}" }
    }

    /**
     * 解析 Codex `AGENTS.md` 的人类可读标题。
     *
     * 新编辑器显式提交独立标题；旧调用方、旧测试夹具或未选择 Codex 的草稿可能仍为空，此时回退到
     * 已经过路径安全化的 Rule 名称。标题只进入 Revision 和 AGENTS 条目，不影响 Guidance 文件路径。
     */
    private fun resolveRoutingTitle(draft: ManagedRuleDraft): String = draft.routingTitle
        .trim()
        .takeIf(String::isNotEmpty)
        ?: resolveTargetFileStem(draft)

    /** Rule 名称会作为共享文件主体使用，只能是一层安全名称；目录和扩展名由目标工具固定生成。 */
    private fun validateTargetFileStem(stem: String) {
        require(stem.isNotBlank() && stem.length <= MAX_TARGET_FILE_STEM_LENGTH) { "Rule 名称不能为空且最多 64 个字符" }
        require(stem.none { it == '/' || it == '\\' } && Path.of(stem).nameCount == 1 && !Path.of(stem).isAbsolute) {
            "Rule 名称不能包含目录"
        }
        require(Regex("[a-z0-9][a-z0-9._-]*").matches(stem)) {
            "Rule 名称只能包含小写字母、数字、点、短横线和下划线"
        }
    }

    /** 保证生成的 MDC 始终位于 `.cursor/rules` 一层目录内。 */
    private fun validateCursorSettings(settings: ManagedCursorSettings) {
        val path = Path.of(settings.fileName)
        require(path.nameCount == 1 && !path.isAbsolute && settings.fileName.endsWith(".mdc", ignoreCase = true)) {
            "Cursor 目标文件名必须是不含目录的 .mdc 文件"
        }
        require(settings.globs.none(String::isBlank)) { "Cursor globs 不能包含空白项" }
        when (settings.applicationMode) {
            CursorRuleApplicationMode.ALWAYS -> {
                require(settings.description == null && settings.globs.isEmpty()) {
                    "始终应用模式不能同时声明 Cursor description 或 globs"
                }
            }
            CursorRuleApplicationMode.SPECIFIC_FILES -> {
                require(settings.description == null && settings.globs.isNotEmpty()) {
                    "指定文件模式必须只声明 Cursor globs"
                }
            }
            CursorRuleApplicationMode.INTELLIGENT -> {
                require(!settings.description.isNullOrBlank() && settings.globs.isEmpty()) {
                    "智能应用模式必须只声明 Cursor description"
                }
            }
            CursorRuleApplicationMode.MANUAL -> {
                require(settings.description == null && settings.globs.isEmpty()) {
                    "手动应用模式不能声明 Cursor description 或 globs"
                }
            }
        }
    }

    /** Claude 文件必须位于 `.claude/rules` 内部；paths 空列表代表官方的无条件加载模式。 */
    private fun validateClaudeSettings(settings: ManagedClaudeSettings) {
        val path = Path.of(settings.fileName)
        require(path.nameCount == 1 && !path.isAbsolute && settings.fileName.endsWith(".md", ignoreCase = true)) {
            "Claude 目标文件名必须是不含目录的 .md 文件"
        }
        require(settings.paths.none(String::isBlank)) { "Claude paths 不能包含空白项" }
    }

    /** 读取必填字符串并拒绝 JSON 的隐式类型转换。 */
    private fun JsonNode.requiredText(fieldName: String): String = path(fieldName)
        .takeIf(JsonNode::isTextual)
        ?.asText()
        ?: throw IllegalArgumentException("中央 Rule 快照缺少字符串字段 $fieldName")

    /** 可选字符串存在时必须保持字符串类型，禁止损坏快照被 Jackson 隐式转换。 */
    private fun JsonNode.optionalText(fieldName: String): String? = get(fieldName)?.let { value ->
        require(value.isTextual) { "中央 Rule 快照 $fieldName 必须是字符串" }
        value.asText()
    }

    /** 使用固定 UTF-8 字节计算小写 SHA-256。 */
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private companion object {
        /** v8 增加 Codex AGENTS 引用标题的一至三级选择。 */
        const val EXTERNAL_CONTENT_SCHEMA_VERSION: Int = 8
        const val FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION: Int = 3
        val SUPPORTED_EXTERNAL_SCHEMA_VERSIONS: IntRange = FIRST_EXTERNAL_CONTENT_SCHEMA_VERSION..EXTERNAL_CONTENT_SCHEMA_VERSION
        const val RULE_FILE_NAME: String = "rule.json"
        const val CONTENT_FILE_NAME: String = "content.md"
        const val SOURCE_MDC_FILE_NAME: String = "source.mdc"
        /** 防止标准 Rule 把无界说明复制进每个项目 AGENTS 入口。 */
        const val MAX_ROUTING_SUMMARY_LENGTH: Int = 500
        /** 标题用于单行 Markdown 一至三级标题，限制长度以避免 AGENTS 导航被异常输入撑开。 */
        const val MAX_ROUTING_TITLE_LENGTH: Int = 120
        /** 三端共同文件主体长度上限，与目标路径策略保持一致。 */
        const val MAX_TARGET_FILE_STEM_LENGTH: Int = 64
    }
}

/**
 * 一次中央 Rule 编码结果。
 *
 * @property files 必须作为一个目录整体落盘的文件集合。
 * @property contentHash Revision 去重身份；v4 统一为配置与权威内容联合 Hash。
 * @property document 兼容性预览所需统一文档，包含当前版本化路由配置。
 */
data class EncodedManagedRuleSnapshot(
    val files: Map<String, ByteArray>,
    val contentHash: String,
    val document: RuleDocument,
)
