package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证具体项目主表的逻辑汇总行为。
 *
 * 比较服务仍生成逐工具关系，本测试确认展示层只合并同名 Skill，并且共享用户物理目录不会在汇总
 * 抽屉中重复出现；MCP/Rule 的工具协议隔离不受影响。
 */
class EffectiveConfigurationGroupingServiceTest {
    /**
     * 场景：同一个 Skill 被共享用户目录提供给 Codex/Cursor，Claude 另有用户副本，项目中三个工具
     * 也各有一个副本，其中 Cursor 内容发生漂移。
     * 预期：主表只有一行、详情保留三条工具关系、两个用户物理来源和三个项目物理来源，并继承
     * Cursor 的关注状态。
     */
    @Test
    fun `groups same skill across tools without duplicating physical sources`() {
        val sharedUserSource = userArtifact(
            name = "review",
            type = ArtifactType.SKILL,
            tools = setOf(ToolType.CODEX, ToolType.CURSOR),
            fingerprint = "shared",
            path = "C:/Users/test/.agents/skills/review",
        )
        val claudeUserSource = userArtifact(
            name = "review",
            type = ArtifactType.SKILL,
            tools = setOf(ToolType.CLAUDE),
            fingerprint = "claude",
            path = "C:/Users/test/.claude/skills/review",
        )
        val user = userEnvironment(sharedUserSource, claudeUserSource)
        val project = projectScan(
            projectArtifact("review", ArtifactType.SKILL, ToolType.CODEX, "shared", ".agents/skills/review"),
            projectArtifact("review", ArtifactType.SKILL, ToolType.CURSOR, "cursor-drift", ".cursor/skills/review"),
            projectArtifact("review", ArtifactType.SKILL, ToolType.CLAUDE, "claude", ".claude/skills/review"),
        )

        val relations = EffectiveConfigurationComparisonService().compare(user, project)
        val group = EffectiveConfigurationGroupingService.group(relations).single()

        assertEquals(3, group.relations.size)
        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), group.tools)
        assertEquals(2, group.userSources.size)
        assertEquals(3, group.projectSources.size)
        assertTrue(group.requiresAttention)
        assertEquals("存在不一致", group.statusDisplayName)
    }

    /**
     * 场景：Codex 与 Cursor 都有展示名称相同的 MCP 配置关系。
     * 预期：MCP 不因名称相同跨工具汇总，避免隐藏两个宿主不同的配置入口和优先级。
     */
    @Test
    fun `keeps mcp relations isolated by tool`() {
        val relations = EffectiveConfigurationComparisonService().compare(
            userEnvironment(
                userArtifact(
                    "MCP 配置",
                    ArtifactType.MCP,
                    setOf(ToolType.CODEX),
                    null,
                    "C:/Users/test/.codex/config.toml",
                ),
                userArtifact(
                    "MCP 配置",
                    ArtifactType.MCP,
                    setOf(ToolType.CURSOR),
                    null,
                    "C:/Users/test/.cursor/mcp.json",
                ),
            ),
            null,
        )

        assertEquals(2, EffectiveConfigurationGroupingService.group(relations).size)
    }

    /** 构造不含位置问题的用户环境内存快照。 */
    private fun userEnvironment(vararg artifacts: UserConfigurationArtifact): UserEnvironmentScanResult =
        UserEnvironmentScanResult(
            userHome = Path.of("C:/Users/test"),
            artifacts = artifacts.toList(),
            locations = emptyList(),
            issues = emptyList(),
            durationMillis = 1,
        )

    /** 构造一个允许多工具共享同一物理路径的用户来源。 */
    private fun userArtifact(
        name: String,
        type: ArtifactType,
        tools: Set<ToolType>,
        fingerprint: String?,
        path: String,
    ): UserConfigurationArtifact = UserConfigurationArtifact(
        name = name,
        type = type,
        tools = tools,
        path = Path.of(path),
        contentFingerprint = fingerprint,
        recognitionReason = "测试用户级来源",
    )

    /** 构造最小项目扫描快照。 */
    private fun projectScan(vararg artifacts: DiscoveredArtifact): ProjectScanResult = ProjectScanResult(
        projectRoot = Path.of("D:/workspace/project"),
        artifacts = artifacts.toList(),
        issues = emptyList(),
        scannedFileCount = artifacts.size,
        durationMillis = 1,
    )

    /** 构造不访问磁盘的项目物理来源。 */
    private fun projectArtifact(
        name: String,
        type: ArtifactType,
        tool: ToolType,
        checksum: String,
        relativePath: String,
    ): DiscoveredArtifact = DiscoveredArtifact(
        name = name,
        type = type,
        tool = tool,
        scope = ArtifactScope.PROJECT,
        path = Path.of("D:/workspace/project").resolve(relativePath),
        checksum = checksum,
        recognitionReason = "测试项目来源",
    )
}
