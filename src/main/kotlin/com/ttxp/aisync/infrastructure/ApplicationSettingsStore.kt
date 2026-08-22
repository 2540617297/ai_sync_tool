package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.AppColorPreset
import com.ttxp.aisync.domain.AppPage
import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.ApplicationVersion
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CodexRuleDirectoryPolicy
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
import com.ttxp.aisync.domain.NetworkProxyPolicy
import com.ttxp.aisync.domain.TextScalePolicy
import com.ttxp.aisync.domain.SyncCenterTab
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID

/**
 * 应用启动设置的轻量持久化仓储。
 *
 * 设置文件固定保存在用户主目录，而不是可切换的 `.ai-sync-tool` 数据根内。这样用户把 SQLite 和
 * 备份迁到其它磁盘后，应用下次启动仍能先找到“数据根在哪里”。文件只包含路径、不含认证信息的
 * HTTP 代理、字号百分比、颜色枚举和最后界面位置的稳定路由；不保存页面输入、弹窗、同步草稿、
 * Token、SecretRef 明文、代理用户名/密码或项目正文。
 *
 * 写入先落到同目录临时文件，再使用原子移动替换正式文件；当前文件系统不支持原子移动时安全失败，
 * 保留旧设置，避免半份 Properties 让应用下次启动指向错误目录。
 *
 * @property settingsFile 启动设置文件；测试可传入临时路径隔离真实用户配置。
 */
