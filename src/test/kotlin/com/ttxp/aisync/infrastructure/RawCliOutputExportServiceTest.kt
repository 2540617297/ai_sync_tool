package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RawCliOutputChunk
import com.ttxp.aisync.domain.RawCliOutputSnapshot
import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证原始输出只有在用户提供明确普通文件目标后才会被导出。 */
class RawCliOutputExportServiceTest {
    private val service = RawCliOutputExportService()

    /** stdout、stderr 与截断提示必须按照内存快照原序写入 UTF-8 文本。 */
    @Test
    fun `exports retained chunks in original order`() {
        val directory = Files.createTempDirectory("ai-sync-raw-output-")
        val target = directory.resolve("raw.txt")
        val snapshot = RawCliOutputSnapshot(
            chunks = listOf(
                chunk(1, RawCliOutputChannel.STDOUT, "分析 skill\n"),
                // 缓冲器使用 stderr 承载本地截断提示，避免伪造一条不存在的 CLI stdout。
                chunk(2, RawCliOutputChannel.STDERR, "[RAW_OUTPUT_TRUNCATED]\n"),
                chunk(3, RawCliOutputChannel.STDERR, "warning"),
            ),
            receivedBytes = 128,
            retainedBytes = 64,
            truncated = true,
        )

        val exported = service.export(snapshot, target)

        assertEquals(target.toAbsolutePath().normalize(), exported)
        assertEquals(
            "[stdout] 分析 skill\n[stderr] [RAW_OUTPUT_TRUNCATED]\n[stderr] warning\n",
            target.readText(),
        )
    }

    /** 符号链接可能把写入重定向到用户未选择的位置，因此必须拒绝。 */
    @Test
    fun `rejects symbolic link target when platform supports links`() {
        val directory = Files.createTempDirectory("ai-sync-raw-output-link-")
        val actual = Files.createFile(directory.resolve("actual.txt"))
        val link = directory.resolve("link.txt")
        val created = runCatching { Files.createSymbolicLink(link, actual) }.isSuccess
        if (!created) return

        val error = assertFailsWith<IllegalArgumentException> {
            service.export(RawCliOutputSnapshot(emptyList(), 0, 0, false), link)
        }

        assertTrue(error.message.orEmpty().contains("符号链接"))
    }

    private fun chunk(sequence: Long, channel: RawCliOutputChannel, text: String) = RawCliOutputChunk(
        sequence = sequence,
        channel = channel,
        receivedAt = Instant.EPOCH.plusSeconds(sequence),
        text = text,
    )
}
