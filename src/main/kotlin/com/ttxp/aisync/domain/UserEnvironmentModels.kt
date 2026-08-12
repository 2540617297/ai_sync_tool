package com.ttxp.aisync.domain

import java.nio.file.Path
import java.util.Locale

/**
 * 用户级配置约定在当前计算机上的可发现状态。
 *
 * 用户目录并不是一个“项目”，因此这里单独描述每个官方/兼容目录的位置和状态，避免把用户级
 * 配置伪装成项目登记后混入项目扫描缓存。界面可以据此同时展示“已经存在的目录”和“产品只在
 * 设置界面维护、没有可扫描目录”的能力边界。
 */
enum class UserConfigurationLocationState(val displayName: String) {
    /** 对应文件或目录当前存在，扫描器已经尝试读取其中的受支持制品。 */
    PRESENT("已发现"),

    /** 约定路径当前不存在；这不是扫描错误，只表示用户还没有创建该类配置。 */
    MISSING("未创建"),

    /** 产品提供用户级能力，但官方没有公开可由本应用安全读取的独立文件目录。 */
    PRODUCT_SETTINGS_ONLY("产品设置"),
}

/**
 * 一个工具、一类制品对应的用户级配置位置。
 *
 * @param tool 该路径所属的 AI 工具。
 * @param type 该路径承载的制品类型。
 * @param path 规范化绝对路径；[UserConfigurationLocationState.PRODUCT_SETTINGS_ONLY] 时为 `null`。
 * @param state 当前路径状态。
 * @param description 面向用户解释路径用途、兼容关系或只读限制的简短说明。
 */
data class UserConfigurationLocation(
    val tool: ToolType,
    val type: ArtifactType,
    val path: Path?,
    val state: UserConfigurationLocationState,
    val description: String,
)

/**
 * 从当前操作系统用户目录只读发现的一项 Skill、MCP 或 Rule。
 *
 * 一个物理目录可能同时被多个工具消费，例如 `~/.agents/skills` 同时服务 Codex 与 Cursor。
 * 因此本模型使用 [tools] 集合而不是复制多条相同路径；项目生效关系计算时再按工具展开，既能
 * 保持用户环境视图简洁，也不会丢失每个工具的实际作用范围。
 *
 * @param name Skill 从 frontmatter 或路径推导，Rule 从路径推导，MCP 使用脱敏解析得到的 Server 名称。
 * @param type 制品类型。
 * @param tools 会读取该物理配置的工具集合，不能为空。
 * @param path 制品文件或目录的规范化绝对路径。
 * @param contentFingerprint 可安全比较的内容 SHA-256。MCP 配置可能包含明文密钥，因此固定为
 * `null`，禁止将整个配置正文纳入普通 Hash；Skill 与 Rule 才会提供该值。
 * @param metadata 只包含安全摘要的元数据，不得包含配置正文、环境变量值、Header 或令牌。
 * @param recognitionReason 说明该项为什么被识别，以及共享路径由哪些工具消费。
 */
data class UserConfigurationArtifact(
    val name: String,
    val type: ArtifactType,
    val tools: Set<ToolType>,
    val path: Path,
    val contentFingerprint: String?,
    val metadata: Map<String, String> = emptyMap(),
    val recognitionReason: String,
) {
    init {
        require(tools.isNotEmpty()) { "用户级配置至少需要关联一个工具。" }
    }
}

/**
 * 用户环境列表使用的一条逻辑配置。
 *
 * 同名 Skill 或同名 MCP Server 可能分别存在于 Codex、Cursor、Claude 的不同用户目录。主列表按
 * 逻辑身份只显示一行，[sources] 保留全部物理来源，详情抽屉再逐项展示所属工具、路径和安全摘要。
 * Rule 当前不跨工具猜测同名语义，因此分组服务会让每个 Rule 物理文件保持独立。
 *
 * @param name 逻辑配置展示名称。
 * @param type Skill、MCP 或 Rule。
 * @param sources 构成该逻辑配置的非空用户级物理来源列表。
 */
data class UserConfigurationArtifactGroup(
    val name: String,
    val type: ArtifactType,
    val sources: List<UserConfigurationArtifact>,
) {
    init {
        require(sources.isNotEmpty()) { "用户级逻辑配置至少需要一个物理来源。" }
        require(sources.all { source -> source.type == type }) { "用户级逻辑配置不能混合不同制品类型。" }
    }

    /** 所有物理来源声明的消费工具并集，用于列表筛选和详情摘要。 */
    val tools: Set<ToolType> = sources.flatMapTo(linkedSetOf(), UserConfigurationArtifact::tools)
}

/**
 * 当前用户环境的一次内存只读扫描快照。
 *
 * 该快照不进入 SQLite，不参与项目扫描缓存、订阅、基线或恢复。每次进入项目页或用户主动刷新时
 * 重新构建，保证界面展示的是当前用户目录事实，同时避免为跨项目共享数据制造重复持久化副本。
 *
 * @param userHome 扫描使用的用户主目录。
 * @param artifacts 成功识别的用户级物理来源；MCP 按 Server 拆分，同名跨工具聚合由展示服务完成。
 * @param locations 所有受支持配置位置及其存在状态，包括没有独立文件的产品设置项。
 * @param issues 读取或解析单个路径时产生的非致命问题。
 * @param durationMillis 扫描耗时，单位为毫秒。
 */
