package com.ttxp.aisync.domain

import java.time.Instant
import java.util.Locale

/**
 * AI 识别能够表达的逻辑资产类型。
 *
 * [SKILL]、[MCP_CONFIG]、[RULE] 可以在用户确认后进入现有中央制品流程；其余类型当前只用于
 * 项目资产整理，不会伪装成已有协议并写入目标项目。[RUNTIME_STATE] 仅为兼容旧 SQLite 草稿
 * 保留，新扫描、AI Schema 和人工标签菜单均不得再创建；运行参数文件按所在资产的普通成员处理。
 */
enum class RecognizedAssetKind(val displayName: String) {
    SKILL("Skill"),
    MCP_CONFIG("MCP 配置"),
    MCP_RUNTIME("MCP Runtime"),
    RULE("Rule"),
    KNOWLEDGE("Wiki / 知识库"),
    PROMPT("Prompt"),
    AGENT("Agent"),
    TOOL_BUNDLE("工具包"),
    RUNTIME_STATE("运行状态（历史）"),
    OTHER("其它"),
    IGNORE("忽略"),
}

/** 识别结论的来源。用户修改始终拥有最高优先级。 */
enum class RecognitionSource {
    DETERMINISTIC_SCANNER,
    MANIFEST,
    DIRECTORY_HEURISTIC,
    AI_CODEX,
    AI_CURSOR,
    AI_CLAUDE,
    USER,
}

/**
 * 增强识别是否以及如何把项目内容交给 AI CLI。
 *
 * [AI_DISABLED] 是历史数据库中的稳定枚举值，界面语义已经升级为“增强识别”：只运行目录树、
 * 标准扫描和人工资产组维护，不调用 AI。保留枚举名是为了继续读取现有 SQLite 草稿与授权记录。
 */
enum class AiAccessMode(val displayName: String) {
    DIRECT_SOURCE_READ("源码直读"),
    SNAPSHOT_ONLY("仅安全快照"),
    AI_DISABLED("增强识别"),
}

/**
 * AI 辅助识别由应用控制的源码扫描范围。
 *
 * 该选项只影响提示词要求、候选交叉检查范围和预期任务量，不承诺供应商模型的响应速度，也不会
 * 自动改变模型推理预算。三种 CLI 共用相同语义，默认 [STANDARD]。
 */
enum class AiScanScope(val displayName: String, val promptInstruction: String) {
    QUICK("快速检查", "优先核对确定性候选和明显入口，减少扩展搜索，但不得跳过入口真实性校验。"),
    STANDARD("标准检查", "在识别准确性、读取范围和响应时间之间保持均衡。"),
    COMPLETE("完整检查", "扩大只读交叉检查范围，重点核对跨目录成员和容易遗漏的依赖。"),
}

/**
 * CLI 或具体模型公开支持的推理强度。
 *
 * 推理强度与 [AiScanScope] 相互独立：前者由供应商 CLI 控制模型预算，后者由应用控制检查范围。
 * 不支持该能力的 CLI 必须隐藏选择器，不能用提示词伪装成等价的模型参数。
 */
enum class AiReasoningEffort(val cliValue: String, val displayName: String) {
    LOW("low", "Low"),
    MEDIUM("medium", "Medium"),
    HIGH("high", "High"),
    XHIGH("xhigh", "XHigh"),
    MAX("max", "Max"),
    ULTRA("ultra", "Ultra");

    companion object {
        /** 把供应商返回值转换为应用支持的稳定枚举；未知新值返回 null 并由界面安全忽略。 */
        fun fromCliValue(value: String?): AiReasoningEffort? =
            entries.firstOrNull { effort -> effort.cliValue.equals(value?.trim(), ignoreCase = true) }
    }
}

/** “校验并读取模型”中模型目录的独立结果，不能覆盖 CLI 本身的连接状态。 */
enum class AiModelCatalogStatus(val displayName: String) {
    NOT_CHECKED("未读取"),
    AVAILABLE("读取成功"),
    UNSUPPORTED("当前 CLI 不支持自动读取"),
    FAILED("读取失败"),
}

