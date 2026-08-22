package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactSubscription
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleCompatibilityAssessment
import com.ttxp.aisync.domain.RuleCentralArtifactSummary
import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleSyncPlan
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.ManagedRuleBlockCodec
import com.ttxp.aisync.infrastructure.EncodedRuleAgentsEntry
import com.ttxp.aisync.infrastructure.RuleAgentsEntryCodec
import com.ttxp.aisync.infrastructure.RuleAgentsMutationType
import com.ttxp.aisync.infrastructure.RuleCanonicalCodec
import com.ttxp.aisync.infrastructure.RuleProjectManifestCodec
import com.ttxp.aisync.infrastructure.RuleManifestContainer
import com.ttxp.aisync.infrastructure.RuleManifestEntry
import com.ttxp.aisync.infrastructure.RuleProjectManifest
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.UnsupportedRuleManifestVersionException
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.SyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.UpsertSubscriptionCommand
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * 管理 Rule 订阅并生成不落盘的三端转换计划。
 *
 * 本服务只修改 SQLite 订阅元数据；计划阶段读取中央 `rule.json` 和项目目标文件，绝不写入项目。
 * Rule 的 canonical Hash 与目标格式 Hash 分离，避免把 JSON SSOT 与 Markdown/MDC 文件错误地直接比较。
 * `CLAUDE.local.md` 只允许回到首次导入的来源项目；多个订阅争用同一目标路径时保守标记冲突。
 */
