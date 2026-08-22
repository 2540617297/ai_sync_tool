package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.AppColorPreset
import com.ttxp.aisync.domain.AppPage
import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.ApplicationVersion
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.SyncCenterTab
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 验证独立启动设置文件的默认值、Unicode 路径和枚举往返。
 *
 * 测试使用临时文件，不读取或覆盖真实用户主目录中的 `.ai-sync-tool-settings.properties`。
 */
class ApplicationSettingsStoreTest {
    /**
     * 场景：首次启动时设置文件尚不存在。
     * 预期：返回全部默认值，不提前创建文件或数据目录。
     */
    @Test
    fun `missing settings file returns defaults without creating it`() {
        val temp = createTempDirectory("ai-sync-settings-default")
        val settingsFile = temp.resolve("bootstrap.properties")
        val store = ApplicationSettingsStore(settingsFile)

        assertEquals(ApplicationSettings(), store.load())
        assertEquals(false, Files.exists(settingsFile))
    }

    /**
     * 场景：用户把数据与中央 Skill 放到包含中文和空格的其它磁盘目录，并选择 117% 蓝色主题。
     * 预期：原子保存后全部字段可无损读回，路径统一为规范化绝对路径。
     */
    @Test
    fun `settings round trip preserves paths and appearance presets`() {
        val temp = createTempDirectory("ai-sync-settings-roundtrip")
        val store = ApplicationSettingsStore(temp.resolve("bootstrap.properties"))
        val expected = ApplicationSettings(
            dataDirectory = temp.resolve("其它磁盘 数据"),
            skillWorkingDirectory = temp.resolve("中央 Skill"),
            codexSkillDirectory = CodexSkillDirectory.DOT_AGENTS,
            cursorSkillDirectory = CursorSkillDirectory.DOT_AGENTS,
            codexRuleDirectory = ".team/codex-guidance",
            cursorUserRulePluginName = "my-company-user-rules",
            proxyUrl = "http://127.0.0.1:7890",
            textScalePercent = 117,
            colorPreset = AppColorPreset.BLUE,
            ignoredApplicationUpdateVersion = ApplicationVersion.parse("1.0.3"),
            lastOpenedPage = AppPage.SYNC,
            lastOpenedArtifactType = ArtifactType.RULE,
            lastOpenedSyncCenterTab = SyncCenterTab.DEPLOYMENT_STATUS,
        )

        store.save(expected)
        val actual = store.load()

        assertEquals(expected.dataDirectory?.toAbsolutePath()?.normalize(), actual.dataDirectory)
        assertEquals(expected.skillWorkingDirectory?.toAbsolutePath()?.normalize(), actual.skillWorkingDirectory)
        assertEquals(CodexSkillDirectory.DOT_AGENTS, actual.codexSkillDirectory)
        assertEquals(CursorSkillDirectory.DOT_AGENTS, actual.cursorSkillDirectory)
        assertEquals(".team/codex-guidance", actual.codexRuleDirectory)
        assertEquals("my-company-user-rules", actual.cursorUserRulePluginName)
        assertEquals("http://127.0.0.1:7890", actual.proxyUrl)
        assertEquals(117, actual.textScalePercent)
        assertEquals(AppColorPreset.BLUE, actual.colorPreset)
        assertEquals(ApplicationVersion.parse("1.0.3"), actual.ignoredApplicationUpdateVersion)
        assertEquals(AppPage.SYNC, actual.lastOpenedPage)
        assertEquals(ArtifactType.RULE, actual.lastOpenedArtifactType)
        assertEquals(SyncCenterTab.DEPLOYMENT_STATUS, actual.lastOpenedSyncCenterTab)
    }

    /** 损坏的忽略版本不能永久压制新版提示，应按未忽略状态安全恢复。 */
    @Test
    fun `malformed ignored update version falls back to null`() {
        val temp = createTempDirectory("ai-sync-settings-invalid-ignored-update")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(settingsFile, "ignoredApplicationUpdateVersion=not-a-version\n")

        assertNull(ApplicationSettingsStore(settingsFile).load().ignoredApplicationUpdateVersion)
    }

    /**
     * 场景：设置文件中的页面路由来自旧版本已移除页面。
     * 预期：未知路由安全回退指南；保存合法同步中心路由后可在下一次启动准确恢复。
     */
    @Test
    fun `last opened page defaults safely and round trips by stable route`() {
        val temp = createTempDirectory("ai-sync-settings-last-page")
        val settingsFile = temp.resolve("bootstrap.properties")
        val store = ApplicationSettingsStore(settingsFile)

        Files.writeString(settingsFile, "lastOpenedPageRoute=removed-page\n")
        assertEquals(AppPage.GUIDE, store.load().lastOpenedPage)

        store.save(store.load().copy(lastOpenedPage = AppPage.SYNC))
        assertEquals(AppPage.SYNC, store.load().lastOpenedPage)
        assertEquals(
            true,
            Files.readAllLines(settingsFile).any { line -> line == "lastOpenedPageRoute=sync" },
        )
    }

