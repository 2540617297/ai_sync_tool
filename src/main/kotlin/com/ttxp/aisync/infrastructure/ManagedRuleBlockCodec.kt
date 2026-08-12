package com.ttxp.aisync.infrastructure

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * 解析和合并 `AGENTS.md` / `CLAUDE.md` 中由 AI Sync Tool 管理的 Rule 区块。
 *
 * 区块外文本属于项目本地内容，本类不会重新排版或规范化它；已有区块按原位置替换，新区块才追加到
 * 文件末尾。标记损坏、嵌套、重复 ID 或首尾 ID 不一致时直接拒绝，避免在无法证明边界时覆盖内容。
 */
class ManagedRuleBlockCodec {
    /**
     * 解析目标入口文件。
     *
     * @param bytes UTF-8 Markdown 字节；允许 UTF-8 BOM、LF 或 CRLF。
     * @return 原文、主换行风格和按制品 ID 索引的区块。
     * @throws IllegalArgumentException 文件不是 UTF-8、标记结构损坏或存在重复区块时抛出。
     */
    fun parse(bytes: ByteArray): ParsedManagedRuleDocument {
        val text = bytes.toString(StandardCharsets.UTF_8)
        val newline = if (text.contains("\r\n")) "\r\n" else "\n"
        val markers = MARKER.findAll(text).toList()
        val markerHints = RULE_MARKER_HINT.findAll(text).count()
        require(markerHints == markers.size) { "Rule 受管区块包含未知或损坏的标记" }

        val blocks = linkedMapOf<String, ManagedRuleBlock>()
        var opened: OpenMarker? = null
        markers.forEach { marker ->
            val kind = marker.groupValues[1]
            val id = marker.groupValues[2]
            if (kind == "start") {
                require(opened == null) { "Rule 受管区块不允许嵌套：$id" }
                require(id !in blocks) { "Rule 受管区块 ID 重复：$id" }
                val bodyStart = consumeLineBreak(text, marker.range.last + 1)
                opened = OpenMarker(id, marker.range.first, bodyStart)
            } else {
                val start = requireNotNull(opened) { "Rule 受管区块缺少开始标记：$id" }
                require(start.id == id) { "Rule 受管区块首尾 ID 不一致：${start.id} / $id" }
                val fullEnd = consumeLineBreak(text, marker.range.last + 1)
                val body = text.substring(start.bodyStart, marker.range.first)
                blocks[id] = ManagedRuleBlock(
                    artifactId = id,
                    body = body,
                    bodyHash = hash(body.toByteArray(StandardCharsets.UTF_8)),
                    fullStart = start.fullStart,
                    fullEndExclusive = fullEnd,
                )
                opened = null
            }
        }
        require(opened == null) { "Rule 受管区块缺少结束标记：${opened?.id}" }
        return ParsedManagedRuleDocument(text, newline, blocks)
    }

    /**
     * 把一组期望正文合并到入口文件。
     *
     * @param original 当前入口文件字节；文件不存在时传空数组。
     * @param desiredBodies `artifactId -> UTF-8 正文`；只新增或替换这些区块，不删除未出现在 Map 中的区块。
     * @return 合并后的完整文件、文件 Hash 和每个本次期望区块的实际正文 Hash。
     */
    fun merge(original: ByteArray, desiredBodies: Map<String, ByteArray>): ManagedRuleMergeResult {
        val parsed = parse(original)
        desiredBodies.keys.forEach(::validateArtifactId)
        val normalizedBodies = desiredBodies.mapValues { (_, bytes) ->
            normalizeNewlines(bytes.toString(StandardCharsets.UTF_8), parsed.newline)
                .trimEnd('\r', '\n') + parsed.newline
        }

        val output = StringBuilder()
        var cursor = 0
        parsed.blocks.values.sortedBy(ManagedRuleBlock::fullStart).forEach { block ->
            output.append(parsed.originalText, cursor, block.fullStart)
            val replacement = normalizedBodies[block.artifactId]
            if (replacement == null) {
                output.append(parsed.originalText, block.fullStart, block.fullEndExclusive)
            } else {
                output.append(renderBlock(block.artifactId, replacement, parsed.newline))
            }
            cursor = block.fullEndExclusive
        }
        output.append(parsed.originalText, cursor, parsed.originalText.length)

        normalizedBodies.keys.filterNot(parsed.blocks::containsKey).sorted().forEach { id ->
            if (output.isNotEmpty() && !output.endsWith("\n")) output.append(parsed.newline)
            if (output.isNotEmpty() && !output.endsWith(parsed.newline + parsed.newline)) output.append(parsed.newline)
            output.append(renderBlock(id, normalizedBodies.getValue(id), parsed.newline))
        }
        val resultBytes = output.toString().toByteArray(StandardCharsets.UTF_8)
        val reparsed = parse(resultBytes)
        return ManagedRuleMergeResult(
            bytes = resultBytes,
            contentHash = hash(resultBytes),
            blockHashes = desiredBodies.keys.associateWith { id -> reparsed.blocks.getValue(id).bodyHash },
        )
    }

