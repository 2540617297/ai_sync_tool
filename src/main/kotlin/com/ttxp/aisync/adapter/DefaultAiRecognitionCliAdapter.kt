package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.RawCliOutputChunk
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AiCliCommandResolver
import com.ttxp.aisync.infrastructure.CliCancellationException
import com.ttxp.aisync.infrastructure.PlatformAiCliCommandResolver
import com.ttxp.aisync.infrastructure.StructuredCliRequest
import com.ttxp.aisync.infrastructure.StructuredCliRunner
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * 三类 CLI 的默认识别 Adapter。
 *
 * 工具差异只体现在固定参数和最终 JSON 外壳：Codex 使用 `--output-schema` 与独立最终消息文件，
 * Cursor 使用 Plan + JSON，Claude 使用 plan 权限、Read/Glob/Grep 白名单和空 MCP/Hook 设置。所有
 * 提示经 stdin 传入，不把源码、候选或用户内容拼进 Windows 命令行。
 */
class DefaultAiRecognitionCliAdapter(
    override val tool: ToolType,
    private val runner: StructuredCliRunner,
    private val resolver: AiCliCommandResolver = PlatformAiCliCommandResolver,
    private val codec: AiRecognitionJsonCodec = AiRecognitionJsonCodec(),
) : AiRecognitionCliAdapter {
    override suspend fun analyze(
        request: AiRecognitionCliRequest,
        onRawOutput: (RawCliOutputChunk) -> Unit,
    ): AiRecognitionCliResult {
        require(request.accessMode != AiAccessMode.AI_DISABLED) { "当前处于增强识别模式，尚未启用 AI 辅助" }
        val temp = Files.createTempDirectory("ai-sync-recognition-${tool.name.lowercase()}-")
        try {
            val schemaFile = temp.resolve("recognition-schema.json")
            val finalMessageFile = temp.resolve("final-result.json")
            val emptyMcpFile = temp.resolve("empty-mcp.json")
            val safeClaudeSettings = temp.resolve("claude-settings.json")
            Files.writeString(schemaFile, codec.schemaJson(), StandardCharsets.UTF_8)
            Files.writeString(emptyMcpFile, "{\"mcpServers\":{}}", StandardCharsets.UTF_8)
            Files.writeString(
                safeClaudeSettings,
                "{\"hooks\":{},\"permissions\":{\"deny\":[\"Bash\",\"Edit\",\"Write\",\"WebFetch\",\"WebSearch\"]}}",
                StandardCharsets.UTF_8,
            )
            val cliRoot = if (request.accessMode == AiAccessMode.DIRECT_SOURCE_READ) request.projectRoot else temp
            val arguments = argumentsFor(
                projectRoot = cliRoot,
                schemaFile = schemaFile,
                finalMessageFile = finalMessageFile,
                emptyMcpFile = emptyMcpFile,
                safeClaudeSettings = safeClaudeSettings,
                modelId = validatedModelId(request.modelId),
                reasoningEffort = request.reasoningEffort,
            )
            val execution = runner.run(
                StructuredCliRequest(
                    runId = request.runId,
                    command = resolver.resolve(tool, arguments),
                    workingDirectory = cliRoot,
                    prompt = codec.buildPrompt(request),
                ),
                onRawOutput,
            )
            check(!execution.timedOut) { "AI 分析超过最大运行时间" }
            if (execution.cancelled) throw CliCancellationException(execution.remainingProcessIds)
            check(execution.exitCode == 0) { classifyAiCliFailure(tool, execution) }
            val structuredText = when (tool) {
                ToolType.CODEX -> if (Files.isRegularFile(finalMessageFile)) {
                    Files.readString(finalMessageFile, StandardCharsets.UTF_8)
                } else {
                    execution.stdout
                }
                ToolType.CURSOR, ToolType.CLAUDE -> execution.stdout
            }
            return AiRecognitionCliResult(
                tool = tool,
                assets = codec.parse(
                    rawText = structuredText,
                    source = recognitionSource(tool),
                    expectedProjectFingerprint = request.projectFingerprint,
                ),
            )
        } finally {
            // 临时目录只包含应用生成 Schema、空配置和最终模型消息，不位于项目根；窗口结束后清理。
            temp.toFile().deleteRecursively()
        }
    }

    override fun cancel(runId: String): Boolean = runner.cancel(runId)

    /**
     * 根据工具、用户模型和供应商推理强度生成固定参数数组。
     *
     * 设为 `internal` 仅用于同模块契约测试验证参数顺序与安全选项；生产调用仍只来自 [analyze]。
     */
    internal fun argumentsFor(
        projectRoot: Path,
        schemaFile: Path,
        finalMessageFile: Path,
        emptyMcpFile: Path,
        safeClaudeSettings: Path,
        modelId: String?,
        reasoningEffort: AiReasoningEffort?,
    ): List<String> = when (tool) {
        ToolType.CODEX -> buildList {
            addAll(listOf(
            "exec",
            "--json",
            "--ephemeral",
            "--sandbox",
            "read-only",
            "--skip-git-repo-check",
            "-c",
            "mcp_servers={}",
            "--output-schema",
            schemaFile.toString(),
            "--output-last-message",
            finalMessageFile.toString(),
            "-C",
            projectRoot.toString(),
            ))
            modelId?.let { model ->
                add("--model")
                add(model)
            }
            /*
             * Codex 推理强度独立于应用扫描范围。用户不选择时完全省略配置，让模型目录声明的默认值
             * 生效；选择后只改变推理预算，不放宽 read-only sandbox，也不改变模型。
             */
            reasoningEffort?.let { effort ->
                add("-c")
                add("model_reasoning_effort=\"${effort.cliValue}\"")
            }
            add("-")
        }
        ToolType.CURSOR -> buildList {
            require(reasoningEffort == null) { "当前 Cursor CLI 不支持独立推理强度参数" }
            addAll(listOf(
            "--print",
            "--mode",
            "plan",
            "--sandbox",
            "enabled",
            "--output-format",
            "stream-json",
            "--stream-partial-output",
            "--trust",
            "--workspace",
            projectRoot.toString(),
            ))
            modelId?.let { model ->
                add("--model")
                add(model)
            }
        }
        ToolType.CLAUDE -> buildList {
            addAll(listOf(
            "-p",
            "--permission-mode",
            "plan",
            "--tools",
            "Read,Glob,Grep",
            "--disallowedTools",
            "Bash,Edit,Write,WebFetch,WebSearch",
            "--strict-mcp-config",
            "--mcp-config",
            emptyMcpFile.toString(),
            "--settings",
            safeClaudeSettings.toString(),
            "--setting-sources=",
            "--disable-slash-commands",
            "--no-chrome",
            "--no-session-persistence",
            "--output-format",
            "json",
            ))
            modelId?.let { model ->
                add("--model")
                add(model)
            }
            /*
             * Claude 公开提供 --effort；与 Codex 一样仅在用户明确选择时传参，默认由 CLI/模型决定。
             * 此参数不改变 plan 权限、只读工具白名单或空 MCP/Hook 安全配置。
             */
            reasoningEffort?.let { effort ->
                add("--effort")
                add(effort.cliValue)
            }
        }
    }

    /**
     * 模型 ID 最终会成为 CLI 参数，必须在进入 Windows `.cmd` 包装器前限制为供应商常见的安全字符。
     *
     * @param rawModelId 用户输入；空白表示沿用 CLI 默认模型。
     * @return 去除首尾空白后的模型 ID，或表示默认模型的 `null`。
     * @throws IllegalArgumentException 包含空格、引号、控制字符、shell 展开字符或长度超过 120 时抛出。
     */
    internal fun validatedModelId(rawModelId: String?): String? {
        val modelId = rawModelId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        require(MODEL_ID_PATTERN.matches(modelId)) {
            "模型 ID 只能包含字母、数字、点、下划线、斜线、冒号、加号和连字符，且最长 120 个字符"
        }
        return modelId
    }

    private fun recognitionSource(tool: ToolType): RecognitionSource = when (tool) {
        ToolType.CODEX -> RecognitionSource.AI_CODEX
        ToolType.CURSOR -> RecognitionSource.AI_CURSOR
        ToolType.CLAUDE -> RecognitionSource.AI_CLAUDE
    }

    private companion object {
        /** 供应商模型 ID 的命令行安全白名单；明确排除 `%`、`!`、引号和空白。 */
        val MODEL_ID_PATTERN = Regex("[A-Za-z0-9._/:+\\-]{1,120}")
    }
}

/**
 * 把常见 CLI 兼容性失败归一化为不含源码和原始响应正文的用户提示。
 *
 * 原始 stdout/stderr 已在控制台完整展示；这里仅匹配固定产品错误片段，禁止把整段输出复制到数据库
 * 的 error_summary 或普通日志。未知失败仍只报告工具名和退出码。
 */
internal fun classifyAiCliFailure(tool: ToolType, result: com.ttxp.aisync.infrastructure.StructuredCliResult): String {
    val combined = "${result.stdout}\n${result.stderr}".lowercase()
    return when {
        tool == ToolType.CODEX && combined.contains("requires a newer version of codex") ->
            "当前 Codex CLI 与所选模型不兼容。请执行 codex --upgrade，确认 codex --version 已更新后重试。"
        tool == ToolType.CODEX && combined.contains("failed to load models cache") && combined.contains("unknown variant") ->
            "当前 Codex CLI 无法解析新版模型缓存。请升级 Codex CLI 后重试。"
        else -> "${tool.displayName} CLI 运行失败，退出码 ${result.exitCode}"
    }
}
