package com.ttxp.aisync.ui

import com.ttxp.aisync.domain.AppPage
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证应用级页面保留注册表在重复切换时不会丢失或重复创建已访问页面。 */
class RetainedContentRegistryTest {
    /**
     * 场景：应用刚启动且只显示指南页。
     * 预期：注册表只包含初始页，尚未访问的功能页不会被提前初始化。
     */
    @Test
    fun `starts with only the initial page`() {
        val registry = RetainedContentRegistry(AppPage.GUIDE)

        assertEquals(listOf(AppPage.GUIDE), registry.retain(AppPage.GUIDE))
    }

    /**
     * 场景：用户依次访问项目、制品库和同步中心。
     * 预期：页面按首次访问顺序保留，为各页面提供稳定的 Composition 身份。
     */
    @Test
    fun `retains newly visited pages in first visit order`() {
        val registry = RetainedContentRegistry(AppPage.GUIDE)

        registry.retain(AppPage.PROJECTS)
        registry.retain(AppPage.ARTIFACTS)

        assertEquals(
            listOf(AppPage.GUIDE, AppPage.PROJECTS, AppPage.ARTIFACTS, AppPage.SYNC),
            registry.retain(AppPage.SYNC),
        )
    }

    /**
     * 场景：用户从同步中心返回已经访问过的制品库，并多次重复点击当前导航项。
     * 预期：旧页面继续存在且不产生重复键，避免重新创建页面和丢失内部 remember 状态。
     */
    @Test
    fun `returning to a retained page does not duplicate or remove entries`() {
        val registry = RetainedContentRegistry(AppPage.GUIDE)
        registry.retain(AppPage.ARTIFACTS)
        registry.retain(AppPage.SYNC)
        registry.retain(AppPage.ARTIFACTS)

        assertEquals(
            listOf(AppPage.GUIDE, AppPage.ARTIFACTS, AppPage.SYNC),
            registry.retain(AppPage.ARTIFACTS),
        )
    }
}
