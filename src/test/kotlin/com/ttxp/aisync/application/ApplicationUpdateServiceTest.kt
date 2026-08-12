package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ApplicationRelease
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import com.ttxp.aisync.domain.ApplicationVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 验证更新应用服务只根据可信版本做判断，并把网络异常隔离为非致命 UI 状态。 */
class ApplicationUpdateServiceTest {
    /** 当前 0.4.0、远端 0.4.1 时应精确返回可更新结果并保留 Release 摘要。 */
    @Test
    fun `newer github release is reported as available`() {
        val release = release("0.4.1")
        val service = ApplicationUpdateService(
            currentVersionLoader = { ApplicationVersion.parse("0.4.0") },
            latestReleaseLoader = { release },
        )

        val result = assertIs<ApplicationUpdateCheckResult.UpdateAvailable>(service.checkForUpdates())

        assertEquals(ApplicationVersion.parse("0.4.0"), result.currentVersion)
        assertEquals(release, result.release)
    }

    /** 开发构建可能高于线上正式版；此时不能建议用户“降级”，应归为已经最新。 */
    @Test
    fun `local version newer than github is not treated as update`() {
        val service = ApplicationUpdateService(
            currentVersionLoader = { ApplicationVersion.parse("0.5.0") },
            latestReleaseLoader = { release("0.4.1") },
        )

        assertIs<ApplicationUpdateCheckResult.UpToDate>(service.checkForUpdates())
    }

    /** 网络错误必须返回可重试失败状态，不向上抛出并阻断指南或设置页面。 */
    @Test
    fun `release lookup failure is isolated`() {
        val service = ApplicationUpdateService(
            currentVersionLoader = { ApplicationVersion.parse("0.4.1") },
            latestReleaseLoader = { error("模拟网络不可用") },
        )

        val result = assertIs<ApplicationUpdateCheckResult.Failed>(service.checkForUpdates())

        assertEquals(ApplicationVersion.parse("0.4.1"), result.currentVersion)
        assertTrue(result.message.contains("模拟网络不可用"))
    }

    /** 构造不含安装执行副作用的固定 Release，仅用于版本判断测试。 */
    private fun release(version: String): ApplicationRelease = ApplicationRelease(
        version = ApplicationVersion.parse(version),
        tagName = "v$version",
        title = "AI Sync Tool v$version",
        notes = "测试更新说明",
        releasePageUrl = "https://github.com/2540617297/ai_sync_tool/releases/tag/v$version",
        installer = null,
    )
}