/**
 * 一个由当前账号、CLI 版本和供应商目录共同决定的可选模型。
 *
 * [id] 是传给 CLI `--model` 的安全标识；推理强度只对明确返回能力的模型展示。模型目录是运行期
 * 环境快照，不写入 SQLite，用户刷新校验时会重新获取。
 */
data class AiCliModel(
    val id: String,
    val displayName: String,
    val isDefault: Boolean = false,
    val supportedReasoningEfforts: List<AiReasoningEffort> = emptyList(),
    val defaultReasoningEffort: AiReasoningEffort? = null,
)

/**
 * 模型发现结果。
 *
 * [supportedReasoningEfforts] 用于 Claude 等“CLI 支持 effort、但没有模型枚举接口”的情况；Codex
 * 优先使用各 [AiCliModel] 自己的能力，Cursor 当前两者都为空。
 */
data class AiCliModelCatalog(
    val status: AiModelCatalogStatus,
    val models: List<AiCliModel> = emptyList(),
    val supportedReasoningEfforts: List<AiReasoningEffort> = emptyList(),
    val message: String? = null,
)

/** AI CLI 在识别功能中的稳定能力状态。 */
enum class AiCliCapabilityStatus(val displayName: String) {
    NOT_INSTALLED("未安装"),
    VERSION_UNSUPPORTED("版本不支持"),
    NOT_AUTHENTICATED("未登录"),
    READY("可用"),
    CHECK_FAILED("检测失败"),
}

/** 识别批次和草稿的生命周期状态。 */
enum class RecognitionRunStatus(val displayName: String) {
    SCANNING("规则扫描中"),
    QUEUED("等待 AI 分析"),
    AI_ANALYZING("AI 分析中"),
    REVIEW_REQUIRED("待确认"),
    CONFIRMED("已确认"),
    STALE("已过期"),
    FAILED("失败"),
    CANCEL_REQUESTED("正在请求停止"),
    CANCELLING("正在终止 CLI"),
    CANCELLED("已停止"),
    CANCEL_FAILED("停止失败"),
    SOURCE_CHANGED_DURING_RUN("分析期间源码已变化"),
}

/** 逻辑资产成员在资产组中的职责。 */
enum class RecognitionPathRole(val displayName: String) {
    ROOT("资产根"),
    ENTRY("入口"),
    CONTENT("内容"),
    CONFIG("配置"),
    SCRIPT("脚本"),
    REFERENCE("参考"),
    FIXTURE("测试夹具"),
    /** 图片、Schema、模板、字典等不适合归入脚本或参考正文的普通受管资源。 */
    RESOURCE("普通资源"),
    /** 仅兼容旧草稿；新成员按所属资产目录使用 CONTENT/CONFIG/REFERENCE 等普通角色。 */
    LOCAL_STATE("本地状态（历史）"),
    EXCLUDED("排除"),
}

/**
 * Skill 对根目录外文件的发布策略。
 *
 * [REFERENCE_ONLY] 只保存 Skill 外部依赖元数据，不改变 Skill 内容身份；[VENDOR_INTO_SKILL] 在中央导入
 * staging 中把来源文件复制到 Skill 根内的明确目标路径。两种模式都不能直接修改来源项目。
 */
enum class SkillDependencyInclusionMode(val displayName: String) {
    REFERENCE_ONLY("仅记录引用"),
    VENDOR_INTO_SKILL("随 Skill 发布"),
}

/**
 * Skill 外部依赖的来源形态。
 *
 * 来源形态在用户添加 Skill 外部依赖时由应用根据实时文件系统属性确定，不能由 UI 猜测。目录使用受限递归
 * 快照语义：忽略统一排除项、拒绝链接和特殊文件，并以完整受管文件集合计算 Hash。
 */
enum class SkillDependencySourceKind(val displayName: String) {
    FILE("文件"),
    DIRECTORY("文件夹"),
}

