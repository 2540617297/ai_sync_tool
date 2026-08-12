package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiScanScope
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.RecognizedAssetKind
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** 验证 CLI 外壳解析、枚举映射和项目内相对路径安全门。 */
class AiRecognitionJsonCodecTest {
    private val codec = AiRecognitionJsonCodec()

    /** Cursor stream-json 的最终 result 文本应被二次解析为合法资产。 */
    @Test
    fun `parses structured result from jsonl wrapper`() {
        val modelJson = validResult("knowledge")
        val raw = """
            {"type":"progress","message":"reading"}
            {"type":"result","result":${jsonString(modelJson)}}
        """.trimIndent()

        val assets = codec.parse(raw, RecognitionSource.AI_CURSOR)

        assertEquals(1, assets.size)
        assertEquals(RecognizedAssetKind.KNOWLEDGE, assets.single().kind)
        assertEquals("knowledge", assets.single().rootRelativePath)
    }

    /** 绝对路径不能进入识别草稿，即使 CLI 返回的其它字段都符合 Schema。 */
    @Test
    fun `rejects absolute result path`() {
        assertFailsWith<IllegalArgumentException> {
            codec.parse(validResult("C:/secret"), RecognitionSource.AI_CODEX)
        }
    }

    /**
     * 源码直读提示必须要求实际读取入口、区分 Skill 元数据，不得特别授权读取 CLI 原生上下文；
     * runtime-state.json 等普通文件必须跟随所属资产，不能再要求模型生成独立运行状态资产。
     */
    @Test
    fun `direct source prompt requires read inspection and skill package semantics`() {
        val prompt = codec.buildPrompt(
            AiRecognitionCliRequest(
                runId = "run",
                projectRoot = Path.of("."),
                projectFingerprint = "fingerprint",
                accessMode = AiAccessMode.DIRECT_SOURCE_READ,
                scanScope = AiScanScope.QUICK,
                deterministicAssets = emptyList(),
                snapshotPaths = listOf("skills/reviewer/SKILL.md", "skills/reviewer/agents/openai.yaml"),
            ),
        )

        assertContains(prompt, "不得只根据路径名称")
        assertContains(prompt, "只读 shell 命令")
        assertContains(prompt, "agents/openai.yaml 是 Skill 的展示与工具元数据，不是独立 AGENT")
        assertContains(prompt, "脚本/工具包必须阅读入口与代表性实现")
        assertContains(prompt, "优先核对确定性候选和明显入口")
        assertContains(prompt, "没有独立资产类型")
        assertFalse(prompt.contains("RUNTIME_STATE"))
        assertFalse(codec.schemaJson().contains("\"RUNTIME_STATE\""))
        assertFalse(codec.schemaJson().contains("\"LOCAL_STATE\""))
        // 项目源码直读授权已经覆盖普通文件读取，不应再单独授予原生上下文文件特殊地位。
        assertFalse(prompt.contains("AGENTS.md"))
        assertFalse(prompt.contains("CLAUDE.md"))
        assertFalse(prompt.contains("Cursor Rules"))
    }

    private fun validResult(path: String): String = """
        {
          "projectFingerprint":"fingerprint",
          "assetGroups":[{
            "name":"domain knowledge",
            "kind":"KNOWLEDGE",
            "rootPath":"$path",
            "members":[{"path":"$path","role":"ROOT","ownership":"PRIMARY","entryPoint":true}],
            "supportedTools":["CODEX"],
            "confidence":0.9,
            "evidence":["$path"],
            "warnings":[]
          }]
        }
    """.trimIndent()

    /** 把模型 JSON 安全编码为 JSON 字符串，测试不依赖生产 ObjectMapper 私有字段。 */
    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(char)
            }
        }
        append('"')
    }
}
