package com.ttxp.aisync.application

/**
 * 管理 Skill 版本对比的显式复选顺序。
 *
 * 面向新人的用途说明：这是“制品库”页面里勾选项目级或用户级副本准备“对比所选”时，背后的选择状态
 * 管理逻辑。这是一个典型的“纯策略类”——不持有任何状态，每次调用都把“当前选择状态”和
 * “这次用户做了什么操作”一起传进来，返回“新的选择状态”，调用方（Compose 界面的状态）
 * 负责保存返回结果。这样界面代码只需要保存一个 `List<String>`，具体“怎么处理勾选/取消勾选”
 * 的规则细节不需要界面关心。
 *
 * 列表顺序具有业务含义：第一项显示在 Diff 左侧，第二项显示在右侧，因此不能使用无序 Set。
 * 也就是说，用户先勾选 A 再勾选 B，对比窗口里 A 在左、B 在右；如果顺序反过来勾选，
 * 左右位置也会相应互换——这正是 README 里“勾选顺序决定左右位置”的实现依据。
 *
 * 选择列表不在勾选时限制数量：用户可以先明确勾选多个候选，再由“对比所选”操作校验
 * 必须恰好为两个。这能让错误状态可见且可解释，避免第三次勾选被静默拒绝。
 */
object SkillVariantSelectionPolicy {
    /**
     * 应用一次复选状态变化。
     *
     * @param current 当前按勾选顺序排列的唯一副本键，数量不受此策略限制。
     * @param key 本次操作的稳定副本键，不能为空。
     * @param checked true 表示勾选，false 表示取消。
     * @return 更新后的勾选顺序；重复勾选/取消保持幂等。
     * @throws IllegalArgumentException current 包含重复项或 key 为空时抛出。
     *
     * 处理顺序（依次判断，命中即返回）：
     * 1. 取消勾选：直接从列表里移除该 key，不受上限限制。
     * 2. 已经选中又再次勾选：视为无操作（幂等），直接原样返回。
     * 3. 新勾选：追加到列表末尾，前两项顺序即为有效 Diff 的左右显示顺序。
     */
    fun toggle(current: List<String>, key: String, checked: Boolean): List<String> {
        // 先校验调用方传入的“当前状态”本身合法，防止 UI 状态损坏后产生重复候选。
        require(current.distinct().size == current.size) { "当前 Skill 对比选择包含重复副本。" }
        require(key.isNotBlank()) { "Skill 副本键不能为空。" }
        // 取消勾选：Kotlin 的 `list - element` 会生成去掉该元素的新列表；不在列表中时也安全（幂等）。
        if (!checked) return current - key
        // 重复勾选同一项：保持原顺序不变，避免左右栏因为重复点击而抖动。
        if (key in current) return current
        // 追加到末尾；数量是否恰好为两个由用户点击“对比所选”时校验。
        return current + key
    }
}