/**
 * 一个 Skill 对项目内普通文件或目录快照的人工外部依赖。
 *
 * @property sourceRelativePath 来源项目根内相对路径，只允许普通文件或真实目录。
 * @property sourceKind 来源是单文件还是受限递归目录快照；旧记录默认按文件解释。
 * @property role 文件在 Skill 中的业务职责；不能使用 ROOT、ENTRY、LOCAL_STATE 或 EXCLUDED。
 * @property inclusionMode 是否仅记录关系，或在中央导入时物化到 Skill 根内。
 * @property targetRelativePath 物化后的 Skill 根内相对路径；仅 VENDOR 模式必填。
 * @property sourceHash 建立或刷新依赖时实时计算的文件/目录 SHA-256，用于导入前发现过期草稿。
 */
data class SkillExternalDependency(
    val sourceRelativePath: String,
    val sourceKind: SkillDependencySourceKind = SkillDependencySourceKind.FILE,
    val role: RecognitionPathRole,
    val inclusionMode: SkillDependencyInclusionMode,
    val targetRelativePath: String? = null,
    val sourceHash: String,
)

/** 同一物理路径与逻辑资产之间的所有权语义。 */
enum class RecognitionOwnership(val displayName: String) {
    PRIMARY("主要所有者"),
    SHARED_REFERENCE("共享引用"),
    EXTERNAL_DEPENDENCY("外部依赖"),
}

/** CLI 原始输出所属的标准通道。 */
enum class RawCliOutputChannel { STDOUT, STDERR }

/**
 * 原始输出的不可变片段。
 *
 * 正文 [text] 保持 CLI 实际输出，不进行 Markdown 渲染、摘要或内容级脱敏；通道、顺序号和时间是
 * 应用附加的元数据。该模型只存在于运行期内存，禁止写入普通日志或识别数据库。
 */
data class RawCliOutputChunk(
    val sequence: Long,
    val channel: RawCliOutputChannel,
    val receivedAt: Instant,
    val text: String,
)

/** 单个逻辑资产中的物理路径成员。所有路径均为项目根内使用 `/` 分隔的相对路径。 */
data class RecognizedAssetMember(
    val relativePath: String,
    val role: RecognitionPathRole,
    val ownership: RecognitionOwnership = RecognitionOwnership.PRIMARY,
    val entryPoint: Boolean = false,
)

/**
 * 项目识别明细中的一个逻辑资产组。
 *
 * [id] 使用应用生成的 UUID 保持跨扫描稳定；路径和内容指纹只用于判断过期或疑似移动。
 */
data class RecognizedAsset(
    val id: String,
    val name: String,
    val kind: RecognizedAssetKind,
    val rootRelativePath: String?,
    val members: List<RecognizedAssetMember>,
    val supportedTools: Set<ToolType> = emptySet(),
    val source: RecognitionSource,
    val confidence: Double,
    val evidence: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val userConfirmed: Boolean = false,
    /** Skill 根外的人工文件依赖；其它资产类型必须保持为空。 */
    val externalDependencies: List<SkillExternalDependency> = emptyList(),
)

/**
 * 判断该逻辑资产是否已经由普通项目扫描形成有效项目制品，无需在 AI 整理界面重复确认。
 *
 * 只有 [RecognitionSource.DETERMINISTIC_SCANNER] 的 Skill/MCP/Rule 满足该语义。任意目录中的
 * `SKILL.md`、插件 Manifest 或目录启发式即使置信度很高，仍只是 AI 整理候选，不能借本函数绕过
 * 用户确认。用户修改类型后来源会提升为 [RecognitionSource.USER]，自然重新进入待确认流程。
 */
fun RecognizedAsset.isEffectiveFromStandardScan(): Boolean =
    source == RecognitionSource.DETERMINISTIC_SCANNER &&
        kind in STANDARD_SCAN_EFFECTIVE_KINDS

/** 普通扫描当前能够直接形成项目发现结果的三种识别类型。 */
private val STANDARD_SCAN_EFFECTIVE_KINDS = setOf(
    RecognizedAssetKind.SKILL,
    RecognizedAssetKind.MCP_CONFIG,
    RecognizedAssetKind.RULE,
)

/**
 * 用户对项目内某个 AI 识别资产作出的长期决策。
 *
 * [CONFIRMED] 表示该路径上的类型结论已经由用户确认；[IGNORED] 表示用户移除了尚未确认的候选；
 * [REVOKED] 表示用户撤销了此前的正式确认。后两种状态都必须在后续规则扫描和 AI 合并之前过滤，
 * 防止相同路径仅因新批次 UUID 或 CLI 再次返回而重新出现。
 */
