package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ApplicationRelease
import com.ttxp.aisync.domain.ApplicationUpdateCheckResult
import com.ttxp.aisync.domain.ApplicationVersion
import com.ttxp.aisync.infrastructure.ApplicationProxySelector
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.infrastructure.ApplicationVersionProvider
import com.ttxp.aisync.infrastructure.GitHubApplicationReleaseClient

/**
 * 编排当前版本读取、GitHub 最新正式版查询和版本判断。
 *
 * 服务只读公开 Release 元数据，不下载或执行 MSI。根组件在每次进入主界面后通过独立 IO 协程调用
 * [checkForUpdates]，指南与设置页复用同一会话结果并允许手动重试；网络和解析异常会转换为
 * [ApplicationUpdateCheckResult.Failed]，因此检查失败不会阻断应用启动、项目扫描或同步操作。实例
 * 无可变缓存，检查频率和并发去重均由 UI 会话层负责。
 *
 * @param currentVersionLoader 当前安装包版本读取函数；生产环境来自 Gradle 生成资源。
 * @param latestReleaseLoader 最新正式 Release 读取函数；生产环境访问固定 GitHub API。
 */
class ApplicationUpdateService(
    private val currentVersionLoader: () -> ApplicationVersion,
    private val latestReleaseLoader: () -> ApplicationRelease,
) {
    /**
     * 只读取本次构建的本地版本，供更新入口在网络请求前展示。
     *
     * @return 构建资源有效时返回版本；资源缺失或损坏时返回 `null`，页面随后可通过完整检查结果展示
     * 具体失败。本方法不访问网络、不写文件，可在 Compose 组合期间调用。
     */
    fun currentVersionOrNull(): ApplicationVersion? = runCatching(currentVersionLoader).getOrNull()

    /**
     * 检查 GitHub 最新正式版。
     *
     * @return 更新可用、已经最新或失败的封闭结果；失败消息限制为 300 字符。
     * @throws 无；构建资源、网络和远端格式问题均转换为失败结果。
     * 本方法执行同步网络 IO，调用方不得在 Compose UI 线程直接执行。
     */
    fun checkForUpdates(): ApplicationUpdateCheckResult {
        val current = runCatching(currentVersionLoader).getOrElse { error ->
            return ApplicationUpdateCheckResult.Failed(
                currentVersion = UNKNOWN_VERSION,
                message = safeFailureMessage(error, "无法读取当前应用版本。"),
            )
        }
        return runCatching(latestReleaseLoader).fold(
            onSuccess = { latest ->
                if (latest.version > current) {
                    ApplicationUpdateCheckResult.UpdateAvailable(current, latest)
                } else {
                    ApplicationUpdateCheckResult.UpToDate(current, latest)
                }
            },
            onFailure = { error ->
                ApplicationUpdateCheckResult.Failed(
                    currentVersion = current,
                    message = safeFailureMessage(error, "无法连接 GitHub 检查更新。"),
                )
            },
        )
    }

    private fun safeFailureMessage(error: Throwable, fallback: String): String =
        error.message?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_FAILURE_MESSAGE_LENGTH) ?: fallback

    companion object {
        private val UNKNOWN_VERSION = ApplicationVersion(0, 0, 0, "unknown")
        private const val MAX_FAILURE_MESSAGE_LENGTH: Int = 300

        /**
         * 使用应用统一代理优先级创建生产服务。
         *
         * @param settingsStore 根组件持有的启动设置仓储；代理选择器每次请求读取其中最新 proxyUrl。
         * @return 可由指南和设置页共享的应用级服务。
         */
        fun createDefault(settingsStore: ApplicationSettingsStore): ApplicationUpdateService {
            val proxySelector = ApplicationProxySelector(
                configuredProxyProvider = { settingsStore.load().proxyUrl },
            )
            val versionProvider = ApplicationVersionProvider()
            val releaseClient = GitHubApplicationReleaseClient(proxySelector)
            return ApplicationUpdateService(
                currentVersionLoader = versionProvider::currentVersion,
                latestReleaseLoader = releaseClient::fetchLatest,
            )
        }
    }
}
