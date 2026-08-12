package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.StructuredCliRunner
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * 验证增强识别的用户模型与供应商推理强度只生成受控 CLI 参数，不改变只读安全边界。
 */
class DefaultAiRecognitionCliAdapterTest {
    /**
     * Codex 指定模型和 low 推理强度应映射为独立参数，同时继续保留 read-only sandbox。
     */
    @Test
    fun `codex arguments use selected model and fast effort without weakening sandbox`() {
        val adapter = DefaultAiRecognitionCliAdapter(ToolType.CODEX, StructuredCliRunner())
        val arguments = adapter.argumentsFor(
            projectRoot = Path.of("project"),
            schemaFile = Path.of("schema.json"),
            finalMessageFile = Path.of("result.json"),
            emptyMcpFile = Path.of("empty-mcp.json"),
            safeClaudeSettings = Path.of("claude-settings.json"),
            modelId = adapter.validatedModelId("gpt-example-fast"),
            reasoningEffort = AiReasoningEffort.LOW,
        )

        assertContains(arguments, "read-only")
        assertContains(arguments, "--model")
        assertEquals("gpt-example-fast", arguments[arguments.indexOf("--model") + 1])
        assertContains(arguments, "model_reasoning_effort=\"low\"")
        assertEquals("-", arguments.last())
    }

    /**
     * 不指定模型时必须交给 CLI 使用自身默认值，避免应用隐式固定高级模型；危险 shell 字符必须拒绝。
     */
    @Test
    fun `default model adds no model flag and unsafe custom id is rejected`() {
        val adapter = DefaultAiRecognitionCliAdapter(ToolType.CURSOR, StructuredCliRunner())
        val arguments = adapter.argumentsFor(
            projectRoot = Path.of("project"),
            schemaFile = Path.of("schema.json"),
            finalMessageFile = Path.of("result.json"),
            emptyMcpFile = Path.of("empty-mcp.json"),
            safeClaudeSettings = Path.of("claude-settings.json"),
            modelId = adapter.validatedModelId("  "),
            reasoningEffort = null,
        )

        assertFalse("--model" in arguments)
        assertFailsWith<IllegalArgumentException> {
            adapter.validatedModelId("model%PATH%")
        }
    }

    /** Claude 使用公开 --effort，而 Cursor 不支持把应用扫描范围伪装成推理强度。 */
    @Test
    fun `claude maps explicit effort and cursor rejects unsupported effort`() {
        val claude = DefaultAiRecognitionCliAdapter(ToolType.CLAUDE, StructuredCliRunner())
        val claudeArguments = claude.argumentsFor(
            projectRoot = Path.of("project"),
            schemaFile = Path.of("schema.json"),
            finalMessageFile = Path.of("result.json"),
            emptyMcpFile = Path.of("empty-mcp.json"),
            safeClaudeSettings = Path.of("claude-settings.json"),
            modelId = null,
            reasoningEffort = AiReasoningEffort.HIGH,
        )

        assertContains(claudeArguments, "--effort")
        assertEquals("high", claudeArguments[claudeArguments.indexOf("--effort") + 1])

        val cursor = DefaultAiRecognitionCliAdapter(ToolType.CURSOR, StructuredCliRunner())
        assertFailsWith<IllegalArgumentException> {
            cursor.argumentsFor(
                projectRoot = Path.of("project"),
                schemaFile = Path.of("schema.json"),
                finalMessageFile = Path.of("result.json"),
                emptyMcpFile = Path.of("empty-mcp.json"),
                safeClaudeSettings = Path.of("claude-settings.json"),
                modelId = null,
                reasoningEffort = AiReasoningEffort.HIGH,
            )
        }
    }
}
