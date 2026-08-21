package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 项目订阅中央制品后允许出现的只读同步状态。
 *
 * 状态由中央 ACTIVE Hash、项目目标 Hash 和上次成功同步基线共同决定；它只描述风险，
 * 不会触发文件写入。后续真正执行同步时必须再次生成计划并复核状态，不能复用过期计划。
 */
enum class SyncState(val displayName: String) {
    /** 中央内容与项目目标内容完全一致。 */
    IN_SYNC("已同步"),

    /** 中央内容已变化且项目未相对基线变化，可以生成安全更新操作。 */
    OUTDATED("待更新"),

    /** 中央未变化，但项目目标相对同步基线被本地修改；Skill 可经逐项明确授权后恢复中央版本。 */
    LOCAL_MODIFIED("本地已修改"),

    /** 中央和项目相对同步基线都发生变化；Skill 可经逐项明确授权后以中央版本覆盖。 */
    CONFLICT("冲突"),

    /** 已订阅目标不存在，只读计划会建议创建，但不会立即写入。 */
    MISSING("目标缺失"),

    /** 项目中已有内容但没有同步基线，系统无法证明它可被中央版本覆盖。 */
    UNMANAGED("未受管"),
}

/**
 * 一条订阅在只读计划中的顶层操作类型。
 *
 * `CREATE` 和 `UPDATE` 仅是预览建议；真实执行仍必须经过用户确认和执行器二次校验。
 * `CONFLICT` 默认禁止执行；`UNMANAGED` 可由用户对具体订阅明确授权“接管并覆盖”，有可信基线的
 * Skill 本地修改或双边冲突可使用另一项逐条强制覆盖授权。两类授权不得互相借用，读取失败也不能
 * 降级为覆盖。
 */
enum class SyncOperationType {
    CREATE,
    UPDATE,
    /** 从项目删除一个已受管的模块；只能由专用删除计划和二次确认触发。 */
    DELETE,
    NO_CHANGE,
    CONFLICT,
}

/** 单个相对文件在中央快照与项目目标之间的内容差异。 */
enum class FileChangeType(val displayName: String) {
    /** 中央存在而项目不存在，未来同步需要新增。 */
    ADD("新增"),

    /** 两侧都存在但内容 Hash 不同，未来同步需要修改。 */
    MODIFY("修改"),

    /** 项目存在而中央不存在，执行计划会删除；最终“是否执行”确认默认接受该变化。 */
    DELETE("删除"),

    /** 两侧内容相同。默认计划不展示此类记录，枚举保留给诊断使用。 */
    UNCHANGED("不变"),
}

/**
 * 项目对中央 Skill 的持久化订阅关系。
 *
 * @property id 数据库稳定标识，不用于构造文件路径。
 * @property projectId 已登记项目 ID，不能为空。
 * @property artifactId 中央制品 ID；当前阶段只允许本地命名空间的 Skill。
 * @property targetTool 目标工具，决定 Skill 的标准落盘目录。
 * @property targetRelativePath 相对项目根目录的安全路径，统一使用 `/` 分隔且不得包含 `..`。
 * @property enabled 是否参与计划生成；当前 UI 删除订阅而不使用禁用状态，字段为后续保留。
 * @property createdAt 首次订阅时间，使用 UTC。
 * @property updatedAt 最近修改订阅时间，使用 UTC。
 */
