package com.ttxp.aisync.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 验证左侧一级页面的稳定 route 解析，不涉及 Compose 页面创建。 */
class AppPageTest {
    /** 已登记路由应解析到精确页面；已移除的历史备份路由不得继续暴露入口。 */
    @Test
    fun resolvesKnownRoute() {
        assertEquals(AppPage.PROJECTS, AppPage.fromRoute("projects"))
        assertEquals(AppPage.SYNC, AppPage.fromRoute("sync"))
        // 旧版备份同步中心已移除，历史路由不得再解析为可访问页面。
        assertNull(AppPage.fromRoute("sync-backup"))
        // 设置备份页的功能已迁入同步中心与设置，旧路由同样不能继续出现在侧栏或深链接中。
        assertNull(AppPage.fromRoute("settings-backup"))
        // AI 对话暂不开发，移除的占位路由不得继续通过深链接恢复到侧栏页面。
        assertNull(AppPage.fromRoute("chat"))
        // 操作日志是独立一级页面，稳定路由必须能够被未来深链接和持久化导航状态解析。
        assertEquals(AppPage.OPERATIONS, AppPage.fromRoute("operations"))
    }

    /** 未登记路由必须返回 null，由调用方决定回退页面，不能在领域层擅自跳转。 */
    @Test
    fun returnsNullForUnknownRoute() {
        assertNull(AppPage.fromRoute("unknown"))
    }
}
