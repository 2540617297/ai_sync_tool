package com.ttxp.aisync.domain

import java.nio.file.Path

/**
 * MCP Server 使用的连接方式。
 *
 * [UNKNOWN] 只用于保守承载未来工具新增但当前版本尚未理解的传输类型；解析器仍会把原始字段
 * 放入未知字段集合，后续写入不得擅自删除。
 */
enum class McpTransport {
    /** 由本地子进程通过标准输入输出通信。 */
    STDIO,

    /** 使用 MCP Streamable HTTP 或普通 HTTP 端点通信。 */
    HTTP,

    /** 使用旧版 Server-Sent Events 端点通信。 */
    SSE,

    /** 当前版本无法安全归类的工具专属传输。 */
    UNKNOWN,
}

/** Secret 引用的首选解析来源；执行期仍允许当前进程环境优先、本地安全存储兜底。 */
enum class SecretSource {
    /** 从目标机器进程环境变量读取。 */
    ENVIRONMENT,
}

/**
 * 中央配置中的密钥引用，不包含任何真实密钥内容。
 *
 * @property id 应用内部稳定引用名，格式为 `mcp.<server>.<field>`，仅包含规范化标识。
 * @property source 密钥解析来源；当前默认使用环境变量。
 * @property sourceKey 在对应来源中查找真实值的键名，例如 `GITHUB_TOKEN`。
 */
data class SecretRef(
    val id: String,
    val source: SecretSource,
    val sourceKey: String,
)

/**
 * MCP 环境变量或 Header 的安全值。
 *
 * 用户明确选择普通值时使用 [Literal]，包括名称疑似 Token/密码的字段；UI 应告知其会进入中央快照、
 * Hash 和目标配置，但不得代替用户强制改变选择。显式环境变量占位符或用户选择“环境变量”时使用
 * [Secret]，从而只保存引用元数据。
 */
sealed interface McpConfigValue {
    /** 非敏感、允许进入中央快照的普通文本。 */
    data class Literal(val value: String) : McpConfigValue

    /** 只保存解析方式、不保存真实值的密钥引用。 */
    data class Secret(val reference: SecretRef) : McpConfigValue
}

/**
 * 与具体 JSON/TOML 库无关的原始配置值，用于保留当前版本尚未建模的字段。
 *
 * 该结构不会自动出现在日志或 UI；显示时必须经过脱敏渲染器。对象使用有序 Map，数组保持原顺序，
 * 以便后续局部写回时最大程度保留用户语义。
 */
sealed interface McpRawValue {
    data object NullValue : McpRawValue
    data class StringValue(val value: String) : McpRawValue
    data class SecretValue(val reference: SecretRef) : McpRawValue
    data class IntegerValue(val value: Long) : McpRawValue
    data class DecimalValue(val value: Double) : McpRawValue
    data class BooleanValue(val value: Boolean) : McpRawValue
    data class ArrayValue(val values: List<McpRawValue>) : McpRawValue
    data class ObjectValue(val values: Map<String, McpRawValue>) : McpRawValue
}

/**
 * 跨 Codex、Cursor、Claude Code 的统一 MCP Server 定义。
 *
 * @property name Server 在配置文件中的稳定名称。
 * @property transport 归一化连接方式。
 * @property command STDIO 启动命令；非 STDIO 时为空。
 * @property arguments STDIO 参数，保持原始顺序。
 * @property url HTTP/SSE 端点；STDIO 时为空。
 * @property workingDirectory STDIO 子进程工作目录；允许相对路径文本，写入前必须按目标工具校验。
 * @property environment 传递给子进程的环境变量；Literal 或 Secret 由用户显式选择，疑似敏感只警告。
 * @property forwardedEnvironmentVariables 只转发变量名、不读取变量值的环境变量列表。
 * @property headers 静态 HTTP Header；认证字段允许用户明确选择 Literal，但 UI 必须提示持久化风险。
 * @property environmentHeaders Header 名到环境变量名的映射，本身不包含密钥。
 * @property bearerToken 从环境变量读取 Bearer Token 的显式引用。
 * @property enabled 是否启用；为空表示沿用目标工具默认值。
 * @property required 初始化失败是否阻断工具启动；不支持该字段的工具保持为空。
 * @property enabledTools MCP 工具白名单；空集合表示未声明。
 * @property disabledTools MCP 工具黑名单；空集合表示未声明。
 * @property unknownFields Server 内未建模字段，必须在同格式局部写入时原样保留。
 */
