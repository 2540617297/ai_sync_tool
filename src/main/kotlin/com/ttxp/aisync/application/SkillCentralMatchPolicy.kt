package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.SkillOccurrence
import java.util.Locale

/**
 * 判断项目 Skill 副本是否与同名 local 中央制品的当前生效 Revision 完全一致。
 *
 * 面向新人的用途说明：这是“制品库”页面里绿色 “✓ 与中央生效版本一致” 标签背后的判断逻辑。
 * 每个项目副本展示时都会调用一次本方法，如果返回 true，UI 就会渲染这个提示标签，
 * 告诉用户“这份项目里的 Skill 内容，和中央仓库当前生效的版本完全一样，不用操心”。
 *
 * 之所以单独抽成一个策略对象（而不是把判断逻辑直接写进 Compose 界面代码里），
 * 是因为这条判断规则涉及好几个需要同时满足的条件（命名空间、类型、名称、Hash），
 * 集中在一处更容易保证 UI 和未来其它调用方（例如批量检查）看到的判断结果始终一致，
 * 也方便单独写单元测试覆盖每个条件分支。
 */
object SkillCentralMatchPolicy {
    /**
     * 比较项目副本和中央生效内容。
     *
     * @param occurrence 扫描得到的项目 Skill 副本，checksum 必须是完整 SHA-256。
     * @param artifact 同名候选中央制品；不存在时为 `null`。
     * @return 仅当制品属于 local/Skill、规范化名称一致、存在生效版本且完整 Hash 相等时返回 true。
     * 方法没有 IO 和状态副作用，可在 Compose 重组和测试中调用。
     */
    fun matchesActiveRevision(occurrence: SkillOccurrence, artifact: CentralArtifact?): Boolean {
        // 以下四项必须全部成立才显示绿色“与中央生效版本一致”标签；任一项失败即返回 false。
        // 采用“早返回”而不是一个超长布尔表达式，方便入门读者逐步对照 README 中的规则。

        // 1) 必须存在中央制品，且属于 local 命名空间的 Skill（公司命名空间 / 非 Skill 类型不参与此标签）。
        if (artifact == null || artifact.namespace != ArtifactNamespace.LOCAL || artifact.type != ArtifactType.SKILL) {
            return false
        }
        // 2) 名称按“去首尾空白 + 全小写”规范化后必须一致（与中央库入库时的 normalizedName 规则对齐）。
        val normalizedOccurrenceName = occurrence.name.trim().lowercase(Locale.ROOT)
        if (normalizedOccurrenceName != artifact.normalizedName) return false
        // 3) 必须有当前 ACTIVE 的内容 Hash 与 Revision ID；历史 / 未激活 / 已取消 ACTIVE 的制品不打勾。
        val activeHash = artifact.activeContentHash ?: return false
        if (artifact.activeVersionId == null) return false
        // 4) 完整 SHA-256 相等才算内容一致。规范上应为小写；ignoreCase 兼容旧扫描缓存中的大小写差异，
        //    比较的仍是完整 256 位，不会因截断显示而误判。
        return occurrence.checksum.equals(activeHash, ignoreCase = true)
    }
}
