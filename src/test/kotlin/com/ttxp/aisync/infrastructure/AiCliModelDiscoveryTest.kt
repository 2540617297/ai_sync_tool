package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.AiModelCatalogStatus
import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证供应商模型发现只接受公开、安全且能稳定映射的能力数据。 */
class AiCliModelDiscoveryTest {
    /** Cursor 标题、提示和重复行应忽略，默认标记与展示名称必须正确拆分。 */
    @Test
    fun `parses cursor model list and preserves cli order`() {
        val discovery = PlatformAiCliModelDiscovery()

        val models = discovery.parseCursorModels(
            """
            Available models

            auto - Auto (current, default)
            gpt-5.3-codex - Codex 5.3
            claude-opus-5-thinking-high - Opus 5 Thinking (NO ZDR)
            gpt-5.3-codex - Duplicate
            Tip: use --model <id>
            """.trimIndent(),
        )

        assertEquals(listOf("auto", "gpt-5.3-codex", "claude-opus-5-thinking-high"), models.map { it.id })
        assertEquals("Auto", models.first().displayName)
        assertTrue(models.first().isDefault)
        assertFalse(models[1].isDefault)
        assertEquals("Opus 5 Thinking (NO ZDR)", models[2].displayName)
    }

    /** Claude 不枚举模型，但必须公开本机 CLI 已支持的 effort 范围。 */
    @Test
    fun `claude exposes effort capability without claiming a model catalog`() {
        val discovery = PlatformAiCliModelDiscovery(
            resolver = AiCliCommandResolver { _, arguments -> arguments },
            runner = SafeCommandRunner { _, _, _ -> error("Claude 模型能力不应启动外部命令") },
        )

        val catalog = discovery.discover(ToolType.CLAUDE, Path.of("."))

        assertEquals(AiModelCatalogStatus.UNSUPPORTED, catalog.status)
        assertEquals(
            listOf(
                AiReasoningEffort.LOW,
                AiReasoningEffort.MEDIUM,
                AiReasoningEffort.HIGH,
                AiReasoningEffort.XHIGH,
                AiReasoningEffort.MAX,
            ),
            catalog.supportedReasoningEfforts,
        )
        assertTrue(catalog.models.isEmpty())
    }

    /** Codex model/list 的默认模型、默认 effort 和模型级可选 effort 必须完整映射。 */
    @Test
    fun `parses codex model capabilities returned by app server`() {
        val client = CodexAppServerModelClient()
        val node = ObjectMapper().readTree(
            """
            {
              "id":"gpt-model",
              "model":"gpt-model",
              "displayName":"GPT Model",
              "isDefault":true,
              "defaultReasoningEffort":"medium",
              "supportedReasoningEfforts":[
                {"reasoningEffort":"low","description":"fast"},
                {"reasoningEffort":"medium","description":"balanced"},
                {"reasoningEffort":"ultra","description":"deep"}
              ]
            }
            """.trimIndent(),
        )

        val model = client.parseCodexModel(node) ?: error("合法 Codex 模型不应被过滤")

        assertEquals("gpt-model", model.id)
        assertEquals("GPT Model", model.displayName)
        assertTrue(model.isDefault)
        assertEquals(AiReasoningEffort.MEDIUM, model.defaultReasoningEffort)
        assertEquals(
            listOf(AiReasoningEffort.LOW, AiReasoningEffort.MEDIUM, AiReasoningEffort.ULTRA),
            model.supportedReasoningEfforts,
        )
    }
}
