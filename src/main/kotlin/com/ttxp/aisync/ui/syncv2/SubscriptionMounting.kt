package com.ttxp.aisync.ui.syncv2

import com.ttxp.aisync.application.McpSyncPlanningService
import com.ttxp.aisync.application.RuleSyncPlanningService
import com.ttxp.aisync.application.SyncPlanningService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ToolType

/**
 * 一次拖拽计划准备中新创建的可撤销订阅。
 *
 * 该记录只存在于内存，不落库；它用于在后续规划失败时精确撤销本次调用新建的订阅，避免误删调用前
 * 已存在的长期订阅。
 */
private data class CreatedDragSubscription(
    val projectId: String,
    val artifactId: String,
    val artifactType: ArtifactType,
    val tool: ToolType,
)

/** 查询现有订阅时使用的稳定组合键。 */
private data class DragSubscriptionKey(
    val projectId: String,
    val artifactId: String,
    val tool: ToolType,
)

/**
 * 把用户在挂载弹窗中选择的中央制品转换为持久订阅。
 *
 * 本函数只调用三类规划服务的 `subscribe`，不会生成计划或写项目文件。每条订阅仍由对应服务校验
 * 目标路径与 Rule 兼容性；任何异常立即向上传递。由于当前仓储没有跨类型事务，调用方必须在异常后
 * 刷新快照并如实提示可能已经成功的前序订阅，不能声称整批原子回滚。
 *
 * @param project 目标项目。
 * @param artifacts 用户明确选择的 ACTIVE 中央制品。
 * @param tools 用户明确选择的目标工具集合，不能为空。
 * @param skillPlanningService Skill 订阅服务。
 * @param mcpPlanningService MCP 订阅服务。
 * @param rulePlanningService Rule 订阅与兼容性服务。
 * @return 按中央制品 ID 分组的订阅 ID；重复挂载由仓储复用既有订阅。
 */
internal fun mountSubscriptions(
    project: RegisteredProject,
    artifacts: List<SyncCenterArtifactItem>,
    tools: Set<ToolType>,
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
): Map<String, Set<String>> {
    require(artifacts.isNotEmpty()) { "至少选择一个中央制品" }
    require(tools.isNotEmpty()) { "至少选择一个目标工具" }
    return buildMap<String, MutableSet<String>> {
        artifacts.sortedWith(
            compareBy<SyncCenterArtifactItem> { artifact -> artifact.type.ordinal }
                .thenBy { artifact -> artifact.name.lowercase() },
        ).forEach { artifact ->
            tools.sortedBy(ToolType::ordinal).forEach { tool ->
                val subscription = when (artifact.type) {
                    ArtifactType.SKILL -> skillPlanningService.subscribe(project.id, artifact.id, tool)
                    ArtifactType.MCP -> mcpPlanningService.subscribe(project.id, artifact.id, tool)
                    ArtifactType.RULE -> rulePlanningService.subscribe(project.id, artifact.id, tool)
                }
                getOrPut(artifact.id) { linkedSetOf() }.add(subscription.id)
            }
        }
    }.mapValues { (_, ids) -> ids.toSet() }
}

/**
 * 为拖拽草稿准备生成计划所需的精确订阅 ID。
 *
 * 拖入阶段不会调用本函数。只有用户点击“生成同步计划”后，才会先读取三类实时订阅：已有组合直接
 * 复用；缺失组合调用对应规划服务创建临时订阅，并把工具记录到 [DragAssignment.provisionalTools]。
 * 如果任一工具创建失败，会尽力撤销本次调用已经创建的全部临时订阅，再把原始异常向上传递。
 *
 * @param assignments 当前拖拽草稿；每条必须至少选择一个目标工具。
 * @param skillPlanningService Skill 订阅服务。
 * @param mcpPlanningService MCP 订阅服务。
 * @param rulePlanningService Rule 订阅与兼容性服务。
 * @return 已补齐“工具 → 订阅 ID”的新分配列表；输入列表不会被原地修改。
 * @throws IllegalStateException 目标工具为空、订阅校验失败或补偿撤销失败时抛出。
 */
