package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证用户级主列表的逻辑聚合边界。
 *
 * 测试使用纯内存物理来源，不访问真实用户目录。Skill 与 MCP 可以按名称跨工具合并；Rule 的
 * 同名文件可能具有不同加载顺序和语义，因此必须保留为独立条目。
 */
class UserConfigurationGroupingServiceTest {
    /**
     * 场景：Codex、Cursor、Claude 的不同用户目录中存在同名 Skill 和同名 MCP Server。
     * 预期：每种类型在主列表只形成一个逻辑条目，且详情所需的全部来源与工具归属均未丢失。
     */
    @Test
    fun `groups same named skills and mcp servers across tools`() {
        val artifacts = listOf(
            artifact("review", ArtifactType.SKILL, ToolType.CODEX, "C:/Users/test/.codex/skills/review"),
            artifact(" Review ", ArtifactType.SKILL, ToolType.CURSOR, "C:/Users/test/.cursor/skills/review"),
            artifact("github", ArtifactType.MCP, ToolType.CODEX, "C:/Users/test/.codex/config.toml"),
            artifact("GitHub", ArtifactType.MCP, ToolType.CURSOR, "C:/Users/test/.cursor/mcp.json"),
            artifact("github", ArtifactType.MCP, ToolType.CLAUDE, "C:/Users/test/.claude.json"),
        )

        val groups = UserConfigurationGroupingService.group(artifacts)
        val skill = groups.single { group -> group.type == ArtifactType.SKILL }
        val mcp = groups.single { group -> group.type == ArtifactType.MCP }

        assertEquals(2, skill.sources.size)
        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR), skill.tools)
        assertEquals(3, mcp.sources.size)
        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), mcp.tools)
    }

    /**
     * 场景：两个工具各有一个名称相同的 Rule。
     * 预期：仅凭名称不能证明规则等价，两个物理路径继续形成两个逻辑条目。
     */
    @Test
    fun `keeps same named rules isolated by physical path`() {
        val groups = UserConfigurationGroupingService.group(
            listOf(
                artifact("team-style", ArtifactType.RULE, ToolType.CODEX, "C:/Users/test/.codex/rules/team-style.rules"),
                artifact("team-style", ArtifactType.RULE, ToolType.CLAUDE, "C:/Users/test/.claude/rules/team-style.md"),
            ),
        )

        assertEquals(2, groups.size)
        assertEquals(2, groups.flatMap { group -> group.sources }.size)
    }

    /**
     * 创建一个最小物理来源。测试只验证分组身份，固定指纹不代表真实文件 Hash。
     *
     * @param name 展示名称，可包含大小写或首尾空白以覆盖规范化行为。
     * @param type 制品协议类型。
     * @param tool 该物理来源所属工具。
     * @param path 不需要真实存在的测试路径。
     * @return 可交给分组服务的不可变物理来源。
     */
    private fun artifact(
        name: String,
        type: ArtifactType,
        tool: ToolType,
        path: String,
    ): UserConfigurationArtifact = UserConfigurationArtifact(
        name = name,
        type = type,
        tools = setOf(tool),
        path = Path.of(path),
        contentFingerprint = if (type == ArtifactType.MCP) null else "a".repeat(64),
        recognitionReason = "测试用户级来源",
    )
}
