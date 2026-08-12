package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.application.RuleTargetPathPolicy
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.ManagedRuleSnapshotCodec
import com.ttxp.aisync.infrastructure.RuleAgentsEntryCodec
import com.ttxp.aisync.infrastructure.RuleConfigurationParser
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import java.nio.file.Path
import java.util.Locale

/**
 * Rule 编辑器中单个将被目标协议维护的文件预览。
 *
 * @property relativePath 同步后相对项目根的目标路径；共享文件仍展示真实容器路径。
 * @property content 当前草稿生成的文件正文；共享容器只展示本 Rule 将维护的片段，不伪造项目现场。
 * @property note 解释预览边界，不参与保存或 Hash。
 */
internal data class RuleEditorPreviewFile(
    val relativePath: String,
    val content: String,
    val note: String,
)

/**
 * Rule 编辑器中一个目标工具的只读生成预览。
 *
 * Codex 一次部署会维护 `AGENTS.md` 引用与 Guidance 两个文件，因此这里使用文件列表，而不是把一个工具
 * 强行压成单一路径。Codex 文件顺序固定为“AGENTS 在上、Guidance 在下”，供编辑器直接生成上下预览；
 * Cursor、Claude 当前各只有一个独立文件，仍使用同一模型以便 UI 统一渲染。
 *
 * @property tool 目标工具，用于预览页切换。
 * @property files 该工具按协议涉及的全部可预览文件，顺序即界面默认展示顺序。
 */
internal data class RuleEditorTargetPreview(
    val tool: ToolType,
    val files: List<RuleEditorPreviewFile>,
)

/**
 * 使用生产编解码器为当前 Rule 草稿生成各目标工具预览。
 *
 * 方法只在内存中编码和渲染，不读取项目、不写中央快照，也不尝试合并未知的项目现状。调用方必须先
 * 完成编辑器基础校验；无效草稿会沿用生产编解码器的异常，防止预览掩盖最终保存会拒绝的问题。
 *
 * @param draft 当前编辑器草稿，只有 [ManagedRuleDraft.supportedTools] 中的工具会返回预览。
 * @return 按 Codex、Cursor、Claude Code 固定顺序排列的目标预览。
 * @throws IllegalArgumentException 草稿结构、MDC、Cursor 文件名或模式配置不合法时抛出。
 */
internal fun ruleEditorTargetPreviews(draft: ManagedRuleDraft): List<RuleEditorTargetPreview> {
    val document = ManagedRuleSnapshotCodec().encode(draft).document
    val renderer = RuleTargetFormatRenderer()
    val normalizedName = draft.targetFileStem ?: draft.title.trim().lowercase(Locale.ROOT)
    return ToolType.entries.filter(draft.supportedTools::contains).map { tool ->
        when (tool) {
            ToolType.CODEX -> {
                val guidancePath = RuleTargetPathPolicy.codexGuidanceRelativePath(normalizedName)
                val agentsEntry = RuleAgentsEntryCodec().encode(
                    title = document.routingTitle?.takeIf(String::isNotBlank) ?: normalizedName,
                    summary = document.routingSummary.orEmpty(),
                    referencePath = guidancePath,
                    applicationScope = document.applicationScope,
                    headingLevel = document.routingHeadingLevel,
                )
                RuleEditorTargetPreview(
                    tool = tool,
                    files = listOf(
                        RuleEditorPreviewFile(
                            relativePath = "AGENTS.md",
                            content = agentsEntry.markdown,
                            note = "将追加或替换的引用片段；真实同步会与项目现有 AGENTS.md 保守合并。",
                        ),
                        RuleEditorPreviewFile(
                            relativePath = guidancePath,
                            content = renderer.renderManagedBlock(document, tool).bytes.toString(Charsets.UTF_8),
                            note = "独立 Guidance 正文；同步状态以该文件的可信 Hash 为准。",
                        ),
                    ),
                )
            }
            ToolType.CURSOR -> RuleEditorTargetPreview(
                tool = tool,
                files = listOf(
                    RuleEditorPreviewFile(
                        relativePath = ".cursor/rules/$normalizedName.mdc",
                        content = renderer.render(document, tool).bytes.toString(Charsets.UTF_8),
                        note = if (draft.kind == ManagedRuleKind.CURSOR_MDC) {
                            "来源 MDC 同工具写回时保持当前编辑的完整源码。"
                        } else {
                            "frontmatter 由左侧唯一的 Cursor 应用模式生成。"
                        },
                    ),
                ),
            )
            ToolType.CLAUDE -> {
                RuleEditorTargetPreview(
                    tool = tool,
                    files = listOf(
                        RuleEditorPreviewFile(
                            relativePath = ".claude/rules/$normalizedName.md",
                            content = renderer.render(document, tool).bytes.toString(Charsets.UTF_8),
                            note = if (draft.kind == ManagedRuleKind.CURSOR_MDC) {
                                "原始 MDC 转换为 Claude 独立规则；Cursor globs 会近似映射为 paths。"
                            } else {
                                "Claude Code 原生递归发现该独立 Rule，不需要修改 CLAUDE.md。"
                            },
                        ),
                    ),
                )
            }
        }
    }
}

/**
 * 从正在编辑的原始 MDC 中提取可直接复用于 Codex 的“智能应用”说明。
 *
 * 解析器只读取内存字符串，不访问项目。字段组合必须真正属于 Cursor 智能模式；若存在 globs、
 * `alwaysApply=true`、description 为空或语法无法解析，则返回 null，让 Codex 保留独立概要输入。
 */
internal fun cursorMdcIntelligentDescription(content: String): String? = runCatching {
    val document = RuleConfigurationParser().parseText(
        tool = ToolType.CURSOR,
        sourcePath = Path.of("rule-editor-source.mdc"),
        text = content,
    ).document
    (document.overlay as RuleToolOverlay.Cursor).intelligentApplicationDescription()
}.getOrNull()
