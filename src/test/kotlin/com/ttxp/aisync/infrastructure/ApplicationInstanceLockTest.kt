package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 验证桌面入口依赖的单实例文件锁语义。
 *
 * 测试全部使用独立临时目录，不接触真实用户锁文件；重点覆盖并发拒绝和正常退出后的再次获取，
 * 防止资源生命周期调整后出现应用永久无法重启或同一用户打开两个实例的回归。
 */
class ApplicationInstanceLockTest {

    /**
     * 验证首个持有者存活期间第二次获取失败，首个持有者关闭后锁可立即重新取得。
     *
     * 输入为同一个临时锁文件；预期依次为“成功、null、关闭后成功”。该场景在同一 JVM 中还会
     * 触发重叠锁异常，确保实现将其稳定转换成与跨进程占用一致的返回语义。
     */
    @Test
    fun `同一路径只允许一个存活实例持锁且关闭后可重新获取`() {
        val lockFile = Files.createTempDirectory("ai-sync-instance-lock").resolve("application.lock")

        val first = assertNotNull(ApplicationInstanceLock.tryAcquire(lockFile))
        try {
            assertNull(ApplicationInstanceLock.tryAcquire(lockFile))
        } finally {
            first.close()
        }

        assertNotNull(ApplicationInstanceLock.tryAcquire(lockFile)).use { reacquired ->
            assertNotNull(reacquired)
        }
    }

    /**
     * 验证生产默认锁固定在用户主目录，而不是可配置数据根或当前工作目录。
     */
    @Test
    fun `默认锁文件位于指定用户主目录`() {
        val userHome = Files.createTempDirectory("ai-sync-instance-home")

        assertEquals(
            userHome.resolve(".ai-sync-tool-instance.lock").toAbsolutePath().normalize(),
            ApplicationInstanceLock.defaultLockFile(userHome),
        )
    }
}
