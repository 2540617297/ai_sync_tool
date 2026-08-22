package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ApplicationSettings
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证应用路径纯计算规则。
 *
 * 测试只调用不触碰磁盘的 resolve 方法，不改变当前测试进程实际使用的数据根。
 */
class AppPathsTest {
    /**
     * 场景：没有任何自定义目录。
     * 预期：数据根位于用户主目录，中央 Skill 位于数据根的标准平铺子目录。
     */
    @Test
    fun `default skill directory follows default data directory`() {
        val fakeHome = Path.of("D:\\Users\\tester")
        val settings = ApplicationSettings()

        val data = AppPaths.resolveDataDirectory(settings, fakeHome)
        val skills = AppPaths.resolveSkillWorkingDirectory(settings, fakeHome)

        assertEquals(fakeHome.resolve(".ai-sync-tool").toAbsolutePath().normalize(), data)
        assertEquals(data.resolve("registry").resolve("local").resolve("skills"), skills)
    }

    /**
     * 场景：只自定义应用数据根，不单独设置 Skill。
     * 预期：Skill 默认目录自动跟随新数据根，避免仍向 C 盘旧目录写入正文。
     */
    @Test
    fun `skill directory follows custom data root when no override exists`() {
        val dataRoot = Path.of("E:\\AI Sync Data")
        val settings = ApplicationSettings(dataDirectory = dataRoot)

        assertEquals(
            dataRoot.resolve("registry").resolve("local").resolve("skills").toAbsolutePath().normalize(),
            AppPaths.resolveSkillWorkingDirectory(settings),
        )
    }

    /**
     * 场景：数据根和 Skill 根分别自定义。
     * 预期：Skill 使用独立目录，不再被数据根派生规则覆盖。
     */
    @Test
    fun `explicit skill directory overrides data root derived path`() {
        val skillRoot = Path.of("F:\\Shared Skills")
        val settings = ApplicationSettings(
            dataDirectory = Path.of("E:\\AI Sync Data"),
            skillWorkingDirectory = skillRoot,
        )

        assertEquals(skillRoot.toAbsolutePath().normalize(), AppPaths.resolveSkillWorkingDirectory(settings))
    }

    /**
     * 场景：中央 Skill 工作目录单独放在其它磁盘。
     * 预期：不可变 Revision 历史仍跟随应用数据根，设置页不能把工作目录误展示为全部中央历史。
     */
    @Test
    fun `registry history follows data root instead of custom skill directory`() {
        val dataRoot = Path.of("E:\\AI Sync Data")
        val settings = ApplicationSettings(
            dataDirectory = dataRoot,
            skillWorkingDirectory = Path.of("F:\\Shared Skills"),
        )

        assertEquals(
            dataRoot.resolve("registry").resolve(".history").toAbsolutePath().normalize(),
            AppPaths.resolveRegistryHistoryDirectory(settings),
        )
    }

    /**
     * 场景：应用数据根位于用户自定义磁盘。
     * 预期：用户级和项目级 Rule 安全状态均位于统一 state 根，且两个协议目录互不混用。
     */
    @Test
    fun `rule state directories follow application data root`() {
        val dataRoot = Path.of("E:\\AI Sync Data")

        assertEquals(
            dataRoot.resolve("state").resolve("user-rules").toAbsolutePath().normalize(),
            AppPaths.resolveUserRuleStateDirectory(dataRoot),
        )
        assertEquals(
            dataRoot.resolve("state").resolve("project-rules").toAbsolutePath().normalize(),
            AppPaths.resolveProjectRuleStateDirectory(dataRoot),
        )
    }

    /**
     * 场景：用户把应用数据根自定义到了 Windows 系统临时目录下。
     * 预期：仅 MCP 预览运行区回退到用户默认数据根，避免隔离 `CODEX_HOME` 被 Codex CLI 拒绝；
     * 数据库、Revision 等其它路径仍不受此纯计算规则影响。
     */
    @Test
    fun `mcp preview workspace avoids system temporary directory`() {
        val fakeHome = Path.of("D:\\Users\\tester")
        val fakeTemp = Path.of("C:\\Users\\tester\\AppData\\Local\\Temp")
        val settings = ApplicationSettings(dataDirectory = fakeTemp.resolve("custom-ai-sync-data"))

        assertEquals(
            fakeHome.resolve(".ai-sync-tool").resolve("runtime").resolve("mcp-cli-preview")
                .toAbsolutePath().normalize(),
            AppPaths.resolveMcpPreviewWorkspaceDirectory(settings, fakeHome, fakeTemp),
        )
    }
}
