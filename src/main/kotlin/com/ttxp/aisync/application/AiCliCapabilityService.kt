package com.ttxp.aisync.application

import com.ttxp.aisync.domain.AiCliCapability
import com.ttxp.aisync.domain.AiCliCapabilityStatus
import com.ttxp.aisync.domain.AiCliModelCatalog
import com.ttxp.aisync.domain.AiModelCatalogStatus
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AiCliCommandResolver
import com.ttxp.aisync.infrastructure.AiCliModelDiscovery
import com.ttxp.aisync.infrastructure.PlatformAiCliModelDiscovery
import com.ttxp.aisync.infrastructure.PlatformAiCliCommandResolver
import com.ttxp.aisync.infrastructure.ProcessBuilderSafeCommandRunner
import com.ttxp.aisync.infrastructure.SafeCommandRunner
import java.io.IOException
import java.nio.file.Path
import java.time.Duration

/**
 * 只读检测 Codex、Cursor、Claude CLI 的安装、版本、登录状态和模型选择能力。
 *
 * 检测命令固定且不包含项目正文、配置正文或密钥；应用不会自动安装、登录或读取认证文件。能力
 * 结果只是本次环境快照，真正分析前仍需再次检测并校验项目访问授权。模型目录读取是附加结果，
 * 失败不会把已经通过基础校验的 CLI 判定为不可用。
 */
