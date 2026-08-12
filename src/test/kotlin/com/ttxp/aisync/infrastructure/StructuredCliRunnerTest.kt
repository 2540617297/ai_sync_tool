package com.ttxp.aisync.infrastructure

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 验证专用 CLI Runner 的原始输出回调和真实进程终止，而不是只停止界面刷新。 */
class StructuredCliRunnerTest {
    /**
     * Windows 固定命令通过 cmd 包装器启动持续运行的 ping 子进程；收到首段输出后请求取消。
     * 预期根进程和已观察后代全部退出，Runner 仍正常排空 stdout/stderr 并返回取消结果。
     */
    @Test
    fun `cancels windows wrapper and descendants while draining output`() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return@runBlocking
        val workingDirectory = Files.createTempDirectory("ai-cli-runner-cancel-test")
        try {
            val runner = StructuredCliRunner()
            val chunks = AtomicInteger(0)
            val result = async(Dispatchers.IO) {
                runner.run(
                    StructuredCliRequest(
                        runId = "cancel-test",
                        command = listOf("cmd.exe", "/d", "/s", "/c", "ping.exe -t 127.0.0.1"),
                        workingDirectory = workingDirectory,
                        prompt = "",
                        timeout = Duration.ofSeconds(30),
                    ),
                ) { chunks.incrementAndGet() }
            }
            withTimeout(10_000) {
                while (chunks.get() == 0) delay(25)
            }

            assertTrue(runner.cancel("cancel-test"))
            val completed = withTimeout(10_000) { result.await() }

            assertTrue(completed.cancelled)
            assertTrue(chunks.get() > 0)
            assertEquals(emptyList(), completed.remainingProcessIds)
        } finally {
            workingDirectory.toFile().deleteRecursively()
        }
    }
}
