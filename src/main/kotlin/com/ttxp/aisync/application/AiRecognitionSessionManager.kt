package com.ttxp.aisync.application

import com.ttxp.aisync.adapter.AiRecognitionCliAdapter
import com.ttxp.aisync.adapter.AiRecognitionCliRequest
import com.ttxp.aisync.adapter.DefaultAiRecognitionCliAdapter
import com.ttxp.aisync.domain.AiAccessMode
import com.ttxp.aisync.domain.AiCliCapability
import com.ttxp.aisync.domain.AiCliCapabilityStatus
import com.ttxp.aisync.domain.AiReasoningEffort
import com.ttxp.aisync.domain.AiRecognitionSessionSnapshot
import com.ttxp.aisync.domain.AiScanScope
import com.ttxp.aisync.domain.RawCliOutputSnapshot
import com.ttxp.aisync.domain.RecognitionRunStatus
import com.ttxp.aisync.domain.RecognizedAssetPreview
import com.ttxp.aisync.domain.RecognizedAssetTextPreview
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.RawCliOutputBuffer
import com.ttxp.aisync.infrastructure.RawCliOutputExportService
import com.ttxp.aisync.infrastructure.CliCancellationException
import com.ttxp.aisync.infrastructure.StructuredCliRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 应用级 AI 识别会话和全局单任务队列。
 *
 * 确定性扫描可以并行准备草稿，但任何时刻最多启动一个 AI CLI。队列仅驻留当前进程；应用重启
 * 不会自动重发源码。原始输出也只存在 [RawCliOutputBuffer]，不会随结构化草稿进入数据库。
 */
