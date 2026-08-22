package com.ttxp.aisync.domain

import java.nio.file.Path
import java.time.Instant

/**
 * 工具专属 Rule 覆盖层。
 *
 * [commonBody]（见 [RuleDocument]）承载可共享 Markdown 正文；本结构只保存目标工具独有的作用域、
 * frontmatter 和本地性语义，避免跨工具转换时静默丢失信息。
 */
sealed interface RuleToolOverlay {
    /**
     * Codex AGENTS.md 覆盖层。
     *
     * @property directoryScope 规则文件所在目录；Codex 通过目录层级决定作用域，不支持 Cursor glob 等价语义。
     */
    data class Codex(val directoryScope: Path) : RuleToolOverlay

    /**
     * Cursor MDC 覆盖层。
     *
     * @property description Cursor 规则选择器展示说明。
     * @property globs 文件匹配模式；保持声明顺序。
     * @property alwaysApply 是否始终应用；为空表示源文件没有声明。
     * @property unknownFrontmatter 当前版本未建模的 frontmatter，转换或同格式写回时不得静默丢失。
     */
    data class Cursor(
        val description: String?,
        val globs: List<String>,
        val alwaysApply: Boolean?,
        val unknownFrontmatter: Map<String, String>,
    ) : RuleToolOverlay {
        /**
         * 返回 Cursor “智能应用”模式真正使用的说明。
         *
         * Cursor 官方规则表明，`alwaysApply=true` 时其它条件被忽略，`globs` 非空时只按文件匹配且
         * `description` 不参与智能选择。因此这里只在“非始终应用、无 glob、description 非空”的
         * 唯一组合下返回说明，避免把旧 MDC 中并存但实际无效的 description 错投影到 Codex。
         */
        fun intelligentApplicationDescription(): String? = description
            ?.trim()
            ?.takeIf { it.isNotEmpty() && alwaysApply != true && globs.isEmpty() }
    }

    /**
     * Claude Code 规则覆盖层。
     *
     * @property localOnly 是否来源于 `CLAUDE.local.md`；为 true 时默认禁止跨项目同步。
     * @property paths 模块化规则声明的路径模式。
     * @property unknownFrontmatter 当前版本未建模的 frontmatter。
     */
    data class Claude(
        val localOnly: Boolean,
        val paths: List<String>,
        val unknownFrontmatter: Map<String, String>,
    ) : RuleToolOverlay
}

/**
 * 未显式声明 supportedTools 的旧 Rule 快照所采用的固定三端集合。
 *
 * 该集合必须保持冻结，不能改回 `ToolType.entries`：未来追加 OpenCode、WorkBuddy 等工具时，历史 Rule
 * 不能仅因应用升级就被静默解释为支持新目标。新工具支持必须由新版快照显式保存或由用户确认。
 */
val DEFAULT_RULE_SUPPORTED_TOOLS: Set<ToolType> = linkedSetOf(
    ToolType.CODEX,
    ToolType.CURSOR,
    ToolType.CLAUDE,
)

/**
 * 解析后的统一 Rule 文档。
 *
 * @property name 规则展示名，通常来自文件名或固定根规则名。
 * @property tool 源工具。
 * @property sourcePath 源规则文件绝对规范化路径。
 * @property commonBody 去除工具 frontmatter 后的 Markdown 正文；不自动改写内容。
 * @property overlay 工具专属语义，跨工具转换前必须显式评估。
 * @property originalText 来源文件完整文本，包含原换行和 frontmatter 表达；同工具写回时优先原样使用，
 * 以保证项目 → 中央 → 同工具项目的字节和 SHA-256 不变。旧版中央快照或手工构造文档可为 null。
 * @property supportedTools 新版中央 Rule 明确允许的目标工具；旧模型默认保留三端兼容候选。
 * @property managedKind 新版中央维护形态；null 表示旧 v1/v2 快照或项目扫描现场文档。
 * @property managedCursorSettings 标准正文生成 MDC 的结构化设置；原始 MDC 直接使用 [originalText]。
 * @property managedClaudeSettings 标准正文生成 Claude 独立 Rule 文件的结构化设置。
 * @property targetFileStem 三端共用的目标文件主体，不含目录与扩展名；null 仅用于读取旧快照。
 */
