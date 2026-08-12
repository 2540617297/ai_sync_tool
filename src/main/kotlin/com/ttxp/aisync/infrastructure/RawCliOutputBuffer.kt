package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RawCliOutputChannel
import com.ttxp.aisync.domain.RawCliOutputChunk
import com.ttxp.aisync.domain.RawCliOutputSnapshot
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.ArrayDeque

/**
 * CLI 原始输出的线程安全有界内存缓冲。
 *
 * stdout/stderr Reader 可以并发调用 [append]。达到 16 MiB 后固定保留最早 256 KiB，并在剩余预算
 * 内滚动保留最新输出；中间插入应用生成的截断标记。缓冲不写数据库或日志，窗口释放后由会话管理器
 * 丢弃整个对象。
 */
class RawCliOutputBuffer(
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val headBytes: Int = DEFAULT_HEAD_BYTES,
) {
    init {
        require(maxBytes >= 1024) { "原始输出缓冲至少需要 1 KiB" }
        require(headBytes in 0 until maxBytes) { "原始输出头部保留预算必须小于总预算" }
    }

    private val lock = Any()
    private val head = mutableListOf<RawCliOutputChunk>()
    private val tail = ArrayDeque<RawCliOutputChunk>()
    private var headRetainedBytes = 0
    private var tailRetainedBytes = 0
    private var receivedBytes = 0L
    private var truncated = false

    /** 追加 CLI 原始正文；返回追加后的不可变快照，便于 UI 立即刷新。 */
    fun append(chunk: RawCliOutputChunk): RawCliOutputSnapshot = synchronized(lock) {
        val chunkBytes = utf8Size(chunk.text)
        receivedBytes += chunkBytes
        if (!truncated && headRetainedBytes + tailRetainedBytes + chunkBytes <= maxBytes) {
            tail += chunk
            tailRetainedBytes += chunkBytes
        } else {
            if (!truncated) enterTruncatedMode()
            appendToTail(chunk)
        }
        snapshotLocked()
    }

    /** 当前不可变快照；调用方修改返回列表不会影响缓冲。 */
    fun snapshot(): RawCliOutputSnapshot = synchronized(lock) { snapshotLocked() }

    private fun enterTruncatedMode() {
        truncated = true
        val all = tail.toList()
        tail.clear()
        tailRetainedBytes = 0
        var remainingHead = headBytes
        for (chunk in all) {
            if (remainingHead <= 0) break
            val retained = takePrefix(chunk, remainingHead)
            if (retained.text.isNotEmpty()) {
                head += retained
                val size = utf8Size(retained.text)
                headRetainedBytes += size
                remainingHead -= size
            }
        }
        val tailBudget = tailBudget()
        for (chunk in all.asReversed()) {
            if (tailRetainedBytes >= tailBudget) break
            val retained = takeSuffix(chunk, tailBudget - tailRetainedBytes)
            if (retained.text.isNotEmpty()) {
                tail.addFirst(retained)
                tailRetainedBytes += utf8Size(retained.text)
            }
        }
    }

    private fun appendToTail(chunk: RawCliOutputChunk) {
        val budget = tailBudget()
        val retained = takeSuffix(chunk, budget)
        if (retained.text.isNotEmpty()) {
            tail += retained
            tailRetainedBytes += utf8Size(retained.text)
        }
        while (tailRetainedBytes > budget && tail.isNotEmpty()) {
            val first = tail.removeFirst()
            val overflow = tailRetainedBytes - budget
            val firstBytes = utf8Size(first.text)
            if (firstBytes <= overflow) {
                tailRetainedBytes -= firstBytes
            } else {
                val shortened = takeSuffix(first, firstBytes - overflow)
                tail.addFirst(shortened)
                tailRetainedBytes -= firstBytes - utf8Size(shortened.text)
            }
        }
    }

    private fun tailBudget(): Int = maxBytes - headBytes - MARKER_BYTES

    private fun snapshotLocked(): RawCliOutputSnapshot {
        val chunks = if (!truncated) {
            tail.toList()
        } else {
            head + RawCliOutputChunk(
                sequence = Long.MIN_VALUE,
                channel = RawCliOutputChannel.STDERR,
                receivedAt = Instant.EPOCH,
                text = TRUNCATED_MARKER,
            ) + tail.toList()
        }
        return RawCliOutputSnapshot(
            chunks = chunks,
            receivedBytes = receivedBytes,
            retainedBytes = headRetainedBytes + tailRetainedBytes + if (truncated) MARKER_BYTES else 0,
            truncated = truncated,
        )
    }

    /** 在不拆开 Unicode 字符的前提下保留不超过 [budget] 个 UTF-8 字节的前缀。 */
    private fun takePrefix(chunk: RawCliOutputChunk, budget: Int): RawCliOutputChunk {
        if (budget <= 0) return chunk.copy(text = "")
        if (utf8Size(chunk.text) <= budget) return chunk
        var low = 0
        var high = chunk.text.length
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (utf8Size(chunk.text.substring(0, middle)) <= budget) low = middle else high = middle - 1
        }
        val safeEnd = if (low in 1 until chunk.text.length &&
            chunk.text[low - 1].isHighSurrogate() && chunk.text[low].isLowSurrogate()
        ) low - 1 else low
        return chunk.copy(text = chunk.text.substring(0, safeEnd))
    }

    /** 在不拆开 Unicode 字符的前提下保留不超过 [budget] 个 UTF-8 字节的后缀。 */
    private fun takeSuffix(chunk: RawCliOutputChunk, budget: Int): RawCliOutputChunk {
        if (budget <= 0) return chunk.copy(text = "")
        if (utf8Size(chunk.text) <= budget) return chunk
        var low = 0
        var high = chunk.text.length
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            val start = chunk.text.length - middle
            if (utf8Size(chunk.text.substring(start)) <= budget) low = middle else high = middle - 1
        }
        var start = chunk.text.length - low
        if (start in 1 until chunk.text.length && chunk.text[start - 1].isHighSurrogate() && chunk.text[start].isLowSurrogate()) {
            start += 1
        }
        return chunk.copy(text = chunk.text.substring(start))
    }

    private fun utf8Size(value: String): Int = value.toByteArray(StandardCharsets.UTF_8).size

    companion object {
        const val DEFAULT_MAX_BYTES: Int = 16 * 1024 * 1024
        const val DEFAULT_HEAD_BYTES: Int = 256 * 1024
        const val TRUNCATED_MARKER: String = "\n[RAW_OUTPUT_TRUNCATED：中间原始输出已超过 16 MiB 内存上限]\n"
        private val MARKER_BYTES = TRUNCATED_MARKER.toByteArray(StandardCharsets.UTF_8).size
    }
}
