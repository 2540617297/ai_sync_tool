package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RawCliOutputChunk
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertTrue

/** 验证原始输出达到上限后的头尾保留和明确截断语义。 */
class RawCliOutputBufferTest {
    /** 最早启动信息和最新终态必须保留，总内存不能超过配置预算。 */
    @Test
    fun `retains head and tail with explicit truncation marker`() {
        val buffer = RawCliOutputBuffer(maxBytes = 1_024, headBytes = 128)
        buffer.append(chunk(1, "START:" + "a".repeat(400)))
        buffer.append(chunk(2, "middle:" + "中".repeat(500)))
        val snapshot = buffer.append(chunk(3, "FINAL:success"))
        val text = snapshot.chunks.joinToString("") { it.text }

        assertTrue(snapshot.truncated)
        assertTrue(snapshot.retainedBytes <= 1_024)
        assertTrue(text.startsWith("START:"))
        assertTrue(text.contains("RAW_OUTPUT_TRUNCATED"))
        assertTrue(text.endsWith("FINAL:success"))
    }

    private fun chunk(sequence: Long, text: String) = RawCliOutputChunk(
        sequence = sequence,
        channel = RawCliOutputChannel.STDOUT,
        receivedAt = Instant.EPOCH.plusSeconds(sequence),
        text = text,
    )
}
