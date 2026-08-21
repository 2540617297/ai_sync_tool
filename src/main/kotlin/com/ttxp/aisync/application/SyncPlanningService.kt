package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactSubscription
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncPlan
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.FileDiffService
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.ReconcileSubscriptionTargetsCommand
import com.ttxp.aisync.infrastructure.database.SyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.UpsertSubscriptionCommand
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

/**
 * 管理 Skill 订阅并生成文件级只读同步计划。
 *
 * 面向新人的背景说明：本类是“同步中心”页面背后的服务，对应 README 中“订阅与只读 SyncPlan”一节。
 * 大致分成两块职责：
 * 1. 订阅管理：记录“哪个项目 + 哪个工具（Codex/Cursor/Claude）想要同步哪个中央 Skill”，
 *    这部分只是往数据库写一条关系记录，本身不涉及任何文件操作。
 * 2. 计划生成：针对已有订阅，实时读取项目目标目录当前的内容，结合中央 ACTIVE Hash 和
 *    上次同步基线，调用 [SyncDecisionEngine] 算出“建议怎么处理”，再打包成一份 [SyncPlan]
 *    供 UI 展示。这一步只是“预览/建议”，当前版本没有“立即执行同步”的按钮，
 *    所以本类绝不会真正修改任何项目文件。
 *
 * 服务可以写入应用自己的 SQLite 订阅元数据，但绝不写入项目目录。计划生成会实时读取目标 Hash，
 * 因此项目扫描缓存只用于项目/制品发现，不作为同步安全依据。实例不保存可变状态，可由后台协程调用。
 */
