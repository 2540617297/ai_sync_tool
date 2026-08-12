package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 微服务项目使用的主要构建体系。
 *
 * 该信息只用于项目列表展示和后续构建命令适配，不参与 Skill、MCP、Rule 的识别判断。
 */
enum class ProjectBuildSystem(val displayName: String) {
    /** 项目根目录包含 `pom.xml`。 */
    MAVEN("Maven"),

    /** 项目根目录包含 Gradle settings 或 build 文件。 */
    GRADLE("Gradle"),

    /** 仅发现 Git 根或由用户手动选择，尚未识别构建体系。 */
    UNKNOWN("未识别"),
}

/**
 * 工作区目录发现阶段产生的项目候选项。
 *
 * 候选项尚未写入数据库。应用层必须先扫描 [rootPath]，只有发现至少一个 Skill、MCP 或 Rule 后
 * 才能将其转换为 [RegisteredProject]，从而避免把普通源码仓库登记到配置治理列表中。
 *
 * @property name 从目录名推导的显示名称，非空。
 * @property rootPath 候选项目的绝对规范化根目录。
 * @property buildSystem 根据根目录标志文件识别的构建体系。
 * @property detectionReason 命中候选规则的可读原因，例如 `pom.xml` 或 Git 根目录。
 * @property allowsEmptyRegistration 是否允许在未发现制品时仍登记为空目标项目。当前仅 `.idea`、
 * `.vscode` 候选为 `true`，因为它们代表用户实际使用的 IDE 工程，后续需要接收中央制品同步。
 */
data class WorkspaceProjectCandidate(
    val name: String,
    val rootPath: Path,
    val buildSystem: ProjectBuildSystem,
    val detectionReason: String,
    val allowsEmptyRegistration: Boolean = false,
)

/**
 * 已持久化到 SQLite 的项目登记信息。
 *
 * 项目登记只保存路径、标签和扫描摘要，不复制或修改项目源码。项目刷新后即使制品数量变为 0，
 * 也会保留该记录，避免静默丢失用户维护的标签；需要移除时由用户显式操作。
 *
 * @property id 项目登记的稳定唯一标识（数据库主键），由登记时生成，不随路径变化而改变。
 * @property name 从目录名推导或用户可后续维护的显示名称。
 * @property rootPath 该项目自身的绝对规范化根目录，即真正包含 `pom.xml`/`build.gradle`/
 * 制品配置文件的目录；扫描制品、打开本地文件夹等操作都以该路径为基准。
 * @property workspacePath 该项目登记时所归属的“工作区”根目录，用于在项目列表中做两级树形分组
 * （工作区 → 项目），并支持后续的“迁移工作区”操作。多个项目可以共享同一个 [workspacePath]；
 * 当项目是通过“发现并扫描”整包登记时，[workspacePath] 通常是 [rootPath] 的某个祖先目录，
 * 而“手动登记单个目录”时两者也可以相等。二者语义不同：[rootPath] 决定“扫描哪里”，
 * [workspacePath] 只决定“在树里归到哪个分支下”，修改 [workspacePath]（迁移工作区）
 * 不会影响 [rootPath] 或触发重新扫描。
 * @property buildSystem 根据根目录标志文件识别出的构建体系，仅用于展示。
 * @property tags 用户手动维护的标签集合，用于人工分类，不影响扫描或同步逻辑。
 * @property lastScannedAt 最近一次成功刷新扫描缓存的时间；从未扫描成功时为 `null`。
 * @property artifactCount 最近一次扫描缓存中识别到的制品（Skill/MCP/Rule）总数。
 * @property issueCount 最近一次扫描缓存中记录的非致命问题数量。
 */
data class RegisteredProject(
    val id: String,
    val name: String,
    val rootPath: Path,
    val workspacePath: Path,
    val buildSystem: ProjectBuildSystem,
    val tags: Set<String>,
    val lastScannedAt: Instant?,
    val artifactCount: Int,
    val issueCount: Int,
)

/**
 * 工作区登记或批量刷新过程中某个项目发生的非致命问题。
 *
 * @property projectName 候选或已登记项目的显示名称。
 * @property projectPath 问题对应的项目根目录。
 * @property message 可直接展示给用户的脱敏错误说明。
 */
data class ProjectOperationIssue(
    val projectName: String,
    val projectPath: Path,
    val message: String,
)

/**
 * 一次“发现并扫描”操作的汇总结果。
 *
 * @property projects 本次通过制品过滤并成功登记的项目；不包含正常扫描但没有制品的目录。
 * @property discoveredDirectoryCount 工作区规则识别出的候选目录总数，单位为目录个数。
 * @property skippedWithoutArtifactsCount 成功扫描但未发现 Skill、MCP、Rule 且不是 IDE/AI 工具空目标而跳过的目录数。
 * @property refreshedCount 已成功写入扫描缓存的项目数；关闭缓存写入时为 0。
 * @property issues 扫描或持久化失败的问题，不包含正常的“无制品跳过”。
 */
data class WorkspaceRegistrationResult(
    val projects: List<RegisteredProject>,
    val discoveredDirectoryCount: Int,
    val skippedWithoutArtifactsCount: Int,
    val refreshedCount: Int,
    val issues: List<ProjectOperationIssue>,
)

/**
 * 对所有已登记项目执行刷新后的结果。
 *
 * @property refreshedCount 成功刷新并替换缓存的项目数。
 * @property issues 单项目失败信息；批量刷新会继续处理其他项目。
 */
data class BatchRefreshResult(
    val refreshedCount: Int,
    val issues: List<ProjectOperationIssue>,
)
