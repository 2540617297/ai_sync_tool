package com.ttxp.aisync.ui.syncv2

/**
 * 一次同步后项目扫描缓存刷新的失败摘要。
 *
 * @property projectId 已成功修改项目文件、但重新扫描失败的项目 ID；不能为空。
 * @property message 已脱离异常对象的安全错误摘要，用于界面提示；不包含扫描到的配置正文。
 */
internal data class PostSyncProjectRefreshIssue(
    val projectId: String,
    val message: String,
)

/**
 * 一次同步后精确刷新项目扫描缓存的结果。
 *
 * @property refreshedProjectIds 已成功重新扫描并提交 SQLite 缓存的项目 ID，保持首次出现顺序。
 * @property issues 扫描失败的项目摘要；单项目失败不会阻断其它已成功同步项目刷新缓存。
 */
internal data class PostSyncProjectRefreshResult(
    val refreshedProjectIds: List<String>,
    val issues: List<PostSyncProjectRefreshIssue>,
)

/**
 * 重新扫描本次同步中实际成功修改过文件的项目。
 *
 * 该函数只负责精确范围、去重和逐项目失败隔离；真实扫描由调用方传入的 [refreshProject] 完成。
 * UI 必须在 IO 调度器调用本函数，并在 [PostSyncProjectRefreshResult.refreshedProjectIds] 非空时
 * 发布应用级缓存失效通知。输入为空时不会调用扫描器；同一项目被 Skill、MCP、Rule 多次修改时
 * 也只扫描一次，避免重复遍历目录和反复替换 SQLite 缓存。
 *
 * @param projectIds 按同步成功顺序收集的项目 ID；允许重复，不允许依赖空白 ID 表示特殊范围。
 * @param refreshProject 单项目扫描与缓存提交函数；成功正常返回，失败抛出异常。
 * @return 成功项目和失败问题的不可变结果；本函数不会抛出单项目扫描异常。
 */
internal fun refreshProjectsAfterSuccessfulSync(
    projectIds: Iterable<String>,
    refreshProject: (String) -> Unit,
): PostSyncProjectRefreshResult {
    val refreshed = mutableListOf<String>()
    val issues = mutableListOf<PostSyncProjectRefreshIssue>()
    projectIds.distinct().forEach { projectId ->
        require(projectId.isNotBlank()) { "同步后刷新项目 ID 不能为空。" }
        runCatching { refreshProject(projectId) }
            .onSuccess { refreshed += projectId }
            .onFailure { error ->
                issues += PostSyncProjectRefreshIssue(
                    projectId = projectId,
                    message = error.message ?: "重新扫描项目失败。",
                )
            }
    }
    return PostSyncProjectRefreshResult(
        refreshedProjectIds = refreshed.toList(),
        issues = issues.toList(),
    )
}