data class RuleDocument(
    val name: String,
    val tool: ToolType,
    val sourcePath: Path,
    val commonBody: String,
    val overlay: RuleToolOverlay,
    val originalText: String? = null,
    val supportedTools: Set<ToolType> = DEFAULT_RULE_SUPPORTED_TOOLS,
    val managedKind: ManagedRuleKind? = null,
    val managedCursorSettings: ManagedCursorSettings? = null,
    val managedClaudeSettings: ManagedClaudeSettings? = null,
    val targetFileStem: String? = null,
    /** 写入 Codex `AGENTS.md` 辅助入口的版本化标题；旧快照为空，由调用方采用兼容回退。 */
    val routingTitle: String? = null,
    /** Codex `AGENTS.md` 引用标题级别；新增 Rule 默认一级。 */
    val routingHeadingLevel: RuleRoutingHeadingLevel = RuleRoutingHeadingLevel.LEVEL_1,
    /** 写入 Codex `AGENTS.md` 辅助入口的版本化概要；空字符串表示用户明确不提供概要。 */
    val routingSummary: String? = null,
    /** Codex 路由范围；决定 AGENTS 辅助入口是否声明“必须完整读取并遵守”。 */
    val applicationScope: RuleApplicationScope = RuleApplicationScope.DEFAULT,
)

/**
 * Rule 在 Codex `AGENTS.md` 辅助入口中的应用范围。
 *
 * [DEFAULT] 只登记 Guidance 引用，由 Codex 根据任务上下文自行选择；[REQUIRED] 额外写入强制读取提示，
 * 表示处理相关任务前必须读取该 Guidance。该选择属于可部署内容，必须进入 Revision 和内容 Hash。
 */
enum class RuleApplicationScope(val displayName: String) {
    DEFAULT("默认"),
    REQUIRED("必输"),
}

/**
 * Codex `AGENTS.md` 引用条目的 Markdown 标题级别。
 *
 * 标题级别属于可部署路由内容，会进入 Rule Revision 与 AGENTS 条目 Hash。只开放一至三级，避免
 * 生成过深、难以在项目说明中定位的辅助入口；新增 Rule 默认一级标题。
 */
enum class RuleRoutingHeadingLevel(val displayName: String, val markdownPrefix: String) {
    LEVEL_1("一级标题", "#"),
    LEVEL_2("二级标题", "##"),
    LEVEL_3("三级标题", "###"),
}

/**
 * 中央 Rule 的维护形态。
 *
 * [CURSOR_MDC] 表示从现有 `.mdc` 导入并保留原始字节的规则；Cursor 是权威来源格式，但正文和
 * 可近似映射的作用域仍可投影到 Codex、Claude Code；
 * [STANDARD_TEXT] 表示中央维护一份标准 Markdown 正文，并按目标工具生成各自的独立 Rule 文件。
 * Codex 额外维护 `AGENTS.md` 的 Guidance 引用，但引用只是发现入口，不会把多条 Rule 聚合成一个制品。
 * 该类型描述中央内容的来源和编辑方式，不等同于项目目标文件类型。
 */
enum class ManagedRuleKind(val displayName: String) {
    /** 原始 MDC 是权威内容，同步到 Cursor 时必须逐字节复制。 */
    CURSOR_MDC("Cursor MDC"),

    /** Markdown 正文是权威内容；Cursor、Claude 与 Codex 均按各自协议生成独立目标文件。 */
    STANDARD_TEXT("标准 Rule"),
}

/**
 * Cursor 项目 Rule 在官方设置界面中的四种应用模式。
 *
 * 模式不是额外写入 MDC 的字段，而是 `description`、`globs`、`alwaysApply` 三个 frontmatter
 * 字段的合法组合。集中建模可以防止编辑器生成诸如“始终应用且同时声明 globs”的歧义配置，也让
 * 旧 Revision 在进入编辑器时能够按稳定优先级恢复为一个明确模式。
 */
enum class CursorRuleApplicationMode(val displayName: String, val explanation: String) {
    /** 每次 Agent Chat 都附加；Cursor 会忽略 description 和 globs。 */
    ALWAYS("始终应用", "每次 Agent Chat 都加载"),

