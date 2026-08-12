package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 中央制品所属的命名空间，决定该制品的“归属方”和治理规则来源。
 *
 * 命名空间不是简单的展示分类，而是唯一约束（见 `V1__initial_schema.sql` 中
 * `UNIQUE (namespace, type, normalized_name)`）的一部分：同名同类型的制品在 [COMPANY] 与
 * [LOCAL] 下可以分别独立存在，互不冲突。当前界面（[com.ttxp.aisync.ui.artifacts.ArtifactLibraryScreen]）
 * 只管理 [LOCAL] 命名空间下的制品；[COMPANY] 为后续接入公司级统一制品源预留。
 *
 * @property displayName 在界面上展示给用户的中文名称。
 */
enum class ArtifactNamespace(val displayName: String) {
    /** 由公司级统一渠道分发的制品；当前版本尚未实现读取或写入逻辑。 */
    COMPANY("公司"),

    /** 由当前用户在本机通过“导入 Skill”等操作创建的制品，是当前唯一可管理的命名空间。 */
    LOCAL("本地"),
}

/**
 * Revision 生命周期；同一制品在任意时刻最多只能有一个生效版本。
 *
 * [displayName] 专用于界面展示；枚举名称继续作为稳定数据库值，避免中文文案调整破坏历史数据。
 */
enum class RevisionStatus(val displayName: String) {
    /** 已发现或创建、等待用户确认生效的候选版本。 */
    CANDIDATE("候选"),

    /** 当前被订阅和同步计划采用的唯一生效版本。 */
    ACTIVE("生效中"),

    /** 曾经生效但被用户主动取消；内容仍保留，可再次激活。 */
    INACTIVE("已停用"),

    /** 曾经生效，但后来被另一个 Revision 替代的历史版本。 */
    SUPERSEDED("已被替代"),
}

/**
 * 同名 Skill 在多个项目中的副本是否内容一致；用于制品库页面的“归集”视图着色和排序。
 *
 * 该状态由 [SkillComparisonGroup.distinctHashes] 的数量派生，本身不是持久化字段，
 * 只是界面判断“是否需要用户人工比较差异”的只读派生值。
 *
 * @property displayName 界面展示文案。
 */
enum class SkillComparisonState(val displayName: String) {
    /** 分组内全部副本的内容 Hash 完全相同，可以直接选任意一个导入中央库。 */
    IDENTICAL("内容一致"),

    /** 分组内至少存在两个不同的内容 Hash，需要用户通过差异对比（Diff）选择要采用的版本。 */
    VARIANTS("存在变体"),
}

/**
 * 在某个项目的某个 AI 工具目录下，实际扫描到的一个 Skill 副本快照。
 *
 * 该模型只读，来源是项目扫描缓存（`discovered_artifact_cache` 表），不代表已经进入中央库；
 * 是否已被采纳为中央生效版本需要通过 [SkillCentralMatchPolicy] 一类的匹配逻辑单独判断。
 *
 * @property projectId 该副本所属的已登记项目 ID，对应 [RegisteredProject.id]。
 * @property projectName 项目显示名称，仅用于界面展示，不参与身份识别。
 * @property name 从 frontmatter 或路径推导出的 Skill 原始名称（未归一化）。
 * @property tool 识别出该副本的 AI 工具（Codex / Cursor / Claude）。
 * @property path 该副本在项目目录下的绝对规范化路径。
 * @property checksum 副本内容的 SHA-256（小写十六进制），用于跨项目比较是否为同一版本。
 */
data class SkillOccurrence(
    val projectId: String,
    val projectName: String,
    val name: String,
    val tool: ToolType,
    val path: Path,
    val checksum: String,
    /**
     * 扫描缓存中的安全元数据。增强识别 Skill 使用它携带版本化依赖清单和根目录 Hash；普通扫描
     * Skill 为空。值只包含项目相对路径、角色、Hash 和目标映射，不包含文件正文或密钥明文。
     */
    val metadata: Map<String, String> = emptyMap(),
    /** 来源项目规范化根路径；旧测试/调用方可为空，只有外部依赖物化时强制要求。 */
    val projectRoot: Path? = null,
)

