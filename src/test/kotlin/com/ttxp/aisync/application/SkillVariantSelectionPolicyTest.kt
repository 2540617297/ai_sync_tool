package com.ttxp.aisync.application

import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证项目副本的显式勾选、取消与顺序保留语义。 */
class SkillVariantSelectionPolicyTest {
    /**
     * 场景：用户主动勾选三个副本，然后取消最先勾选的一项。
     * 预期：第三项不被静默拒绝；取消后仍保留其余项的原勾选顺序，供点击对比时校验。
     */
    @Test
    fun `keeps all explicit selections in checkbox order`() {
        val first = SkillVariantSelectionPolicy.toggle(emptyList(), "first", checked = true)
        val second = SkillVariantSelectionPolicy.toggle(first, "second", checked = true)
        val third = SkillVariantSelectionPolicy.toggle(second, "third", checked = true)

        assertEquals(listOf("first", "second", "third"), third)

        val removed = SkillVariantSelectionPolicy.toggle(third, "first", checked = false)
        val repeated = SkillVariantSelectionPolicy.toggle(removed, "third", checked = true)
        assertEquals(listOf("second", "third"), repeated)
    }
}
