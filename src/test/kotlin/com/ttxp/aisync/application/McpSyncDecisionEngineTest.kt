package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证 MCP 保留未知字段后中央/目标 Hash 可以不同，但仍能执行可靠的三方漂移判断。 */
class McpSyncDecisionEngineTest {
    /**
     * 场景：上次写入因保留目标未知字段而形成不同的中央 Hash 和目标 Hash。
     * 预期：双方保持各自基线时为 IN_SYNC；之后可准确区分仅中央变化、仅项目变化和双边变化。
     */
    @Test
    fun `supports distinct central and target baseline hashes`() {
        val baseline = SyncBaseline("subscription", "revision", "central-v1", "target-v1-with-extra", Instant.EPOCH)

        assertDecision("central-v1", "target-v1-with-extra", baseline, SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
        assertDecision("central-v2", "target-v1-with-extra", baseline, SyncOperationType.UPDATE, SyncState.OUTDATED)
        assertDecision("central-v1", "target-local-change", baseline, SyncOperationType.CONFLICT, SyncState.LOCAL_MODIFIED)
        assertDecision("central-v2", "target-local-change", baseline, SyncOperationType.CONFLICT, SyncState.CONFLICT)
    }

    /** 调用纯策略并同时断言顶层操作和细分状态。 */
    private fun assertDecision(
        central: String,
        target: String?,
        baseline: SyncBaseline?,
        expectedOperation: SyncOperationType,
        expectedState: SyncState,
    ) {
        val decision = McpSyncDecisionEngine.decide(central, target, baseline)
        assertEquals(expectedOperation, decision.operationType)
        assertEquals(expectedState, decision.state)
    }
}