    /** 仅当上下文包含匹配文件时附加；至少需要一个 glob。 */
    SPECIFIC_FILES("指定文件", "引用匹配文件时自动加载"),

    /** 由 Agent 根据自然语言说明判断是否需要附加；必须提供 description。 */
    INTELLIGENT("智能应用", "由 Agent 根据描述判断"),

    /** 不自动附加，只允许用户通过 @ruleName 主动引用。 */
    MANUAL("手动应用", "仅通过 @ruleName 加载");

    /**
     * 根据界面字段创建符合 Cursor 官方模式语义的设置。
     *
     * @param fileName `.cursor/rules` 下不含目录的 `.mdc` 文件名；最终路径安全校验仍由快照编解码器执行。
     * @param description 智能应用模式的自然语言触发说明；其它模式会主动丢弃该值。
     * @param globs 指定文件模式的 glob 列表；其它模式会主动丢弃该值。
     * @return 已按当前模式规范化的 Cursor 设置。
     * @throws IllegalArgumentException 智能应用缺少说明，或指定文件模式缺少 glob 时抛出。
     */
    fun createSettings(fileName: String, description: String, globs: List<String>): ManagedCursorSettings =
        when (this) {
            ALWAYS -> ManagedCursorSettings(fileName, null, emptyList(), alwaysApply = true)
            SPECIFIC_FILES -> {
                val normalizedGlobs = globs.map(String::trim).filter(String::isNotEmpty).distinct()
                require(normalizedGlobs.isNotEmpty()) { "指定文件模式至少需要一个 Cursor glob" }
                ManagedCursorSettings(fileName, null, normalizedGlobs, alwaysApply = false)
            }
            INTELLIGENT -> {
                val normalizedDescription = description.trim()
                require(normalizedDescription.isNotEmpty()) { "智能应用模式必须填写 Cursor description" }
                ManagedCursorSettings(fileName, normalizedDescription, emptyList(), alwaysApply = false)
            }
            MANUAL -> ManagedCursorSettings(fileName, null, emptyList(), alwaysApply = false)
        }
}

/**
 * 标准 Rule 渲染为 Cursor MDC 时使用的专属设置。
 *
 * @property fileName 项目 `.cursor/rules` 下的稳定文件名，必须以 `.mdc` 结尾且不能包含目录。
 * @property description 智能应用模式用于 Agent Requested 匹配的说明；其它模式为 null，不写入 MDC。
 * @property globs Cursor Auto Attached 的文件匹配表达式；空列表表示不按文件路径自动附加。
 * @property alwaysApply 是否始终附加；false 不代表禁用，还可能由 description、globs 或手动引用触发。
 */
data class ManagedCursorSettings(
    val fileName: String,
    val description: String?,
    val globs: List<String>,
    val alwaysApply: Boolean,
) {
    /**
     * 从持久化字段恢复 Cursor 设置界面模式。
     *
     * 旧快照曾允许三个字段自由组合，因此这里按 Cursor 的实际触发强度依次判定：始终应用优先，其次
     * 文件匹配、智能说明，最后才是手动模式。保存时 [CursorRuleApplicationMode.createSettings] 会把旧组合
     * 规范化为当前模式的唯一字段集合。
     */
    val applicationMode: CursorRuleApplicationMode
        get() = when {
            alwaysApply -> CursorRuleApplicationMode.ALWAYS
            globs.isNotEmpty() -> CursorRuleApplicationMode.SPECIFIC_FILES
            !description.isNullOrBlank() -> CursorRuleApplicationMode.INTELLIGENT
            else -> CursorRuleApplicationMode.MANUAL
        }

    /**
     * 把旧版可能同时声明多个触发字段的设置收敛为 [applicationMode] 对应的唯一合法组合。
     * 文件名保持不变；说明和 globs 仅在当前模式需要时保留。
     */
    fun normalizedForApplicationMode(): ManagedCursorSettings = applicationMode.createSettings(
        fileName = fileName,
        description = description.orEmpty(),
        globs = globs,
    )
}

