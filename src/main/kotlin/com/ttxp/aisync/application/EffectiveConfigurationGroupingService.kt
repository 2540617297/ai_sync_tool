package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.EffectiveArtifactGroup
import com.ttxp.aisync.domain.EffectiveArtifactRelation
import java.util.Locale

/**
 * 把具体项目中的工具级生效关系整理为主表逻辑行。
 *
 * Skill 按“类型 + 规范化名称”跨工具汇总；MCP 和 Rule 暂时保留工具维度，因为 MCP 配置入口及
 * Rule 加载链的跨工具协议并不等价，不能为了减少行数而误合并。该服务只处理内存快照，不改变
 * [EffectiveConfigurationComparisonService] 的逐工具判断，也不产生同步授权。
 */
object EffectiveConfigurationGroupingService {
    /**
     * 返回具体项目主表使用的稳定汇总列表。
     *
     * @param relations 逐工具生效关系。
     * @return 同名 Skill 已跨工具汇总，其它类型保持工具隔离的不可变列表。
     */
    fun group(relations: List<EffectiveArtifactRelation>): List<EffectiveArtifactGroup> =
        relations.groupBy(::groupIdentity)
            .values
            .map { members ->
                val sorted = members.sortedBy { relation -> relation.tool.ordinal }
                EffectiveArtifactGroup(
                    name = sorted.first().name,
                    type = sorted.first().type,
                    relations = sorted,
                )
            }
            .sortedWith(
                compareBy<EffectiveArtifactGroup>(
                    { group -> group.type.ordinal },
                    { group -> group.name.lowercase(Locale.ROOT) },
                ),
            )

    /** Skill 跨工具共用逻辑名称；MCP/Rule 加入工具，继续保持现有协议隔离。 */
    private fun groupIdentity(relation: EffectiveArtifactRelation): String = when (relation.type) {
        ArtifactType.SKILL -> "SKILL:${normalize(relation.name)}"
        ArtifactType.MCP,
        ArtifactType.RULE,
        -> "${relation.type}:${relation.tool}:${normalize(relation.name)}"
    }

    /** 使用稳定 Locale 处理 Windows 常见的大小写差异和偶然首尾空白。 */
    private fun normalize(value: String): String = value.trim().lowercase(Locale.ROOT)
}