enum class AiAssetDecisionState {
    CONFIRMED,
    IGNORED,
    REVOKED,
}

/**
 * 项目级 AI 资产人工决策记录。
 *
 * [identityKey] 是由项目内代表路径生成的大小写无关稳定键，不含绝对路径和文件正文；[relativePath]
 * 只用于审计和未来界面解释。[runId]、[assetId] 记录最后一次产生决策的识别现场，不参与匹配，
 * 因为逻辑 UUID 会随拆分、合并或历史实现变化。
 */
data class ProjectAiAssetDecision(
    val projectId: String,
    val identityKey: String,
    val relativePath: String,
    val state: AiAssetDecisionState,
    val assetKind: RecognizedAssetKind,
    val runId: String,
    val assetId: String,
    val updatedAt: Instant,
)

/**
 * 返回资产用于持久化人工决策的代表路径。
 *
 * 单根资产始终使用根路径；跨目录资产依次选入口、ROOT 成员、PRIMARY 成员和字典序首成员。这样在
 * AI 改变成员顺序或生成新 UUID 时仍会命中同一人工决定，同时路径真正移动后会被视为新的现场。
 *
 * @throws IllegalArgumentException 资产既没有根路径也没有任何成员时抛出；这种资产无法安全建立决策。
 */
fun RecognizedAsset.decisionRelativePath(): String {
    rootRelativePath?.let { return normalizeDecisionPath(it) }
    val candidate = members.asSequence()
        .sortedWith(
            compareBy<RecognizedAssetMember>(
                { if (it.entryPoint) 0 else 1 },
                { if (it.role == RecognitionPathRole.ROOT) 0 else 1 },
                { if (it.ownership == RecognitionOwnership.PRIMARY) 0 else 1 },
                { normalizeDecisionPath(it.relativePath).lowercase(Locale.ROOT) },
            ),
        )
        .firstOrNull()
        ?: throw IllegalArgumentException("识别资产“$name”没有可用于保存人工决策的项目内路径")
    return normalizeDecisionPath(candidate.relativePath)
}

/**
 * 生成项目范围内的资产决策键。
 *
 * Windows 项目路径按大小写不敏感处理，分隔符统一为 `/`。该键只能用于 AI 识别人工决策，不得
 * 代替同步协议中的规范化绝对路径或内容 Hash。
 */
fun RecognizedAsset.decisionIdentityKey(): String =
    "path:${decisionRelativePath().lowercase(Locale.ROOT)}"

/**
 * 返回该资产可用于命中历史人工决策的全部路径键。
 *
 * 持久化时只需保存稳定代表路径，但读取时同时检查根和全部成员：即使 AI 下一轮把跨目录资产重新
 * 分组、改变根或成员顺序，只要仍包含用户处理过的代表路径，就会命中原决定。调用方必须在多个
 * 命中记录中选择 [ProjectAiAssetDecision.updatedAt] 最新者，保证后续重新确认能够覆盖旧负向决定。
 */
fun RecognizedAsset.decisionMatchIdentityKeys(): Set<String> = buildSet {
    rootRelativePath?.let { root ->
        add("path:${normalizeDecisionPath(root).lowercase(Locale.ROOT)}")
    }
    members.forEach { member ->
        add("path:${normalizeDecisionPath(member.relativePath).lowercase(Locale.ROOT)}")
    }
    // 无成员的非法资产仍交给 decisionRelativePath 给出明确异常，不能安静地产生空匹配集合。
    if (isEmpty()) add(decisionIdentityKey())
}

/** 把领域模型已经校验过的项目相对路径收敛为稳定展示/匹配形式。 */
private fun normalizeDecisionPath(path: String): String =
    path.replace('\\', '/').removePrefix("./").trimEnd('/').ifBlank { "." }

/**
 * 资产只读预览中的一个真实文件系统条目。
 *
 * [relativePath] 始终是项目根内使用 `/` 分隔的相对路径；[sizeBytes] 只对普通文件有值。
 * 该模型不携带文件正文，因此可以安全地用于目录清单展示和文件选择。
 */
