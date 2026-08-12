package com.ttxp.aisync.ui.projects

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ScanIssue

/**
 * 项目页当前扫描内容的展示筛选项。
 *
 * 该筛选只作用于用户当前选中的一个项目，不承担制品库的跨项目聚合、版本比较或中央制品管理职责。
 * 筛选值仅保存在 Compose 页面运行期状态中，不写入 SQLite，也不会触发重新扫描或修改项目文件。
 *
 * @property displayName 分类选择控件中展示的稳定中文名称。
 * @property artifactType 需要展示的制品类型；[ALL] 和 [ISSUES] 不直接绑定制品类型，因此为 `null`。
 */
internal enum class ProjectScanContentFilter(
    val displayName: String,
    val artifactType: ArtifactType? = null,
) {
    /** 同时展示当前项目的全部制品和扫描问题。 */
    ALL("全部"),

    /** 只展示 Skill。 */
    SKILL("Skill", ArtifactType.SKILL),

    /** 只展示 MCP Server 配置。 */
    MCP("MCP", ArtifactType.MCP),

    /** 只展示 Rule。 */
    RULE("Rule", ArtifactType.RULE),

    /** 只展示扫描期间记录的非致命问题。 */
    ISSUES("问题"),
}

/**
 * 根据项目页分类筛选当前扫描结果中的制品。
 *
 * @param filter 当前用户选择的分类，不可为空。
 * @return 保持扫描缓存原始顺序的只读列表；选择 [ProjectScanContentFilter.ISSUES] 时返回空列表。
 * 本方法是纯展示计算，不读取文件、不修改扫描缓存，也不会抛出业务异常。
 */
internal fun ProjectScanResult.artifactsFor(filter: ProjectScanContentFilter): List<DiscoveredArtifact> = when (filter) {
    ProjectScanContentFilter.ALL -> artifacts
    ProjectScanContentFilter.ISSUES -> emptyList()
    else -> artifacts.filter { artifact -> artifact.type == filter.artifactType }
}

/**
 * 根据项目页分类筛选当前扫描结果中的问题。
 *
 * @param filter 当前用户选择的分类，不可为空。
 * @return 选择“全部”或“问题”时返回扫描缓存中的全部非致命问题；其它制品分类返回空列表。
 * 返回列表不会包含配置正文或密钥，安全摘要由扫描适配器在写入缓存前生成。
 */
internal fun ProjectScanResult.issuesFor(filter: ProjectScanContentFilter): List<ScanIssue> = when (filter) {
    ProjectScanContentFilter.ALL, ProjectScanContentFilter.ISSUES -> issues
    else -> emptyList()
}

/**
 * 计算分类选择控件需要展示的当前项目条目数。
 *
 * “全部”同时包含成功识别的制品和非致命扫描问题，确保该数字与下方实际可点击行数一致；
 * Skill、MCP、Rule 只统计对应制品，“问题”只统计问题行。
 *
 * @param filter 需要计数的分类。
 * @return 大于等于 0 的条目数，无文件系统或数据库副作用。
 */
internal fun ProjectScanResult.itemCount(filter: ProjectScanContentFilter): Int = when (filter) {
    ProjectScanContentFilter.ALL -> artifacts.size + issues.size
    ProjectScanContentFilter.ISSUES -> issues.size
    else -> artifacts.count { artifact -> artifact.type == filter.artifactType }
}
