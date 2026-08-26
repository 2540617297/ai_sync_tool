package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportResult
import com.ttxp.aisync.domain.ArtifactOccurrence
import com.ttxp.aisync.domain.ArtifactDeactivationResult
import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactRemovalImpact
import com.ttxp.aisync.domain.ArtifactRemovalResult
import com.ttxp.aisync.domain.ArtifactRevision
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import com.ttxp.aisync.domain.CentralSkillEditDraft
import com.ttxp.aisync.domain.CentralSkillEditFile
import com.ttxp.aisync.domain.DiscoveredRuleGroup
import com.ttxp.aisync.domain.DiscoveredRuleLibraryState
import com.ttxp.aisync.domain.DiscoveredMcpGroup
import com.ttxp.aisync.domain.DiscoveredMcpLibraryState
import com.ttxp.aisync.domain.SkillComparisonGroup
import com.ttxp.aisync.domain.SkillCentralImportApproval
import com.ttxp.aisync.domain.SkillCentralImportConflict
import com.ttxp.aisync.domain.SkillCentralImportConfirmationRequired
import com.ttxp.aisync.domain.SkillDirectoryRefreshIssue
import com.ttxp.aisync.domain.SkillDirectoryRefreshResult
import com.ttxp.aisync.domain.SkillOccurrence
import com.ttxp.aisync.domain.SkillVariantComparison
import com.ttxp.aisync.domain.SkillVariantSource
import com.ttxp.aisync.domain.McpServerOccurrence
import com.ttxp.aisync.domain.McpSourceFilePreview
import com.ttxp.aisync.domain.McpFileImportCandidate
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.McpEnvFileImportPlan
import com.ttxp.aisync.domain.McpConfigurationDocument
import com.ttxp.aisync.domain.McpCentralComparison
import com.ttxp.aisync.domain.McpCentralUserComparison
import com.ttxp.aisync.domain.McpDifference
import com.ttxp.aisync.domain.McpProjectUserComparison
import com.ttxp.aisync.domain.ManagedMcpLibraryItem
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.ManagedRuleDraft
import com.ttxp.aisync.domain.ManagedRuleKind
import com.ttxp.aisync.domain.ManagedRuleContent
import com.ttxp.aisync.domain.ManagedClaudeSettings
import com.ttxp.aisync.domain.ManagedRuleLibraryItem
import com.ttxp.aisync.domain.ManagedRuleMetadata
import com.ttxp.aisync.domain.RuleOccurrence
import com.ttxp.aisync.domain.RuleCentralComparison
import com.ttxp.aisync.domain.RuleSourceFilePreview
import com.ttxp.aisync.domain.RuleCompatibilityAssessment
import com.ttxp.aisync.domain.RuleToolOverlay
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.SkillDependencyInclusionMode
import com.ttxp.aisync.domain.SkillDependencySourceKind
import com.ttxp.aisync.domain.SkillExternalDependency
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.McpCanonicalCodec
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpEnvFileConverter
import com.ttxp.aisync.infrastructure.McpUserEnvironmentValue
import com.ttxp.aisync.infrastructure.UserEnvironmentVariableStore
import com.ttxp.aisync.infrastructure.WindowsUserEnvironmentVariableStore
import com.ttxp.aisync.infrastructure.McpSemanticFingerprint
import com.ttxp.aisync.infrastructure.McpTargetCompatibilityPolicy
import com.ttxp.aisync.infrastructure.ManagedRuleSnapshotCodec
import com.ttxp.aisync.infrastructure.RuleConfigurationParser
import com.ttxp.aisync.infrastructure.RuleTargetFormatRenderer
import com.ttxp.aisync.infrastructure.ScanIgnoreRules
import com.ttxp.aisync.infrastructure.SkillExternalDependencyCodec
import com.ttxp.aisync.infrastructure.SkillExternalDependencyPolicy
import com.ttxp.aisync.infrastructure.SkillNamePolicy
import com.ttxp.aisync.infrastructure.SkillZipExtractor
import com.ttxp.aisync.infrastructure.database.CentralArtifactImportCommand
import com.ttxp.aisync.infrastructure.database.CentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.RuleMetadataWrite
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.charset.StandardCharsets
import java.nio.charset.CodingErrorAction
import java.nio.ByteBuffer
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * 管理项目 Skill/MCP/Rule 归集、中央制品导入、Rule 编辑、停用和安全移除。
 *
 * 面向新人的背景说明：本类是“制品库”页面背后的应用服务。Skill 仍按项目扫描副本归集、对比和
 * 导入；MCP 按单个 Server canonical 导入并保留用户选择的 Literal/SecretRef 语义；Rule 则按
 * 独立逻辑模块管理，Rule 名称和维护形态存入 V8 元数据表，结构化设置和 Markdown 正文存入目录式
 * Revision。中央仓库与用户项目目录完全隔离，因此本类的
 * 写操作只影响应用中央快照和数据库，不会直接修改微服务项目文件；真实发布由各类型同步执行器负责。
 *
 * “中央 Revision”概念说明：每次成功导入制品内容，都会在中央库里生成一个新的版本记录，
 * 内部编号形如 `r1`、`r2`……（简称 rN）。如果新导入内容和当前 ACTIVE（生效）版本的 Hash
 * 完全一样，就认为“没有变化”，不会新增版本号；只有内容 Hash 不同才会创建新的 Revision。
 * 历史 Revision 不会被物理删除，因此以前导入过的旧内容仍可追溯。Rule 名称属于路由和目标路径
 * 内容，修改 Rule 名称、概要、正文或目标生成设置都会形成或复用对应 Revision。
 *
 * SQLite 仓储和中央库文件系统是两个独立资源，因此“移除中央制品”采用文件先移入回收区、
 * 数据库后提交的补偿事务：数据库失败时把文件恢复到原路径。服务不会修改任何微服务目录。
 * 实例不保存可变状态，可由 Compose 的 IO 协程调用。
 */
