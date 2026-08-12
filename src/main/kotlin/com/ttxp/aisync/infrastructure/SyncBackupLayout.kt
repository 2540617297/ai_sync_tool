package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ArtifactType
import java.nio.file.Path

/**
 * 统一计算一次用户同步操作的持久化备份目录。
 *
 * 可浏览布局固定为：
 * `backups/operations/<batch-id>/<project>__job-<short-id>/<type>/<artifact>__op-<short-id>/`。
 * 批次目录仍是操作日志的稳定定位键；其下先展示项目名，再按 Skill/MCP/Rule 分类，最后才展示
 * 制品名。短 ID 只用于隔离重名项目和同一制品的重复物理写入，不再让完整内部 UUID 占据主要层级。
 * 所有外部可见片段都经过单路径片段净化；本类只计算路径，不创建、移动或删除文件。
 */
object SyncBackupLayout {
    /**
     * 文件名允许 Unicode 字母和数字，确保中文等真实项目/制品名称仍可形成可浏览目录；路径分隔符、
     * 控制符和其它标点继续折叠为连字符，不能借显示名构造层级或父目录跳转。
     */
    private val unsafeSegment = Regex("[^\\p{L}\\p{N}._-]+")

    /** 返回一次确认操作的统一备份根。 */
    fun batchDirectory(backupRoot: Path, batchId: String): Path = backupRoot
        .toAbsolutePath()
        .normalize()
        .resolve("operations")
        .resolve(safeSegment(batchId, "batch"))
        .normalize()

    /**
     * 返回单条物理写入的可浏览备份目录。
     *
     * @param backupRoot 应用备份根目录，允许为相对路径，返回前会转为绝对规范路径。
     * @param batchId 一次用户确认操作的稳定批次 ID；同时作为操作日志打开目录的定位键。
     * @param jobId 项目级事务 ID；目录中只显示其短后缀，用于隔离同名项目。
     * @param projectName 项目显示名；净化后作为批次下第一层目录，方便人工查看。
     * @param artifactType 物理写入所属协议；决定稳定且可排序的类型目录。
     * @param artifactName 中央制品显示名；净化后作为类型目录下的操作名称。
     * @param operationId 单条持久化执行记录 ID；目录中只显示短后缀，避免同名操作覆盖。
     * @return 始终位于 [batchDirectory] 内的绝对规范路径；方法本身不创建目录。
     * @throws IllegalArgumentException 任一必填片段为空、净化后无效或结果越出批次根时抛出。
     */
    fun operationDirectory(
        backupRoot: Path,
        batchId: String,
        jobId: String,
        projectName: String,
        artifactType: ArtifactType,
        artifactName: String,
        operationId: String,
    ): Path {
        val batch = batchDirectory(backupRoot, batchId)
        val project = "${safeSegment(projectName, "project")}__job-${shortId(jobId, "job")}"
        val operation = "${safeSegment(artifactName, "artifact")}__op-${shortId(operationId, "operation")}"
        val result = batch
            .resolve(project)
            .resolve(typeDirectory(artifactType))
            .resolve(operation)
            .normalize()
        require(result.startsWith(batch)) { "同步备份路径越界：$result" }
        return result
    }

    /** 类型目录带数字前缀，使文件管理器按 Skill、MCP、Rule 的产品顺序稳定排列。 */
    private fun typeDirectory(type: ArtifactType): String = when (type) {
        ArtifactType.SKILL -> "01-skill"
        ArtifactType.MCP -> "02-mcp"
        ArtifactType.RULE -> "03-rule"
    }

    /**
     * 把内部 ID 压缩为仅用于人工区分的短片段；完整恢复身份仍以 SQLite 记录为准。
     * 常见的 `job-`、`operation-` 前缀会先移除，避免目录出现 `job-job-...`。
     */
    private fun shortId(value: String, label: String): String {
        val safe = safeSegment(value, label)
        val withoutKnownPrefix = safe.removePrefix("$label-")
        return withoutKnownPrefix.take(SHORT_ID_LENGTH)
    }

    /** 空白或净化后为空的片段直接失败，禁止多个异常名称意外合并到同一目录。 */
    private fun safeSegment(value: String, label: String): String {
        require(value.isNotBlank()) { "同步备份 $label 片段不能为空" }
        val normalized = value.trim().replace(unsafeSegment, "-").trim('-', '.')
        require(normalized.isNotBlank() && normalized !in setOf(".", "..")) { "非法同步备份 $label 片段" }
        return normalized.take(MAX_SEGMENT_LENGTH)
    }

    private const val MAX_SEGMENT_LENGTH = 96
    /** 8 个可读字符配合项目/制品名称足以区分目录，同时不会把 UUID 噪声带回主视图。 */
    private const val SHORT_ID_LENGTH = 8
}
