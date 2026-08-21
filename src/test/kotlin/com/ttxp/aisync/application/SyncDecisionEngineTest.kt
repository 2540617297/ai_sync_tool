package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证三方 Hash 决策矩阵。
 *
 * 测试只调用纯函数，不访问文件系统；每个用例明确中央、目标和基线变化组合，防止安全策略回归。
 */
class SyncDecisionEngineTest {
    /** 目标不存在时应建议 CREATE 并标记 MISSING，不能误判为已同步。 */
    @Test
    fun `missing target creates missing operation`() {
        val decision = SyncDecisionEngine.decide(hash("central"), targetHash = null, baseline = null)
        assertEquals(SyncOperationType.CREATE, decision.operationType)
        assertEquals(SyncState.MISSING, decision.state)
    }

    /** 中央和目标 Hash 相同，即使没有基线也应安全返回 NO_CHANGE。 */
    @Test
    fun `same content is in sync without baseline`() {
        val same = hash("same")
        val decision = SyncDecisionEngine.decide(same, same, baseline = null)
        assertEquals(SyncOperationType.NO_CHANGE, decision.operationType)
        assertEquals(SyncState.IN_SYNC, decision.state)
    }

    /** 首次订阅已有不同目标内容时来源未知，必须返回 UNMANAGED 冲突。 */
    @Test
    fun `different unmanaged target is conflict`() {
        val decision = SyncDecisionEngine.decide(hash("central"), hash("target"), baseline = null)
        assertEquals(SyncOperationType.CONFLICT, decision.operationType)
        assertEquals(SyncState.UNMANAGED, decision.state)
    }

    /** 只有中央相对基线变化时可安全建议 UPDATE，并标记 OUTDATED。 */
    @Test
    fun `central-only change is outdated update`() {
        val old = hash("old")
        val baseline = baseline(old, old)
        val decision = SyncDecisionEngine.decide(hash("new"), old, baseline)
        assertEquals(SyncOperationType.UPDATE, decision.operationType)
        assertEquals(SyncState.OUTDATED, decision.state)
    }

    /** 只有项目相对基线变化时默认阻断并标记 LOCAL_MODIFIED，后续是否覆盖由逐项授权安全门决定。 */
    @Test
    fun `target-only change is local modified conflict`() {
        val old = hash("old")
        val decision = SyncDecisionEngine.decide(old, hash("local"), baseline(old, old))
        assertEquals(SyncOperationType.CONFLICT, decision.operationType)
        assertEquals(SyncState.LOCAL_MODIFIED, decision.state)
    }

    /** 中央和项目都相对基线变化时必须进入三方冲突。 */
    @Test
    fun `both sides changed is conflict`() {
        val old = hash("old")
        val decision = SyncDecisionEngine.decide(hash("central-new"), hash("local-new"), baseline(old, old))
        assertEquals(SyncOperationType.CONFLICT, decision.operationType)
        assertEquals(SyncState.CONFLICT, decision.state)
    }

    /** 构造格式正确但内容可读的 64 位测试 Hash，避免决策用例依赖真实文件计算。 */
    private fun hash(seed: String): String = seed.padEnd(64, '_').take(64)

    /** 构造一次成功同步基线；版本 ID 在纯决策中仅用于保持领域对象完整。 */
    private fun baseline(centralHash: String, targetHash: String): SyncBaseline = SyncBaseline(
        subscriptionId = "subscription",
        artifactVersionId = "version",
        centralHash = centralHash,
        targetHash = targetHash,
        syncedAt = Instant.EPOCH,
    )
}
