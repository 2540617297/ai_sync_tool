package com.ttxp.aisync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ttxp.aisync.ui.AiSyncApp
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.SyncCenterTab
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.infrastructure.ApplicationInstanceLock
import com.ttxp.aisync.ui.theme.AiSyncTheme

/**
 * AI Sync Tool 桌面应用的唯一入口函数。
 *
 * 本函数使用 Jetbrains Compose Multiplatform Desktop 提供的 [application] 构建器启动一个
 * 标准桌面进程。整体运行流程可以理解为：
 * 1. JVM 启动后直接调用本函数（Kotlin 中顶层 `fun main()` 就是可执行入口）；
 * 2. [application] 负责创建并托管桌面应用的事件循环（类似于 Swing/JavaFX 的主循环），
 *    在其作用域内可以创建一个或多个 [Window]；
 * 3. 每个 [Window] 对应一个真实的操作系统窗口，窗口内部的 UI 内容用 Compose 的声明式写法描述，
 *    而不是像传统 Swing 那样手动创建、摆放和更新控件；
 * 4. 应用退出、界面刷新等生命周期均由 Compose 运行时管理，开发者只需要描述“界面应该长什么样”，
 *    数据变化后 Compose 会自动重新绘制受影响的部分（即“声明式 UI”）。
 *
 * 该入口不读写业务数据库，也不扫描项目文件；只负责启动设置、窗口生命周期和正常退出时的最后
 * 页面持久化。所有项目与同步功能都委托给 [AiSyncApp]，保持入口职责清晰。
 */
fun main() {
    /*
     * 实例锁必须早于设置、数据库和 Compose 初始化。第二次启动若拿不到同一用户的文件锁便直接
     * 返回，因此不会短暂创建第二个窗口，也不会与首个进程并发执行启动刷新或数据库迁移。
     * 文件锁由操作系统随进程终止自动释放；锁文件本身可以长期保留，不代表应用仍在运行。
     */
    val instanceLock = ApplicationInstanceLock.tryAcquire() ?: return
    instanceLock.use {
        runApplication()
    }
}

/**
 * 在已经取得当前用户唯一实例锁后初始化并运行 Compose 桌面应用。
 *
 * 将锁获取和 UI 生命周期拆开，使 [main] 能以结构化资源管理覆盖正常退出与未捕获异常；本方法
 * 返回时外层 `use` 会释放锁，随后启动的新进程即可成为唯一实例。
 */
private fun runApplication() {
    /*
     * 启动设置必须在任何 SQLite/中央制品服务创建前读取并固定到 AppPaths。设置文件独立于可切换
     * 数据根，因此即使数据库迁到其它磁盘，应用仍能先找到新的启动位置。
     */
    val settingsStore = ApplicationSettingsStore()
    val startupSettings = settingsStore.load()
    AppPaths.initialize(startupSettings)
    application {
        // 运行时窗口使用透明 PNG；Windows 安装包另由 Gradle 的多尺寸 ICO 配置负责。
        val applicationIcon = painterResource("icons/ai-sync-tool.png")
        var currentSettings by remember { mutableStateOf(startupSettings) }
        // 最后页面在正常退出时与最新设置一起原子保存。导航期间只更新内存，避免快速切换页面时频繁
        // 改写用户主目录下的启动配置；异常强制终止进程不具备“上次正常退出”的持久化承诺。
        var lastOpenedPage by remember { mutableStateOf(startupSettings.lastOpenedPage) }
        var lastOpenedArtifactType by remember { mutableStateOf(startupSettings.lastOpenedArtifactType) }
        var lastOpenedSyncCenterTab by remember { mutableStateOf(startupSettings.lastOpenedSyncCenterTab) }

        /**
         * 保存最后页面后结束桌面事件循环。
         *
         * 设置页要求重启和用户点击窗口关闭按钮共用该出口，保证两种正常退出路径语义一致。保存失败
         * 不阻止进程退出，避免损坏或只读的设置目录让窗口无法关闭；错误只输出不含业务正文的摘要。
         */
        fun persistPageAndExit() {
            runCatching {
                settingsStore.save(
                    currentSettings.copy(
                        lastOpenedPage = lastOpenedPage,
                        lastOpenedArtifactType = lastOpenedArtifactType,
                        lastOpenedSyncCenterTab = lastOpenedSyncCenterTab,
                    ),
                )
            }.onFailure { error ->
                System.err.println("保存最后打开页面失败：${error.message ?: "未知错误"}")
            }
            exitApplication()
        }

        // Window 描述一个真实的操作系统窗口；所有正常退出入口先保存最后打开的一级页面。
        Window(
            onCloseRequest = ::persistPageAndExit,
            title = "AI Sync Tool",
            icon = applicationIcon,
            // 默认以普通窗口打开，避免每次启动都占满整个桌面。1280x820dp 能容纳当前三栏工作区，
            // 同时保留系统标题栏的最大化入口；窗口居中后仍可由用户自由缩放或切换最大化状态。
            state = rememberWindowState(
                width = 1280.dp,
                height = 820.dp,
                position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center),
            ),
        ) {
            // AiSyncTheme 同时提供统一 Typography、主色预设和连续字号百分比；外观保存后无需重启即可重组。
            AiSyncTheme(currentSettings) {
                // AiSyncApp() 是整个应用的根 Composable，包含侧边栏导航和各功能页面的路由逻辑。
                AiSyncApp(
                    applicationSettings = currentSettings,
                    settingsStore = settingsStore,
                    onApplicationSettingsChanged = { saved ->
                        // 设置页保存时保留本次会话最新导航，最终退出不会被启动时的旧页面覆盖。
                        currentSettings = saved.copy(
                            lastOpenedPage = lastOpenedPage,
                            lastOpenedArtifactType = lastOpenedArtifactType,
                            lastOpenedSyncCenterTab = lastOpenedSyncCenterTab,
                        )
                    },
                    onSelectedPageChanged = { page -> lastOpenedPage = page },
                    onSelectedArtifactTypeChanged = { type: ArtifactType -> lastOpenedArtifactType = type },
                    onSelectedSyncCenterTabChanged = { tab: SyncCenterTab -> lastOpenedSyncCenterTab = tab },
                    onExitRequested = ::persistPageAndExit,
                )
            }
        }
    }
}
