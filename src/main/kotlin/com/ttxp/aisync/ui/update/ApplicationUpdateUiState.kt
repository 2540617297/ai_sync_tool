package com.ttxp.aisync.ui.update

import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 判断全局导航是否需要提示存在新版。
 *
 * 该投影只认已经完成版本比较的 [ApplicationUpdateCheckResult.UpdateAvailable]。尚未检查、检查失败或
 * 本地版本不低于线上版本时都不得显示感叹号，避免把网络故障误报成可更新状态。
 *
 * @param result 当前进程共享的最近一次更新检查结果；`null` 表示检查尚未产生结果。
 * @return 仅当 GitHub 最新正式版高于当前安装版时返回 `true`。
 */
internal fun hasAvailableApplicationUpdate(result: ApplicationUpdateCheckResult?): Boolean =
    result is ApplicationUpdateCheckResult.UpdateAvailable

/**
 * 保护启动检查、指南和设置页共用的单次更新请求，防止快速点击或首次组合竞争产生并发网络访问。
 *
 * 门闩只管理“是否已有请求占用”这一瞬时状态，不保存版本结果、时间或异常。根组件仍负责把结果放入
 * Compose 状态并在 IO 调度器执行网络调用。实现基于原子变量，可安全应对未来从不同协程线程发起请求。
 */
internal class ApplicationUpdateCheckGate {
    private val occupied = AtomicBoolean(false)

    /**
     * 尝试取得本轮检查资格。
     *
     * @return 当前没有其它检查时原子占用并返回 `true`；已有检查时返回 `false`，调用方不得再次联网。
     */
    fun tryEnter(): Boolean = occupied.compareAndSet(false, true)

    /**
     * 释放检查资格，允许失败后的手动重试。
     *
     * 本方法应放在请求协程的 `finally` 中调用；重复释放是幂等的，不抛异常且不访问外部资源。
     */
    fun leave() {
        occupied.set(false)
    }
}