/**
 * 扫描缓存中的任意类型制品副本，用于中央服务按类型继续解析。
 *
 * @property projectId 来源项目 ID。
 * @property projectName 来源项目展示名。
 * @property name 扫描阶段识别的制品名。
 * @property type 制品类型。
 * @property tool 源工具。
 * @property path 原始文件或目录路径。
 * @property checksum 扫描时的完整文件/目录 Hash，导入前必须实时复核。
 */
data class ArtifactOccurrence(
    val projectId: String,
    val projectName: String,
    val name: String,
    val type: ArtifactType,
    val tool: ToolType,
    val path: Path,
    val checksum: String,
)

/**
 * 按“归一化名称”把不同项目中的同名 Skill 副本聚合到一起，便于用户集中查看和比较。
 *
 * 归一化名称通常是去除大小写、空白等差异后的名称标识，保证同一个 Skill 即使在不同项目中
 * 文件名大小写略有差异，也能被识别为同一分组。
 *
 * @property normalizedName 用于分组和去重的归一化名称，作为该分组的唯一标识。
 * @property displayName 展示给用户的名称（通常取任意一个副本的原始 [SkillOccurrence.name]）。
 * @property occurrences 该分组下全部项目副本，按项目/工具/路径等规则排序。
 * @property distinctHashes 该分组内出现过的所有不同内容 Hash 集合；大小直接决定 [state]。
 */
data class SkillComparisonGroup(
    val normalizedName: String,
    val displayName: String,
    val occurrences: List<SkillOccurrence>,
    val distinctHashes: Set<String>,
) {
    /**
     * 派生属性：当 [distinctHashes] 只有 0 或 1 个值时视为“内容一致”，否则为“存在变体”。
     * 使用 `val` 而不是持久化字段，是因为该状态完全可以由 [distinctHashes] 实时计算得出，
     * 不需要单独存储，避免出现两处数据不一致的风险。
     */
    val state: SkillComparisonState =
        if (distinctHashes.size <= 1) SkillComparisonState.IDENTICAL else SkillComparisonState.VARIANTS
}

/**
 * 已经写入中央制品库（`artifact` 表）的一个制品条目。
 *
 * 一个 [CentralArtifact] 可以拥有多个历史版本（见 [ArtifactRevision]），但任意时刻最多只有
 * 一个生效版本，由 [activeVersionId] 指向。该模型本身不包含制品的文本内容：Skill 当前正文
 * 位于 [workingPath]，历史证明位于 [ArtifactRevision.storagePath]；MCP、Rule 当前正文仍直接
 * 读取 ACTIVE Revision 快照。数据库只保存索引和元数据。
 *
 * @property id 制品的稳定唯一标识（数据库主键）。
 * @property namespace 所属命名空间，见 [ArtifactNamespace]。
 * @property type 制品种类（Skill / MCP / Rule）。
 * @property name 制品的原始展示名称。
 * @property normalizedName 归一化名称，用于同命名空间下的唯一性约束和分组匹配。
 * @property storageKey 制品在本地存储目录中的稳定标识；Skill 用于定位 `.history/rN`，MCP、Rule
 * 继续用于定位内容对象目录。它不要求等于面向用户的 Skill 工作目录名。
 * @property activeVersionId 当前生效 [ArtifactRevision.id]；为 `null` 表示该制品尚未激活或已被取消生效。
 * @property activeCatalogRevision 当前生效版本对应的 [ArtifactRevision.catalogRevision]；无生效版本时为 `null`。
 * @property activeContentHash 当前生效版本对应的 [ArtifactRevision.contentHash]；无生效版本时为 `null`。
 * @property workingPath Skill 的平铺中央工作目录；MCP、Rule 继续从 Revision 快照读取，因此为空。
 * 该路径允许用户人工编辑，但编辑后必须刷新并确认新 Hash，才能作为可执行同步来源。
 * @property lastRefreshedAt 最近一次确认 [workingPath] 实时 Hash 与 ACTIVE Revision 一致的时间；
 * 尚未刷新成功的新 Skill 以及 MCP、Rule 为 `null`。
 * @property createdAt 制品第一次被创建（首次导入）的时间。
 * @property updatedAt 制品最近一次发生状态变化（新增/激活/停用版本等）的时间。
 */