class AiCliCapabilityService(
    private val resolver: AiCliCommandResolver = PlatformAiCliCommandResolver,
    private val runner: SafeCommandRunner = ProcessBuilderSafeCommandRunner,
    private val modelDiscovery: AiCliModelDiscovery = PlatformAiCliModelDiscovery(resolver, runner),
) {
    /** 检测一个 CLI；所有失败映射为稳定状态，不把原始认证输出写入错误消息。 */
    fun detect(tool: ToolType, workingDirectory: Path): AiCliCapability {
        val versionResult = runCatching {
            runner.run(resolver.resolve(tool, versionArguments(tool)), workingDirectory, DETECTION_TIMEOUT)
        }.getOrElse { error ->
            return if (error is IOException || error.cause is IOException) {
                AiCliCapability(
                    tool = tool,
                    status = AiCliCapabilityStatus.NOT_INSTALLED,
                    message = "未找到 ${tool.displayName} CLI。",
                )
            } else {
                AiCliCapability(
                    tool = tool,
                    status = AiCliCapabilityStatus.CHECK_FAILED,
                    message = "${tool.displayName} 版本检测失败。",
                )
            }
        }
        if (versionResult.exitCode != 0) {
            return AiCliCapability(
                tool = tool,
                status = AiCliCapabilityStatus.NOT_INSTALLED,
                message = "${tool.displayName} CLI 无法启动。",
            )
        }
        val version = versionResult.output.lineSequence().firstOrNull(String::isNotBlank)?.trim()
        if (version.isNullOrBlank()) {
            return AiCliCapability(
                tool = tool,
                status = AiCliCapabilityStatus.VERSION_UNSUPPORTED,
                message = "无法解析 CLI 版本。",
            )
        }
        minimumSupportedVersion(tool)?.let { minimum ->
            val actual = SemanticCliVersion.parse(version)
                ?: return AiCliCapability(
                    tool = tool,
                    status = AiCliCapabilityStatus.VERSION_UNSUPPORTED,
                    version = version,
                    message = "无法解析 ${tool.displayName} CLI 语义版本。",
                )
            if (actual < minimum) {
                return AiCliCapability(
                    tool = tool,
                    status = AiCliCapabilityStatus.VERSION_UNSUPPORTED,
                    version = version,
                    message = "检测到 $version；AI 辅助识别要求至少 ${minimum.displayName}。请升级 CLI 后重试。",
                )
            }
        }

        val authResult = runCatching {
            runner.run(resolver.resolve(tool, authenticationArguments(tool)), workingDirectory, DETECTION_TIMEOUT)
        }.getOrElse {
            return AiCliCapability(
                tool = tool,
                status = AiCliCapabilityStatus.CHECK_FAILED,
                version = version,
                message = "登录状态检测失败。",
            )
        }
        if (authResult.exitCode != 0 || reportsUnauthenticated(authResult.output)) {
            return AiCliCapability(
                tool = tool,
                status = AiCliCapabilityStatus.NOT_AUTHENTICATED,
                version = version,
                message = "请先在对应 CLI 中完成登录。",
            )
        }
        /*
         * 模型目录是增强能力，供应商目录暂时不可用时不能否定前面已经证明的启动与登录状态。这里
         * 仍将意外异常收敛为 FAILED，避免第三方实现异常让“校验”按钮一直停留在加载状态。
         */
        val catalog = runCatching { modelDiscovery.discover(tool, workingDirectory) }
            .getOrElse {
                AiCliModelCatalog(
                    status = AiModelCatalogStatus.FAILED,
                    message = "${tool.displayName} CLI 可用，但模型列表读取失败；仍可使用 CLI 默认模型。",
                )
            }
        return AiCliCapability(
            tool = tool,
            status = AiCliCapabilityStatus.READY,
            version = version,
            message = buildString {
                append("只读识别能力可用。")
                catalog.message?.let { append(' ').append(it) }
            },
            modelCatalog = catalog,
        )
    }

    /** 按产品确认顺序返回全部 CLI 能力，供“自动选择”使用。 */
    fun detectAll(workingDirectory: Path): List<AiCliCapability> =
        listOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE).map { detect(it, workingDirectory) }

    private fun versionArguments(tool: ToolType): List<String> = when (tool) {
        ToolType.CODEX -> listOf("--version")
        ToolType.CURSOR -> listOf("--version")
        ToolType.CLAUDE -> listOf("--version")
    }

    private fun authenticationArguments(tool: ToolType): List<String> = when (tool) {
        ToolType.CODEX -> listOf("login", "status")
        ToolType.CURSOR -> listOf("status", "--format", "json")
        ToolType.CLAUDE -> listOf("auth", "status", "--json")
    }

    private fun reportsUnauthenticated(output: String): Boolean {
        val normalized = output.lowercase()
        return normalized.contains("not logged") || normalized.contains("not authenticated") ||
            normalized.contains("\"authenticated\":false") || normalized.contains("\"loggedin\":false")
    }

    /**
     * 只对已有真实验收基线的 CLI 设置最低版本；该门槛保证参数协议可用，不宣称能预测所有未来模型。
     * 模型服务仍可能要求更高版本，此时由 Adapter 的稳定错误分类补充提示。
     */
    private fun minimumSupportedVersion(tool: ToolType): SemanticCliVersion? = when (tool) {
        ToolType.CODEX -> SemanticCliVersion(0, 144, 6)
        ToolType.CURSOR, ToolType.CLAUDE -> null
    }

    private companion object {
        val DETECTION_TIMEOUT: Duration = Duration.ofSeconds(15)
    }
}

/** 可从 `codex-cli 0.130.0-alpha.5` 等输出中提取并比较的三段语义版本。 */
internal data class SemanticCliVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<SemanticCliVersion> {
    /** 用数值分段比较，避免把 `0.9` 按字符串错误判定为高于 `0.144`。 */
    override fun compareTo(other: SemanticCliVersion): Int =
        compareValuesBy(this, other, SemanticCliVersion::major, SemanticCliVersion::minor, SemanticCliVersion::patch)

    /** 面向用户的稳定三段版本，不携带 alpha/build 后缀。 */
    val displayName: String get() = "$major.$minor.$patch"

    companion object {
        private val VERSION_PATTERN = Regex("(\\d+)\\.(\\d+)\\.(\\d+)")

        /** 找不到完整三段数字或数字溢出时返回 null，由能力服务映射为受控状态。 */
        fun parse(raw: String): SemanticCliVersion? {
            val match = VERSION_PATTERN.find(raw) ?: return null
            return runCatching {
                SemanticCliVersion(
                    major = match.groupValues[1].toInt(),
                    minor = match.groupValues[2].toInt(),
                    patch = match.groupValues[3].toInt(),
                )
            }.getOrNull()
        }
    }
}
