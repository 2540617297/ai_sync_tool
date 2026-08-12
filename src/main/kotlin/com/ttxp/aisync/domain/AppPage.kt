package com.ttxp.aisync.domain

/**
 * 应用左侧导航栏的全部页面定义，也是页面路由的唯一来源。
 *
 * 每个枚举值同时携带一个稳定的 [route] 字符串和一个用于展示的 [title]。[route] 主要用于：
 * - 在启动设置中保存用户正常退出时最后打开的一级页面，并支持测试或未来深链接反查（见 [fromRoute]）；
 * - 与页面标题解耦，即使后续修改中文标题文案，[route] 依旧保持稳定，不影响已保存的引用。
 *
 * 实际的页面内容分发逻辑位于 [com.ttxp.aisync.ui.AiSyncApp]：该函数持有当前选中的
 * [AppPage]，并用 `when` 表达式把每个枚举值映射到对应的 Composable。截至当前版本：
 * - [GUIDE]、[PROJECTS]、[ARTIFACTS]、[SYNC]、[OPERATIONS]、[SETTINGS] 已接入真实页面；
 * - [SYNC] 是以订阅管理和拖拽编排为入口的新版同步中心；
 * - [OPERATIONS] 独立展示按同步作业批次聚合的操作历史与审计明细；
 * - [SETTINGS] 展示只读排障路径、恢复关注项、Skill 目标策略与外观设置。
 *
 * @property route 稳定的英文路由标识，不应包含中文或随意变更。
 * @property title 侧边栏和页面标题栏展示的中文名称。
 */
enum class AppPage(
    val route: String,
    val title: String,
) {
    /** 指南页：解释产品核心概念、安全同步流程并承载可持续扩展的操作教程。 */
    GUIDE("guide", "指南"),

    /** 项目页：工作区发现、项目登记、扫描缓存管理，已实现（[com.ttxp.aisync.ui.projects.ProjectScanScreen]）。 */
    PROJECTS("projects", "项目"),

    /** 制品库页：Skill 归集对比与本地中央制品管理，已实现（[com.ttxp.aisync.ui.artifacts.ArtifactLibraryScreen]）。 */
    ARTIFACTS("artifacts", "制品库"),

    /**
     * 新版同步中心：以“项目挂载制品”及“中央制品拖拽到多个项目”两种方式编排订阅，
     * 最终仍调用三类既有规划器生成只读计划。
     */
    SYNC("sync", "同步中心"),

    /** 操作日志页：按持久化同步作业聚合任务历史、制品操作和安全审计字段。 */
    OPERATIONS("operations", "操作日志"),

    /** 设置页：展示只读存储路径和恢复关注项，并管理 Skill 目标策略、连续字号百分比与主题色。 */
    SETTINGS("settings", "设置"),
    ;

    companion object {
        /**
         * 根据稳定路由字符串反查对应的页面枚举。
         *
         * @param route 待查找的路由字符串，通常来自持久化状态或测试用例，大小写敏感。
         * @return 匹配到的 [AppPage]；找不到对应路由时返回 `null`，调用方需要自行处理回退逻辑
         * （例如回退到 [GUIDE]），本方法不会抛出异常也不会做默认兜底。
         */
        fun fromRoute(route: String): AppPage? =
            entries.firstOrNull { page -> page.route == route }
    }
}
