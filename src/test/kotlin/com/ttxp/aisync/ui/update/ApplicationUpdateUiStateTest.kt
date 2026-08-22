package com.ttxp.aisync.ui.update

import com.ttxp.aisync.domain.ApplicationRelease
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import com.ttxp.aisync.domain.ApplicationVersion
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证启动更新检查的导航提示投影和并发门闩，不触发真实网络请求或 Compose 窗口。 */
class ApplicationUpdateUiStateTest {
    /** 只有已证明远端正式版更高时显示感叹号，其它未决或失败状态都保持安静。 */
    @Test
    fun `indicator is shown only when update is available`() {
        val current = ApplicationVersion.parse("1.0.2")
        val latest = release("1.0.3")

        assertFalse(shouldNotifyApplicationUpdate(null, ignoredVersion = null))
        assertFalse(
            shouldNotifyApplicationUpdate(
                ApplicationUpdateCheckResult.UpToDate(current, release("1.0.2")),
                ignoredVersion = null,
            ),
        )
        assertFalse(
            shouldNotifyApplicationUpdate(
                ApplicationUpdateCheckResult.Failed(current, "模拟网络失败"),
                ignoredVersion = null,
            ),
        )
        assertTrue(
            shouldNotifyApplicationUpdate(
                ApplicationUpdateCheckResult.UpdateAvailable(current, latest),
                ignoredVersion = null,
            ),
        )
    }

    /** 忽略仅压制当前及更低远端版本；后续更高正式版必须重新触发感叹号。 */
    @Test
    fun `ignored release stays quiet until a newer release is found`() {
        val current = ApplicationVersion.parse("1.0.2")
        val ignored = ApplicationVersion.parse("1.0.3")

        assertFalse(
            shouldNotifyApplicationUpdate(
                ApplicationUpdateCheckResult.UpdateAvailable(current, release("1.0.3")),
                ignored,
            ),
        )
        assertTrue(
            shouldNotifyApplicationUpdate(
                ApplicationUpdateCheckResult.UpdateAvailable(current, release("1.0.4")),
                ignored,
            ),
        )
    }

    /** 检查中拒绝第二个请求；无论成功或失败，只要释放门闩就允许用户重新检查。 */
    @Test
    fun `check gate rejects duplicates and allows retry after release`() {
        val gate = ApplicationUpdateCheckGate()

        assertTrue(gate.tryEnter())
        assertFalse(gate.tryEnter())
        gate.leave()
        assertTrue(gate.tryEnter())
        gate.leave()
    }

    /** 构造不含安装副作用的固定 Release，仅用于导航提示状态测试。 */
    private fun release(version: String): ApplicationRelease = ApplicationRelease(
        version = ApplicationVersion.parse(version),
        tagName = "v$version",
        title = "AI Sync Tool v$version",
        notes = "测试更新说明",
        releasePageUrl = "https://github.com/2540617297/ai_sync_tool/releases/tag/v$version",
        installer = null,
    )
}