data class UserEnvironmentScanResult(
    val userHome: Path,
    val artifacts: List<UserConfigurationArtifact>,
    val locations: List<UserConfigurationLocation>,
    val issues: List<ScanIssue>,
    val durationMillis: Long,
)

/**
 * 用户级与项目级同一逻辑配置之间的展示关系。
 *
 * 该状态只描述只读扫描结论，不授权任何覆盖、删除或同步操作。尤其 Rule 往往是叠加加载而不是
 * “同名覆盖”，MCP 也可能因工具不同而具有不同优先级，所以不能用一个通用冲突布尔值代替。
 */
enum class EffectiveArtifactState(
    val displayName: String,
    val requiresAttention: Boolean,
) {
    /** 只在用户目录发现，当前项目没有同工具、同逻辑身份的项目副本。 */
    USER_ONLY("仅用户级", false),

    /** 只在项目中发现，不受同名用户配置影响。 */
    PROJECT_ONLY("仅项目级", false),

    /** 两级安全指纹一致；当前只能对 Skill 和普通 Rule 正文得出该结论。 */
    SAME_CONTENT("内容一致", false),

    /** 两级安全指纹不同，需要用户决定哪一份应作为权威来源。 */
    CONTENT_MISMATCH("内容不一致", true),

    /** 工具文档明确项目级配置优先于用户级同项配置。 */
    PROJECT_OVERRIDES("项目级覆盖", false),

    /** 两级规则会共同进入生效链，不能把它误报成简单覆盖。 */
    LOADED_TOGETHER("同时加载", false),

    /** 当前无法从文件级扫描可靠证明覆盖关系或内容等价，需要人工查看产品设置。 */
    REQUIRES_REVIEW("需要检查", true),
}

/**
 * 一个工具下某个逻辑制品的用户级/项目级生效关系。
 *
 * @param name 优先采用项目扫描名称，项目不存在时采用用户级名称。
 * @param type 制品类型。
 * @param tool 当前关系所属工具；共享用户目录会为每个工具形成独立关系。
 * @param userSources 命中该逻辑身份的用户级物理来源，允许为空或存在多个兼容目录副本。
 * @param projectSources 命中该逻辑身份的项目级物理来源，允许为空或存在多个标准目录副本。
 * @param state 根据制品类型和工具优先级得出的只读关系状态。
 * @param explanation 面向详情视图解释为什么得出该状态，不包含配置正文或密钥。
 */
data class EffectiveArtifactRelation(
    val name: String,
    val type: ArtifactType,
    val tool: ToolType,
    val userSources: List<UserConfigurationArtifact>,
    val projectSources: List<DiscoveredArtifact>,
    val state: EffectiveArtifactState,
    val explanation: String,
)

/**
 * 具体项目主表使用的一条逻辑配置汇总。
 *
 * [EffectiveArtifactRelation] 仍负责表达“单个工具下”的真实生效语义；本模型只在展示边界把同名
 * Skill 的 Codex/Cursor/Claude 关系收成一行，避免共享用户 Skill 和多个项目副本重复铺满主表。
 * 详情抽屉通过 [relations] 继续逐工具展示状态和解释，不会因汇总丢失覆盖关系。
 *
 * @param name 主表展示名称。
 * @param type 制品类型。
 * @param relations 构成该逻辑行的非空工具关系列表。
 */
data class EffectiveArtifactGroup(
    val name: String,
    val type: ArtifactType,
    val relations: List<EffectiveArtifactRelation>,
) {
    init {
        require(relations.isNotEmpty()) { "项目逻辑配置汇总至少需要一条工具关系。" }
        require(relations.all { relation -> relation.type == type }) { "项目逻辑配置汇总不能混合制品类型。" }
    }

    /** 汇总行覆盖的工具集合。 */
    val tools: Set<ToolType> = relations.mapTo(linkedSetOf(), EffectiveArtifactRelation::tool)

    /**
     * 去重后的用户物理来源。
     *
     * 共享 `.agents/skills` 会分别进入 Codex/Cursor 工具关系；按类型、名称、路径去重后，抽屉只
     * 展示一次实际目录，同时来源卡片自身仍标明它被哪些工具读取。
     */
    val userSources: List<UserConfigurationArtifact> = relations
        .flatMap(EffectiveArtifactRelation::userSources)
        .distinctBy { source ->
            Triple(source.type, source.name.lowercase(Locale.ROOT), source.path.toAbsolutePath().normalize())
        }

    /** 按工具和路径去重后的项目物理来源；不同工具的相同相对路径仍是独立协议来源。 */
    val projectSources: List<DiscoveredArtifact> = relations
        .flatMap(EffectiveArtifactRelation::projectSources)
        .distinctBy { source -> Triple(source.type, source.tool, source.path.toAbsolutePath().normalize()) }

    /** 任一工具关系需要关注时，汇总行也必须进入“不一致”视图。 */
    val requiresAttention: Boolean = relations.any { relation -> relation.state.requiresAttention }

    /**
     * 主表紧凑状态文字。
     *
     * 单工具保持原状态；多工具存在问题时显示“存在不一致”，否则显示“多工具汇总”。详细差异
     * 进入抽屉逐工具查看，避免在主表把同一 Skill 重新拆成多行。
     */
    val statusDisplayName: String = when {
        relations.size == 1 -> relations.single().state.displayName
        requiresAttention -> "存在不一致"
        else -> "多工具汇总"
    }
}
