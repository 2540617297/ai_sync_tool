package com.ttxp.aisync.ui.sync

import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.RuleTargetManagementMode
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType

/**
 * 生成项目级 Rule 删除按钮被阻断时的准确用户提示。
 *
 * 规划器的 warning 同时包含操作说明和安全阻断原因；本函数优先选择最后一条非说明性 warning，确保
 * manifest 身份缺失、目标本地修改、旧协议不支持等真实原因直接出现在红字中。warning 不完整时再按
 * 同步状态回退，避免界面退化成无法行动的笼统提示。
 *
 * @param operation 删除确认窗口中的单条只读计划；null 表示计划没有返回唯一操作。
 * @return 可直接展示的完整红色提示，始终明确项目文件尚未修改。
 */
internal fun ruleRemovalBlockingMessage(operation: RuleSyncPlanOperation?): String {
    if (operation == null) return "不能删除：未生成唯一的 Rule 删除计划；项目文件未修改。"
    val detailedReason = operation.warnings.asReversed().firstOrNull { warning ->
        INFORMATIONAL_WARNING_PREFIXES.none { prefix -> warning.startsWith(prefix) }
    }
    val reason = detailedReason ?: when (operation.state) {
        SyncState.LOCAL_MODIFIED -> "项目 Rule 内容相对最后成功同步基线已被修改"
        SyncState.CONFLICT -> "中央内容、项目现场或删除身份存在冲突"
        SyncState.UNMANAGED -> "缺少能够证明该项目 Rule 由当前订阅部署的可信基线"
        SyncState.MISSING -> "目标内容已经缺失，但关联清理条件不完整"
        SyncState.IN_SYNC,
        SyncState.OUTDATED,
        -> "删除协议的必要安全条件未满足"
    }
    return "不能删除：${reason.trim().trimEnd('。', '；')}；项目文件未修改。"
}

/** 只有 Codex 引用被人工改写导致的阻断，才展示应用内 AGENTS 编辑入口。 */
internal fun canEditAgentsForRuleRemoval(operation: RuleSyncPlanOperation?): Boolean =
    operation?.targetTool == ToolType.CODEX &&
        operation.managementMode == RuleTargetManagementMode.REFERENCED_GUIDANCE &&
        !operation.executionSupported &&
        operation.warnings.any { warning ->
            warning.contains("AGENTS") && (warning.contains("人工") || warning.contains("多份"))
        }

/** 这些 warning 解释预期动作，不是按钮被禁用的原因。 */
private val INFORMATIONAL_WARNING_PREFIXES = listOf(
    "将只移除",
    "将原子移除",
    "将只删除",
    "删除成功后",
    "执行前会",
)
