package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import java.nio.file.Path

/**
 * 已登记项目、项目标签、最近目录历史和扫描结果缓存的持久化边界接口。
 *
 * 这是基础设施层面向 `application` 层暴露的仓储接口：应用服务（例如
 * `ProjectWorkspaceService`、`ProjectDiscoveryService`）只依赖本接口，不关心具体用
 * SQLite 还是其他存储实现；当前唯一实现是 [SqliteProjectRepository]。
 *
 * 接口方法只负责数据库读写，不会移动、创建或删除真实项目目录中的任何文件——移除项目登记
 * 只是删除应用数据库里的记录，不影响磁盘上的项目源码。
 */
interface ProjectRepository {
    /**
     * 登记一个新项目，或者当项目根路径已存在时更新其名称、来源工作区和构建系统类型。
     *
     * @param candidate 工作区发现或手动登记产生的项目候选，包含根路径、名称、构建系统等信息。
     * @param workspacePath 该项目在树形分组中所属的工作区路径（自动发现时通常是扫描根，
     * 手动登记时通常是项目自身目录）。
     * @return 写入/更新后的完整项目记录，包含数据库生成的稳定 ID。
     * @throws IllegalStateException 写入后无法按根路径读回记录时抛出，属于不应发生的异常兜底。
     */
    fun upsertProject(
        candidate: WorkspaceProjectCandidate,
        workspacePath: Path,
    ): RegisteredProject

    /** 返回全部已登记项目，按名称（不区分大小写）和根路径排序，用于项目列表展示。 */
    fun listProjects(): List<RegisteredProject>

    /** 按主键查找单个项目；不存在时返回 `null`，不抛出异常。 */
    fun findProject(projectId: String): RegisteredProject?

    /**
     * 修改项目的来源工作区，并把目标目录写入最近使用历史。
     *
     * @param projectId 必须对应现有项目的主键。
     * @param workspacePath 已由应用层验证为项目根目录或其祖先目录的规范化绝对路径。
     * @return 更新后的项目记录。
     * @throws IllegalStateException 项目不存在或更新后无法读回时抛出。
     */
    fun updateWorkspacePath(projectId: String, workspacePath: Path): RegisteredProject

    /**
     * 原子修改多个项目的来源工作区，并把目标目录写入最近使用历史。
     *
     * @param projectIds 非空项目主键集合；任一项目不存在时整个事务回滚。
     * @param workspacePath 已由应用层验证能够包含集合内所有项目的规范化绝对路径。
     * @return 实际更新的项目数量，成功时与 [projectIds] 大小一致。
     */
    fun updateProjectsWorkspacePath(projectIds: Set<String>, workspacePath: Path): Int

    /**
     * 删除单个项目登记及其外键级联数据（标签、扫描缓存、订阅、同步基线等）。
     *
     * @param projectId 待删除项目的主键；项目不存在时安静返回，不抛出异常，方便重复调用。
     */
    fun removeProject(projectId: String)

    /**
     * 删除全部项目登记及其外键级联数据，但保留与项目生命周期解耦的最近目录历史。
     *
     * @return 实际删除的项目数量；数据库原本为空时返回 0。
     */
    fun removeAllProjects(): Int

    /**
     * 记录一个可复用的工作区或项目目录，并把它提升为最近使用项。
     *
     * @param path 已由应用层验证的目录路径；仓储会再次转为规范化绝对路径。
     */
    fun rememberDirectory(path: Path)

    /**
     * 按最近使用时间倒序返回目录历史。
     *
     * @param limit 最大返回数量，必须大于 0，单位为目录条数。
     * @return 不超过 [limit] 条的规范化路径；没有历史时返回空列表。
     */
    fun listRecentDirectories(limit: Int): List<Path>

    /**
     * 用给定标签集合整体替换项目当前的标签。
     *
     * @param projectId 目标项目主键。
     * @param tags 新的标签集合；仓储实现会负责去除首尾空白、忽略空字符串、按大小写不敏感
     * 去重排序后再写入，调用方不需要预先清洗。
     * @return 更新标签后的项目记录。
     */
    fun updateTags(projectId: String, tags: Set<String>): RegisteredProject

    /**
     * 用最新一次扫描结果整体替换该项目的扫描缓存（制品列表 + 扫描问题 + 扫描统计信息）。
     *
     * @param projectId 目标项目主键。
     * @param result 最新一次只读扫描得到的结果，将完全覆盖旧缓存，不做增量合并。
     */
    fun replaceScanResult(projectId: String, result: ProjectScanResult)

    /**
     * 读取该项目最近一次缓存的扫描结果，用于应用重启后无需重新扫描即可展示制品列表。
     *
     * @return 缓存存在时返回完整结果；从未扫描过或项目不存在时返回 `null`。
     */
    fun getCachedScanResult(projectId: String): ProjectScanResult?
}
