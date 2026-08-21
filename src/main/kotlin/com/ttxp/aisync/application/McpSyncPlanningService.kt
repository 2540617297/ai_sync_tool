package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactSubscription
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.McpConfigurationDocument
import com.ttxp.aisync.domain.McpCentralComparison
import com.ttxp.aisync.domain.McpSyncPlan
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.McpCentralArtifactSummary
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpSemanticFingerprint
import com.ttxp.aisync.infrastructure.McpTargetCompatibilityPolicy
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.UpsertSubscriptionCommand
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import java.nio.file.Files
import java.nio.charset.StandardCharsets

/**
 * 管理 MCP Server 订阅并生成专用的结构化只读计划。
 *
 * 该服务故意不复用 Skill 的目录执行模型：多个 MCP Server 共享同一个 JSON/TOML 文件，必须由后续
 * 局部写入器合并未知字段。当前方法只写订阅元数据或读取配置生成预览，不修改项目文件。
 */
class McpSyncPlanningService(
    private val projectRepository: ProjectRepository,
    private val centralArtifactRepository: CentralArtifactRepository,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val parser: McpConfigurationParser = McpConfigurationParser(),
    private val codec: McpCanonicalCodec = McpCanonicalCodec(),
    private val semanticFingerprint: McpSemanticFingerprint = McpSemanticFingerprint(codec),
    private val differenceService: McpDifferenceService = McpDifferenceService(),
    private val fileHasher: FileHasher = FileHasher(),
    private val secretRefInspector: McpSecretRefInspector = McpSecretRefInspector(),
) {
    /** 返回全部已登记项目；只读取应用数据库，不扫描或修改项目目录。 */
    fun listProjects(): List<RegisteredProject> = projectRepository.listProjects()

    /** 返回存在 ACTIVE Revision 的 local MCP 制品。 */
    fun listActiveCentralMcps(): List<CentralArtifact> = centralArtifactRepository
        .listArtifacts(ArtifactNamespace.LOCAL)
        .filter { it.type == ArtifactType.MCP && it.activeVersionId != null && it.activeContentHash != null }

    /**
     * 返回同步中心需要的中央 MCP 和 SecretRef 安全摘要。
     *
     * 每条记录只读取中央 canonical `mcp.json`；不访问项目配置、不连接 Server，也不读取密钥值。
     * ACTIVE Revision 文件异常时保留制品并返回脱敏警告，使 UI 能展示问题而不是让整个列表失败。
     */
    fun listCentralMcpSummaries(): List<McpCentralArtifactSummary> = listActiveCentralMcps().map { artifact ->
        runCatching {
            val revision = centralArtifactRepository.listRevisions(artifact.id)
                .firstOrNull { it.id == artifact.activeVersionId }
                ?: error("找不到 ACTIVE Revision")
            val server = codec.decode(Files.readAllBytes(revision.storagePath.resolve("mcp.json")))
            val inspection = secretRefInspector.inspect(server)
            McpCentralArtifactSummary(
                artifact = artifact,
                transport = server.transport,
                secretRefKeys = inspection.secretRefKeys,
                missingSecretRefKeys = inspection.missingSecretRefKeys,
                warnings = emptyList(),
            )
        }.getOrElse { error ->
            McpCentralArtifactSummary(
                artifact = artifact,
                transport = com.ttxp.aisync.domain.McpTransport.UNKNOWN,
                secretRefKeys = emptyList(),
                missingSecretRefKeys = emptyList(),
                warnings = listOf("无法读取中央 MCP 摘要：${error.message ?: "未知错误"}"),
            )
        }
    }

    /**
     * 返回当前启用的 MCP 订阅展示模型。
     *
     * 通用订阅表同时承载 Skill、MCP 和后续 Rule；这里用 ACTIVE MCP 制品 ID 强制过滤，避免 UI
     * 因名称相同或仓储联表缺少类型字段而把 Skill 订阅混入 MCP 页签。
     */
    fun listSubscriptions(): List<SubscriptionView> {
        val mcpArtifactIds = listActiveCentralMcps().mapTo(hashSetOf(), CentralArtifact::id)
        return subscriptionRepository.listSubscriptionViews()
            .filter { it.subscription.artifactId in mcpArtifactIds }
    }

    /**
     * 为一个项目和工具建立 MCP Server 订阅。
     *
     * @param projectId 已登记项目 ID。
     * @param artifactId ACTIVE local MCP 制品 ID。
     * @param targetTool 目标工具，决定共享配置文件路径。
     * @return 幂等保存的订阅；只影响 SQLite。
     */
    fun subscribe(projectId: String, artifactId: String, targetTool: ToolType): ArtifactSubscription {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val artifact = listActiveCentralMcps().firstOrNull { it.id == artifactId }
            ?: error("找不到可订阅的中央 MCP：$artifactId")
        val relativePath = McpTargetPathPolicy.relativePath(targetTool)
        McpTargetPathPolicy.resolveInsideProject(project.rootPath, relativePath)
        return subscriptionRepository.upsertSubscription(
            UpsertSubscriptionCommand(project.id, artifact.id, targetTool, relativePath),
        )
    }

    /**
     * 把一个中央 MCP 批量订阅给全部登记项目。
     *
     * @param artifactId ACTIVE local MCP 制品 ID。
     * @param targetTool 目标工具；Codex、Cursor、Claude Code 均可建立订阅，实际写入仍受兼容性、
     * SecretRef、冲突和工具验证安全门约束。
     * @return 按项目列表顺序返回的幂等订阅结果；没有项目时为空。
     * 副作用仅限 SQLite 订阅元数据，不读取或写入目标配置。
     */
    fun subscribeAllProjects(artifactId: String, targetTool: ToolType): List<ArtifactSubscription> =
        listProjects().map { project -> subscribe(project.id, artifactId, targetTool) }

    /** 删除 MCP 订阅与基线，不修改共享配置文件中的 Server。 */
    fun unsubscribe(projectId: String, artifactId: String, targetTool: ToolType) {
        subscriptionRepository.removeSubscription(projectId, artifactId, targetTool)
    }

    /** 为全部启用 MCP 订阅按项目生成结构化只读计划。 */
    fun buildAllPlans(): List<McpSyncPlan> = buildPlansForContexts(subscriptionRepository.loadPlanningContexts())

    /**
     * 为同步中心本次勾选的 MCP 订阅生成结构化只读计划。
     *
     * @param subscriptionIds 订阅稳定 ID 集合；空集合不读取目标配置并返回空列表。
     * @return 仅包含所选订阅的项目计划；计划阶段仍只读，SecretRef 与共享文件 Hash 检查不降级。
     */
    fun buildPlans(subscriptionIds: Set<String>): List<McpSyncPlan> {
        if (subscriptionIds.isEmpty()) return emptyList()
        return buildPlansForContexts(
            subscriptionRepository.loadPlanningContexts()
                .filter { it.subscription.id in subscriptionIds },
        )
    }

    /**
     * 为同步计划中的一条项目级 MCP 操作按需生成单 Server 双栏 Diff。
     *
     * 预览不会复用计划阶段缓存的正文，而是重新加载精确订阅上下文，并复核 ACTIVE Revision、中央
     * canonical Hash、目标路径、共享配置整文件 Hash 与单 Server Hash。任一证据变化都拒绝把新现场
     * 内容混入旧计划，要求用户重新生成同步计划。两侧正文只包含语义归一化后的当前 Server；共享
     * 文件中的其它 Server 和顶层字段不会进入窗口，SecretRef 也只保留引用键，不解析实际值。
     *
     * @param operation 当前同步确认窗持有的项目级 MCP 操作；订阅 ID、工具和路径必须仍与数据库一致。
     * @return 左侧为项目当前 Server、右侧为中央 ACTIVE Server 的脱敏 canonical JSON 与字段差异。
     * @throws IllegalStateException 订阅、Revision、目标文件或 Server 在计划生成后变化时抛出。
     * @throws IllegalArgumentException 计划身份、路径或 Hash 证据不合法时抛出。
     * @throws java.io.IOException 文件读取失败时抛出；方法只读，不修改项目文件或同步元数据。
     */
    fun buildDiffPreview(operation: McpSyncPlanOperation): McpCentralComparison {
        val context = subscriptionRepository.loadPlanningContexts()
            .firstOrNull { candidate ->
                candidate.artifactType == ArtifactType.MCP &&
                    candidate.subscription.id == operation.subscriptionId
            }
            ?: error("MCP 同步订阅已变化或不存在，请重新生成同步计划。")
        check(
            context.subscription.artifactId == operation.artifactId &&
                context.subscription.targetTool == operation.targetTool &&
                context.activeVersionId == operation.activeVersionId &&
                context.centralHash == operation.centralHash,
        ) {
            "中央 MCP Revision 或订阅目标已变化，请重新生成同步计划。"
        }

        val targetPath = McpTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        check(targetPath == operation.targetPath.toAbsolutePath().normalize()) {
            "MCP 目标路径已变化，请重新生成同步计划。"
        }
        val currentFileHash = if (Files.exists(targetPath)) fileHasher.hash(targetPath) else null
        check(currentFileHash == operation.targetFileHash) {
            "MCP 共享配置文件已变化，请重新生成同步计划。"
        }

        val canonicalFile = context.centralStoragePath.resolve("mcp.json")
        val centralServer = codec.decode(Files.readAllBytes(canonicalFile))
        check(codec.encode(centralServer).contentHash == operation.centralHash) {
            "中央 MCP canonical 内容已变化，请重新生成同步计划。"
        }
        val targetServer = if (currentFileHash == null) {
            null
        } else {
            parser.parse(operation.targetTool, targetPath).document.servers
                .firstOrNull { candidate -> candidate.name == centralServer.name }
        }
        val currentServerHash = targetServer?.let { server -> codec.encode(server).contentHash }
        check(currentServerHash == operation.targetServerHash) {
            "项目 MCP Server 已变化，请重新生成同步计划。"
        }

        // canonical Diff 使用跨宿主语义归一化结果，避免 enabled=true 等可证明等价的默认投影制造噪声；
        // Revision 和执行并发安全仍使用上面已经校验的原始完整 Hash，不能被语义指纹替代。
        val normalizedCentral = semanticFingerprint.normalizeForComparison(centralServer)
        val normalizedTarget = targetServer?.let(semanticFingerprint::normalizeForComparison)
        val targetDocument = McpConfigurationDocument(
            tool = operation.targetTool,
            sourcePath = targetPath,
            servers = normalizedTarget?.let(::listOf).orEmpty(),
            unknownTopLevelFields = emptyMap(),
        )
        val centralDocument = targetDocument.copy(servers = listOf(normalizedCentral))
        return McpCentralComparison(
            differences = differenceService.compare(targetDocument, centralDocument),
            sourceCanonicalText = normalizedTarget
                ?.let { server -> String(codec.encode(server).bytes, StandardCharsets.UTF_8) }
                .orEmpty(),
            centralCanonicalText = String(codec.encode(normalizedCentral).bytes, StandardCharsets.UTF_8),
        )
    }

    /** 统一全量与本次范围的 MCP 类型隔离、项目聚合和稳定排序。 */
    private fun buildPlansForContexts(contexts: List<SubscriptionPlanningContext>): List<McpSyncPlan> = contexts
        .filter { it.artifactType == ArtifactType.MCP }
        .groupBy { it.subscription.projectId }
        .values
        .map(::buildProjectPlan)
        .sortedBy { it.projectName.lowercase() }

    /**
     * 为指定项目生成 MCP 专用只读计划。
     *
     * @param projectId 已登记项目 ID。
     * @return 项目没有 MCP 订阅时返回空操作计划；不会写入目标配置。
     */
    fun buildPlan(projectId: String): McpSyncPlan {
        return buildPlan(projectId, subscriptionIds = null)
    }

    /**
     * 为指定项目和订阅集合生成 MCP 计划，供范围执行器复核与预览完全相同的边界。
     *
     * @param projectId 已登记项目 ID。
     * @param subscriptionIds `null` 表示项目全部 MCP 订阅；集合只允许相应 ID 进入计划。
     * @return 项目级 MCP 计划；集合为空或订阅失效时返回带说明的空计划。
     */
    fun buildPlan(projectId: String, subscriptionIds: Set<String>?): McpSyncPlan {
        val project = projectRepository.findProject(projectId) ?: error("找不到项目：$projectId")
        val contexts = subscriptionRepository.loadPlanningContexts(projectId)
            .filter { it.artifactType == ArtifactType.MCP }
            .filter { subscriptionIds == null || it.subscription.id in subscriptionIds }
        return if (contexts.isEmpty()) {
            McpSyncPlan(project.id, project.name, emptyList(), listOf("该项目尚未订阅中央 MCP。"))
        } else {
            buildProjectPlan(contexts)
        }
    }

    /** 同项目上下文转换为计划；调用方保证列表非空且均为 MCP。 */
    private fun buildProjectPlan(contexts: List<SubscriptionPlanningContext>): McpSyncPlan {
        require(contexts.isNotEmpty() && contexts.all { it.artifactType == ArtifactType.MCP }) {
            "MCP 项目计划必须包含至少一个 MCP 订阅"
        }
        val operations = contexts.map(::buildOperation)
        return McpSyncPlan(
            projectId = contexts.first().subscription.projectId,
            projectName = contexts.first().projectName,
            operations = operations,
            warnings = operations.flatMap(McpSyncPlanOperation::warnings).distinct(),
        )
    }

    /** 读取中央 canonical Server 和目标工具配置，按完整 Hash及跨工具语义执行三方判断。 */
    private fun buildOperation(context: SubscriptionPlanningContext): McpSyncPlanOperation {
        val targetPath = McpTargetPathPolicy.resolveInsideProject(
            context.projectRoot,
            context.subscription.targetRelativePath,
        )
        return runCatching {
            val canonicalFile = context.centralStoragePath.resolve("mcp.json")
            val centralServer = codec.decode(Files.readAllBytes(canonicalFile))
            val targetDocument = if (Files.exists(targetPath)) {
                parser.parse(context.subscription.targetTool, targetPath).document
            } else {
                McpConfigurationDocument(context.subscription.targetTool, targetPath, emptyList(), emptyMap())
            }
            val targetServer = targetDocument.servers.firstOrNull { it.name == centralServer.name }
            // Server Hash 用于三方状态；整文件 Hash 单独锁住共享配置，防止预览后其它 Server
            // 或顶层工具设置变化却被局部写入器基于旧快照覆盖。
            val targetFileHash = if (Files.exists(targetPath)) fileHasher.hash(targetPath) else null
            val targetHash = targetServer?.let { codec.encode(it).contentHash }
            val semanticallyEquivalent = targetServer?.let { semanticFingerprint.equivalent(centralServer, it) } == true
            // MCP 写入会保留目标未知键，成功基线的中央/目标 Hash 允许不同，不能套用目录型 Skill
            // “成功后两侧必须完全相同”的判断假设。无基线但语义已等价时同样无需接管；这常见于
            // 同一 MCP 分别由 Codex 与 Cursor 导入，完整 Hash 的表示差异不应制造 UNMANAGED 冲突。
            val decision = if (semanticallyEquivalent) {
                SyncDecision(SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
            } else {
                McpSyncDecisionEngine.decide(context.centralHash, targetHash, context.baseline)
            }
            val compatibilityIssues = McpTargetCompatibilityPolicy.issues(context.subscription.targetTool, centralServer)
            val centralDocument = McpConfigurationDocument(
                tool = context.subscription.targetTool,
                sourcePath = canonicalFile,
                servers = listOf(centralServer),
                unknownTopLevelFields = emptyMap(),
            )
            val differences = if (semanticallyEquivalent) {
                emptyList()
            } else {
                differenceService.compare(
                    targetDocument.copy(servers = targetServer?.let(::listOf).orEmpty()),
                    centralDocument,
                )
            }
            val warnings = buildList {
                if (decision.state == SyncState.UNMANAGED) add("目标存在同名 MCP Server 但没有可信同步基线，禁止静默覆盖。")
                if (decision.state == SyncState.LOCAL_MODIFIED) add("项目 MCP Server 相对同步基线已修改，需要人工确认。")
                if (decision.state == SyncState.CONFLICT) add("中央与项目 MCP Server 均已变化，需要人工合并。")
                addAll(compatibilityIssues)
                if (context.subscription.targetTool == ToolType.CLAUDE && compatibilityIssues.isEmpty()) {
                    add("Claude Code 首次读取项目 .mcp.json 时仍需用户在 CLI 内确认信任；应用不会自动授权。")
                }
                add("该计划必须由 MCP 局部写入器执行，禁止交给 Skill 目录替换执行器。")
            }
            McpSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                // 不能无损映射到目标工具时保留完整预览，但强制转为普通授权无法放行的冲突行。
                operationType = if (compatibilityIssues.isEmpty()) decision.operationType else SyncOperationType.CONFLICT,
                state = if (compatibilityIssues.isEmpty()) decision.state else SyncState.CONFLICT,
                centralHash = context.centralHash,
                targetFileHash = targetFileHash,
                targetServerHash = targetHash,
                baselineHash = context.baseline?.centralHash,
                differences = differences,
                warnings = warnings,
            )
        }.getOrElse { error ->
            McpSyncPlanOperation(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactName = context.artifactName,
                targetTool = context.subscription.targetTool,
                targetPath = targetPath,
                activeVersionId = context.activeVersionId,
                operationType = SyncOperationType.CONFLICT,
                state = SyncState.CONFLICT,
                centralHash = context.centralHash,
                targetFileHash = null,
                targetServerHash = null,
                baselineHash = context.baseline?.centralHash,
                differences = emptyList(),
                warnings = listOf("无法解析 MCP 中央快照或目标配置：${error.message ?: "未知错误"}"),
            )
        }
    }

    companion object {
        /** 使用默认用户数据库创建 MCP 规划服务；构造过程不扫描或写入任何项目配置。 */
        fun createDefault(): McpSyncPlanningService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return McpSyncPlanningService(
                projectRepository = SqliteProjectRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
                subscriptionRepository = SqliteSyncSubscriptionRepository(database),
            )
        }
    }
}