class RuleSyncPlanningService(
    private val projectRepository: ProjectRepository,
    private val centralArtifactRepository: CentralArtifactRepository,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val codec: RuleCanonicalCodec = RuleCanonicalCodec(),
    private val renderer: RuleTargetFormatRenderer = RuleTargetFormatRenderer(),
    private val compatibilityService: RuleCompatibilityService = RuleCompatibilityService(),
    private val fileHasher: FileHasher = FileHasher(),
    private val managedBlockCodec: ManagedRuleBlockCodec = ManagedRuleBlockCodec(),
    private val manifestCodec: RuleProjectManifestCodec = RuleProjectManifestCodec(),
    private val agentsEntryCodec: RuleAgentsEntryCodec = RuleAgentsEntryCodec(),
    private val contentDiffService: RuleContentDiffService = RuleContentDiffService(),
) {
    /** 返回全部已登记项目；只读 SQLite，不刷新项目。 */
    fun listProjects(): List<RegisteredProject> = projectRepository.listProjects()

    /** 返回 local 命名空间中存在 ACTIVE Revision 的 Rule。 */
    fun listActiveCentralRules(): List<CentralArtifact> = centralArtifactRepository
        .listArtifacts(ArtifactNamespace.LOCAL)
        .filter { it.type == ArtifactType.RULE && it.activeVersionId != null && it.activeContentHash != null }

    /**
     * 返回同步中心需要的中央 Rule 摘要；读取失败时保留制品并返回警告，避免单个损坏快照拖垮页面。
     * 摘要不包含正文、绝对来源路径或项目文件内容。
     */
    fun listCentralRuleSummaries(): List<RuleCentralArtifactSummary> = listActiveCentralRules().map { artifact ->
        runCatching {
            val document = loadCentralDocument(artifact)
            RuleCentralArtifactSummary(
                artifact = artifact,
                sourceTool = document.tool,
                overlaySummary = when (val overlay = document.overlay) {
                    is RuleToolOverlay.Codex -> "目录层级作用域"
                    is RuleToolOverlay.Cursor -> "globs ${overlay.globs.size} 个 · 未知字段 ${overlay.unknownFrontmatter.size} 个"
                    is RuleToolOverlay.Claude -> "paths ${overlay.paths.size} 个 · 未知字段 ${overlay.unknownFrontmatter.size} 个"
                },
                localOnly = (document.overlay as? RuleToolOverlay.Claude)?.localOnly == true,
                warnings = emptyList(),
            )
        }.getOrElse { error ->
            RuleCentralArtifactSummary(
                artifact = artifact,
                sourceTool = null,
                overlaySummary = "中央快照不可读",
                localOnly = false,
                warnings = listOf(error.message ?: "读取中央 Rule 摘要失败"),
            )
        }
    }

    /** 返回当前启用的 Rule 订阅，严格按 ACTIVE Rule 制品 ID 过滤通用订阅表。 */
    fun listSubscriptions(): List<SubscriptionView> {
        val ruleIds = listActiveCentralRules().mapTo(hashSetOf(), CentralArtifact::id)
        return subscriptionRepository.listSubscriptionViews().filter { it.subscription.artifactId in ruleIds }
    }

    /**
     * 建立一个 Rule 订阅；只保存元数据，不创建目标文件。
     *
     * @throws IllegalStateException 制品不可用、转换被阻断、`CLAUDE.local.md` 跨项目或目标路径已被其它
     * Rule 订阅占用时抛出。重复订阅同一组合保持幂等。
     */
    fun subscribe(projectId: String, artifactId: String, targetTool: ToolType): ArtifactSubscription {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val artifact = listActiveCentralRules().firstOrNull { it.id == artifactId }
            ?: error("找不到可订阅的中央 Rule：$artifactId")
        val document = loadCentralDocument(artifact)
        val compatibility = compatibilityService.assess(document, targetTool)
        check(compatibility.allowed) { compatibility.warnings.joinToString("；").ifBlank { "目标工具不允许该 Rule。" } }
        validateLocalRuleProject(document, artifact, project.id)

        val relativePath = targetRelativePath(document, targetTool, artifact.normalizedName)
        RuleTargetPathPolicy.resolveInsideProject(project.rootPath, relativePath)
        val collision = listSubscriptions().firstOrNull { view ->
            val subscription = view.subscription
            subscription.projectId == project.id &&
                subscription.targetTool == targetTool &&
                subscription.targetRelativePath.equals(relativePath, ignoreCase = true) &&
                subscription.artifactId != artifact.id
        }
        check(collision == null) {
            "目标 $relativePath 已被 Rule ${collision?.artifactName} 订阅占用；请先删除冲突订阅。"
        }
        return subscriptionRepository.upsertSubscription(
            UpsertSubscriptionCommand(project.id, artifact.id, targetTool, relativePath),
        )
    }

    /**
     * 批量订阅全部登记项目。
     *
     * 先对所有项目完成兼容性、本地性、路径边界和现有占用预检，再逐条幂等保存；因此可预见的业务
     * 失败不会造成只订阅前半批项目。数据库连接级故障仍可能中断，项目文件始终不变。
     */
    fun subscribeAllProjects(artifactId: String, targetTool: ToolType): List<ArtifactSubscription> {
        val artifact = listActiveCentralRules().firstOrNull { it.id == artifactId }
            ?: error("找不到可订阅的中央 Rule：$artifactId")
        val document = loadCentralDocument(artifact)
        val compatibility = compatibilityService.assess(document, targetTool)
        check(compatibility.allowed) { compatibility.warnings.joinToString("；").ifBlank { "目标工具不允许该 Rule。" } }
        val projects = listProjects()
        val relativePath = targetRelativePath(document, targetTool, artifact.normalizedName)
        val existing = listSubscriptions()
        projects.forEach { project ->
            validateLocalRuleProject(document, artifact, project.id)
            RuleTargetPathPolicy.resolveInsideProject(project.rootPath, relativePath)
            val collision = existing.firstOrNull { view ->
                view.subscription.projectId == project.id &&
                    view.subscription.targetTool == targetTool &&
                    view.subscription.targetRelativePath.equals(relativePath, ignoreCase = true) &&
                    view.subscription.artifactId != artifact.id
            }
            check(collision == null) { "${project.name} 的目标 $relativePath 已被 Rule ${collision?.artifactName} 占用。" }
        }
        return projects.map { project -> subscribe(project.id, artifact.id, targetTool) }
    }

    /** 删除 Rule 订阅及基线，不删除目标 Rule 文件。 */
    fun unsubscribe(projectId: String, artifactId: String, targetTool: ToolType) {
        subscriptionRepository.removeSubscription(projectId, artifactId, targetTool)
    }

    /**
     * 为“从项目移除 Rule”生成一次性 DELETE 预览。
     *
     * 本方法不会删除订阅或写项目。Codex Guidance 使用三文件 Bundle 删除快照，Cursor/Claude 使用
     * 独立文件删除快照；不可达的历史共享受管区块仅保留兼容恢复，不得认领新订阅。
     *
     * @param projectId 已登记项目 ID。
     * @param artifactId 待移除中央 Rule ID。
     * @param targetTool 当前物理订阅所属工具。
     * @param agentsDraft 可选的 Codex `AGENTS.md` 内存草稿；不参与任何规划期写盘。
     * @return 绑定实时磁盘 Hash、草稿 Hash 和期望 Bundle 终态的单操作删除计划。
     * @throws IllegalStateException 找不到唯一启用订阅、中央 Revision 或项目时抛出。
     */
    fun buildRemovalPlan(
        projectId: String,
        artifactId: String,
        targetTool: ToolType,
        agentsDraft: RuleProjectAgentsEditDraft? = null,
    ): RuleSyncPlan {
        require(agentsDraft == null || (
            targetTool == ToolType.CODEX &&
                agentsDraft.projectId == projectId &&
                agentsDraft.artifactId == artifactId
            )) { "AGENTS.md 草稿与待移除的 Codex Rule 不匹配" }
        val context = subscriptionRepository.loadPlanningContexts(projectId)
            .singleOrNull {
                it.artifactType == ArtifactType.RULE &&
                    it.subscription.artifactId == artifactId &&
                    it.subscription.targetTool == targetTool
            } ?: error("找不到待移除的启用 Rule 订阅")
        val operation = buildRemovalOperation(context, agentsDraft)
        return RuleSyncPlan(
            projectId = projectId,
            projectName = context.projectName,
            operations = listOf(operation),
            warnings = operation.warnings.distinct(),
        )
    }

    /**
     * 为旧式 Codex 整文件订阅生成显式受管区块迁移预览。
     *
     * 只有当前 `AGENTS.md` 完整 Hash 仍等于旧同步基线时才能迁移；这证明项目没有在旧部署后继续
     * 手工编辑。迁移会把整份旧目标替换为单个带稳定 artifactId 的受管区块，并创建 manifest、把基线
     * 从整文件 Hash 切换为区块 Hash。中央 Revision 不改写，避免一次项目迁移影响其它尚未迁移项目。
     */
    fun buildLegacyMigrationPlan(projectId: String, artifactId: String, targetTool: ToolType): RuleSyncPlan {
        val context = subscriptionRepository.loadPlanningContexts(projectId)
            .singleOrNull {
                it.artifactType == ArtifactType.RULE &&
                    it.subscription.artifactId == artifactId &&
                    it.subscription.targetTool == targetTool
            } ?: error("找不到待迁移的启用 Rule 订阅")
        val operation = buildLegacyMigrationOperation(context)
        return RuleSyncPlan(
            projectId = projectId,
            projectName = context.projectName,
            operations = listOf(operation),
            warnings = operation.warnings.distinct(),
        )
    }

    /** 为全部启用 Rule 订阅按项目生成只读计划。 */
    fun buildAllPlans(): List<RuleSyncPlan> = buildPlansForContexts(subscriptionRepository.loadPlanningContexts())

    /**
     * 只为同步中心本次勾选的 Rule 订阅生成计划。
     *
     * @param subscriptionIds 订阅稳定 ID 集合；空集合直接返回空列表。
     * @return 仅包含所选订阅的项目计划。Codex Guidance 仍按项目合并 AGENTS 引用和 manifest；
     * Cursor、Claude 各自按独立文件规划，不会因缩小本次范围而改动未选择的 Rule。
     */
    fun buildPlans(subscriptionIds: Set<String>): List<RuleSyncPlan> {
        if (subscriptionIds.isEmpty()) return emptyList()
        return buildPlansForContexts(
            subscriptionRepository.loadPlanningContexts()
                .filter { it.subscription.id in subscriptionIds },
        )
    }

    /** 统一全量与本次范围的 Rule 类型隔离、项目聚合和稳定排序。 */
    private fun buildPlansForContexts(contexts: List<SubscriptionPlanningContext>): List<RuleSyncPlan> = contexts
        .filter { it.artifactType == ArtifactType.RULE }
        .groupBy { it.subscription.projectId }
        .values
        .map(::buildProjectPlan)
        .sortedBy { it.projectName.lowercase(Locale.ROOT) }

    /** 为指定项目生成 Rule 只读计划；没有订阅时返回带说明的空计划。 */
    fun buildPlan(projectId: String): RuleSyncPlan {
        return buildPlan(projectId, subscriptionIds = null)
    }

    /**
     * 为指定项目中的指定 Rule 订阅生成安全快照。
     *
     * @param projectId 已登记项目 ID。
     * @param subscriptionIds `null` 表示项目全部 Rule 订阅；集合表示本次执行边界。
     * @return 项目级 Rule 计划；用于执行器在写入前按原范围重新校验 Revision、Hash 和受管容器。
     */
    fun buildPlan(projectId: String, subscriptionIds: Set<String>?): RuleSyncPlan {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val contexts = subscriptionRepository.loadPlanningContexts(projectId)
            .filter { it.artifactType == ArtifactType.RULE }
            .filter { subscriptionIds == null || it.subscription.id in subscriptionIds }
        return if (contexts.isEmpty()) {
            RuleSyncPlan(project.id, project.name, emptyList(), listOf("该项目尚未订阅中央 Rule。"))
        } else {
            buildProjectPlan(contexts)
        }
    }

    /**
     * 生成项目操作并按目标文件分组。
     *
     * 多个受管区块共享 `AGENTS.md`/`CLAUDE.md` 属于正常聚合；其它模式的重复目标仍按冲突处理，防止
     * 旧整文件订阅与新版协议同时管理同一文件。
     */
    private fun buildProjectPlan(contexts: List<SubscriptionPlanningContext>): RuleSyncPlan {
        require(contexts.isNotEmpty() && contexts.all { it.artifactType == ArtifactType.RULE }) {
            "Rule 项目计划必须包含至少一个 Rule 订阅"
        }
        val documents = contexts.associateWith { context -> runCatching { loadCentralDocument(context) }.getOrNull() }
        val referencedContexts = contexts.filter { context ->
            documents[context]?.let { document -> isReferencedGuidanceContext(context, document) } == true
        }
        val referencedIds = referencedContexts.mapTo(hashSetOf()) { it.subscription.id }
        var referencedAdded = false
        val processedSharedPaths = hashSetOf<String>()
        val operations = buildList {
            contexts.forEach { context ->
                val document = documents[context]
                if (context.subscription.id in referencedIds) {
                    // 多条 Guidance 共享 AGENTS/manifest，必须一次计算同一个最终辅助容器快照。
                    if (!referencedAdded) {
                        addAll(
                            buildReferencedGuidanceOperations(
                                referencedContexts,
                                referencedContexts.associateWith { requireNotNull(documents[it]) },
                            ),
                        )
                        referencedAdded = true
                    }
                    return@forEach
                }

                val key = context.subscription.targetRelativePath.lowercase(Locale.ROOT)
                if (!processedSharedPaths.add(key)) return@forEach
                val group = contexts.filter { candidate ->
                    val candidateDocument = documents[candidate]
                    !((candidateDocument != null) && isReferencedGuidanceContext(candidate, candidateDocument)) &&
                        candidate.subscription.targetRelativePath.equals(
                            context.subscription.targetRelativePath,
                            ignoreCase = true,
                        )
                }
                val groupDocuments = group.map { candidate -> documents[candidate] }
                if (groupDocuments.all { it != null } && group.indices.all { index ->
                        isManagedBlockContext(group[index], requireNotNull(groupDocuments[index]))
                    }) {
                    addAll(buildManagedBlockOperations(group))
                } else {
                    val independent = group.map(::buildOperation)
                    addAll(if (independent.size == 1) independent else independent.map { operation ->
                        operation.copy(
                            operationType = SyncOperationType.CONFLICT,
                            state = SyncState.CONFLICT,
                            executionSupported = false,
                            warnings = operation.warnings +
                                "旧整文件协议或独立文件订阅与其它 Rule 争用同一目标，禁止混合管理。",
                        )
                    })
                }
            }
        }
        return RuleSyncPlan(
            projectId = contexts.first().subscription.projectId,
            projectName = contexts.first().projectName,
            operations = operations,
            warnings = operations.flatMap(RuleSyncPlanOperation::warnings).distinct(),
        )
    }

    /**
     * 把同项目全部 Codex Guidance 的辅助入口和 manifest 合并成一个最终快照。
     * 每条 Guidance 仍单独计算三方状态，但共享的 AGENTS/manifest Hash 必须完全相同，供执行器一次安装。
     */
    private fun buildReferencedGuidanceOperations(
        contexts: List<SubscriptionPlanningContext>,
        documents: Map<SubscriptionPlanningContext, RuleDocument>,
    ): List<RuleSyncPlanOperation> {
        val base = contexts.map { context -> buildReferencedGuidanceOperation(context, documents.getValue(context)) }
        if (base.any { !it.executionSupported && it.desiredTargetHash.isEmpty() }) return base
        return runCatching {
            val projectRoot = contexts.first().projectRoot
            val agentsPath = RuleTargetPathPolicy.resolveInsideProject(projectRoot, CODEX_AGENTS_RELATIVE_PATH)
            val originalAgents = if (Files.isRegularFile(agentsPath)) Files.readAllBytes(agentsPath) else byteArrayOf()
            val currentAgentsHash = originalAgents.takeIf { Files.isRegularFile(agentsPath) }?.let(::sha256)
            var desiredAgentsText = originalAgents.toString(StandardCharsets.UTF_8)
            val manifestSnapshot = readManifestForPlanning(contexts.first())
            val manifest = manifestSnapshot.manifest
            val currentManifestHash = manifestSnapshot.currentHash
            val container = manifest.containers.firstOrNull {
                it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
            }
            require(container == null || container.tool == ToolType.CODEX) {
                "Rule manifest 中 AGENTS.md 的工具类型不是 Codex"
            }
            val replacedIds = contexts.mapTo(hashSetOf()) { it.subscription.artifactId }
            val desiredEntries = container?.rules.orEmpty().filterNot { it.artifactId in replacedIds }.toMutableList()
            val extraWarnings = mutableMapOf<String, String>()
            val appendApprovalSubscriptionIds = linkedSetOf<String>()
            contexts.forEach { context ->
                val document = documents.getValue(context)
                val operation = base.first { it.subscriptionId == context.subscription.id }
                val relativePath = projectRoot.toAbsolutePath().normalize()
                    .relativize(operation.targetPath.toAbsolutePath().normalize()).joinToString("/")
                val desiredEntry = agentsEntry(document, context.artifactName, relativePath)
                val existing = container?.rules?.firstOrNull { it.artifactId == context.subscription.artifactId }
                val previous = previousAgentsEntry(context, existing, relativePath)
                val mutation = agentsEntryCodec.planMutation(desiredAgentsText, previous, desiredEntry)
                desiredAgentsText = mutation.desiredText
                mutation.warning?.let { extraWarnings[context.subscription.id] = it }
                if (mutation.type == RuleAgentsMutationType.APPEND_AFTER_MANUAL) {
                    appendApprovalSubscriptionIds += context.subscription.id
                }
                desiredEntries += RuleManifestEntry(
                    artifactId = context.subscription.artifactId,
                    subscriptionId = context.subscription.id,
                    artifactVersionId = context.activeVersionId,
                    centralHash = context.centralHash,
                    targetFileHash = operation.desiredTargetHash,
                    targetRelativePath = relativePath,
                    agentsEntryHash = desiredEntry.contentHash,
                )
            }
            val desiredAgentsBytes = desiredAgentsText.toByteArray(StandardCharsets.UTF_8)
            val desiredAgentsHash = sha256(desiredAgentsBytes)
            // AGENTS 是多条 Codex Guidance 共享的辅助容器；Diff 必须基于本次合并后的最终字节，不能
            // 为每条订阅单独渲染，否则多 Rule 计划会遗漏同批次其它 ref 或展示并不存在的中间状态。
            val agentsDiff = contentDiffService.compare(
                originalAgents.takeIf { Files.isRegularFile(agentsPath) },
                desiredAgentsBytes,
            )
            val encodedManifest = manifestCodec.encode(
                RuleProjectManifest(
                    manifest.containers.filterNot {
                        it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
                    } + RuleManifestContainer(
                        CODEX_AGENTS_RELATIVE_PATH,
                        ToolType.CODEX,
                        desiredEntries.sortedBy(RuleManifestEntry::artifactId),
                    ),
                ),
            )
            base.map { operation ->
                operation.copy(
                    containerHash = currentAgentsHash,
                    desiredContainerHash = desiredAgentsHash,
                    manifestHash = currentManifestHash,
                    desiredManifestHash = encodedManifest.contentHash,
                    auxiliaryContainerDiff = agentsDiff,
                    // 单条基础计划已经携带 manifest 重建说明；共享合并阶段只追加该条入口自己的警告，
                    // 避免同一卡片重复展示完全相同的高风险提示。
                    warnings = operation.warnings + listOfNotNull(extraWarnings[operation.subscriptionId]),
                    auxiliaryAppendApprovalRequired = operation.subscriptionId in appendApprovalSubscriptionIds,
                )
            }
        }.getOrElse { error ->
            base.map { operation ->
                operation.copy(
                    operationType = SyncOperationType.CONFLICT,
                    state = SyncState.CONFLICT,
                    executionSupported = false,
                    warnings = operation.warnings +
                        "无法合并 Codex Guidance 辅助入口或 manifest：${error.message ?: "未知错误"}",
                )
            }
        }
    }

    /**
     * 为 Codex 模块化 Rule 生成 Guidance、AGENTS 辅助入口和 manifest 的只读计划。
     *
     * 同步状态只比较独立 Guidance 文件；AGENTS 和 manifest 的 Hash 仅用于执行前复核与三文件补偿事务，
     * 人工删除或改写入口不会把 Guidance 的 IN_SYNC 状态伪装成冲突。
     */
    private fun buildReferencedGuidanceOperation(
        context: SubscriptionPlanningContext,
        document: RuleDocument,
    ): RuleSyncPlanOperation {
        val relativePath = if (context.subscription.targetRelativePath.equals(
                CODEX_AGENTS_RELATIVE_PATH,
                ignoreCase = true,
            )
        ) {
            // 已迁移旧订阅优先沿用 manifest 或基线证明的真实 Guidance 路径；首次迁移才生成无 Hash 路径。
            referencedGuidanceRelativePath(context)
                ?: RuleTargetPathPolicy.codexGuidanceRelativePath(context.artifactName)
        } else {
            // 新订阅路径在创建时已经固定；后续修改中央元数据不得绕过订阅路径安全门搬移 Guidance。
            context.subscription.targetRelativePath.replace('\\', '/')
        }
        val targetPath = RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, relativePath)
        val agentsPath = RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, CODEX_AGENTS_RELATIVE_PATH)
        return runCatching {
            val compatibility = compatibilityService.assess(document, ToolType.CODEX)
            check(!Files.exists(targetPath) || Files.isRegularFile(targetPath)) {
                "Codex Guidance 目标存在但不是普通文件：$targetPath"
            }
            check(!Files.exists(agentsPath) || Files.isRegularFile(agentsPath)) {
                "Codex AGENTS.md 存在但不是普通文件：$agentsPath"
            }
            val rendered = renderer.renderManagedBlock(document, ToolType.CODEX)
            val targetBytes = if (Files.isRegularFile(targetPath)) Files.readAllBytes(targetPath) else null
            val targetHash = targetBytes?.let(::sha256)
            val agentsBytes = if (Files.isRegularFile(agentsPath)) Files.readAllBytes(agentsPath) else byteArrayOf()
            val agentsHash = agentsBytes.takeIf { Files.isRegularFile(agentsPath) }?.let(::sha256)
            val agentsText = agentsBytes.toString(StandardCharsets.UTF_8)
            val desiredEntry = agentsEntry(document, context.artifactName, relativePath)

            val manifestSnapshot = readManifestForPlanning(context)
            val manifestPath = manifestSnapshot.path
            val manifest = manifestSnapshot.manifest
            val manifestHash = manifestSnapshot.currentHash
            val container = manifest.containers.firstOrNull {
                it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
            }
            require(container == null || container.tool == ToolType.CODEX) {
                "Rule manifest 中 AGENTS.md 的工具类型不是 Codex"
            }
            val existingEntry = container?.rules?.firstOrNull {
                it.artifactId == context.subscription.artifactId
            }
            val previousEntry = previousAgentsEntry(context, existingEntry, relativePath)
            val agentsMutation = agentsEntryCodec.planMutation(agentsText, previousEntry, desiredEntry)
            val desiredAgentsBytes = agentsMutation.desiredText.toByteArray(StandardCharsets.UTF_8)
            val desiredAgentsHash = sha256(desiredAgentsBytes)

            val desiredManifestEntry = RuleManifestEntry(
                artifactId = context.subscription.artifactId,
                subscriptionId = context.subscription.id,
                artifactVersionId = context.activeVersionId,
                centralHash = context.centralHash,
                targetFileHash = rendered.contentHash,
                targetRelativePath = relativePath,
                agentsEntryHash = desiredEntry.contentHash,
            )
            val desiredRules = buildList {
                addAll(container?.rules.orEmpty().filterNot { it.artifactId == context.subscription.artifactId })
                add(desiredManifestEntry)
            }.sortedBy(RuleManifestEntry::artifactId)
            val desiredManifest = RuleProjectManifest(
                manifest.containers.filterNot {
                    it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
                } + RuleManifestContainer(CODEX_AGENTS_RELATIVE_PATH, ToolType.CODEX, desiredRules),
            )
            val encodedManifest = manifestCodec.encode(desiredManifest)
            val localProjectAllowed = (document.overlay as? RuleToolOverlay.Claude)?.localOnly != true ||
                activeSourceProjectId(context.subscription.artifactId, context.activeVersionId) == context.subscription.projectId
            val decision = when {
                !compatibility.allowed || !localProjectAllowed ->
                    RuleDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
                manifestSnapshot.rebuildRequired ->
                    RuleDecision(SyncOperationType.CONFLICT, SyncState.UNMANAGED)
                else -> decide(context.centralHash, rendered.contentHash, targetHash, context.baseline)
            }
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = ToolType.CODEX,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = decision.operationType,
                state = decision.state,
                centralHash = context.centralHash,
                desiredTargetHash = rendered.contentHash,
                targetHash = targetHash,
                baselineCentralHash = context.baseline?.centralHash,
                baselineTargetHash = context.baseline?.targetHash,
                compatibility = compatibility,
                warnings = buildList {
                    addAll(compatibility.warnings)
                    if (!localProjectAllowed) add("CLAUDE.local.md 只允许同步回首次导入的来源项目。")
                    if (!Files.exists(manifestPath) &&
                        context.subscription.targetRelativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true) &&
                        context.baseline != null
                    ) {
                        // 旧订阅仍把 AGENTS.md 保存在数据库中；只有前置协议识别已经用 Guidance Hash
                        // 精确命中基线时才会进入本分支，因此这里可以明确提示将重建丢失清单。
                        add("Rule manifest 已丢失；当前 Guidance Hash 与最后成功基线一致，将安全重建清单。")
                    }
                    agentsMutation.warning?.let(::add)
                    manifestSnapshot.rebuildWarning?.let(::add)
                    if (decision.state == SyncState.UNMANAGED && !manifestSnapshot.rebuildRequired) {
                        add("Guidance 文件已存在但没有可信同步基线；执行本次计划将默认接管。")
                    }
                    if (decision.state == SyncState.LOCAL_MODIFIED) add("项目 Guidance 相对同步基线已被修改。")
                    if (decision.state == SyncState.CONFLICT) add("中央与项目 Guidance 存在冲突，禁止自动覆盖。")
                    add("Codex 正文写入独立 Guidance；AGENTS.md 仅维护辅助引用，人工入口不参与同步状态判断。")
                },
                managementMode = RuleTargetManagementMode.REFERENCED_GUIDANCE,
                containerHash = agentsHash,
                desiredContainerHash = desiredAgentsHash,
                manifestHash = manifestHash,
                desiredManifestHash = encodedManifest.contentHash,
                manifestPath = manifestPath,
                executionSupported = compatibility.allowed && localProjectAllowed,
                contentDiff = contentDiffService.compare(targetBytes, rendered.bytes),
                auxiliaryAppendApprovalRequired =
                    agentsMutation.type == RuleAgentsMutationType.APPEND_AFTER_MANUAL,
            )
        }.getOrElse { error ->
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = ToolType.CODEX,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.CONFLICT,
                state = SyncState.CONFLICT,
                centralHash = context.centralHash,
                desiredTargetHash = "",
                targetHash = null,
                baselineCentralHash = context.baseline?.centralHash,
                baselineTargetHash = context.baseline?.targetHash,
                compatibility = RuleCompatibilityAssessment(false, emptyList()),
                warnings = listOf("无法生成 Codex Guidance 引用计划：${error.message ?: "未知错误"}"),
                managementMode = RuleTargetManagementMode.REFERENCED_GUIDANCE,
                containerHash = null,
                desiredContainerHash = null,
                manifestHash = null,
                desiredManifestHash = null,
                executionSupported = false,
            )
        }
    }

    /** 从上次 Revision 恢复旧路由文本；Hash 对不上时不得猜测 AGENTS 入口所有权。 */
    private fun previousAgentsEntry(
        context: SubscriptionPlanningContext,
        manifestEntry: RuleManifestEntry?,
        referencePath: String,
    ): EncodedRuleAgentsEntry? {
        val expectedHash = manifestEntry?.agentsEntryHash ?: return null
        val revision = centralArtifactRepository.listRevisions(context.subscription.artifactId)
            .firstOrNull { it.id == manifestEntry.artifactVersionId } ?: return null
        val canonical = revision.storagePath.resolve("rule.json")
        val previous = runCatching { codec.decode(Files.readAllBytes(canonical), canonical) }.getOrNull() ?: return null
        return agentsEntry(previous, context.artifactName, referencePath).takeIf { it.contentHash == expectedHash }
    }

    /** 使用 Revision 中独立的 AGENTS 标题；旧 Revision 缺少该字段时才采用文件主体或制品名回退。 */
    private fun agentsEntry(document: RuleDocument, artifactName: String, referencePath: String): EncodedRuleAgentsEntry {
        val title = document.routingTitle?.takeIf(String::isNotBlank)
            ?: document.targetFileStem?.takeIf(String::isNotBlank)
            ?: artifactName
        val summary = document.routingSummary ?: (document.overlay as? RuleToolOverlay.Cursor)?.description.orEmpty()
        return agentsEntryCodec.encode(
            title = title,
            summary = summary,
            referencePath = referencePath,
            applicationScope = document.applicationScope,
            headingLevel = document.routingHeadingLevel,
        )
    }

    /**
     * 为同一个 `AGENTS.md` / `CLAUDE.md` 生成区块级计划。
     *
     * 入口文件只读取一次，所有期望正文一次合并，因此 [desiredContainerHash] 对同组操作相同；长期状态
     * 使用单区块 Hash 和既有订阅基线判断，不会因另一条 Rule 变化把本条误判为本地修改。
     */
    private fun buildManagedBlockOperations(contexts: List<SubscriptionPlanningContext>): List<RuleSyncPlanOperation> {
        val first = contexts.first()
        val targetPath = RuleTargetPathPolicy.resolveInsideProject(first.projectRoot, first.subscription.targetRelativePath)
        return runCatching {
            check(!Files.exists(targetPath) || Files.isRegularFile(targetPath)) {
                "Rule 共享目标存在但不是普通文件：$targetPath"
            }
            val targetExists = Files.isRegularFile(targetPath)
            val original = if (targetExists) Files.readAllBytes(targetPath) else byteArrayOf()
            val parsed = managedBlockCodec.parse(original)
            val manifestSnapshot = readManifestForPlanning(first)
            val manifest = manifestSnapshot.manifest
            val manifestHash = manifestSnapshot.currentHash
            val relativePath = first.subscription.targetRelativePath.replace('\\', '/')
            val manifestContainer = manifest.containers.firstOrNull { it.relativePath.equals(relativePath, ignoreCase = true) }
            val documents = contexts.associateWith(::loadCentralDocument)
            val compatibility = contexts.associateWith { context ->
                compatibilityService.assess(documents.getValue(context), context.subscription.targetTool)
            }
            val desiredBodies = contexts.associate { context ->
                context.subscription.artifactId to renderer.renderManagedBlock(
                    documents.getValue(context),
                    context.subscription.targetTool,
                ).bytes
            }
            val merged = managedBlockCodec.merge(original, desiredBodies)
            // 从最终合并结果重新解析期望正文，确保 Diff 展示的换行和尾部换行与真正写入内容一致，
            // 而不是直接展示尚未经过容器换行规范化的中央渲染中间值。
            val desiredParsed = managedBlockCodec.parse(merged.bytes)
            val currentContainerHash = if (Files.isRegularFile(targetPath)) fileHasher.hashFile(targetPath) else null
            require(manifestContainer == null || manifestContainer.tool == first.subscription.targetTool) {
                "Rule manifest 中同一路径的工具类型与当前订阅不一致"
            }
            val replacedArtifactIds = contexts.mapTo(hashSetOf()) { it.subscription.artifactId }
            val desiredEntries = buildList {
                // 当前计划只更新仍启用的订阅；历史区块和条目不会被隐式删除，删除由单独的解除部署流程负责。
                addAll(manifestContainer?.rules.orEmpty().filterNot { it.artifactId in replacedArtifactIds })
                contexts.forEach { context ->
                    add(
                        RuleManifestEntry(
                            artifactId = context.subscription.artifactId,
                            subscriptionId = context.subscription.id,
                            artifactVersionId = context.activeVersionId,
                            centralHash = context.centralHash,
                            targetFileHash = merged.blockHashes.getValue(context.subscription.artifactId),
                        ),
                    )
                }
            }.sortedBy(RuleManifestEntry::artifactId)
            val desiredContainer = RuleManifestContainer(relativePath, first.subscription.targetTool, desiredEntries)
            val desiredManifest = RuleProjectManifest(
                manifest.containers.filterNot { it.relativePath.equals(relativePath, ignoreCase = true) } + desiredContainer,
            )
            val encodedManifest = manifestCodec.encode(desiredManifest)

            contexts.map { context ->
                val artifactId = context.subscription.artifactId
                val assessment = compatibility.getValue(context)
                val currentBlockHash = parsed.blocks[artifactId]?.bodyHash
                val desiredBlockHash = merged.blockHashes.getValue(artifactId)
                val manifestEntry = manifestContainer?.rules?.firstOrNull { it.artifactId == artifactId }
                val baseline = context.baseline
                val trustedManifest = manifestEntry?.subscriptionId == context.subscription.id &&
                    baseline != null &&
                    manifestEntry.artifactVersionId == baseline.artifactVersionId &&
                    manifestEntry.centralHash == baseline.centralHash &&
                    manifestEntry.targetFileHash == baseline.targetHash
                val localProjectAllowed = (documents.getValue(context).overlay as? RuleToolOverlay.Claude)?.localOnly != true ||
                    activeSourceProjectId(artifactId, context.activeVersionId) == context.subscription.projectId
                val decision = when {
                    !assessment.allowed || !localProjectAllowed -> RuleDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
                    manifestSnapshot.rebuildRequired -> RuleDecision(SyncOperationType.CONFLICT, SyncState.UNMANAGED)
                    currentBlockHash == null -> RuleDecision(SyncOperationType.CREATE, SyncState.MISSING)
                    !trustedManifest -> RuleDecision(SyncOperationType.CONFLICT, SyncState.UNMANAGED)
                    else -> decide(context.centralHash, desiredBlockHash, currentBlockHash, baseline)
                }
                RuleSyncPlanOperation(
                    subscriptionId = context.subscription.id,
                    artifactId = artifactId,
                    artifactName = context.artifactName,
                    targetTool = context.subscription.targetTool,
                    targetPath = targetPath,
                    activeVersionId = context.activeVersionId,
                    operationType = decision.operationType,
                    state = decision.state,
                    centralHash = context.centralHash,
                    desiredTargetHash = desiredBlockHash,
                    targetHash = currentBlockHash,
                    baselineCentralHash = context.baseline?.centralHash,
                    baselineTargetHash = context.baseline?.targetHash,
                    compatibility = assessment,
                    warnings = buildList {
                        addAll(assessment.warnings)
                        if (!localProjectAllowed) add("CLAUDE.local.md 只允许同步回首次导入的来源项目。")
                        manifestSnapshot.rebuildWarning?.let(::add)
                        if (decision.state == SyncState.UNMANAGED && !manifestSnapshot.rebuildRequired) {
                            add("目标区块没有可信 manifest/基线；执行本次计划将默认接管。")
                        }
                        if (decision.state == SyncState.LOCAL_MODIFIED) add("项目受管区块相对同步基线已被修改。")
                        if (decision.state == SyncState.CONFLICT) add("中央与项目区块存在冲突，禁止自动覆盖。")
                        add("Codex/Claude 入口文件仅替换本 Rule 的受管区块，区块外项目内容保持不变。")
                    },
                    managementMode = RuleTargetManagementMode.MANAGED_BLOCK,
                    containerHash = currentContainerHash,
                    desiredContainerHash = merged.contentHash,
                    manifestHash = manifestHash,
                    desiredManifestHash = encodedManifest.contentHash,
                    manifestPath = manifestSnapshot.path,
                    executionSupported = true,
                    contentDiff = contentDiffService.compare(
                        parsed.blocks[artifactId]?.body?.toByteArray(StandardCharsets.UTF_8),
                        desiredParsed.blocks.getValue(artifactId).body.toByteArray(StandardCharsets.UTF_8),
                    ),
                )
            }
        }.getOrElse { error ->
            contexts.map { context ->
                RuleSyncPlanOperation(
                    subscriptionId = context.subscription.id,
                    artifactId = context.subscription.artifactId,
                    artifactName = context.artifactName,
                    targetTool = context.subscription.targetTool,
                    targetPath = targetPath,
                    activeVersionId = context.activeVersionId,
                    operationType = SyncOperationType.CONFLICT,
                    state = SyncState.CONFLICT,
                    centralHash = context.centralHash,
                    desiredTargetHash = "",
                    targetHash = null,
                    baselineCentralHash = context.baseline?.centralHash,
                    baselineTargetHash = context.baseline?.targetHash,
                    compatibility = RuleCompatibilityAssessment(false, emptyList()),
                    warnings = listOf("无法解析 Rule 受管容器或 manifest：${error.message ?: "未知错误"}"),
                    managementMode = RuleTargetManagementMode.MANAGED_BLOCK,
                    containerHash = null,
                    desiredContainerHash = null,
                    manifestHash = null,
                    desiredManifestHash = null,
                    executionSupported = false,
                )
            }
        }
    }

    /**
     * 读取规划所需的项目 Rule manifest，并把唯一可恢复的“schema 版本不兼容”降级为显式重建候选。
     *
     * 版本不兼容时保留旧文件实时 Hash，执行器会在真正写入前再次规划并比较该 Hash；随后现有 Bundle
     * writer 会先持久化备份再原子替换。其它解析错误继续抛出并形成硬冲突，因为路径、Hash 或结构损坏
     * 不能仅凭一次同步确认推断为安全的格式升级。
     *
     * @param context 带稳定项目 ID 与权威项目根的订阅规划上下文。
     * @return 当前可用于合并的清单、旧文件 Hash，以及是否需要用户确认重建。
     */
    private fun readManifestForPlanning(context: SubscriptionPlanningContext): RuleManifestPlanningSnapshot {
        val path = manifestCodec.path(context.subscription.projectId, context.projectRoot)
        val currentHash = if (Files.isRegularFile(path)) fileHasher.hashFile(path) else null
        return try {
            RuleManifestPlanningSnapshot(
                path,
                manifestCodec.read(context.subscription.projectId, context.projectRoot),
                currentHash,
            )
        } catch (error: UnsupportedRuleManifestVersionException) {
            RuleManifestPlanningSnapshot(
                path = path,
                manifest = RuleProjectManifest.EMPTY,
                currentHash = currentHash,
                rebuildRequired = true,
                rebuildWarning = "Rule manifest 为不兼容的 schema v${error.actualVersion}；确认同步后将先备份旧文件，" +
                    "再根据本次有效 Rule 订阅重建为 v${error.supportedVersion}。旧版本中的未知字段和未登记条目不会保留。",
            )
        }
    }

    /**
     * 一次项目 manifest 读取的不可变规划快照。
     *
     * @property path 固定 manifest 绝对路径。
     * @property manifest 可参与本次确定性合并的清单；版本不兼容时为空清单。
     * @property currentHash 规划时旧文件 Hash；不存在时为 null，执行前用于防止并发覆盖。
     * @property rebuildRequired 是否必须通过 UNMANAGED 精确授权才能替换旧 schema。
     * @property rebuildWarning 展示给用户的重建范围与数据丢弃风险；普通清单为空。
     */
    private data class RuleManifestPlanningSnapshot(
        val path: Path,
        val manifest: RuleProjectManifest,
        val currentHash: String?,
        val rebuildRequired: Boolean = false,
        val rebuildWarning: String? = null,
    )

    /** 生成单条受管 Rule 的区块删除及 manifest 清理快照，不修改任何文件。 */
    private fun buildRemovalOperation(
        context: SubscriptionPlanningContext,
        agentsDraft: RuleProjectAgentsEditDraft? = null,
    ): RuleSyncPlanOperation {
        val targetPath = RuleTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        val document = runCatching { loadCentralDocument(context) }.getOrElse { error ->
            return blockedRemovalOperation(context, targetPath, "无法读取中央 Rule：${error.message ?: "未知错误"}")
        }
        if (isReferencedGuidanceContext(context, document)) {
            return buildReferencedGuidanceRemovalOperation(context, document, agentsDraft)
        }
        if (context.subscription.targetTool != ToolType.CODEX) {
            return buildIndependentFileRemovalOperation(context, document, targetPath)
        }
        if (!isManagedBlockContext(context, document)) {
            return blockedRemovalOperation(
                context,
                targetPath,
                "旧式 Codex 整文件 Rule 不支持直接移除，请先完成协议迁移或仅取消订阅。",
            )
        }
        return runCatching {
            check(!Files.exists(targetPath) || Files.isRegularFile(targetPath)) {
                "Rule 共享目标存在但不是普通文件：$targetPath"
            }
            val targetExists = Files.isRegularFile(targetPath)
            val original = if (targetExists) Files.readAllBytes(targetPath) else byteArrayOf()
            val parsed = managedBlockCodec.parse(original)
            val artifactId = context.subscription.artifactId
            val currentBlockHash = parsed.blocks[artifactId]?.bodyHash
            val baseline = context.baseline
            val manifestPath = manifestCodec.path(context.subscription.projectId, context.projectRoot)
            val manifest = manifestCodec.read(context.subscription.projectId, context.projectRoot)
            val manifestHash = if (Files.isRegularFile(manifestPath)) fileHasher.hashFile(manifestPath) else null
            val relativePath = context.subscription.targetRelativePath.replace('\\', '/')
            val container = manifest.containers.firstOrNull { it.relativePath.equals(relativePath, ignoreCase = true) }
            val entry = container?.rules?.firstOrNull { it.artifactId == artifactId }
            val trustedDeployment = baseline != null &&
                container?.tool == context.subscription.targetTool &&
                entry != null &&
                entry.subscriptionId == context.subscription.id &&
                entry.artifactVersionId == baseline.artifactVersionId &&
                entry.centralHash == baseline.centralHash &&
                entry.targetFileHash == baseline.targetHash
            val localBlockModified = currentBlockHash != null && baseline != null && currentBlockHash != baseline.targetHash
            val removed = managedBlockCodec.remove(original, artifactId)
            val remainingRules = container?.rules.orEmpty().filterNot { it.artifactId == artifactId }
            val desiredContainers = manifest.containers.flatMap { existing ->
                if (!existing.relativePath.equals(relativePath, ignoreCase = true)) {
                    listOf(existing)
                } else if (remainingRules.isEmpty()) {
                    // 最后一条 Rule 删除后移除空容器条目；入口文件本身仍保留，以避免误删项目本地文件。
                    emptyList()
                } else {
                    listOf(existing.copy(rules = remainingRules))
                }
            }
            val encodedManifest = manifestCodec.encode(RuleProjectManifest(desiredContainers))
            val assessment = compatibilityService.assess(document, context.subscription.targetTool)
            val state = when {
                !trustedDeployment -> SyncState.UNMANAGED
                localBlockModified -> SyncState.LOCAL_MODIFIED
                currentBlockHash == null -> SyncState.MISSING
                else -> SyncState.IN_SYNC
            }
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.DELETE,
                state = state,
                centralHash = context.centralHash,
                desiredTargetHash = "",
                targetHash = currentBlockHash,
                baselineCentralHash = baseline?.centralHash,
                baselineTargetHash = baseline?.targetHash,
                compatibility = assessment,
                warnings = buildList {
                    addAll(assessment.warnings)
                    add("将只删除 ${context.artifactName} 的受管区块和 manifest 条目；区块外项目内容保持不变。")
                    add("删除成功后同时取消该项目订阅；中央制品和其它项目部署不受影响。")
                    if (!trustedDeployment) add("manifest 或同步基线无法证明该区块由当前订阅部署，禁止删除。")
                    if (localBlockModified) add("项目受管区块已被人工修改，禁止直接删除。")
                    if (currentBlockHash == null && trustedDeployment) add("目标区块已不存在，本次只清理 manifest 和订阅。")
                    if (!targetExists) add("共享入口文件已不存在；为避免创建空文件，请改用“仅取消订阅”。")
                },
                managementMode = RuleTargetManagementMode.MANAGED_BLOCK,
                containerHash = if (targetExists) fileHasher.hashFile(targetPath) else null,
                desiredContainerHash = removed.contentHash,
                manifestHash = manifestHash,
                desiredManifestHash = encodedManifest.contentHash,
                manifestPath = manifestPath,
                executionSupported = targetExists && trustedDeployment && !localBlockModified && assessment.allowed,
                contentDiff = contentDiffService.compare(
                    parsed.blocks[artifactId]?.body?.toByteArray(StandardCharsets.UTF_8),
                    null,
                ),
            )
        }.getOrElse { error ->
            blockedRemovalOperation(context, targetPath, "无法生成 Rule 删除计划：${error.message ?: "未知错误"}")
        }
    }

    /**
     * 为 Cursor/Claude 独立 Rule 文件生成安全删除计划。
     *
     * 只有实时文件 Hash 仍等于当前订阅最后成功基线时才允许删除；目标已缺失但基线存在时允许幂等清理
     * 订阅。没有基线或现场被修改时只返回阻断预览，绝不把路径相同误当作应用所有权。
     */
    private fun buildIndependentFileRemovalOperation(
        context: SubscriptionPlanningContext,
        document: RuleDocument,
        targetPath: Path,
    ): RuleSyncPlanOperation = runCatching {
        check(!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) {
            "Rule 目标存在但不是普通文件：$targetPath"
        }
        val compatibility = compatibilityService.assess(document, context.subscription.targetTool)
        val targetBytes = if (Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(targetPath) else null
        val targetHash = targetBytes?.let(::sha256)
        val baseline = context.baseline
        val trustedDeployment = baseline != null && (targetHash == null || targetHash == baseline.targetHash)
        val state = when {
            baseline == null -> SyncState.UNMANAGED
            targetHash == null -> SyncState.MISSING
            targetHash != baseline.targetHash -> SyncState.LOCAL_MODIFIED
            else -> SyncState.IN_SYNC
        }
        RuleSyncPlanOperation(
            subscriptionId = context.subscription.id,
            artifactId = context.subscription.artifactId,
            artifactName = context.artifactName,
            targetTool = context.subscription.targetTool,
            targetPath = targetPath,
            activeVersionId = context.activeVersionId,
            operationType = SyncOperationType.DELETE,
            state = state,
            centralHash = context.centralHash,
            desiredTargetHash = REMOVED_TARGET_HASH,
            targetHash = targetHash,
            baselineCentralHash = baseline?.centralHash,
            baselineTargetHash = baseline?.targetHash,
            compatibility = compatibility,
            warnings = buildList {
                addAll(compatibility.warnings)
                add("将只移除 ${context.artifactName} 的独立 Rule 文件并取消当前订阅。")
                if (baseline == null) add("当前订阅没有成功同步基线，无法证明目标文件由应用部署。")
                if (targetHash != null && baseline != null && targetHash != baseline.targetHash) {
                    add("项目 Rule 文件相对同步基线已被修改，禁止直接删除。")
                }
                if (targetHash == null && baseline != null) add("目标 Rule 文件已不存在，本次只取消订阅。")
            },
            managementMode = RuleTargetManagementMode.INDEPENDENT_FILE,
            containerHash = targetHash,
            desiredContainerHash = null,
            executionSupported = trustedDeployment && compatibility.allowed,
            contentDiff = contentDiffService.compare(targetBytes, null),
        )
    }.getOrElse { error ->
        blockedRemovalOperation(
            context,
            targetPath,
            "无法生成独立 Rule 删除计划：${error.message ?: "未知错误"}",
            RuleTargetManagementMode.INDEPENDENT_FILE,
        )
    }

    /**
     * 为 Codex Guidance、`AGENTS.md` 辅助入口与项目 manifest 生成同一补偿事务的删除快照。
     * manifest 与同步基线必须共同证明 Guidance 所有权；人工改写的 AGENTS 引用不会被模糊删除。
     */
    private fun buildReferencedGuidanceRemovalOperation(
        context: SubscriptionPlanningContext,
        document: RuleDocument,
        agentsDraft: RuleProjectAgentsEditDraft? = null,
    ): RuleSyncPlanOperation {
        val relativePath = if (context.subscription.targetRelativePath.equals(
                CODEX_AGENTS_RELATIVE_PATH,
                ignoreCase = true,
            )
        ) {
            referencedGuidanceRelativePath(context)
                ?: return blockedRemovalOperation(
                    context,
                    RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, CODEX_AGENTS_RELATIVE_PATH),
                    "旧订阅缺少可证明的真实 Guidance 路径，禁止猜测删除。",
                    RuleTargetManagementMode.REFERENCED_GUIDANCE,
                )
        } else {
            context.subscription.targetRelativePath.replace('\\', '/')
        }
        val targetPath = RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, relativePath)
        return runCatching {
            check(!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                "Codex Guidance 目标存在但不是普通文件：$targetPath"
            }
            val agentsPath = RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, CODEX_AGENTS_RELATIVE_PATH)
            check(!Files.exists(agentsPath, LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS)) {
                "Codex AGENTS.md 存在但不是普通文件：$agentsPath"
            }
            val compatibility = compatibilityService.assess(document, ToolType.CODEX)
            val targetBytes = if (Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(targetPath) else null
            val targetHash = targetBytes?.let(::sha256)
            val agentsBytes = if (Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(agentsPath) else byteArrayOf()
            val agentsHash = agentsBytes.takeIf { Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS) }?.let(::sha256)
            val draftBytes = agentsDraft?.let { draft ->
                check(draft.agentsPath.toAbsolutePath().normalize() == agentsPath) {
                    "AGENTS.md 草稿路径与当前项目不一致"
                }
                check(draft.expectedHash == agentsHash) {
                    "AGENTS.md 在暂存前后已被其它程序修改，请重新打开后合并。"
                }
                val encoded = draft.content.toByteArray(StandardCharsets.UTF_8)
                check('\u0000' !in draft.content && encoded.size <= MAX_EDITABLE_AGENTS_BYTES) {
                    "AGENTS.md 草稿不是允许暂存的文本"
                }
                check(sha256(encoded) == draft.contentHash) { "AGENTS.md 草稿内容身份无效" }
                encoded
            }
            // 有草稿时在内存版本上推演引用删除；当前容器 Hash 仍绑定磁盘文件，供最终事务防并发覆盖。
            val agentsPlanningBytes = draftBytes ?: agentsBytes
            val manifestPath = manifestCodec.path(context.subscription.projectId, context.projectRoot)
            val manifest = manifestCodec.read(context.subscription.projectId, context.projectRoot)
            val manifestHash = if (Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) fileHasher.hashFile(manifestPath) else null
            val container = manifest.containers.firstOrNull {
                it.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)
            }
            val entry = container?.rules?.firstOrNull { it.artifactId == context.subscription.artifactId }
            val baseline = context.baseline
            val trustedManifest = baseline != null && container?.tool == ToolType.CODEX &&
                entry?.subscriptionId == context.subscription.id &&
                entry.artifactVersionId == baseline.artifactVersionId &&
                entry.centralHash == baseline.centralHash &&
                entry.targetFileHash == baseline.targetHash &&
                entry.targetRelativePath?.equals(relativePath, ignoreCase = true) == true
            val targetUnmodified = targetHash == null || targetHash == baseline?.targetHash
            val previousEntry = entry?.let { previousAgentsEntry(context, it, relativePath) }
            val agentsMutation = previousEntry?.let {
                agentsEntryCodec.planRemoval(agentsPlanningBytes.toString(StandardCharsets.UTF_8), it)
            }
            val agentsRemovalSafe = agentsMutation?.type != com.ttxp.aisync.infrastructure.RuleAgentsMutationType.PRESERVE_MANUAL
            val desiredAgentsBytes = agentsMutation?.desiredText?.toByteArray(StandardCharsets.UTF_8) ?: agentsBytes
            val desiredAgentsHash = desiredAgentsBytes.takeIf { Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS) }?.let(::sha256)
            val remainingRules = container?.rules.orEmpty().filterNot { it.artifactId == context.subscription.artifactId }
            val desiredContainers = manifest.containers.flatMap { existing ->
                if (!existing.relativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)) listOf(existing)
                else if (remainingRules.isEmpty()) emptyList()
                else listOf(existing.copy(rules = remainingRules))
            }
            val encodedManifest = manifestCodec.encode(RuleProjectManifest(desiredContainers))
            val state = when {
                !trustedManifest -> SyncState.UNMANAGED
                !targetUnmodified -> SyncState.LOCAL_MODIFIED
                targetHash == null -> SyncState.MISSING
                else -> SyncState.IN_SYNC
            }
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = ToolType.CODEX,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.DELETE,
                state = state,
                centralHash = context.centralHash,
                desiredTargetHash = REMOVED_TARGET_HASH,
                targetHash = targetHash,
                baselineCentralHash = baseline?.centralHash,
                baselineTargetHash = baseline?.targetHash,
                compatibility = compatibility,
                warnings = buildList {
                    addAll(compatibility.warnings)
                    add("将原子移除 Codex Guidance，并清理能够精确证明的 AGENTS 引用和 manifest 条目。")
                    if (!trustedManifest) add("manifest 或同步基线无法证明该 Guidance 由当前订阅部署，禁止删除。")
                    if (!targetUnmodified) add("项目 Guidance 相对同步基线已被修改，禁止直接删除。")
                    if (previousEntry == null) add("无法从历史 Revision 还原 AGENTS 入口身份，禁止猜测删除。")
                    agentsMutation?.warning?.let(::add)
                    if (agentsDraft != null) add("已使用内存中的 AGENTS.md 草稿重新检查；确认移除前项目文件尚未修改。")
                },
                managementMode = RuleTargetManagementMode.REFERENCED_GUIDANCE,
                containerHash = agentsHash,
                desiredContainerHash = desiredAgentsHash,
                manifestHash = manifestHash,
                desiredManifestHash = encodedManifest.contentHash,
                manifestPath = manifestPath,
                executionSupported = trustedManifest && targetUnmodified && previousEntry != null &&
                    agentsRemovalSafe && compatibility.allowed,
                contentDiff = contentDiffService.compare(targetBytes, null),
                auxiliaryContainerDiff = contentDiffService.compare(
                    agentsBytes.takeIf { Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS) },
                    desiredAgentsBytes.takeIf { Files.isRegularFile(agentsPath, LinkOption.NOFOLLOW_LINKS) },
                ),
            )
        }.getOrElse { error ->
            blockedRemovalOperation(
                context,
                targetPath,
                "无法生成 Codex Guidance 删除计划：${error.message ?: "未知错误"}",
                RuleTargetManagementMode.REFERENCED_GUIDANCE,
            )
        }
    }

    /** 生成旧式 Codex 整文件到单个受管区块的确定性迁移快照。 */
    private fun buildLegacyMigrationOperation(context: SubscriptionPlanningContext): RuleSyncPlanOperation {
        val targetPath = RuleTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        val document = runCatching { loadCentralDocument(context) }.getOrElse { error ->
            return blockedLegacyMigrationOperation(context, targetPath, "无法读取中央 Rule：${error.message ?: "未知错误"}")
        }
        if (context.subscription.targetTool != ToolType.CODEX ||
            document.managedKind == ManagedRuleKind.STANDARD_TEXT ||
            !context.subscription.targetRelativePath.equals("AGENTS.md", ignoreCase = true)
        ) {
            return blockedLegacyMigrationOperation(context, targetPath, "该订阅不是待迁移的旧式 Codex AGENTS.md 整文件协议。")
        }
        return runCatching {
            check(Files.isRegularFile(targetPath)) { "旧式 Codex 目标 AGENTS.md 不存在或不是普通文件" }
            val original = Files.readAllBytes(targetPath)
            val parsed = managedBlockCodec.parse(original)
            val currentContainerHash = fileHasher.hashFile(targetPath)
            val baseline = context.baseline
            val targetUnmodified = baseline != null && currentContainerHash == baseline.targetHash
            val manifestPath = manifestCodec.path(context.subscription.projectId, context.projectRoot)
            val manifest = manifestCodec.read(context.subscription.projectId, context.projectRoot)
            val manifestHash = if (Files.isRegularFile(manifestPath)) fileHasher.hashFile(manifestPath) else null
            val relativePath = context.subscription.targetRelativePath.replace('\\', '/')
            val existingContainer = manifest.containers.firstOrNull { it.relativePath.equals(relativePath, ignoreCase = true) }
            val noManagedProtocol = parsed.blocks.isEmpty() && existingContainer == null
            val assessment = compatibilityService.assess(document, ToolType.CODEX)
            val rendered = renderer.renderManagedBlock(document, ToolType.CODEX)
            // 迁移不能保留旧整文件再追加区块，否则规则正文会重复；空容器上只生成一个新受管区块。
            val merged = managedBlockCodec.merge(
                byteArrayOf(),
                mapOf(context.subscription.artifactId to rendered.bytes),
            )
            val desiredBlock = managedBlockCodec.parse(merged.bytes)
                .blocks
                .getValue(context.subscription.artifactId)
            val entry = RuleManifestEntry(
                artifactId = context.subscription.artifactId,
                subscriptionId = context.subscription.id,
                artifactVersionId = context.activeVersionId,
                centralHash = context.centralHash,
                targetFileHash = merged.blockHashes.getValue(context.subscription.artifactId),
            )
            val desiredManifest = RuleProjectManifest(
                manifest.containers + RuleManifestContainer(relativePath, ToolType.CODEX, listOf(entry)),
            )
            val encodedManifest = manifestCodec.encode(desiredManifest)
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = ToolType.CODEX,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.UPDATE,
                state = if (targetUnmodified && noManagedProtocol) SyncState.OUTDATED else SyncState.CONFLICT,
                centralHash = context.centralHash,
                desiredTargetHash = merged.blockHashes.getValue(context.subscription.artifactId),
                // 迁移前没有模块级目标；旧整文件身份通过 containerHash 和 baselineTargetHash 展示。
                targetHash = null,
                baselineCentralHash = baseline?.centralHash,
                baselineTargetHash = baseline?.targetHash,
                compatibility = assessment,
                warnings = buildList {
                    addAll(assessment.warnings)
                    add("迁移会把当前整份 AGENTS.md 视为旧部署，并替换为一个带稳定 ID 的受管区块。")
                    add("迁移后中央 Revision 不变，项目基线改为区块 Hash，后续同步只修改该区块。")
                    if (!targetUnmodified) add("AGENTS.md 已偏离旧同步基线或缺少基线，禁止自动认领和迁移。")
                    if (!noManagedProtocol) add("目标已包含受管区块或 manifest 容器，禁止与旧整文件协议混合迁移。")
                },
                managementMode = RuleTargetManagementMode.MANAGED_BLOCK,
                containerHash = currentContainerHash,
                desiredContainerHash = merged.contentHash,
                manifestHash = manifestHash,
                desiredManifestHash = encodedManifest.contentHash,
                manifestPath = manifestPath,
                executionSupported = targetUnmodified && noManagedProtocol && assessment.allowed,
                // 旧协议没有可比较的受管区块，因此左侧展示旧整文件，右侧展示迁移后唯一受管正文，
                // 让用户在确认迁移前能看到实际替换内容，而不是只看到两个 Hash。
                contentDiff = contentDiffService.compare(
                    original,
                    desiredBlock.body.toByteArray(StandardCharsets.UTF_8),
                ),
            )
        }.getOrElse { error ->
            blockedLegacyMigrationOperation(context, targetPath, "无法生成旧协议迁移计划：${error.message ?: "未知错误"}")
        }
    }

    /** 构造只供解释问题、不能执行的旧协议迁移操作。 */
    private fun blockedLegacyMigrationOperation(
        context: SubscriptionPlanningContext,
        targetPath: java.nio.file.Path,
        message: String,
    ): RuleSyncPlanOperation = RuleSyncPlanOperation(
        subscriptionId = context.subscription.id,
        artifactId = context.subscription.artifactId,
        artifactName = context.artifactName,
        targetTool = context.subscription.targetTool,
        targetPath = targetPath,
        activeVersionId = context.activeVersionId,
        operationType = SyncOperationType.UPDATE,
        state = SyncState.CONFLICT,
        centralHash = context.centralHash,
        desiredTargetHash = "",
        targetHash = null,
        baselineCentralHash = context.baseline?.centralHash,
        baselineTargetHash = context.baseline?.targetHash,
        compatibility = RuleCompatibilityAssessment(false, emptyList()),
        warnings = listOf(message),
        managementMode = RuleTargetManagementMode.MANAGED_BLOCK,
        containerHash = null,
        desiredContainerHash = null,
        manifestHash = null,
        desiredManifestHash = null,
        executionSupported = false,
    )

    /** 构造仍可展示但绝不允许执行的 DELETE 操作，保留订阅身份供界面解释问题。 */
    private fun blockedRemovalOperation(
        context: SubscriptionPlanningContext,
        targetPath: java.nio.file.Path,
        message: String,
        managementMode: RuleTargetManagementMode = RuleTargetManagementMode.MANAGED_BLOCK,
    ): RuleSyncPlanOperation = RuleSyncPlanOperation(
        subscriptionId = context.subscription.id,
        artifactId = context.subscription.artifactId,
        artifactName = context.artifactName,
        targetTool = context.subscription.targetTool,
        targetPath = targetPath,
        activeVersionId = context.activeVersionId,
        operationType = SyncOperationType.DELETE,
        state = SyncState.CONFLICT,
        centralHash = context.centralHash,
        desiredTargetHash = "",
        targetHash = null,
        baselineCentralHash = context.baseline?.centralHash,
        baselineTargetHash = context.baseline?.targetHash,
        compatibility = RuleCompatibilityAssessment(false, emptyList()),
        warnings = listOf(message),
        managementMode = managementMode,
        containerHash = null,
        desiredContainerHash = null,
        manifestHash = null,
        desiredManifestHash = null,
        executionSupported = false,
    )

    /** 读取 canonical、渲染目标格式并依据基线判断 CREATE/UPDATE/CONFLICT；不写目标文件。 */
    private fun buildOperation(context: SubscriptionPlanningContext): RuleSyncPlanOperation {
        val targetPath = RuleTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        return runCatching {
            val canonicalFile = context.centralStoragePath.resolve("rule.json")
            val document = codec.decode(Files.readAllBytes(canonicalFile), canonicalFile)
            val compatibility = compatibilityService.assess(document, context.subscription.targetTool)
            val sourceProjectId = activeSourceProjectId(context.subscription.artifactId, context.activeVersionId)
            val localProjectAllowed = (document.overlay as? RuleToolOverlay.Claude)?.localOnly != true ||
                sourceProjectId == context.subscription.projectId
            val rendered = renderer.render(document, context.subscription.targetTool)
            val legacyWholeFileCodex = context.subscription.targetTool == ToolType.CODEX &&
                document.managedKind != ManagedRuleKind.STANDARD_TEXT
            check(!Files.exists(targetPath) || Files.isRegularFile(targetPath)) {
                "Rule 目标存在但不是普通文件：$targetPath"
            }
            val targetBytes = if (Files.isRegularFile(targetPath)) Files.readAllBytes(targetPath) else null
            val targetHash = if (Files.isRegularFile(targetPath)) fileHasher.hashFile(targetPath) else null
            val decision = if (!compatibility.allowed || !localProjectAllowed || legacyWholeFileCodex) {
                RuleDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
            } else {
                decide(context.centralHash, rendered.contentHash, targetHash, context.baseline)
            }
            val warnings = buildList {
                addAll(compatibility.warnings)
                if (!localProjectAllowed) add("CLAUDE.local.md 只允许同步回首次导入的来源项目。")
                if (legacyWholeFileCodex) {
                    add("检测到旧式 Codex 整文件 Rule；禁止覆盖 AGENTS.md，请先显式迁移为标准 Rule。")
                }
                if (context.subscription.targetTool == ToolType.CODEX) {
                    add("Codex Rule 默认写入项目根 AGENTS.md；目录层级作用域需在执行前人工确认。")
                }
                if (decision.state == SyncState.UNMANAGED) add("目标 Rule 已存在但没有可信同步基线，禁止静默覆盖。")
                if (decision.state == SyncState.LOCAL_MODIFIED) add("项目 Rule 相对同步基线已修改，需要人工确认。")
                if (decision.state == SyncState.CONFLICT) add("Rule 兼容性、本地性或双边变化存在冲突，当前不可执行。")
                add("执行前会再次复核中央 Revision、目标 Hash 和一次性覆盖授权。")
            }
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = decision.operationType,
                state = decision.state,
                centralHash = context.centralHash,
                desiredTargetHash = rendered.contentHash,
                targetHash = targetHash,
                baselineCentralHash = context.baseline?.centralHash,
                baselineTargetHash = context.baseline?.targetHash,
                compatibility = compatibility,
                warnings = warnings,
                executionSupported = !legacyWholeFileCodex,
                contentDiff = contentDiffService.compare(targetBytes, rendered.bytes),
            )
        }.getOrElse { error ->
            RuleSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.CONFLICT,
                state = SyncState.CONFLICT,
                centralHash = context.centralHash,
                desiredTargetHash = "",
                targetHash = null,
                baselineCentralHash = context.baseline?.centralHash,
                baselineTargetHash = context.baseline?.targetHash,
                compatibility = RuleCompatibilityAssessment(false, emptyList()),
                warnings = listOf("无法生成 Rule 计划：${error.message ?: "未知错误"}"),
            )
        }
    }

    /** Rule canonical 与目标渲染 Hash 不同，因此单独实现双 Hash 的三方判断。 */
    private fun decide(
        centralHash: String,
        desiredTargetHash: String,
        targetHash: String?,
        baseline: com.ttxp.aisync.domain.SyncBaseline?,
    ): RuleDecision {
        if (targetHash == null) return RuleDecision(SyncOperationType.CREATE, SyncState.MISSING)
        if (targetHash == desiredTargetHash) return RuleDecision(SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
        if (baseline == null) return RuleDecision(SyncOperationType.CONFLICT, SyncState.UNMANAGED)
        val centralChanged = centralHash != baseline.centralHash
        val targetChanged = targetHash != baseline.targetHash
        return when {
            centralChanged && !targetChanged -> RuleDecision(SyncOperationType.UPDATE, SyncState.OUTDATED)
            !centralChanged && targetChanged -> RuleDecision(SyncOperationType.CONFLICT, SyncState.LOCAL_MODIFIED)
            centralChanged && targetChanged -> RuleDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
            // 两侧相对基线均未变但渲染结果不同，说明目标格式策略升级；项目未被人工修改，可安全建议更新。
            else -> RuleDecision(SyncOperationType.UPDATE, SyncState.OUTDATED)
        }
    }

    /** 从 ACTIVE Revision 读取 canonical 文档；绝对来源路径不在快照内，以中央文件路径作为追溯占位。 */
    private fun loadCentralDocument(artifact: CentralArtifact): RuleDocument {
        val revision = centralArtifactRepository.listRevisions(artifact.id).firstOrNull { it.id == artifact.activeVersionId }
            ?: error("找不到中央 Rule 的 ACTIVE Revision：${artifact.name}")
        val canonicalFile = revision.storagePath.resolve("rule.json")
        return codec.decode(Files.readAllBytes(canonicalFile), canonicalFile)
    }

    /** 从计划上下文的不可变 ACTIVE 路径读取中央文档，避免再次按当前制品指针查询产生跨快照读取。 */
    private fun loadCentralDocument(context: SubscriptionPlanningContext): RuleDocument {
        val canonicalFile = context.centralStoragePath.resolve("rule.json")
        return codec.decode(Files.readAllBytes(canonicalFile), canonicalFile)
    }

    /**
     * 读取指定不可变 Rule Revision，供执行器恢复上一次 AGENTS 路由文本。
     *
     * 返回 null 表示 Revision 已不存在或快照不可读；调用方必须采用保守入口策略，不能猜测替换现场。
     */
    internal fun loadRevisionDocument(artifactId: String, revisionId: String): RuleDocument? {
        val revision = centralArtifactRepository.listRevisions(artifactId).firstOrNull { it.id == revisionId } ?: return null
        val canonical = revision.storagePath.resolve("rule.json")
        return runCatching { codec.decode(Files.readAllBytes(canonical), canonical) }.getOrNull()
    }

    /** `CLAUDE.local.md` 只能回到其 ACTIVE Revision 的首次来源项目，其它 Rule 不受此限制。 */
    private fun validateLocalRuleProject(document: RuleDocument, artifact: CentralArtifact, targetProjectId: String) {
        if ((document.overlay as? RuleToolOverlay.Claude)?.localOnly != true) return
        val sourceProjectId = activeSourceProjectId(artifact.id, artifact.activeVersionId ?: error("Rule 未激活"))
        check(sourceProjectId == targetProjectId) { "CLAUDE.local.md 只允许同步回首次导入的来源项目。" }
    }

    /** 查找指定 ACTIVE Revision 的首次来源项目；来源项目被删除时返回 null，从而阻断本地规则传播。 */
    private fun activeSourceProjectId(artifactId: String, activeVersionId: String): String? =
        centralArtifactRepository.listRevisions(artifactId).firstOrNull { it.id == activeVersionId }?.sourceProjectId

    /**
     * 标准 Rule 可为 Cursor、Claude 显式指定稳定文件名；Codex Guidance 按首次订阅名称生成。
     * 文件名已经由快照解码器校验为单层目标文件，这里仍通过项目边界解析执行最终防护。
     */
    private fun targetRelativePath(
        document: RuleDocument,
        targetTool: ToolType,
        normalizedName: String,
    ): String = when {
        // Codex 新订阅始终使用独立 Guidance；AGENTS.md 只作为 Bundle 中的辅助引用入口。
        targetTool == ToolType.CODEX && document.managedKind != null ->
            RuleTargetPathPolicy.codexGuidanceRelativePath(document.targetFileStem ?: normalizedName)
        targetTool == ToolType.CURSOR && document.managedKind != null ->
            ".cursor/rules/${document.targetFileStem ?: document.managedCursorSettings?.fileName?.substringBeforeLast('.') ?: normalizedName}.mdc"
        targetTool == ToolType.CLAUDE && document.managedKind != null ->
            ".claude/rules/${document.targetFileStem ?: document.managedClaudeSettings?.fileName?.substringBeforeLast('.') ?: normalizedName}.md"
        else -> RuleTargetPathPolicy.relativePath(targetTool, normalizedName)
    }

    /**
     * 判断订阅是否采用 Codex 外置 Guidance。
     *
     * 新路径直接表明引用协议；升级前错误创建、尚无基线的 Cursor MDC → AGENTS.md 订阅也安全转入
     * Guidance，因为它从未拥有过 AGENTS.md 整文件。已有基线的旧订阅继续保留显式迁移安全门。
     */
    private fun isReferencedGuidanceContext(context: SubscriptionPlanningContext, document: RuleDocument): Boolean {
        if (context.subscription.targetTool != ToolType.CODEX || document.managedKind == null) return false
        if (!context.subscription.targetRelativePath.equals(CODEX_AGENTS_RELATIVE_PATH, ignoreCase = true)) return true
        if (document.managedKind != ManagedRuleKind.CURSOR_MDC) return false
        if (context.baseline == null) return true
        // 兼容路径首次成功后订阅表可能仍保留历史 AGENTS.md；manifest 中的稳定 Guidance 路径和
        // 原订阅 ID 能证明它已经完成协议切换，后续不得重新降级成旧整文件阻断。
        return referencedGuidanceRelativePath(context) != null
    }

    /**
     * 恢复仍以 `AGENTS.md` 为数据库目标的旧订阅所对应的真实 Guidance 路径。
     *
     * manifest 条目是首选的协议身份；清单缺失时同时尝试现行无 Hash 路径和历史 `--hash` 路径，但
     * 只有普通文件 Hash 精确等于最后成功目标基线才返回。返回 null 表示证据不足，调用方必须维持
     * 旧整文件冲突，不能根据文件名或中央当前内容猜测所有权。
     */
    private fun referencedGuidanceRelativePath(context: SubscriptionPlanningContext): String? {
        val manifestPath = runCatching {
            manifestCodec.read(context.subscription.projectId, context.projectRoot).containers.asSequence()
                .flatMap { it.rules.asSequence() }
                .firstOrNull { entry ->
                    entry.subscriptionId == context.subscription.id &&
                        entry.artifactId == context.subscription.artifactId &&
                        entry.targetRelativePath?.let { relativePath ->
                            /*
                             * 自定义 Codex Rule 目录后不能再用固定前缀判断协议。订阅 ID、制品 ID 与
                             * manifest 项共同构成稳定身份；这里额外执行项目边界解析，拒绝被篡改的
                             * 绝对路径或父级跳转，之后仍需用基线 Hash 证明现场所有权。
                             */
                            runCatching {
                                RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, relativePath)
                            }.isSuccess
                        } == true
                }?.targetRelativePath
        }.getOrNull()
        if (manifestPath != null) return manifestPath.replace('\\', '/')

        val baseline = context.baseline ?: return null
        val candidates = linkedSetOf(
            RuleTargetPathPolicy.codexGuidanceRelativePath(context.artifactName),
            RuleTargetPathPolicy.legacyCodexGuidanceRelativePath(
                context.artifactName,
                context.subscription.artifactId,
            ),
        )
        return candidates.firstOrNull { relativePath ->
            val guidancePath = runCatching {
                RuleTargetPathPolicy.resolveInsideProject(context.projectRoot, relativePath)
            }.getOrNull() ?: return@firstOrNull false
            Files.isRegularFile(guidancePath) &&
                runCatching { fileHasher.hashFile(guidancePath) }.getOrNull() == baseline.targetHash
        }
    }

    /**
     * 判断订阅是否使用已经废止的共享受管区块协议。
     *
     * 测试版不迁移旧 Rule 缓存；新数据库只会创建独立文件订阅，因此固定返回 false，防止
     * `AGENTS.md` 或 `CLAUDE.md` 的历史路径被重新认领为可写共享容器。
     */
    private fun isManagedBlockContext(context: SubscriptionPlanningContext, document: RuleDocument): Boolean = false

    /** 对内存中的确定字节计算小写 SHA-256；项目文件 Hash 仍优先使用流式 [FileHasher]。 */
    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        /** Codex 项目 Guidance 的固定辅助入口；正文绝不直接以整文件方式覆盖该路径。 */
        private const val CODEX_AGENTS_RELATIVE_PATH: String = "AGENTS.md"

        /** 删除计划以空串表示“安装后目标不存在”；SHA-256 永远不会与该哨兵值冲突。 */
        private const val REMOVED_TARGET_HASH: String = ""

        /** 与受控编辑器一致的完整 UTF-8 `AGENTS.md` 草稿上限，单位为字节。 */
        private const val MAX_EDITABLE_AGENTS_BYTES: Int = 512 * 1024

        /** 使用默认用户数据库创建 Rule 规划服务；构造过程不会写项目。 */
        fun createDefault(): RuleSyncPlanningService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return RuleSyncPlanningService(
                projectRepository = SqliteProjectRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
                subscriptionRepository = SqliteSyncSubscriptionRepository(database),
                manifestCodec = RuleProjectManifestCodec(stateRoot = AppPaths.projectRuleStateDirectory()),
            )
        }
    }
}

/** Rule 双 Hash 决策结果；仅在规划服务内部使用。 */
private data class RuleDecision(
    val operationType: SyncOperationType,
    val state: SyncState,
)