    /** 删除一个明确的受管区块；区块不存在时保持幂等并返回原文件。 */
    fun remove(original: ByteArray, artifactId: String): ManagedRuleMergeResult {
        validateArtifactId(artifactId)
        val parsed = parse(original)
        val block = parsed.blocks[artifactId]
            ?: return ManagedRuleMergeResult(original, hash(original), emptyMap())
        val text = parsed.originalText.removeRange(block.fullStart, block.fullEndExclusive)
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        return ManagedRuleMergeResult(bytes, hash(bytes), emptyMap())
    }

    /** 标记只允许数据库生成的安全 ID 字符，禁止把用户输入注入 HTML 注释结构。 */
    private fun validateArtifactId(id: String) {
        require(SAFE_ID.matches(id)) { "Rule 制品 ID 不适合写入受管区块：$id" }
    }

    /** 渲染一个完整区块；正文调用前已转换为目标文件的主换行风格并保证单个结尾换行。 */
    private fun renderBlock(id: String, body: String, newline: String): String =
        "<!-- ai-sync-tool:rule:start id=$id schema=1 -->$newline" +
            body +
            "<!-- ai-sync-tool:rule:end id=$id -->$newline"

    /** 消费标记行后紧邻的一个 LF/CRLF；末尾没有换行时保持当前位置。 */
    private fun consumeLineBreak(text: String, offset: Int): Int = when {
        text.startsWith("\r\n", offset) -> offset + 2
        text.startsWith("\n", offset) -> offset + 1
        else -> offset
    }

    /** 只统一换行，不裁剪正文内部空白。 */
    private fun normalizeNewlines(text: String, newline: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", newline)

    /** 固定 SHA-256 小写十六进制编码。 */
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private data class OpenMarker(val id: String, val fullStart: Int, val bodyStart: Int)

    private companion object {
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,128}")
        val RULE_MARKER_HINT = Regex("<!--\\s*ai-sync-tool:rule:")
        val MARKER = Regex(
            "(?m)^<!-- ai-sync-tool:rule:(start|end) id=([A-Za-z0-9_-]{1,128})(?: schema=1)? -->\\r?$",
        )
    }
}

/** 已解析入口文件；区块边界使用 Kotlin 字符索引，仅在当前原文内使用。 */
data class ParsedManagedRuleDocument(
    val originalText: String,
    val newline: String,
    val blocks: Map<String, ManagedRuleBlock>,
)

/** 单个受管区块的正文和完整边界。 */
data class ManagedRuleBlock(
    val artifactId: String,
    val body: String,
    val bodyHash: String,
    val fullStart: Int,
    val fullEndExclusive: Int,
)

/** 一次合并结果；[blockHashes] 只包含调用方本次提交的期望区块。 */
data class ManagedRuleMergeResult(
    val bytes: ByteArray,
    val contentHash: String,
    val blockHashes: Map<String, String>,
)
