package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.security.MessageDigest

/**
 * 把中央统一 Rule 渲染为目标工具接受的单文件文本。
 *
 * 渲染器不访问文件系统、不执行 Markdown，也不决定是否允许跨工具转换；调用方必须先使用
 * `RuleCompatibilityService` 评估并展示警告。对于同工具目标，已知和未知 frontmatter 均保留；
 * 跨工具时只映射 Cursor `globs` 与 Claude `paths` 这组近似字段，其它工具专属字段不猜测转换。
 */
class RuleTargetFormatRenderer {
    /**
     * 渲染 Codex/Claude 共享入口文件中的单个受管区块正文。
     *
     * 受管区块位于 Markdown 文件中部，不能携带文件级 YAML frontmatter，因此只使用统一正文。来源文件
     * 的目录作用域、paths 等工具专属信息由兼容性提示说明，不会伪装成等价目标语义。
     */
    fun renderManagedBlock(source: RuleDocument, targetTool: ToolType): RenderedRuleContent {
        require(targetTool == ToolType.CODEX || targetTool == ToolType.CLAUDE) {
            "受管区块只适用于 Codex 或 Claude Code"
        }
        val body = source.commonBody.trimEnd('\r', '\n') + "\n"
        return rendered(body.toByteArray(Charsets.UTF_8))
    }

    /**
     * 生成确定性 UTF-8 内容及 Hash。
     *
     * @param source 从中央 canonical 快照恢复的统一 Rule。
     * @param targetTool 目标工具。
     * @return 目标文件字节和 SHA-256；同工具且存在原文时保持原字节，跨工具时正文规范化为 LF。
     */
    fun render(source: RuleDocument, targetTool: ToolType): RenderedRuleContent {
        // 同工具部署不需要任何语义转换，直接使用中央保存的来源原文，保证空字段、字段顺序、
        // 引号风格、空行和换行符全部保持，从项目导入再写回后 SHA-256 不变。
        if (source.tool == targetTool && source.originalText != null) {
            return rendered(source.originalText.toByteArray(Charsets.UTF_8))
        }
        val normalizedBody = source.commonBody.trimEnd('\r', '\n') + "\n"
        val text = when (targetTool) {
            ToolType.CODEX -> normalizedBody
            ToolType.CURSOR -> renderCursor(source, normalizedBody)
            ToolType.CLAUDE -> renderClaude(source, normalizedBody)
        }
        return rendered(text.toByteArray(Charsets.UTF_8))
    }

    /** 为已经确定的目标字节计算 SHA-256；不再执行文本规范化。 */
    private fun rendered(bytes: ByteArray): RenderedRuleContent {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return RenderedRuleContent(bytes, hash)
    }

    /** Cursor frontmatter；同格式保留 description/alwaysApply/未知字段，Claude paths 近似映射为 globs。 */
    private fun renderCursor(source: RuleDocument, body: String): String {
        val lines = mutableListOf<String>()
        val overlay = source.overlay
        val managedSettings = source.managedCursorSettings
        if (managedSettings != null) {
            managedSettings.description?.let { lines += "description: ${yamlQuote(it)}" }
            appendList(lines, "globs", managedSettings.globs)
            lines += "alwaysApply: ${managedSettings.alwaysApply}"
        } else if (overlay is RuleToolOverlay.Cursor) {
            overlay.description?.let { lines += "description: ${yamlQuote(it)}" }
            appendList(lines, "globs", overlay.globs)
            overlay.alwaysApply?.let { lines += "alwaysApply: $it" }
            overlay.unknownFrontmatter.toSortedMap().forEach { (key, value) -> lines += "$key: ${yamlQuote(value)}" }
        } else if (overlay is RuleToolOverlay.Claude) {
            appendList(lines, "globs", overlay.paths)
        }
        return frontmatter(lines, body)
    }

    /** Claude frontmatter；同格式保留 paths/未知字段，Cursor globs 近似映射为 paths。 */
    private fun renderClaude(source: RuleDocument, body: String): String {
        val lines = mutableListOf<String>()
        val overlay = source.overlay
        val managedSettings = source.managedClaudeSettings
        if (managedSettings != null) {
            appendList(lines, "paths", managedSettings.paths)
        } else if (overlay is RuleToolOverlay.Claude) {
            appendList(lines, "paths", overlay.paths)
            overlay.unknownFrontmatter.toSortedMap().forEach { (key, value) -> lines += "$key: ${yamlQuote(value)}" }
        } else if (overlay is RuleToolOverlay.Cursor) {
            appendList(lines, "paths", overlay.globs)
        }
        return frontmatter(lines, body)
    }

    /** 无元数据时不制造空 frontmatter，减少目标文件噪声。 */
    private fun frontmatter(lines: List<String>, body: String): String =
        if (lines.isEmpty()) body else "---\n${lines.joinToString("\n")}\n---\n$body"

    /** YAML 块数组保持业务顺序；空数组省略字段。 */
    private fun appendList(lines: MutableList<String>, key: String, values: List<String>) {
        if (values.isEmpty()) return
        lines += "$key:"
        values.forEach { value -> lines += "  - ${yamlQuote(value)}" }
    }

    /** 使用双引号并转义反斜杠、引号及控制字符，避免普通字符串改变 YAML 结构。 */
    private fun yamlQuote(value: String): String = buildString {
        append('"')
        value.forEach { character ->
            append(
                when (character) {
                    '\\' -> "\\\\"
                    '"' -> "\\\""
                    '\n' -> "\\n"
                    '\r' -> "\\r"
                    '\t' -> "\\t"
                    else -> character.toString()
                },
            )
        }
        append('"')
    }
}

/**
 * 一个目标工具格式的 Rule 渲染结果。
 *
 * @property bytes 可用于预览或后续安全写入器的 UTF-8 内容。
 * @property contentHash [bytes] 的 SHA-256，用于目标三方比较。
 */
data class RenderedRuleContent(
    val bytes: ByteArray,
    val contentHash: String,
)