data class CentralArtifact(
    val id: String,
    val namespace: ArtifactNamespace,
    val type: ArtifactType,
    val name: String,
    val normalizedName: String,
    val storageKey: String,
    val activeVersionId: String?,
    val activeCatalogRevision: Long?,
    val activeContentHash: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
    val workingPath: Path? = null,
    val lastRefreshedAt: Instant? = null,
)

/**
 * 中央制品的一个具体历史版本（对应数据库表 `artifact_version`）。
 *
 * 每次从项目导入内容不同的新副本都会创建一条新的 Revision；内容完全相同则不会重复创建
 * （见 [ArtifactImportChange.NO_CHANGE]）。Revision 一旦创建就不可篡改内容，只能通过
 * [status] 字段在候选/生效/停用/被替代之间流转。
 *
 * @property id Revision 的稳定唯一标识。
 * @property artifactId 所属 [CentralArtifact.id]。
 * @property catalogRevision 在该制品下单调递增的版本号（从 1 开始），用于界面展示“r3”等版本号。
 * @property contentHash 该版本内容的 SHA-256，用于判断“重复导入”和跨项目比较。
 * @property sourceProjectId 首次创建该版本时的来源项目 ID；若来源项目后续被删除，字段会置空但 Revision 仍保留。
 * @property sourcePath 首次创建该版本时的来源文件/目录路径，仅用于追溯，不代表当前仍然存在。
 * @property storagePath 该版本内容在本地磁盘上的实际存储路径（中央仓库内的快照文件）。
 * @property status 当前生命周期状态，见 [RevisionStatus]。
 * @property createdAt 该版本被创建（导入或重新激活前的首次写入）的时间。
 */
data class ArtifactRevision(
    val id: String,
    val artifactId: String,
    val catalogRevision: Long,
    val contentHash: String,
    val sourceProjectId: String?,
    val sourcePath: Path?,
    val storagePath: Path,
    val status: RevisionStatus,
    val createdAt: Instant,
)

/**
 * 一次“导入项目 Skill 副本到中央库”操作实际产生的结果类型。
 *
 * 该枚举帮助界面区分三种情况并展示不同的提示文案，避免用户误以为每次点击“导入”都会
 * 产生一个新版本。
 */
enum class ArtifactImportChange {
    /** 内容此前从未出现过，创建了一条全新的 [ArtifactRevision] 并立即激活。 */
    CREATED_REVISION,

    /** 内容与某个历史 Revision 完全一致，无需新建，只是把该历史版本重新标记为生效。 */
    REACTIVATED_REVISION,

    /** 内容与当前生效版本完全一致，数据库无任何变化。 */
    NO_CHANGE,
}

/**
 * “导入项目 Skill 副本”这一应用层操作的返回值，供界面据此展示结果提示。
 *
 * @property artifact 导入后的制品最新状态（可能是新建，也可能是已存在制品的更新后快照）。
 * @property revision 本次导入所对应或激活的具体版本。
 * @property change 本次操作实际发生的变化类型，见 [ArtifactImportChange]。
 */
data class ArtifactImportResult(
    val artifact: CentralArtifact,
    val revision: ArtifactRevision,
    val change: ArtifactImportChange,
)

/**
 * 刷新平铺中央 Skill 目录时单个候选发生的非致命问题。
 *
 * @property path 出错的人工 Skill 工作目录；只用于本机诊断，不写入普通同步日志。
 * @property message 已去除堆栈和文件正文的安全摘要。
 */
data class SkillDirectoryRefreshIssue(
    val path: Path,
    val message: String,
)

/**
 * 一次“更多 → 刷新中央目录”的完整结果。
 *
 * 刷新按目录隔离失败，计数只包含实际完成的动作；[unchangedCount] 表示 Hash 与 ACTIVE 相同，
 * 不会创建历史快照、Revision 或重复激活审计；[removedArtifactCount] 表示已登记工作目录被明确
 * 证明不存在后，完成回收区暂存和 SQLite 级联清理的中央 Skill 数量。
 */