class AiRecognitionSessionManager(
    private val recognitionService: ProjectAiRecognitionService,
    private val capabilityService: AiCliCapabilityService = AiCliCapabilityService(),
    private val outputExportService: RawCliOutputExportService = RawCliOutputExportService(),
    adapters: List<AiRecognitionCliAdapter> = defaultAdapters(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private data class PendingRequest(
        val requestId: String,
        val projectId: String,
        val accessMode: AiAccessMode,
        val requestedTool: ToolType?,
        val authorizationConfirmed: Boolean,
        val modelId: String?,
        val scanScope: AiScanScope,
        val reasoningEffort: AiReasoningEffort?,
        val draftId: String,
        val actualTool: ToolType,
        val capability: AiCliCapability,
    )

    private val adapterByTool = adapters.associateBy(AiRecognitionCliAdapter::tool)
    private val queueLock = Any()
    private val queue = ArrayDeque<PendingRequest>()
    private var active: PendingRequest? = null
    private val outputBuffers = ConcurrentHashMap<String, RawCliOutputBuffer>()
    private val mutableSessions = MutableStateFlow<Map<String, AiRecognitionSessionSnapshot>>(emptyMap())

    /** 每个项目最近一个运行期会话；UI 按项目 ID 订阅，不会把其它项目输出串到当前窗口。 */
    val sessions: StateFlow<Map<String, AiRecognitionSessionSnapshot>> = mutableSessions.asStateFlow()

    /** UI 在用户显式选择 CLI 时查询持久化授权；自动模式仍需在实际选出 CLI 后展示一次确认。 */
    fun isAuthorized(projectId: String, tool: ToolType, accessMode: AiAccessMode): Boolean =
        recognitionService.isAuthorized(projectId, tool, accessMode)

    /**
     * 先执行确定性识别，再按授权和能力检测结果加入全局 AI 队列。
     *
     * [requestedTool] 为 `null` 表示用户明确选择“自动”；此时按 Codex、Cursor、Claude 顺序选择。
     * 显式 CLI 失败时只保留确定性结果，不会静默切换服务商。
     */
    fun start(
        projectId: String,
        accessMode: AiAccessMode,
        requestedTool: ToolType?,
        authorizationConfirmed: Boolean,
        modelId: String? = null,
        scanScope: AiScanScope = AiScanScope.STANDARD,
        reasoningEffort: AiReasoningEffort? = null,
    ) {
        val requestId = UUID.randomUUID().toString()
        updateSession(
            projectId,
            AiRecognitionSessionSnapshot(
                requestId = requestId,
                projectId = projectId,
                status = RecognitionRunStatus.SCANNING,
                /*
                 * 启动 AI 会创建新的运行快照，但“手动操作项”属于项目长期状态，不能因为切换
                 * 识别方式在界面上短暂消失。
                 */
                suppressingDecisions = currentSession(projectId).suppressingDecisions,
                message = "正在执行确定性扫描……",
            ),
        )
        scope.launch {
            runCatching {
                val root = recognitionService.requireProjectRoot(projectId)
                val capability = if (accessMode == AiAccessMode.AI_DISABLED) null else selectCapability(root, requestedTool)
                val actualTool = capability?.tool
                val deterministic = recognitionService.prepareDraft(projectId, accessMode, actualTool)
                if (accessMode == AiAccessMode.AI_DISABLED) {
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            status = RecognitionRunStatus.REVIEW_REQUIRED,
                            draft = deterministic.draft,
                            pathEntries = deterministic.pathEntries,
                            message = "已完成确定性识别，当前未调用 AI CLI。",
                        ),
                    )
                    return@runCatching
                }
                if (capability == null || capability.status != AiCliCapabilityStatus.READY || actualTool == null) {
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            status = RecognitionRunStatus.REVIEW_REQUIRED,
                            draft = deterministic.draft,
                            pathEntries = deterministic.pathEntries,
                            capability = capability,
                            message = capability?.message ?: "没有可用的 AI CLI，已保留确定性结果。",
                        ),
                    )
                    return@runCatching
                }
                val alreadyAuthorized = recognitionService.isAuthorized(projectId, actualTool, accessMode)
                check(alreadyAuthorized || authorizationConfirmed) {
                    "尚未授权 ${actualTool.displayName} 以“${accessMode.displayName}”分析该项目。"
                }
                if (!alreadyAuthorized) recognitionService.authorize(projectId, actualTool, accessMode)
                enqueue(
                    PendingRequest(
                        requestId = requestId,
                        projectId = projectId,
                        accessMode = accessMode,
                        requestedTool = requestedTool,
                        authorizationConfirmed = authorizationConfirmed,
                        modelId = modelId,
                        scanScope = scanScope,
                        reasoningEffort = reasoningEffort,
                        draftId = deterministic.draft.id,
                        actualTool = actualTool,
                        capability = capability,
                    ),
                    deterministic,
                )
            }.onFailure { error ->
                val existing = currentSession(projectId)
                updateSession(
                    projectId,
                    existing.copy(
                        status = RecognitionRunStatus.FAILED,
                        message = safeFailureMessage(error),
                    ),
                )
            }
        }
    }

    /**
     * 打开“增强识别”工作台时立即执行确定性扫描并建立可编辑目录树。
     *
     * 该动作不启动 CLI、不要求源码授权，也不修改项目文件；上一轮仍存在的人工普通路径标签会由
     * [ProjectAiRecognitionService.prepareDraft] 合并进新草稿，确保二级框可独立于 AI 使用。
     */
    fun openPreciseRecognition(projectId: String) {
        updateSession(
            projectId,
            currentSession(projectId).copy(
                projectId = projectId,
                status = RecognitionRunStatus.SCANNING,
                message = "正在准备增强识别目录树……",
            ),
        )
        scope.launch {
            runCatching {
                recognitionService.prepareDraft(projectId, AiAccessMode.AI_DISABLED, null)
            }.onSuccess { snapshot ->
                updateSession(
                    projectId,
                    currentSession(projectId).copy(
                        projectId = projectId,
                        status = snapshot.draft.status,
                        draft = snapshot.draft,
                        pathEntries = snapshot.pathEntries,
                        suppressingDecisions = recognitionService.findSuppressingAssetDecisions(projectId),
                        capability = null,
                        capabilityChecking = false,
                        message = if (snapshot.treeTruncated) {
                            "增强识别已完成；目录树超过展示上限，当前视图已截断。"
                        } else {
                            "增强识别已完成，可直接维护目录标签和资产组。"
                        },
                    ),
                )
            }.onFailure { error ->
                updateSession(
                    projectId,
                    currentSession(projectId).copy(
                        status = RecognitionRunStatus.FAILED,
                        capabilityChecking = false,
                        message = safeFailureMessage(error),
                    ),
                )
            }
        }
    }

    /**
     * 校验用户明确选择的 CLI 是否可启动、版本受支持且已登录，并读取其公开模型能力。
     *
     * 校验命令不读取项目正文、不启动正式识别、不保存认证信息，也不会创建一次模型推理。Codex
     * 通过 app-server `model/list`、Cursor 通过 `models` 读取当前目录；Claude 没有稳定枚举命令，
     * 因而保留默认/人工模型入口。模型目录失败不影响已经确认的 CLI READY 状态。
     */
    fun validateCapability(projectId: String, tool: ToolType) {
        updateSession(
            projectId,
            currentSession(projectId).copy(
                capabilityChecking = true,
                message = "正在校验 ${tool.displayName} CLI、登录状态与模型目录……",
            ),
        )
        scope.launch {
            runCatching {
                val root = recognitionService.requireProjectRoot(projectId)
                capabilityService.detect(tool, root)
            }.onSuccess { capability ->
                updateSession(
                    projectId,
                    currentSession(projectId).copy(
                        capability = capability,
                        capabilityChecking = false,
                        message = capability.message,
                    ),
                )
            }.onFailure { error ->
                updateSession(
                    projectId,
                    currentSession(projectId).copy(
                        capabilityChecking = false,
                        message = safeFailureMessage(error),
                    ),
                )
            }
        }
    }

    /** 恢复结构化草稿；不自动启动 CLI，也不恢复上次原始输出。 */
    fun loadLatest(projectId: String) {
        scope.launch {
            runCatching { recognitionService.loadLatest(projectId) }
                .onSuccess { snapshot ->
                    if (snapshot == null) {
                        updateSession(projectId, AiRecognitionSessionSnapshot(projectId = projectId))
                    } else {
                        updateSession(
                            projectId,
                            AiRecognitionSessionSnapshot(
                                projectId = projectId,
                                status = snapshot.draft.status,
                                draft = snapshot.draft,
                                pathEntries = snapshot.pathEntries,
                                message = if (snapshot.treeTruncated) "目录树超过上限，已截断展示。" else "已恢复最近识别草稿。",
                            ),
                        )
                    }
                }
                .onFailure { error ->
                    updateSession(
                        projectId,
                        AiRecognitionSessionSnapshot(
                            projectId = projectId,
                            status = RecognitionRunStatus.FAILED,
                            message = safeFailureMessage(error),
                        ),
                    )
                }
        }
    }

    /** 用户修改标签后立即保存并刷新当前内存草稿。 */
    fun updateAssetKind(projectId: String, runId: String, assetId: String, kind: RecognizedAssetKind) {
        scope.launch {
            runCatching { recognitionService.updateAssetKind(runId, assetId, kind) }
                .onSuccess { draft -> updateSession(projectId, currentSession(projectId).copy(draft = draft, status = draft.status, message = "草稿已自动保存。")) }
                .onFailure { error -> updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error))) }
        }
    }

    /** 为物理树中的任意路径新增或修改用户标签，并自动保存草稿。 */
    fun setPathKind(projectId: String, runId: String, relativePath: String, kind: RecognizedAssetKind) {
        scope.launch {
            runCatching { recognitionService.setPathKind(runId, relativePath, kind) }
                .onSuccess { draft ->
                    /*
                     * 路径标识可能与已有资产合并并改变多个成员归属，统一重映射整棵内存树，避免只
                     * 更新当前行后留下其它行的旧资产 ID，进而破坏右侧点击后的跨目录高亮。
                     */
                    val entries = recognitionService.mapTreeAssets(
                        currentSession(projectId).pathEntries,
                        draft.assets,
                    )
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            draft = draft,
                            status = draft.status,
                            pathEntries = entries,
                            message = "路径标签已自动保存。",
                        ),
                    )
                }
                .onFailure { error -> updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error))) }
        }
    }

    /** 合并用户勾选的逻辑资产并自动保存。 */
    fun mergeAssets(projectId: String, runId: String, assetIds: Set<String>) {
        mutateDraft(projectId, "资产已合并，草稿已自动保存。") {
            recognitionService.mergeAssets(runId, assetIds)
        }
    }

    /** 按成员拆分一个逻辑资产并自动保存。 */
    fun splitAsset(projectId: String, runId: String, assetId: String) {
        mutateDraft(projectId, "资产已按成员拆分，草稿已自动保存。") {
            recognitionService.splitAsset(runId, assetId)
        }
    }

    /** 移除一个逻辑资产标签，不删除真实文件。 */
    fun removeAsset(projectId: String, runId: String, assetId: String) {
        mutateDraft(projectId, "资产标签已移除，真实文件未修改。") {
            recognitionService.removeAsset(runId, assetId)
        }
    }

    /**
     * 从“手动操作项”恢复单个被忽略/撤销的路径，并整体刷新当前增强识别工作区。
     *
     * 服务层负责清除持久化决策和必要时重建普通路径标签；管理器只调度后台 I/O、替换会话快照，
     * 不直接访问项目文件或 SQLite。
     */
    fun restoreSuppressingDecision(projectId: String, identityKey: String) {
        if (currentSession(projectId).status in RUNNING_STATES) {
            updateSession(
                projectId,
                currentSession(projectId).copy(message = "CLI 运行期间不能恢复手动操作项，请先停止本轮分析。"),
            )
            return
        }
        val fallbackStatus = currentSession(projectId).status
        updateSession(
            projectId,
            currentSession(projectId).copy(
                status = RecognitionRunStatus.SCANNING,
                message = "正在恢复手动操作项并重新扫描……",
            ),
        )
        scope.launch {
            runCatching { recognitionService.restoreSuppressingAssetDecision(projectId, identityKey) }
                .onSuccess { result ->
                    val snapshot = result.snapshot
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            status = snapshot.draft.status,
                            draft = snapshot.draft,
                            pathEntries = snapshot.pathEntries,
                            suppressingDecisions = recognitionService.findSuppressingAssetDecisions(projectId),
                            message = "已恢复该路径并重新执行增强识别；项目文件未修改。",
                        ),
                    )
                }
                .onFailure { error ->
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(status = fallbackStatus, message = safeFailureMessage(error)),
                    )
                }
        }
    }

    /**
     * 清除当前项目全部 `IGNORED / REVOKED` 决策并回到默认扫描结果。
     *
     * `CONFIRMED` 正式确认事实、项目文件、普通扫描缓存以外的同步历史均不删除；服务层完成清理后
     * 会立即重建扫描缓存与草稿，避免 UI 显示已清空但候选尚未恢复的中间状态。
     */
    fun restoreDefaultSuppressingDecisions(projectId: String) {
        if (currentSession(projectId).status in RUNNING_STATES) {
            updateSession(
                projectId,
                currentSession(projectId).copy(message = "CLI 运行期间不能恢复默认，请先停止本轮分析。"),
            )
            return
        }
        val fallbackStatus = currentSession(projectId).status
        updateSession(
            projectId,
            currentSession(projectId).copy(
                status = RecognitionRunStatus.SCANNING,
                message = "正在清除忽略/移除记录并恢复默认识别……",
            ),
        )
        scope.launch {
            runCatching { recognitionService.restoreDefaultSuppressingDecisions(projectId) }
                .onSuccess { result ->
                    val snapshot = result.snapshot
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            status = snapshot.draft.status,
                            draft = snapshot.draft,
                            pathEntries = snapshot.pathEntries,
                            suppressingDecisions = recognitionService.findSuppressingAssetDecisions(projectId),
                            message = "已清除 ${result.restoredCount} 条忽略/移除记录并恢复默认识别；项目文件未修改。",
                        ),
                    )
                }
                .onFailure { error ->
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(status = fallbackStatus, message = safeFailureMessage(error)),
                    )
                }
        }
    }

    /**
     * 为 Skill 保存一个人工外部文件/目录依赖并立即刷新项目发现缓存。
     *
     * 参数已经由 UI 收集，但所有路径、文件类型、Hash 和目标碰撞仍由应用服务复核；成功消息不表示
     * 已发布中央制品或写入任何目标项目。
     */
    fun upsertSkillExternalDependency(
        projectId: String,
        runId: String,
        assetId: String,
        sourceRelativePath: String,
        role: com.ttxp.aisync.domain.RecognitionPathRole,
        inclusionMode: com.ttxp.aisync.domain.SkillDependencyInclusionMode,
        targetRelativePath: String?,
    ) {
        mutateDraft(projectId, "Skill 外部依赖已保存；发布中央版本后才会进入同步内容。") {
            recognitionService.upsertSkillExternalDependency(
                runId = runId,
                assetId = assetId,
                sourceRelativePath = sourceRelativePath,
                role = role,
                inclusionMode = inclusionMode,
                targetRelativePath = targetRelativePath,
            )
        }
    }

    /** 移除 Skill 的一条外部文件/目录依赖；不删除来源和既有中央 Revision。 */
    fun removeSkillExternalDependency(
        projectId: String,
        runId: String,
        assetId: String,
        sourceRelativePath: String,
    ) {
        mutateDraft(projectId, "Skill 外部依赖已移除；既有中央版本保持不变。") {
            recognitionService.removeSkillExternalDependency(runId, assetId, sourceRelativePath)
        }
    }

    /**
     * 单独确认一个逻辑资产；支持中央协议时由服务层立即归集，其余待审核资产不受影响。
     */
    fun confirmAsset(projectId: String, runId: String, assetId: String) {
        scope.launch {
            runCatching { recognitionService.confirmAsset(runId, assetId) }
                .onSuccess { draft ->
                    val confirmed = draft.assets.first { it.id == assetId }
                    val message = when (confirmed.kind) {
                        RecognizedAssetKind.SKILL -> "资产“${confirmed.name}”已确认，并已进入项目 Skill 归集。"
                        RecognizedAssetKind.MCP_CONFIG, RecognizedAssetKind.RULE ->
                            "资产“${confirmed.name}”已确认，并已进入项目发现。"
                        else -> "资产“${confirmed.name}”已确认并写入项目资产明细。"
                    }
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            draft = draft,
                            status = draft.status,
                            suppressingDecisions = recognitionService.findSuppressingAssetDecisions(projectId),
                            message = message,
                        ),
                    )
                }
                .onFailure { error -> updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error))) }
        }
    }

    /**
     * 取消单个资产确认并刷新当前会话。
     *
     * 服务层会同时写入长期 REVOKED 决策并重建项目扫描缓存；这里仅负责异步调度和用户消息，不直接
     * 修改项目文件或扫描缓存。
     */
    fun revokeAsset(projectId: String, runId: String, assetId: String) {
        scope.launch {
            runCatching { recognitionService.revokeAsset(runId, assetId) }
                .onSuccess { draft ->
                    val revoked = draft.assets.first { it.id == assetId }
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            draft = draft,
                            status = draft.status,
                            suppressingDecisions = recognitionService.findSuppressingAssetDecisions(projectId),
                            message = "已取消“${revoked.name}”的确认并撤出项目增强识别归集；本地文件未修改。",
                        ),
                    )
                }
                .onFailure { error ->
                    updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error)))
                }
        }
    }

    /** 后台打开资产根所在本地文件夹；成功或失败均通过当前会话消息反馈。 */
    fun openAssetFolder(projectId: String, runId: String, assetId: String) {
        scope.launch {
            runCatching { recognitionService.openAssetFolder(runId, assetId) }
                .onSuccess { folder ->
                    updateSession(projectId, currentSession(projectId).copy(message = "已打开资产文件夹：$folder"))
                }
                .onFailure { error ->
                    updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error)))
                }
        }
    }

    /** 在后台打开左侧目录树条目对应文件夹；文件条目会打开父目录。 */
    fun openRecognitionFolder(projectId: String, runId: String, relativePath: String) {
        scope.launch {
            runCatching { recognitionService.openRecognitionFolder(runId, relativePath) }
                .onSuccess { folder ->
                    updateSession(projectId, currentSession(projectId).copy(message = "已打开文件夹：$folder"))
                }
                .onFailure { error ->
                    updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error)))
                }
        }
    }

    /** 在 IO 调度器中生成资产只读目录清单，避免大型目录遍历阻塞 Compose 事件线程。 */
    suspend fun inspectAsset(runId: String, assetId: String): RecognizedAssetPreview =
        withContext(Dispatchers.IO) { recognitionService.inspectAsset(runId, assetId) }

    /** 在 IO 调度器中读取一个有界文本预览；正文仅返回调用窗口，不进入会话或数据库。 */
    suspend fun readAssetText(runId: String, assetId: String, relativePath: String): RecognizedAssetTextPreview =
        withContext(Dispatchers.IO) { recognitionService.readAssetText(runId, assetId, relativePath) }

    /** 在 IO 调度器中读取目录树文件的有界只读正文；内容只返回预览窗口，不写会话或数据库。 */
    suspend fun readRecognitionText(runId: String, relativePath: String): RecognizedAssetTextPreview =
        withContext(Dispatchers.IO) { recognitionService.readRecognitionText(runId, relativePath) }

    /**
     * 停止运行中的 CLI 或移除排队请求。
     *
     * 运行中取消会真正终止进程树；不会仅停止 UI 输出。被取消的 AI 结果无论是否完整都不合入草稿。
     */
    fun cancel(projectId: String) {
        val session = currentSession(projectId)
        val requestId = session.requestId ?: return
        synchronized(queueLock) {
            val queued = queue.firstOrNull { it.requestId == requestId }
            if (queued != null) {
                queue.remove(queued)
                val draft = runCatching {
                    recognitionService.markRunState(queued.draftId, RecognitionRunStatus.CANCELLED, "用户取消了排队任务。")
                }.getOrNull()
                updateSession(
                    projectId,
                    session.copy(status = RecognitionRunStatus.CANCELLED, queuePosition = null, draft = draft ?: session.draft, message = "已取消排队，未启动 CLI。"),
                )
                refreshQueuePositionsLocked()
                return
            }
            val runningRequest = active?.takeIf { it.requestId == requestId } ?: return
            updateSession(projectId, session.copy(status = RecognitionRunStatus.CANCEL_REQUESTED, message = "正在终止 CLI 进程树……"))
            runCatching {
                recognitionService.markRunState(runningRequest.draftId, RecognitionRunStatus.CANCEL_REQUESTED, "用户请求停止 AI 分析。")
            }
            adapterByTool.getValue(runningRequest.actualTool).cancel(runningRequest.draftId)
        }
    }

    /** 窗口关闭后释放该项目原始输出；运行中窗口必须先调用 [cancel] 并等待终态。 */
    fun release(projectId: String) {
        val status = currentSession(projectId).status
        if (status in RUNNING_STATES) {
            cancel(projectId)
            return
        }
        outputBuffers.remove(projectId)
        val current = currentSession(projectId)
        updateSession(projectId, current.copy(rawOutput = RawCliOutputSnapshot(emptyList(), 0L, 0, false)))
    }

    /** 用户二次确认并选择目标文件后，导出当前内存中的原始输出快照。 */
    fun exportRawOutput(projectId: String, target: java.nio.file.Path) {
        scope.launch {
            runCatching { outputExportService.export(currentSession(projectId).rawOutput, target) }
                .onSuccess { exported ->
                    updateSession(projectId, currentSession(projectId).copy(message = "原始输出已导出：$exported"))
                }
                .onFailure { error ->
                    updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error)))
                }
        }
    }

    private fun selectCapability(root: java.nio.file.Path, requestedTool: ToolType?): AiCliCapability? {
        if (requestedTool != null) return capabilityService.detect(requestedTool, root)
        val detected = capabilityService.detectAll(root)
        return detected.firstOrNull { it.status == AiCliCapabilityStatus.READY } ?: detected.firstOrNull()
    }

    private fun enqueue(request: PendingRequest, deterministic: ProjectAiRecognitionService.WorkspaceSnapshot) {
        synchronized(queueLock) {
            queue += request
            val draft = recognitionService.markRunState(request.draftId, RecognitionRunStatus.QUEUED, null)
            updateSession(
                request.projectId,
                currentSession(request.projectId).copy(
                    requestId = request.requestId,
                    projectId = request.projectId,
                    status = RecognitionRunStatus.QUEUED,
                    queuePosition = queue.size + if (active == null) 0 else 1,
                    draft = draft,
                    pathEntries = deterministic.pathEntries,
                    capability = request.capability,
                    message = "已加入 AI 分析队列。",
                ),
            )
            pumpLocked()
        }
    }

    /** 调用方持有 [queueLock]；从队首启动一个任务，完成后再泵下一项。 */
    private fun pumpLocked() {
        if (active != null || queue.isEmpty()) return
        val request = queue.removeFirst()
        active = request
        refreshQueuePositionsLocked()
        scope.launch {
            execute(request)
            synchronized(queueLock) {
                if (active?.requestId == request.requestId) active = null
                pumpLocked()
            }
        }
    }

    private suspend fun execute(request: PendingRequest) {
        val adapter = adapterByTool[request.actualTool] ?: error("未注册 ${request.actualTool.displayName} 识别 Adapter")
        val buffer = RawCliOutputBuffer()
        outputBuffers[request.projectId] = buffer
        val publishClock = AtomicLong(0L)
        val analyzingDraft = recognitionService.markRunState(request.draftId, RecognitionRunStatus.AI_ANALYZING, null)
        updateSession(
            request.projectId,
            currentSession(request.projectId).copy(
                status = RecognitionRunStatus.AI_ANALYZING,
                queuePosition = null,
                draft = analyzingDraft,
                rawOutput = buffer.snapshot(),
                message = "${request.actualTool.displayName} 正在只读分析，可随时停止。",
            ),
        )
        runCatching {
            val root = recognitionService.requireProjectRoot(request.projectId)
            val result = adapter.analyze(
                AiRecognitionCliRequest(
                    runId = request.draftId,
                    projectRoot = root,
                    projectFingerprint = analyzingDraft.projectFingerprint,
                    accessMode = request.accessMode,
                    modelId = request.modelId,
                    scanScope = request.scanScope,
                    reasoningEffort = request.reasoningEffort,
                    deterministicAssets = analyzingDraft.assets,
                    snapshotPaths = currentSession(request.projectId).pathEntries.map { it.relativePath },
                ),
            ) { chunk ->
                val raw = buffer.append(chunk)
                val now = System.currentTimeMillis()
                val previous = publishClock.get()
                if (now - previous >= RAW_UI_PUBLISH_INTERVAL_MILLIS && publishClock.compareAndSet(previous, now)) {
                    updateSession(request.projectId, currentSession(request.projectId).copy(rawOutput = raw))
                }
            }
            val currentStatus = currentSession(request.projectId).status
            check(currentStatus !in setOf(RecognitionRunStatus.CANCEL_REQUESTED, RecognitionRunStatus.CANCELLING)) {
                "AI 分析已由用户停止"
            }
            val fingerprint = recognitionService.currentFingerprint(request.projectId)
            recognitionService.mergeAiResult(
                runId = request.draftId,
                aiAssets = result.assets,
                cliTool = request.actualTool,
                cliVersion = request.capability.version,
                postRunFingerprint = fingerprint,
            )
        }.onSuccess { draft ->
            val current = currentSession(request.projectId)
            /*
             * AI 会新增资产或重组确定性资产成员；CLI 完成后必须立即把最终草稿 UUID 回写到物理树
             * 映射，否则新 AI 资产在右侧可见，但点击时左侧没有任何行能命中 focusedAssetId。
             */
            val remappedEntries = recognitionService.mapTreeAssets(current.pathEntries, draft.assets)
            updateSession(
                request.projectId,
                current.copy(
                    status = draft.status,
                    draft = draft,
                    pathEntries = remappedEntries,
                    rawOutput = buffer.snapshot(),
                    message = if (draft.status == RecognitionRunStatus.SOURCE_CHANGED_DURING_RUN) {
                        "分析已完成，但项目现场发生变化，请复核或重新识别。"
                    } else {
                        "AI 分析完成，请检查目录标签后确认。"
                    },
                ),
            )
        }.onFailure { error ->
            val cancellationRequested = currentSession(request.projectId).status in setOf(
                RecognitionRunStatus.CANCEL_REQUESTED,
                RecognitionRunStatus.CANCELLING,
            ) || error.message.orEmpty().contains("停止")
            val cancelFailed = error is CliCancellationException && error.remainingProcessIds.isNotEmpty()
            val status = when {
                cancelFailed -> RecognitionRunStatus.CANCEL_FAILED
                cancellationRequested -> RecognitionRunStatus.CANCELLED
                else -> RecognitionRunStatus.FAILED
            }
            val message = when {
                cancelFailed -> safeFailureMessage(error)
                cancellationRequested -> "CLI 已停止，本轮 AI 结果已丢弃。"
                else -> safeFailureMessage(error)
            }
            val draft = runCatching { recognitionService.markRunState(request.draftId, status, message) }.getOrNull()
            updateSession(
                request.projectId,
                currentSession(request.projectId).copy(
                    status = status,
                    draft = draft ?: currentSession(request.projectId).draft,
                    rawOutput = buffer.snapshot(),
                    message = message,
                ),
            )
        }
    }

    private fun refreshQueuePositionsLocked() {
        queue.forEachIndexed { index, request ->
            updateSession(
                request.projectId,
                currentSession(request.projectId).copy(queuePosition = index + 1, status = RecognitionRunStatus.QUEUED),
            )
        }
    }

    /** 执行纯草稿变更并同步刷新物理树的资产 ID/标签映射。 */
    private fun mutateDraft(
        projectId: String,
        successMessage: String,
        mutation: () -> com.ttxp.aisync.domain.RecognitionDraft,
    ) {
        scope.launch {
            runCatching(mutation)
                .onSuccess { draft ->
                    /*
                     * 合并、拆分、移除和确认均可能改变资产 UUID 或成员集合，必须以保存后的最终草稿
                     * 为准统一重建目录映射，确保标签和点击高亮在同一帧内保持一致。
                     */
                    val entries = recognitionService.mapTreeAssets(
                        currentSession(projectId).pathEntries,
                        draft.assets,
                    )
                    updateSession(
                        projectId,
                        currentSession(projectId).copy(
                            draft = draft,
                            status = draft.status,
                            pathEntries = entries,
                            suppressingDecisions = recognitionService.findSuppressingAssetDecisions(projectId),
                            message = successMessage,
                        ),
                    )
                }
                .onFailure { error -> updateSession(projectId, currentSession(projectId).copy(message = safeFailureMessage(error))) }
        }
    }

    private fun currentSession(projectId: String): AiRecognitionSessionSnapshot =
        mutableSessions.value[projectId] ?: AiRecognitionSessionSnapshot(projectId = projectId)

    private fun updateSession(projectId: String, snapshot: AiRecognitionSessionSnapshot) {
        mutableSessions.update { current -> current.toMutableMap().apply { put(projectId, snapshot) } }
    }

    /** 错误摘要不携带 CLI 原始输出、源码或命令行，仅保留受控异常消息。 */
    private fun safeFailureMessage(error: Throwable): String {
        val message = error.message?.lineSequence()?.firstOrNull()?.take(500)
        return message?.takeIf(String::isNotBlank) ?: "识别失败，已有增强识别结果已保留。"
    }

    companion object {
        private const val RAW_UI_PUBLISH_INTERVAL_MILLIS = 75L
        private val RUNNING_STATES = setOf(
            RecognitionRunStatus.SCANNING,
            RecognitionRunStatus.QUEUED,
            RecognitionRunStatus.AI_ANALYZING,
            RecognitionRunStatus.CANCEL_REQUESTED,
            RecognitionRunStatus.CANCELLING,
        )

        /** 三个 Adapter 共享一个 Runner，确保 runId 取消和全局进程跟踪位于同一边界。 */
        private fun defaultAdapters(): List<AiRecognitionCliAdapter> {
            val runner = StructuredCliRunner()
            return ToolType.entries.map { tool -> DefaultAiRecognitionCliAdapter(tool, runner) }
        }

        /** 创建桌面应用默认会话管理器。 */
        fun createDefault(): AiRecognitionSessionManager = AiRecognitionSessionManager(
            recognitionService = ProjectAiRecognitionService.createDefault(),
        )
    }
}
