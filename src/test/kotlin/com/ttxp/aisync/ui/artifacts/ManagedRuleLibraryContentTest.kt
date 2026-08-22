package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.domain.DiscoveredRuleGroup
import com.ttxp.aisync.domain.DiscoveredRuleLibraryState
import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleOccurrence
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Rule 详情“项目”页签的中央关联和风险 Tips 判定，不启动 Compose 窗口或读取文件。 */
class ManagedRuleLibraryContentTest {
    /**
     * 场景：中央 Rule 主表需要像 MCP 一样直接展示三端用户级同步状态。
     * 预期：三个 Global 列位于中央身份列之后，项目与中央生效状态仍保留且不会被混用。
     */
    @Test
    fun `rule table exposes per tool user sync columns`() {
        assertEquals(
            listOf(
                "Rule 名称",
                "类型",
                "SHA-256",
                "Codex Global",
                "Cursor Global",
                "Claude Global",
                "项目",
                "状态",
            ),
            RuleLibraryTableHeaders,
        )
    }

    /**
     * 场景：Rule 项目发现采用与 MCP 一致的逻辑分组层级，并允许从详情导航预填查询。
     * 预期：名称、工具、项目和物理路径均能命中对应分组；空白查询保持服务层原始顺序。
     */
    @Test
    fun `filters rule discoveries using name tool project and path`() {
        val cursor = group(
            centralArtifactId = "central-cursor",
            state = DiscoveredRuleLibraryState.SAME_AS_CENTRAL,
            projectName = "TM08",
            tool = ToolType.CURSOR,
        )
        val codex = group(
            centralArtifactId = "central-codex",
            state = DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL,
            projectName = "TM01",
            tool = ToolType.CODEX,
        )
        val groups = groupRuleDiscoveries(listOf(cursor, codex))
        val cursorLogical = groups.single { ToolType.CURSOR in it.tools }
        val codexLogical = groups.single { ToolType.CODEX in it.tools }

        assertEquals(groups, filterDiscoveredRules(groups, "REVIEW"))
        assertEquals(listOf(codexLogical), filterDiscoveredRules(groups, "codex"))
        assertEquals(listOf(cursorLogical), filterDiscoveredRules(groups, "tm08"))
        assertEquals(listOf(codexLogical), filterDiscoveredRules(groups, "guidance"))
        assertEquals(groups, filterDiscoveredRules(groups, " "))
    }

    /**
     * 场景：同一个中央 Rule 已分别投影为 Codex Guidance、Cursor MDC 和 Claude Markdown，三个文件
     * 因格式元数据不同具有不同 Hash。
     * 预期：项目发现只生成一个逻辑标题，工具和三个真实目标 Hash 均保留在第二层，不能按 Hash 拆组。
     */
    @Test
    fun `groups different tool hashes by central rule identity`() {
        val codex = group("central-review", DiscoveredRuleLibraryState.SAME_AS_CENTRAL, "A06", ToolType.CODEX)
        val cursor = group("central-review", DiscoveredRuleLibraryState.SAME_AS_CENTRAL, "A07", ToolType.CURSOR)
        val claude = group("central-review", DiscoveredRuleLibraryState.SAME_AS_CENTRAL, "A08", ToolType.CLAUDE)

        val logical = groupRuleDiscoveries(listOf(cursor, claude, codex)).single()

        assertEquals(setOf(ToolType.CODEX, ToolType.CURSOR, ToolType.CLAUDE), logical.tools)
        assertEquals(3, logical.variants.size)
        assertEquals(3, logical.variants.mapTo(linkedSetOf(), DiscoveredRuleGroup::sourceChecksum).size)
        assertEquals(DiscoveredRuleLibraryState.SAME_AS_CENTRAL, logical.state)

        val mixedState = groupRuleDiscoveries(
            listOf(codex, cursor.copy(state = DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL)),
        ).single()
        assertEquals(
            DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL,
            mixedState.state,
            "任一工具目标有差异时，逻辑标题必须优先提示风险。",
        )
    }

