package com.ttxp.aisync.application

import com.ttxp.aisync.domain.RuleCompatibilityAssessment
import com.ttxp.aisync.domain.RuleDocument
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.ToolType

/**
 * 在 Rule 跨工具转换前评估作用域和工具专属元数据是否可安全表达。
 *
 * 本服务只给出允许性和警告，不生成目标文件；调用方必须把警告展示给用户，不能把 `allowed=true`
 * 理解为完全无损。CLAUDE.local.md 跨项目传播属于明确阻断条件。
 */
class RuleCompatibilityService {
    /**
     * 评估源 Rule 转换为目标工具时的语义风险。
     *
     * @param source 已解析源 Rule。
     * @param targetTool 计划生成的目标工具。
     * @return 是否允许生成草案及必须展示的警告；不读写文件。
     */
    fun assess(source: RuleDocument, targetTool: ToolType): RuleCompatibilityAssessment {
        if (targetTool !in source.supportedTools) {
            return RuleCompatibilityAssessment(
                allowed = false,
                warnings = listOf("该中央 Rule 未声明支持 ${targetTool.displayName}，不能创建订阅。"),
            )
        }
        // 标准 Rule 在三个工具中都使用独立文件；Codex 额外维护 AGENTS 引用。这里仅提示协议差异，
        // 执行是否开放仍由计划的 executionSupported 安全门单独控制。
        if (source.managedKind == ManagedRuleKind.STANDARD_TEXT && targetTool != ToolType.CURSOR) {
            val managedWarning = targetProtocolWarning(targetTool)
            if (source.tool == targetTool) return RuleCompatibilityAssessment(true, listOf(managedWarning))
        }
        if (source.tool == targetTool) return RuleCompatibilityAssessment(true, emptyList())
        val warnings = mutableListOf<String>()
        when (val overlay = source.overlay) {
            is RuleToolOverlay.Codex -> {
                warnings += "Codex AGENTS.md 使用目录层级作用域；目标工具规则位置必须人工确认。"
            }
            is RuleToolOverlay.Cursor -> {
                if (overlay.globs.isNotEmpty()) {
                    warnings += "Cursor globs 无法保证在 ${targetTool.displayName} 中完全等价，必须预览目标作用域。"
                }
                if (overlay.alwaysApply != null) {
                    warnings += "Cursor alwaysApply 是工具专属元数据，转换后可能改变规则启用方式。"
                }
                if (overlay.unknownFrontmatter.isNotEmpty()) {
                    warnings += "Cursor Rule 含 ${overlay.unknownFrontmatter.size} 个未知 frontmatter 字段，不能静默丢弃。"
                }
            }
            is RuleToolOverlay.Claude -> {
                if (overlay.localOnly) {
                    return RuleCompatibilityAssessment(
                        allowed = false,
                        warnings = listOf("CLAUDE.local.md 默认仅供当前项目使用，禁止直接同步到其它工具或项目。"),
                    )
                }
                if (overlay.paths.isNotEmpty()) {
                    warnings += "Claude paths 作用域无法保证在 ${targetTool.displayName} 中完全等价。"
                }
                if (overlay.unknownFrontmatter.isNotEmpty()) {
                    warnings += "Claude Rule 含 ${overlay.unknownFrontmatter.size} 个未知 frontmatter 字段，不能静默丢弃。"
                }
            }
        }
        if (source.managedKind == ManagedRuleKind.STANDARD_TEXT && targetTool != ToolType.CURSOR) {
            warnings += targetProtocolWarning(targetTool)
        }
        return RuleCompatibilityAssessment(true, warnings)
    }

    /** 返回与真实执行协议一致的提示，避免 UI 把独立文件误报成共享受管区块。 */
    private fun targetProtocolWarning(targetTool: ToolType): String = if (targetTool == ToolType.CODEX) {
        val guidanceDirectory = RuleTargetPathPolicy.codexGuidanceRelativePath("<rule-name>")
            .substringBeforeLast('/')
        "将写入独立 $guidanceDirectory 文件，并在 AGENTS.md 保守维护辅助引用；项目原有正文保持不变。"
    } else {
        "将写入独立 .claude/rules Markdown 文件；Claude Code 会自动发现，无需修改 CLAUDE.md。"
    }
}
