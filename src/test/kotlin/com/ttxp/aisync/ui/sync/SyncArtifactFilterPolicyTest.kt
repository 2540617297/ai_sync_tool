package com.ttxp.aisync.ui.sync

import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证同步中心单选与复选共同驱动“当前订阅”过滤时的优先级规则。 */
class SyncArtifactFilterPolicyTest {
    /**
     * 场景：未勾选任何 Skill，但存在一个高亮选择。
     * 预期：仅返回高亮 Skill，使普通单击可以直接查看它的订阅。
     */
    @Test
    fun `uses highlighted artifact when no checkbox is selected`() {
        assertEquals(setOf("skill-a"), resolveSubscriptionArtifactFilter(emptySet(), "skill-a"))
    }

    /**
     * 场景：用户已勾选两个 Skill，同时又高亮第三个 Skill。
     * 预期：复选集合优先，右侧汇总两个勾选 Skill，不因中间项目授权对象切换而丢失多选过滤。
     */
    @Test
    fun `checked artifacts take precedence over highlighted artifact`() {
        assertEquals(
            setOf("skill-a", "skill-b"),
            resolveSubscriptionArtifactFilter(setOf("skill-a", "skill-b"), "skill-c"),
        )
    }

    /**
     * 场景：中央仓库为空，既没有勾选也没有高亮项。
     * 预期：返回空集合，右侧不会意外展示全部订阅。
     */
    @Test
    fun `returns empty filter when no artifact is available`() {
        assertEquals(emptySet(), resolveSubscriptionArtifactFilter(emptySet(), null))
    }

    /**
     * 场景：MCP 页签勾选多个 Server，同时高亮另一个 Server 用于项目订阅操作。
     * 预期：当前订阅仍按复选集合汇总，行为与 Skill 页签一致但类型状态互不共享。
     */
    @Test
    fun `mcp checkbox filter takes precedence over highlighted server`() {
        assertEquals(
            setOf("mcp-context7", "mcp-postgres"),
            resolveMcpArtifactFilter(setOf("mcp-context7", "mcp-postgres"), "mcp-filesystem"),
        )
    }

    /** MCP 中央库为空时不得回退成“展示所有类型订阅”。 */
    @Test
    fun `mcp filter is empty when no server is available`() {
        assertEquals(emptySet(), resolveMcpArtifactFilter(emptySet(), null))
    }

    /**
     * 场景：Rule 页签复选两条中央规则，同时高亮第三条用于项目授权。
     * 预期：当前订阅仍汇总两条勾选规则，与 Skill/MCP 保持一致且不受高亮切换影响。
     */
    @Test
    fun `rule checkbox filter takes precedence over highlighted rule`() {
        assertEquals(
            setOf("rule-style", "rule-tests"),
            resolveRuleArtifactFilter(setOf("rule-style", "rule-tests"), "rule-security"),
        )
    }

    /** Rule 中央库为空时返回空过滤，不得把其它类型订阅混入当前页签。 */
    @Test
    fun `rule filter is empty when no rule is available`() {
        assertEquals(emptySet(), resolveRuleArtifactFilter(emptySet(), null))
    }
}
