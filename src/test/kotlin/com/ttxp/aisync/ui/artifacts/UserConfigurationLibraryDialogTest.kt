package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.application.CentralUserMcpSyncState
import com.ttxp.aisync.application.CentralUserRuleSyncState
import com.ttxp.aisync.application.CentralUserRuleSyncTarget
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * 验证制品库用户级发现窗口的纯展示策略。
 *
 * 测试只构造内存模型，不扫描真实用户目录；重点防止类型筛选遗漏、跨工具搜索失效，以及同名 Rule
 * 的 Compose 行身份碰撞。实际物理来源聚合边界由 `UserConfigurationGroupingServiceTest` 覆盖。
 */
class UserConfigurationLibraryDialogTest {
    /**
     * 场景：用户环境同时包含 Skill、MCP、Rule，且查询可能命中名称、工具或物理路径。
     * 预期：窗口先严格限制为当前制品类型，再对允许字段执行不区分大小写的查询。
     */
    @Test
    fun `filters user configurations by artifact type name tool and path`() {
        val skill = group("Review", ArtifactType.SKILL, ToolType.CODEX, "C:/Users/test/.codex/skills/review")
        val mcp = group("GitHub", ArtifactType.MCP, ToolType.CURSOR, "C:/Users/test/.cursor/mcp.json")
        val rule = group("team-rule", ArtifactType.RULE, ToolType.CLAUDE, "C:/Users/test/.claude/CLAUDE.md")
        val groups = listOf(skill, mcp, rule)

        assertEquals(listOf(skill), filterUserConfigurationLibraryGroups(groups, ArtifactType.SKILL, " review "))
        assertEquals(listOf(mcp), filterUserConfigurationLibraryGroups(groups, ArtifactType.MCP, "CURSOR"))
        assertEquals(listOf(rule), filterUserConfigurationLibraryGroups(groups, ArtifactType.RULE, ".claude"))
        assertEquals(listOf(mcp), filterUserConfigurationLibraryGroups(groups, ArtifactType.MCP, " "))
    }

    /**
     * 场景：Codex 与 Claude 用户目录存在两个同名 Rule，聚合服务按物理来源保留为两行。
     * 预期：行键包含规范化物理路径，不因名称相同而让 Compose 错误复用另一条 Rule 的行状态。
     */
    @Test
    fun `keeps same named user rules as distinct list rows`() {
        val codex = group(
            "team-rule",
            ArtifactType.RULE,
            ToolType.CODEX,
            "C:/Users/test/.codex/AGENTS.md",
        )
        val claude = group(
            "team-rule",
            ArtifactType.RULE,
            ToolType.CLAUDE,
            "C:/Users/test/.claude/CLAUDE.md",
        )

        assertNotEquals(
            userConfigurationLibraryGroupKey(codex),
            userConfigurationLibraryGroupKey(claude),
        )
    }

    /**
     * 场景：同名 MCP 分别来自 Codex HTTP 配置和 Cursor STDIO 配置。
     * 预期：安全摘要按具体物理来源生成，保持来源顺序和一一对应关系；不能先组级去重再把摘要、
     * 路径和导入按钮错配。
     */
    @Test
    fun `builds mcp safe summary for each physical source`() {
        val codex = userMcpSource(
            tool = ToolType.CODEX,
            path = "C:/Users/test/.codex/config.toml",
            transport = "HTTP",
            warningCount = "0",
        )
        val cursor = userMcpSource(
            tool = ToolType.CURSOR,
            path = "C:/Users/test/.cursor/mcp.json",
            transport = "STDIO",
            warningCount = "2",
        )

        assertEquals("HTTP · 告警 0", userConfigurationSourceSafeSummary(ArtifactType.MCP, codex))
        assertEquals("STDIO · 告警 2", userConfigurationSourceSafeSummary(ArtifactType.MCP, cursor))
    }

    /**
     * 场景：用户从 MCP 切换到 Rule 用户级发现二级框。
     * 预期：说明文案明确 Rule 按物理文件隔离并支持导入；安全摘要标出 Markdown 与 SHA-256，不能
     * 继续显示只适用于 MCP 的跨工具合并说明。
     */
    @Test
    fun `describes rule discovery and fingerprint with rule semantics`() {
        val rule = group(
            name = "review",
            type = ArtifactType.RULE,
            tool = ToolType.CLAUDE,
            path = "C:/Users/test/.claude/rules/review.md",
        ).sources.single()

        assertEquals(
            "同名 Rule 按物理来源隔离；每个文件可独立查看、对比并导入中央库。",
            userConfigurationDialogDescription(ArtifactType.RULE),
        )
        assertEquals(
            "未关联中央 Rule · 原文件 SHA-256 aaaaaaaaaaaa",
            userConfigurationSourceSafeSummary(ArtifactType.RULE, rule),
        )
    }