data class McpServerDefinition(
    val name: String,
    val transport: McpTransport,
    val command: String?,
    val arguments: List<String>,
    val url: String?,
    val workingDirectory: String?,
    val environment: Map<String, McpConfigValue>,
    val forwardedEnvironmentVariables: List<String>,
    val headers: Map<String, McpConfigValue>,
    val environmentHeaders: Map<String, String>,
    val bearerToken: SecretRef?,
    val enabled: Boolean?,
    val required: Boolean?,
    val enabledTools: List<String>,
    val disabledTools: List<String>,
    val unknownFields: Map<String, McpRawValue>,
)

/**
 * 单个工具配置文件解析后的统一 MCP 文档。
 *
 * @property tool 源配置所属工具。
 * @property sourcePath 源文件绝对规范化路径。
 * @property servers 按配置顺序保留的 Server 列表。
 * @property unknownTopLevelFields MCP 容器之外或容器内尚未建模的顶层字段；后续写入必须保留。
 */
data class McpConfigurationDocument(
    val tool: ToolType,
    val sourcePath: Path,
    val servers: List<McpServerDefinition>,
    val unknownTopLevelFields: Map<String, McpRawValue>,
)

/**
 * MCP 解析结果及非致命兼容性警告。
 *
 * 语法错误会抛出异常并由项目扫描器记录为 ScanIssue；未知传输或非标准字段属于可继续处理的
 * 兼容性情况，放入 [warnings] 供 UI 展示。
 */
data class McpParseResult(
    val document: McpConfigurationDocument,
    val warnings: List<String>,
)

/**
 * 项目 MCP 配置文件中单个 Server 的可导入副本。
 *
 * @property projectId 来源项目 ID。
 * @property projectName 来源项目展示名。
 * @property tool 源配置工具。
 * @property sourcePath MCP 配置文件路径。
 * @property sourceChecksum 扫描缓存记录的整文件 Hash，导入前用于过期检查。
 * @property server 已完成 SecretRef 保护的统一 Server 定义。
 * @property warnings 解析该配置时产生的兼容性警告；导入后仍需展示给用户。
 */
data class McpServerOccurrence(
    val projectId: String,
    val projectName: String,
    val tool: ToolType,
    val sourcePath: Path,
    val sourceChecksum: String,
    val server: McpServerDefinition,
    val warnings: List<String>,
)

/**
 * 项目级或用户级 MCP 共享配置文件的有界只读预览。
 *
 * @property serverName 触发查看动作的 MCP Server 名称；共享文件可能还包含其它 Server。
 * @property sourceLabel 来源作用域摘要，例如“项目 A / Cursor”或“用户级 / Codex”。
 * @property sourcePath 已由应用服务重新校验的规范化绝对文件路径。
 * @property content 严格 UTF-8 文本；仅返回当前预览窗口，不进入数据库、普通日志或内容 Hash。
 * @property truncated 原文件超过预览上限时为 `true`，此时 [content] 只包含安全字节边界内的前缀。
 */
data class McpSourceFilePreview(
    val serverName: String,
    val sourceLabel: String,
    val sourcePath: Path,
    val content: String,
    val truncated: Boolean,
)

/**
 * 制品库中央 MCP 表格与详情面板使用的聚合记录。
 *
 * @property artifact 通用中央制品记录；没有 ACTIVE Revision 时仍保留在列表中，供用户查看历史或重新激活。
 * @property server 当前 ACTIVE Revision 恢复出的统一 Server；停用或快照损坏时为空。
 * @property activeRevision 当前生效 Revision；与 [server] 一起为空表示制品已停用。
 * @property secretRefKeys 统一配置声明的全部密钥来源键，不包含任何真实值。
 * @property missingSecretRefKeys 当前机器无法从环境变量或本地安全存储解析的来源键。
 * @property supportedTools 能够无损接收该 Server 的目标工具；结果只代表结构兼容，不代表已经订阅或部署。
 * @property warnings 单条快照读取失败或兼容性异常的安全提示；不得包含配置明文。
 */
data class ManagedMcpLibraryItem(
    val artifact: CentralArtifact,
    val server: McpServerDefinition?,
    val activeRevision: ArtifactRevision?,
    val secretRefKeys: List<String>,
    val missingSecretRefKeys: List<String>,
    val supportedTools: Set<ToolType>,
    val warnings: List<String>,
)

/** 项目发现结果与中央 MCP 的关系；判断依据是脱敏跨工具语义指纹，而不是原配置文件 Hash。 */
enum class DiscoveredMcpLibraryState(val displayName: String) {
    /** 中央库中没有可关联的同名或同内容 Server。 */
    NOT_IMPORTED("未入库"),