/**
 * 标准 Rule 渲染为 Claude Code 项目规则时使用的设置。
 *
 * @property fileName 项目 `.claude/rules` 下不含目录的稳定 `.md` 文件名。
 * @property paths 可选文件作用域；空列表表示 Claude 启动时无条件加载，非空时生成 YAML `paths`。
 */
data class ManagedClaudeSettings(
    val fileName: String,
    val paths: List<String>,
)

/**
 * Rule 编辑器提交给应用服务的完整草稿。
 *
 * [title] 是兼容既有中央库元数据的内部镜像字段。当前产品把 [targetFileStem] 命名为用户可维护的
 * Rule 名称；保存服务会把 [title] 同步为该名称，列表检索和三端目标路径使用同一个稳定身份。
 * Codex `AGENTS.md` 中面向人的小节标题由 [routingTitle] 独立维护，不参与目标路径或中央制品身份。
 *
 * @property artifactId 编辑既有 Rule 时传入稳定 ID；新建时为 null。
 * @property title 内部中央元数据标题；新建/编辑入口会镜像 Rule 名称，调用方不应把它当作独立配置。
 * @property kind 原始 Cursor MDC 或标准 Markdown。
 * @property content 当 [kind] 为 [ManagedRuleKind.CURSOR_MDC] 时是完整 MDC 原文，否则是 Markdown 正文。
 * @property supportedTools 允许部署的目标工具；原始 MDC 必须包含 Cursor，并可额外选择 Codex、Claude Code。
 * @property cursorSettings 标准 Rule 支持 Cursor 时使用的目标配置；其它情况下为 null。
 * @property claudeSettings 标准 Rule 支持 Claude Code 时使用的独立文件配置；旧草稿可为 null并采用标题路径。
 * @property targetFileStem Codex、Cursor、Claude 共用的目标文件主体，不含 `.md`/`.mdc`。
 * @property sourcePath 本次导入来源，仅用于 Revision 追溯；手工新建和后续编辑可为 null。
 * @property routingTitle Codex `AGENTS.md` 引用条目的 Markdown 标题；空值由服务层回退为 Rule 名称。
 * @property routingHeadingLevel Codex 引用标题的一至三级 Markdown 层级，默认一级。
 */
data class ManagedRuleDraft(
    val artifactId: String? = null,
    val title: String,
    val kind: ManagedRuleKind,
    val content: String,
    val supportedTools: Set<ToolType>,
    val cursorSettings: ManagedCursorSettings? = null,
    val claudeSettings: ManagedClaudeSettings? = null,
    val targetFileStem: String? = null,
    val sourcePath: Path? = null,
    val routingTitle: String = "",
    val routingHeadingLevel: RuleRoutingHeadingLevel = RuleRoutingHeadingLevel.LEVEL_1,
    /**
     * 写入 Codex `AGENTS.md` 引用入口的工具专属说明。
     *
     * 该字段与 Rule 名称一起进入 Rule Revision；Cursor、Claude 不读取该字段。默认空字符串表示
     * Codex 入口只展示 Rule 名称和引用路径，不强迫用户为其它工具填写无效的通用“描述”。
     */
    val routingSummary: String = "",
    /** Codex AGENTS 路由范围；默认不写强制读取提示，保持旧快照的兼容语义。 */
    val applicationScope: RuleApplicationScope = RuleApplicationScope.DEFAULT,
)

/**
 * 中央 Rule 当前管理元数据，对应 SQLite `rule_artifact_metadata`。
 *
 * 标题镜像用户可见的 Rule 名称；保存服务不再允许它独立于目标文件名变化。
 */
data class ManagedRuleMetadata(
    val artifactId: String,
    val title: String,
    val kind: ManagedRuleKind,
    val updatedAt: Instant,
)

/**
 * 从中央 Revision 目录恢复的 Rule 内容。
 *
 * @property content 编辑器可直接展示的源码：原始 MDC 或 Markdown 正文。
 * @property document 兼容既有规划器的统一文档；旧 v1/v2 Revision 同样可以恢复。
 * @property supportedTools 新版快照声明的允许目标；旧快照按来源工具和既有兼容策略推导。
 * @property cursorSettings 标准 Rule 的 Cursor 渲染设置；原始 MDC 的 frontmatter 通过 [document] 保留。
 * @property claudeSettings 标准 Rule 的 Claude 独立文件设置；旧 Revision 缺失时为 null。
 */
