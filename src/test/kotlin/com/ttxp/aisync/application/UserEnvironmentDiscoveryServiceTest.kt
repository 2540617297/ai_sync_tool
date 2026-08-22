package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationLocationState
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 验证用户级配置扫描的协议路径、共享工具归属和敏感信息边界。
 *
 * 测试只在临时主目录构造最小文件树，不访问开发机真实 `~/.codex`、`~/.cursor` 或 `~/.claude`，
 * 也不会启动真实文件管理器。
 */
class UserEnvironmentDiscoveryServiceTest {
    /**
     * 验证目标：专用用户 Skill 目录只能归属于目录对应的宿主工具。
     * 场景：`.codex/skills` 与 `.claude/skills` 各自存在一个有效目录型 Skill，同时共享目录不存在。
     * 输入：两个 Skill 都包含最小 `SKILL.md`，名称互不相同以避免逻辑分组影响物理来源断言。
     * 预期：Codex 来源只显示 Codex，Claude 来源只显示 Claude，不因潜在兼容读取能力附加 Cursor。
     */
    @Test
    fun `dedicated user skill directories belong only to their host tools`() {
        val userHome = createTempDirectory("user-environment-dedicated-skills")
        try {
            val codexSkill = userHome.resolve(".codex/skills/codex-review").createDirectories()
            codexSkill.resolve("SKILL.md").writeText("---\nname: codex-review\n---\nCodex body")
            val claudeSkill = userHome.resolve(".claude/skills/claude-review").createDirectories()
            claudeSkill.resolve("SKILL.md").writeText("---\nname: claude-review\n---\nClaude body")

            val skillsByName = UserEnvironmentDiscoveryService(userHome = userHome)
                .scan()
                .artifacts
                .filter { artifact -> artifact.type == ArtifactType.SKILL }
                .associateBy { artifact -> artifact.name }

            assertEquals(setOf(ToolType.CODEX), skillsByName.getValue("codex-review").tools)
            assertEquals(setOf(ToolType.CLAUDE), skillsByName.getValue("claude-review").tools)
        } finally {
            // 夹具严格位于本测试创建的临时用户目录，清理不会访问开发机的真实用户配置。
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一 `.agents/skills` Skill 被 Codex/Cursor 共享，同时存在 Claude Rule 与 Cursor MCP。
     * 预期：共享 Skill 只形成一个物理制品并关联两个工具；Rule 可比较；MCP 不计算正文 Hash，
     * 且 Cursor User Rules 明确呈现为产品设置而不是虚构文件目录。
     */
    @Test
    fun `scan discovers shared skills rules and protected mcp entries`() {
        val userHome = createTempDirectory("user-environment-scan")
        try {
            val sharedSkill = userHome.resolve(".agents/skills/define-goal").createDirectories()
            sharedSkill.resolve("SKILL.md").writeText(
                """
                ---
                name: define-goal
                description: Define a measurable goal.
                ---
                Test body
                """.trimIndent(),
            )
            val claudeRule = userHome.resolve(".claude/rules").createDirectories().resolve("team-style.md")
            claudeRule.writeText("Use explicit error handling.")
            val codexHome = userHome.resolve(".codex").createDirectories()
            codexHome.resolve("AGENTS.md").writeText("Fallback guidance")
            val codexOverride = codexHome.resolve("AGENTS.override.md").also { it.writeText("Active guidance") }
            val cursorMcp = userHome.resolve(".cursor").createDirectories().resolve("mcp.json")
            cursorMcp.writeText(
                """{"mcpServers":{"private":{"command":"node","env":{"TOKEN":"plain-secret-must-not-hash"}}}}""",
            )

            val result = UserEnvironmentDiscoveryService(userHome = userHome).scan()

            val skill = result.artifacts.single { artifact ->
                artifact.type == ArtifactType.SKILL && artifact.name == "define-goal"
            }
            assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR), skill.tools)
            assertNotNull(skill.contentFingerprint)

            val rule = result.artifacts.single { artifact ->
                artifact.type == ArtifactType.RULE && artifact.path == claudeRule
            }
            assertEquals(setOf(ToolType.CLAUDE), rule.tools)
            assertNotNull(rule.contentFingerprint)

            val codexGuidance = result.artifacts.filter { artifact ->
                artifact.type == ArtifactType.RULE && ToolType.CODEX in artifact.tools &&
                    artifact.path.fileName.toString().startsWith("AGENTS")
            }
            assertEquals(listOf(codexOverride), codexGuidance.map { it.path })

            val mcp = result.artifacts.single { artifact ->
                artifact.type == ArtifactType.MCP && artifact.tools == setOf(ToolType.CURSOR)
            }
            assertEquals("private", mcp.name)
            assertEquals(cursorMcp, mcp.path)
            assertNull(mcp.contentFingerprint)
            assertFalse(mcp.metadata.values.any { value -> value.contains("plain-secret") })

            val cursorUserRules = result.locations.single { location ->
                location.tool == ToolType.CURSOR &&
                    location.type == ArtifactType.RULE &&
                    location.state == UserConfigurationLocationState.PRODUCT_SETTINGS_ONLY
            }
            assertNull(cursorUserRules.path)
            assertTrue(result.issues.isEmpty())
        } finally {
            // 临时目录只包含本测试创建的数据；删除夹具不会触碰用户真实主目录。
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：默认名称和用户自定义名称的 Cursor 本地插件同时存在。
     * 预期：发现服务只扫描当前启动设置选择的插件，不枚举或误认旧插件及第三方插件内容。
     */
    @Test
    fun `cursor user rule discovery follows configured plugin name only`() {
        val userHome = createTempDirectory("user-environment-custom-cursor-plugin")
        try {
            val configuredRule = userHome.resolve(".cursor/plugins/local/team-user-rules/rules")
                .createDirectories()
                .resolve("configured.mdc")
            configuredRule.writeText("---\nalwaysApply: true\n---\nConfigured")
            userHome.resolve(".cursor/plugins/local/ai-sync-tool-user-rules/rules")
                .createDirectories()
                .resolve("legacy.mdc")
                .writeText("---\nalwaysApply: true\n---\nLegacy")

            val result = UserEnvironmentDiscoveryService(
                userHome = userHome,
                cursorUserRulePluginName = "team-user-rules",
            ).scan()
            val cursorPluginRules = result.artifacts.filter { artifact ->
                artifact.type == ArtifactType.RULE && artifact.tools == setOf(ToolType.CURSOR)
            }

            assertEquals(listOf(configuredRule), cursorPluginRules.map { artifact -> artifact.path })
            assertTrue(result.locations.any { location -> location.path == configuredRule.parent })
            assertFalse(result.locations.any { location -> location.path?.toString()?.contains("ai-sync-tool-user-rules") == true })
        } finally {
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：三个工具的用户配置都声明同名 MCP Server，并在配置中包含不可展示的令牌值。
     * 预期：扫描层保留三条物理来源，展示层合并为一个逻辑 MCP；详情仍可识别三个工具和路径，
     * 且扫描模型与聚合模型都不携带令牌正文。
     */
    @Test
    fun `groups same mcp server across tools without retaining secrets`() {
        val userHome = createTempDirectory("user-environment-mcp-group")
        try {
            userHome.resolve(".codex").createDirectories().resolve("config.toml").writeText(
                """
                [mcp_servers.github]
                command = "node"
                args = ["server.js"]

                [mcp_servers.github.env]
                TOKEN = "codex-plain-secret"
                """.trimIndent(),
            )
            userHome.resolve(".cursor").createDirectories().resolve("mcp.json").writeText(
                """{"mcpServers":{"github":{"command":"node","env":{"TOKEN":"cursor-plain-secret"}}}}""",
            )
            userHome.resolve(".claude.json").writeText(
                """{"mcpServers":{"github":{"url":"https://example.invalid/mcp","headers":{"Authorization":"claude-plain-secret"}}}}""",
            )

            val result = UserEnvironmentDiscoveryService(userHome = userHome).scan()
            val physicalSources = result.artifacts.filter { artifact ->
                artifact.type == ArtifactType.MCP && artifact.name == "github"
            }
            val logicalGroup = UserConfigurationGroupingService.group(physicalSources).single()

            assertEquals(3, physicalSources.size)
            assertEquals(3, logicalGroup.sources.size)
            assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), logicalGroup.tools)
            assertTrue(physicalSources.all { source -> source.contentFingerprint == null })
            assertFalse(
                physicalSources.any { source ->
                    source.metadata.values.any { value -> value.contains("plain-secret") }
                },
            )
            assertTrue(result.issues.isEmpty())
        } finally {
            // 测试夹具全部位于独立临时目录，递归删除不会触碰真实用户配置。
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：UI 请求打开扫描到的用户配置路径，以及伪造的用户目录外路径。
     * 预期：合法文件转换为父目录交给注入 launcher；越界路径在启动文件管理器前被拒绝。
     */
    @Test
    fun `open configuration folder enforces user home boundary`() {
        val userHome = createTempDirectory("user-environment-open")
        val outsideRoot = createTempDirectory("outside-user-environment")
        try {
            val ruleDirectory = userHome.resolve(".claude/rules").createDirectories()
            val ruleFile = ruleDirectory.resolve("safe.md").also { it.writeText("Safe rule") }
            val outsideFile = outsideRoot.resolve("outside.md").also { it.writeText("Outside") }
            var openedFolder: Path? = null
            val service = UserEnvironmentDiscoveryService(
                userHome = userHome,
                localFolderOpener = LocalFolderOpener { folder -> openedFolder = folder },
            )

            val opened = service.openConfigurationFolder(ruleFile)

            assertEquals(ruleDirectory, opened)
            assertEquals(ruleDirectory, openedFolder)
            assertFailsWith<IllegalArgumentException> {
                service.openConfigurationFolder(outsideFile)
            }
        } finally {
            userHome.toFile().deleteRecursively()
            outsideRoot.toFile().deleteRecursively()
        }
    }
}
