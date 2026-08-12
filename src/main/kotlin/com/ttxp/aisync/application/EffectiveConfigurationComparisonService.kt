package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.EffectiveArtifactRelation
import com.ttxp.aisync.domain.EffectiveArtifactState
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import java.util.Locale

/**
 * 将用户级只读快照与一个项目扫描快照组合为可解释的生效关系。
 *
 * 本服务只进行内存分组与状态判断，不读取文件、不写数据库，也不产生同步计划。Skill、MCP、Rule
 * 采用各自规则：
 * - Skill 以“工具 + 规范化名称”匹配，并使用安全内容指纹判断一致或漂移；
 * - MCP 以工具为粒度匹配配置入口，Codex 标记项目级覆盖；Cursor 优先级未公开、Claude 用户文件
 *   又混有 local 作用域，因此两者标记检查；
 * - Rule 以“工具 + 入口文件名”匹配，用户与项目规则通常共同加载，不套用 MCP 的覆盖语义。
 *
 * 这种隔离避免把所有资源粗暴归结为“同名即冲突”，也不会把文件级展示状态误当成可执行覆盖授权。
 */
class EffectiveConfigurationComparisonService {
    /**
     * 计算一个项目当前可观察到的用户级/项目级关系。
     *
     * @param userEnvironment 用户级扫描快照；尚未加载时可为 `null`，此时只返回项目级关系。
     * @param projectScan 项目扫描缓存；尚未扫描时可为 `null`，此时只返回用户级关系。
     * @return 按类型、名称、工具稳定排序的不可变关系列表。共享用户 Skill 会按实际工具展开，但同一
     * 工具、同一逻辑身份下的多个兼容物理副本保留在同一 relation 的 sources 列表中。
     */
    fun compare(
        userEnvironment: UserEnvironmentScanResult?,
        projectScan: ProjectScanResult?,
    ): List<EffectiveArtifactRelation> {
        val userByKey = linkedMapOf<ArtifactIdentity, MutableList<UserConfigurationArtifact>>()
        userEnvironment?.artifacts.orEmpty().forEach { artifact ->
            artifact.tools.forEach { tool ->
                val key = ArtifactIdentity(artifact.type, tool, logicalIdentity(artifact))
                userByKey.getOrPut(key, ::mutableListOf) += artifact
            }
        }

        val projectByKey = linkedMapOf<ArtifactIdentity, MutableList<DiscoveredArtifact>>()
        projectScan?.artifacts.orEmpty().forEach { artifact ->
            val key = ArtifactIdentity(artifact.type, artifact.tool, logicalIdentity(artifact))
            projectByKey.getOrPut(key, ::mutableListOf) += artifact
        }

        return (userByKey.keys + projectByKey.keys)
            .distinct()
            .map { key ->
                buildRelation(
                    key = key,
                    userSources = userByKey[key].orEmpty(),
                    projectSources = projectByKey[key].orEmpty(),
                )
            }
            .sortedWith(
                compareBy<EffectiveArtifactRelation>({ it.type.ordinal }, { it.name.lowercase(Locale.ROOT) })
                    .thenBy { it.tool.ordinal },
            )
    }

    /** 根据来源是否存在及三类协议差异生成一条关系和解释。 */
    private fun buildRelation(
        key: ArtifactIdentity,
        userSources: List<UserConfigurationArtifact>,
        projectSources: List<DiscoveredArtifact>,
    ): EffectiveArtifactRelation {
        val state = when {
            userSources.isEmpty() -> EffectiveArtifactState.PROJECT_ONLY
            projectSources.isEmpty() -> EffectiveArtifactState.USER_ONLY
            key.type == ArtifactType.SKILL -> compareSkillFingerprints(userSources, projectSources)
            key.type == ArtifactType.RULE -> EffectiveArtifactState.LOADED_TOGETHER
            key.type == ArtifactType.MCP && key.tool == ToolType.CODEX -> EffectiveArtifactState.PROJECT_OVERRIDES
            key.type == ArtifactType.MCP -> EffectiveArtifactState.REQUIRES_REVIEW
            else -> EffectiveArtifactState.REQUIRES_REVIEW
        }
        return EffectiveArtifactRelation(
            name = projectSources.firstOrNull()?.name ?: userSources.first().name,
            type = key.type,
            tool = key.tool,
            userSources = userSources.sortedBy { it.path.toString().lowercase(Locale.ROOT) },
            projectSources = projectSources.sortedBy { it.path.toString().lowercase(Locale.ROOT) },
            state = state,
            explanation = explanationFor(state, key.type, key.tool, userSources.size, projectSources.size),
        )
    }

