package com.ttxp.aisync.ui.sync

import com.ttxp.aisync.domain.RuleCompatibilityAssessment
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证项目级 Rule 删除弹窗展示规划器给出的具体阻断原因。 */
class RuleRemovalPresentationTest {
    /**
     * 场景：Codex manifest 与同步基线不能证明 Guidance 属于当前订阅。
     * 预期：红字直接展示该身份问题，并明确项目文件未修改，不再退化为笼统安全提示。
     */
    @Test
    fun `shows concrete planner warning for unmanaged removal`() {
        val message = ruleRemovalBlockingMessage(
            operation(
                state = SyncState.UNMANAGED,
                warnings = listOf(
                    "将原子移除 Codex Guidance，并清理能够精确证明的 AGENTS 引用和 manifest 条目。",
                    "manifest 或同步基线无法证明该 Guidance 由当前订阅部署，禁止删除。",
                ),
            ),
        )

        assertEquals(
            "不能删除：manifest 或同步基线无法证明该 Guidance 由当前订阅部署，禁止删除；项目文件未修改。",
            message,
        )
    }

    /** warning 缺失时应按状态明确指出本地修改，而不是显示无原因的通用错误。 */
    @Test
    fun `falls back to local modification state`() {
        assertEquals(
            "不能删除：项目 Rule 内容相对最后成功同步基线已被修改；项目文件未修改。",
            ruleRemovalBlockingMessage(operation(SyncState.LOCAL_MODIFIED, emptyList())),
        )
    }

    /** 只有 Codex AGENTS 人工改写阻断才展示编辑入口，普通本地 Rule 修改不能借此绕过安全门。 */
    @Test
    fun `offers agents editor only for rewritten codex reference`() {
        assertTrue(canEditAgentsForRuleRemoval(operation(
            SyncState.UNMANAGED,
            listOf("AGENTS 中的 Rule 引用已被人工改写，删除操作拒绝留下悬空引用。"),
        )))
        assertFalse(canEditAgentsForRuleRemoval(operation(
            SyncState.LOCAL_MODIFIED,
            listOf("项目 Guidance 相对同步基线已被修改，禁止直接删除。"),
        )))
    }

    /** 构造只用于展示层的最小删除操作，Hash 不参与本单元测试。 */
    private fun operation(state: SyncState, warnings: List<String>) = RuleSyncPlanOperation(
        subscriptionId = "subscription-1",
        artifactId = "artifact-1",
        artifactName = "java-dev-standards",
        targetTool = ToolType.CODEX,
        targetPath = Path.of("project/.codex/guidance/java-dev-standards.md"),
        activeVersionId = "revision-1",
        operationType = SyncOperationType.DELETE,
        state = state,
        centralHash = "central",
        desiredTargetHash = "",
        targetHash = "target",
        baselineCentralHash = "baseline-central",
        baselineTargetHash = "target",
        compatibility = RuleCompatibilityAssessment(true, emptyList()),
        warnings = warnings,
        managementMode = RuleTargetManagementMode.REFERENCED_GUIDANCE,
        executionSupported = false,
    )
}
