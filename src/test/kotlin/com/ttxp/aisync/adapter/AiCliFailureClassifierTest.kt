package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.StructuredCliResult
import kotlin.test.Test
import kotlin.test.assertTrue

/** 验证 CLI 原始错误只被归纳为稳定兼容性提示，不进入持久化错误摘要。 */
class AiCliFailureClassifierTest {
    /** 模型服务明确要求新 Codex 时优先给出升级提示，而不是笼统退出码。 */
    @Test
    fun `classifies newer codex requirement`() {
        val message = classifyAiCliFailure(
            ToolType.CODEX,
            result(stdout = "The 'gpt-5.6-sol' model requires a newer version of Codex."),
        )

        assertTrue(message.contains("codex --upgrade"))
        assertTrue(message.contains("模型不兼容"))
    }

    /** 旧 CLI 解析不了新模型缓存时给出同类升级方向。 */
    @Test
    fun `classifies incompatible model cache`() {
        val message = classifyAiCliFailure(
            ToolType.CODEX,
            result(stderr = "failed to load models cache: unknown variant `max`"),
        )

        assertTrue(message.contains("模型缓存"))
        assertTrue(message.contains("升级"))
    }

    private fun result(stdout: String = "", stderr: String = "") = StructuredCliResult(
        exitCode = 1,
        stdout = stdout,
        stderr = stderr,
        cancelled = false,
        timedOut = false,
    )
}