data class ManagedRuleContent(
    val kind: ManagedRuleKind,
    val content: String,
    val document: RuleDocument,
    val supportedTools: Set<ToolType>,
    val cursorSettings: ManagedCursorSettings?,
    val claudeSettings: ManagedClaudeSettings? = document.managedClaudeSettings,
    /** 当前 Revision 中用于生成 AGENTS 入口的标题；旧 Revision 可为空。 */
    val routingTitle: String? = document.routingTitle,
    /** 当前 Revision 中 AGENTS 引用标题的 Markdown 层级；缺失时默认一级。 */
    val routingHeadingLevel: RuleRoutingHeadingLevel = document.routingHeadingLevel,
    /** 当前 Revision 中用于生成 AGENTS 入口的概要；旧 Revision 可为空。 */
    val routingSummary: String? = document.routingSummary,
    /** 当前 Revision 的 Codex 路由范围；旧 Revision 缺失字段时按默认范围读取。 */
    val applicationScope: RuleApplicationScope = document.applicationScope,
)

/**
 * 制品库 Rule 列表和右侧详情需要的一条聚合记录。
 *
 * @property artifact 通用中央制品及 ACTIVE Revision 指针。
 * @property metadata 标题和维护形态；旧数据缺少专表记录时由服务层安全推导。
 * @property activeContent 当前生效内容；制品已停用或快照损坏时为 null，并通过 [warnings] 说明原因。
 * @property activeContentHash 当前 ACTIVE Revision 的完整 SHA-256；已停用时为 null。列表与详情应展示
 * 该内容身份，而不是把内部 rN 版本号误当成可跨项目比较的内容标识。
 * @property deploymentCount 当前启用订阅涉及的不同项目数，只表示授权关系，不保证现场内容已经写入。
 * @property warnings 旧格式兼容、快照损坏或元数据缺失等只读提示。
 */
data class ManagedRuleLibraryItem(
    val artifact: CentralArtifact,
    val metadata: ManagedRuleMetadata,
    val activeContent: ManagedRuleContent?,
    val activeContentHash: String?,
    val deploymentCount: Int,
    val warnings: List<String>,
)

/** Rule 解析结果；语法可恢复问题以警告返回，缺少 frontmatter 不视为错误。 */
data class RuleParseResult(
    val document: RuleDocument,
    val warnings: List<String>,
)

/**
 * Rule 跨工具转换前的兼容性评估。
 *
 * @property allowed 是否允许生成目标草案；false 表示存在本地规则等必须阻断的语义。
 * @property warnings 必须展示给用户的作用域变化或未知字段说明。
 */
data class RuleCompatibilityAssessment(
    val allowed: Boolean,
    val warnings: List<String>,
)

/**
 * 扫描缓存中可导入中央库的一个 Rule 副本。
 *
 * 与通用 [ArtifactOccurrence] 相比，本模型已经完成 Rule 正文和工具 Overlay 解析，供制品库直接展示
 * 兼容性提示并执行导入。它仍然只是项目现场的只读引用；导入时应用服务必须重新核对缓存 Hash 和
 * 实时文件 Hash，不能把 UI 长时间持有的对象直接当成可信输入。
 *
 * @property projectId 来源项目 ID。
 * @property projectName 来源项目展示名。
 * @property name 扫描适配器生成的业务展示名；用于中央制品身份，避免固定文件名全部显示为 AGENTS。
 * @property tool 源工具。
 * @property sourcePath 原始 Rule 文件绝对规范化路径。
 * @property sourceChecksum 扫描时文件 Hash；导入前必须实时复核。
 * @property document 已解析统一文档；[RuleDocument.sourcePath] 仅用于追溯，不进入中央内容 Hash。
 * @property warnings 解析阶段产生、必须向用户展示的可恢复警告。
 */
data class RuleOccurrence(
    val projectId: String,
    val projectName: String,
    val name: String,
    val tool: ToolType,
    val sourcePath: Path,
    val sourceChecksum: String,
    val document: RuleDocument,
    val warnings: List<String>,
)

