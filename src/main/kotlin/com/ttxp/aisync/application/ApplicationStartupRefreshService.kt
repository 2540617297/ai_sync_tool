package com.ttxp.aisync.application

import com.ttxp.aisync.domain.BatchRefreshResult
import com.ttxp.aisync.domain.SkillDirectoryRefreshResult

/** 启动刷新失败的业务区域，用于 UI 给出可操作且不混淆协议的错误提示。 */
enum class ApplicationStartupRefreshArea(val displayName: String) {
    /** 已登记工作空间下的全部项目扫描缓存。 */
    PROJECTS("工作空间与项目"),

    /** 平铺中央 Skill 工作目录及其 Revision、订阅元数据对账。 */
    CENTRAL_SKILLS("中央制品库"),
}

/**
 * 启动刷新某一业务区域时发生的顶层失败。
 *
 * 目录级、项目级非致命问题仍分别保存在 [BatchRefreshResult] 和 [SkillDirectoryRefreshResult] 中；
 * 只有数据库无法读取、刷新服务整体异常等无法形成正常结果的情况才进入本模型。
 *
 * @property area 失败所属的隔离业务区域。
 * @property message 可直接展示的安全错误摘要，不包含文件正文、密钥或堆栈。
 */
data class ApplicationStartupRefreshFailure(
    val area: ApplicationStartupRefreshArea,
    val message: String,
)

/**
 * 应用进入主窗口后自动执行的一次性刷新结果。
 *
 * @property registeredProjectCount 启动时读到的既有登记数量；读取项目表失败时为 `null`。
 * @property projectRefresh 已存在项目时的批量扫描结果；没有登记或项目区域整体失败时为 `null`。
 * @property centralSkillRefresh 中央 Skill 工作目录对账结果；整体失败时为 `null`。即使没有项目也会
 * 执行该刷新，保证制品库中的人工投放、外部编辑和明确删除能够在首次展示前反映到数据库。
 * @property failures 两个刷新区域的顶层失败；区域之间互不阻断。
 */
data class ApplicationStartupRefreshResult(
    val registeredProjectCount: Int?,
    val projectRefresh: BatchRefreshResult?,
    val centralSkillRefresh: SkillDirectoryRefreshResult?,
    val failures: List<ApplicationStartupRefreshFailure>,
)

/**
 * 协调应用进入主窗口后自动执行的会话级现场刷新。
 *
 * 已登记项目通过 [ProjectWorkspaceService.refreshAll] 逐项目重新扫描并原子替换缓存；中央制品库通过
 * [CentralArtifactService.refreshLocalSkillDirectory] 对账平铺 Skill 工作目录。两部分严格调用既有
 * 应用服务，不由 UI 直接读写项目或中央文件，也不会把 Skill、MCP、Rule 的同步执行协议合并。
 * UI 每次进入主窗口只调用本服务一次，并在执行期间使用阻断遮罩；各业务页面不得再重复触发同一
 * 轮启动扫描。
 *
 * 项目区域和中央区域分别捕获顶层异常，确保一边不可用时另一边仍能刷新。调用可能遍历大量文件，
 * 必须由调用方放在 IO 调度器执行；本类自身不创建线程，也不保存跨调用状态。
 */
class ApplicationStartupRefreshService(
    private val projectWorkspaceService: ProjectWorkspaceService,
    private val centralArtifactService: CentralArtifactService,
) {
    /**
     * 刷新启动时已经登记的项目缓存，并始终对账中央 Skill 工作目录。
     *
     * @return 两个隔离区域的完整结果和顶层失败摘要；不会因一个区域失败而跳过另一个区域。
     * 副作用仅来自两个既有应用服务：更新 SQLite 扫描缓存，以及按中央目录安全协议创建、激活或
     * 回收中央 Skill Revision；不会修改任何项目文件。
     */
    fun refresh(): ApplicationStartupRefreshResult {
        var registeredProjectCount: Int? = null
        var projectRefresh: BatchRefreshResult? = null
        var centralSkillRefresh: SkillDirectoryRefreshResult? = null
        val failures = mutableListOf<ApplicationStartupRefreshFailure>()

        runCatching {
            val projects = projectWorkspaceService.listProjects()
            registeredProjectCount = projects.size
            // 空数据库无需制造一次无意义的批量刷新；中央目录仍在下面独立对账。
            if (projects.isNotEmpty()) {
                projectRefresh = projectWorkspaceService.refreshAll()
            }
        }.onFailure { error ->
            failures += ApplicationStartupRefreshFailure(
                area = ApplicationStartupRefreshArea.PROJECTS,
                message = error.message ?: "读取或刷新既有项目时发生未知错误。",
            )
        }

        runCatching {
            centralSkillRefresh = centralArtifactService.refreshLocalSkillDirectory()
        }.onFailure { error ->
            failures += ApplicationStartupRefreshFailure(
                area = ApplicationStartupRefreshArea.CENTRAL_SKILLS,
                message = error.message ?: "刷新中央 Skill 目录时发生未知错误。",
            )
        }

        return ApplicationStartupRefreshResult(
            registeredProjectCount = registeredProjectCount,
            projectRefresh = projectRefresh,
            centralSkillRefresh = centralSkillRefresh,
            failures = failures,
        )
    }
}