internal fun stageDragSubscriptions(
    assignments: List<DragAssignment>,
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
): List<DragAssignment> {
    require(assignments.isNotEmpty()) { "拖拽编排为空" }
    val existingByKey = buildMap {
        listOf(
            ArtifactType.SKILL to skillPlanningService.listSubscriptions(),
            ArtifactType.MCP to mcpPlanningService.listSubscriptions(),
            ArtifactType.RULE to rulePlanningService.listSubscriptions(),
        ).forEach { (type, views) ->
            views.filter { view -> view.subscription.enabled }.forEach { view ->
                put(
                    type to DragSubscriptionKey(
                        projectId = view.subscription.projectId,
                        artifactId = view.subscription.artifactId,
                        tool = view.subscription.targetTool,
                    ),
                    view.subscription.id,
                )
            }
        }
    }
    val created = mutableListOf<CreatedDragSubscription>()
    return try {
        assignments.map { assignment ->
            require(assignment.targetTools.isNotEmpty()) {
                "${assignment.artifact.name} 尚未选择目标工具"
            }
            val idsByTool = assignment.subscriptionIdsByTool.toMutableMap()
            val provisionalTools = assignment.provisionalTools.toMutableSet()
            assignment.targetTools.sortedBy(ToolType::ordinal).forEach { tool ->
                if (tool in idsByTool) return@forEach
                val key = assignment.artifact.type to DragSubscriptionKey(
                    projectId = assignment.projectId,
                    artifactId = assignment.artifact.id,
                    tool = tool,
                )
                val existingId = existingByKey[key]
                if (existingId != null) {
                    // 实时查询优先于页面快照；这样即使其它入口刚建立订阅，也只会复用而不会误标为临时。
                    idsByTool[tool] = existingId
                } else {
                    val subscription = subscribeByType(
                        projectId = assignment.projectId,
                        artifact = assignment.artifact,
                        tool = tool,
                        skillPlanningService = skillPlanningService,
                        mcpPlanningService = mcpPlanningService,
                        rulePlanningService = rulePlanningService,
                    )
                    idsByTool[tool] = subscription.id
                    provisionalTools += tool
                    created += CreatedDragSubscription(
                        projectId = assignment.projectId,
                        artifactId = assignment.artifact.id,
                        artifactType = assignment.artifact.type,
                        tool = tool,
                    )
                }
            }
            assignment.copy(
                subscriptionIdsByTool = idsByTool,
                provisionalTools = provisionalTools,
            )
        }
    } catch (error: Throwable) {
        val rollbackError = runCatching {
            removeCreatedDragSubscriptions(
                created = created,
                skillPlanningService = skillPlanningService,
                mcpPlanningService = mcpPlanningService,
                rulePlanningService = rulePlanningService,
            )
        }.exceptionOrNull()
        rollbackError?.let(error::addSuppressed)
        throw error
    }
}

/**
 * 撤销用户丢弃草稿时尚未通过同步确认的临时订阅。
 *
 * 仅遍历 [DragAssignment.provisionalTools]，因此拖拽前已经存在、生成计划时实时发现或来自其它入口的
 * 长期订阅不会被删除。取消订阅只修改数据库元数据和基线，不删除项目中的任何 Skill/MCP/Rule 文件。
 *
 * @param assignments 即将从拖拽编排中移除的分配。
 * @throws IllegalStateException 任一撤销失败时抛出；函数仍会继续尝试撤销其余临时订阅。
 */
internal fun discardProvisionalDragSubscriptions(
    assignments: List<DragAssignment>,
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
) {
    val created = assignments.flatMap { assignment ->
        assignment.provisionalTools.map { tool ->
            CreatedDragSubscription(
                projectId = assignment.projectId,
                artifactId = assignment.artifact.id,
                artifactType = assignment.artifact.type,
                tool = tool,
            )
        }
    }.distinct()
    removeCreatedDragSubscriptions(
        created = created,
        skillPlanningService = skillPlanningService,
        mcpPlanningService = mcpPlanningService,
        rulePlanningService = rulePlanningService,
    )
}

/** 按制品类型路由订阅创建；返回值中的 ID 是后续规划与执行前复核的唯一范围边界。 */
private fun subscribeByType(
    projectId: String,
    artifact: SyncCenterArtifactItem,
    tool: ToolType,
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
) = when (artifact.type) {
    ArtifactType.SKILL -> skillPlanningService.subscribe(projectId, artifact.id, tool)
    ArtifactType.MCP -> mcpPlanningService.subscribe(projectId, artifact.id, tool)
    ArtifactType.RULE -> rulePlanningService.subscribe(projectId, artifact.id, tool)
}

/**
 * 尽力删除一组已知由当前拖拽草稿创建的订阅。
 *
 * 删除过程中不会因首个失败而跳过后续项；全部尝试完成后再抛出汇总异常，降低跨类型部分残留概率。
 */
private fun removeCreatedDragSubscriptions(
    created: List<CreatedDragSubscription>,
    skillPlanningService: SyncPlanningService,
    mcpPlanningService: McpSyncPlanningService,
    rulePlanningService: RuleSyncPlanningService,
) {
    val failures = mutableListOf<Throwable>()
    created.asReversed().forEach { item ->
        runCatching {
            when (item.artifactType) {
                ArtifactType.SKILL -> skillPlanningService.unsubscribe(item.projectId, item.artifactId, item.tool)
                ArtifactType.MCP -> mcpPlanningService.unsubscribe(item.projectId, item.artifactId, item.tool)
                ArtifactType.RULE -> rulePlanningService.unsubscribe(item.projectId, item.artifactId, item.tool)
            }
        }.exceptionOrNull()?.let(failures::add)
    }
    if (failures.isNotEmpty()) {
        val error = IllegalStateException("部分拖拽临时订阅撤销失败，请刷新订阅管理核对实际状态。")
        failures.forEach(error::addSuppressed)
        throw error
    }
}