/**
 * 项目扫描 Rule 与中央制品库之间的关系。
 *
 * 状态表达项目物理 Rule 文件与中央面向该工具渲染的目标内容是否一致，必须与制品库只读 Diff 使用
 * 同一投影口径。Cursor 比较完整 MDC，Codex 比较 Guidance 正文；中央标题、其它工具配置或完整
 * Revision 身份不能让已经正确同步的跨工具目标显示为内容不同。
 */
enum class DiscoveredRuleLibraryState(val displayName: String) {
    /** 中央库没有同名或同内容 Rule，可创建新的中央制品。 */
    NOT_IMPORTED("未入库"),

    /** 当前项目物理 Rule 与中央 ACTIVE 的同工具目标投影一致，无需再次导入正文。 */
    SAME_AS_CENTRAL("已入库"),

    /** 已找到关联中央 Rule，但项目物理文件与当前 ACTIVE 的同工具目标投影不同。 */
    DIFFERENT_FROM_CENTRAL("存在差异"),

    /** 中央库保留相同历史 Revision，但当前制品已取消生效，可通过导入重新激活。 */
    CENTRAL_INACTIVE("中央已停用"),
}

/**
 * 项目发现中的一条“工具目标格式”去重记录。
 *
 * @property name 扫描阶段生成的 Rule 业务名。
 * @property tool 来源工具；服务层保留每种工具的真实目标格式，UI 可在中央制品 ID 证据充分时把多种
 * 工具格式归入同一个逻辑标题，但不得改写本记录的工具或 Hash。
 * @property sourceChecksum 项目源文件 Hash；相同名称、工具和 Hash 的副本合并展示。
 * @property occurrences 具有相同工具目标内容的全部项目副本；导入必须使用用户点击的明确来源。
 * @property state 与中央 ACTIVE/历史 Revision 的关系。
 * @property centralArtifactId 已关联中央制品 ID；完全未入库时为 null。
 * @property centralTitle 已关联中央制品标题；用于解释导入会创建制品还是更新已有制品。
 */
data class DiscoveredRuleGroup(
    val name: String,
    val tool: ToolType,
    val sourceChecksum: String,
    val occurrences: List<RuleOccurrence>,
    val state: DiscoveredRuleLibraryState,
    val centralArtifactId: String?,
    val centralTitle: String?,
)

/**
 * Rule 发现来源的有界只读正文。
 *
 * 该模型只在用户显式点击“查看”后进入当前 Compose 窗口内存，不写入 SQLite、中央 Revision、
 * 同步日志或扫描缓存。项目来源与用户级来源共用此结构，避免 UI 根据路径自行读取文件。
 *
 * @property ruleName 扫描得到的 Rule 展示名。
 * @property sourceLabel 项目/用户级与工具摘要，不包含文件正文。
 * @property sourcePath 已由应用服务重新验证的规范化绝对路径。
 * @property content 严格 UTF-8 解码的正文前缀，最大 512 KiB。
 * @property truncated 文件超过预览上限时为 true；调用方必须明确提示内容未完整展示。
 */
data class RuleSourceFilePreview(
    val ruleName: String,
    val sourceLabel: String,
    val sourcePath: Path,
    val content: String,
    val truncated: Boolean,
)

/**
 * 一个已验证 Rule 来源与中央 ACTIVE Revision 的只读对比快照。
 *
 * 左侧始终是项目或用户级当前文件，右侧始终是中央生效内容。正文只在当前窗口内存中存活；[diff]
 * 由同一份左右正文生成，用于展示增删统计和有界逐行变化，不参与任何写盘授权。
 *
 * @property ruleName 来源 Rule 名称。
 * @property sourceLabel 左侧来源层级与工具说明。
 * @property sourcePath 左侧已验证文件路径。
 * @property sourceHash 点击时重新计算的来源 SHA-256。
 * @property sourceContent 左侧完整严格 UTF-8 正文，大小不超过 512 KiB。
 * @property centralTitle 右侧中央制品标题。
 * @property centralHash 当前 ACTIVE Revision 的内容 Hash。
 * @property centralContent 右侧中央面向来源工具渲染的目标文本；Codex 来源显示 Guidance 而非完整 MDC。
 * @property diff 从来源到中央方向生成的逐行差异摘要。
 */
