package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup
import java.util.Locale

/**
 * 把用户级物理配置聚合为主列表使用的逻辑配置。
 *
 * Skill 与 MCP 分别按“类型 + 规范化名称”跨工具合并；同名但位于多个用户目录的来源不会被删除，
 * 而是保留在 [UserConfigurationArtifactGroup.sources]。Rule 的同名文件可能在不同工具中具有完全
 * 不同的加载和覆盖语义，因此继续按物理路径独立展示，禁止仅凭名称猜测等价关系。
 *
 * 本服务只处理内存快照，不读取文件、不解析密钥、不写 SQLite，也不改变项目级生效关系。
 */
object UserConfigurationGroupingService {
    /**
     * 返回按类型、名称稳定排序的用户级逻辑配置。
     *
     * @param artifacts 用户环境扫描得到的物理来源；允许为空。
     * @return Skill/MCP 已跨工具聚合、Rule 保持物理隔离的不可变列表。
     */
    fun group(artifacts: List<UserConfigurationArtifact>): List<UserConfigurationArtifactGroup> =
        artifacts.groupBy(::logicalIdentity)
            .values
            .map { sources ->
                val sortedSources = sources.sortedWith(
                    compareBy<UserConfigurationArtifact>(
                        { source -> source.tools.minOfOrNull(ToolType::ordinal) ?: Int.MAX_VALUE },
                        { source -> source.path.toString().lowercase(Locale.ROOT) },
                    ),
                )
                UserConfigurationArtifactGroup(
                    name = sortedSources.first().name,
                    type = sortedSources.first().type,
                    sources = sortedSources,
                )
            }
            .sortedWith(
                compareBy<UserConfigurationArtifactGroup>(
                    { group -> group.type.ordinal },
                    { group -> group.name.lowercase(Locale.ROOT) },
                ),
            )

    /**
     * 构造只用于本次内存聚合的身份键。
     *
     * Skill/MCP 名称按 Locale.ROOT 处理大小写和首尾空白；Rule 加入规范化绝对路径，使两个工具下
     * 偶然同名的规则不会合并。扫描服务已经保证路径位于用户目录内且不是符号链接。
     */
    private fun logicalIdentity(artifact: UserConfigurationArtifact): String = when (artifact.type) {
        ArtifactType.SKILL,
        ArtifactType.MCP,
        -> "${artifact.type.name}:${normalizeName(artifact.name)}"
        ArtifactType.RULE ->
            "${artifact.type.name}:${artifact.path.toAbsolutePath().normalize().toString().lowercase(Locale.ROOT)}"
    }

    /** 跨 Windows/macOS/Linux 稳定的逻辑名称规范化。 */
    private fun normalizeName(value: String): String = value.trim().lowercase(Locale.ROOT)
}