class ApplicationSettingsStore(
    private val settingsFile: Path = defaultSettingsFile(),
) {
    /**
     * 读取已保存设置。
     *
     * 不存在文件时返回默认设置；枚举值损坏时按单项默认值恢复，路径则只接受可解析的绝对路径。
     * 读取失败会抛出异常，由启动层展示明确错误，禁止静默使用另一套数据目录。
     *
     * @return 规范化后的应用设置。
     */
    fun load(): ApplicationSettings {
        if (!Files.exists(settingsFile)) return ApplicationSettings()
        val properties = Properties()
        Files.newInputStream(settingsFile).use(properties::load)
        return ApplicationSettings(
            dataDirectory = properties.getProperty(KEY_DATA_DIRECTORY).toOptionalAbsolutePath(),
            skillWorkingDirectory = properties.getProperty(KEY_SKILL_DIRECTORY).toOptionalAbsolutePath(),
            codexSkillDirectory = properties.getProperty(KEY_CODEX_SKILL_DIRECTORY)
                ?.let { saved -> CodexSkillDirectory.entries.firstOrNull { it.name == saved } }
                ?: CodexSkillDirectory.DOT_CODEX,
            cursorSkillDirectory = properties.getProperty(KEY_CURSOR_SKILL_DIRECTORY)
                ?.let { saved -> CursorSkillDirectory.entries.firstOrNull { it.name == saved } }
                ?: CursorSkillDirectory.DOT_CURSOR,
            codexRuleDirectory = CodexRuleDirectoryPolicy.normalizeOrDefault(
                properties.getProperty(KEY_CODEX_RULE_DIRECTORY),
            ),
            cursorUserRulePluginName = CursorUserRulePluginNamePolicy.normalizeOrDefault(
                properties.getProperty(KEY_CURSOR_USER_RULE_PLUGIN_NAME),
            ),
            // 旧设置缺少或被人工破坏时保持 null，绝不把未校验地址交给网络层。
            proxyUrl = runCatching { NetworkProxyPolicy.normalize(properties.getProperty(KEY_PROXY_URL)) }.getOrNull(),
            textScalePercent = properties.readTextScalePercent(),
            colorPreset = properties.getProperty(KEY_COLOR_PRESET)
                ?.let { value -> AppColorPreset.entries.firstOrNull { it.name == value } }
                ?: AppColorPreset.PURPLE,
            // 忽略版本损坏时宁可恢复提示，也不能用无法比较的文本永久压制后续新版通知。
            ignoredApplicationUpdateVersion = properties.getProperty(KEY_IGNORED_APPLICATION_UPDATE_VERSION)
                ?.let { value -> runCatching { ApplicationVersion.parse(value) }.getOrNull() },
            lastOpenedPage = properties.getProperty(KEY_LAST_OPENED_PAGE_ROUTE)
                ?.let(AppPage::fromRoute)
                ?: AppPage.GUIDE,
            lastOpenedArtifactType = properties.getProperty(KEY_LAST_OPENED_ARTIFACT_TYPE)
                ?.let { saved -> ArtifactType.entries.firstOrNull { type -> type.name == saved } }
                ?: ArtifactType.SKILL,
            lastOpenedSyncCenterTab = properties.getProperty(KEY_LAST_OPENED_SYNC_CENTER_TAB_ROUTE)
                ?.let(SyncCenterTab::fromRoute)
                ?: SyncCenterTab.DRAG_ORCHESTRATION,
        )
    }

    /**
     * 原子保存完整设置。
     *
     * @param settings 已由应用服务完成业务校验的设置；路径会再次转为规范化绝对字符串。
     * @throws IllegalStateException 文件系统不支持原子替换或目标无法写入时抛出，旧文件保持不变。
     */
    fun save(settings: ApplicationSettings) {
        val normalizedFile = settingsFile.toAbsolutePath().normalize()
        normalizedFile.parent?.let(Files::createDirectories)
        val staging = normalizedFile.resolveSibling(".${normalizedFile.fileName}.staging-${UUID.randomUUID()}")
        val properties = Properties().apply {
            settings.dataDirectory?.let { setProperty(KEY_DATA_DIRECTORY, it.toAbsolutePath().normalize().toString()) }
            settings.skillWorkingDirectory?.let {
                setProperty(KEY_SKILL_DIRECTORY, it.toAbsolutePath().normalize().toString())
            }
            setProperty(KEY_CODEX_SKILL_DIRECTORY, settings.codexSkillDirectory.name)
            setProperty(KEY_CURSOR_SKILL_DIRECTORY, settings.cursorSkillDirectory.name)
            setProperty(KEY_CODEX_RULE_DIRECTORY, CodexRuleDirectoryPolicy.normalize(settings.codexRuleDirectory))
            setProperty(
                KEY_CURSOR_USER_RULE_PLUGIN_NAME,
                CursorUserRulePluginNamePolicy.normalize(settings.cursorUserRulePluginName),
            )
            settings.proxyUrl?.let { setProperty(KEY_PROXY_URL, it) }
            setProperty(KEY_TEXT_SCALE_PERCENT, settings.textScalePercent.toString())
            /*
             * 百分比本身不足以说明使用哪一版视觉基准。写入版本标记后，后续启动可直接读取，
             * 避免把已经迁移过的 100% 再次按旧 105% 规则重复缩小。
             */
            setProperty(KEY_TEXT_SCALE_BASELINE_VERSION, CURRENT_TEXT_SCALE_BASELINE_VERSION)
            setProperty(KEY_COLOR_PRESET, settings.colorPreset.name)
            settings.ignoredApplicationUpdateVersion?.let { ignoredVersion ->
                setProperty(KEY_IGNORED_APPLICATION_UPDATE_VERSION, ignoredVersion.toString())
            }
            // 页面标题允许调整，持久化稳定 route 才不会因中文文案变化导致启动恢复失效。
            setProperty(KEY_LAST_OPENED_PAGE_ROUTE, settings.lastOpenedPage.route)
            // 只保存两个页面的顶层子页签；筛选、选择和同步草稿仍禁止进入启动配置。
            setProperty(KEY_LAST_OPENED_ARTIFACT_TYPE, settings.lastOpenedArtifactType.name)
            setProperty(KEY_LAST_OPENED_SYNC_CENTER_TAB_ROUTE, settings.lastOpenedSyncCenterTab.route)
        }
        try {
            Files.newOutputStream(staging).use { output ->
                properties.store(output, "AI Sync Tool bootstrap settings; no secrets")
            }
            try {
                Files.move(
                    staging,
                    normalizedFile,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (unsupported: AtomicMoveNotSupportedException) {
                throw IllegalStateException("设置目录不支持原子写入：${normalizedFile.parent}", unsupported)
            }
        } finally {
            Files.deleteIfExists(staging)
        }
    }

    private fun String?.toOptionalAbsolutePath(): Path? {
        if (this.isNullOrBlank()) return null
        return runCatching { Path.of(this).toAbsolutePath().normalize() }.getOrNull()
    }

    /**
     * 读取连续字号百分比，并兼容旧版四档枚举。
     *
     * 新键损坏或越界时不会把非法值传入主题。无基准版本的连续百分比来自上一版滑块，需要把
     * 105% 换算为新 100% 才能在改名后保持实际字体尺寸；带当前版本标记时则直接读取，防止重复
     * 换算。若文件仍含更早的 `textScale` 枚举，按原按钮语义映射为 90/100/110/120。
     */
    private fun Properties.readTextScalePercent(): Int {
        val savedPercent = getProperty(KEY_TEXT_SCALE_PERCENT)
            ?.toIntOrNull()
            /*
             * 上一版允许到 140%；新上限收紧到 120% 后仍需识别这些合法旧值并向下收敛，
             * 不能把 121%–140% 当成文件损坏后突然恢复到默认 100%。
             */
            ?.takeIf { percent ->
                percent in TextScalePolicy.MIN_PERCENT..TextScalePolicy.PREVIOUS_MAX_PERCENT
            }
        if (savedPercent != null) {
            return if (getProperty(KEY_TEXT_SCALE_BASELINE_VERSION) == CURRENT_TEXT_SCALE_BASELINE_VERSION) {
                savedPercent.coerceAtMost(TextScalePolicy.MAX_PERCENT)
            } else {
                TextScalePolicy.migratePreviousSliderPercent(savedPercent)
            }
        }
        return when (getProperty(LEGACY_KEY_TEXT_SCALE)) {
            "COMPACT" -> 90
            "STANDARD" -> 100
            "COMFORTABLE" -> 110
            "LARGE" -> 120
            else -> TextScalePolicy.DEFAULT_PERCENT
        }
    }

    companion object {
        private const val KEY_DATA_DIRECTORY = "dataDirectory"
        private const val KEY_SKILL_DIRECTORY = "skillWorkingDirectory"
        /** Codex 项目 Skill 根使用稳定枚举名，避免展示文案变化破坏旧设置。 */
        private const val KEY_CODEX_SKILL_DIRECTORY = "codexSkillDirectory"
        /** Cursor 项目 Skill 根使用稳定枚举名；旧设置缺失该键时回退 `.cursor/skills`。 */
        private const val KEY_CURSOR_SKILL_DIRECTORY = "cursorSkillDirectory"
        /** Codex 新建 Guidance 使用的项目相对目录；非法旧值读取时回退标准目录。 */
        private const val KEY_CODEX_RULE_DIRECTORY = "codexRuleDirectory"
        /** Cursor 用户级 Rule 固定父目录下的插件名；非法旧值读取时回退应用默认名称。 */
        private const val KEY_CURSOR_USER_RULE_PLUGIN_NAME = "cursorUserRulePluginName"
        /** 不含认证信息的应用内 HTTP 代理；空值不写键，以保留自动发现语义。 */
        private const val KEY_PROXY_URL = "proxyUrl"
        private const val KEY_TEXT_SCALE_PERCENT = "textScalePercent"
        /** 连续百分比对应的视觉基准版本；v2 将上一版滑块 105% 重新定义为 100%。 */
        private const val KEY_TEXT_SCALE_BASELINE_VERSION = "textScaleBaselineVersion"
        private const val CURRENT_TEXT_SCALE_BASELINE_VERSION = "2"
        /** v1 设置页保存的枚举键，仅用于读取迁移；新文件禁止继续写入。 */
        private const val LEGACY_KEY_TEXT_SCALE = "textScale"
        private const val KEY_COLOR_PRESET = "colorPreset"
        /** 用户明确忽略的远端正式版本；只保存公开语义版本号，不保存 Release 正文或下载地址。 */
        private const val KEY_IGNORED_APPLICATION_UPDATE_VERSION = "ignoredApplicationUpdateVersion"
        /** 用户正常退出时最后打开的一级页面；配置缺失或未知路由均安全回退指南。 */
        private const val KEY_LAST_OPENED_PAGE_ROUTE = "lastOpenedPageRoute"
        /** 制品库最后打开的 SKILL/MCP/RULE 类型；未知枚举回退 SKILL。 */
        private const val KEY_LAST_OPENED_ARTIFACT_TYPE = "lastOpenedArtifactType"
        /** 同步中心最后打开的顶层页签稳定路由；未知路由回退拖拽编排。 */
        private const val KEY_LAST_OPENED_SYNC_CENTER_TAB_ROUTE = "lastOpenedSyncCenterTabRoute"

        /**
         * 返回不可随数据根切换的启动设置位置。
         *
         * 文件体积通常不足 1KB；即使用户把大体积数据库和备份迁到其它磁盘，用户主目录只保留这份
         * 必要的“定位指针”。
         */
        fun defaultSettingsFile(): Path =
            Path.of(System.getProperty("user.home"), ".ai-sync-tool-settings.properties")
    }
}