data class RuleCentralComparison(
    val ruleName: String,
    val sourceLabel: String,
    val sourcePath: Path,
    val sourceHash: String,
    val sourceContent: String,
    val centralTitle: String,
    val centralHash: String,
    val centralContent: String,
    val diff: RuleContentDiff,
)

/**
 * 同步中心展示的中央 Rule 安全摘要。
 *
 * @property artifact ACTIVE 中央制品。
 * @property sourceTool canonical 中记录的来源工具。
 * @property overlaySummary 工具 Overlay 的短摘要，不包含正文或绝对来源路径。
 * @property localOnly 是否来自 CLAUDE.local.md，用于突出跨项目阻断条件。
 * @property warnings 中央快照读取失败等可展示问题；正常为空。
 */
data class RuleCentralArtifactSummary(
    val artifact: CentralArtifact,
    val sourceTool: ToolType?,
    val overlaySummary: String,
    val localOnly: Boolean,
    val warnings: List<String>,
)

/**
 * Rule 在项目中的管理协议。
 *
 * [INDEPENDENT_FILE] 用于 Cursor MDC 和 Claude 单文件目标；[MANAGED_BLOCK] 仅供不可达的历史作业
 * 恢复记录解码，新订阅不得生成该模式；[REFERENCED_GUIDANCE] 用于 Codex 协议，它把正文写入独立
 * `<设置中的 Codex Rule 目录>/<name>.md`（默认 `.codex/guidance/<name>.md`），并把 Guidance、
 * `AGENTS.md` 辅助入口和 manifest 作为同一补偿事务安装。
 * 执行器必须按模式选择写入协议，禁止用整文件替换器处理后两种多文件协议。
 */
enum class RuleTargetManagementMode {
    INDEPENDENT_FILE,
    MANAGED_BLOCK,
    REFERENCED_GUIDANCE,
}

/**
 * Rule 计划中正文的结构化变化类型。
 *
 * 该类型描述“当前项目内容”到“本次期望内容”的方向，不等同于同步状态：[UPDATE] 既可能是正常的
 * 中央升级，也可能处于需要人工处理的本地修改或冲突状态；调用方仍须结合 [SyncState] 判断能否执行。
 */
enum class RuleContentChangeType {
    CREATE,
    UPDATE,
    DELETE,
    NO_CHANGE,
}

/** Rule 逐行预览中的行类型；[SEPARATOR] 表示两段上下文之间有内容被折叠。 */
enum class RuleContentDiffLineType {
    CONTEXT,
    REMOVED,
    ADDED,
    SEPARATOR,
}

/**
 * Rule 正文 Diff 中的一行。
 *
 * @property type 上下文、删除、新增或折叠分隔行。
 * @property beforeLineNumber 当前项目内容中的一基行号；新增行和分隔行为空。
 * @property afterLineNumber 期望内容中的一基行号；删除行和分隔行为空。
 * @property text UTF-8 文本行；分隔行使用固定省略标记，不包含未展示的项目正文。
 */
data class RuleContentDiffLine(
    val type: RuleContentDiffLineType,
    val beforeLineNumber: Int?,
    val afterLineNumber: Int?,
    val text: String,
)

/**
 * 单条 Rule 从当前项目正文到期望正文的结构化差异。
 *
 * 预览只保留变更附近的有限上下文，避免大 Rule 在同步中心占满内存和界面；Hash 仍由
 * [RuleSyncPlanOperation] 保存并参与执行前复核，截断预览不会降低写入安全性。
 *
 * @property changeType 内容变化方向。
 * @property addedLineCount 新增行总数；内容过大、编码无效而无法比较时为空。
 * @property removedLineCount 删除行总数；内容过大、编码无效而无法比较时为空。
 * @property lines 已限制数量的上下文预览。
 * @property truncated 是否还有未展示的 Diff 行。
 * @property unavailableReason 无法安全生成文本预览的原因；不代表同步计划本身不可执行。
 */
data class RuleContentDiff(
    val changeType: RuleContentChangeType,
    val addedLineCount: Int?,
    val removedLineCount: Int?,
    val lines: List<RuleContentDiffLine>,
    val truncated: Boolean,
    val unavailableReason: String? = null,
)

