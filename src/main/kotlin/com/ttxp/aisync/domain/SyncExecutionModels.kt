package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 一次项目级同步作业的持久化状态。
 *
 * 作业以项目为事务边界：其中任意操作失败时，执行器会按相反顺序恢复本作业已经替换的目标。
 * `RECOVERY_REQUIRED` 表示自动恢复也失败，必须保留 staging、rollback 和备份路径供人工处理。
 */
enum class SyncJobStatus(val displayName: String) {
    PREPARING("准备中"),
    APPLYING("执行中"),
    SUCCEEDED("成功"),
    FAILED("失败"),
    ROLLING_BACK("回滚中"),
    ROLLED_BACK("已回滚"),
    /** 用户从操作日志主动撤销一条已成功作业，文件和同步基线正在恢复到执行前快照。 */
    REVERTING("撤销中"),
    /** 用户主动撤销已完成；区别于执行失败触发的自动 [ROLLED_BACK]。 */
    REVERTED("已撤销"),
    RECOVERY_REQUIRED("需要人工恢复"),
}

/**
 * 单条目录替换操作的细粒度日志状态。
 *
 * 状态在每个有破坏风险的文件系统动作前后落库。应用异常退出后，可根据最后状态和已记录路径
 * 判断目标仍是旧版本、新版本，还是已经被移动到 rollback 目录。
 */
enum class SyncExecutionStage {
    PREPARING,
    BACKED_UP,
    STAGING_READY,
    TARGET_MOVED,
    NEW_TARGET_INSTALLED,
    /** 受管 Rule 的旧 manifest 已移到同父 rollback，新 manifest 尚未安装。 */
    MANIFEST_MOVED,
    /** 受管 Rule 的新 manifest 已安装，双文件写后校验尚未完成。 */
    MANIFEST_INSTALLED,
    VERIFIED,
    /** 目标工具自身的只读 MCP 列表已经确认 Server 可见，下一步才允许提交基线。 */
    TOOL_VALIDATED,
    SUCCEEDED,
    ROLLING_BACK,
    ROLLED_BACK,
    /** 已成功操作正在按持久化 before 备份恢复。 */
    REVERTING,
    /** 历史操作已恢复到执行前文件与基线。 */
    REVERTED,
    FAILED,
    RECOVERY_REQUIRED,
    SKIPPED,
}

/**
 * 供同步中心展示的一次项目执行摘要。
 *
 * @property id 全局唯一作业 ID，同时用于备份目录分区。
 * @property batchId 用户一次确认执行产生的操作批次 ID；多个项目级作业可以共享该值，但项目安全事务、
 * 回滚和恢复仍严格使用各自 [id]。旧日志迁移时以作业 ID 回填，避免猜测合并历史操作。
 * @property planId 用户确认执行的预览计划 ID，仅用于审计，不能替代二次校验。
 * @property errorMessage 失败原因；成功或仍执行中时为 `null`。
 */
data class SyncJob(
    val id: String,
    val batchId: String = id,
    val projectId: String,
    val projectName: String,
    val planId: String,
    val status: SyncJobStatus,
    val createdAt: Instant,
    val completedAt: Instant?,
    val errorMessage: String?,
    /** 作业受管制品类型；恢复器必须按此字段领取任务，禁止跨协议处理目标。 */
    val artifactType: ArtifactType = ArtifactType.SKILL,
)

/**
 * 单条同步操作的审计与恢复信息。
 *
 * @property expectedTargetHash 预览时目标 Hash；CREATE 时为 `null`，表示执行前目标仍必须不存在。
 * @property backupPath 持久化备份路径；目标原本不存在时为 `null`。
 * @property rollbackPath 与目标同父目录的临时旧版本路径，用于同盘原子恢复。
 * @property stagingPath 与目标同父目录的待安装目录，用于避免逐文件覆盖造成半成品。
 */
