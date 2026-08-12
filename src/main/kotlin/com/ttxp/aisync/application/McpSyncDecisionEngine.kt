package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState

/**
 * MCP Server 专用的三方 Hash 判断策略。
 *
 * MCP 局部写入必须保留目标 Server 的未知字段，因此一次成功同步后的 `centralHash` 与 `targetHash`
 * 允许不同。基线分别记录二者；只要双方都没有偏离各自基线，状态仍是 IN_SYNC。目录型 Skill
 * 要求两侧完全相同，继续使用 [SyncDecisionEngine]，两种策略不可混用。
 */
object McpSyncDecisionEngine {
    /**
     * 根据中央 canonical Hash、目标完整 Server Hash 和上次成功 MCP 基线生成保守决策。
     *
     * @param centralHash 当前中央 ACTIVE Server Hash。
     * @param targetHash 当前目标同名 Server Hash；缺失时为 null。
     * @param baseline 上次成功写入时分别记录的中央/目标 Hash；从未成功同步时为 null。
     * @return 只读决策，不产生文件或数据库副作用。
     */
    fun decide(centralHash: String, targetHash: String?, baseline: SyncBaseline?): SyncDecision {
        require(centralHash.isNotBlank()) { "中央 MCP Hash 不能为空" }
        if (targetHash == null) return SyncDecision(SyncOperationType.CREATE, SyncState.MISSING)
        if (targetHash == centralHash) return SyncDecision(SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
        if (baseline == null) return SyncDecision(SyncOperationType.CONFLICT, SyncState.UNMANAGED)

        val centralChanged = centralHash != baseline.centralHash
        val targetChanged = targetHash != baseline.targetHash
        return when {
            !centralChanged && !targetChanged -> SyncDecision(SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
            centralChanged && !targetChanged -> SyncDecision(SyncOperationType.UPDATE, SyncState.OUTDATED)
            !centralChanged && targetChanged -> SyncDecision(SyncOperationType.CONFLICT, SyncState.LOCAL_MODIFIED)
            else -> SyncDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
        }
    }
}