class SyncPlanningService(
    private val projectRepository: ProjectRepository,
    private val centralArtifactRepository: CentralArtifactRepository,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val fileHasher: FileHasher = FileHasher(),
    private val fileDiffService: FileDiffService = FileDiffService(fileHasher),
    /** 启动时固定的 Codex 目标根；执行器重规划必须与创建订阅时使用同一个值。 */
    private val codexSkillDirectory: CodexSkillDirectory = AppPaths.codexSkillDirectory(),
    /** 启动时固定的 Cursor 目标根；与 Codex 一样，设置保存后只能通过重启切换。 */
    private val cursorSkillDirectory: CursorSkillDirectory = AppPaths.cursorSkillDirectory(),
    /** 按需生成文本逐行预览；只在用户点击“查看 Diff”时读取变化文件正文。 */
    private val variantComparisonService: SkillVariantComparisonService = SkillVariantComparisonService(fileHasher, fileDiffService),
) {
    /** 返回全部已登记项目，供同步中心批量选择；不访问项目文件。 */
    fun listProjects(): List<RegisteredProject> = projectRepository.listProjects()

    /**
     * 返回可订阅的 local 中央 Skill。
     *
     * 已取消 ACTIVE 的制品会留在制品库历史视图，但必须从订阅候选中排除，防止创建指向
     * 无生效 Revision 的新订阅。
     */
    fun listLocalArtifacts(): List<CentralArtifact> =
        centralArtifactRepository.listArtifacts(ArtifactNamespace.LOCAL)
            // 当前同步执行器仍只支持目录型 Skill。MCP 中央导入已进入 M4，但在局部配置写入器
            // 完成前必须从本页面排除，避免错误套用 SkillTargetPathPolicy。
            .filter { it.type == com.ttxp.aisync.domain.ArtifactType.SKILL }
            .filter { it.activeVersionId != null && it.activeContentHash != null }

    /**
     * 返回当前 Skill 订阅及其 ACTIVE Revision 摘要。
     *
     * 通用订阅表同时承载 MCP 和 Rule；必须按 ACTIVE Skill ID 过滤，避免“生成全部 Skill 计划”
     * 按钮的可用状态和右侧关系数量被其它页签的订阅污染。
     */
    fun listSubscriptions(): List<SubscriptionView> {
        val skillArtifactIds = listLocalArtifacts().mapTo(hashSetOf(), CentralArtifact::id)
        return subscriptionRepository.listSubscriptionViews()
            .filter { it.subscription.artifactId in skillArtifactIds }
            .groupBy { view ->
                LogicalSubscriptionKey(
                    projectId = view.subscription.projectId,
                    artifactId = view.subscription.artifactId,
                    targetTool = view.subscription.targetTool,
                )
            }
            .values
            .map { bindings ->
                val targetTool = bindings.first().subscription.targetTool
                if (targetTool != ToolType.CODEX && targetTool != ToolType.CURSOR) {
                    bindings.first()
                } else {
                    // UI 仍展示一个逻辑工具订阅；内部第二条兼容路径绑定只用于独立计划、基线与回滚。
                    val configuredRoot = when (targetTool) {
                        ToolType.CODEX -> codexSkillDirectory.relativeRoot
                        ToolType.CURSOR -> cursorSkillDirectory.relativeRoot
                        ToolType.CLAUDE -> error("Claude Skill 当前没有双目录订阅。")
                    }
                    bindings.firstOrNull { view ->
                        view.subscription.targetRelativePath.startsWith("$configuredRoot/")
                    } ?: bindings.first()
                }
            }
    }

    /**
     * 为单个项目订阅中央 Skill。
     *
     * @param projectId 已登记项目 ID。
     * @param artifactId local 中央 Skill ID，必须存在 ACTIVE Revision。
     * @param targetTool 目标工具，决定标准目录。
     * @return 幂等保存后的订阅。
     * @throws IllegalStateException 项目、制品不存在或制品未激活时抛出。
     * @throws IllegalArgumentException 目标路径策略产生非法路径时抛出。
     * 副作用仅限 SQLite，不创建或修改目标 Skill 目录。
     */
    fun subscribe(projectId: String, artifactId: String, targetTool: ToolType): ArtifactSubscription {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val artifact = listLocalArtifacts().firstOrNull { it.id == artifactId }
            ?: error("找不到本地中央制品：$artifactId")
        check(artifact.activeVersionId != null && artifact.activeContentHash != null) {
            "中央制品 ${artifact.name} 没有生效 Revision"
        }

        val configuredRelativePath = SkillTargetPathPolicy.relativePath(
            tool = targetTool,
            normalizedArtifactName = artifact.normalizedName,
            codexDirectory = codexSkillDirectory,
            cursorDirectory = cursorSkillDirectory,
        )
        val relativePaths = when (targetTool) {
            ToolType.CODEX ->
                CodexSkillSyncTargetPolicy.relativePaths(
                    project.rootPath,
                    artifact.normalizedName,
                    codexSkillDirectory,
                )
            ToolType.CURSOR ->
                CursorSkillSyncTargetPolicy.relativePaths(
                    project.rootPath,
                    artifact.normalizedName,
                    cursorSkillDirectory,
                )
            ToolType.CLAUDE -> listOf(configuredRelativePath)
        }
        // 每条物理目标落库前都解析为项目内绝对路径，非法路径必须在订阅阶段立即失败。
        relativePaths.forEach { relativePath -> SkillTargetPathPolicy.resolveInsideProject(project.rootPath, relativePath) }
        val bindings = if (targetTool == ToolType.CODEX || targetTool == ToolType.CURSOR) {
            subscriptionRepository.reconcileSubscriptionTargets(
                ReconcileSubscriptionTargetsCommand(project.id, artifact.id, targetTool, relativePaths),
            )
        } else {
            listOf(
                subscriptionRepository.upsertSubscription(
                    UpsertSubscriptionCommand(project.id, artifact.id, targetTool, configuredRelativePath),
                ),
            )
        }
        return bindings.first { subscription -> subscription.targetRelativePath == configuredRelativePath }
    }

    /**
     * 将一个中央 Skill 批量订阅给所有已登记项目。
     *
     * @return 每个项目的订阅结果；空项目列表返回空集合。
     * 数据库约束使重复调用保持幂等，方法不会扫描或写入项目目录。
     */
    fun subscribeAllProjects(artifactId: String, targetTool: ToolType): List<ArtifactSubscription> =
        listProjects().map { project -> subscribe(project.id, artifactId, targetTool) }

    /** 删除订阅元数据和基线，不删除项目目标目录或中央快照。 */
    fun unsubscribe(projectId: String, artifactId: String, targetTool: ToolType) {
        subscriptionRepository.removeSubscription(projectId, artifactId, targetTool)
    }

    /**
     * 为全部存在启用订阅的项目生成只读计划。
     *
     * @return 按项目名排序的计划；没有订阅时返回空列表。
     * @throws java.io.IOException 无法读取中央快照或目标文件时，异常会被单条操作转换为冲突警告，
     * 不会阻止其他项目生成计划。
     */
    fun buildAllPlans(): List<SyncPlan> = buildPlansForContexts(loadReconciledSkillContexts())

    /**
     * 只为用户在同步中心“本次范围”中勾选的 Skill 订阅生成计划。
     *
     * @param subscriptionIds 订阅表稳定 ID；空集合表示用户没有选择目标，直接返回空计划。
     * @return 仅包含所选订阅、仍按项目聚合并按项目名排序的只读计划。
     * 该方法读取 SQLite、中央快照和项目目标目录，并可能协调 Codex 双目录的内部订阅元数据；
     * 绝不写项目文件。不存在或已停用的 ID 会被忽略，
     * 执行器随后仍会按同一 ID 集合重新规划并校验，避免把过期 UI 选择当作授权。
     */
    fun buildPlans(subscriptionIds: Set<String>): List<SyncPlan> {
        if (subscriptionIds.isEmpty()) return emptyList()
        return buildPlansForContexts(loadReconciledSkillContexts(subscriptionIds = subscriptionIds))
    }

    /**
     * 为同步计划中的一条 Skill 操作按需生成文件级和逐行文本 Diff。
     *
     * 该入口供只读计划窗口的“查看 Diff”按钮使用。它重新加载精确订阅上下文，并要求 ACTIVE
     * Revision、中央 Hash、目标 Hash 都与用户当前看到的 [operation] 相同；任一侧变化都会失败并
     * 要求重新生成计划，绝不把新现场内容塞进旧计划。文本预览遵守 512 KiB、严格 UTF-8、二进制
     * 检查和行数上限，大文件仍返回文件级变化与 Hash。
     *
     * @param operation 当前只读计划中的精确物理订阅操作，不可来自 MCP 或 Rule。
     * @return 按相对路径排序的全部变化文件及安全的有限逐行预览。
     * @throws IllegalStateException 订阅、ACTIVE Revision 或目标现场已变化时抛出。
     * @throws IllegalArgumentException 路径或 Hash 证据不合法时抛出。
     * @throws java.io.IOException 文件读取失败时抛出；方法不写项目文件，元数据协调语义与生成计划一致。
     */
    fun buildDiffPreview(operation: SyncPlanOperation): List<SkillVariantFileDiff> {
        val context = loadReconciledSkillContexts(
            projectId = null,
            subscriptionIds = setOf(operation.subscriptionId),
        ).firstOrNull { candidate -> candidate.subscription.id == operation.subscriptionId }
            ?: error("同步订阅已变化或不存在，请重新生成同步计划。")
        check(context.activeVersionId == operation.activeVersionId && context.centralHash == operation.centralHash) {
            "中央 Skill Revision 已变化，请重新生成同步计划。"
        }
        val targetPath = SkillTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        check(targetPath == operation.targetPath.toAbsolutePath().normalize()) {
            "Skill 目标路径已变化，请重新生成同步计划。"
        }
        return variantComparisonService.comparePaths(
            leftPath = context.centralStoragePath,
            rightPath = targetPath,
            expectedLeftHash = operation.centralHash,
            expectedRightHash = operation.targetHash,
        )
    }

    /** 将任意来源的订阅上下文限制为 Skill 后按项目聚合，统一全量与本次范围的排序语义。 */
    private fun buildPlansForContexts(contexts: List<SubscriptionPlanningContext>): List<SyncPlan> = contexts
        // M4 已开始把 MCP 订阅写入同一张通用订阅表。目录型 Skill 与共享配置型 MCP
        // 必须在应用层再次按类型隔离，否则 Skill 执行器可能把 mcp.json 当成目录处理。
        .filter { it.artifactType == com.ttxp.aisync.domain.ArtifactType.SKILL }
        .groupBy { it.subscription.projectId }
        .values
        .map(::buildProjectPlan)
        .sortedBy { it.projectName.lowercase() }

    /** 为指定项目生成计划；项目没有订阅时返回包含空操作的计划。 */
    fun buildPlan(projectId: String): SyncPlan {
        return buildPlan(projectId, subscriptionIds = null)
    }

    /**
     * 为指定项目中的指定 Skill 订阅重新生成安全快照。
     *
     * @param projectId 已登记项目 ID。
     * @param subscriptionIds 需要纳入计划的订阅 ID；`null` 表示该项目全部 Skill 订阅，空集合表示空计划。
     * @return 与 [buildPlan] 相同结构的项目计划；用于本次范围执行前的精确二次校验。
     */
    fun buildPlan(projectId: String, subscriptionIds: Set<String>?): SyncPlan {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        // 同一项目可以同时订阅 Skill 与 MCP；本服务只消费 Skill，其余类型交给各自专用规划器。
        val contexts = loadReconciledSkillContexts(projectId, subscriptionIds)
        return if (contexts.isEmpty()) {
            SyncPlan(
                id = UUID.randomUUID().toString(),
                projectId = project.id,
                projectName = project.name,
                createdAt = Instant.now(),
                operations = emptyList(),
                warnings = listOf("该项目尚未订阅中央 Skill。"),
            )
        } else {
            buildProjectPlan(contexts)
        }
    }

    /**
     * 为执行器的二次复核按“物理订阅 ID”精确生成 Skill 计划。
     *
     * 普通 UI 规划会把 Codex/Cursor 的一个逻辑工具订阅扩展为设置目录与现场兼容目录两条物理绑定；
     * 但混合同步执行阶段已经把计划拆成单条物理操作。此入口只重新读取调用方明确传入的订阅 ID，
     * 不补齐同逻辑 Skill 的另一条绑定，避免单条作业在预检时被误判为“订阅列表已变化”。目标路径、
     * ACTIVE Revision、中央 Hash、目标 Hash 与操作状态仍由 [buildOperation] 实时复核，任何真实漂移
     * 都会在执行前被 [SyncExecutionService] 拒绝。
     *
     * @param projectId 已登记项目 ID；用于限制订阅必须属于当前作业项目。
     * @param subscriptionIds 本次已确认的物理订阅 ID 集合；空集合返回空计划。
     * @return 仅包含精确订阅的项目计划；不存在、停用或非 Skill 订阅会被过滤为空操作。
     */
    fun buildPlanForExactSubscriptions(projectId: String, subscriptionIds: Set<String>): SyncPlan {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        if (subscriptionIds.isEmpty()) {
            return SyncPlan(
                id = UUID.randomUUID().toString(),
                projectId = project.id,
                projectName = project.name,
                createdAt = Instant.now(),
                operations = emptyList(),
                warnings = listOf("该项目尚未订阅中央 Skill。"),
            )
        }
        val contexts = subscriptionRepository.loadPlanningContexts(projectId)
            .filter { context -> context.artifactType == com.ttxp.aisync.domain.ArtifactType.SKILL }
            .filter { context -> context.subscription.id in subscriptionIds }
        return if (contexts.isEmpty()) {
            SyncPlan(
                id = UUID.randomUUID().toString(),
                projectId = project.id,
                projectName = project.name,
                createdAt = Instant.now(),
                operations = emptyList(),
                warnings = listOf("该项目尚未订阅中央 Skill。"),
            )
        } else {
            buildProjectPlan(contexts)
        }
    }

    /**
     * 加载 Skill 计划上下文，并在只读文件检查后协调 Codex/Cursor 的一条或两条物理目标绑定。
     *
     * 用户选择的是“项目 × 制品 × 工具”的逻辑订阅 ID；当该逻辑订阅需要双目录同步时，本方法会
     * 原子补齐第二条内部订阅并把两条上下文一起返回。反之，非设置目录已经不存在时会删除对应内部
     * 绑定和旧基线，避免后续同步把用户主动移除的副本重新创建。SQLite 协调是规划所需元数据维护，
     * 不会创建、修改或删除项目文件。
     *
     * @param projectId 可选项目范围；null 表示全部项目。
     * @param subscriptionIds 可选 UI/执行范围；范围按逻辑订阅扩展到其全部物理绑定。
     */
    private fun loadReconciledSkillContexts(
        projectId: String? = null,
        subscriptionIds: Set<String>? = null,
    ): List<SubscriptionPlanningContext> {
        val initial = subscriptionRepository.loadPlanningContexts(projectId)
            .filter { context -> context.artifactType == com.ttxp.aisync.domain.ArtifactType.SKILL }
        val selectedKeys = if (subscriptionIds == null) {
            initial.mapTo(linkedSetOf(), ::logicalKey)
        } else {
            initial.asSequence()
                .filter { context -> context.subscription.id in subscriptionIds }
                .mapTo(linkedSetOf(), ::logicalKey)
        }
        if (selectedKeys.isEmpty()) return emptyList()

        initial.asSequence()
            .filter { context -> logicalKey(context) in selectedKeys }
            .groupBy(::logicalKey)
            .forEach { (key, bindings) ->
                val first = bindings.first()
                val normalizedName = normalizedArtifactName(first.artifactName)
                val desiredPaths = when (key.targetTool) {
                    ToolType.CODEX -> CodexSkillSyncTargetPolicy.relativePaths(
                        projectRoot = first.projectRoot,
                        normalizedArtifactName = normalizedName,
                        configuredDirectory = codexSkillDirectory,
                    )
                    ToolType.CURSOR -> CursorSkillSyncTargetPolicy.relativePaths(
                        projectRoot = first.projectRoot,
                        normalizedArtifactName = normalizedName,
                        configuredDirectory = cursorSkillDirectory,
                    )
                    ToolType.CLAUDE -> return@forEach
                }
                subscriptionRepository.reconcileSubscriptionTargets(
                    ReconcileSubscriptionTargetsCommand(
                        projectId = key.projectId,
                        artifactId = key.artifactId,
                        targetTool = key.targetTool,
                        targetRelativePaths = desiredPaths,
                    ),
                )
            }

        return subscriptionRepository.loadPlanningContexts(projectId)
            .filter { context -> context.artifactType == com.ttxp.aisync.domain.ArtifactType.SKILL }
            .filter { context -> logicalKey(context) in selectedKeys }
    }

    /** 中央 normalizedName 的稳定规则；规划上下文只暴露展示名，因此在此按中央仓库规则还原。 */
    private fun normalizedArtifactName(name: String): String = name.trim().lowercase(java.util.Locale.ROOT).also {
        require(it.isNotEmpty()) { "中央 Skill 名称不能为空" }
    }

    /** 把一条物理路径绑定映射回 UI 使用的逻辑订阅身份。 */
    private fun logicalKey(context: SubscriptionPlanningContext): LogicalSubscriptionKey = LogicalSubscriptionKey(
        projectId = context.subscription.projectId,
        artifactId = context.subscription.artifactId,
        targetTool = context.subscription.targetTool,
    )

    /** 将同一项目的上下文转换为一份计划；调用方保证列表非空且 projectId 一致。 */
    private fun buildProjectPlan(contexts: List<SubscriptionPlanningContext>): SyncPlan {
        require(contexts.isNotEmpty()) { "生成项目计划至少需要一个订阅上下文" }
        val projectId = contexts.first().subscription.projectId
        require(contexts.all { it.subscription.projectId == projectId }) { "计划上下文包含多个项目" }

        val operations = contexts.map(::buildOperation)
        return SyncPlan(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            projectName = contexts.first().projectName,
            createdAt = Instant.now(),
            operations = operations,
            warnings = operations.flatMap(SyncPlanOperation::warnings).distinct(),
        )
    }

    /**
     * 实时读取目标并生成单条操作。
     *
     * 读取或 Hash 失败时返回 CONFLICT 操作而不是抛出，从而保证批量计划能展示其他正常项目。
     */
    private fun buildOperation(context: SubscriptionPlanningContext): SyncPlanOperation {
        // 第一步：把订阅记录的相对路径重新解析成项目内的绝对路径，并复核一次安全边界。
        val targetPath = SkillTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        // 平铺中央 Skill 允许被文件管理器或未来应用内编辑器修改，因此数据库 ACTIVE Hash 不再天然
        // 等于磁盘内容。规划必须先实时复核中央目录；不一致表示人工修改尚未执行“刷新中央目录”，
        // 此时不能用旧 Hash 配合新正文生成 Diff，更不能把未登记内容进入可执行计划。
        val liveCentralHash = runCatching { fileHasher.hash(context.centralStoragePath) }
        if (liveCentralHash.isFailure || liveCentralHash.getOrNull() != context.centralHash) {
            val detail = liveCentralHash.exceptionOrNull()?.message
                ?: "工作目录内容已变化，SQLite ACTIVE Hash 为 ${context.centralHash}"
            return SyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.CONFLICT,
                state = SyncState.CONFLICT,
                centralHash = context.centralHash,
                targetHash = null,
                baselineHash = context.baseline?.centralHash,
                fileDiffs = emptyList(),
                warnings = listOf("中央 Skill 尚未刷新：$detail。请在制品库执行“刷新中央目录”。"),
            )
        }
        // 第二步：如果目标路径存在就实时计算 Hash，不存在则视为“尚未创建”，用 null 表示。
        // 这里用 Result 类型而不是直接调用 fileHasher.hash，是为了让“读取失败”（例如文件
        // 被占用、权限不足）也能被当作一种正常结果处理，往下走统一的失败分支，而不是让
        // 整个批量计划生成因为一个项目读取异常而崩溃。
        val targetHashResult = if (Files.exists(targetPath)) {
            runCatching { fileHasher.hash(targetPath) }
        } else {
            Result.success(null)
        }

        val targetHash = targetHashResult.getOrNull()
        if (targetHashResult.isFailure) {
            val message = targetHashResult.exceptionOrNull()?.message ?: "读取目标失败"
            return SyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.CONFLICT,
                state = SyncState.CONFLICT,
                centralHash = context.centralHash,
                targetHash = null,
                baselineHash = context.baseline?.centralHash,
                fileDiffs = emptyList(),
                warnings = listOf("无法读取目标 $targetPath：$message"),
            )
        }

        // 第三步：目标 Hash 拿到之后，调用纯函数策略类得出“建议操作 + 状态”，
        // 这一步本身不涉及 IO，具体判断逻辑见 [SyncDecisionEngine]。
        val decision = SyncDecisionEngine.decide(context.centralHash, targetHash, context.baseline)
        // 第四步：无论决策结果是什么，都额外生成一份文件级差异列表，方便 UI 展示具体
        // 哪些文件会被新增/修改/删除，即使状态是 NO_CHANGE 也可能因为极端情况仍有差异可展示。
        val diffResult = runCatching {
            fileDiffService.compare(context.centralStoragePath, targetPath)
        }
        if (diffResult.isFailure) {
            val message = diffResult.exceptionOrNull()?.message ?: "文件 Diff 失败"
            return SyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.CONFLICT,
                state = SyncState.CONFLICT,
                centralHash = context.centralHash,
                targetHash = targetHash,
                baselineHash = context.baseline?.centralHash,
                fileDiffs = emptyList(),
                warnings = listOf("无法比较中央快照与目标：$message"),
            )
        }

        val fileDiffs = diffResult.getOrThrow()
        val warnings = buildWarnings(decision.state, fileDiffs)
        return SyncPlanOperation(
            subscriptionId = context.subscription.id,
            artifactId = context.subscription.artifactId,
            artifactName = context.artifactName,
            targetTool = context.subscription.targetTool,
            targetPath = targetPath,
            activeVersionId = context.activeVersionId,
            operationType = decision.operationType,
            state = decision.state,
            centralHash = context.centralHash,
            targetHash = targetHash,
            baselineHash = context.baseline?.centralHash,
            fileDiffs = fileDiffs,
            warnings = warnings,
        )
    }

    /**
     * 根据状态和文件删除项生成人类可读风险说明。
     * 这些文字最终会展示在同步计划的“警告”提示里，帮助不熟悉 Hash 比较细节的用户
     * 也能看懂“为什么这一条不能自动处理，需要我确认”。
     */
    private fun buildWarnings(state: SyncState, fileDiffs: List<com.ttxp.aisync.domain.FileDiff>): List<String> = buildList {
        when (state) {
            SyncState.UNMANAGED -> add("目标已有不同内容但没有同步基线；执行本次计划时将默认备份、接管并覆盖。")
            SyncState.LOCAL_MODIFIED -> add(
                "项目内容相对同步基线已修改；默认不执行。确认不再保留项目修改时，可在本条 Skill 中选择强制使用中央版本。",
            )
            SyncState.CONFLICT -> add(
                "中央和项目内容都已变化；默认不执行。确认不再保留项目修改时，可在本条 Skill 中选择强制使用中央版本。",
            )
            SyncState.MISSING -> add("订阅目标不存在，未来执行将创建目录。")
            SyncState.IN_SYNC, SyncState.OUTDATED -> Unit
        }
        val deleteCount = fileDiffs.count { it.changeType == FileChangeType.DELETE }
        if (deleteCount > 0) add("项目目标包含 $deleteCount 个中央快照不存在的文件；执行本次计划会删除这些文件。")
    }

    companion object {
        /** 使用默认用户数据库创建服务；构造过程只迁移应用数据库，不访问项目目录。 */
        fun createDefault(): SyncPlanningService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return SyncPlanningService(
                projectRepository = SqliteProjectRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
                subscriptionRepository = SqliteSyncSubscriptionRepository(database),
            )
        }
    }

    /** 一个 UI 工具开关对应的逻辑订阅键；Codex/Cursor Skill 可在其下维护两条物理目标绑定。 */
    private data class LogicalSubscriptionKey(
        val projectId: String,
        val artifactId: String,
        val targetTool: ToolType,
    )
}