    /**
     * 场景：启动设置保存制品库 MCP 页签和同步中心订阅管理页签。
     * 预期：两个子页签使用稳定值无损往返，Properties 不依赖中文展示文案。
     */
    @Test
    fun `last opened child tabs round trip with stable values`() {
        val temp = createTempDirectory("ai-sync-settings-last-child-tabs")
        val settingsFile = temp.resolve("bootstrap.properties")
        val store = ApplicationSettingsStore(settingsFile)

        store.save(
            ApplicationSettings(
                lastOpenedPage = AppPage.ARTIFACTS,
                lastOpenedArtifactType = ArtifactType.MCP,
                lastOpenedSyncCenterTab = SyncCenterTab.PROJECT_TREE,
            ),
        )

        val loaded = store.load()
        assertEquals(ArtifactType.MCP, loaded.lastOpenedArtifactType)
        assertEquals(SyncCenterTab.PROJECT_TREE, loaded.lastOpenedSyncCenterTab)
        val persistedLines = Files.readAllLines(settingsFile)
        assertEquals(true, persistedLines.any { line -> line == "lastOpenedArtifactType=MCP" })
        assertEquals(
            true,
            persistedLines.any { line -> line == "lastOpenedSyncCenterTabRoute=subscription-management" },
        )
    }

    /**
     * 场景：用户人工修改设置文件，写入不存在的制品类型和同步中心页签。
     * 预期：只让损坏的子页签分别回退 SKILL 与拖拽编排，合法一级页面仍准确恢复。
     */
    @Test
    fun `unknown child tabs fall back without discarding valid page`() {
        val temp = createTempDirectory("ai-sync-settings-invalid-child-tabs")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(
            settingsFile,
            "lastOpenedPageRoute=sync\n" +
                "lastOpenedArtifactType=UNKNOWN\n" +
                "lastOpenedSyncCenterTabRoute=removed-tab\n",
        )

        val loaded = ApplicationSettingsStore(settingsFile).load()

        assertEquals(AppPage.SYNC, loaded.lastOpenedPage)
        assertEquals(ArtifactType.SKILL, loaded.lastOpenedArtifactType)
        assertEquals(SyncCenterTab.DRAG_ORCHESTRATION, loaded.lastOpenedSyncCenterTab)
    }

    /**
     * 场景：旧设置文件尚未包含 Codex Skill 项目目录键。
     * 预期：按产品新默认值使用 `.codex/skills`，保存后写入稳定枚举名供后续启动读取。
     */
    @Test
    fun `legacy settings default codex skills to dot codex`() {
        val temp = createTempDirectory("ai-sync-settings-codex-default")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(settingsFile, "textScalePercent=100\ntextScaleBaselineVersion=2\n")
        val store = ApplicationSettingsStore(settingsFile)

        val loaded = store.load()
        assertEquals(CodexSkillDirectory.DOT_CODEX, loaded.codexSkillDirectory)

        store.save(loaded)
        assertEquals(
            true,
            Files.readAllLines(settingsFile).any { line -> line == "codexSkillDirectory=DOT_CODEX" },
        )
    }

    /**
     * 场景：旧设置文件尚未包含 Cursor Skill 项目目录键。
     * 预期：兼容回退到 `.cursor/skills`，再次保存后写入稳定枚举名。
     */
    @Test
    fun `legacy settings default cursor skills to dot cursor`() {
        val temp = createTempDirectory("ai-sync-settings-cursor-default")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(settingsFile, "textScalePercent=100\ntextScaleBaselineVersion=2\n")
        val store = ApplicationSettingsStore(settingsFile)

        val loaded = store.load()
        assertEquals(CursorSkillDirectory.DOT_CURSOR, loaded.cursorSkillDirectory)

        store.save(loaded)
        assertEquals(
            true,
            Files.readAllLines(settingsFile).any { line -> line == "cursorSkillDirectory=DOT_CURSOR" },
        )
    }

    /**
     * 场景：旧设置缺少 Codex Rule 目录，或用户手工写入父级跳转。
     * 预期：读取时统一回退标准 `.codex/guidance`，再次保存后写入安全稳定值。
     */
    @Test
    fun `invalid or missing codex rule directory falls back to standard path`() {
        val temp = createTempDirectory("ai-sync-settings-codex-rule-default")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(settingsFile, "codexRuleDirectory=../outside\n")
        val store = ApplicationSettingsStore(settingsFile)

        val loaded = store.load()
        assertEquals(".codex/guidance", loaded.codexRuleDirectory)

        store.save(loaded)
        assertEquals(
            true,
            Files.readAllLines(settingsFile).any { line -> line == "codexRuleDirectory=.codex/guidance" },
        )
    }

