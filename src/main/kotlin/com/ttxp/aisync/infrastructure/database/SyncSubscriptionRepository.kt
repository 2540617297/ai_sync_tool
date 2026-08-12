package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ArtifactSubscription
import com.ttxp.aisync.domain.SubscriptionPlanningContext
import com.ttxp.aisync.domain.SubscriptionView
import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.ToolType

/**
 * 持久化“项目订阅中央 Skill”以及“成功同步基线”的仓储接口（基础设施层边界）。
 *
 * ## 在分层中的位置
 * - 实现类：[SqliteSyncSubscriptionRepository]
 * - 主要调用方：[com.ttxp.aisync.application.SyncPlanningService]、同步中心 UI
 *
 * ## 仓储只管什么 / 不管什么
 * - **管**：`artifact_subscription`、同步基线等 SQLite 元数据。
 * - **不管**：不读取、不写入微服务项目里的真实 Skill 目录；真正落盘属于未来“同步执行器”。
 *
 * ## 为什么计划要用 [loadPlanningContexts]
 * 生成只读 SyncPlan 时，订阅、项目根路径、中央 ACTIVE Hash、基线必须来自**同一次一致快照**。
 * 若 UI 分别查多张表再自己拼，可能读到中间态（例如刚导入新 Revision）。因此强制通过本方法联表读取。
 */
interface SyncSubscriptionRepository {
    /**
     * 新建或更新一个项目、中央制品、目标工具和物理目标路径的唯一订阅绑定。
     *
     * @param command 已完成路径安全校验的订阅命令。
     * @return 持久化后的订阅；重复调用保持同一订阅 ID，属于幂等操作。
     * @throws java.sql.SQLException 数据库约束或连接失败时抛出；不会修改目标项目。
     */
    fun upsertSubscription(command: UpsertSubscriptionCommand): ArtifactSubscription

    /**
     * 把一个逻辑订阅的物理目标绑定原子协调为给定路径集合。
     *
     * 已存在且仍需要的路径保留原订阅 ID 与同步基线；新增路径创建独立订阅；不再需要的路径删除并
     * 级联清理其基线。该方法只修改 SQLite，不读取或写入项目目录。
     *
     * @param command 已完成路径安全校验的目标集合；至少包含一条路径。
     * @return 按 [ReconcileSubscriptionTargetsCommand.targetRelativePaths] 顺序返回的全部目标绑定。
     */
    fun reconcileSubscriptionTargets(command: ReconcileSubscriptionTargetsCommand): List<ArtifactSubscription>

    /**
     * 删除指定组合的订阅及其级联同步基线。
     *
     * 订阅不存在时安静返回，保证 UI 取消操作可重复执行。
     */
    fun removeSubscription(projectId: String, artifactId: String, targetTool: ToolType)

    /**
     * 按执行前快照中的稳定 ID 删除一条订阅和级联基线。
     *
     * 与三字段删除相比，本方法不会误删计划生成后重新创建的同键订阅；返回 false 表示计划已经过期，
     * 调用方必须恢复文件事务或要求用户重新预览。
     */
    fun removeSubscriptionById(subscriptionId: String): Boolean

    /** 返回带项目名、制品名和 ACTIVE Revision 摘要的全部订阅。 */
    fun listSubscriptionViews(): List<SubscriptionView>

    /**
     * 加载计划上下文。
     *
     * @param projectId 指定项目时只返回该项目；为 `null` 时返回全部启用订阅。
     * @return 仅包含已有 ACTIVE Revision 的订阅，按项目名和制品名稳定排序。
     */
    fun loadPlanningContexts(projectId: String? = null): List<SubscriptionPlanningContext>

    /**
     * 保存最近一次成功同步基线。
     *
     * 当前只读阶段不会调用该方法；它为后续事务执行器和三方判断测试提供明确入口。
     * 调用方必须确保实际写入和校验已经全部成功。
     */
    fun saveBaseline(baseline: SyncBaseline)

    /**
     * 在一个数据库事务中保存同一项目全部成功同步基线。
     *
     * 空列表不执行写入。任意一条失败时全部回滚，避免项目文件已按项目级事务恢复后，数据库却
     * 只保留部分新基线。调用方仍必须先完成所有目标的写入与 Hash 校验。
     */
    fun saveBaselines(baselines: List<SyncBaseline>)
}

/**
 * 创建订阅所需的已验证参数。
 *
 * @property targetRelativePath 使用 `/` 分隔的项目相对路径，不可为空、不可为绝对路径或包含 `..`。
 */
data class UpsertSubscriptionCommand(
    val projectId: String,
    val artifactId: String,
    val targetTool: ToolType,
    val targetRelativePath: String,
)

/**
 * 原子协调一个逻辑订阅下多条物理目标绑定的命令。
 *
 * @property projectId 已登记项目 ID。
 * @property artifactId 中央制品 ID。
 * @property targetTool 目标工具；当前仅 Codex Skill 会传入两条路径。
 * @property targetRelativePaths 期望保留的安全相对路径，顺序用于确定设置主目标，不能为空。
 */
data class ReconcileSubscriptionTargetsCommand(
    val projectId: String,
    val artifactId: String,
    val targetTool: ToolType,
    val targetRelativePaths: List<String>,
)