class CentralArtifactService(
    private val repository: CentralArtifactRepository,
    private val storage: CentralRegistryStorage,
    private val fileHasher: FileHasher = FileHasher(),
    private val variantComparisonService: SkillVariantComparisonService = SkillVariantComparisonService(fileHasher),
    private val localFolderOpener: LocalFolderOpener = LocalFolderOpener(),
    private val mcpConfigurationParser: McpConfigurationParser = McpConfigurationParser(),
    private val mcpCanonicalCodec: McpCanonicalCodec = McpCanonicalCodec(),
    private val mcpSemanticFingerprint: McpSemanticFingerprint = McpSemanticFingerprint(mcpCanonicalCodec),
    private val mcpEnvFileConverter: McpEnvFileConverter = McpEnvFileConverter(),
    private val userEnvironmentVariableStore: UserEnvironmentVariableStore = WindowsUserEnvironmentVariableStore(),
    private val mcpDifferenceService: McpDifferenceService = McpDifferenceService(),
    private val mcpSecretRefInspector: McpSecretRefInspector = McpSecretRefInspector(),
    private val ruleConfigurationParser: RuleConfigurationParser = RuleConfigurationParser(),
    private val managedRuleSnapshotCodec: ManagedRuleSnapshotCodec = ManagedRuleSnapshotCodec(),
    private val ruleCompatibilityService: RuleCompatibilityService = RuleCompatibilityService(),
    /**
     * 项目关系和只读 Diff 必须复用同步规划器的真实目标投影，避免把 Cursor MDC 的完整源码 Hash
     * 与 Codex/Claude 去除或转换 frontmatter 后的目标文件直接比较。
     */
    private val ruleTargetFormatRenderer: RuleTargetFormatRenderer = RuleTargetFormatRenderer(),
    private val skillDependencyCodec: SkillExternalDependencyCodec = SkillExternalDependencyCodec(),
    /** ZIP 只在隔离临时目录解包，随后复用普通目录的结构、Hash 与中央原子导入流程。 */
    private val skillZipExtractor: SkillZipExtractor = SkillZipExtractor(),
    /** 用户级 Rule 移除备份根；测试注入隔离目录，生产默认使用统一持久备份目录。 */
    private val userRuleRemovalBackupsRoot: Path = AppPaths.backupsDirectory().resolve("user-rule-removals"),
) {
    /**
     * 按规范化名称归集扫描缓存中的 Skill，并以内容 Hash 判断同名副本是否一致。
     *
     * @return 按“变体优先、名称升序”排列的分组；没有扫描缓存时返回空列表。
     */
    fun listSkillComparisons(): List<SkillComparisonGroup> = repository
        .listSkillOccurrences()
        .groupBy { normalizeName(it.name) }
        .map { (normalizedName, occurrences) ->
            SkillComparisonGroup(
                normalizedName = normalizedName,
                displayName = occurrences.first().name,
                occurrences = occurrences.sortedWith(
                    compareBy<SkillOccurrence>({ it.projectName.lowercase() }, { it.tool.ordinal }, { it.path.toString() }),
                ),
                distinctHashes = occurrences.mapTo(linkedSetOf(), SkillOccurrence::checksum),
            )
        }
        .sortedWith(compareByDescending<SkillComparisonGroup> { it.distinctHashes.size }.thenBy { it.displayName.lowercase() })

    /**
     * 把扫描缓存中的 MCP 配置文件拆分为可独立导入的 Server 副本。
     *
     * @return 按 Server 名、项目名和工具稳定排序的脱敏副本；语法损坏文件已在扫描阶段记录问题，
     * 此处跳过而不阻断其它项目。方法只读文件，不读取环境变量或连接 MCP Server。
     */
    fun listMcpServerOccurrences(): List<McpServerOccurrence> = repository
        .listArtifactOccurrences(ArtifactType.MCP)
        .flatMap { occurrence ->
            runCatching { mcpConfigurationParser.parse(occurrence.tool, occurrence.path) }
                .map { result ->
                    result.document.servers.map { server ->
                        McpServerOccurrence(
                            projectId = occurrence.projectId,
                            projectName = occurrence.projectName,
                            tool = occurrence.tool,
                            sourcePath = occurrence.path,
                            sourceChecksum = occurrence.checksum,
                            server = server,
                            warnings = result.warnings,
                        )
                    }
                }
                .getOrDefault(emptyList())
        }
        .sortedWith(
            compareBy<McpServerOccurrence> { it.server.name.lowercase(Locale.ROOT) }
                .thenBy { it.projectName.lowercase(Locale.ROOT) }
                .thenBy { it.tool.ordinal },
        )

    /**
     * 只读识别已登记项目 MCP 配置相对最近扫描缓存发生的文件级变化。
     *
     * 该检查只计算扫描缓存中已经登记为 MCP 的共享配置文件 Hash，不遍历项目目录、不解析配置正文，
     * 也不更新 SQLite。文件被删除、变为不可读或 Hash 计算失败同样视为缓存变化，交由 UI 提示用户
     * 明确确认后再调用 [ProjectWorkspaceService.refreshProject] 完整刷新对应项目。按项目聚合可避免同一
     * 项目包含多个工具配置时弹出多个确认动作。
     *
     * @return 按项目名稳定排序的缓存变化；无变化时返回空列表。结果不包含配置正文或密钥值。
     */
    fun inspectMcpProjectScanCacheChanges(): List<McpProjectScanCacheChange> = repository
        .listArtifactOccurrences(ArtifactType.MCP)
        .groupBy { occurrence -> occurrence.projectId to occurrence.projectName }
        .mapNotNull { (projectIdentity, occurrences) ->
            val changedPaths = occurrences
                .distinctBy { occurrence -> occurrence.path.toAbsolutePath().normalize() }
                .filter { occurrence ->
                    // 无法重新证明当前 Hash 时必须按“已变化”处理，不能把读取失败误报成缓存仍可信。
                    runCatching { fileHasher.hash(occurrence.path) }.getOrNull() != occurrence.checksum
                }
                .map { occurrence -> occurrence.path.toAbsolutePath().normalize() }
                .sortedBy(Path::toString)
            changedPaths.takeIf { paths -> paths.isNotEmpty() }?.let {
                McpProjectScanCacheChange(
                    projectId = projectIdentity.first,
                    projectName = projectIdentity.second,
                    changedPaths = changedPaths,
                )
            }
        }
        .sortedBy { change -> change.projectName.lowercase(Locale.ROOT) }

    /**
     * 解析扫描缓存中的全部 Rule 副本，供制品库展示来源、Overlay 和兼容性告警。
     *
     * @return 按业务展示名、项目名、工具和路径稳定排序的副本；已损坏或扫描后被删除的文件会被跳过，
     * 不阻断其它 Rule。此方法只读文件，不修改项目或中央仓库。
     */
    fun listRuleOccurrences(): List<RuleOccurrence> = repository
        .listArtifactOccurrences(ArtifactType.RULE)
        .mapNotNull { occurrence ->
            runCatching { ruleConfigurationParser.parse(occurrence.tool, occurrence.path) }
                .map { result ->
                    // 扫描适配器提供的名称带有“项目根/目录规则”等作用域语义，比固定文件名更适合作为
                    // 中央制品身份；解析器正文和 Overlay 保持不变，绝对路径仅用于追溯。
                    val document = result.document.copy(name = occurrence.name)
                    RuleOccurrence(
                        projectId = occurrence.projectId,
                        projectName = occurrence.projectName,
                        name = occurrence.name,
                        tool = occurrence.tool,
                        sourcePath = occurrence.path,
                        sourceChecksum = occurrence.checksum,
                        document = document,
                        warnings = result.warnings,
                    )
                }
                .getOrNull()
        }
        .sortedWith(
            compareBy<RuleOccurrence> { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.projectName.lowercase(Locale.ROOT) }
                .thenBy { it.tool.ordinal }
                .thenBy { it.sourcePath.toString() },
        )

    /**
     * 评估一个项目 Rule 面向三个目标工具时的转换风险。
     *
     * @param occurrence 已解析的 Rule 副本；方法不重新读文件，适合 UI 即时展示。
     * @return 按工具枚举顺序保存的允许性与警告；同工具通常无警告，`CLAUDE.local.md` 跨工具会阻断。
     * 本方法无文件、数据库或网络副作用。
     */
    fun assessRuleCompatibility(occurrence: RuleOccurrence): Map<ToolType, RuleCompatibilityAssessment> =
        ToolType.entries.associateWith { targetTool ->
            ruleCompatibilityService.assess(occurrence.document, targetTool)
        }

    /** 返回 local 命名空间全部制品，包括已取消 ACTIVE、但仍保留 Revision 的制品。 */
    fun listLocalArtifacts(): List<CentralArtifact> = repository.listArtifacts(ArtifactNamespace.LOCAL)

    /**
     * 在制品库发起同步导航前重新验证中央制品仍是可用的权威来源。
     *
     * 制品库页面会在当前进程内保留列表状态，用户点击“同步”时内存对象可能已经因其它页面、外部
     * 文件管理器或并发操作而过期。因此不能只检查按钮渲染时看到的 `activeVersionId`，必须重新读取
     * SQLite，并按三类制品各自的内容身份规则复核实时中央文件：Skill 使用平铺工作目录 Hash，MCP
     * 使用脱敏 canonical Server Hash，Rule 使用目录式 Revision Hash。该方法只读，不刷新 Revision、
     * 不恢复损坏快照、不创建订阅，也不访问项目文件。
     *
     * @param artifactId 用户点击的中央制品稳定 ID；不能为空。
     * @param expectedType 页面入口声明的 Skill/MCP/Rule 类型，用于阻止旧 UI 对象误入其它协议。
     * @return 从数据库重新读取并通过校验的当前 ACTIVE 制品，而不是调用方持有的旧对象。
     * @throws IllegalStateException 制品已移除/停用、ACTIVE Revision 丢失、数据库 Hash 不一致，或实时
     * 中央内容已经变化/损坏时抛出；调用方必须留在制品库并展示错误，禁止继续导航。
     */
    fun validateArtifactForSyncNavigation(
        artifactId: String,
        expectedType: ArtifactType,
    ): CentralArtifact {
        require(artifactId.isNotBlank()) { "待同步中央制品 ID 不能为空" }
        val artifact = repository.listArtifacts(ArtifactNamespace.LOCAL)
            .firstOrNull { current -> current.id == artifactId }
            ?: error("中央制品已移除或不存在，请刷新制品库后重试。")
        check(artifact.type == expectedType) {
            "中央制品类型已变化，期望 ${expectedType.displayName}，实际为 ${artifact.type.displayName}。"
        }
        val activeVersionId = artifact.activeVersionId
            ?: error("中央制品 ${artifact.name} 已取消生效，不能进入同步编排。")
        val activeHash = artifact.activeContentHash
            ?: error("中央制品 ${artifact.name} 缺少 ACTIVE Hash，不能进入同步编排。")
        val revision = repository.listRevisions(artifact.id)
            .firstOrNull { candidate -> candidate.id == activeVersionId }
            ?: error("中央制品 ${artifact.name} 的 ACTIVE Revision 已移除或损坏。")
        check(revision.contentHash == activeHash) {
            "中央制品 ${artifact.name} 的 ACTIVE Revision 与数据库 Hash 不一致。"
        }

        val liveHash = when (artifact.type) {
            ArtifactType.SKILL -> {
                val workingPath = artifact.workingPath
                    ?: error("中央 Skill ${artifact.name} 缺少工作目录，请刷新中央目录。")
                storage.validateSkillWorkingDirectory(workingPath)
                fileHasher.hash(workingPath)
            }
            ArtifactType.MCP -> {
                val canonicalPath = revision.storagePath.resolve("mcp.json")
                require(Files.isRegularFile(canonicalPath)) { "中央 MCP 快照文件已移除：$canonicalPath" }
                mcpCanonicalCodec.encode(mcpCanonicalCodec.decode(Files.readAllBytes(canonicalPath))).contentHash
            }
            ArtifactType.RULE -> managedRuleSnapshotCodec.calculateContentHash(revision.storagePath)
        }
        check(liveHash == activeHash) {
            when (artifact.type) {
                ArtifactType.SKILL ->
                    "中央 Skill ${artifact.name} 内容已变化但尚未刷新，请先执行“刷新中央目录”。"
                ArtifactType.MCP ->
                    "中央 MCP ${artifact.name} 的 ACTIVE 快照已变化或损坏，请恢复或重新创建 Revision。"
                ArtifactType.RULE ->
                    "中央 Rule ${artifact.name} 的 ACTIVE 快照已变化或损坏，请恢复或重新创建 Revision。"
            }
        }
        return artifact
    }

    /**
     * 返回一行一个中央 MCP Server 的管理视图。
     *
     * 只读取 ACTIVE Revision 的脱敏 `mcp.json`，不会连接 MCP Server 或读取密钥明文。单条快照损坏时
     * 该制品仍保留在列表中并携带警告，避免一个坏 Revision 阻断整个制品库。
     */
    fun listManagedMcps(): List<ManagedMcpLibraryItem> = listLocalArtifacts()
        .filter { it.type == ArtifactType.MCP }
        .map { artifact ->
            val activeRevision = artifact.activeVersionId?.let { activeId ->
                repository.listRevisions(artifact.id).firstOrNull { it.id == activeId }
            }
            var warning: String? = null
            val server = activeRevision?.let { revision ->
                runCatching { mcpCanonicalCodec.decode(Files.readAllBytes(revision.storagePath.resolve("mcp.json"))) }
                    .onFailure { warning = it.message ?: "中央 MCP 快照不可读" }
                    .getOrNull()
            }
            val inspection = server?.let(mcpSecretRefInspector::inspect)
            ManagedMcpLibraryItem(
                artifact = artifact,
                server = server,
                activeRevision = activeRevision,
                secretRefKeys = inspection?.secretRefKeys.orEmpty(),
                missingSecretRefKeys = inspection?.missingSecretRefKeys.orEmpty(),
                supportedTools = server?.let { definition ->
                    ToolType.entries.filterTo(linkedSetOf()) { tool ->
                        McpTargetCompatibilityPolicy.issues(tool, definition).isEmpty()
                    }
                }.orEmpty(),
                warnings = listOfNotNull(warning),
            )
        }
        .sortedBy { it.artifact.name.lowercase(Locale.ROOT) }

    /**
     * 归集项目扫描到的 MCP Server，并按脱敏跨工具语义指纹判断与中央库的关系。
     *
     * 相同名称、传输类型和语义指纹的多个项目副本合并为一条；原配置文件 Hash 与完整 Revision Hash
     * 不参与跨工具归并，因为 Codex 可能补默认值或使用不同官方字段表达同一个 Server。方法只读项目
     * 和中央快照；无法验证的历史 Revision 不参与“历史相同”推断。
     */
    fun listDiscoveredMcpGroups(): List<DiscoveredMcpGroup> {
        val managed = listManagedMcps()
        val inactiveSemanticHashesByArtifact = managed
            .filter { item -> item.artifact.activeVersionId == null }
            .associate { item ->
                item.artifact.id to repository.listRevisions(item.artifact.id).mapNotNullTo(linkedSetOf()) { revision ->
                    verifiedMcpRevisionServer(revision)?.let(mcpSemanticFingerprint::calculate)
                }
        }
        return listMcpServerOccurrences()
            .groupBy { occurrence ->
                val semanticHash = mcpSemanticFingerprint.calculate(occurrence.server)
                Triple(normalizeName(occurrence.server.name), occurrence.server.transport, semanticHash)
            }
            .map { (identity, occurrences) ->
                val candidateHash = identity.third
                val exactActive = managed.firstOrNull { item ->
                    val centralServer = item.server ?: return@firstOrNull false
                    mcpSemanticFingerprint.calculate(centralServer) == candidateHash ||
                        occurrences.any { occurrence ->
                            mcpEnvFileConverter.isImportEquivalent(
                                source = occurrence.server,
                                configurationPath = occurrence.sourcePath,
                                central = centralServer,
                                semanticFingerprint = mcpSemanticFingerprint,
                            )
                        }
                }
                val sameName = managed.firstOrNull { it.artifact.normalizedName == identity.first }
                val exactHistory = managed.firstOrNull { item ->
                    candidateHash in inactiveSemanticHashesByArtifact[item.artifact.id].orEmpty()
                }
                val related = exactActive ?: sameName ?: exactHistory
                val state = when {
                    exactActive != null -> DiscoveredMcpLibraryState.SAME_AS_CENTRAL
                    related == null -> DiscoveredMcpLibraryState.NOT_IMPORTED
                    related.artifact.activeVersionId == null && exactHistory == related ->
                        DiscoveredMcpLibraryState.CENTRAL_INACTIVE
                    else -> DiscoveredMcpLibraryState.DIFFERENT_FROM_CENTRAL
                }
                DiscoveredMcpGroup(
                    name = occurrences.first().server.name,
                    transport = identity.second,
                    contentHash = candidateHash,
                    occurrences = occurrences.sortedWith(
                        compareBy<McpServerOccurrence> { it.projectName.lowercase(Locale.ROOT) }
                            .thenBy { it.tool.ordinal },
                    ),
                    state = state,
                    centralArtifactId = related?.artifact?.id,
                )
            }
            .sortedWith(compareBy<DiscoveredMcpGroup> { it.state.ordinal }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    /**
     * 解析用户选择的 MCP 配置文件并返回待确认候选，不立即写入中央库。
     *
     * `.toml` 按 Codex 配置解析，`.json` 按 Cursor/Claude 共用 JSON 结构解析。官方 Header 和环境变量
     * 的直接值按文件原样进入候选；显式环境变量占位符继续解析为环境变量引用。
     * 不支持的扩展名、空配置或语法错误会直接拒绝。
     *
     * @param sourcePath 用户通过文件选择器选中的文件。
     * @return 文件中按原顺序排列的全部 Server 候选；至少包含一项。
     */
    fun prepareMcpFileImport(sourcePath: Path): List<McpFileImportCandidate> {
        val path = sourcePath.toAbsolutePath().normalize()
        require(Files.isRegularFile(path)) { "请选择一个存在的 MCP 配置文件" }
        val sourceTool = when (path.fileName.toString().substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "toml" -> ToolType.CODEX
            "json" -> ToolType.CURSOR
            else -> throw IllegalArgumentException("只支持导入 .json 或 .toml MCP 配置文件")
        }
        val parsed = mcpConfigurationParser.parse(sourceTool, path)
        require(parsed.document.servers.isNotEmpty()) { "所选文件中没有可导入的 MCP Server" }
        return parsed.document.servers.map { server ->
            val envFilePlan = mcpEnvFileConverter.inspect(server, path)
            McpFileImportCandidate(
                sourcePath = path,
                sourceTool = sourceTool,
                server = server,
                warnings = parsed.warnings + if (envFilePlan != null) {
                    listOf("检测到 Cursor envFile；导入前需要为每个变量选择值、用户环境变量或忽略。")
                } else {
                    emptyList()
                },
                envFilePlan = envFilePlan,
            )
        }
    }

    /**
     * 只读检查一个已解析 Server 是否需要 `envFile` 决策，供项目发现导入在真正写入前打开统一窗口。
     * 实际导入仍会重新解析和校验源文件，本结果只承载当前交互，不可作为跳过 TOCTOU 校验的凭据。
     */
    fun inspectMcpEnvFile(
        server: McpServerDefinition,
        configurationPath: Path?,
    ): McpEnvFileImportPlan? = mcpEnvFileConverter.inspect(server, configurationPath)

    /**
     * 重新验证并读取用户级 MCP 的 `envFile` 交互计划，不修改用户配置、注册表或中央库。
     */
    fun prepareUserMcpEnvFileImport(
        source: UserConfigurationArtifact,
        userHome: Path,
    ): McpEnvFileImportPlan? {
        val (normalizedSource, sourceTool) = validateUserMcpSourceIdentity(source, userHome)
        val currentServer = mcpConfigurationParser.parse(sourceTool, normalizedSource).document.servers
            .firstOrNull { it.name == source.name }
            ?: error("用户级 MCP Server ${source.name} 已不存在，请重新扫描后再导入。")
        return mcpEnvFileConverter.inspect(currentServer, normalizedSource)
    }

    /**
     * 手工新建、编辑或文件导入一个 MCP Server，并创建或复用中央 Revision。
     *
     * @param server 待保存的统一 Server；Literal 按用户选择原样保存，SecretRef 仅表示显式外部来源。
     * @param artifactId 编辑既有 MCP 时的稳定 ID；null 表示按规范化名称匹配或新建。
     * @param sourcePath 文件导入来源；纯手工新建/编辑为 null，只用于审计，不复制原文件。
     * @return 仓储的创建、重新激活或无变化结果。
     * @throws IllegalArgumentException Server 名称、传输必填字段或 SecretRef 来源格式不合法时抛出。
     */
    fun saveManagedMcp(
        server: McpServerDefinition,
        artifactId: String? = null,
        sourcePath: Path? = null,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ): ArtifactImportResult = saveManagedMcpInternal(server, artifactId, null, sourcePath, envFileChoices)

    /** 文件候选确认导入的便捷入口；候选只携带已解析的脱敏统一模型。 */
    fun importMcpFileCandidate(
        candidate: McpFileImportCandidate,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ): ArtifactImportResult = saveManagedMcp(
        candidate.server,
        sourcePath = candidate.sourcePath,
        envFileChoices = envFileChoices,
    )

    /**
     * 返回新版 Rule 制品库的一行一制品聚合视图。
     *
     * 旧 v1/v2 Rule 没有 `rule_artifact_metadata` 时仍会从制品名和快照来源工具推导标题、类型，保证升级后
     * 立即可见；单个损坏快照只在该行产生警告，不阻断其它 Rule 的管理。
     */
    fun listManagedRules(): List<ManagedRuleLibraryItem> {
        val metadataByArtifact = repository.listRuleMetadata().associateBy { it.artifactId }
        return listLocalArtifacts()
            .filter { it.type == ArtifactType.RULE }
            .map { artifact ->
                val activeRevision = artifact.activeVersionId?.let { versionId ->
                    repository.listRevisions(artifact.id).firstOrNull { it.id == versionId }
                }
                var warning: String? = null
                val content = activeRevision?.let { revision ->
                    runCatching { managedRuleSnapshotCodec.decode(revision) }
                        .onFailure { warning = it.message ?: "中央 Rule 快照不可读" }
                        .getOrNull()
                }
                val persisted = metadataByArtifact[artifact.id]
                val inferredKind = content?.kind ?: ManagedRuleKind.STANDARD_TEXT
                val visibleRuleName = resolveManagedRuleName(
                    artifactName = artifact.name,
                    persistedTitle = persisted?.title,
                    content = content,
                )
                ManagedRuleLibraryItem(
                    artifact = artifact,
                    metadata = ManagedRuleMetadata(
                        artifactId = artifact.id,
                        title = visibleRuleName,
                        kind = persisted?.kind ?: inferredKind,
                        updatedAt = persisted?.updatedAt ?: artifact.updatedAt,
                    ),
                    activeContent = content,
                    activeContentHash = activeRevision?.contentHash,
                    deploymentCount = persisted?.deploymentCount ?: 0,
                    warnings = listOfNotNull(
                        warning,
                        "旧版 Rule 尚未保存管理元数据；编辑或重新导入后自动升级。"
                            .takeIf { persisted == null },
                    ),
                )
            }
            .sortedBy { it.metadata.title.lowercase(Locale.ROOT) }
    }

    /**
     * 解析列表、详情和编辑器共同使用的 Rule 名称。
     *
     * 早期测试数据允许 `rule_artifact_metadata.title` 与 Revision 内的目标文件主体分别维护，因而列表
     * 可能显示旧标题，而编辑器展示 `targetFileStem`。ACTIVE Revision 决定实际部署文件名和 Codex
     * Guidance 引用，是更强的现场证据，所以优先采用其中的目标主体；更旧的 Revision 缺少该字段时，
     * 再从 Cursor/Claude 目标文件名恢复。只有快照完全没有名称证据时才回退元数据或通用制品名。
     *
     * 所有候选值最终都经过 [RuleTargetPathPolicy.sharedFileStem]，保证返回值满足当前编辑器和三端目标
     * 路径约束。这里仅统一读取模型，不暗中改写历史 Revision 或 SQLite；用户下次保存时，现有保存
     * 事务会把通用制品名、元数据标题和新 Revision 正式收敛为同一名称。
     */
    private fun resolveManagedRuleName(
        artifactName: String,
        persistedTitle: String?,
        content: ManagedRuleContent?,
    ): String {
        val revisionName = content?.document?.targetFileStem?.takeIf(String::isNotBlank)
            ?: content?.cursorSettings?.fileName?.substringBeforeLast('.')?.takeIf(String::isNotBlank)
            ?: content?.claudeSettings?.fileName?.substringBeforeLast('.')?.takeIf(String::isNotBlank)
        return RuleTargetPathPolicy.sharedFileStem(revisionName ?: persistedTitle ?: artifactName)
    }

    /**
     * 归集项目扫描到的 Rule，并判断每种内容与中央库的关系。
     *
     * 同名、同工具、同文件 Hash 的项目副本合并成一行。关系标签表达“物理 Rule 文件是否等于中央
     * 面向该工具生成的目标文件”，因而 Cursor 比较完整 MDC，Codex 比较 Guidance 正文，Claude 比较
     * 含其 paths 投影的 Markdown。中央标题、其它工具设置和完整 Revision Hash 不参与此展示关系。
     */
    fun listDiscoveredRuleGroups(): List<DiscoveredRuleGroup> {
        val managedRules = listManagedRules()
        val revisionsByArtifact = managedRules.associate { item ->
            item.artifact.id to repository.listRevisions(item.artifact.id)
        }
        // 历史 Revision 按目标工具只渲染一次，避免项目来源分组较多时反复读取同一不可变目录。
        // 损坏或不支持该工具的 Revision 不参与等价推断；不能退回完整 MDC 与 Guidance 的原文比较。
        val revisionTargetContentsByArtifact = revisionsByArtifact.mapValues { (_, revisions) ->
            buildMap<ToolType, Set<String>> {
                val valuesByTool = ToolType.entries.associateWith { linkedSetOf<String>() }
                revisions.forEach { revision ->
                    val content = runCatching { managedRuleSnapshotCodec.decode(revision) }.getOrNull()
                        ?: return@forEach
                    ToolType.entries.forEach { targetTool ->
                        centralRuleTargetContent(content, targetTool)?.let(valuesByTool.getValue(targetTool)::add)
                    }
                }
                valuesByTool.forEach { (tool, values) ->
                    if (values.isNotEmpty()) put(tool, values)
                }
            }
        }
        return listRuleOccurrences()
            .groupBy { occurrence ->
                Triple(normalizeName(occurrence.name), occurrence.tool, occurrence.sourceChecksum)
            }
            .map { (_, occurrences) ->
                val first = occurrences.first()
                val sourceContent = ruleOccurrenceSourceContent(first)
                val exactActive = managedRules.firstOrNull { item ->
                    item.artifact.activeVersionId != null &&
                        item.activeContent?.let { centralRuleTargetContent(it, first.tool) } == sourceContent
                }
                val sameName = managedRules.firstOrNull {
                    it.artifact.normalizedName == normalizeName(first.name)
                }
                val exactHistory = managedRules.firstOrNull { item ->
                    sourceContent in revisionTargetContentsByArtifact[item.artifact.id]
                        .orEmpty()[first.tool]
                        .orEmpty()
                }
                val related = exactActive ?: sameName ?: exactHistory
                val state = when {
                    exactActive != null -> DiscoveredRuleLibraryState.SAME_AS_CENTRAL
                    related == null -> DiscoveredRuleLibraryState.NOT_IMPORTED
                    related.artifact.activeVersionId == null && exactHistory == related ->
                        DiscoveredRuleLibraryState.CENTRAL_INACTIVE
                    else -> DiscoveredRuleLibraryState.DIFFERENT_FROM_CENTRAL
                }
                DiscoveredRuleGroup(
                    name = first.name,
                    tool = first.tool,
                    sourceChecksum = first.sourceChecksum,
                    occurrences = occurrences.sortedBy { it.projectName.lowercase(Locale.ROOT) },
                    state = state,
                    centralArtifactId = related?.artifact?.id,
                    centralTitle = related?.metadata?.title,
                )
            }
            .sortedWith(
                compareBy<DiscoveredRuleGroup> { it.state.ordinal }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
                    .thenBy { it.tool.ordinal },
            )
    }

    /**
     * 从中央 ACTIVE Revision 构造编辑器草稿。
     *
     * 编辑只返回内存对象，不修改快照；调用方保存时必须再走 [saveManagedRule] 创建或复用 Revision。
     */
    fun loadManagedRuleDraft(artifactId: String): ManagedRuleDraft {
        val item = listManagedRules().firstOrNull { it.artifact.id == artifactId }
            ?: error("找不到中央 Rule：$artifactId")
        val content = item.activeContent ?: error("中央 Rule 当前没有可编辑的 ACTIVE Revision")
        return ManagedRuleDraft(
            artifactId = item.artifact.id,
            title = item.metadata.title,
            kind = content.kind,
            content = content.content,
            supportedTools = content.supportedTools,
            cursorSettings = content.cursorSettings,
            claudeSettings = content.claudeSettings,
            // 列表与编辑器必须使用同一个已归一名称。旧数据即使元数据标题与 ACTIVE Revision 曾经
            // 分离，listManagedRules 也已按真实目标文件主体收敛，不能在弹窗中再次读取另一套旧值。
            targetFileStem = item.metadata.title,
            sourcePath = null,
            routingTitle = content.routingTitle?.takeIf(String::isNotBlank) ?: item.metadata.title,
            routingHeadingLevel = content.routingHeadingLevel,
            routingSummary = content.routingSummary.orEmpty(),
            applicationScope = content.applicationScope,
        )
    }

    /**
     * 从用户选择的 `.mdc` 文件准备原样导入草稿。
     *
     * 文件必须是 UTF-8 普通文件；解析只验证 Cursor frontmatter，不写中央库。标题默认取文件名；仅当
     * MDC 的字段组合确实属于“智能应用”模式时，Codex 概要才复用其 description。带 globs 的旧 MDC
     * 即使同时声明 description，Cursor 也不会用它做智能选择，因此不能把它伪装成跨工具路由语义。
     * 默认开放三端目标，原始换行、尾随空格和 BOM 对应字符不会被 trim。
     */
    fun prepareCursorMdcImport(sourcePath: Path): ManagedRuleDraft {
        val path = sourcePath.toAbsolutePath().normalize()
        require(Files.isRegularFile(path) && path.fileName.toString().endsWith(".mdc", ignoreCase = true)) {
            "请选择一个 .mdc 文件"
        }
        val content = Files.readString(path, StandardCharsets.UTF_8)
        val parsed = ruleConfigurationParser.parseText(ToolType.CURSOR, path, content)
        val cursorOverlay = parsed.document.overlay as RuleToolOverlay.Cursor
        return ManagedRuleDraft(
            title = path.fileName.toString().substringBeforeLast('.'),
            kind = ManagedRuleKind.CURSOR_MDC,
            content = content,
            supportedTools = ToolType.entries.toSet(),
            targetFileStem = RuleTargetPathPolicy.sharedFileStem(path.fileName.toString()),
            sourcePath = path,
            routingTitle = path.fileName.toString().substringBeforeLast('.'),
            routingSummary = cursorOverlay.intelligentApplicationDescription().orEmpty(),
        )
    }

    /**
     * 从 AGENTS.md、CLAUDE.md 或普通 Markdown 准备标准 Rule 草稿。
     *
     * 该操作只导入文本为一个模块，不把来源文件登记为整文件镜像；默认允许 Codex 与 Claude Code，用户可
     * 在编辑器中调整适用工具。首版不自动按标题拆段，避免错误切分项目专属语义。
     */
    fun prepareStandardRuleImport(sourcePath: Path): ManagedRuleDraft {
        val path = sourcePath.toAbsolutePath().normalize()
        require(Files.isRegularFile(path) && path.fileName.toString().endsWith(".md", ignoreCase = true)) {
            "请选择 AGENTS.md、CLAUDE.md 或普通 Markdown 文件"
        }
        val content = Files.readString(path, StandardCharsets.UTF_8)
        require(content.isNotBlank()) { "导入的 Markdown 内容不能为空" }
        val fileName = path.fileName.toString()
        /*
         * Claude 模块化 Rule 的 paths 属于文件级 frontmatter，不是公共 Markdown 正文。导入时必须
         * 一次性拆成 commonBody + ManagedClaudeSettings；如果把原文继续放进 content，目标渲染器
         * 又会根据结构化设置生成一份 paths，从而形成两个 frontmatter/paths 声明。
         */
        val claudeDocument = if (isClaudeMarkdownRuleSource(path)) {
            ruleConfigurationParser.parseText(ToolType.CLAUDE, path, content).document
        } else {
            null
        }
        val normalizedContent = claudeDocument?.commonBody ?: content
        val claudePaths = (claudeDocument?.overlay as? RuleToolOverlay.Claude)?.paths.orEmpty()
        val defaultTitle = when {
            fileName.equals("AGENTS.md", ignoreCase = true) -> "${path.parent?.fileName ?: "项目"} Codex 规则"
            fileName.equals("CLAUDE.md", ignoreCase = true) -> "${path.parent?.fileName ?: "项目"} Claude 规则"
            else -> fileName.substringBeforeLast('.')
        }
        return ManagedRuleDraft(
            title = defaultTitle,
            kind = ManagedRuleKind.STANDARD_TEXT,
            content = normalizedContent,
            supportedTools = setOf(ToolType.CODEX, ToolType.CLAUDE),
            targetFileStem = RuleTargetPathPolicy.sharedFileStem(defaultTitle),
            claudeSettings = ManagedClaudeSettings(
                fileName = RuleTargetPathPolicy.relativePath(ToolType.CLAUDE, normalizeName(defaultTitle)).substringAfterLast('/'),
                paths = claudePaths,
            ),
            sourcePath = path,
            routingTitle = defaultTitle,
            routingSummary = defaultRoutingSummary(normalizedContent),
        )
    }

    /**
     * 新建 Rule 或为既有 Rule 保存一个内容版本，并同步更新标题与维护形态元数据。
     *
     * 快照目录先整体写入，随后数据库在单事务中创建/激活 Revision 与 upsert 元数据；数据库失败会删除
     * 本次新建的孤立快照。编辑既有 Rule 时保持 artifact ID、normalizedName 和 storageKey，不因改标题
     * 改变订阅身份。方法不会修改任何项目文件。
     */
    fun saveManagedRule(draft: ManagedRuleDraft): ArtifactImportResult = saveManagedRuleInternal(draft, sourceProjectId = null)

    /**
     * 共享手工保存与项目扫描导入的实现；[sourceProjectId] 只由已验证扫描缓存提供，文件选择器不得伪造。
     */
    private fun saveManagedRuleInternal(draft: ManagedRuleDraft, sourceProjectId: String?): ArtifactImportResult {
        val visibleRuleIdentity = RuleTargetPathPolicy.sharedFileStem(draft.targetFileStem ?: draft.title).also {
            require(it.isNotEmpty()) { "Rule 名称不能为空" }
        }
        val existingRules = listLocalArtifacts().filter { it.type == ArtifactType.RULE }
        val existing = draft.artifactId?.let { artifactId ->
            existingRules.firstOrNull { it.id == artifactId } ?: error("找不到待编辑的中央 Rule：$artifactId")
        }
        val duplicateTitle = listManagedRules().firstOrNull {
            it.artifact.id != existing?.id && it.metadata.title.equals(visibleRuleIdentity, ignoreCase = true)
        }
        require(duplicateTitle == null) { "已经存在同名 Rule：$visibleRuleIdentity" }

        // 当前产品只让用户维护“Rule 名称”这一套制品身份。SQLite 元数据仍保留 title 字段供列表、
        // 搜索和历史操作复用，其值始终镜像 Rule 名称；AGENTS 的人类可读小节标题属于 Revision 路由
        // 配置，可独立变化，但不能反向改变中央身份或三端目标路径。
        val validatedDraft = draft.copy(title = visibleRuleIdentity, targetFileStem = visibleRuleIdentity)
        val encoded = managedRuleSnapshotCodec.encode(validatedDraft)
        val normalizedName = normalizeName(visibleRuleIdentity)
        val storageKey = existing?.storageKey ?: buildStorageKey(ArtifactType.RULE, normalizedName)
        val snapshot = storage.writeArtifactSnapshotFiles(
            namespace = ArtifactNamespace.LOCAL,
            type = ArtifactType.RULE,
            storageKey = storageKey,
            contentHash = encoded.contentHash,
            files = encoded.files,
        )
        return try {
            repository.importAndActivate(
                CentralArtifactImportCommand(
                    artifactId = existing?.id,
                    namespace = ArtifactNamespace.LOCAL,
                    type = ArtifactType.RULE,
                    name = visibleRuleIdentity,
                    normalizedName = normalizedName,
                    storageKey = storageKey,
                    contentHash = encoded.contentHash,
                    sourceProjectId = sourceProjectId,
                    sourcePath = draft.sourcePath,
                    storagePath = snapshot.path,
                    ruleMetadata = RuleMetadataWrite(visibleRuleIdentity, draft.kind),
                ),
            )
        } catch (error: Exception) {
            if (snapshot.created) storage.removeSnapshot(snapshot.path)
            throw error
        }
    }

    /**
     * 从导入 Markdown 的首个有效正文行生成可编辑概要初值。
     *
     * 标题、空行、围栏和列表标记不适合作为路由说明；无法找到普通正文时返回空字符串，由用户在保存
     * 前补充。结果限制为 160 个字符，避免把大段正文意外复制进每个项目的 `AGENTS.md`。
     */
    private fun defaultRoutingSummary(content: String): String = content.lineSequence()
        .map(String::trim)
        .firstOrNull { line ->
            line.isNotEmpty() && !line.startsWith('#') && !line.startsWith("```") && !line.startsWith("---")
        }
        ?.removePrefix("- ")
        ?.removePrefix("* ")
        ?.take(MAX_RULE_ROUTING_SUMMARY_LENGTH)
        .orEmpty()

    /** 返回指定制品的完整 Revision 历史；制品不存在或无历史时返回空列表。 */
    fun listRevisions(artifactId: String): List<ArtifactRevision> = repository.listRevisions(artifactId)

    /**
     * 查询停用或移除确认弹窗所需的影响数据。
     *
     * @param artifactId local 中央制品 ID，不可为空。
     * @return 制品、Revision 数和关联订阅数。
     * @throws IllegalStateException 制品不存在时抛出。
     */
    fun getRemovalImpact(artifactId: String): ArtifactRemovalImpact = repository.getRemovalImpact(artifactId)

    /**
     * 对两个扫描缓存中的同名 Skill 副本生成文件和逐行文本差异。
     *
     * @param left 用户选定的左侧对比基准。
     * @param right 用户准备评估或导入的右侧版本。
     * @return 只读比较结果，不创建中央快照或 Revision。
     * @throws IllegalStateException 任一缓存条目已被刷新、移除或内容发生变化时抛出。
     * @throws IllegalArgumentException 两侧不是同名 Skill 或选择了相同路径时抛出。
     */
    fun compareSkillVariants(left: SkillOccurrence, right: SkillOccurrence): SkillVariantComparison {
        require(normalizeName(left.name) == normalizeName(right.name)) { "只能比较同名 Skill 的项目副本。" }
        val currentLeft = resolveCurrentOccurrence(left)
        val currentRight = resolveCurrentOccurrence(right)
        return variantComparisonService.compare(currentLeft, currentRight)
    }

    /**
     * 对项目级与用户级 Skill 的任意两个同名物理副本生成只读 Diff。
     *
     * 项目来源必须仍存在于最新扫描缓存；用户来源必须位于 [userHome] 下，是非链接
     * 的合法 Skill 目录并携带扫描 Hash。完成身份校验后还会在比较前实时复核两侧
     * Hash，因此本方法不会信任过期的 Compose 选择。
     *
     * @param left 第一个勾选的来源，作为 Diff 左侧。
     * @param right 第二个勾选的来源，作为 Diff 右侧。
     * @param userHome 当前用户环境快照的根目录；仅用于校验 [SkillVariantSource.User]。
     * @return 包含强类型两侧来源和文件/逐行差异的不可变快照。
     * @throws IllegalArgumentException 不同名、越过用户根、来源为链接或结构非法时抛出。
     * @throws IllegalStateException 项目缓存条目已失效时抛出。
     */
    fun compareSkillSources(
        left: SkillVariantSource,
        right: SkillVariantSource,
        userHome: Path,
    ): SkillVariantComparison {
        require(normalizeName(left.name) == normalizeName(right.name)) { "只能比较同名 Skill 副本。" }
        val currentLeft = resolveSkillVariantSource(left, userHome)
        val currentRight = resolveSkillVariantSource(right, userHome)
        return variantComparisonService.compare(currentLeft, currentRight)
    }

    /**
     * 按来源作用域重新解析当前真实条目，不在项目、用户与中央模型之间做伪转换。
     *
     * 中央来源也不能直接信任界面持有的 [CentralArtifact]：右键菜单打开后，ACTIVE Revision
     * 可能已经被刷新或停用，因此比较前复用同步导航安全门重新读取数据库并校验工作目录实时 Hash。
     */
    private fun resolveSkillVariantSource(source: SkillVariantSource, userHome: Path): SkillVariantSource =
        when (source) {
            is SkillVariantSource.Project -> SkillVariantSource.Project(resolveCurrentOccurrence(source.occurrence))
            is SkillVariantSource.User -> {
                validateUserSkillSource(source.artifact, userHome)
                source
            }
            is SkillVariantSource.Central -> SkillVariantSource.Central(
                validateArtifactForSyncNavigation(source.artifact.id, ArtifactType.SKILL),
            )
        }

    /**
     * 使用系统文件管理器打开一个项目 Skill 副本所在目录。
     *
     * @param occurrence 用户右键选择的扫描副本；目录 Skill 打开自身，单文件 Skill 打开父目录。
     * @return 实际打开的规范化绝对目录。
     * @throws IllegalArgumentException 路径已经不存在或类型不受支持时抛出。
     * @throws IllegalStateException 当前桌面环境不支持打开目录时抛出。
     * 方法不修改 Skill 或中央库内容，但会启动操作系统文件管理器窗口。
     */
    fun openSkillFolder(occurrence: SkillOccurrence): java.nio.file.Path =
        localFolderOpener.openFolderFor(occurrence.path)

    /**
     * 打开中央 Skill 当前平铺工作目录；查看和编辑都以该目录为唯一中央来源。
     *
     * 人工修改不会立即改变 SQLite ACTIVE Hash；保存后必须执行“刷新中央目录”，同步规划器会在刷新前
     * 把目录漂移标记为不可执行，避免未登记内容直接发布到项目。
     *
     * @param artifactId local 中央 Skill 的稳定 ID。
     * @return 系统文件管理器实际打开的中央工作目录。
     * @throws IllegalStateException 制品不存在、类型不符或工作目录元数据缺失时抛出。
     * @throws IllegalArgumentException 工作目录已经不存在或类型不受支持时抛出。
     * 副作用仅为启动系统文件管理器，不修改中央内容、数据库或项目文件。
     */
    fun openCentralSkillFolder(artifactId: String): Path =
        localFolderOpener.openFolderFor(resolveCentralSkillWorkingPath(artifactId))

    /**
     * 打开中央 Skill 的平铺工作目录，作为人工编辑和未来应用内编辑的统一来源。
     *
     * 用户保存后必须点击“刷新中央目录”，由刷新流程重新计算 Hash；只有内容变化时才创建新 rN。
     * 未刷新修改会在同步规划阶段被识别为中央漂移并阻断执行。
     *
     * @param artifactId local 中央 Skill 的稳定 ID。
     * @return 系统文件管理器实际打开的中央工作目录。
     * @throws IllegalStateException 制品不存在、类型不符或工作目录元数据缺失时抛出。
     * @throws IllegalArgumentException 中央路径已经不存在或类型不受支持时抛出。
     * 副作用仅为启动系统文件管理器，不修改中央内容、数据库或项目文件。
     */
    fun openCentralSkillSourceFolder(artifactId: String): Path {
        return localFolderOpener.openFolderFor(resolveCentralSkillWorkingPath(artifactId))
    }

    /**
     * 加载中央 Skill 当前工作目录中的文件编辑快照。
     *
     * 方法递归枚举与目录 Hash 相同范围内的普通文件，并为不超过 512 KiB 的严格 UTF-8、无 NUL
     * 文件加载完整正文。二进制或超大文件仍返回列表项和不可编辑原因，保存时原样保留。返回的目录
     * Hash 用于乐观并发校验；本方法不读取不可变 rN 作为写入目标，也不修改任何文件或 SQLite。
     *
     * @param artifactId local 中央 Skill 的稳定 ID，不能为空。
     * @return 包含文件列表、正文和打开时目录 Hash 的编辑草稿；`SKILL.md` 优先排列。
     * @throws IllegalStateException 制品不存在、类型不符或工作目录元数据缺失时抛出。
     * @throws IllegalArgumentException 目录包含链接、特殊文件或缺少 `SKILL.md` 时抛出。
     */
    fun loadCentralSkillEditDraft(artifactId: String): CentralSkillEditDraft {
        require(artifactId.isNotBlank()) { "待编辑中央 Skill ID 不能为空。" }
        val artifact = resolveCentralSkillArtifact(artifactId)
        val workingPath = artifact.workingPath ?: error("中央 Skill 缺少 working_path：${artifact.name}")
        storage.validateSkillWorkingDirectory(workingPath)
        val hashBeforeRead = fileHasher.hash(workingPath)
        val files = loadCentralSkillEditFiles(workingPath)
        val hashAfterRead = fileHasher.hash(workingPath)
        // 多文件读取不是文件系统事务；前后 Hash 门确保草稿正文确实来自同一个完整目录版本。
        check(hashBeforeRead == hashAfterRead) {
            "中央 Skill 在打开编辑器期间被外部修改，请重新打开后再编辑。"
        }
        return CentralSkillEditDraft(
            artifactId = artifact.id,
            artifactName = artifact.name,
            workingPath = workingPath.toAbsolutePath().normalize(),
            workingContentHash = hashAfterRead,
            files = files,
        )
    }

    /**
     * 保存中央 Skill 编辑器中的全部可编辑文件，并自动创建、复用或重新激活 Revision。
     *
     * 保存前要求提交路径与 [draft] 中可编辑文件集合完全一致，并重新计算整个工作目录 Hash，防止
     * UI 注入任意路径或覆盖外部并发修改。所有新正文先写入隔离目录，再以整个 Skill 目录为单位
     * 严格原子替换；随后复用中央目录刷新协议生成不可变 rN。刷新失败时恢复原目录，历史 Revision
     * 和所有项目文件始终不直接修改。
     *
     * @param draft 必须来自本服务最近一次 [loadCentralSkillEditDraft]，携带稳定 ID 和打开时目录 Hash。
     * @param contents 相对路径到完整正文的映射；必须恰好覆盖草稿中全部可编辑文件，不 trim、不改换行。
     * @return 新建 Revision、重新激活历史 Revision 或内容未变化的导入结果。
     * @throws IllegalStateException 制品身份变化、目录发生并发修改或刷新登记失败时抛出。
     * @throws IllegalArgumentException 路径集合变化、`SKILL.md` 为空、正文超限或包含 NUL 时抛出。
     */
    fun saveCentralSkillFiles(
        draft: CentralSkillEditDraft,
        contents: Map<String, String>,
    ): ArtifactImportResult {
        val editableFiles = draft.files.filter(CentralSkillEditFile::editable)
        val expectedPaths = editableFiles.mapTo(linkedSetOf(), CentralSkillEditFile::relativePath)
        require(contents.keys == expectedPaths) { "中央 Skill 可编辑文件集合已经变化，请重新打开编辑器。" }
        require(contents[CENTRAL_SKILL_ENTRY_FILE]?.isNotBlank() == true) { "SKILL.md 正文不能为空。" }
        val replacementBytes = contents.mapValues { (relativePath, content) ->
            val bytes = content.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size <= MAX_CENTRAL_SKILL_EDITOR_BYTES) { "$relativePath 不能超过 512 KiB。" }
            require(bytes.none { byte -> byte == 0.toByte() }) { "$relativePath 不能包含 NUL 字节。" }
            bytes
        }

        val artifact = resolveCentralSkillArtifact(draft.artifactId)
        val workingPath = artifact.workingPath ?: error("中央 Skill 缺少 working_path：${artifact.name}")
        require(workingPath.toAbsolutePath().normalize() == draft.workingPath.toAbsolutePath().normalize()) {
            "中央 Skill 工作目录已经变化，请关闭编辑器后重新打开。"
        }
        storage.validateSkillWorkingDirectory(workingPath)
        val currentWorkingHash = fileHasher.hash(workingPath)
        check(currentWorkingHash == draft.workingContentHash) {
            "中央 Skill 工作目录已被外部修改，请重新打开编辑器后合并内容，当前保存未覆盖现场。"
        }
        val changedBytes = replacementBytes.filter { (relativePath, bytes) ->
            val original = editableFiles.first { file -> file.relativePath == relativePath }.content
                ?.toByteArray(StandardCharsets.UTF_8)
                ?: error("中央 Skill 编辑快照正文缺失：$relativePath")
            !original.contentEquals(bytes)
        }
        if (changedBytes.isEmpty()) return refreshManualSkill(workingPath).result

        var replacement: com.ttxp.aisync.infrastructure.PreparedSkillReplacement? = null
        return try {
            replacement = storage.prepareEditedSkillWorkingReplacement(
                targetPath = workingPath,
                expectedCurrentHash = currentWorkingHash,
                replacements = changedBytes,
                fileHasher = fileHasher,
            )
            val result = refreshManualSkill(workingPath).result
            replacement.commit()
            result
        } catch (error: Exception) {
            replacement?.let { prepared ->
                runCatching { prepared.rollback() }.exceptionOrNull()?.let(error::addSuppressed)
            }
            throw error
        }
    }

    /** 解析并限制到 local Skill；编辑器不能借旧 UI 对象写入 MCP、Rule 或其它命名空间。 */
    private fun resolveCentralSkillArtifact(artifactId: String): CentralArtifact {
        val artifact = repository.listArtifacts(ArtifactNamespace.LOCAL)
            .firstOrNull { candidate -> candidate.id == artifactId }
            ?: error("找不到待编辑的中央 Skill：$artifactId")
        check(artifact.type == ArtifactType.SKILL) { "只能编辑中央 Skill：${artifact.name}" }
        return artifact
    }

    /**
     * 枚举受管 Skill 文件并按文本安全策略加载正文。
     *
     * 被统一忽略规则排除的缓存、日志和临时文件不会出现在编辑器中，也不会进入目录 Hash 或 Revision。
     * 先收集并排序路径再读取，保证文件列表稳定；读取后再次检查长度，以防 size 与 read 之间发生竞态。
     */
    private fun loadCentralSkillEditFiles(workingPath: Path): List<CentralSkillEditFile> {
        val root = workingPath.toAbsolutePath().normalize()
        val paths = mutableListOf<Path>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(dir) && attrs.isDirectory && !attrs.isOther) {
                    "中央 Skill 编辑器发现链接或特殊目录：$dir"
                }
                return if (dir != root && ScanIgnoreRules.shouldIgnoreDirectory(dir)) {
                    FileVisitResult.SKIP_SUBTREE
                } else {
                    FileVisitResult.CONTINUE
                }
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(file) && attrs.isRegularFile) {
                    "中央 Skill 编辑器发现链接或特殊文件：$file"
                }
                if (!ScanIgnoreRules.shouldIgnoreFile(file)) paths.add(file)
                return FileVisitResult.CONTINUE
            }
        })
        return paths.sortedWith(
            compareBy<Path> { if (root.relativize(it).toString().replace('\\', '/') == CENTRAL_SKILL_ENTRY_FILE) 0 else 1 }
                .thenBy { root.relativize(it).toString().replace('\\', '/').lowercase(Locale.ROOT) },
        ).map { file ->
            val relativePath = root.relativize(file).toString().replace('\\', '/')
            val size = Files.size(file)
            if (size > MAX_CENTRAL_SKILL_EDITOR_BYTES) {
                CentralSkillEditFile(relativePath, size, null, "文件超过 512 KiB，请使用外部编辑器。")
            } else {
                val bytes = Files.readAllBytes(file)
                when {
                    bytes.size > MAX_CENTRAL_SKILL_EDITOR_BYTES ->
                        CentralSkillEditFile(relativePath, bytes.size.toLong(), null, "文件超过 512 KiB，请使用外部编辑器。")
                    bytes.any { byte -> byte == 0.toByte() } ->
                        CentralSkillEditFile(relativePath, bytes.size.toLong(), null, "检测到二进制内容（NUL 字节）。")
                    else -> runCatching { decodeStrictUtf8(bytes, relativePath) }
                        .fold(
                            onSuccess = { content -> CentralSkillEditFile(relativePath, bytes.size.toLong(), content, null) },
                            onFailure = {
                                CentralSkillEditFile(relativePath, bytes.size.toLong(), null, "不是有效的 UTF-8 文本。")
                            },
                        )
                }
            }
        }
    }

    /** 严格 UTF-8 解码，禁止用替换字符掩盖中央文本损坏。 */
    private fun decodeStrictUtf8(bytes: ByteArray, relativePath: String): String = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrElse { throw IllegalArgumentException("$relativePath 不是有效 UTF-8 文本。", it) }

    /** 返回 Skill 当前平铺工作目录；全新数据模型要求每条 Skill 始终登记该路径。 */
    private fun resolveCentralSkillWorkingPath(artifactId: String): Path {
        val artifact = repository.listArtifacts(ArtifactNamespace.LOCAL)
            .firstOrNull { it.id == artifactId }
            ?: error("找不到 local 中央制品：$artifactId")
        check(artifact.type == ArtifactType.SKILL) { "只能打开中央 Skill：${artifact.name}" }
        return artifact.workingPath ?: error("中央 Skill 缺少 working_path，请删除无效数据后重新刷新：${artifact.name}")
    }

    /**
     * 取消 local 制品的 ACTIVE 状态并停用关联订阅。
     *
     * Revision 和中央快照完整保留，之后重新导入相同 Hash 可再次激活。重复调用保持幂等。
     * @param artifactId 待停用的 local 中央制品 ID。
     * @return 被停用的 Revision 和本次停用的订阅数量。
     * @throws IllegalStateException 制品不存在或不是 local 命名空间时抛出。
     * 副作用仅限 SQLite，不移动中央快照，也不修改项目目录。
     */
    fun deactivateLocalArtifact(artifactId: String): ArtifactDeactivationResult =
        repository.deactivateArtifact(artifactId)

    /**
     * 安全移除一个 local 中央制品。
     *
     * 先把整个制品目录移动到 `.trash`，再在单个数据库事务中写删除审计并级联清理
     * Revision、订阅和基线。数据库步骤失败时尝试把目录恢复；若恢复也失败，恢复异常会作为
     * suppressed exception 附加到原数据库异常，便于诊断而不掩盖主失败原因。
     *
     * @param artifactId 待移除的 local 中央制品 ID。
     * @return 删除数量、回收路径和审计时间。
     * @throws IllegalStateException 制品不存在、非 local 或恢复目标已被占用时抛出。
     * @throws java.io.IOException 移入回收区或失败补偿移动无法完成时抛出。
     * 成功后回收目录暂时保留；方法始终不会删除或修改微服务中的 Skill。
     */
    fun removeLocalArtifact(artifactId: String): ArtifactRemovalResult {
        val impact = repository.getRemovalImpact(artifactId)
        check(impact.artifact.namespace == ArtifactNamespace.LOCAL) {
            "当前只允许移除 local 中央制品：${impact.artifact.name}"
        }
        // 第一步：先把中央快照目录移动到 `.trash` 回收区（文件系统操作）。
        val staged = storage.stageArtifactRemoval(impact.artifact)
        return try {
            // 第二步：在数据库事务里删除元数据、级联清理订阅和基线。
            // 这是典型的“两阶段补偿”写法：文件系统和数据库是两套完全独立、
            // 没有共同事务能力的存储，无法像单一数据库那样做到“全部成功或全部失败”，
            // 因此只能先做“可以安全撤销”的一步（移动文件到回收区，而不是直接删除），
            // 如果第二步数据库失败，再尝试把文件挪回原处，尽量让整体状态看起来像没发生过。
            repository.deleteArtifact(artifactId, staged.trashPath)
        } catch (databaseError: Exception) {
            // 文件已经先移动；数据库失败必须尽力恢复，避免“元数据仍在但快照消失”的半完成状态。
            // addSuppressed 是 Java/Kotlin 异常处理的标准做法：如果“恢复文件”这个补偿动作本身
            // 又失败了，不能让这个新异常掩盖掉最初真正导致失败的数据库异常，而是把它作为
            // “附加信息”挂在原异常上，方便排查时同时看到两个错误的完整堆栈。
            runCatching { storage.restoreStagedRemoval(staged) }
                .exceptionOrNull()
                ?.let(databaseError::addSuppressed)
            throw databaseError
        }
    }

    /**
     * 扫描 `registry/local/skills` 的一级人工 Skill，并把有变化的内容登记为历史 Revision。
     *
     * 刷新同时对账已登记 Skill：工作路径被文件系统明确证明不存在时，历史进入回收区并级联清理
     * SQLite 制品、Revision、订阅和基线；路径仍存在但已损坏、缺少 `SKILL.md` 或无法确认状态时只
     * 报告问题并保留数据。单个目录刷新/清理失败不阻断其他目录。重复刷新相同 Hash 只更新时间，
     * 不创建快照或 rN。方法只修改中央仓库和 SQLite，不写任何订阅项目；新增 ACTIVE 内容只会让
     * 后续同步计划自然进入 OUTDATED。
     */
    fun refreshLocalSkillDirectory(): SkillDirectoryRefreshResult {
        val issues = mutableListOf<SkillDirectoryRefreshIssue>()
        val candidates = storage.listManualSkillDirectories()
        val candidatePaths = candidates.mapTo(linkedSetOf()) { it.toAbsolutePath().normalize() }
        val registeredSkills = listLocalArtifacts().filter { artifact -> artifact.type == ArtifactType.SKILL }
        val duplicatedNames = candidates
            .groupBy { normalizeName(it.fileName.toString()) }
            .filterValues { it.size > 1 }
        duplicatedNames.values.flatten().forEach { path ->
            issues += SkillDirectoryRefreshIssue(path, "存在归一化后同名的中央 Skill 目录，本次未导入。")
        }

        var createdArtifactCount = 0
        var createdRevisionCount = 0
        var reactivatedRevisionCount = 0
        var unchangedCount = 0
        var removedArtifactCount = 0
        var preferredArtifactId: String? = null

        /*
         * 先清理已明确消失的旧身份，再导入当前候选。这样用户将目录重命名后刷新时，旧制品不会因
         * 归一化名称约束阻塞新目录导入。自动清理严格限制在当前 Skill 根的直接子目录；旧配置或
         * 损坏记录指向其它位置时不得扩大删除边界，只提示用户显式处理。
         */
        registeredSkills.forEach { artifact ->
            val workingPath = artifact.workingPath?.toAbsolutePath()?.normalize()
            when {
                workingPath == null -> issues += SkillDirectoryRefreshIssue(
                    path = storage.skillWorkingRoot(),
                    message = "已登记中央 Skill ${artifact.name} 缺少 working_path，已保留数据，请显式移除。",
                )
                workingPath.parent != storage.skillWorkingRoot() -> issues += SkillDirectoryRefreshIssue(
                    path = workingPath,
                    message = "已登记工作路径不属于当前中央 Skill 根，已保留数据，请检查设置或显式移除。",
                )
                workingPath in candidatePaths -> Unit
                Files.notExists(workingPath, LinkOption.NOFOLLOW_LINKS) -> {
                    runCatching { removeMissingLocalSkillArtifact(artifact.id) }
                        .onSuccess { removedArtifactCount += 1 }
                        .onFailure { error ->
                            issues += SkillDirectoryRefreshIssue(
                                path = workingPath,
                                message = error.message ?: "清理已移除中央 Skill 失败",
                            )
                        }
                }
                else -> issues += SkillDirectoryRefreshIssue(
                    path = workingPath,
                    message = "工作路径仍存在但不是有效 Skill（可能缺少普通 SKILL.md、包含链接或暂时不可读），已保留原数据。",
                )
            }
        }

        candidates
            .filterNot { normalizeName(it.fileName.toString()) in duplicatedNames.keys }
            .forEach { candidate ->
                runCatching { refreshManualSkill(candidate) }
                    .onSuccess { outcome ->
                        if (outcome.createdArtifact) createdArtifactCount += 1
                        when (outcome.result.change) {
                            com.ttxp.aisync.domain.ArtifactImportChange.CREATED_REVISION -> createdRevisionCount += 1
                            com.ttxp.aisync.domain.ArtifactImportChange.REACTIVATED_REVISION ->
                                reactivatedRevisionCount += 1
                            com.ttxp.aisync.domain.ArtifactImportChange.NO_CHANGE -> unchangedCount += 1
                        }
                        if (outcome.result.change != com.ttxp.aisync.domain.ArtifactImportChange.NO_CHANGE) {
                            preferredArtifactId = outcome.result.artifact.id
                        }
                    }
                    .onFailure { error ->
                        issues += SkillDirectoryRefreshIssue(
                            path = candidate,
                            message = error.message ?: "刷新中央 Skill 失败",
                        )
                    }
            }

        return SkillDirectoryRefreshResult(
            scannedCount = candidates.size,
            createdArtifactCount = createdArtifactCount,
            createdRevisionCount = createdRevisionCount,
            reactivatedRevisionCount = reactivatedRevisionCount,
            unchangedCount = unchangedCount,
            removedArtifactCount = removedArtifactCount,
            issues = issues,
            preferredArtifactId = preferredArtifactId,
        )
    }

    /**
     * 清理一个已被刷新流程证明工作目录缺失的 local Skill。
     *
     * 与用户显式“移除中央制品”共用回收和数据库补偿协议，但缺失目录模式只移动不可变历史；若扫描
     * 后同路径被并发重新创建，新目录不会被旧元数据清理误移动。数据库提交失败时恢复历史目录，原始
     * 异常继续作为主异常抛出，恢复失败则附加为 suppressed。该方法不会修改任何订阅项目文件。
     *
     * @param artifactId 待清理的中央 Skill ID，必须仍属于 local 且工作目录明确不存在。
     * @return 删除审计结果；订阅和基线已由 SQLite 外键在同一事务中清理。
     * @throws IllegalStateException 制品已变化、不存在、类型不符或工作路径重新出现时抛出。
     * @throws java.io.IOException 历史进入回收区或失败恢复无法完成时抛出。
     */
    private fun removeMissingLocalSkillArtifact(artifactId: String): ArtifactRemovalResult {
        val impact = repository.getRemovalImpact(artifactId)
        check(impact.artifact.namespace == ArtifactNamespace.LOCAL && impact.artifact.type == ArtifactType.SKILL) {
            "刷新缺失目录只能清理 local 中央 Skill：${impact.artifact.name}"
        }
        val staged = storage.stageArtifactRemoval(
            artifact = impact.artifact,
            requireMissingSkillWorkingPath = true,
        )
        return try {
            repository.deleteArtifact(artifactId, staged.trashPath)
        } catch (databaseError: Exception) {
            runCatching { storage.restoreStagedRemoval(staged) }
                .exceptionOrNull()
                ?.let(databaseError::addSuppressed)
            throw databaseError
        }
    }

    /**
     * 刷新单个人工工作目录；只有新 Hash 才复制新的 rN 历史。
     *
     * 历史复制完成后再次计算来源 Hash，防止用户复制/编辑尚未完成时把半份内容登记为 ACTIVE。
     * 数据库失败会删除本次新建且尚未被引用的历史目录。
     */
    private fun refreshManualSkill(workingPath: Path): ManualSkillRefreshOutcome {
        storage.validateSkillWorkingDirectory(workingPath)
        // 中央人工投放也必须与目录、ZIP、仓库、项目和用户导入使用同一逻辑身份。物理目录只在
        // frontmatter 未声明 name 时兜底；两者不同时保留人工目录原位，避免刷新用例擅自搬移文件。
        val name = SkillNamePolicy.resolve(workingPath, workingPath.fileName.toString())
        val normalizedName = normalizeName(name)
        val localSkills = listLocalArtifacts().filter { artifact -> artifact.type == ArtifactType.SKILL }
        val normalizedWorkingPath = workingPath.toAbsolutePath().normalize()
        val existingByPath = localSkills.firstOrNull { artifact ->
            artifact.workingPath?.toAbsolutePath()?.normalize() == normalizedWorkingPath
        }
        val existingByName = localSkills.firstOrNull {
            it.type == ArtifactType.SKILL && it.normalizedName == normalizedName
        }
        require(existingByPath == null || existingByName == null || existingByPath.id == existingByName.id) {
            "SKILL.md name 已被其它中央工作目录使用：$name"
        }
        // 编辑中央 SKILL.md 改名时必须按 working_path 识别原制品并原位更新身份，不能创建第二个
        // Artifact 共同引用同一目录；首次人工投放则仍可按逻辑名称复用已登记身份。
        val existingArtifact = existingByPath ?: existingByName
        existingArtifact?.let { artifact ->
            val registeredWorkingPath = artifact.workingPath
                ?: error("中央 Skill 缺少 working_path，请删除无效数据后重新刷新：${artifact.name}")
            require(registeredWorkingPath.toAbsolutePath().normalize() == workingPath.toAbsolutePath().normalize()) {
                "同名中央 Skill 已绑定其它工作目录：$registeredWorkingPath"
            }
        }

        val currentHash = fileHasher.hash(workingPath)
        val revisions = existingArtifact?.let { repository.listRevisions(it.id) }.orEmpty()
        val existingRevision = revisions.firstOrNull { it.contentHash == currentHash }
        val storageKey = existingArtifact?.storageKey ?: buildStorageKey(ArtifactType.SKILL, normalizedName)
        val nextRevision = (revisions.maxOfOrNull(ArtifactRevision::catalogRevision) ?: 0L) + 1L
        val snapshot = existingRevision?.let { revision ->
            // 重新激活历史 Hash 前仍要证明 rN 快照未被篡改。历史意外缺失时，可由 Hash 完全相同的
            // 当前工作目录重建同一 rN；路径存在但内容不一致时 storage 会安全失败，绝不覆盖。
            require(storage.skillHistoryPath(storageKey, revision.catalogRevision) == revision.storagePath.toAbsolutePath().normalize()) {
                "Skill 历史 r${revision.catalogRevision} 数据库路径与标准路径不一致：${revision.storagePath}"
            }
            storage.copySkillHistorySnapshot(
                sourcePath = workingPath,
                storageKey = storageKey,
                catalogRevision = revision.catalogRevision,
                expectedHash = currentHash,
                fileHasher = fileHasher,
            )
        } ?: storage.copySkillHistorySnapshot(
            sourcePath = workingPath,
            storageKey = storageKey,
            catalogRevision = nextRevision,
            expectedHash = currentHash,
            fileHasher = fileHasher,
        )

        return try {
            check(fileHasher.hash(workingPath) == currentHash) {
                "中央 Skill 在刷新过程中发生变化，请复制或编辑完成后重试：$workingPath"
            }
            val result = repository.importAndActivate(
                CentralArtifactImportCommand(
                    artifactId = existingArtifact?.id,
                    namespace = ArtifactNamespace.LOCAL,
                    type = ArtifactType.SKILL,
                    name = name,
                    normalizedName = normalizedName,
                    storageKey = storageKey,
                    contentHash = currentHash,
                    sourceProjectId = null,
                    sourcePath = workingPath,
                    storagePath = snapshot.path,
                    workingPath = workingPath,
                    lastRefreshedAt = Instant.now(),
                    activationReason = "MANUAL_DIRECTORY_REFRESH",
                ),
            )
            ManualSkillRefreshOutcome(result, createdArtifact = existingArtifact == null)
        } catch (error: Exception) {
            if (snapshot.created) storage.removeSnapshot(snapshot.path)
            throw error
        }
    }

    /**
     * 把用户通过系统目录选择器明确选择的普通 Skill 目录直接导入中央制品库并激活。
     *
     * 该入口不依赖项目扫描缓存，也不会把来源伪装成项目或用户级标准配置。来源必须是包含普通
     * `SKILL.md` 的真实目录，且整棵受管树不能包含符号链接、Junction 或特殊文件。合法的
     * frontmatter `name` 作为 Skill 展示名称，缺失时才回退目录名；内容复制到中央平铺工作目录，
     * 并按完整目录 Hash 创建、复用或重新激活 rN。
     *
     * @param sourceDirectory 用户明确选择的 Skill 根目录；不可为空，允许位于任意可读位置。
     * @param approval 同名中央内容不同时，由本服务此前生成 Diff 后取得的一次性确认；首次导入可空。
     * @return 本次中央导入结果；相同内容返回 [com.ttxp.aisync.domain.ArtifactImportChange.NO_CHANGE]。
     * @throws IllegalArgumentException 来源不是安全的普通 Skill 目录或目录名不合法时抛出。
     * @throws IllegalStateException 来源在导入期间变化、同名中央工作目录存在未刷新漂移时抛出。
     * @throws java.io.IOException Hash、历史快照或严格原子替换失败时抛出。
     * 成功只写中央工作目录、不可变历史和 SQLite，不修改用户选择的来源目录；方法非线程安全，
     * 同一个 Skill 的导入应由 UI 忙碌状态串行化。
     */
    fun importSkillDirectory(
        sourceDirectory: Path,
        approval: SkillCentralImportApproval? = null,
    ): ArtifactImportResult {
        val sourcePath = sourceDirectory.toAbsolutePath().normalize()
        storage.validateSkillWorkingDirectory(sourcePath)

        // 用户可能直接选择已经人工投放到中央平铺根下的目录。此时不能把来源复制到自身；复用人工
        // 刷新流程即可在保持工作目录不动的前提下登记或激活 Revision。
        if (sourcePath.parent == storage.skillWorkingRoot()) {
            return refreshManualSkill(sourcePath).result
        }

        val currentHash = fileHasher.hash(sourcePath)
        return importValidatedSkillDirectory(
            fallbackName = sourcePath.fileName?.toString() ?: error("无法读取 Skill 目录名：$sourcePath"),
            sourcePath = sourcePath,
            currentHash = currentHash,
            sourceProjectId = null,
            activationReason = "IMPORT_FROM_DIRECTORY_PICKER",
            sourceChangedMessage = "所选 Skill 目录在导入过程中发生变化，请重新选择后再导入。",
            approval = approval,
        )
    }

    /**
     * 把用户选择的 ZIP 解包并导入为中央 Skill。
     *
     * 压缩包必须在根目录或唯一顶层目录直接包含 `SKILL.md`。解包器负责路径穿越和解压炸弹防护，
     * 本方法再复用普通目录入口相同的 Skill 结构、完整 Hash、Revision 去重和严格原子替换约束。
     *
     * @param zipFile 用户明确选择的本地 `.zip` 普通文件；不可为空，不修改其内容。
     * @param approval 同名中央内容不同时的一次性确认；绑定中央和 ZIP 解包内容的完整 Hash，可空。
     * @return 新建 Revision、重新激活历史 Revision或内容无变化的中央导入结果。
     * @throws IllegalArgumentException ZIP 或 Skill 结构无效、体积超限或名称不合法时抛出。
     * @throws IllegalStateException 同名中央工作目录存在未刷新漂移时抛出。
     * @throws java.io.IOException 解包、Hash、历史快照或原子替换失败时抛出。
     * 临时内容始终在返回或失败前清理；成功只写中央仓库和 SQLite。方法非线程安全，同名导入应串行化。
     */
    fun importSkillZip(
        zipFile: Path,
        approval: SkillCentralImportApproval? = null,
    ): ArtifactImportResult = skillZipExtractor.extract(zipFile).use { extracted ->
        storage.validateSkillWorkingDirectory(extracted.skillRoot)
        val currentHash = fileHasher.hash(extracted.skillRoot)
        importValidatedSkillDirectory(
            fallbackName = extracted.skillName,
            sourcePath = extracted.skillRoot,
            currentHash = currentHash,
            sourceProjectId = null,
            activationReason = "IMPORT_FROM_ZIP_PICKER",
            sourceChangedMessage = "Skill ZIP 的临时解包内容在导入过程中发生变化，请重新选择后再导入。",
            approval = approval,
            displaySourceLocation = zipFile.toAbsolutePath().normalize().toString(),
        )
    }

    /**
     * 把已经由公开仓库客户端下载、解压和定位的单个 Skill 导入中央制品库。
     *
     * 仓库临时目录不会成为长期 SSOT；本方法实时复核调用方在发现阶段确认的 Hash，再把完整内容
     * 通过既有中央历史快照和严格原子工作目录替换协议写入 `registry/local/skills`。它不会记录或
     * 解析 GitHub Token，也不会直接修改项目/用户 Skill 目录。
     *
     * @param sourceDirectory 仓库下载会话中的真实 Skill 临时目录；必须包含普通 `SKILL.md`。
     * @param installName 中央平铺工作目录使用的单段名称；通常是仓库内 Skill 目录末段。
     * @param expectedContentHash 用户刷新仓库列表时看到的完整目录 Hash；安装前必须仍完全一致。
     * @param approval 更新同名中央 Skill 时的一次性确认；首次下载或内容一致时可空。
     * @param displaySourceLocation Diff 窗口显示的仓库坐标和相对目录，不参与路径或 Hash 校验。
     * @return 新建、重新激活或内容不变的中央 Revision 结果。
     * @throws IllegalStateException 下载快照与用户看到的 Hash 不一致，或中央工作目录存在未刷新漂移。
     * @throws IllegalArgumentException Skill 结构或名称无法安全进入中央平铺目录。
     */
    fun importRepositorySkill(
        sourceDirectory: Path,
        installName: String,
        expectedContentHash: String,
        approval: SkillCentralImportApproval? = null,
        displaySourceLocation: String = sourceDirectory.toAbsolutePath().normalize().toString(),
    ): ArtifactImportResult {
        val sourcePath = sourceDirectory.toAbsolutePath().normalize()
        storage.validateSkillWorkingDirectory(sourcePath)
        val currentHash = fileHasher.hash(sourcePath)
        check(currentHash == expectedContentHash) {
            "仓库 Skill 内容已变化，请刷新仓库列表后重新下载。"
        }
        return importValidatedSkillDirectory(
            fallbackName = installName,
            sourcePath = sourcePath,
            currentHash = currentHash,
            sourceProjectId = null,
            activationReason = "IMPORT_FROM_GITHUB_REPOSITORY",
            sourceChangedMessage = "仓库 Skill 在中央导入过程中发生变化，请刷新仓库列表后重试。",
            approval = approval,
            displaySourceLocation = displaySourceLocation,
        )
    }

    /**
     * 把一个仍存在于最新扫描缓存中的项目 Skill 导入 local 中央库并激活。
     *
     * @param occurrence UI 选择的扫描缓存条目；导入前会同时复核缓存身份和实时内容 Hash。
     * @param approval 更新同名中央 Skill 时的一次性确认；不替代项目缓存和外部依赖实时复核。
     * @return 新建 Revision、重新激活历史 Revision 或内容无变化的结果。
     * @throws IllegalStateException 扫描缓存已变化或文件实时 Hash 与缓存不一致时抛出。
     * @throws java.io.IOException 快照复制失败时抛出。数据库导入失败会删除本次新建的孤立快照。
     */
    fun importLocalSkill(
        occurrence: SkillOccurrence,
        approval: SkillCentralImportApproval? = null,
    ): ArtifactImportResult {
        // 第一步：确认这个 UI 引用的扫描条目仍然“新鲜”——项目 ID、路径、Hash 都要和数据库
        // 里最新的扫描缓存一致，防止用户在旧的界面状态上误操作。
        val currentOccurrence = resolveCurrentOccurrence(occurrence)

        // 第二步：即使缓存记录一致，也要重新读取磁盘文件计算一次实时 Hash 再比较一遍。
        // 这是防御“扫描缓存已经过期，但数据库还没来得及刷新”的边界情况——
        // 例如用户在触发导入的一瞬间恰好手动改了 Skill 文件内容。
        val dependencies = currentOccurrence.metadata[SkillExternalDependencyCodec.METADATA_KEY]
            ?.let(skillDependencyCodec::decode)
            .orEmpty()
        val vendorSources = resolveSkillVendorSources(currentOccurrence, dependencies)
        val sourceRootHash = fileHasher.hash(currentOccurrence.path)
        val expectedRootHash = currentOccurrence.metadata[SkillExternalDependencyCodec.SOURCE_ROOT_HASH_METADATA_KEY]
            ?: currentOccurrence.checksum
        check(sourceRootHash == expectedRootHash) {
            "${currentOccurrence.projectName} 中的 Skill 根内容已被修改，请先刷新扫描缓存。"
        }
        val assembly = if (vendorSources.isNotEmpty()) {
            storage.prepareSkillImportAssembly(
                sourcePath = currentOccurrence.path,
                targetToSource = vendorSources,
                expectedRootHash = expectedRootHash,
                expectedPackagedHash = currentOccurrence.checksum,
                fileHasher = fileHasher,
            )
        } else {
            null
        }
        // assembly 一旦创建，后续任何 Hash、结构、中央目录或数据库失败都必须进入 finally 清理；
        // try 的边界不能晚于第一次读取临时目录，否则失败会在 registry 中留下孤立组装内容。
        try {
            val importSource = assembly?.path ?: currentOccurrence.path
            val currentHash = fileHasher.hash(importSource)
            check(currentHash == currentOccurrence.checksum) {
                "${currentOccurrence.projectName} 中的 Skill 或外部依赖已被修改，请先刷新扫描缓存。"
            }
            storage.validateSkillWorkingDirectory(importSource)
            return importValidatedSkillDirectory(
                fallbackName = currentOccurrence.name,
                sourcePath = importSource,
                currentHash = currentHash,
                sourceProjectId = currentOccurrence.projectId,
                activationReason = "IMPORT_FROM_PROJECT",
                sourceChangedMessage =
                    "${currentOccurrence.projectName} 中的 Skill 在导入过程中发生变化，请刷新扫描缓存。",
                validateSourceBeforeCommit = {
                    validateSkillDependencySources(currentOccurrence, dependencies, expectedRootHash)
                },
                approval = approval,
            )
        } finally {
            assembly?.close()
        }
    }

    /**
     * 把用户环境只读扫描得到的 Skill 导入 local 中央库并激活。
     *
     * 用户目录不是项目，不能构造虚假 `projectId` 或写入项目扫描缓存。本方法独立验证来源类型、
     * 用户主目录边界、非链接目录、`SKILL.md` 结构以及扫描指纹和两次实时 Hash，再进入与项目导入
     * 共用的中央 Revision/工作目录补偿事务。
     *
     * @param source 用户环境扫描返回的物理 Skill 来源；必须包含安全内容指纹。
     * @param userHome 产生该扫描快照的规范化用户主目录，用于约束来源路径；测试可传临时目录。
     * @param approval 更新同名中央 Skill 时的一次性确认；不替代用户目录边界与实时 Hash 校验。
     * @return 新建 Revision、重新激活历史 Revision 或内容无变化的结果。
     * @throws IllegalArgumentException 来源不是 Skill、越过用户目录、是链接或结构无效时抛出。
     * @throws IllegalStateException 来源内容相对扫描指纹发生变化时抛出。
     * @throws java.io.IOException Hash、快照复制或严格原子安装失败时抛出。
     * 成功只修改中央工作目录、历史快照和 SQLite；不会修改用户级 Skill。
     */
    fun importUserSkill(
        source: UserConfigurationArtifact,
        userHome: Path,
        approval: SkillCentralImportApproval? = null,
    ): ArtifactImportResult {
        val (normalizedSource, expectedHash) = validateUserSkillSource(source, userHome)
        val currentHash = fileHasher.hash(normalizedSource)
        check(currentHash == expectedHash) { "用户级 Skill 内容已变化，请重新扫描后再导入。" }

        return importValidatedSkillDirectory(
            fallbackName = source.name,
            sourcePath = normalizedSource,
            currentHash = currentHash,
            sourceProjectId = null,
            activationReason = "IMPORT_FROM_USER",
            sourceChangedMessage = "用户级 Skill 在导入过程中发生变化，请重新扫描后再导入。",
            approval = approval,
        )
    }

    /**
     * 把用户环境只读扫描得到的单个 MCP Server 导入 local 中央库并激活。
     *
     * 用户级 MCP 配置是共享文件，且可能包含用户明确填写的 Literal Header/环境变量值，因此不能
     * 复制整份配置，也不能计算或保存整文件 Hash。本方法重新验证“当前用户目录 + 工具标准入口 +
     * 普通文件”三层来源身份，再用对应工具解析器读取当前文件，仅取用户选择的同名 Server 写入中央
     * canonical Revision。Literal 按当前文件原样保留；显式环境变量引用仍保持 SecretRef 语义。
     *
     * @param source 用户环境扫描返回的 MCP Server 物理来源；必须来自一个工具的标准用户级入口。
     * @param userHome 产生扫描快照的规范化用户主目录，用于阻止伪造路径越界。
     * @return 新建 Revision、重新激活历史 Revision 或内容无变化的结果。
     * @throws IllegalArgumentException 来源类型、工具、路径或文件形态不符合用户级 MCP 约定时抛出。
     * @throws IllegalStateException 扫描摘要中的 transport 与当前同名 Server 不一致，或 Server 已删除时抛出。
     * 成功只修改中央快照和 SQLite；不会修改用户配置、项目配置、订阅或同步基线。
     */
    fun importUserMcp(
        source: UserConfigurationArtifact,
        userHome: Path,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ): ArtifactImportResult {
        val (normalizedSource, sourceTool) = validateUserMcpSourceIdentity(source, userHome)
        val parsed = mcpConfigurationParser.parse(sourceTool, normalizedSource)
        val currentServer = parsed.document.servers.firstOrNull { server -> server.name == source.name }
            ?: error("用户级 MCP Server ${source.name} 已不存在，请重新扫描后再导入。")
        val scannedTransport = source.metadata["mcp.transport"]
        check(scannedTransport == null || scannedTransport == currentServer.transport.name) {
            "用户级 MCP Server ${source.name} 的连接方式已变化，请重新扫描后再导入。"
        }

        return saveManagedMcpInternal(
            server = currentServer,
            artifactId = null,
            sourceProjectId = null,
            sourcePath = normalizedSource,
            envFileChoices = envFileChoices,
        )
    }

    /**
     * 使用系统文件管理器打开一个用户级 MCP 标准配置所在文件夹。
     *
     * @param source 用户环境扫描返回的具体 Server 物理来源。
     * @param userHome 生成扫描快照的用户主目录，用于复核标准入口和路径边界。
     * @return 实际打开的规范化目录。
     * @throws IllegalArgumentException 来源越界、不是标准入口、链接或普通文件时抛出。
     * 副作用仅为启动系统文件管理器，不修改用户配置或中央库。
     */
    fun openUserMcpSourceFolder(source: UserConfigurationArtifact, userHome: Path): Path {
        val (normalizedSource) = validateUserMcpSourceIdentity(source, userHome)
        return localFolderOpener.openFolderFor(normalizedSource)
    }

    /**
     * 读取一个用户级 MCP 标准共享配置文件的有界只读正文。
     *
     * @param source 用户环境扫描返回的具体 Server 物理来源。
     * @param userHome 生成扫描快照的用户主目录，用于复核标准入口和路径边界。
     * @return 当前文件前 512 KiB 的严格 UTF-8 预览；内容仅进入当前窗口状态。
     * @throws IllegalArgumentException 来源身份无效、文件含 NUL 或不是有效 UTF-8 时抛出。
     * 方法不会把用户配置正文写入中央 Revision、SQLite、普通日志或 Hash。
     */
    fun loadUserMcpSourcePreview(
        source: UserConfigurationArtifact,
        userHome: Path,
    ): McpSourceFilePreview {
        val (normalizedSource, sourceTool) = validateUserMcpSourceIdentity(source, userHome)
        return readMcpSourcePreview(
            serverName = source.name,
            sourceLabel = "用户级 / ${sourceTool.displayName}",
            sourcePath = normalizedSource,
        )
    }

    /**
     * 将用户级标准配置中的一个 MCP Server 与同名中央 ACTIVE Server 做脱敏结构化比较。
     *
     * 用户级扫描不保存共享文件 Hash，故本方法不能信任打开二级框时的内容快照：每次点击都重新验证
     * 当前用户目录边界、工具标准入口和普通非链接文件，再解析实时 Server，并交叉检查扫描时保存的
     * transport 摘要。中央制品按规范化名称实时解析，但 Server 键仍保留精确名称差异供对比展示。
     * Cursor envFile 按中央已保存的显式选择做一次只读实时投影，与项目级导入后的等价判断保持一致；
     * Literal 按产品语义参与比较，SecretRef 只返回来源键，不读取系统环境变量或本机密文。
     *
     * @param source 用户级发现二级框中被点击的具体 Server 物理来源。
     * @param userHome 生成当前用户环境快照的用户主目录，用于限制读取边界。
     * @return 项目/用户来源在左、中央 ACTIVE 在右的安全字段差异；完全一致时为空。
     * @throws IllegalArgumentException 来源类型、路径或工具标准入口不合法时抛出。
     * @throws IllegalStateException Server 已变化/删除、中央同名制品不存在或没有 ACTIVE 时抛出。
     * 方法只读用户配置、SQLite 与中央快照，不写文件、不连接 Server、不持久化差异。
     */
    fun compareUserMcpWithCentral(
        source: UserConfigurationArtifact,
        userHome: Path,
    ): McpCentralComparison {
        val (normalizedSource, sourceTool) = validateUserMcpSourceIdentity(source, userHome)
        val userDocument = mcpConfigurationParser.parse(sourceTool, normalizedSource).document
        val userServer = userDocument.servers.firstOrNull { server -> server.name == source.name }
            ?: error("用户级 MCP Server ${source.name} 已不存在，请重新扫描后再对比。")
        val scannedTransport = source.metadata["mcp.transport"]
        check(scannedTransport == null || scannedTransport == userServer.transport.name) {
            "用户级 MCP Server ${source.name} 的连接方式已变化，请重新扫描后再对比。"
        }
        val central = listManagedMcps().firstOrNull { item ->
            item.artifact.normalizedName == normalizeName(source.name)
        } ?: error("中央制品库中没有同名 MCP：${source.name}")
        val centralServer = central.server
            ?: error("中央 MCP ${central.artifact.name} 当前没有 ACTIVE Revision，无法对比。")
        val comparableUserServer = if (sourceTool == ToolType.CURSOR) {
            mcpEnvFileConverter.projectForImportComparison(
                source = userServer,
                configurationPath = normalizedSource,
                central = centralServer,
            ) ?: userServer
        } else {
            userServer
        }

        return buildMcpCentralComparison(
            source = McpConfigurationDocument(
                tool = sourceTool,
                sourcePath = normalizedSource,
                servers = listOf(comparableUserServer),
                unknownTopLevelFields = emptyMap(),
            ),
            central = McpConfigurationDocument(
                tool = sourceTool,
                sourcePath = requireNotNull(central.activeRevision).storagePath.resolve("mcp.json"),
                servers = listOf(centralServer),
                unknownTopLevelFields = emptyMap(),
            ),
        )
    }

    /**
     * 校验用户级 MCP 来源属于当前用户目录中的唯一标准工具入口。
     *
     * 该校验由导入、打开文件夹和查看正文共用，防止只读按钮成为访问用户目录任意文件的路径。
     * 返回后文件仍可能被外部进程修改；导入会继续解析实时 Server，查看则读取点击时正文。
     *
     * @return 规范化来源文件与唯一目标工具。
     */
    private fun validateUserMcpSourceIdentity(
        source: UserConfigurationArtifact,
        userHome: Path,
    ): Pair<Path, ToolType> {
        require(source.type == ArtifactType.MCP) { "只有用户级 MCP 可以通过此入口操作。" }
        val normalizedUserHome = userHome.toAbsolutePath().normalize()
        val normalizedSource = source.path.toAbsolutePath().normalize()
        require(normalizedSource.startsWith(normalizedUserHome) && normalizedSource != normalizedUserHome) {
            "用户级 MCP 来源越过当前用户目录：$normalizedSource"
        }
        require(!Files.isSymbolicLink(normalizedSource)) {
            "用户级 MCP 来源不能是符号链接：$normalizedSource"
        }
        require(Files.isRegularFile(normalizedSource, LinkOption.NOFOLLOW_LINKS)) {
            "用户级 MCP 来源不是普通文件：$normalizedSource"
        }
        val sourceTool = source.tools.singleOrNull { tool ->
            normalizedSource == userMcpConfigurationPath(normalizedUserHome, tool)
        } ?: throw IllegalArgumentException(
            "用户级 MCP 来源不是 Codex、Cursor 或 Claude 的标准配置入口：$normalizedSource",
        )
        return normalizedSource to sourceTool
    }

    /**
     * 返回一个工具唯一受支持的用户级 MCP 标准入口。
     *
     * @param normalizedUserHome 已绝对化、规范化的当前用户主目录。
     * @param tool 待校验的目标工具。
     * @return 规范化配置路径；只用于来源身份校验，不创建文件或目录。
     */
    private fun userMcpConfigurationPath(normalizedUserHome: Path, tool: ToolType): Path = when (tool) {
        ToolType.CODEX -> normalizedUserHome.resolve(".codex/config.toml")
        ToolType.CURSOR -> normalizedUserHome.resolve(".cursor/mcp.json")
        ToolType.CLAUDE -> normalizedUserHome.resolve(".claude.json")
    }.toAbsolutePath().normalize()

    /**
     * 有界读取 MCP 共享配置正文，并在 UTF-8 字符边界上截断。
     *
     * 最多读取上限加一个字节来判断是否截断；若上限落在多字节字符中间，只允许回退最多三个字节
     * 找到合法 UTF-8 边界。其它解码失败视为源文件损坏，不能用替换字符掩盖。
     *
     * @param serverName 触发查看的 Server 名称，只用于窗口标题。
     * @param sourceLabel 已校验来源的项目/用户级与工具摘要。
     * @param sourcePath 已验证为普通文件的规范化路径。
     * @return 不超过 512 KiB 的当前文件文本前缀和截断标记。
     */
    private fun readMcpSourcePreview(
        serverName: String,
        sourceLabel: String,
        sourcePath: Path,
    ): McpSourceFilePreview {
        require(Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(sourcePath)) {
            "MCP 来源不是普通文件：$sourcePath"
        }
        val bytes = Files.newInputStream(sourcePath).use { input ->
            input.readNBytes(MAX_MCP_SOURCE_PREVIEW_BYTES + 1)
        }
        val truncated = bytes.size > MAX_MCP_SOURCE_PREVIEW_BYTES
        val retained = if (truncated) bytes.copyOf(MAX_MCP_SOURCE_PREVIEW_BYTES) else bytes
        require(retained.none { byte -> byte == 0.toByte() }) { "MCP 来源包含二进制内容，无法查看：$sourcePath" }
        val content = if (!truncated) {
            decodeStrictUtf8(retained, sourcePath.toString())
        } else {
            // UTF-8 最长四字节；截断后最多回退三个尾字节即可找到完整字符边界。
            (0..3).firstNotNullOfOrNull { removedBytes ->
                val end = retained.size - removedBytes
                if (end < 0) null else runCatching {
                    decodeStrictUtf8(retained.copyOf(end), sourcePath.toString())
                }.getOrNull()
            } ?: throw IllegalArgumentException("$sourcePath 不是有效 UTF-8 文本。")
        }
        return McpSourceFilePreview(
            serverName = serverName,
            sourceLabel = sourceLabel,
            sourcePath = sourcePath.toAbsolutePath().normalize(),
            content = content,
            truncated = truncated,
        )
    }

    /**
     * 校验用户级 Skill 的作用域身份和结构，供只读 Diff 与中央导入共用。
     *
     * 该方法不计算实时 Hash：导入用例需要在复制前后分别复核，Diff 用例则由
     * [SkillVariantComparisonService] 在读取文件前复核。
     *
     * @return 规范化来源路径与扫描期待 Hash。
     */
    private fun validateUserSkillSource(source: UserConfigurationArtifact, userHome: Path): Pair<Path, String> {
        require(source.type == ArtifactType.SKILL) { "只有用户级 Skill 可以进行对比或导入。" }
        val expectedHash = requireNotNull(source.contentFingerprint) { "用户级 Skill 缺少安全内容指纹，请重新扫描。" }
        val normalizedUserHome = userHome.toAbsolutePath().normalize()
        val normalizedSource = source.path.toAbsolutePath().normalize()
        require(normalizedSource.startsWith(normalizedUserHome) && normalizedSource != normalizedUserHome) {
            "用户级 Skill 来源越过当前用户目录：$normalizedSource"
        }
        require(!Files.isSymbolicLink(normalizedSource)) { "用户级 Skill 来源不能是符号链接：$normalizedSource" }
        storage.validateSkillWorkingDirectory(normalizedSource)
        return normalizedSource to expectedHash
    }

    /**
     * 把一份已经完成来源身份和初始 Hash 校验的普通 Skill 目录写入中央库。
     *
     * 项目导入和用户级导入共享中央 Revision、工作目录漂移检查、严格原子替换与数据库失败补偿；
     * 两者的来源授权仍在进入本方法之前分别完成，不能用该私有函数跳过项目缓存或用户目录边界。
     *
     * @param fallbackName `SKILL.md.name` 缺失时使用的来源名称；不会覆盖合法的显式声明。
     * @param sourcePath 已验证且包含普通 `SKILL.md` 的真实目录。
     * @param currentHash 调用方刚计算的完整目录 Hash。
     * @param sourceProjectId 仅项目扫描导入提供；用户级导入固定为 `null`。
     * @param activationReason 写入激活审计的稳定原因。
     * @param sourceChangedMessage 第二次 Hash 不一致时面向用户的错误。
     * @param validateSourceBeforeCommit 项目外部依赖在提交前的额外实时复核；用户级普通 Skill 无依赖
     * 映射，使用默认空操作。
     * @param approval 同名中央内容改变时的一次性确认；必须精确匹配当前中央、来源完整 Hash。
     * @param displaySourceLocation Diff 窗口展示的来源说明；ZIP/仓库不暴露短生命周期临时目录。
     */
    private fun importValidatedSkillDirectory(
        fallbackName: String,
        sourcePath: Path,
        currentHash: String,
        sourceProjectId: String?,
        activationReason: String,
        sourceChangedMessage: String,
        validateSourceBeforeCommit: () -> Unit = {},
        approval: SkillCentralImportApproval? = null,
        displaySourceLocation: String = sourcePath.toAbsolutePath().normalize().toString(),
    ): ArtifactImportResult {
        storage.validateSkillWorkingDirectory(sourcePath)

        // 所有导入入口都汇聚到这里重新读取 SKILL.md，不能信任扫描缓存、ZIP 名或仓库 installName
        // 携带的旧显示值。合法声明名成为中央逻辑身份；缺失时 fallbackName 仅作为物理来源回退名。
        val resolvedName = SkillNamePolicy.resolve(sourcePath, fallbackName)

        // 项目导入、用户级导入和人工刷新始终面对同一个按规范化名称定位的平铺工作目录。
        val normalizedName = normalizeName(resolvedName)
        val existingArtifact = listLocalArtifacts().firstOrNull {
            it.type == ArtifactType.SKILL && it.normalizedName == normalizedName
        }
        val storageKey = existingArtifact?.storageKey ?: buildStorageKey(ArtifactType.SKILL, normalizedName)
        val workingPath = existingArtifact?.let { artifact ->
            requireNotNull(artifact.workingPath) {
                "中央 Skill 缺少 working_path，请删除无效数据后重新导入：${artifact.name}"
            }
        } ?: storage.skillWorkingPath(resolvedName)
        if (existingArtifact == null && Files.exists(workingPath)) {
            error("中央目录已存在未登记的同名 Skill，请先执行“刷新中央目录”：$workingPath")
        }

        val revisions = existingArtifact?.let { repository.listRevisions(it.id) }.orEmpty()
        val existingWorkingHash = if (Files.exists(workingPath)) {
            storage.validateSkillWorkingDirectory(workingPath)
            fileHasher.hash(workingPath).also { liveHash ->
                // ACTIVE 制品必须匹配生效 Hash；停用制品允许匹配任一不可变历史，除此之外都是未刷新漂移。
                val isRegisteredContent = existingArtifact?.activeContentHash?.let(liveHash::equals)
                    ?: revisions.any { revision -> revision.contentHash == liveHash }
                require(isRegisteredContent) {
                    "中央 Skill 存在未刷新的人工修改，请先刷新中央目录：$workingPath"
                }
            }
        } else {
            null
        }
        val existingRevision = revisions.firstOrNull { it.contentHash == currentHash }
        val nextRevision = (revisions.maxOfOrNull(ArtifactRevision::catalogRevision) ?: 0L) + 1L

        if (existingArtifact != null && existingWorkingHash != currentHash) {
            val approvalMatchesCurrentEvidence = approval?.let { candidate ->
                candidate.artifactId == existingArtifact.id &&
                    candidate.expectedCentralHash == existingWorkingHash &&
                    candidate.incomingHash == currentHash
            } == true
            if (!approvalMatchesCurrentEvidence) {
                // Diff 在任何历史快照或工作目录写入前生成。调用方取消确认时，中央库保持完全不变。
                val differences = variantComparisonService.comparePaths(
                    leftPath = sourcePath,
                    rightPath = workingPath,
                    expectedLeftHash = currentHash,
                    expectedRightHash = existingWorkingHash,
                    leftChangedMessage = sourceChangedMessage,
                    rightChangedMessage = "中央 Skill 在生成导入 Diff 时发生变化，请刷新中央制品库后重试。",
                )
                throw SkillCentralImportConfirmationRequired(
                    SkillCentralImportConflict(
                        artifact = existingArtifact,
                        incomingName = resolvedName,
                        incomingLocation = displaySourceLocation,
                        incomingHash = currentHash,
                        centralHash = existingWorkingHash,
                        files = differences,
                    ),
                )
            }
        }
        val snapshot = existingRevision?.let { revision ->
            // 重新激活历史版本时也重验标准路径与快照 Hash，不能只相信 SQLite 记录。
            require(
                storage.skillHistoryPath(storageKey, revision.catalogRevision) ==
                    revision.storagePath.toAbsolutePath().normalize(),
            ) {
                "Skill 历史 r${revision.catalogRevision} 数据库路径与标准路径不一致：${revision.storagePath}"
            }
            storage.copySkillHistorySnapshot(
                sourcePath = sourcePath,
                storageKey = storageKey,
                catalogRevision = revision.catalogRevision,
                expectedHash = currentHash,
                fileHasher = fileHasher,
            )
        } ?: storage.copySkillHistorySnapshot(
            sourcePath = sourcePath,
            storageKey = storageKey,
            catalogRevision = nextRevision,
            expectedHash = currentHash,
            fileHasher = fileHasher,
        )

        val sourceIsWorkingDirectory =
            sourcePath.toAbsolutePath().normalize() == workingPath.toAbsolutePath().normalize()
        var replacement: com.ttxp.aisync.infrastructure.PreparedSkillReplacement? = null
        return try {
            validateSourceBeforeCommit()
            check(fileHasher.hash(sourcePath) == currentHash) { sourceChangedMessage }
            if (!sourceIsWorkingDirectory && existingWorkingHash != currentHash) {
                replacement = storage.prepareSkillWorkingReplacement(
                    sourcePath = sourcePath,
                    targetPath = workingPath,
                    expectedSourceHash = currentHash,
                    expectedCurrentHash = existingWorkingHash,
                    fileHasher = fileHasher,
                )
            }

            // 历史和工作目录均可证明后才提交 ACTIVE；SQLite 失败时恢复工作目录并清理孤立历史。
            val result = repository.importAndActivate(
                CentralArtifactImportCommand(
                    namespace = ArtifactNamespace.LOCAL,
                    type = ArtifactType.SKILL,
                    name = resolvedName,
                    normalizedName = normalizedName,
                    storageKey = storageKey,
                    contentHash = currentHash,
                    sourceProjectId = sourceProjectId,
                    sourcePath = sourcePath,
                    storagePath = snapshot.path,
                    workingPath = workingPath,
                    lastRefreshedAt = Instant.now(),
                    activationReason = activationReason,
                ),
            )
            replacement?.commit()
            result
        } catch (error: Exception) {
            replacement?.let { prepared ->
                runCatching { prepared.rollback() }.exceptionOrNull()?.let(error::addSuppressed)
            }
            if (snapshot.created) storage.removeSnapshot(snapshot.path)
            throw error
        }
    }

    /**
     * 打开项目发现 MCP 的真实配置文件夹。
     *
     * @param occurrence 项目扫描缓存中的具体物理来源，不接受聚合组级默认值。
     * @return 系统文件管理器实际打开的规范化目录。
     * @throws IllegalStateException 扫描缓存已变化时抛出。
     * 副作用仅为启动系统文件管理器，不修改来源文件或中央库。
     */
    fun openProjectMcpSourceFolder(occurrence: McpServerOccurrence): Path {
        val cached = resolveCurrentArtifactOccurrence(
            projectId = occurrence.projectId,
            type = ArtifactType.MCP,
            path = occurrence.sourcePath,
            checksum = occurrence.sourceChecksum,
        )
        return localFolderOpener.openFolderFor(cached.path)
    }

    /**
     * 读取项目发现 MCP 所在共享配置文件的有界只读正文。
     *
     * 读取前按项目、路径和扫描 Hash 重新解析缓存引用，并复核实时整文件 Hash；项目刷新后留下的旧
     * UI 对象或外部修改都会拒绝查看，避免窗口把内容和错误的项目/Server 身份组合展示。
     *
     * @param occurrence 项目发现弹窗中明确选择的物理来源。
     * @return 当前文件前 512 KiB 的严格 UTF-8 预览；超限时通过 `truncated` 明示。
     * @throws IllegalStateException 扫描缓存或实时文件已经变化时抛出。
     * @throws IllegalArgumentException 文件包含 NUL 或不是有效 UTF-8 文本时抛出。
     * 方法只读项目文件，不修改项目配置、中央 Revision、订阅或同步基线。
     */
    fun loadProjectMcpSourcePreview(occurrence: McpServerOccurrence): McpSourceFilePreview {
        val cached = resolveCurrentArtifactOccurrence(
            projectId = occurrence.projectId,
            type = ArtifactType.MCP,
            path = occurrence.sourcePath,
            checksum = occurrence.sourceChecksum,
        )
        verifyCurrentMcpSourceHash(cached)
        return readMcpSourcePreview(
            serverName = occurrence.server.name,
            sourceLabel = "${cached.projectName} / ${cached.tool.displayName}",
            sourcePath = cached.path,
        )
    }

    /**
     * 将项目扫描中的一个 MCP Server 与指定中央 ACTIVE Server 做脱敏结构化比较。
     *
     * 比较前会按项目、路径和整文件扫描 Hash 重新绑定缓存，并复核现场文件没有在扫描后变化；随后
     * 重新解析共享配置，只取用户明确选择的 Server，避免把同文件中的其它 Server 当成差异。中央侧
     * 同样按稳定制品 ID 读取当前 ACTIVE Revision，不信任 UI 持有的旧对象。Literal 值遵循 MCP
     * 产品语义参与比较，SecretRef 只返回来源键，绝不解析或返回真实密钥。
     *
     * @param occurrence 右键菜单绑定的具体项目物理来源，不可为空或使用聚合组默认项替代。
     * @param centralArtifactId 当前右侧详情所选中央 MCP 的稳定 ID。
     * @return 按 Server 名和字段路径稳定排序的安全差异；语义完全一致时为空。
     * @throws IllegalStateException 扫描缓存、现场文件或中央 ACTIVE Revision 已变化/不存在时抛出。
     * 方法只读项目配置、SQLite 与中央快照，不连接 Server，也不修改任何文件或元数据。
     */
    fun compareProjectMcpWithCentral(
        occurrence: McpServerOccurrence,
        centralArtifactId: String,
    ): McpCentralComparison {
        val cached = resolveCurrentArtifactOccurrence(
            projectId = occurrence.projectId,
            type = ArtifactType.MCP,
            path = occurrence.sourcePath,
            checksum = occurrence.sourceChecksum,
        )
        verifyCurrentMcpSourceHash(cached)
        val projectDocument = mcpConfigurationParser.parse(cached.tool, cached.path).document
        val projectServer = projectDocument.servers.firstOrNull { server -> server.name == occurrence.server.name }
            ?: error("MCP Server ${occurrence.server.name} 已不存在，请先刷新扫描缓存。")
        val central = listManagedMcps().firstOrNull { item -> item.artifact.id == centralArtifactId }
            ?: error("找不到要对比的中央 MCP，请刷新制品库。")
        val centralServer = central.server
            ?: error("中央 MCP ${central.artifact.name} 当前没有 ACTIVE Revision，无法对比。")

        // 右侧“项目”关系按同一逻辑 Server 建立；再次约束名称可阻止过期 UI 把来源与其它中央制品拼接。
        require(normalizeName(projectServer.name) == central.artifact.normalizedName) {
            "项目 MCP ${projectServer.name} 与中央制品 ${central.artifact.name} 身份不一致，请刷新制品库。"
        }
        val comparableProjectServer = mcpEnvFileConverter.projectForImportComparison(
            source = projectServer,
            configurationPath = cached.path,
            central = centralServer,
        ) ?: projectServer
        return buildMcpCentralComparison(
            source = McpConfigurationDocument(
                tool = cached.tool,
                sourcePath = cached.path,
                servers = listOf(comparableProjectServer),
                unknownTopLevelFields = emptyMap(),
            ),
            central = McpConfigurationDocument(
                // 统一 Server 比较不依赖输出宿主；沿用来源工具可避免虚构一个中央“宿主格式”。
                tool = cached.tool,
                sourcePath = requireNotNull(central.activeRevision).storagePath.resolve("mcp.json"),
                servers = listOf(centralServer),
                unknownTopLevelFields = emptyMap(),
            ),
        )
    }

    /**
     * 将项目扫描中的一个 MCP Server 与同工具用户级标准入口中的精确同名 Server 做只读比较。
     *
     * 项目侧重新绑定扫描缓存并复核共享文件 Hash；用户侧重新验证当前用户目录边界、唯一标准入口、
     * 普通非链接文件和扫描 transport 摘要。两侧随后实时解析并只提取同名 Server，禁止拿页面旧
     * canonical 或中央制品作中间结果拼接。Literal 参与正文差异，环境变量引用只保留引用元数据。
     *
     * @param occurrence 右键项目块中按工具选择的项目物理来源。
     * @param userSource 当前用户环境快照中同工具、同名的 MCP Server 来源。
     * @param userHome 生成 [userSource] 的用户根，用于限制用户文件读取边界。
     * @return 项目在左、用户级在右的单 Server 规范化差异。
     * @throws IllegalStateException 任一来源已变化、Server 已删除或身份不一致时抛出。
     * @throws IllegalArgumentException 用户来源不是标准入口或工具不唯一时抛出。
     * 方法无写入副作用，不连接 MCP Server，也不修改中央库、项目、用户配置或订阅。
     */
    fun compareProjectMcpWithUser(
        occurrence: McpServerOccurrence,
        userSource: UserConfigurationArtifact,
        userHome: Path,
    ): McpProjectUserComparison {
        val cached = resolveCurrentArtifactOccurrence(
            projectId = occurrence.projectId,
            type = ArtifactType.MCP,
            path = occurrence.sourcePath,
            checksum = occurrence.sourceChecksum,
        )
        verifyCurrentMcpSourceHash(cached)
        val projectServer = mcpConfigurationParser.parse(cached.tool, cached.path).document.servers
            .firstOrNull { server -> server.name == occurrence.server.name }
            ?: error("项目 MCP Server ${occurrence.server.name} 已不存在，请先刷新扫描缓存。")

        val (normalizedUserSource, userTool) = validateUserMcpSourceIdentity(userSource, userHome)
        require(userTool == cached.tool) {
            "项目 MCP 与用户级 MCP 的目标工具不一致，请重新选择。"
        }
        require(userSource.name == projectServer.name) {
            "项目 MCP 与用户级 MCP 的 Server 名称不一致，请重新扫描后再对比。"
        }
        val userServer = mcpConfigurationParser.parse(userTool, normalizedUserSource).document.servers
            .firstOrNull { server -> server.name == userSource.name }
            ?: error("用户级 MCP Server ${userSource.name} 已不存在，请重新扫描后再对比。")
        val scannedTransport = userSource.metadata["mcp.transport"]
        check(scannedTransport == null || scannedTransport == userServer.transport.name) {
            "用户级 MCP Server ${userSource.name} 的连接方式已变化，请重新扫描后再对比。"
        }

        val normalizedProject = mcpSemanticFingerprint.normalizeForComparison(projectServer)
        val normalizedUser = mcpSemanticFingerprint.normalizeForComparison(userServer)
        val projectDocument = McpConfigurationDocument(
            tool = cached.tool,
            sourcePath = cached.path,
            servers = listOf(normalizedProject),
            unknownTopLevelFields = emptyMap(),
        )
        val userDocument = McpConfigurationDocument(
            tool = userTool,
            sourcePath = normalizedUserSource,
            servers = listOf(normalizedUser),
            unknownTopLevelFields = emptyMap(),
        )
        return McpProjectUserComparison(
            differences = mcpDifferenceService.compare(projectDocument, userDocument),
            projectCanonicalText = String(mcpCanonicalCodec.encode(normalizedProject).bytes, StandardCharsets.UTF_8),
            userCanonicalText = String(mcpCanonicalCodec.encode(normalizedUser).bytes, StandardCharsets.UTF_8),
        )
    }

    /**
     * 将指定中央 ACTIVE MCP 与同工具用户级标准入口中的精确同名 Server 做只读比较。
     *
     * 与用户发现入口按名称找中央不同，本方法接受中央稳定 ID，并再次约束用户 Server 名称与中央
     * 规范化身份一致，防止主表旧行与其它同名/已替换记录拼接。用户来源仍完整执行用户根、标准入口、
     * 普通文件、工具和 transport 实时校验。中央在左、用户级在右，便于从中央主表理解投放差异。
     * Cursor 用户配置若仍使用 `envFile`，则按该中央 Revision 已保存的显式选择做实时只读投影；
     * 这与“用户发现 -> 中央”的反向对比使用同一规则，避免同一对内容因查看方向不同而产生相反结论。
     * 投影证据不足时继续比较原始 Server，不会把未知或已经漂移的 dotenv 内容猜成一致。
     *
     * @param centralArtifactId 被右击中央 MCP 的稳定 ID。
     * @param userSource 用户环境快照中按工具选中的同名 Server 来源。
     * @param userHome 生成用户快照的用户根，用于限制读取边界。
     * @return 中央当前值到用户级当前值的规范化单 Server 差异。
     * @throws IllegalStateException 中央或用户 Server 已变化/删除时抛出。
     * @throws IllegalArgumentException 用户来源越界、非标准入口或身份不一致时抛出。
     * 方法只读，不连接 Server，不修改用户配置、中央 Revision、项目文件或订阅。
     */
    fun compareCentralMcpWithUser(
        centralArtifactId: String,
        userSource: UserConfigurationArtifact,
        userHome: Path,
    ): McpCentralUserComparison {
        val central = listManagedMcps().firstOrNull { item -> item.artifact.id == centralArtifactId }
            ?: error("找不到要对比的中央 MCP，请刷新制品库。")
        val centralServer = central.server
            ?: error("中央 MCP ${central.artifact.name} 当前没有 ACTIVE Revision，无法对比。")
        val (normalizedUserSource, userTool) = validateUserMcpSourceIdentity(userSource, userHome)
        require(normalizeName(userSource.name) == central.artifact.normalizedName) {
            "用户级 MCP ${userSource.name} 与中央制品 ${central.artifact.name} 身份不一致，请刷新制品库。"
        }
        val userServer = mcpConfigurationParser.parse(userTool, normalizedUserSource).document.servers
            .firstOrNull { server -> server.name == userSource.name }
            ?: error("用户级 MCP Server ${userSource.name} 已不存在，请重新扫描后再对比。")
        val scannedTransport = userSource.metadata["mcp.transport"]
        check(scannedTransport == null || scannedTransport == userServer.transport.name) {
            "用户级 MCP Server ${userSource.name} 的连接方式已变化，请重新扫描后再对比。"
        }

        // Cursor 导入后仍保留物理 envFile；中央则保存用户作出的 Literal、SecretRef 或忽略选择。
        // 因此必须先恢复“导入时看到的语义”再比较，否则仅仅交换 Diff 左右方向就会误报差异。
        val comparableUserServer = if (userTool == ToolType.CURSOR) {
            mcpEnvFileConverter.projectForImportComparison(
                source = userServer,
                configurationPath = normalizedUserSource,
                central = centralServer,
            ) ?: userServer
        } else {
            userServer
        }
        val normalizedCentral = mcpSemanticFingerprint.normalizeForComparison(centralServer)
        val normalizedUser = mcpSemanticFingerprint.normalizeForComparison(comparableUserServer)
        val centralDocument = McpConfigurationDocument(
            tool = userTool,
            sourcePath = requireNotNull(central.activeRevision).storagePath.resolve("mcp.json"),
            servers = listOf(normalizedCentral),
            unknownTopLevelFields = emptyMap(),
        )
        val userDocument = McpConfigurationDocument(
            tool = userTool,
            sourcePath = normalizedUserSource,
            servers = listOf(normalizedUser),
            unknownTopLevelFields = emptyMap(),
        )
        return McpCentralUserComparison(
            differences = mcpDifferenceService.compare(centralDocument, userDocument),
            centralCanonicalText = String(mcpCanonicalCodec.encode(normalizedCentral).bytes, StandardCharsets.UTF_8),
            userCanonicalText = String(mcpCanonicalCodec.encode(normalizedUser).bytes, StandardCharsets.UTF_8),
        )
    }

    /**
     * 为已经完成来源和中央身份校验的单 Server 文档生成语义归一化后的字段摘要和双栏正文。
     *
     * 调用方保证两侧各只包含一个 Server。对比专门消除宿主可证明等价的默认投影，例如未声明与
     * `enabled=true`、与已解析 transport 重复的 `type=stdio`；Revision 原始 canonical 和内容 Hash
     * 不受影响。命令、参数、Literal、冲突 transport 及真正未知字段仍逐字参与 Diff。返回文本只进入
     * 当前 UI 内存，SecretRef 仍只编码引用元数据。
     */
    private fun buildMcpCentralComparison(
        source: McpConfigurationDocument,
        central: McpConfigurationDocument,
    ): McpCentralComparison {
        val sourceServer = mcpSemanticFingerprint.normalizeForComparison(source.servers.single())
        val centralServer = mcpSemanticFingerprint.normalizeForComparison(central.servers.single())
        val normalizedSource = source.copy(servers = listOf(sourceServer))
        val normalizedCentral = central.copy(servers = listOf(centralServer))
        return McpCentralComparison(
            differences = mcpDifferenceService.compare(normalizedSource, normalizedCentral),
            sourceCanonicalText = String(mcpCanonicalCodec.encode(sourceServer).bytes, StandardCharsets.UTF_8),
            centralCanonicalText = String(mcpCanonicalCodec.encode(centralServer).bytes, StandardCharsets.UTF_8),
        )
    }

    /**
     * 把项目 MCP 配置中的单个 Server 导入 local 中央库并激活。
     *
     * 导入前同时复核扫描缓存身份、整文件实时 Hash 和 Server 是否仍存在；中央快照使用统一
     * canonical JSON，只保存目标 Server，不复制整份源 JSON/TOML。用户直接填写的 Literal Token
     * 按产品语义原样保留，显式 SecretRef 仍只保存来源键；不同工具表达相同语义时可复用同一 Hash。
     *
     * @param occurrence UI 或调用方从 [listMcpServerOccurrences] 取得的 Server 副本。
     * @return 新建、重新激活或无变化的 Revision 结果。
     * @throws IllegalStateException 扫描缓存或源文件已变化、Server 已删除时抛出。
     * @throws java.io.IOException 写入中央快照失败时抛出；数据库失败会清理孤立快照。
     */
    fun importLocalMcpServer(
        occurrence: McpServerOccurrence,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ): ArtifactImportResult {
        val cached = resolveCurrentArtifactOccurrence(
            projectId = occurrence.projectId,
            type = ArtifactType.MCP,
            path = occurrence.sourcePath,
            checksum = occurrence.sourceChecksum,
        )
        verifyCurrentMcpSourceHash(cached)
        val parsed = mcpConfigurationParser.parse(cached.tool, cached.path)
        val currentServer = parsed.document.servers.firstOrNull { it.name == occurrence.server.name }
            ?: error("MCP Server ${occurrence.server.name} 已不存在，请先刷新扫描缓存。")
        return saveManagedMcpInternal(
            server = currentServer,
            artifactId = null,
            sourceProjectId = cached.projectId,
            sourcePath = cached.path,
            envFileChoices = envFileChoices,
        )
    }

    /**
     * MCP 手工保存、文件导入和项目发现导入共用的安全落库实现。
     *
     * 该边界验证传输必填字段。Literal（包括认证 Header）按用户输入写入 canonical 快照；只有用户
     * 显式选择的 SecretRef 才走外部来源协议。编辑既有制品时沿用 storageKey 和稳定 ID；数据库失败
     * 只清理本次新建的孤立快照。
     */
    private fun saveManagedMcpInternal(
        server: McpServerDefinition,
        artifactId: String?,
        sourceProjectId: String?,
        sourcePath: Path?,
        envFileChoices: Map<String, McpEnvFileValueChoice> = emptyMap(),
    ): ArtifactImportResult {
        val name = server.name.trim().also { require(it.isNotEmpty()) { "MCP Server 名称不能为空" } }
        val namedServer = server.copy(name = name)
        val envFilePlan = mcpEnvFileConverter.inspect(namedServer, sourcePath)
        val conversion = if (envFilePlan == null) {
            com.ttxp.aisync.infrastructure.McpEnvFileConversionResult(namedServer, emptyList())
        } else {
            mcpEnvFileConverter.apply(envFilePlan, envFileChoices)
        }
        val validatedServer = conversion.server
        when (validatedServer.transport) {
            com.ttxp.aisync.domain.McpTransport.STDIO -> {
                require(!validatedServer.command.isNullOrBlank()) { "STDIO MCP 必须填写启动命令" }
                require(validatedServer.url.isNullOrBlank()) { "STDIO MCP 不能同时填写 URL" }
            }
            com.ttxp.aisync.domain.McpTransport.HTTP,
            com.ttxp.aisync.domain.McpTransport.SSE,
            -> {
                require(!validatedServer.url.isNullOrBlank()) { "HTTP/SSE MCP 必须填写 URL" }
                require(validatedServer.command.isNullOrBlank()) { "HTTP/SSE MCP 不能同时填写启动命令" }
            }
            com.ttxp.aisync.domain.McpTransport.UNKNOWN ->
                throw IllegalArgumentException("手工保存不支持 UNKNOWN 传输类型")
        }
        return withUserEnvironmentValues(conversion.userEnvironmentValues) {
        val mcpArtifacts = listLocalArtifacts().filter { it.type == ArtifactType.MCP }
        val normalizedName = normalizeName(name)
        val existing = artifactId?.let { requestedId ->
            mcpArtifacts.firstOrNull { it.id == requestedId }
                ?: error("找不到待编辑的中央 MCP：$requestedId")
        } ?: mcpArtifacts.firstOrNull { it.normalizedName == normalizedName }
        val duplicate = mcpArtifacts.firstOrNull {
            it.type == ArtifactType.MCP && it.id != existing?.id && it.name.equals(name, ignoreCase = true)
        }
        require(duplicate == null) { "已经存在同名 MCP：$name" }

        val canonical = mcpCanonicalCodec.encode(validatedServer)
        val candidateSemanticHash = mcpSemanticFingerprint.calculate(validatedServer)
        val unchangedRevision = existing?.activeVersionId?.let { activeVersionId ->
            repository.listRevisions(existing.id).firstOrNull { revision ->
                revision.id == activeVersionId && revision.contentHash == existing.activeContentHash
            }
        }?.takeIf { revision ->
            verifiedMcpRevisionServer(revision)?.let(mcpSemanticFingerprint::calculate) == candidateSemanticHash
        }
        if (existing != null && unchangedRevision != null) {
            /*
             * 用户级导入、文件导入和编辑保存都可能提交当前 ACTIVE 内容。数据库仓储原本会在事务内
             * 返回 NO_CHANGE，但那之前仍会准备中央快照。这里在“制品 ID + ACTIVE Revision ID +
             * 已验证快照 + 跨工具语义指纹”同时一致时提前返回，确保同一 MCP 从 Codex/Cursor 重复导入
             * 不执行任何文件写入；数据库或快照状态不完整时不猜测，继续走仓储的事务校验。
             */
            return@withUserEnvironmentValues ArtifactImportResult(
                artifact = existing,
                revision = unchangedRevision,
                change = com.ttxp.aisync.domain.ArtifactImportChange.NO_CHANGE,
            )
        }
        val storageKey = existing?.storageKey ?: buildStorageKey(ArtifactType.MCP, normalizedName)
        val snapshot = storage.writeArtifactSnapshot(
            namespace = ArtifactNamespace.LOCAL,
            type = ArtifactType.MCP,
            storageKey = storageKey,
            contentHash = canonical.contentHash,
            fileName = "mcp.json",
            content = canonical.bytes,
        )
        try {
            repository.importAndActivate(
                CentralArtifactImportCommand(
                    artifactId = existing?.id,
                    namespace = ArtifactNamespace.LOCAL,
                    type = ArtifactType.MCP,
                    name = name,
                    normalizedName = normalizedName,
                    storageKey = storageKey,
                    contentHash = canonical.contentHash,
                    sourceProjectId = sourceProjectId,
                    sourcePath = sourcePath,
                    storagePath = snapshot.path,
                ),
            )
        } catch (error: Exception) {
            if (snapshot.created) storage.removeSnapshot(snapshot.path)
            throw error
        }
        }
    }

    /**
     * 先写入用户明确选择的 Windows 用户变量并广播变化，再执行中央 Revision 写入。
     *
     * 中央写入或首次广播失败时按原值逆序补偿，并在恢复后再次广播。值只在局部内存与注册表 API
     * 之间传递，不进入命令行、日志或普通异常；补偿也只触及本次确认涉及的变量。任何恢复写入或
     * 恢复广播失败都必须转成明确的人工核对错误，不能吞掉异常后误称现场已经恢复。
     */
    private inline fun <T> withUserEnvironmentValues(
        values: List<McpUserEnvironmentValue>,
        block: () -> T,
    ): T {
        if (values.isEmpty()) return block()
        val previous = linkedMapOf<String, String?>()
        try {
            values.forEach { entry ->
                previous.putIfAbsent(entry.name, userEnvironmentVariableStore.read(entry.name))
                userEnvironmentVariableStore.write(entry.name, entry.revealValue())
            }
            // 注册表修改本身不会刷新 Explorer 等既有进程的环境块；中央写入前先证明广播已经成功。
            userEnvironmentVariableStore.publishChanges()
            return block()
        } catch (error: Exception) {
            if (previous.isEmpty()) throw error
            val compensationFailures = mutableListOf<Throwable>()
            previous.entries.toList().asReversed().forEach { (name, oldValue) ->
                try {
                    if (oldValue == null) userEnvironmentVariableStore.remove(name)
                    else userEnvironmentVariableStore.write(name, oldValue)
                } catch (recoveryError: Exception) {
                    compensationFailures += recoveryError
                }
            }
            try {
                // 即使部分键恢复失败也要广播当前注册表事实，随后再要求用户按变量名人工核对。
                userEnvironmentVariableStore.publishChanges()
            } catch (recoveryError: Exception) {
                compensationFailures += recoveryError
            }
            if (compensationFailures.isNotEmpty()) {
                val affectedNames = previous.keys.joinToString(", ")
                val recoveryRequired = IllegalStateException(
                    "中央 MCP 保存失败，且 Windows 用户环境变量补偿未能完全确认；" +
                        "请人工核对这些变量：$affectedNames。错误信息不包含变量值。",
                    error,
                )
                compensationFailures.forEach(recoveryRequired::addSuppressed)
                throw recoveryRequired
            }
            throw error
        }
    }

    /**
     * 读取并验证一个 MCP Revision 的中央快照。
     *
     * @param revision 仓储返回的不可变 Revision 元数据；其 storagePath 应包含 `mcp.json`。
     * @return 文件存在、可解码且重新编码 Hash 与 Revision 完全一致时返回 Server，否则返回 null。
     * 该方法只读中央快照，不读取用户配置；失败时不抛出正文相关错误，调用方据此放弃等价推断。
     */
    private fun verifiedMcpRevisionServer(revision: ArtifactRevision): McpServerDefinition? = runCatching {
        val canonicalPath = revision.storagePath.resolve("mcp.json")
        if (!Files.isRegularFile(canonicalPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(canonicalPath)) {
            return@runCatching null
        }
        val decoded = mcpCanonicalCodec.decode(Files.readAllBytes(canonicalPath))
        decoded.takeIf { mcpCanonicalCodec.encode(it).contentHash == revision.contentHash }
    }.getOrNull()

    /**
     * 把项目中的单个 Rule 副本导入 local 中央库并激活。
     *
     * 导入前会复核扫描缓存身份和实时文件 Hash，再重新解析源文件，避免旧 UI 引用或并发人工修改被
     * 静默导入。中央快照使用 [RuleCanonicalCodec] 保存公共正文与工具 Overlay，不复制来源绝对路径；
     * `CLAUDE.local.md` 可以归档到中央库，但其 `localOnly` 标记会在后续跨项目订阅规划中强制阻断。
     *
     * @param occurrence 必须来自最近一次 [listRuleOccurrences] 结果。
     * @return 新建、重新激活或无变化的 Revision 结果。
     * @throws IllegalStateException 扫描缓存或实时文件已变化时抛出。
     * @throws java.io.IOException 写中央快照失败时抛出；数据库失败会清理本次孤立快照。
     */
    fun importLocalRule(occurrence: RuleOccurrence): ArtifactImportResult {
        val cached = resolveCurrentArtifactOccurrence(
            projectId = occurrence.projectId,
            type = ArtifactType.RULE,
            path = occurrence.sourcePath,
            checksum = occurrence.sourceChecksum,
        )
        val currentHash = fileHasher.hash(cached.path)
        check(currentHash == cached.checksum) {
            "${cached.projectName} 中的 Rule 已被修改，请先刷新扫描缓存。"
        }
        val refreshedOccurrence = occurrence.copy(
            projectName = cached.projectName,
            name = cached.name,
            tool = cached.tool,
            sourcePath = cached.path,
            sourceChecksum = cached.checksum,
            document = ruleConfigurationParser.parse(cached.tool, cached.path).document.copy(name = cached.name),
        )
        val draft = draftFromRuleOccurrence(refreshedOccurrence)
        return saveImportedRuleDraft(draft, sourceProjectId = cached.projectId)
    }

    /**
     * 把用户级发现中的一个明确 Rule 物理来源导入中央库。
     *
     * 用户目录不是项目，因此本入口不构造项目扫描缓存、项目关系或订阅。导入前通过
     * [validateUserRuleSource] 重新扫描标准用户位置并复核路径、工具和实时指纹，再按来源工具解析
     * 正文并复用项目 Rule 的中央 Revision 归并策略。成功只修改中央工作区、历史 Revision 和 SQLite，
     * 不会写回、移动或删除用户级 Rule。
     *
     * @param source 用户级发现窗口当前选中的物理 Rule 来源。
     * @param userHome 生成该发现快照的规范化用户主目录。
     * @return 新建 Revision、重新激活历史 Revision 或内容无变化的导入结果。
     * @throws IllegalArgumentException 来源类型或工具身份不合法时抛出。
     * @throws IllegalStateException 来源离开标准位置、内容变化或解析失败时抛出。
     */
    fun importUserRule(source: UserConfigurationArtifact, userHome: Path): ArtifactImportResult {
        val current = validateUserRuleSource(source, userHome)
        val sourceTool = current.tools.singleOrNull()
            ?: throw IllegalArgumentException(
                "用户级 Rule 必须对应唯一工具，当前来源为：${current.tools.joinToString { it.displayName }}",
            )
        val expectedHash = requireNotNull(current.contentFingerprint) {
            "用户级 Rule 缺少内容指纹，请重新扫描。"
        }
        val parsed = ruleConfigurationParser.parse(sourceTool, current.path)
        val occurrence = RuleOccurrence(
            projectId = "",
            projectName = "当前用户",
            name = current.name,
            tool = sourceTool,
            sourcePath = current.path,
            sourceChecksum = expectedHash,
            document = parsed.document.copy(name = current.name),
            warnings = parsed.warnings,
        )
        val draft = draftFromRuleOccurrence(occurrence)
        check(fileHasher.hash(current.path) == expectedHash) {
            "用户级 Rule 在导入过程中发生变化，请重新扫描后再导入。"
        }
        return saveImportedRuleDraft(draft, sourceProjectId = null)
    }

    /**
     * 按统一的内容优先、名称次之、历史 Revision 再次之策略保存已验证 Rule 草稿。
     *
     * @param draft 已从项目或用户物理来源重新解析得到的中央草稿。
     * @param sourceProjectId 项目来源的稳定 ID；用户级来源必须传空，避免伪造项目关系。
     * @return 中央 Rule 导入结果；文件与数据库补偿由 [saveManagedRuleInternal] 负责。
     */
    private fun saveImportedRuleDraft(
        draft: ManagedRuleDraft,
        sourceProjectId: String?,
    ): ArtifactImportResult {
        val candidateHash = managedRuleSnapshotCodec.encode(draft).contentHash
        val ruleArtifacts = listLocalArtifacts().filter { it.type == ArtifactType.RULE }
        // 内容精确匹配优先于名称，保证用户修改中央标题后，从其它项目发现的同内容副本仍归到原制品。
        // 若内容未知，再按业务名称关联；同名不同内容会自然创建新的 Revision，而不是重复中央行。
        val existingArtifactId = ruleArtifacts.firstOrNull { artifact ->
            artifact.activeVersionId?.let { activeId ->
                repository.listRevisions(artifact.id).firstOrNull { it.id == activeId }?.contentHash
            } == candidateHash
        }?.id ?: ruleArtifacts.firstOrNull {
            it.normalizedName == normalizeName(draft.title)
        }?.id ?: ruleArtifacts.firstOrNull { artifact ->
            repository.listRevisions(artifact.id).any { it.contentHash == candidateHash }
        }?.id
        return saveManagedRuleInternal(draft.copy(artifactId = existingArtifactId), sourceProjectId = sourceProjectId)
    }

    /**
     * 使用系统文件管理器打开项目发现 Rule 的所在文件夹。
     *
     * 项目 ID、类型、路径和扫描 Hash 会先与最新 SQLite 缓存重新绑定，防止弹窗持有的旧引用被用于
     * 打开另一个现场。该动作只启动文件管理器，不修改项目文件、中央制品或订阅。
     */
    fun openProjectRuleSourceFolder(occurrence: RuleOccurrence): Path {
        val cached = resolveCurrentRuleOccurrence(occurrence)
        verifyCurrentRuleHash(cached, "打开文件夹")
        return localFolderOpener.openFolderFor(cached.sourcePath)
    }

    /**
     * 加载项目发现 Rule 的有界只读正文。
     *
     * 读取前重新验证扫描缓存与实时 Hash；正文必须是无 NUL 的严格 UTF-8，最多返回开头 512 KiB。
     * 超限通过 [RuleSourceFilePreview.truncated] 明示，不会把正文写入数据库或普通日志。
     */
    fun loadProjectRuleSourcePreview(occurrence: RuleOccurrence): RuleSourceFilePreview {
        val current = resolveCurrentRuleOccurrence(occurrence)
        verifyCurrentRuleHash(current, "查看")
        return readRuleSourcePreview(
            ruleName = current.name,
            sourceLabel = "${current.projectName} / ${current.tool.displayName}",
            sourcePath = current.sourcePath,
        )
    }

    /**
     * 对比项目发现中的明确物理 Rule 与关联中央 ACTIVE Revision。
     *
     * 左侧项目文件会复核缓存与实时 Hash，右侧通过稳定中央 ID 重新读取 ACTIVE 内容；名称身份必须
     * 一致，避免旧 UI 把来源与其它中央制品拼接。大于 512 KiB 或非 UTF-8 来源拒绝进入完整对比。
     */
    fun compareProjectRuleWithCentral(
        occurrence: RuleOccurrence,
        centralArtifactId: String,
    ): RuleCentralComparison {
        val current = resolveCurrentRuleOccurrence(occurrence)
        val currentHash = verifyCurrentRuleHash(current, "对比")
        val central = requireActiveRuleForComparison(centralArtifactId)
        require(central.artifact.normalizedName == normalizeName(current.name)) {
            "项目 Rule ${current.name} 与中央制品 ${central.metadata.title} 身份不一致，请刷新制品库。"
        }
        return buildRuleCentralComparison(
            ruleName = current.name,
            sourceLabel = "${current.projectName} / ${current.tool.displayName}",
            sourcePath = current.sourcePath,
            sourceHash = currentHash,
            sourceContent = readCompleteRuleText(current.sourcePath),
            sourceTool = current.tool,
            central = central,
        )
    }

    /**
     * 打开用户级发现 Rule 的所在文件夹。
     *
     * 每次点击都会重新执行用户环境标准位置扫描，并要求名称、工具、路径与扫描指纹完全一致；因此
     * 旧快照、越界路径、链接或并发修改都不会被静默接受。
     */
    fun openUserRuleSourceFolder(source: UserConfigurationArtifact, userHome: Path): Path {
        val current = validateUserRuleSource(source, userHome)
        return localFolderOpener.openFolderFor(current.path)
    }

    /** 加载用户级标准 Rule 文件的严格 UTF-8 有界预览；正文只返回给当前查看窗口。 */
    fun loadUserRuleSourcePreview(source: UserConfigurationArtifact, userHome: Path): RuleSourceFilePreview {
        val current = validateUserRuleSource(source, userHome)
        return readRuleSourcePreview(
            ruleName = current.name,
            sourceLabel = "用户级 / ${current.tools.sortedBy(ToolType::ordinal).joinToString(" / ") { it.displayName }}",
            sourcePath = current.path,
        )
    }

    /**
     * 将用户级标准 Rule 与同名中央 ACTIVE Rule 做完整只读对比。
     *
     * 用户来源通过重新扫描证明身份和实时指纹；中央按规范化名称实时寻找 ACTIVE 内容。该入口不猜测
     * 跨工具同名等价性，只比较用户明确点击的一个物理文件。
     */
    fun compareUserRuleWithCentral(source: UserConfigurationArtifact, userHome: Path): RuleCentralComparison {
        val current = validateUserRuleSource(source, userHome)
        val central = listManagedRules().firstOrNull { item ->
            item.artifact.normalizedName == normalizeName(current.name) && item.activeContent != null
        } ?: error("中央制品库中没有同名 ACTIVE Rule：${current.name}")
        return buildRuleCentralComparison(
            ruleName = current.name,
            sourceLabel = "用户级 / ${current.tools.sortedBy(ToolType::ordinal).joinToString(" / ") { it.displayName }}",
            sourcePath = current.path,
            sourceHash = requireNotNull(current.contentFingerprint) { "用户级 Rule 缺少内容指纹，请重新扫描。" },
            sourceContent = readCompleteRuleText(current.path),
            sourceTool = current.tools.singleOrNull()
                ?: error("用户级 Rule 必须对应唯一工具，当前来源为：${current.tools.joinToString { it.displayName }}"),
            central = central,
        )
    }

    /**
     * 安全移除一个已经由用户级标准位置扫描证明身份的 Rule 文件。
     *
     * 操作前重新扫描并复核路径、工具集合和内容指纹，随后把文件严格原子移动到应用备份目录；不支持
     * `ATOMIC_MOVE` 时直接失败，不降级为复制后删除。移动后再次验证备份 Hash，验证失败会尝试用同样
     * 的原子移动恢复原路径。该方法只处理普通非链接文件，不支持 Cursor 产品设置中的 User Rules。
     *
     * @param source 页面最近一次用户环境快照中的明确物理 Rule，不可为空或自行构造任意路径。
     * @param userHome 本次用户环境扫描所基于的规范化用户主目录。
     * @return 已验证备份文件的绝对路径，可用于操作完成提示和人工恢复。
     * @throws IllegalStateException 来源已变化、不是受支持标准位置、原子移动不可用或写后校验失败。
     */
    fun removeUserRuleSource(source: UserConfigurationArtifact, userHome: Path): Path {
        val current = validateUserRuleSource(source, userHome)
        val sourcePath = current.path.toAbsolutePath().normalize()
        val expectedHash = requireNotNull(current.contentFingerprint) {
            "用户级 Rule 缺少内容指纹，请重新扫描。"
        }
        val operationDirectory = userRuleRemovalBackupsRoot
            .resolve(UUID.randomUUID().toString())
            .toAbsolutePath()
            .normalize()
        val backupPath = operationDirectory.resolve(sourcePath.fileName.toString()).normalize()
        require(backupPath.parent == operationDirectory) { "用户级 Rule 备份路径越界。" }

        Files.createDirectories(operationDirectory)
        try {
            Files.move(sourcePath, backupPath, StandardCopyOption.ATOMIC_MOVE)
            check(!Files.exists(sourcePath, LinkOption.NOFOLLOW_LINKS)) { "用户级 Rule 原路径在移除后仍然存在。" }
            check(
                Files.isRegularFile(backupPath, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(backupPath) &&
                    fileHasher.hash(backupPath) == expectedHash,
            ) { "用户级 Rule 备份校验失败。" }
            return backupPath
        } catch (error: Exception) {
            // 只有备份仍可由预期 Hash 证明且原路径为空时才允许回滚，禁止覆盖并发创建的新文件。
            if (!Files.exists(sourcePath, LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(backupPath, LinkOption.NOFOLLOW_LINKS) &&
                runCatching { fileHasher.hash(backupPath) }.getOrNull() == expectedHash
            ) {
                runCatching { Files.move(backupPath, sourcePath, StandardCopyOption.ATOMIC_MOVE) }
            }
            throw IllegalStateException("移除用户级 Rule 失败；原文件未被非原子删除。", error)
        }
    }

    /** 从最新项目扫描缓存重建 Rule 文档，确保 UI 持有的解析结果不被直接信任。 */
    private fun resolveCurrentRuleOccurrence(occurrence: RuleOccurrence): RuleOccurrence {
        val cached = resolveCurrentArtifactOccurrence(
            occurrence.projectId,
            ArtifactType.RULE,
            occurrence.sourcePath,
            occurrence.sourceChecksum,
        )
        val parsed = ruleConfigurationParser.parse(cached.tool, cached.path)
        return occurrence.copy(
            projectName = cached.projectName,
            name = cached.name,
            tool = cached.tool,
            sourcePath = cached.path,
            sourceChecksum = cached.checksum,
            document = parsed.document.copy(name = cached.name),
            warnings = parsed.warnings,
        )
    }

    /** 复核项目 Rule 实时 Hash，并返回本次已证明的 SHA-256。 */
    private fun verifyCurrentRuleHash(occurrence: RuleOccurrence, action: String): String =
        fileHasher.hash(occurrence.sourcePath).also { currentHash ->
            check(currentHash == occurrence.sourceChecksum) {
                "${occurrence.projectName} 中的 Rule 已被修改，无法$action，请先刷新扫描缓存。"
            }
        }

    /**
     * 通过一次新的标准用户环境扫描验证 Rule 来源，不按任意用户目录路径自行推断合法性。
     * 扫描服务本身拒绝链接并只访问受支持入口，这里再匹配快照身份与指纹以阻断过期引用。
     */
    private fun validateUserRuleSource(source: UserConfigurationArtifact, userHome: Path): UserConfigurationArtifact {
        require(source.type == ArtifactType.RULE) { "只有用户级 Rule 可以通过此入口操作。" }
        val current = UserEnvironmentDiscoveryService(
            userHome = userHome,
            fileHasher = fileHasher,
            mcpConfigurationParser = mcpConfigurationParser,
        ).scan().artifacts.firstOrNull { candidate ->
            candidate.type == ArtifactType.RULE &&
                candidate.name == source.name &&
                candidate.tools == source.tools &&
                candidate.path.toAbsolutePath().normalize() == source.path.toAbsolutePath().normalize()
        } ?: error("用户级 Rule 来源已变化或不再位于受支持的标准位置，请重新扫描。")
        check(current.contentFingerprint == source.contentFingerprint) {
            "用户级 Rule 已被修改，请重新扫描后再操作。"
        }
        return current
    }

    /** 读取 Rule 预览；截断逻辑复用严格 UTF-8 边界回退，绝不插入替换字符。 */
    private fun readRuleSourcePreview(
        ruleName: String,
        sourceLabel: String,
        sourcePath: Path,
    ): RuleSourceFilePreview {
        require(Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(sourcePath)) {
            "Rule 来源不是普通文件：$sourcePath"
        }
        val bytes = Files.newInputStream(sourcePath).use { it.readNBytes(MAX_RULE_SOURCE_PREVIEW_BYTES + 1) }
        val truncated = bytes.size > MAX_RULE_SOURCE_PREVIEW_BYTES
        val retained = if (truncated) bytes.copyOf(MAX_RULE_SOURCE_PREVIEW_BYTES) else bytes
        require(retained.none { it == 0.toByte() }) { "Rule 来源包含二进制内容，无法查看：$sourcePath" }
        val content = if (!truncated) {
            decodeStrictUtf8(retained, sourcePath.toString())
        } else {
            (0..3).firstNotNullOfOrNull { removed ->
                runCatching { decodeStrictUtf8(retained.copyOf(retained.size - removed), sourcePath.toString()) }.getOrNull()
            } ?: throw IllegalArgumentException("$sourcePath 不是有效 UTF-8 文本。")
        }
        return RuleSourceFilePreview(ruleName, sourceLabel, sourcePath, content, truncated)
    }

    /** 完整对比拒绝截断，以免界面把“前缀一致”误报成完整一致。 */
    private fun readCompleteRuleText(sourcePath: Path): String {
        require(Files.size(sourcePath) <= MAX_RULE_SOURCE_PREVIEW_BYTES) {
            "Rule 文件超过 512 KiB，无法进行完整对比，请打开文件夹使用外部工具查看：$sourcePath"
        }
        val bytes = Files.readAllBytes(sourcePath)
        require(bytes.none { it == 0.toByte() }) { "Rule 来源包含二进制内容，无法对比：$sourcePath" }
        return decodeStrictUtf8(bytes, sourcePath.toString())
    }

    /** 按稳定 ID读取可验证的中央 ACTIVE Rule，停用或损坏时拒绝对比。 */
    private fun requireActiveRuleForComparison(artifactId: String): ManagedRuleLibraryItem =
        listManagedRules().firstOrNull { it.artifact.id == artifactId && it.activeContent != null && it.activeContentHash != null }
            ?: error("中央 Rule 当前没有可用的 ACTIVE Revision，请刷新制品库。")

    /** 组合固定“来源 → 中央”方向的双栏正文与逐行差异。 */
    private fun buildRuleCentralComparison(
        ruleName: String,
        sourceLabel: String,
        sourcePath: Path,
        sourceHash: String,
        sourceContent: String,
        sourceTool: ToolType,
        central: ManagedRuleLibraryItem,
    ): RuleCentralComparison {
        val centralContent = centralRuleTargetContent(requireNotNull(central.activeContent), sourceTool)
            ?: error("中央 Rule ${central.metadata.title} 未启用 ${sourceTool.displayName} 目标，无法按该工具对比。")
        return RuleCentralComparison(
            ruleName = ruleName,
            sourceLabel = sourceLabel,
            sourcePath = sourcePath,
            sourceHash = sourceHash,
            sourceContent = sourceContent,
            centralTitle = central.metadata.title,
            centralHash = requireNotNull(central.activeContentHash),
            centralContent = centralContent,
            // 制品库是用户主动打开的专用对比窗口，允许展示全部受安全上限约束的变化行；同步中心
            // 仍使用默认 24 行紧凑摘要，避免计划列表被长 Diff 撑开。
            diff = RuleContentDiffService(contextLines = 3, maxPreviewLines = 600).compare(
                sourceContent.toByteArray(StandardCharsets.UTF_8),
                centralContent.toByteArray(StandardCharsets.UTF_8),
            ),
        )
    }

    /**
     * 把已解析的项目副本转换成新版中央草稿；列表关系判断和真实导入必须复用同一转换规则。
     * Cursor 保留完整 MDC，并默认开放 Cursor、Codex、Claude 三端投影；Codex/Claude 来源作为标准
     * 正文保存。Claude frontmatter 已由解析器拆为公共正文和结构化 paths，禁止把 originalText 再写入
     * 标准正文，否则 Claude 目标渲染时会重复生成 paths。真实发布仍受兼容性与写入安全门控制。
     */
    private fun draftFromRuleOccurrence(occurrence: RuleOccurrence): ManagedRuleDraft =
        if (occurrence.tool == ToolType.CURSOR) {
            ManagedRuleDraft(
                title = occurrence.name,
                kind = ManagedRuleKind.CURSOR_MDC,
                content = occurrence.document.originalText ?: Files.readString(occurrence.sourcePath),
                supportedTools = ToolType.entries.toSet(),
                targetFileStem = RuleTargetPathPolicy.sharedFileStem(occurrence.name),
                sourcePath = occurrence.sourcePath,
                routingSummary = (occurrence.document.overlay as RuleToolOverlay.Cursor).description.orEmpty(),
            )
        } else {
            val claudePaths = (occurrence.document.overlay as? RuleToolOverlay.Claude)?.paths.orEmpty()
            ManagedRuleDraft(
                title = occurrence.name,
                kind = ManagedRuleKind.STANDARD_TEXT,
                // Codex 解析器的 commonBody 等于原文；Claude 则已去除 paths frontmatter。因此这里
                // 统一使用 commonBody，既不会损失 Codex Guidance，也不会把 Claude paths 保存两次。
                content = occurrence.document.commonBody,
                supportedTools = setOf(ToolType.CODEX, ToolType.CLAUDE),
                targetFileStem = RuleTargetPathPolicy.sharedFileStem(occurrence.name),
                claudeSettings = ManagedClaudeSettings(
                    fileName = RuleTargetPathPolicy.relativePath(
                        ToolType.CLAUDE,
                        normalizeName(occurrence.name),
                    ).substringAfterLast('/'),
                    paths = claudePaths,
                ),
                sourcePath = occurrence.sourcePath,
            )
        }

    /**
     * 判断文件选择器来源是否采用 Claude Markdown Rule 协议。
     *
     * @param path 已规范化的绝对 Markdown 文件路径。
     * @return 文件名为 `CLAUDE.md`/`CLAUDE.local.md`，或路径位于任意 `.claude/rules` 目录下时为 true。
     * 本方法只判断路径片段，不读取文件，也不把普通目录中恰好含 `paths` 的 Markdown 猜成 Claude Rule。
     */
    private fun isClaudeMarkdownRuleSource(path: Path): Boolean {
        val fileName = path.fileName.toString()
        if (fileName.equals("CLAUDE.md", ignoreCase = true) ||
            fileName.equals("CLAUDE.local.md", ignoreCase = true)
        ) {
            return true
        }
        val segments = path.map { segment -> segment.toString().lowercase(Locale.ROOT) }
        return segments.indices.any { index ->
            index + 1 < segments.size && segments[index] == ".claude" && segments[index + 1] == "rules"
        }
    }

    /**
     * 返回项目发现来源在对比窗口中代表的原始正文。
     *
     * Cursor 必须保留完整 MDC frontmatter；Codex/Claude 同样优先使用解析器保存的原文。旧扫描记录
     * 没有 [RuleDocument.originalText] 时才读取已登记来源文件，该路径仍来自项目扫描缓存而非 UI。
     */
    private fun ruleOccurrenceSourceContent(occurrence: RuleOccurrence): String =
        occurrence.document.originalText ?: Files.readString(occurrence.sourcePath)

    /**
     * 生成中央 Rule 面向指定工具的真实目标文件文本。
     *
     * @param content 已验证并解码的中央 Revision；其中完整 MDC、统一正文和三端设置保持隔离。
     * @param targetTool 项目物理来源所属工具；必须在 Revision 的启用目标集合中。
     * @return 与同步规划器相同的 UTF-8 目标文本；未启用该工具时返回 `null`，禁止猜测跨工具等价性。
     *
     * Codex 新协议把 [RuleTargetFormatRenderer.renderManagedBlock] 的结果写入独立 Guidance；Cursor 与
     * Claude 使用独立文件渲染。这里刻意不比较 [ManagedRuleContent.content] 或完整 Revision Hash，
     * 因为 Cursor 的 description/globs/alwaysApply 属于 MDC 源码和路由语义，不会原样写入 Codex。
     */
    private fun centralRuleTargetContent(content: ManagedRuleContent, targetTool: ToolType): String? {
        if (targetTool !in content.supportedTools) return null
        val rendered = when (targetTool) {
            ToolType.CODEX -> ruleTargetFormatRenderer.renderManagedBlock(content.document, ToolType.CODEX)
            ToolType.CURSOR, ToolType.CLAUDE -> ruleTargetFormatRenderer.render(content.document, targetTool)
        }
        return String(rendered.bytes, StandardCharsets.UTF_8)
    }

    /**
     * 解析本次需要物化的外部依赖，并在返回目标映射前复核全部来源。
     *
     * 仅引用依赖不进入返回值，因此不会改变中央 Skill 内容；它们仍保留在扫描元数据中供界面解释。
     */
    private fun resolveSkillVendorSources(
        occurrence: SkillOccurrence,
        dependencies: List<SkillExternalDependency>,
    ): Map<String, Path> {
        require(dependencies.size <= SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT) {
            "单个 Skill 最多允许 ${SkillExternalDependencyPolicy.MAX_DEPENDENCY_COUNT} 个外部文件/目录依赖"
        }
        val expectedRootHash = occurrence.metadata[SkillExternalDependencyCodec.SOURCE_ROOT_HASH_METADATA_KEY]
            ?: occurrence.checksum
        validateSkillDependencySources(occurrence, dependencies, expectedRootHash)
        return dependencies
            .filter { dependency -> dependency.inclusionMode == SkillDependencyInclusionMode.VENDOR_INTO_SKILL }
            .associate { dependency ->
                requireNotNull(dependency.targetRelativePath) { "随 Skill 发布的依赖缺少目标路径" } to
                    resolveSkillDependencySource(occurrence, dependency)
            }
    }

    /** 导入开始和 SQLite 提交前共同调用，防止来源在物化过程中发生并发变化。 */
    private fun validateSkillDependencySources(
        occurrence: SkillOccurrence,
        dependencies: List<SkillExternalDependency>,
        expectedRootHash: String,
    ) {
        check(fileHasher.hash(occurrence.path) == expectedRootHash) {
            "${occurrence.projectName} 中的 Skill 根内容已变化，请先刷新扫描缓存。"
        }
        dependencies.forEach { dependency ->
            val source = resolveSkillDependencySource(occurrence, dependency)
            check(fileHasher.hash(source) == dependency.sourceHash) {
                "Skill 外部依赖已变化，请在增强识别中重新确认：${dependency.sourceRelativePath}"
            }
        }
    }

    /**
     * 把缓存中的项目相对路径解析为真实普通文件或目录，并复核记录的来源形态。
     *
     * 路径字符串、规范化路径和 real path 三层校验共同阻止 `..`、绝对路径和 Junction 越出登记项目。
     */
    private fun resolveSkillDependencySource(
        occurrence: SkillOccurrence,
        dependency: SkillExternalDependency,
    ): Path {
        val relativePath = dependency.sourceRelativePath
        val projectRoot = requireNotNull(occurrence.projectRoot) {
            "扫描缓存缺少项目根，无法验证 Skill 外部依赖；请刷新项目后重试"
        }.toAbsolutePath().normalize()
        val normalizedText = relativePath.replace('\\', '/').removePrefix("./")
        require(
            normalizedText.isNotBlank() &&
                !normalizedText.startsWith('/') &&
                !Regex("^[A-Za-z]:").containsMatchIn(normalizedText),
        ) { "Skill 外部依赖必须是项目内相对路径：$relativePath" }
        val segments = normalizedText.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." }) {
            "Skill 外部依赖包含越界或空片段：$relativePath"
        }
        val relative = Path.of(segments.first(), *segments.drop(1).toTypedArray())
        val source = projectRoot.resolve(relative).normalize()
        require(source.startsWith(projectRoot)) { "Skill 外部依赖越出项目根：$relativePath" }
        SkillExternalDependencyPolicy.validateSource(source, dependency.sourceKind, relativePath)
        val sourceReal = source.toRealPath()
        val projectRootReal = projectRoot.toRealPath()
        require(sourceReal.startsWith(projectRootReal)) {
            "Skill 外部依赖通过链接或 Junction 越出项目根：$relativePath"
        }
        val skillRootReal = occurrence.path.toRealPath()
        require(!sourceReal.startsWith(skillRootReal)) {
            "Skill 外部依赖已经位于 Skill 根内：$relativePath"
        }
        require(
            dependency.sourceKind != SkillDependencySourceKind.DIRECTORY ||
                !skillRootReal.startsWith(sourceReal),
        ) {
            "Skill 外部依赖目录不能包含 Skill 根：$relativePath"
        }
        return source
    }

    /**
     * 从最新数据库扫描缓存解析 UI 持有的副本引用。
     *
     * 项目 ID、规范化绝对路径和缓存 Hash 必须同时一致，防止刷新后旧 UI 状态误用于比较或导入。
     */
    private fun resolveCurrentOccurrence(occurrence: SkillOccurrence): SkillOccurrence =
        repository.listSkillOccurrences().firstOrNull {
            it.projectId == occurrence.projectId &&
                it.path.toAbsolutePath().normalize() == occurrence.path.toAbsolutePath().normalize() &&
                it.checksum == occurrence.checksum &&
                it.metadata == occurrence.metadata
        } ?: error("扫描缓存已变化，请先刷新项目后再操作。")

    /** 按项目、类型、规范化路径和 Hash 复核通用扫描缓存引用。 */
    private fun resolveCurrentArtifactOccurrence(
        projectId: String,
        type: ArtifactType,
        path: java.nio.file.Path,
        checksum: String,
    ): ArtifactOccurrence = repository.listArtifactOccurrences(type).firstOrNull {
        it.projectId == projectId &&
            it.path.toAbsolutePath().normalize() == path.toAbsolutePath().normalize() &&
            it.checksum == checksum
    } ?: error("扫描缓存已变化，请先刷新项目后再操作。")

    /**
     * 复核项目 MCP 共享配置仍与最近一次项目扫描缓存完全一致。
     *
     * MCP 的“项目发现”允许实时解析文件来展示最新 Server 语义，但比较、查看和导入必须先证明整份
     * 共享配置没有越过扫描缓存安全边界。使用携带项目身份的专用异常，使 UI 可以在不匹配中文错误
     * 文案的前提下请求用户确认刷新指定项目；本方法只读文件并计算 SHA-256，不更新缓存或写项目。
     *
     * @param cached 从 SQLite 最新扫描缓存重新绑定的 MCP 文件身份，路径和 Hash 均不可为空。
     * @return 当前整份配置文件的 SHA-256；返回即表示它与扫描缓存一致。
     * @throws ProjectScanCacheStaleException 文件内容在最近一次项目扫描后发生变化。
     * @throws java.io.IOException 文件不存在、不可读或 Hash 计算失败；调用方必须保持安全失败。
     */
    private fun verifyCurrentMcpSourceHash(cached: ArtifactOccurrence): String {
        val currentHash = fileHasher.hash(cached.path)
        if (currentHash != cached.checksum) {
            throw ProjectScanCacheStaleException(
                projectId = cached.projectId,
                projectName = cached.projectName,
                message = "${cached.projectName} 中的 MCP 配置已被修改，请先刷新扫描缓存。",
            )
        }
        return currentHash
    }

    /** 生成跨系统稳定的逻辑名称；空白名称没有可用身份，因此直接拒绝。 */
    private fun normalizeName(name: String): String = name.trim().lowercase(Locale.ROOT).also {
        require(it.isNotEmpty()) { "制品名称不能为空" }
    }

    /**
     * 生成可读且抗冲突的文件目录键。
     *
     * 前 48 字符 slug 便于人工定位，后 12 位 SHA-256 用于区分被 slug 规则折叠为同名的 Skill。
     * “slug”是指把任意字符串转成只含字母、数字、短横线的、适合直接当文件夹名使用的短字符串；
     * 例如 Skill 名称包含中文或特殊符号时，单靠 slug 规则可能会让两个不同名称被压缩成同一个
     * 文件夹名，所以额外拼接一段基于原始名称计算的 Hash 前缀，用来消除这种“撞名”风险。
     */
    private fun buildStorageKey(type: ArtifactType, normalizedName: String): String {
        val slug = normalizedName
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { type.name.lowercase(Locale.ROOT) }
            .take(48)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("local/${type.name.lowercase(Locale.ROOT)}/$normalizedName".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(12)
        return "$slug-$digest"
    }

    /** 单个人工目录刷新结果；createdArtifact 用于区分新制品 r1 与既有制品的新 rN。 */
    private data class ManualSkillRefreshOutcome(
        val result: ArtifactImportResult,
        val createdArtifact: Boolean,
    )

    companion object {
        /** 应用内中央 Skill 编辑器只接管协议入口文件；脚本和资源继续交给外部目录编辑。 */
        private const val CENTRAL_SKILL_ENTRY_FILE: String = "SKILL.md"

        /** 编辑器正文上限与项目只读预览保持一致，避免把超大文件常驻 Compose 状态。 */
        private const val MAX_CENTRAL_SKILL_EDITOR_BYTES: Int = 512 * 1024

        /** MCP 共享配置查看上限；与项目文本预览一致，避免把超大文件常驻 Compose 状态。 */
        private const val MAX_MCP_SOURCE_PREVIEW_BYTES: Int = 512 * 1024

        /** Rule 查看与完整对比正文上限，防止超大文件常驻 Compose 窗口状态。 */
        private const val MAX_RULE_SOURCE_PREVIEW_BYTES: Int = 512 * 1024

        /** 自动导入时进入 AGENTS 路由概要的最大字符数，避免入口索引膨胀。 */
        private const val MAX_RULE_ROUTING_SUMMARY_LENGTH: Int = 160

        /** 使用默认用户数据目录和 SQLite 数据库创建服务；构造过程不会扫描项目。 */
        fun createDefault(): CentralArtifactService {
            val database = SqliteDatabase(AppPaths.databasePath())
            return CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(
                    registryRoot = AppPaths.dataDirectory().resolve("registry"),
                    configuredSkillWorkingRoot = AppPaths.skillWorkingDirectory(),
                ),
            )
        }
    }
}

/**
 * 一个已登记项目中相对扫描缓存发生变化的 MCP 配置摘要。
 *
 * @property projectId 项目稳定 ID，确认刷新时必须使用该值调用项目应用服务。
 * @property projectName 仅用于确认框展示，不参与重新定位或授权。
 * @property changedPaths Hash 已变化、已删除或当前无法读取的已知 MCP 配置绝对规范化路径；至少一项。
 * 模型只携带路径和项目身份，不包含配置正文、Literal 或密钥值。
 */
data class McpProjectScanCacheChange(
    val projectId: String,
    val projectName: String,
    val changedPaths: List<Path>,
) {
    init {
        require(projectId.isNotBlank()) { "MCP 缓存变化的项目 ID 不能为空" }
        require(projectName.isNotBlank()) { "MCP 缓存变化的项目名称不能为空" }
        require(changedPaths.isNotEmpty()) { "MCP 缓存变化必须至少包含一个配置路径" }
    }
}

/**
 * 表示项目现场内容已经越过最近一次扫描缓存所证明的 Hash 边界。
 *
 * 该异常只携带刷新所需的稳定项目 ID 和展示名称，不包含 MCP 配置正文、Literal 或密钥值。UI 可据此
 * 弹出“刷新项目并继续”的确认框；刷新仍必须由 [ProjectWorkspaceService.refreshProject] 执行，不能
 * 由制品库页面直接修改 SQLite 缓存或项目文件。
 *
 * @property projectId 需要重新扫描的已登记项目稳定 ID，不可为空。
 * @property projectName 用于确认框展示的项目名称，不作为重新定位项目的身份依据。
 * @param message 面向用户的安全错误摘要，不得包含配置正文或密钥。
 */
class ProjectScanCacheStaleException(
    val projectId: String,
    val projectName: String,
    message: String,
) : IllegalStateException(message)
