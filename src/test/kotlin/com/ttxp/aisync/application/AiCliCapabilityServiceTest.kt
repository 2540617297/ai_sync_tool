package com.ttxp.aisync.application

import com.ttxp.aisync.domain.AiCliCapabilityStatus
import com.ttxp.aisync.domain.AiCliModel
import com.ttxp.aisync.domain.AiCliModelCatalog
import com.ttxp.aisync.domain.AiModelCatalogStatus
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AiCliCommandResolver
import com.ttxp.aisync.infrastructure.AiCliModelDiscovery
import com.ttxp.aisync.infrastructure.SafeCommandResult
import com.ttxp.aisync.infrastructure.SafeCommandRunner
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证 AI CLI 能力探测会在真正发送项目分析请求前拦截已知不兼容版本。 */
class AiCliCapabilityServiceTest {
    /** 旧 Codex 必须在版本阶段停止，不能继续执行登录检测并错误标记为可用。 */
    @Test
    fun `rejects codex below tested protocol version before authentication check`() {
        var invocationCount = 0
        val service = serviceWithRunner(run = { _, _, _ ->
            invocationCount += 1
            SafeCommandResult(0, "codex-cli 0.130.0-alpha.5")
        })

        val capability = service.detect(ToolType.CODEX, Path.of("."))

        assertEquals(AiCliCapabilityStatus.VERSION_UNSUPPORTED, capability.status)
        assertEquals(1, invocationCount)
        assertEquals("codex-cli 0.130.0-alpha.5", capability.version)
    }

    /** 达到最低协议版本且登录正常时保持原有 READY 行为。 */
    @Test
    fun `accepts tested codex version when authentication succeeds`() {
        var invocationCount = 0
        val service = serviceWithRunner(run = { _, _, _ ->
            invocationCount += 1
            if (invocationCount == 1) SafeCommandResult(0, "codex-cli 0.144.6")
            else SafeCommandResult(0, "Logged in using ChatGPT")
        })

        val capability = service.detect(ToolType.CODEX, Path.of("."))

        assertEquals(AiCliCapabilityStatus.READY, capability.status)
        assertEquals(2, invocationCount)
        assertEquals(AiModelCatalogStatus.UNSUPPORTED, capability.modelCatalog.status)
    }

    /** 模型目录读取成功时必须随 READY 结果返回，供界面生成模型下拉框。 */
    @Test
    fun `returns discovered models without launching a model inference`() {
        var invocationCount = 0
        val service = serviceWithRunner(
            run = { _, _, _ ->
                invocationCount += 1
                if (invocationCount == 1) SafeCommandResult(0, "cursor-agent 1.2.3")
                else SafeCommandResult(0, """{"loggedIn":true}""")
            },
            discover = {
                AiCliModelCatalog(
                    status = AiModelCatalogStatus.AVAILABLE,
                    models = listOf(AiCliModel("model-a", "Model A", isDefault = true)),
                )
            },
        )

        val capability = service.detect(ToolType.CURSOR, Path.of("."))

        assertEquals(AiCliCapabilityStatus.READY, capability.status)
        assertEquals(AiModelCatalogStatus.AVAILABLE, capability.modelCatalog.status)
        assertEquals(listOf("model-a"), capability.modelCatalog.models.map(AiCliModel::id))
        assertEquals(2, invocationCount)
    }

    /** 附加模型目录异常不能推翻已经通过的 CLI 启动和登录结论。 */
    @Test
    fun `keeps cli ready when model discovery fails`() {
        var invocationCount = 0
        val service = serviceWithRunner(
            run = { _, _, _ ->
                invocationCount += 1
                if (invocationCount == 1) SafeCommandResult(0, "claude 2.1.141")
                else SafeCommandResult(0, """{"authenticated":true}""")
            },
            discover = { throw IllegalStateException("catalog unavailable") },
        )

        val capability = service.detect(ToolType.CLAUDE, Path.of("."))

        assertEquals(AiCliCapabilityStatus.READY, capability.status)
        assertEquals(AiModelCatalogStatus.FAILED, capability.modelCatalog.status)
    }

    /** alpha/build 后缀不参与基础协议版本比较，但完整三段数字必须正确提取。 */
    @Test
    fun `parses semantic version from decorated cli output`() {
        assertEquals(SemanticCliVersion(0, 130, 0), SemanticCliVersion.parse("codex-cli 0.130.0-alpha.5"))
        assertEquals(SemanticCliVersion(1, 2, 3), SemanticCliVersion.parse("tool v1.2.3+build.9"))
        assertEquals(null, SemanticCliVersion.parse("unknown"))
    }

    /**
     * 使用固定模型发现替身，确保能力服务测试不会接触开发机真实 CLI 或账号模型目录。
     */
    private fun serviceWithRunner(
        run: (List<String>, Path, Duration) -> SafeCommandResult,
        discover: (ToolType) -> AiCliModelCatalog = {
            AiCliModelCatalog(AiModelCatalogStatus.UNSUPPORTED)
        },
    ): AiCliCapabilityService =
        AiCliCapabilityService(
            resolver = AiCliCommandResolver { tool, arguments -> listOf(tool.name.lowercase()) + arguments },
            runner = SafeCommandRunner(run),
            modelDiscovery = AiCliModelDiscovery { tool, _ -> discover(tool) },
        )
}