data class SyncExecutionRecord(
    val id: String,
    val jobId: String,
    val subscriptionId: String,
    val artifactName: String,
    val activeVersionId: String,
    val operationType: SyncOperationType,
    val targetPath: Path,
    val expectedCentralHash: String,
    val expectedTargetHash: String?,
    val stage: SyncExecutionStage,
    val backupPath: Path?,
    val rollbackPath: Path?,
    val stagingPath: Path?,
    val actualTargetHash: String?,
    val errorMessage: String?,
    /** MCP 为预览时共享文件 Hash；Rule 为目标格式期望安装 Hash；Skill 为 null。 */
    val expectedContainerHash: String? = null,
    /** MCP 为安装后共享文件 Hash；Rule 为安装后目标文件 Hash；Skill 为 null。 */
    val actualContainerHash: String? = null,
    /** Rule 目标管理协议；旧作业和其它制品默认仍按独立文件恢复。 */
    val ruleManagementMode: RuleTargetManagementMode = RuleTargetManagementMode.INDEPENDENT_FILE,
    /** Rule 期望安装的目标单元 Hash；受管模式为单区块 Hash，独立模式为完整文件 Hash。 */
    val desiredTargetHash: String? = null,
    /** 受管模式执行前共享入口文件完整 Hash；文件不存在时为 null。 */
    val expectedPreviousContainerHash: String? = null,
    /** 受管模式固定项目 manifest 路径；独立文件模式为 null。 */
    val manifestPath: Path? = null,
    /** 受管模式执行前 manifest Hash；文件不存在时为 null。 */
    val expectedManifestHash: String? = null,
    /** 受管模式期望安装的 manifest Hash。 */
    val desiredManifestHash: String? = null,
    /** 受管模式实际安装并复核后的 manifest Hash。 */
    val actualManifestHash: String? = null,
    /** manifest 同父目录的临时旧版本，用于中断恢复时清理或恢复。 */
    val manifestRollbackPath: Path? = null,
    /** manifest 同父目录的待安装文件，用于中断恢复时清理。 */
    val manifestStagingPath: Path? = null,
    /** 作业是否在执行前完整快照了同步基线；证据缺失时禁止历史回滚。 */
    val rollbackMetadataCaptured: Boolean = false,
    /** 执行前基线的中央 Revision；null 且 [rollbackMetadataCaptured] 为 true 表示当时没有基线。 */
    val previousBaselineVersionId: String? = null,
    /** 执行前基线的中央 Hash；与其它 previousBaseline 字段必须全有或全无。 */
    val previousBaselineCentralHash: String? = null,
    /** 执行前基线的目标 Hash。 */
    val previousBaselineTargetHash: String? = null,
    /** 执行前基线时间；历史回滚后原样恢复，不伪造为当前时间。 */
    val previousBaselineSyncedAt: Instant? = null,
    /** MCP 每一步 Server 写入完成后的共享文件 Hash；其它类型允许为空。 */
    val installedContainerHash: String? = null,
)

/**
 * 用户从操作日志撤销一次同步批次后的安全摘要。
 *
 * 批次仍以项目作业为恢复事务边界；多个项目依次撤销，失败时返回异常并保留已经完成的前序项目，
 * 与原批量同步“前序成功不反向扩大事务”规则一致。
 */
data class OperationRollbackResult(
    val batchId: String,
    val revertedJobIds: List<String>,
)

/**
 * 执行一个已确认计划后的返回值。
 *
 * `success=false` 不一定意味着目标损坏：正常失败通常会回滚并返回 `ROLLED_BACK`；只有
 * `RECOVERY_REQUIRED` 才表示自动恢复无法证明目标已回到旧 Hash。
 */
data class SyncExecutionResult(
    val job: SyncJob,
    val records: List<SyncExecutionRecord>,
) {
    /** 只有作业最终状态为成功时才返回 `true`。 */
    val success: Boolean get() = job.status == SyncJobStatus.SUCCEEDED
}

/**
 * 用户在执行确认窗口作出的高风险授权。
 *
 * 授权只存在于当前内存调用，不持久化为以后可复用的“永久放行”。两类覆盖都精确到订阅 ID，
 * 而目标 Hash、中央 Hash 和 Revision 仍由对应 SyncPlan 固定并在 move 前二次校验，因此用户确认后
 * 目标再次变化时依然会以过期计划失败。受管 Skill 的本地修改和双边冲突覆盖只对 Skill 目录替换
 * 协议开放；MCP 与 Rule 共享容器仍必须保留各自更严格的局部合并安全门。
 *
 * @property confirmDeletes 最终“是否执行”确认是否同时接受删除目标中中央快照不存在的文件；当前
 * 产品 UI 在用户确认整份计划后默认传 true，字段继续作为非 UI 调用方和执行器的安全边界。
 * @property unmanagedOverwriteSubscriptionIds 允许“接管并覆盖”的 UNMANAGED 订阅 ID；不能用于
 * LOCAL_MODIFIED、双边 CONFLICT 或读取失败操作。
 * @property conflictOverwriteSubscriptionIds 用户在具体 Skill 行明确选择“强制使用中央版本”后允许
 * 覆盖的 LOCAL_MODIFIED 或双边 CONFLICT 订阅 ID；执行器会拒绝读取失败、中央未刷新、Diff 不可证明
 * 以及其它状态。
 */
data class SyncExecutionApproval(
    val confirmDeletes: Boolean = false,
    val unmanagedOverwriteSubscriptionIds: Set<String> = emptySet(),
    val conflictOverwriteSubscriptionIds: Set<String> = emptySet(),
)

/**
 * 按用户预览顺序执行多项目计划后的批量结果。
 *
 * 批量执行不提供跨项目文件系统事务：前序项目成功后立即保留结果；首个失败项目完成自身回滚，
 * 后续计划不启动并进入 [skippedPlans]。这样既不会因单项目故障扩大写入范围，也不会撤销已经
 * 经过完整校验和基线提交的独立项目。
 *
 * @property results 已实际启动的项目结果，顺序与输入计划一致，最多包含一个失败结果。
 * @property skippedPlans 首个失败项目之后未启动的计划；全部成功时为空。
 */
data class BatchSyncExecutionResult(
    val results: List<SyncExecutionResult>,
    val skippedPlans: List<SyncPlan>,
) {
    /** 全部输入项目都启动并成功时为 `true`；空批次视为成功的幂等空操作。 */
    val success: Boolean get() = skippedPlans.isEmpty() && results.all(SyncExecutionResult::success)

    /** 返回本批次首个且唯一的失败结果；全部成功时为 `null`。 */
    val failedResult: SyncExecutionResult? get() = results.firstOrNull { !it.success }
}