/**
 * 单个 Rule 订阅的只读同步操作。
 *
 * Rule 中央 Hash 基于中央 Revision 的权威内容：旧快照可能是 canonical JSON，新版则由
 * `rule.json`、`content.md` 和可选 `source.mdc` 共同决定。目标 Hash 基于具体工具的渲染结果，二者
 * 格式天然不同，因此同时保存 [centralHash] 与 [desiredTargetHash]。真实执行器必须复核 ACTIVE
 * Revision、当前目标 Hash 和用户授权，不得直接复用本预览对象写文件。
 */
data class RuleSyncPlanOperation(
    val subscriptionId: String,
    val artifactId: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: Path,
    val activeVersionId: String,
    val operationType: SyncOperationType,
    val state: SyncState,
    val centralHash: String,
    val desiredTargetHash: String,
    val targetHash: String?,
    val baselineCentralHash: String?,
    val baselineTargetHash: String?,
    val compatibility: RuleCompatibilityAssessment,
    val warnings: List<String>,
    /** 目标采用独立文件还是共享入口文件受管区块。 */
    val managementMode: RuleTargetManagementMode = RuleTargetManagementMode.INDEPENDENT_FILE,
    /**
     * 辅助容器当前完整 Hash；文件不存在时为 null。受管区块表示共享入口文件，Codex 引用模式表示
     * `AGENTS.md`，独立文件模式与 [targetHash] 相同。
     */
    val containerHash: String? = targetHash,
    /** 期望辅助容器完整 Hash；Codex 引用入口的人工保留策略也必须体现在该 Hash 中。 */
    val desiredContainerHash: String? = desiredTargetHash.takeIf(String::isNotEmpty),
    /** 当前项目 manifest Hash；受管区块和 Codex 引用模式使用，清单不存在时为 null。 */
    val manifestHash: String? = null,
    /** 期望写入的 manifest Hash；独立文件模式为 null。 */
    val desiredManifestHash: String? = null,
    /**
     * 项目 Rule 所有权清单的绝对路径；受管区块和 Codex 引用模式指向应用数据目录中的项目隔离状态，
     * 独立文件模式为空。路径本身参与执行前安全快照，禁止执行器根据目标文件反向猜测。
     */
    val manifestPath: Path? = null,
    /** 当前版本是否已具备安全执行协议；false 时 UI 只允许预览，不得调用旧整文件执行器。 */
    val executionSupported: Boolean = true,
    /** 当前项目正文到期望正文的有限逐行预览；规划失败、无法取得正文时为空。 */
    val contentDiff: RuleContentDiff? = null,
    /**
     * Codex 引用模式下，当前 `AGENTS.md` 到合并后期望入口文件的有限逐行预览。
     *
     * 该 Diff 与 [contentDiff] 分离：前者解释辅助 ref、强制读取提示及项目自有上下文如何变化，后者
     * 只解释独立 Guidance 正文。独立文件模式和无法生成共享入口快照时为空；预览不参与执行授权，
     * 真正的 TOCTOU 安全门仍使用 [containerHash] 与 [desiredContainerHash]。
     */
    val auxiliaryContainerDiff: RuleContentDiff? = null,
    /**
     * 当前 Codex 入口只能通过“保留人工现场并在 AGENTS.md 末尾追加”恢复。
     *
     * 该标记只描述辅助入口动作，不授权覆盖 Guidance 正文。混合计划必须把它展示为橙色逐卡确认，
     * 执行器也必须收到同一订阅 ID 的一次性授权并在写入前重新规划复核。
     */
    val auxiliaryAppendApprovalRequired: Boolean = false,
)

/**
 * 按项目聚合的 Rule 只读计划。
 *
 * @property projectId 已登记项目 ID。
 * @property projectName 项目展示名。
 * @property operations 各订阅的模块操作；受管区块允许多条操作共享目标路径，独立文件重复路径仍冲突。
 * @property warnings 项目级去重警告，供同步中心统一展示。
 */
data class RuleSyncPlan(
    val projectId: String,
    val projectName: String,
    val operations: List<RuleSyncPlanOperation>,
    val warnings: List<String>,
)