data class ArtifactSubscription(
    val id: String,
    val projectId: String,
    val artifactId: String,
    val targetTool: ToolType,
    val targetRelativePath: String,
    val enabled: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/**
 * 最近一次成功同步留下的三方比较基线。
 *
 * 规划阶段只读取该模型；安全执行器仅在项目全部写入并校验成功后才更新基线。
 * 基线只有在实际写入、校验均成功后才能更新，失败任务不得覆盖旧基线。
 */
data class SyncBaseline(
    val subscriptionId: String,
    val artifactVersionId: String,
    val centralHash: String,
    val targetHash: String,
    val syncedAt: Instant,
)

/**
 * 中央快照与项目目标之间的一条文件级差异。
 *
 * @property relativePath 使用 `/` 的相对路径，不允许绝对路径或父目录跳转。
 * @property changeType 新增、修改或删除。
 * @property centralHash 中央文件 SHA-256；删除项为 `null`。
 * @property targetHash 项目文件 SHA-256；新增项为 `null`。
 */
data class FileDiff(
    val relativePath: String,
    val changeType: FileChangeType,
    val centralHash: String?,
    val targetHash: String?,
)

/**
 * 一个项目和中央制品在生成计划时需要的不可变上下文。
 *
 * 该对象由数据库联表查询生成，避免计划服务在不同连接中读取到互相不一致的订阅、ACTIVE Revision。
 */
data class SubscriptionPlanningContext(
    val subscription: ArtifactSubscription,
    val projectName: String,
    val projectRoot: Path,
    val artifactName: String,
    val artifactNamespace: ArtifactNamespace,
    val activeVersionId: String,
    val centralHash: String,
    val centralStoragePath: Path,
    val baseline: SyncBaseline?,
    /** 中央制品类型；默认 Skill 用于兼容既有测试夹具，仓储真实查询始终显式填充。 */
    val artifactType: ArtifactType = ArtifactType.SKILL,
)

/**
 * 单个订阅对应的只读同步操作。
 *
 * @property targetPath 已验证位于项目根目录内的绝对规范化路径。
 * @property activeVersionId 生成计划时采用的中央 ACTIVE Revision ID；执行前必须与数据库当前值一致。
 * @property targetHash 当前目标目录 Hash；目标不存在时为 `null`。
 * @property fileDiffs 只包含发生变化的文件，按相对路径排序。
 * @property warnings 需要用户在未来执行前确认的风险，例如删除额外文件或无基线冲突。
 */
data class SyncPlanOperation(
    val subscriptionId: String,
    val artifactId: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: Path,
    val activeVersionId: String,
    val operationType: SyncOperationType,
    val state: SyncState,
    val centralHash: String,
    val targetHash: String?,
    val baselineHash: String?,
    val fileDiffs: List<FileDiff>,
    val warnings: List<String>,
)

/**
 * 判断一条 Skill 计划是否为可由用户逐项强制覆盖的可证明受管冲突。
 *
 * `LOCAL_MODIFIED` 表示只有项目侧偏离可信基线，`CONFLICT` 表示中央与项目两侧都偏离基线；两者都
 * 可以在用户明确放弃项目修改时恢复为中央版本。`CONFLICT` 状态还承载中央目录未刷新、目标读取失败和
 * Diff 失败等不可覆盖错误，所以两种状态都必须同时具备真实目标 Hash、可信基线以及可展示的文件差异。
 * 该判断只定义授权候选，执行器仍会在写盘前重新规划、比对全部安全字段并校验项目路径；调用方不得
 * 用它跳过删除文件的独立确认。
 */
fun SyncPlanOperation.isEligibleConflictOverwrite(): Boolean =
    operationType == SyncOperationType.CONFLICT &&
        (state == SyncState.LOCAL_MODIFIED || state == SyncState.CONFLICT) &&
        targetHash != null &&
        baselineHash != null &&
        fileDiffs.isNotEmpty()

/**
 * 针对一个项目即时生成的不可变只读同步计划。
 *
 * 计划不落库、不执行文件操作，也不能作为授权凭证。后续同步执行器必须重新扫描并校验 Hash，
 * 防止用户预览后项目内容发生变化造成 TOCTOU（检查与使用时间差）问题。
 */
data class SyncPlan(
    val id: String,
    val projectId: String,
    val projectName: String,
    val createdAt: Instant,
    val operations: List<SyncPlanOperation>,
    val warnings: List<String>,
)

/**
 * 同步中心列表使用的订阅展示模型，附带项目名和中央制品名，避免 UI 自行拼接多张表。
 */
data class SubscriptionView(
    val subscription: ArtifactSubscription,
    val projectName: String,
    val artifactName: String,
    val activeCatalogRevision: Long,
    val activeContentHash: String,
)
