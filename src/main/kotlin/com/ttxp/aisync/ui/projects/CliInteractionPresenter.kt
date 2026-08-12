package com.ttxp.aisync.ui.projects

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RawCliOutputChunk
import com.ttxp.aisync.domain.RawCliOutputSnapshot
import java.time.Instant

/**
 * CLI 公开事件在识别窗口中的展示语义。
 *
 * 该模型只负责把 stdout JSONL / stderr 诊断转换为可读时间线，不声称能够取得模型未向 CLI
 * 公开的内部思维链。每个非空输出行都会形成一条记录；无法识别的协议事件保留完整 JSON，用户
 * 仍可切换到原始流核对字节级输出。
 */
internal data class CliInteractionRow(
    val sequence: Long,
    val receivedAt: Instant,
    val title: String,
    val detail: String?,
    val error: Boolean = false,
    val actionable: Boolean = false,
)

/**
 * 将可能跨 Chunk 边界的 CLI 输出重组为逐行事件。
 *
 * stdout 与 stderr 分别维护半行缓冲，避免 4 KiB Reader 分块把一个 JSON 对象错误拆成多条记录；
 * 最终按首个 Chunk 的序号排序，尽量还原两个通道的到达顺序。正文只在内存中解析，不持久化。
 */
internal object CliInteractionPresenter {
    private val mapper = ObjectMapper()

    fun present(snapshot: RawCliOutputSnapshot): List<CliInteractionRow> {
        val pendingByChannel = mutableMapOf<RawCliOutputChannel, PendingLine>()
        val rows = mutableListOf<CliInteractionRow>()
        snapshot.chunks.sortedBy(RawCliOutputChunk::sequence).forEach { chunk ->
            val pending = pendingByChannel.getOrPut(chunk.channel) {
                PendingLine(chunk.sequence, chunk.receivedAt, StringBuilder())
            }
            pending.text.append(chunk.text)
            drainCompleteLines(chunk.channel, pending, rows)
            if (pending.text.isEmpty()) pendingByChannel.remove(chunk.channel)
        }
        pendingByChannel.forEach { (channel, pending) ->
            emitLine(channel, pending.sequence, pending.receivedAt, pending.text.toString(), rows)
        }
        return rows.sortedBy(CliInteractionRow::sequence)
    }

    /** 判断本轮是否真正公开了文件读取、命令、MCP、搜索或文件变更等执行事件。 */
    fun hasActionEvents(rows: List<CliInteractionRow>): Boolean = rows.any(CliInteractionRow::actionable)

    private fun drainCompleteLines(
        channel: RawCliOutputChannel,
        pending: PendingLine,
        rows: MutableList<CliInteractionRow>,
    ) {
        while (true) {
            val newline = pending.text.indexOf("\n")
            if (newline < 0) return
            val line = pending.text.substring(0, newline).removeSuffix("\r")
            pending.text.delete(0, newline + 1)
            emitLine(channel, pending.sequence, pending.receivedAt, line, rows)
        }
    }

    private fun emitLine(
        channel: RawCliOutputChannel,
        sequence: Long,
        receivedAt: Instant,
        rawLine: String,
        rows: MutableList<CliInteractionRow>,
    ) {
        if (rawLine.isBlank()) return
        if (channel == RawCliOutputChannel.STDERR) {
            rows += CliInteractionRow(sequence, receivedAt, "CLI 诊断 / stderr", rawLine, error = true)
            return
        }
        val node = runCatching { mapper.readTree(rawLine) }.getOrNull()
        if (node == null || !node.isObject) {
            rows += CliInteractionRow(sequence, receivedAt, "CLI 输出", rawLine)
            return
        }
        rows += presentJsonEvent(sequence, receivedAt, node)
    }

    private fun presentJsonEvent(sequence: Long, receivedAt: Instant, node: JsonNode): CliInteractionRow {
        val eventType = node.path("type").asText("unknown")
        return when (eventType) {
            "thread.started" -> CliInteractionRow(
                sequence,
                receivedAt,
                "会话已创建",
                node.path("thread_id").takeIf(JsonNode::isTextual)?.asText(),
            )
            "turn.started" -> CliInteractionRow(sequence, receivedAt, "分析已开始", null)
            "turn.completed" -> CliInteractionRow(
                sequence,
                receivedAt,
                "分析已完成",
                formatUsage(node.path("usage")),
            )
            "turn.failed" -> CliInteractionRow(
                sequence,
                receivedAt,
                "分析失败",
                firstText(node.path("error"), "message") ?: compact(node.path("error")),
                error = true,
            )
            "error" -> CliInteractionRow(
                sequence,
                receivedAt,
                "CLI 错误",
                firstText(node, "message") ?: compact(node),
                error = true,
            )
            "item.started", "item.updated", "item.completed" -> presentItem(sequence, receivedAt, eventType, node.path("item"))
            else -> CliInteractionRow(sequence, receivedAt, "CLI 事件：$eventType", compact(node))
        }
    }