    /** 项目 Server 与中央 ACTIVE Revision 完全一致。 */
    SAME_AS_CENTRAL("已入库"),

    /** 已有关联中央 Server，但当前项目内容会形成新的 Revision。 */
    DIFFERENT_FROM_CENTRAL("存在差异"),

    /** 中央历史存在相同 Revision，但该制品当前没有 ACTIVE 版本。 */
    CENTRAL_INACTIVE("中央已停用"),
}

/**
 * “项目发现”弹窗中的一条去重 MCP Server。
 *
 * 相同名称和跨工具语义指纹的多个项目副本合并展示；导入时仍取 [occurrences] 中的一条并由服务层
 * 重新校验扫描缓存和实时文件 Hash，因此该模型不能绕过并发修改检查。
 */
data class DiscoveredMcpGroup(
    val name: String,
    val transport: McpTransport,
    /** 仅用于发现归并的跨工具语义指纹，不是中央 Revision 的完整内容 Hash。 */
    val contentHash: String,
    val occurrences: List<McpServerOccurrence>,
    val state: DiscoveredMcpLibraryState,
    val centralArtifactId: String?,
)

/**
 * 用户选择 MCP JSON/TOML 文件后的只读导入候选。
 *
 * @property sourcePath 用户明确选择的规范化绝对路径，仅用于 Revision 来源追溯。
 * @property sourceTool 按文件格式选择的解析协议；JSON 使用跨 Cursor/Claude 兼容结构，TOML 使用 Codex。
 * @property server 统一 Server；Literal 按用户输入保留，SecretRef 只包含来源键。
 * @property warnings 解析器产生的非致命兼容性提示。
 */
data class McpFileImportCandidate(
    val sourcePath: Path,
    val sourceTool: ToolType,
    val server: McpServerDefinition,
    val warnings: List<String>,
    /** 非空时必须先取得用户逐项决策；对象仅存活于当前导入窗口，不得写入日志或数据库。 */
    val envFilePlan: McpEnvFileImportPlan? = null,
)

/** 用户对 Cursor `envFile` 中单个变量作出的显式导入决策。 */
enum class McpEnvFileValueChoice {
    /** 把 dotenv 实际值作为普通值写入中央 Revision；值会参与 Hash，并投影到三端配置。 */
    LITERAL,

    /** 把实际值写入 Windows 当前用户环境变量，中央 Revision 只保存变量名引用。 */
    USER_ENVIRONMENT,

    /** 本次不把该变量转成 env；中央保留原始 envFile，使编辑器和 Cursor 仍可使用该声明。 */
    IGNORE,
}

/**
 * `envFile` 中一个仅供交互使用的短生命周期变量。
 *
 * 实际值刻意放在私有字段中，默认字符串表示永远脱敏，避免 Compose 状态、异常或调试输出无意泄露。
 * UI 只有在用户主动展开预览或确认“值/环境变量”时才通过 [revealValue] 读取；对象不得持久化。
 */
class McpEnvFileVariable(
    val name: String,
    private val value: String,
    val suspectedSecret: Boolean,
) {
    /** 返回当前内存中的 dotenv 实际值；调用方不得记录、序列化或加入普通错误消息。 */
    fun revealValue(): String = value

    override fun toString(): String =
        "McpEnvFileVariable(name=$name, value=<redacted>, suspectedSecret=$suspectedSecret)"
}

/**
 * Cursor `envFile` 的待决策导入计划。
 *
 * @property server 原始统一 Server，仍携带 `envFile`，仅用于最终转换。
 * @property configurationPath 解析相对 dotenv 路径的原始配置文件位置。
 * @property variables 排除显式 `env` 重复键后，需要用户逐项选择的变量。
 * @property shadowedVariableNames 已由 Server 显式 `env` 覆盖、不会重复询问的变量名。
 */
class McpEnvFileImportPlan(
    val server: McpServerDefinition,
    val configurationPath: Path?,
    val variables: List<McpEnvFileVariable>,
    val shadowedVariableNames: List<String>,
) {
    override fun toString(): String =
        "McpEnvFileImportPlan(server=${server.name}, variables=${variables.map { it.name }}, " +
            "shadowedVariableNames=$shadowedVariableNames)"
}

/**
 * 同步中心展示的中央 MCP 摘要。
 *
 * @property artifact 中央制品数据库记录，必须具有 ACTIVE Revision。
 * @property transport 中央统一模型中的连接方式。
 * @property secretRefKeys Server 声明的全部 SecretRef 来源键；只保存键名，不包含对应值。
 * @property missingSecretRefKeys 当前机器无法解析的来源键；UI 用它提示风险，但不得尝试展示值。
 * @property warnings 读取中央快照时产生的脱敏问题；正常记录为空。
 */
