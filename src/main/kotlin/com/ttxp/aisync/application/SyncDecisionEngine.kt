package com.ttxp.aisync.application

import com.ttxp.aisync.domain.SyncBaseline
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState

/**
 * 根据中央、目标和同步基线 Hash 计算保守的同步决策。
 *
 * 面向新人的整体思路：这是整个同步功能里“最核心的判断逻辑”，回答的问题是——
 * “中央仓库里的 Skill、项目目标目录里的文件、以及上一次同步成功时留下的记录”这三份 Hash，
 * 三者两两比较之后，到底应该建议“创建”“更新”“什么都不做”还是“存在冲突需要人工处理”？
 *
 * 三份 Hash 分别是：
 * - `centralHash`：中央仓库当前生效（ACTIVE）版本的内容摘要，代表“应该同步过去的最新内容”。
 * - `targetHash`：项目目标目录当前的内容摘要，代表“项目里实际是什么样”。
 * - `baseline`：上一次同步成功时，中央和目标各自的 Hash 快照，代表“上次同步完成时双方长什么样”。
 *   有了这个基线，才能区分出“是中央变了”还是“是项目被人手动改了”，而不是仅凭两个当前值
 *   就武断得出结论。
 *
 * 该类不访问文件系统或数据库，是同步安全策略的纯函数边界——也就是说，给定同样的三个输入，
 * 永远返回同样的结果，不依赖也不修改任何外部状态。之所以特意把这部分逻辑抽成一个不依赖 IO 的
 * “纯策略类”，而不是揉进 [SyncPlanningService] 里，是为了让这个全项目最需要“绝对正确”的
 * 判断逻辑，可以用最简单的单元测试（直接构造三个字符串传进来）把每一种组合都验证到，
 * 不需要搭建数据库或真实文件才能测试。
 *
 * 任何无法证明可以安全覆盖的场景都返回 [SyncOperationType.CONFLICT]，调用方不得静默转换为更新。
 * 执行层允许用户对 `UNMANAGED` 的具体订阅作一次性接管授权；有可信基线和 Diff 证据的 Skill
 * 本地修改或双边冲突可使用独立的逐项强制覆盖授权，读取失败等无证据冲突仍保持阻断。
 * 这是本类奉行的“保守优先”原则：宁可多打扰用户确认一次，也不能悄悄覆盖已有文件。
 */
object SyncDecisionEngine {
    /**
     * 计算单个订阅的顶层操作与状态。
     *
     * @param centralHash 当前中央 ACTIVE Revision 的 64 位小写 SHA-256，不能为空。
     * @param targetHash 项目目标当前 Hash；路径不存在时为 `null`。
     * @param baseline 最近一次成功同步基线；从未同步时为 `null`。
     * @return [SyncDecision]，只描述建议操作，不产生任何副作用。
     * @throws IllegalArgumentException 当中央 Hash 为空时抛出；Hash 格式完整校验由上游扫描负责。
     *
     * 判断顺序本身就是这个方法的核心算法，按“先处理最简单明确的场景，再处理需要基线才能
     * 区分的复杂场景”排列：
     *
     * ```text
     * 目标不存在？          → CREATE / MISSING（第一步，最容易判断）
     * 目标内容和中央一样？  → NO_CHANGE / IN_SYNC（第二步，不需要基线也能确定）
     * 没有同步过（无基线）？→ CONFLICT / UNMANAGED（第三步，无法追溯历史，保守处理）
     * 有基线，比较谁变了：
     *   只有中央变了        → UPDATE / OUTDATED   （可以安全建议更新）
     *   只有项目变了        → CONFLICT / LOCAL_MODIFIED（本地修改，需人工确认）
     *   两边都变了          → CONFLICT / CONFLICT  （双方都变，必须人工合并）
     *   基线本身不自洽      → CONFLICT / CONFLICT  （异常情况，同样保守阻断）
     * ```
     */
    fun decide(
        centralHash: String,
        targetHash: String?,
        baseline: SyncBaseline?,
    ): SyncDecision {
        require(centralHash.isNotBlank()) { "中央制品 Hash 不能为空" }

        // 目标不存在时建议创建。即使存在历史基线，也只标记 MISSING，实际执行前仍需用户确认。
        if (targetHash == null) {
            return SyncDecision(SyncOperationType.CREATE, SyncState.MISSING)
        }

        // 内容已经一致时无需依赖基线；这也覆盖用户手动复制中央版本的场景。
        if (targetHash == centralHash) {
            return SyncDecision(SyncOperationType.NO_CHANGE, SyncState.IN_SYNC)
        }

        // 首次订阅时已有不同内容，系统无法确认其来源，必须视为未受管冲突。
        // 换句话说：没有基线就没法知道“项目里现在的内容”是不是用户自己写的、
        // 还是历史上从别的地方复制过来的，为了不误删用户已有内容，只能拒绝自动处理。
        if (baseline == null) {
            return SyncDecision(SyncOperationType.CONFLICT, SyncState.UNMANAGED)
        }

        // 有基线时，通过“当前值是否偏离基线”分别判断中央和项目各自“有没有变化”，
        // 由这两个布尔值的四种组合（true/true、true/false、false/true、false/false）
        // 决定最终状态——这正是“三方 Hash 比较”名字的来源：中央当前值、项目当前值、
        // 以及基线，三者两两比较后共同决定结果。
        val centralChanged = centralHash != baseline.centralHash
        val targetChanged = targetHash != baseline.targetHash
        return when {
            centralChanged && !targetChanged -> SyncDecision(SyncOperationType.UPDATE, SyncState.OUTDATED)
            !centralChanged && targetChanged -> SyncDecision(SyncOperationType.CONFLICT, SyncState.LOCAL_MODIFIED)
            centralChanged && targetChanged -> SyncDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
            // 正常成功基线的 centralHash 与 targetHash 应相同；落入此分支表示基线自身不一致，保守阻断。
            // 理论上如果 centralChanged 和 targetChanged 都是 false，说明目标内容没变、
            // 中央内容也没变，但前面已经用 targetHash == centralHash 处理了“完全一致”的情况，
            // 能走到这里意味着基线记录的两个 Hash 本身就不相等（数据异常），因此同样保守阻断。
            else -> SyncDecision(SyncOperationType.CONFLICT, SyncState.CONFLICT)
        }
    }
}

/**
 * 纯决策引擎返回的操作和状态组合。
 *
 * @property operationType 建议的顶层动作（创建/更新/无变化/冲突），供 UI 决定按钮和图标。
 * @property state 更细粒度的语义状态，用于展示给用户的文字说明（如“本地已修改”“未受管”）。
 */
data class SyncDecision(
    val operationType: SyncOperationType,
    val state: SyncState,
)
