package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DeploymentStatusItem
import com.ttxp.aisync.domain.DeploymentStatusSnapshot
import com.ttxp.aisync.domain.McpSyncPlanOperation
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteSyncSubscriptionRepository
import com.ttxp.aisync.infrastructure.database.SyncSubscriptionRepository
import java.time.Instant

/**
 * 聚合 Skill、MCP、Rule 三套只读规划器，向制品库和设置页提供统一部署状态。
 *
 * 本服务刻意不实现自己的 Hash 判定：目录 Skill、共享 MCP Server 和受管 Rule 区块使用不同协议，
 * 只有各自规划器了解正确的目标单元。服务只按稳定订阅 ID 合并规划结果、中央 Revision 与同步基线，
 * 因而不会把“已订阅”误报为“已部署”，也不会拿整个 AGENTS.md 的 Hash 判断单条 Rule。
 *
 * 查询会读取项目目标文件但绝不写入。快照可能在生成后立即过期，所以所有同步入口仍必须跳转同步
 * 中心重新规划；本服务没有任何执行方法。
 */
class DeploymentStatusService(
    private val skillPlanningService: SyncPlanningService,
    private val mcpPlanningService: McpSyncPlanningService,
    private val rulePlanningService: RuleSyncPlanningService,
    private val subscriptionRepository: SyncSubscriptionRepository,
    private val centralArtifactRepository: CentralArtifactRepository,
    private val now: () -> Instant = Instant::now,
) {
    /** 检查全部启用订阅；单一协议失败不会阻止其它类型返回状态。 */
    fun inspectAll(): DeploymentStatusSnapshot = inspect(
        subscriptionRepository.loadPlanningContexts(),
    )

    /**
     * 只检查一个中央制品的启用订阅，供制品详情惰性加载部署页签。
     *
     * @param artifactType 中央制品类型，决定调用哪一套只读规划协议。
     * @param artifactId 中央制品稳定 ID；没有启用订阅时返回空列表而不是抛错。
     */
    fun inspectArtifact(artifactType: ArtifactType, artifactId: String): DeploymentStatusSnapshot = inspect(
        subscriptionRepository.loadPlanningContexts().filter { context ->
            context.artifactType == artifactType && context.subscription.artifactId == artifactId
        },
    )

    /** 为已经从同一仓储快照取出的上下文生成状态并合并 Revision。 */
    private fun inspect(contexts: List<SubscriptionPlanningContext>): DeploymentStatusSnapshot {
        if (contexts.isEmpty()) return DeploymentStatusSnapshot(emptyList(), now())

        val operations = linkedMapOf<String, CommonOperation>()
        val protocolErrors = linkedMapOf<ArtifactType, String>()
        ArtifactType.entries.forEach { type ->
            val subscriptionIds = contexts.asSequence()
                .filter { it.artifactType == type }
                .map { it.subscription.id }
                .toSet()
            if (subscriptionIds.isEmpty()) return@forEach

            runCatching {
                when (type) {
                    ArtifactType.SKILL -> skillPlanningService.buildPlans(subscriptionIds)
                        .flatMap { it.operations }
                        .map { operation -> operation.toCommon() }
                    ArtifactType.MCP -> mcpPlanningService.buildPlans(subscriptionIds)
                        .flatMap { it.operations }
                        .map { operation -> operation.toCommon() }
                    ArtifactType.RULE -> rulePlanningService.buildPlans(subscriptionIds)
                        .flatMap { it.operations }
                        .map { operation -> operation.toCommon() }
                }
            }.onSuccess { inspected ->
                inspected.forEach { operation -> operations[operation.subscriptionId] = operation }
            }.onFailure { error ->
                // 规划器异常消息已经按各协议脱敏；这里仍限制长度，避免损坏配置造成诊断页面无界文本。
                protocolErrors[type] = error.message?.take(MAX_SAFE_ERROR_LENGTH)
                    ?: "${type.displayName} 部署状态检查失败"
            }
        }

        val revisionsByArtifact = contexts.map { it.subscription.artifactId }.distinct().associateWith { artifactId ->
            centralArtifactRepository.listRevisions(artifactId).associateBy { it.id }
        }
        val items = contexts.map { context ->
            val operation = operations[context.subscription.id]
            val typeError = protocolErrors[context.artifactType]
            val missingOperationError = if (operation == null && typeError == null) {
                "规划结果未包含该订阅，请刷新项目和制品状态后重试。"
            } else {
                null
            }
            val revisions = revisionsByArtifact.getValue(context.subscription.artifactId)
            DeploymentStatusItem(
                subscriptionId = context.subscription.id,
                artifactId = context.subscription.artifactId,
                artifactType = context.artifactType,
                artifactName = context.artifactName,
                projectId = context.subscription.projectId,
                projectName = context.projectName,
                targetTool = context.subscription.targetTool,
                targetPath = operation?.targetPath
                    ?: context.projectRoot.resolve(context.subscription.targetRelativePath).normalize(),
                centralCatalogRevision = revisions[context.activeVersionId]?.catalogRevision ?: 0L,
                centralVersionId = context.activeVersionId,
                deployedCatalogRevision = context.baseline?.artifactVersionId?.let { revisions[it]?.catalogRevision },
                state = operation?.state,
                operationType = operation?.operationType,
                lastSyncedAt = context.baseline?.syncedAt,
                warnings = operation?.warnings.orEmpty(),
                inspectionError = typeError ?: missingOperationError,
            )
        }.sortedWith(
            compareBy<DeploymentStatusItem> { it.projectName.lowercase() }
                .thenBy { it.artifactType.ordinal }
                .thenBy { it.artifactName.lowercase() }
                .thenBy { it.targetTool.ordinal },
        )
        return DeploymentStatusSnapshot(
            items = items,
            generatedAt = now(),
            errors = protocolErrors.map { (type, message) -> "${type.displayName}：$message" },
        )
    }

    /** 三套计划操作投影到部署页面真正需要的公共字段，避免 UI 依赖协议专属模型。 */
    private data class CommonOperation(
        val subscriptionId: String,
        val targetPath: java.nio.file.Path,
        val state: com.ttxp.aisync.domain.SyncState,
        val operationType: com.ttxp.aisync.domain.SyncOperationType,
        val warnings: List<String>,
    )

    private fun SyncPlanOperation.toCommon() = CommonOperation(
        subscriptionId,
        targetPath,
        state,
        operationType,
        warnings,
    )

    private fun McpSyncPlanOperation.toCommon() = CommonOperation(
        subscriptionId,
        targetPath,
        state,
        operationType,
        warnings,
    )

    private fun RuleSyncPlanOperation.toCommon() = CommonOperation(
        subscriptionId,
        targetPath,
        state,
        operationType,
        warnings + compatibility.warnings,
    )

    companion object {
        private const val MAX_SAFE_ERROR_LENGTH = 500

        /**
         * 使用当前用户数据库构造统一状态服务。
         *
         * 三个规划器由应用根传入并与同步中心复用；仓储连接按方法短连接读取，不持有 JDBC Connection。
         */
        fun createDefault(
            skillPlanningService: SyncPlanningService,
            mcpPlanningService: McpSyncPlanningService,
            rulePlanningService: RuleSyncPlanningService,
        ): DeploymentStatusService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return DeploymentStatusService(
                skillPlanningService = skillPlanningService,
                mcpPlanningService = mcpPlanningService,
                rulePlanningService = rulePlanningService,
                subscriptionRepository = SqliteSyncSubscriptionRepository(database),
                centralArtifactRepository = SqliteCentralArtifactRepository(database),
            )
        }
    }
}
