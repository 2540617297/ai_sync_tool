package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleParseResult
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path

/**
 * 解析 Codex AGENTS.md、Cursor `.mdc` 与 Claude Code Markdown Rule。
 *
 * 当前只解析 M4 所需的简单 YAML frontmatter：标量、内联字符串数组和 `- item` 块数组；未知字段
 * 以字符串形式保留。解析器不执行 Markdown 内容、不解析项目源码，也不写入文件。
 */
class RuleConfigurationParser {
    /**
     * 解析单个项目 Rule。
     *
     * @param tool 规则所属工具。
     * @param sourcePath 必须存在且可读的规则文件。
     * @return 公共正文、工具 Overlay 和可恢复警告。
     * @throws IllegalArgumentException 文件不存在，或以 `---` 开头但缺少结束分隔符时抛出。
     */
    fun parse(tool: ToolType, sourcePath: Path): RuleParseResult {
        val normalizedPath = sourcePath.toAbsolutePath().normalize()
        require(Files.isRegularFile(normalizedPath)) { "Rule 不是可读普通文件：$normalizedPath" }
        val text = Files.readString(normalizedPath)
        return parseText(tool, normalizedPath, text)
    }

    /**
     * 解析编辑器中的 Rule 文本而不要求先创建临时文件。
     *
     * @param tool 文本所属工具；Cursor 会解析 MDC frontmatter，Codex 直接按 Markdown 正文处理。
     * @param sourcePath 用于推导名称、Claude local 语义和错误追溯的逻辑路径，可以尚不存在。
     * @param text UTF-16 Kotlin 字符串；调用方从文件导入时必须先按 UTF-8 完整读取。
     * @return 与 [parse] 相同的结构化结果，不修改磁盘。
     * @throws IllegalArgumentException frontmatter 缺少结束分隔符等不可恢复语法错误。
     */
    fun parseText(tool: ToolType, sourcePath: Path, text: String): RuleParseResult {
        val normalizedPath = sourcePath.toAbsolutePath().normalize()
        val frontmatter = if (tool == ToolType.CODEX) {
            ParsedFrontmatter(emptyMap(), emptyMap(), text)
        } else {
            parseFrontmatter(text)
        }
        val warnings = mutableListOf<String>()
        val name = normalizedPath.fileName.toString().substringBeforeLast('.')
        val overlay = when (tool) {
            ToolType.CODEX -> RuleToolOverlay.Codex(normalizedPath.parent)
            ToolType.CURSOR -> buildCursorOverlay(frontmatter, warnings)
            ToolType.CLAUDE -> buildClaudeOverlay(normalizedPath, frontmatter, warnings)
        }
        return RuleParseResult(
            // 完整文本与结构化模型同时保留：结构化字段用于跨工具转换，原文用于同工具无损往返。
            document = RuleDocument(name, tool, normalizedPath, frontmatter.body, overlay, originalText = text),
            warnings = warnings.toList(),
        )
    }

    /** Cursor MDC 的 description/globs/alwaysApply 进入强类型字段，其余键原样保留。 */
    private fun buildCursorOverlay(
        frontmatter: ParsedFrontmatter,
        warnings: MutableList<String>,
    ): RuleToolOverlay.Cursor {
        val alwaysApplyText = frontmatter.scalars["alwaysApply"]
        val alwaysApply = alwaysApplyText?.toBooleanStrictOrNull()
        if (alwaysApplyText != null && alwaysApply == null) {
            warnings += "Cursor Rule 的 alwaysApply 必须是 true 或 false，当前值已保留但不会自动转换。"
        }
        val globs = frontmatter.lists["globs"]
            ?: frontmatter.scalars["globs"]?.let(::parseInlineList)
            ?: emptyList()
        val unknown = buildMap {
            frontmatter.scalars.filterKeys { it !in CURSOR_KNOWN_KEYS }.forEach(::put)
            frontmatter.lists.filterKeys { it !in CURSOR_KNOWN_KEYS }.forEach { (key, values) -> put(key, values.joinToString(",")) }
            if (alwaysApplyText != null && alwaysApply == null) put("alwaysApply", alwaysApplyText)
        }
        return RuleToolOverlay.Cursor(
            // 简化 YAML 解析器会把 `description:` 记录为空块列表；这里显式恢复为空字符串，
            // 区分“声明了空 description”和“完全没有 description”，避免同工具写回丢字段。
            description = frontmatter.scalars["description"]
                ?: "".takeIf { frontmatter.lists.containsKey("description") },
            globs = globs,
            alwaysApply = alwaysApply,
            unknownFrontmatter = unknown,
        )
    }