    /**
     * 场景：中央 Rule 已通过三端用户协议同步，用户级发现再次扫描到对应物理正文。
     * 预期：协议完全一致时按钮显示“已同步”并禁用；正文一致但 AGENTS/清单待修复时同样禁止重复
     * 导回中央；只有真实正文不同才提供“导入更新”。原始文件 Hash 仅作为来源指纹展示。
     */
    @Test
    fun `disables rule import when rendered user protocol content is synchronized`() {
        val rule = group(
            name = "review",
            type = ArtifactType.RULE,
            tool = ToolType.CODEX,
            path = "C:/Users/test/.codex/guidance/review.md",
        ).sources.single()

        val synced = userRuleImportAction(
            rule,
            mapOf("review" to mapOf(ToolType.CODEX to ruleTarget(CentralUserRuleSyncState.SYNCED, rule))),
        )
        val repair = userRuleImportAction(
            rule,
            mapOf("review" to mapOf(ToolType.CODEX to ruleTarget(CentralUserRuleSyncState.PENDING_UPDATE, rule))),
        )
        val different = userRuleImportAction(
            rule,
            mapOf("review" to mapOf(ToolType.CODEX to ruleTarget(CentralUserRuleSyncState.DIFFERENT, rule))),
        )
        val sameNameOtherProtocol = userRuleImportAction(
            rule,
            mapOf(
                "review" to mapOf(
                    ToolType.CODEX to CentralUserRuleSyncTarget(
                        CentralUserRuleSyncState.SYNCED,
                        Path.of("C:/Users/test/.codex/rules/review.rules"),
                    ),
                ),
            ),
        )

        assertEquals(UserRuleImportAction(false, "已同步", CentralUserRuleSyncState.SYNCED), synced)
        assertEquals(UserRuleImportAction(false, "正文已同步", CentralUserRuleSyncState.PENDING_UPDATE), repair)
        assertEquals(UserRuleImportAction(true, "导入更新", CentralUserRuleSyncState.DIFFERENT), different)
        assertEquals(UserRuleImportAction(true, "导入", null), sameNameOtherProtocol)
        assertEquals(
            "协议内容已同步 · 原文件 SHA-256 aaaaaaaaaaaa",
            userConfigurationSourceSafeSummary(ArtifactType.RULE, rule, synced.state),
        )
    }

    /**
     * 场景：Cursor 用户级来源与中央 ACTIVE 内容一致，而 Codex 同名来源内容不同。
     * 预期：一致来源显示“已同步”并禁用，差异来源保留操作且明确显示“导入更新”；没有中央状态的
     * 新来源仍显示普通“导入”，不能因为状态快照缺项被误判为已同步。
     */
    @Test
    fun `disables import only for user mcp sources already synchronized`() {
        val cursor = userMcpSource(
            tool = ToolType.CURSOR,
            path = "C:/Users/test/.cursor/mcp.json",
            transport = "STDIO",
            warningCount = "0",
        )
        val codex = cursor.copy(
            tools = setOf(ToolType.CODEX),
            path = Path.of("C:/Users/test/.codex/config.toml"),
        )
        val states = mapOf(
            "shared-mcp" to mapOf(
                ToolType.CURSOR to CentralUserMcpSyncState.SYNCED,
                ToolType.CODEX to CentralUserMcpSyncState.DIFFERENT,
            ),
        )

        assertEquals(UserMcpImportAction(enabled = false, label = "已同步"), userMcpImportAction(cursor, states))
        assertEquals(UserMcpImportAction(enabled = true, label = "导入更新"), userMcpImportAction(codex, states))
        assertEquals(UserMcpImportAction(enabled = true, label = "导入"), userMcpImportAction(cursor, emptyMap()))
    }

    /**
     * 创建一个只有单物理来源的用户级逻辑组。
     *
     * @param name 逻辑展示名称。
     * @param type 制品类型；MCP 不生成整文件指纹。
     * @param tool 来源工具。
     * @param path 无需真实存在的绝对测试路径。
     * @return 可交给制品库过滤和行身份函数的纯内存夹具。
     */
    private fun group(
        name: String,
        type: ArtifactType,
        tool: ToolType,
        path: String,
    ): UserConfigurationArtifactGroup = UserConfigurationArtifactGroup(
        name = name,
        type = type,
        sources = listOf(
            UserConfigurationArtifact(
                name = name,
                type = type,
                tools = setOf(tool),
                path = Path.of(path),
                contentFingerprint = if (type == ArtifactType.MCP) null else "a".repeat(64),
                metadata = if (type == ArtifactType.MCP) {
                    mapOf("mcp.transport" to "STDIO", "mcp.warningCount" to "0")
                } else {
                    emptyMap()
                },
                recognitionReason = "测试用户级来源",
            ),
        ),
    )

    /** 创建一个只含白名单 MCP 摘要字段的物理来源，不读取测试机真实用户配置。 */
    private fun userMcpSource(
        tool: ToolType,
        path: String,
        transport: String,
        warningCount: String,
    ): UserConfigurationArtifact = UserConfigurationArtifact(
        name = "shared-mcp",
        type = ArtifactType.MCP,
        tools = setOf(tool),
        path = Path.of(path),
        contentFingerprint = null,
        metadata = mapOf(
            "mcp.transport" to transport,
            "mcp.warningCount" to warningCount,
        ),
        recognitionReason = "测试用户级 MCP 来源",
    )

    /** 为来源构造精确路径绑定的用户级 Rule 协议状态，避免测试按同名误判其它 Codex 协议文件。 */
    private fun ruleTarget(
        state: CentralUserRuleSyncState,
        source: UserConfigurationArtifact,
    ): CentralUserRuleSyncTarget = CentralUserRuleSyncTarget(state, source.path)
}
