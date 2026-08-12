package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.AiScanScope
import com.ttxp.aisync.domain.RawCliOutputChunk
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path

/** AI CLI 分析请求；确定性候选用于缩小关注范围，但不会限制源码直读模式下的只读搜索。 */
data class AiRecognitionCliRequest(
    val runId: String,
    val projectRoot: Path,
    val projectFingerprint: String,
    val accessMode: AiAccessMode,
    /**
     * 用户指定的供应商模型 ID；`null` 表示沿用 CLI 自己的默认/自动选择，不由应用指定高级模型。
     */
    val modelId: String? = null,
    /** 应用控制的源码检查范围；不等同于供应商模型速度或推理预算。 */
    val scanScope: AiScanScope = AiScanScope.STANDARD,
    /**
     * 用户选择的供应商推理强度；`null` 表示使用所选模型/CLI 默认值。
     *
     * Cursor 当前不支持独立 effort 参数，调用方必须保持 null；Codex 和 Claude 分别映射到自己的
     * CLI 参数。该值不会改变只读沙箱或扫描范围。
     */
    val reasoningEffort: AiReasoningEffort? = null,
    val deterministicAssets: List<RecognizedAsset>,
    val snapshotPaths: List<String> = emptyList(),
)

/** 通过严格应用校验后的 AI 识别结果。 */
data class AiRecognitionCliResult(
    val tool: ToolType,
    val assets: List<RecognizedAsset>,
)

/**
 * Codex、Cursor、Claude 识别适配器的统一边界。
 *
 * Adapter 负责构造固定安全参数、启动 CLI 和解析结构化输出；它不能写项目、安装依赖、自动切换
 * 服务商或把原始输出保存到数据库。
 */
interface AiRecognitionCliAdapter {
    val tool: ToolType

    /** 执行一次分析；失败必须抛出可读异常，由会话管理器保留确定性草稿并进入失败状态。 */
    suspend fun analyze(
        request: AiRecognitionCliRequest,
        onRawOutput: (RawCliOutputChunk) -> Unit,
    ): AiRecognitionCliResult

    /** 终止该 Adapter 当前指定 runId 的 CLI 进程树。 */
    fun cancel(runId: String): Boolean
}