data class RecognizedAssetPreviewEntry(
    val relativePath: String,
    val directory: Boolean,
    val sizeBytes: Long? = null,
)

/**
 * 单个逻辑资产的只读目录清单。
 *
 * [truncated] 表示资产内容超过应用的展示条目上限；此时用户仍可打开本地文件夹查看完整现场，
 * 应用不会为了预览而无上限遍历大型工程目录。
 */
data class RecognizedAssetPreview(
    val assetId: String,
    val assetName: String,
    val entries: List<RecognizedAssetPreviewEntry>,
    val truncated: Boolean,
)

/**
 * 一个项目内普通文本文件的有界只读正文。
 *
 * [truncated] 为 `true` 时，[content] 只包含文件开头的安全上限内容；预览不修改文件，也不会把正文
 * 写入 SQLite、普通日志或项目 Hash。
 */
data class RecognizedAssetTextPreview(
    val relativePath: String,
    val content: String,
    val truncated: Boolean,
)

/** 当前文件系统物理树中的一行；该快照只用于二级确认框展示，不持久化文件正文。 */
data class RecognitionPathEntry(
    val relativePath: String,
    val directory: Boolean,
    val depth: Int,
    val assetIds: Set<String>,
    val suggestedKind: RecognizedAssetKind?,
)

/** 一次可跨应用重启恢复的结构化识别草稿。 */
data class RecognitionDraft(
    val id: String,
    val projectId: String,
    val projectFingerprint: String,
    val status: RecognitionRunStatus,
    val accessMode: AiAccessMode,
    val cliTool: ToolType?,
    val cliVersion: String?,
    val assets: List<RecognizedAsset>,
    val createdAt: Instant,
    val updatedAt: Instant,
    val confirmedAt: Instant? = null,
    val errorSummary: String? = null,
)

/** 源码直读授权；授权只对项目 ID、规范化根路径和 CLI 类型的精确组合有效。 */
data class ProjectAiAccessPolicy(
    val projectId: String,
    val normalizedRootPath: String,
    val cliTool: ToolType,
    val accessMode: AiAccessMode,
    val confirmedAt: Instant,
)

/**
 * CLI 安装、登录和只读能力探测结果。
 *
 * [modelCatalog] 是连接成功后的附加能力快照。模型读取失败不会把 [status] 从 [AiCliCapabilityStatus.READY]
 * 改为失败，避免供应商临时目录故障阻断“CLI 默认模型”或人工模型 ID。
 */
data class AiCliCapability(
    val tool: ToolType,
    val status: AiCliCapabilityStatus,
    val version: String? = null,
    val message: String? = null,
    val modelCatalog: AiCliModelCatalog = AiCliModelCatalog(AiModelCatalogStatus.NOT_CHECKED),
)

/** 原始输出有界缓冲对 UI 暴露的快照。 */
data class RawCliOutputSnapshot(
    val chunks: List<RawCliOutputChunk>,
    val receivedBytes: Long,
    val retainedBytes: Int,
    val truncated: Boolean,
)

/** 当前项目 AI 识别窗口消费的运行状态。 */
data class AiRecognitionSessionSnapshot(
    val requestId: String? = null,
    val projectId: String? = null,
    val status: RecognitionRunStatus? = null,
    val queuePosition: Int? = null,
    val draft: RecognitionDraft? = null,
    val pathEntries: List<RecognitionPathEntry> = emptyList(),
    /**
     * 当前项目会抑制后续识别的人工操作项，仅包含 `IGNORED / REVOKED`。
     *
     * UI 将其作为可恢复的回收站展示；列表不包含源码正文、绝对路径或正式 `CONFIRMED` 事实。
     */
    val suppressingDecisions: List<ProjectAiAssetDecision> = emptyList(),
    val rawOutput: RawCliOutputSnapshot = RawCliOutputSnapshot(emptyList(), 0L, 0, false),
    val capability: AiCliCapability? = null,
    /** `true` 表示正在执行用户主动触发的 CLI 安装、版本、登录状态及模型目录读取。 */
    val capabilityChecking: Boolean = false,
    val message: String? = null,
)
