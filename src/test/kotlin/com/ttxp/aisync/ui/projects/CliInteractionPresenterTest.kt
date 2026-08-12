package com.ttxp.aisync.ui.projects

import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RawCliOutputChunk
import com.ttxp.aisync.domain.RawCliOutputSnapshot
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 CLI JSONL 即使跨 Reader Chunk，也能完整重组为可读交互事件。 */
class CliInteractionPresenterTest {
    /** Codex 会话、命令、最终结构化消息、用量与 stderr 均不得丢失或被误拆。 */
    @Test
    fun `presents split jsonl events and stderr diagnostics`() {
        val chunks = listOf(
            chunk(1, RawCliOutputChannel.STDOUT, "{\"type\":\"thread.started\",\"thread_id\":\"abc\"}\n{\"type\":\"item.started\",\"item\":{\"type\":\"command_exec"),
            chunk(2, RawCliOutputChannel.STDERR, "warning\n"),
            chunk(3, RawCliOutputChannel.STDOUT, "ution\",\"command\":\"rg SKILL.md\",\"status\":\"in_progress\"}}\n"),
            chunk(4, RawCliOutputChannel.STDOUT, "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"{\\\"assetGroups\\\":[{\\\"kind\\\":\\\"SKILL\\\"}]}\"}}\n"),
            chunk(5, RawCliOutputChannel.STDOUT, "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":10,\"output_tokens\":3}}\n"),
        )
        val snapshot = RawCliOutputSnapshot(chunks, 1_000L, 1_000, false)

        val rows = CliInteractionPresenter.present(snapshot)

        assertEquals(5, rows.size)
        assertTrue(rows.any { it.title.startsWith("命令执行") && it.detail?.contains("rg SKILL.md") == true })
        assertTrue(rows.any { it.title == "模型消息完成" && it.detail?.contains("SKILL 1") == true })
        assertTrue(rows.any { it.title == "CLI 诊断 / stderr" && it.error })
        assertTrue(CliInteractionPresenter.hasActionEvents(rows))
    }

    /** 仅有最终消息时应明确没有可展示的工具执行过程。 */
    @Test
    fun `reports no action when cli emits only final message`() {
        val snapshot = RawCliOutputSnapshot(
            listOf(chunk(1, RawCliOutputChannel.STDOUT, "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"done\"}}\n")),
            100L,
            100,
            false,
        )

        assertFalse(CliInteractionPresenter.hasActionEvents(CliInteractionPresenter.present(snapshot)))
    }

    /** 测试事件使用固定时间，避免时区或时钟导致断言不稳定。 */
    private fun chunk(sequence: Long, channel: RawCliOutputChannel, text: String) = RawCliOutputChunk(
        sequence,
        channel,
        Instant.parse("2026-07-26T11:00:00Z"),
        text,
    )
}