data class McpCentralArtifactSummary(
    val artifact: CentralArtifact,
    val transport: McpTransport,
    val secretRefKeys: List<String>,
    val missingSecretRefKeys: List<String>,
    val warnings: List<String>,
)

/** MCP 结构化差异类型；不会包含任何密钥明文。 */
enum class McpDifferenceType {
    SERVER_ADDED,
    SERVER_REMOVED,
    FIELD_CHANGED,
}

/**
 * 单条脱敏 MCP 差异。
 *
 * @property serverName 发生变化的 Server 名称。
 * @property fieldPath 统一模型字段路径，例如 `environment.API_TOKEN`。
 * @property beforeSummary 旧值的安全摘要；密钥固定显示为 SecretRef，不包含明文。
 * @property afterSummary 新值的安全摘要；密钥固定显示为 SecretRef，不包含明文。
 */
data class McpDifference(
    val type: McpDifferenceType,
    val serverName: String,
    val fieldPath: String,
    val beforeSummary: String?,
    val afterSummary: String?,
)

/**
 * 一个项目级或用户级 MCP Server 与中央 ACTIVE Server 的完整只读对比结果。
 *
 * 两侧正文都是应用统一模型经过跨宿主语义归一化后的格式化 canonical JSON，只包含当前所选
 * Server，不包含共享配置文件中的其它 Server。宿主补出的等价默认字段不会形成视觉差异；Literal
 * 按产品语义原样保留，SecretRef 只包含引用元数据，不包含真实密钥。该对象仅供当前对比窗口使用，
 * 不得持久化到 SQLite 或写入普通日志，也不能替代 Revision 的完整 canonical Hash。
 *
 * @property differences 字段级差异及安全摘要，用于生成顶部原因说明。
 * @property sourceCanonicalText 来源 Server 的完整规范化配置文本，作为 Diff 左侧。
 * @property centralCanonicalText 中央 ACTIVE Server 的完整规范化配置文本，作为 Diff 右侧。
 */
data class McpCentralComparison(
    val differences: List<McpDifference>,
    val sourceCanonicalText: String,
    val centralCanonicalText: String,
)

/**
 * 一个项目级 MCP Server 与同工具用户级同名 Server 的完整只读对比结果。
 *
 * 两侧都经过跨宿主语义归一化，只包含被用户明确选择的单个 Server；共享配置中的其它 Server、
 * 环境变量实际值和普通日志均不参与。该对象只供当前对比窗口使用，不能作为同步或删除授权。
 *
 * @property differences 项目当前值到用户级当前值的字段差异。
 * @property projectCanonicalText 项目 Server 的规范化 canonical JSON，作为 Diff 左侧。
 * @property userCanonicalText 用户级 Server 的规范化 canonical JSON，作为 Diff 右侧。
 */
data class McpProjectUserComparison(
    val differences: List<McpDifference>,
    val projectCanonicalText: String,
    val userCanonicalText: String,
)

/**
 * 中央 ACTIVE MCP Server 与同工具用户级精确同名 Server 的完整只读对比结果。
 *
 * 中央位于左侧、用户级位于右侧；两侧都只包含单 Server 规范化 canonical，不包含共享配置中的
 * 其它条目。结果不持久化，也不能作为覆盖、同步或移除授权。
 */
data class McpCentralUserComparison(
    val differences: List<McpDifference>,
    val centralCanonicalText: String,
    val userCanonicalText: String,
)

/**
 * 单个 MCP 订阅的只读结构化计划。
 *
 * 与目录型 Skill 的 [SyncPlanOperation] 分离，防止现有目录替换执行器误把共享 MCP 配置文件整体覆盖。
 * 当前 M4 阶段只生成预览，后续必须交给专用局部配置写入器。
 */
data class McpSyncPlanOperation(
    val subscriptionId: String,
    val artifactId: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: Path,
    val activeVersionId: String,
    val operationType: SyncOperationType,
    val state: SyncState,
    val centralHash: String,
    /** 预览时整个共享配置文件的 Hash；执行前复核它，避免覆盖其它 Server 的并发修改。 */
    val targetFileHash: String?,
    val targetServerHash: String?,
    val baselineHash: String?,
    val differences: List<McpDifference>,
    val warnings: List<String>,
)

/** 按项目聚合的 MCP 只读计划；计划不落库且不能交给 Skill 执行器。 */
data class McpSyncPlan(
    val projectId: String,
    val projectName: String,
    val operations: List<McpSyncPlanOperation>,
    val warnings: List<String>,
)