    /**
     * Skill 只有在两级所有物理副本都具有同一个指纹时才算一致。
     *
     * 如果用户同时保留 `.agents/skills` 与 `.codex/skills` 的同名不同内容副本，即使其中一份碰巧
     * 与项目相同，也仍然标记不一致；否则界面会隐藏用户环境内部已经发生的漂移。
     */
    private fun compareSkillFingerprints(
        userSources: List<UserConfigurationArtifact>,
        projectSources: List<DiscoveredArtifact>,
    ): EffectiveArtifactState {
        val userFingerprints = userSources.mapNotNull(UserConfigurationArtifact::contentFingerprint).toSet()
        val projectFingerprints = projectSources.map(DiscoveredArtifact::checksum).toSet()
        return if (
            userFingerprints.size == 1 &&
            projectFingerprints.size == 1 &&
            userFingerprints.single() == projectFingerprints.single()
        ) {
            EffectiveArtifactState.SAME_CONTENT
        } else {
            EffectiveArtifactState.CONTENT_MISMATCH
        }
    }

    /** 生成不包含正文和密钥的状态解释，供表格详情或后续提示复用。 */
    private fun explanationFor(
        state: EffectiveArtifactState,
        type: ArtifactType,
        tool: ToolType,
        userSourceCount: Int,
        projectSourceCount: Int,
    ): String = when (state) {
        EffectiveArtifactState.USER_ONLY ->
            "仅在用户级位置发现，会被 ${tool.displayName} 的项目会话继承。"
        EffectiveArtifactState.PROJECT_ONLY ->
            "仅在当前项目发现，不存在可匹配的用户级来源。"
        EffectiveArtifactState.SAME_CONTENT ->
            "用户级与项目级 ${type.displayName} 的安全内容指纹一致。"
        EffectiveArtifactState.CONTENT_MISMATCH -> if (tool == ToolType.CLAUDE && type == ArtifactType.SKILL) {
            "用户级 $userSourceCount 份与项目级 $projectSourceCount 份 Skill 内容不同；Claude Personal Skill 优先。"
        } else {
            "用户级 $userSourceCount 份与项目级 $projectSourceCount 份 Skill 指纹未能收敛到同一内容。"
        }
        EffectiveArtifactState.PROJECT_OVERRIDES ->
            "${tool.displayName} 的项目级 MCP 配置在当前项目中优先于可匹配的用户级配置。"
        EffectiveArtifactState.LOADED_TOGETHER ->
            "${tool.displayName} 会把用户级与项目级 Rule 放入同一生效链，需要避免规则语义重复或冲突。"
        EffectiveArtifactState.REQUIRES_REVIEW ->
            "当前无法仅凭文件级扫描证明 ${tool.displayName} 的两级 ${type.displayName} 优先关系，请在产品设置中核对。"
    }

    /** 用户级制品的稳定逻辑身份；MCP 每个工具只有一个配置入口关系。 */
    private fun logicalIdentity(artifact: UserConfigurationArtifact): String = when (artifact.type) {
        ArtifactType.SKILL -> normalizeName(artifact.name)
        ArtifactType.MCP -> MCP_CONFIGURATION_IDENTITY
        ArtifactType.RULE -> ruleIdentity(artifact.tools.singleOrNull(), artifact.path.fileName.toString())
    }

    /** 项目级制品的稳定逻辑身份；Rule 使用实际入口文件名而不是扫描器生成的展示名称。 */
    private fun logicalIdentity(artifact: DiscoveredArtifact): String = when (artifact.type) {
        ArtifactType.SKILL -> normalizeName(artifact.name)
        ArtifactType.MCP -> MCP_CONFIGURATION_IDENTITY
        ArtifactType.RULE -> ruleIdentity(artifact.tool, artifact.path.fileName.toString())
    }

    /** Codex 用户 override 与项目 AGENTS.md 属于同一 Guidance 生效链，其它 Rule 使用真实文件名。 */
    private fun ruleIdentity(tool: ToolType?, fileName: String): String {
        val normalized = normalizeName(fileName)
        return if (
            tool == ToolType.CODEX &&
            normalized in setOf("agents.md", "agents.override.md")
        ) {
            CODEX_GUIDANCE_IDENTITY
        } else {
            normalized
        }
    }

    /** Windows 目录及制品名称按大小写不敏感方式比较，并去掉偶然的首尾空白。 */
    private fun normalizeName(value: String): String = value.trim().lowercase(Locale.ROOT)

    /** 分组内部键，不向 UI 暴露，避免界面依赖实现细节。 */
    private data class ArtifactIdentity(
        val type: ArtifactType,
        val tool: ToolType,
        val logicalName: String,
    )

    private companion object {
        /** MCP 以 Server 所在配置入口为第一版对照粒度，后续可在安全解析后细化为 Server 级。 */
        const val MCP_CONFIGURATION_IDENTITY = "mcp-configuration"

        /** Codex 同层 override 与普通 AGENTS 文件共享的 Guidance 逻辑身份。 */
        const val CODEX_GUIDANCE_IDENTITY = "codex-guidance"
    }
}