data class SkillDirectoryRefreshResult(
    val scannedCount: Int,
    val createdArtifactCount: Int,
    val createdRevisionCount: Int,
    val reactivatedRevisionCount: Int,
    val unchangedCount: Int,
    val removedArtifactCount: Int,
    val issues: List<SkillDirectoryRefreshIssue>,
    val preferredArtifactId: String?,
)

/**
 * 中央 Skill 应用内编辑器加载的一致性快照。
 *
 * 编辑器可修改平铺工作目录中的已有 UTF-8 文本文件，不可变历史 Revision 永远不直接打开为写入
 * 目标。保存时必须把 [workingContentHash] 交回应用服务做乐观并发校验；如果用户或外部编辑器已经
 * 改动目录，保存会被拒绝而不是覆盖新现场。
 *
 * @property artifactId local 中央 Skill 的稳定数据库 ID。
 * @property artifactName 制品库展示名，只用于标题和提示。
 * @property workingPath 当前平铺工作目录的规范化绝对路径，只读展示，不允许 UI 自行写入。
 * @property workingContentHash 打开编辑器时整个 Skill 目录的 SHA-256 身份。
 * @property files 工作目录内可展示的普通文件；文本正文只在满足编辑安全限制时加载。
 */
data class CentralSkillEditDraft(
    val artifactId: String,
    val artifactName: String,
    val workingPath: Path,
    val workingContentHash: String,
    val files: List<CentralSkillEditFile>,
)

/**
 * 中央 Skill 编辑器中的单个文件快照。
 *
 * 相对路径统一使用 `/`，只用于 UI 选择和保存时与服务层快照逐项匹配，不能由 UI 解释为任意磁盘
 * 路径。严格 UTF-8、无 NUL 且不超过编辑上限的文件才提供 [content]；二进制或超大文件保留在列表
 * 中但只读展示 [unavailableReason]，目录级保存时仍原样保留。
 *
 * @property relativePath 相对于 Skill 工作目录的规范化路径，非空且不包含 `.`、`..` 片段。
 * @property sizeBytes 打开编辑器时读取到的文件大小，单位为字节且不小于零。
 * @property content 可编辑文件的完整正文；不可编辑文件为 `null`，不会被提交覆盖。
 * @property unavailableReason 不可编辑原因；[content] 非空时必须为 `null`。
 */
data class CentralSkillEditFile(
    val relativePath: String,
    val sizeBytes: Long,
    val content: String?,
    val unavailableReason: String?,
) {
    /** UI 只依据服务层给出的正文判断可编辑性，避免根据扩展名错误识别脚本或配置。 */
    val editable: Boolean get() = content != null
}

/**
 * 停用或删除中央制品前展示给用户的关联影响。
 *
 * @property artifact 目标中央制品，必须来自本地命名空间。
 * @property revisionCount 将保留或删除的 Revision 数量。
 * @property subscriptionCount 将被停用或级联删除的项目订阅数量。
 */
data class ArtifactRemovalImpact(
    val artifact: CentralArtifact,
    val revisionCount: Int,
    val subscriptionCount: Int,
)

/**
 * “取消 ACTIVE”操作结果。
 *
 * @property artifact 已清空 ACTIVE 指针的中央制品。
 * @property deactivatedRevision 被标记为 INACTIVE 的 Revision；重复操作时为 `null`。
 * @property disabledSubscriptionCount 本次从启用改为停用的订阅数。
 */
data class ArtifactDeactivationResult(
    val artifact: CentralArtifact,
    val deactivatedRevision: ArtifactRevision?,
    val disabledSubscriptionCount: Int,
)

/**
 * 安全移除中央制品后的审计结果。
 *
 * @property trashPath 快照移入的回收目录；原快照已缺失时为 `null`。
 * 回收目录不会自动同步到项目，后续可增加显式恢复或过期清理功能。
 */
data class ArtifactRemovalResult(
    val artifactId: String,
    val artifactName: String,
    val revisionCount: Int,
    val subscriptionCount: Int,
    val trashPath: Path?,
    val removedAt: Instant,
)