    private fun presentItem(
        sequence: Long,
        receivedAt: Instant,
        eventType: String,
        item: JsonNode,
    ): CliInteractionRow {
        val phase = when (eventType) {
            "item.started" -> "开始"
            "item.updated" -> "更新"
            else -> "完成"
        }
        val itemType = item.path("type").asText("unknown")
        val status = firstText(item, "status")
        return when (itemType) {
            "agent_message" -> CliInteractionRow(
                sequence,
                receivedAt,
                "模型消息$phase",
                summarizeAgentMessage(firstText(item, "text") ?: compact(item)),
            )
            "reasoning" -> CliInteractionRow(
                sequence,
                receivedAt,
                "CLI 公开的推理摘要$phase",
                firstText(item, "text", "summary") ?: compact(item),
            )
            "command_execution" -> CliInteractionRow(
                sequence,
                receivedAt,
                "命令执行$phase${status?.let { " · $it" }.orEmpty()}",
                joinDetails(
                    firstText(item, "command"),
                    firstText(item, "aggregated_output", "output"),
                    item.get("exit_code")?.takeUnless(JsonNode::isNull)?.let { "exitCode=${it.asText()}" },
                ),
                error = status == "failed",
                actionable = true,
            )
            "file_change" -> CliInteractionRow(sequence, receivedAt, "文件变更$phase", compact(item), actionable = true)
            "mcp_tool_call" -> CliInteractionRow(sequence, receivedAt, "MCP 调用$phase", compact(item), actionable = true)
            "web_search" -> CliInteractionRow(sequence, receivedAt, "网络搜索$phase", compact(item), actionable = true)
            "plan", "plan_update" -> CliInteractionRow(sequence, receivedAt, "计划$phase", compact(item))
            else -> CliInteractionRow(
                sequence,
                receivedAt,
                "执行项 $itemType · $phase",
                compact(item),
                actionable = itemType !in NON_ACTION_ITEM_TYPES,
            )
        }
    }

    /** 结构化识别终态只展示分类统计，完整大 JSON 留在“原始流”，避免可读时间线再次退化成 JSON 墙。 */
    private fun summarizeAgentMessage(text: String): String {
        val structured = runCatching { mapper.readTree(text) }.getOrNull()
        val groups = structured?.path("assetGroups")?.takeIf(JsonNode::isArray) ?: return text
        val counts = groups.groupingBy { it.path("kind").asText("UNKNOWN") }.eachCount()
            .entries.sortedBy { it.key }
            .joinToString("、") { (kind, count) -> "$kind $count" }
        return "返回结构化识别结果：共 ${groups.size()} 项${if (counts.isBlank()) "" else "（$counts）"}。完整正文请查看“原始流”。"
    }

    private fun formatUsage(usage: JsonNode): String? {
        if (!usage.isObject || usage.isEmpty) return null
        val fields = listOf(
            "input_tokens" to "输入",
            "cached_input_tokens" to "缓存输入",
            "output_tokens" to "输出",
            "reasoning_output_tokens" to "推理输出",
        )
        return fields.mapNotNull { (field, label) ->
            usage.get(field)?.takeIf(JsonNode::isNumber)?.let { "$label ${it.asLong()} tokens" }
        }.joinToString(" · ").ifBlank { compact(usage) }
    }

    private fun firstText(node: JsonNode, vararg fields: String): String? = fields.firstNotNullOfOrNull { field ->
        node.get(field)?.takeIf(JsonNode::isTextual)?.asText()
    }

    private fun joinDetails(vararg values: String?): String? = values.filterNotNull().filter(String::isNotBlank)
        .joinToString("\n").ifBlank { null }

    private fun compact(node: JsonNode): String = mapper.writeValueAsString(node)

    private data class PendingLine(val sequence: Long, val receivedAt: Instant, val text: StringBuilder)

    private val NON_ACTION_ITEM_TYPES = setOf("agent_message", "reasoning", "plan", "plan_update")
}
