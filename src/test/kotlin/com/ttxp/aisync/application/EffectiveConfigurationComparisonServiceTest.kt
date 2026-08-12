package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.EffectiveArtifactState
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证用户级与项目级关系计算严格区分 Skill、MCP、Rule 的协议语义。
 *
 * 所有输入均为内存快照和虚拟路径；测试不访问文件系统，也不创建同步计划或写项目文件。
 */
class EffectiveConfigurationComparisonServiceTest {
    /**
     * 场景：同名 Skill 一致/漂移、Codex MCP 两级共存、Codex Rule 两级共存。
     * 预期：Skill 依据指纹区分一致与不一致；MCP 标记项目覆盖；Rule 标记同时加载。
     */
    @Test
    fun `compare applies type specific relation semantics`() {
        val user = userEnvironment(
            userArtifact("same-skill", ArtifactType.SKILL, ToolType.CODEX, "same", ".agents/skills/same-skill"),
            userArtifact("drifted-skill", ArtifactType.SKILL, ToolType.CODEX, "user", ".agents/skills/drifted-skill"),
            userArtifact("Codex MCP 配置", ArtifactType.MCP, ToolType.CODEX, null, ".codex/config.toml"),
            userArtifact("AGENTS.md", ArtifactType.RULE, ToolType.CODEX, "user-rule", ".codex/AGENTS.md"),
        )
        val project = projectScan(
            projectArtifact("same-skill", ArtifactType.SKILL, ToolType.CODEX, "same", ".agents/skills/same-skill"),
            projectArtifact("drifted-skill", ArtifactType.SKILL, ToolType.CODEX, "project", ".agents/skills/drifted-skill"),
            projectArtifact("Codex MCP 配置", ArtifactType.MCP, ToolType.CODEX, "project-mcp", ".codex/config.toml"),
            projectArtifact("项目根规则", ArtifactType.RULE, ToolType.CODEX, "project-rule", "AGENTS.md"),
        )

        val relations = EffectiveConfigurationComparisonService().compare(user, project)

        assertEquals(
            EffectiveArtifactState.SAME_CONTENT,
            relations.single { it.name == "same-skill" }.state,
        )
        assertEquals(
            EffectiveArtifactState.CONTENT_MISMATCH,
            relations.single { it.name == "drifted-skill" }.state,
        )
        assertEquals(
            EffectiveArtifactState.PROJECT_OVERRIDES,
            relations.single { it.type == ArtifactType.MCP }.state,
        )
        assertEquals(
            EffectiveArtifactState.LOADED_TOGETHER,
            relations.single { it.type == ArtifactType.RULE }.state,
        )
    }

    /**
     * 场景：Cursor MCP 两级同时存在，另有只在用户级与只在项目级的 Skill。
     * 预期：Cursor 优先级不能凭文件级扫描猜测，标记需要检查；两个单侧 Skill 保持明确来源状态。
     */
    @Test
    fun `compare preserves unknown cursor precedence and one sided sources`() {
        val user = userEnvironment(
            userArtifact("Cursor MCP 配置", ArtifactType.MCP, ToolType.CURSOR, null, ".cursor/mcp.json"),
            userArtifact("user-only", ArtifactType.SKILL, ToolType.CURSOR, "user-only", ".cursor/skills/user-only"),
        )
        val project = projectScan(
            projectArtifact("Cursor MCP 配置", ArtifactType.MCP, ToolType.CURSOR, "project-mcp", ".cursor/mcp.json"),
            projectArtifact("project-only", ArtifactType.SKILL, ToolType.CURSOR, "project-only", ".cursor/skills/project-only"),
        )

        val relations = EffectiveConfigurationComparisonService().compare(user, project)

        assertEquals(
            EffectiveArtifactState.REQUIRES_REVIEW,
            relations.single { it.type == ArtifactType.MCP }.state,
        )
        assertEquals(
            EffectiveArtifactState.USER_ONLY,
            relations.single { it.name == "user-only" }.state,
        )
        assertEquals(
            EffectiveArtifactState.PROJECT_ONLY,
            relations.single { it.name == "project-only" }.state,
        )
    }

    /** 构造不含位置问题的用户环境快照。 */
    private fun userEnvironment(vararg artifacts: UserConfigurationArtifact): UserEnvironmentScanResult =
        UserEnvironmentScanResult(
            userHome = Path.of("C:/Users/test"),
            artifacts = artifacts.toList(),
            locations = emptyList(),
            issues = emptyList(),
            durationMillis = 1,
        )

    /** 构造单工具用户制品；MCP 的 fingerprint 参数必须为 `null`。 */
    private fun userArtifact(
        name: String,
        type: ArtifactType,
        tool: ToolType,
        fingerprint: String?,
        relativePath: String,
    ): UserConfigurationArtifact = UserConfigurationArtifact(
        name = name,
        type = type,
        tools = setOf(tool),
        path = Path.of("C:/Users/test").resolve(relativePath),
        contentFingerprint = fingerprint,
        recognitionReason = "测试用户级配置",
    )

    /** 构造最小项目扫描快照。 */
    private fun projectScan(vararg artifacts: DiscoveredArtifact): ProjectScanResult = ProjectScanResult(
        projectRoot = Path.of("D:/workspace/project"),
        artifacts = artifacts.toList(),
        issues = emptyList(),
        scannedFileCount = artifacts.size,
        durationMillis = 1,
    )

    /** 构造项目级制品；路径只用于逻辑身份，不访问磁盘。 */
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
        recognitionReason = "测试项目级配置",
    )
}
