package com.ttxp.aisync.infrastructure

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * 通过操作系统文件锁保证同一 Windows 用户最多运行一个 AI Sync Tool 进程。
 *
 * 锁文件固定放在用户主目录，不跟随可切换的数据根，避免两个进程分别读取新旧设置后锁住不同文件。
 * 文件内容没有业务含义，不进入 SQLite、制品 Hash 或普通日志；真正的存活证据是 JVM 持有的
 * [FileLock]。进程崩溃或被强制结束时操作系统会释放锁，因此无需删除“陈旧锁文件”。
 *
 * @property channel 持有锁文件的打开通道，必须与 [lock] 保持相同生命周期。
 * @property lock 当前进程取得的排他锁；关闭本对象后不可复用。
 */
class ApplicationInstanceLock private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {

    /**
     * 释放排他锁并关闭文件通道。
     *
     * 本方法只在应用事件循环结束后由入口的 `use` 调用；不得在 Compose 页面或后台任务中提前
     * 关闭。释放失败时仍继续关闭通道，确保尽最大可能让后续进程取得锁。
     */
    override fun close() {
        try {
            if (lock.isValid) {
                lock.release()
            }
        } finally {
            channel.close()
        }
    }

    companion object {
        /**
         * 尝试取得当前用户的应用排他锁。
         *
         * @param lockFile 锁文件绝对路径；生产环境使用 [defaultLockFile]，测试可传入隔离临时路径。
         * 文件及其父目录不存在时会创建；文件已有残留不会阻止加锁。
         * @return 成功时返回必须覆盖整个应用生命周期并最终关闭的锁；已有实例持锁时返回 `null`。
         * @throws java.io.IOException 父目录/文件不可创建或文件锁系统调用失败时抛出。调用方不应在
         * 无法证明唯一性的情况下继续启动应用。
         */
        fun tryAcquire(lockFile: Path = defaultLockFile()): ApplicationInstanceLock? {
            val normalizedLockFile = lockFile.toAbsolutePath().normalize()
            val parent = requireNotNull(normalizedLockFile.parent) { "实例锁文件必须具有父目录" }
            Files.createDirectories(parent)

            val channel = FileChannel.open(
                normalizedLockFile,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            )
            return try {
                // 同一 JVM 重复加锁会抛 OverlappingFileLockException，另一进程占用则返回 null；两种
                // 情况业务语义相同，均表示当前调用方不能成为唯一实例。
                val acquiredLock = try {
                    channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    null
                }
                if (acquiredLock == null) {
                    channel.close()
                    null
                } else {
                    ApplicationInstanceLock(channel, acquiredLock)
                }
            } catch (error: Exception) {
                channel.close()
                throw error
            }
        }

        /**
         * 计算不受数据根设置影响的当前用户锁文件位置。
         *
         * @param userHome 当前系统用户主目录；生产值来自 JVM `user.home`，测试可显式传入。
         * @return 规范化绝对路径 `<user-home>/.ai-sync-tool-instance.lock`。
         */
        fun defaultLockFile(userHome: Path = Path.of(System.getProperty("user.home"))): Path =
            userHome.resolve(".ai-sync-tool-instance.lock").toAbsolutePath().normalize()
    }
}