    /**
     * 未关联来源只有名称和公共正文都相同才保守合并；同名不同正文保持两个逻辑组，避免猜测等价性。
     */
    @Test
    fun `groups unmanaged cross tool rules only when common body matches`() {
        val codex = group(null, DiscoveredRuleLibraryState.NOT_IMPORTED, "A06", ToolType.CODEX)
        val cursor = group(null, DiscoveredRuleLibraryState.NOT_IMPORTED, "A07", ToolType.CURSOR)
        val changedClaude = group(
            centralArtifactId = null,
            state = DiscoveredRuleLibraryState.NOT_IMPORTED,
            projectName = "A08",
            tool = ToolType.CLAUDE,
            commonBody = "# Changed review",
        )

        val logical = groupRuleDiscoveries(listOf(codex, cursor, changedClaude))

        assertEquals(2, logical.size)
        assertEquals(2, logical.single { it.variants.size == 2 }.tools.size)
        assertEquals(setOf(ToolType.CLAUDE), logical.single { it.variants.size == 1 }.tools)
    }

    /** 只有具有关联中央 ACTIVE 的一致/差异分组可以执行同工具目标投影对比。 */
    @Test
    fun `enables central comparison only for active related rule groups`() {
        val same = group("central-a", DiscoveredRuleLibraryState.SAME_AS_CENTRAL, "project-a")
        val different = group("central-a", DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL, "project-a")
        val inactive = group("central-a", DiscoveredRuleLibraryState.CENTRAL_INACTIVE, "project-a")
        val unrelated = group(null, DiscoveredRuleLibraryState.NOT_IMPORTED, "project-a")

        assertTrue(ruleDiscoveryCanCompareWithCentral(same))
        assertTrue(ruleDiscoveryCanCompareWithCentral(different))
        assertFalse(ruleDiscoveryCanCompareWithCentral(inactive))
        assertFalse(ruleDiscoveryCanCompareWithCentral(unrelated))
    }

    /**
     * 场景：发现列表同时包含当前中央 Rule 的一致、差异来源，以及属于另一个中央 Rule 的来源。
     * 预期：详情只展示稳定 ID 精确关联的两个来源；存在内容差异时项目页签显示风险 Tips。
     */
    @Test
    fun `maps exact central rule project references and reports differences`() {
        val same = group("central-a", DiscoveredRuleLibraryState.SAME_AS_CENTRAL, "project-a")
        val different = group("central-a", DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL, "project-b")
        val unrelated = group("central-b", DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL, "project-c")

        val references = ruleProjectReferences(listOf(unrelated, different, same), "central-a")

        assertEquals(listOf("project-a", "project-b"), references.map { it.occurrence.projectName })
        assertTrue(ruleProjectsTabHasWarningTip(references))
        assertFalse(ruleProjectsTabHasWarningTip(ruleProjectReferences(listOf(same), "central-a")))
        assertTrue(
            ruleProjectsTabHasWarningTip(
                ruleProjectReferences(
                    listOf(group("central-a", DiscoveredRuleLibraryState.CENTRAL_INACTIVE, "project-a")),
                    "central-a",
                ),
            ),
        )
        assertTrue(ruleProjectReferences(listOf(same), null).isEmpty())
    }

    /** 构造只用于展示关系判断的最小项目 Rule；路径和正文不会被测试读取。 */
    private fun group(
        centralArtifactId: String?,
        state: DiscoveredRuleLibraryState,
        projectName: String,
        tool: ToolType = ToolType.CURSOR,
        commonBody: String = "# Review",
    ): DiscoveredRuleGroup {
        val path = when (tool) {
            ToolType.CODEX -> Path.of("C:/$projectName/.codex/guidance/review.md")
            ToolType.CURSOR -> Path.of("C:/$projectName/.cursor/rules/review.mdc")
            ToolType.CLAUDE -> Path.of("C:/$projectName/.claude/rules/review.md")
        }
        val occurrence = RuleOccurrence(
            projectId = "$projectName-id",
            projectName = projectName,
            name = "review",
            tool = tool,
            sourcePath = path,
            sourceChecksum = projectName.padEnd(64, '0').take(64),
            document = RuleDocument(
                name = "review",
                tool = tool,
                sourcePath = path,
                commonBody = commonBody,
                overlay = when (tool) {
                    ToolType.CODEX -> RuleToolOverlay.Codex(path.parent)
                    ToolType.CURSOR -> RuleToolOverlay.Cursor(null, emptyList(), null, emptyMap())
                    ToolType.CLAUDE -> RuleToolOverlay.Claude(false, emptyList(), emptyMap())
                },
                originalText = commonBody,
            ),
            warnings = emptyList(),
        )
        return DiscoveredRuleGroup(
            name = "review",
            tool = tool,
            sourceChecksum = occurrence.sourceChecksum,
            occurrences = listOf(occurrence),
            state = state,
            centralArtifactId = centralArtifactId,
            centralTitle = "Review",
        )
    }
}