    /**
     * 场景：用户自定义安全的 Cursor 插件名，随后手工把 Properties 改成路径穿越文本。
     * 预期：合法名称可往返；损坏值读取时回退默认插件名，不能把扫描或同步根带出固定父目录。
     */
    @Test
    fun `cursor user rule plugin name round trips and unsafe value falls back`() {
        val temp = createTempDirectory("ai-sync-settings-cursor-rule-plugin")
        val settingsFile = temp.resolve("bootstrap.properties")
        val store = ApplicationSettingsStore(settingsFile)

        store.save(ApplicationSettings(cursorUserRulePluginName = "team-cursor-rules"))
        assertEquals("team-cursor-rules", store.load().cursorUserRulePluginName)

        Files.writeString(settingsFile, "cursorUserRulePluginName=../outside\n")
        assertEquals("ai-sync-tool-user-rules", store.load().cursorUserRulePluginName)
    }

    /**
     * 场景：依次保存设置页展示的全部主题色，包括本次新增的绿、橙和玫红。
     * 预期：每个稳定枚举名都可以原子写入并准确读回，旧配置文件的持久化格式无需迁移。
     */
    @Test
    fun `all color presets can be persisted and restored`() {
        val temp = createTempDirectory("ai-sync-settings-colors")
        val store = ApplicationSettingsStore(temp.resolve("bootstrap.properties"))

        AppColorPreset.entries.forEach { preset ->
            store.save(ApplicationSettings(colorPreset = preset))
            assertEquals(preset, store.load().colorPreset)
        }
    }

    /**
     * 场景：用户保存的是默认目录语义，仅调整外观。
     * 预期：两个可空目录保持为空，避免把当前用户名对应的默认绝对路径永久固化进配置。
     */
    @Test
    fun `default directory markers remain null`() {
        val temp = createTempDirectory("ai-sync-settings-null-path")
        val store = ApplicationSettingsStore(temp.resolve("bootstrap.properties"))

        store.save(ApplicationSettings(textScalePercent = 112))
        val actual = store.load()

        assertNull(actual.dataDirectory)
        assertNull(actual.skillWorkingDirectory)
        assertEquals(112, actual.textScalePercent)
    }

    /**
     * 场景：上一版连续滑块在截图所示的 105% 保存配置，但尚未写入视觉基准版本。
     * 预期：升级后读取为新 100%，再次保存写入 v2 标记，后续启动不得重复换算。
     */
    @Test
    fun `unversioned 105 percent is rebased to version two 100 percent`() {
        val temp = createTempDirectory("ai-sync-settings-baseline-migration")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(settingsFile, "textScalePercent=105\ncolorPreset=PURPLE\n")
        val store = ApplicationSettingsStore(settingsFile)

        val migrated = store.load()
        assertEquals(100, migrated.textScalePercent)

        store.save(migrated)
        val persistedText = Files.readString(settingsFile)
        assertEquals(true, persistedText.lineSequence().any { line -> line == "textScalePercent=100" })
        assertEquals(true, persistedText.lineSequence().any { line -> line == "textScaleBaselineVersion=2" })
        assertEquals(100, store.load().textScalePercent)
    }

    /**
     * 场景：用户在上一版 80%–140% 滑块中保存了超过新上限的值。
     * 预期：读取时收敛到 120%，而不是误判为损坏配置并恢复到默认 100%。
     */
    @Test
    fun `previous value above new maximum is clamped to 120 percent`() {
        val temp = createTempDirectory("ai-sync-settings-max-migration")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(
            settingsFile,
            "textScalePercent=140\ntextScaleBaselineVersion=2\ncolorPreset=PURPLE\n",
        )
        val store = ApplicationSettingsStore(settingsFile)

        assertEquals(120, store.load().textScalePercent)
    }

    /**
     * 场景：用户从旧版四档按钮升级，设置文件仍保存 `COMFORTABLE` 枚举。
     * 预期：首次读取映射为 110%，再次保存只写连续百分比新键，路径和颜色无需迁移。
     */
    @Test
    fun `legacy text scale preset migrates to continuous percentage`() {
        val temp = createTempDirectory("ai-sync-settings-legacy-scale")
        val settingsFile = temp.resolve("bootstrap.properties")
        Files.writeString(settingsFile, "textScale=COMFORTABLE\ncolorPreset=BLUE\n")
        val store = ApplicationSettingsStore(settingsFile)

        val migrated = store.load()
        assertEquals(110, migrated.textScalePercent)
        assertEquals(AppColorPreset.BLUE, migrated.colorPreset)

        store.save(migrated)
        val persistedText = Files.readString(settingsFile)
        assertEquals(true, persistedText.lineSequence().any { line -> line == "textScalePercent=110" })
        assertEquals(false, persistedText.lineSequence().any { line -> line.startsWith("textScale=") })
    }
}