    /** Claude `paths` 进入作用域字段；CLAUDE.local.md 明确标记为仅本地。 */
    private fun buildClaudeOverlay(
        sourcePath: Path,
        frontmatter: ParsedFrontmatter,
        warnings: MutableList<String>,
    ): RuleToolOverlay.Claude {
        val paths = frontmatter.lists["paths"]
            ?: frontmatter.scalars["paths"]?.let(::parseInlineList)
            ?: emptyList()
        val localOnly = sourcePath.fileName.toString().equals("CLAUDE.local.md", ignoreCase = true)
        if (localOnly) warnings += "CLAUDE.local.md 是本地规则，默认禁止同步到其它项目。"
        val unknown = buildMap {
            frontmatter.scalars.filterKeys { it != "paths" }.forEach(::put)
            frontmatter.lists.filterKeys { it != "paths" }.forEach { (key, values) -> put(key, values.joinToString(",")) }
        }
        return RuleToolOverlay.Claude(localOnly, paths, unknown)
    }

    /**
     * 解析文件开头的简化 YAML frontmatter。
     *
     * 块数组只接受紧随 `key:` 的 `- value` 行；复杂嵌套对象作为未知标量保留为空文本并产生后续
     * 兼容性提示，而不是猜测其语义。
     */
    private fun parseFrontmatter(text: String): ParsedFrontmatter {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != "---") return ParsedFrontmatter(emptyMap(), emptyMap(), text)
        val closingIndex = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
            ?: throw IllegalArgumentException("Rule frontmatter 缺少结束分隔符 ---")
        val scalars = linkedMapOf<String, String>()
        val lists = linkedMapOf<String, MutableList<String>>()
        var activeListKey: String? = null
        lines.subList(1, closingIndex).forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("-") && activeListKey != null) {
                val item = trimmed.removePrefix("-").trim().trim('"', '\'')
                if (item.isNotEmpty()) lists.getOrPut(activeListKey) { mutableListOf() }.add(item)
            } else {
                val separator = trimmed.indexOf(':')
                if (separator > 0) {
                    val key = trimmed.substring(0, separator).trim()
                    val value = trimmed.substring(separator + 1).trim().trim('"', '\'')
                    if (value.isEmpty()) {
                        activeListKey = key
                        lists.putIfAbsent(key, mutableListOf())
                    } else {
                        activeListKey = null
                        scalars[key] = value
                    }
                } else if (trimmed.isNotEmpty() && !trimmed.startsWith('#')) {
                    activeListKey = null
                }
            }
        }
        val body = lines.drop(closingIndex + 1).joinToString("\n")
        return ParsedFrontmatter(scalars, lists.mapValues { it.value.toList() }, body)
    }

    /** 解析 `["a", "b"]` 或 `a,b` 形式的简单内联路径列表。 */
    private fun parseInlineList(value: String): List<String> = value
        .trim()
        .removePrefix("[")
        .removeSuffix("]")
        .split(',')
        .map { it.trim().trim('"', '\'') }
        .filter(String::isNotEmpty)

    /** frontmatter 中间表示，正文已经去掉开始和结束分隔符。 */
    private data class ParsedFrontmatter(
        val scalars: Map<String, String>,
        val lists: Map<String, List<String>>,
        val body: String,
    )

    private companion object {
        val CURSOR_KNOWN_KEYS = setOf("description", "globs", "alwaysApply")
    }
}
