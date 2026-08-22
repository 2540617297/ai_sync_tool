package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationLocation
import com.ttxp.aisync.domain.UserConfigurationLocationState
import com.ttxp.aisync.domain.UserEnvironmentScanResult
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.SkillFrontmatterParser
import com.ttxp.aisync.infrastructure.SkillNamePolicy
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.absolute
import kotlin.time.measureTimedValue

/**
 * 只读发现当前操作系统用户目录中的 Codex、Cursor 与 Claude Code 配置。
 *
 * 与 [ProjectDiscoveryService] 不同，本服务不会从用户主目录递归扫描源码或任意隐藏目录，而是只访问
 * 已知的官方/兼容配置位置。这样既避免把整个主目录当成“虚拟项目”造成高成本扫描，也能明确表达
 * Cursor User Rules 这类只有产品设置、没有独立文件目录的能力。
 *
 * 安全边界：
 * - Skill 与 Rule 可以计算内容指纹，用于判断两级副本是否一致；
 * - MCP 文件可能包含令牌或环境变量明文，只登记 Server 名称、transport、路径与工具等安全摘要，
 *   不计算整个文件 Hash、不保存正文；
 * - 不跟随符号链接，不执行 Skill、Rule 或 MCP 中的任何命令；
 * - 扫描结果只存在于运行期内存，不写 SQLite，也不参与项目同步基线。
 *
 * @param userHome 当前用户主目录；测试可注入临时目录，桌面应用默认读取 `user.home` 系统属性。
 * @param cursorUserRulePluginName 当前启动设置选择的 Cursor 用户级 Rule 插件名；扫描只访问该插件，
 * 不枚举固定父目录下的其它第三方插件或旧配置名称。
 * @param fileHasher Skill 目录与 Rule 文件的安全内容摘要计算器。
 * @param mcpConfigurationParser 将三种工具配置解析为已保护 SecretRef 的统一 Server 模型。
 * @param localFolderOpener 系统文件管理器启动器；只在用户点击“打开目录”时使用。
 */
class UserEnvironmentDiscoveryService(
    userHome: Path = Path.of(requireNotNull(System.getProperty("user.home")) { "无法确定当前用户主目录。" }),
    cursorUserRulePluginName: String = AppPaths.cursorUserRulePluginName(),
    private val fileHasher: FileHasher = FileHasher(),
    private val mcpConfigurationParser: McpConfigurationParser = McpConfigurationParser(),
    private val localFolderOpener: LocalFolderOpener = LocalFolderOpener(),
) {
    /** 构造时固定规范化主目录，避免运行期系统属性变化造成打开路径边界漂移。 */
    private val normalizedUserHome: Path = userHome.absolute().normalize()

    /** 只读发现与同步规划共用同一安全插件身份，避免展示与实际目标分叉。 */
    private val normalizedCursorUserRulePluginName =
        CursorUserRulePluginNamePolicy.normalize(cursorUserRulePluginName)

    /**
     * 扫描所有受支持的用户级位置并返回不可变快照。
     *
     * @return 当前用户配置、位置状态、非致命问题和耗时。不存在的标准目录进入 locations，但不会
     * 形成 issue；单个目录不可读或单个文件 Hash 失败时只记录问题并继续其它工具。
     * @throws IllegalArgumentException 用户主目录不存在或不是普通目录时抛出。
     * 本方法无文件系统和数据库写入副作用，适合从 IO 调度器重复调用。
     */
    fun scan(): UserEnvironmentScanResult {
        require(Files.isDirectory(normalizedUserHome, LinkOption.NOFOLLOW_LINKS)) {
            "当前用户主目录不存在或不是有效目录：$normalizedUserHome"
        }
        val locations = mutableListOf<UserConfigurationLocation>()
        val issues = mutableListOf<ScanIssue>()
        val artifactsByPhysicalPath = linkedMapOf<String, UserConfigurationArtifact>()

        val timedResult = measureTimedValue {
            scanSkillRoot(
                root = normalizedUserHome.resolve(".agents/skills"),
                tools = setOf(ToolType.CODEX, ToolType.CURSOR),
                description = "Agent Skills 共享用户目录；Codex 与 Cursor 均可读取。",
                artifacts = artifactsByPhysicalPath,
                locations = locations,
                issues = issues,
            )
            scanSkillRoot(
                root = normalizedUserHome.resolve(".codex/skills"),
                // 专用目录按其宿主工具归属；即使其它工具可能具备兼容读取能力，也不能据此在
                // 制品库中伪造一份 Cursor 用户级安装，否则中间副本页签和缺失工具判断都会失真。
                tools = setOf(ToolType.CODEX),
                description = "Codex 专用用户 Skill 目录。",
                artifacts = artifactsByPhysicalPath,
                locations = locations,
                issues = issues,
            )
            scanSkillRoot(
                root = normalizedUserHome.resolve(".cursor/skills"),
                tools = setOf(ToolType.CURSOR),
                description = "Cursor 专用用户 Skill 目录。",
                artifacts = artifactsByPhysicalPath,
                locations = locations,
                issues = issues,
            )
            scanSkillRoot(
                root = normalizedUserHome.resolve(".claude/skills"),
                // `.claude/skills` 只证明 Claude 用户级物理来源真实存在；Cursor 若需要同名 Skill，
                // 应由自己的目录或显式用户级补齐结果证明，不能仅凭潜在兼容性提前显示为已存在。
                tools = setOf(ToolType.CLAUDE),
                description = "Claude Code 专用用户 Skill 目录。",
                artifacts = artifactsByPhysicalPath,
                locations = locations,
                issues = issues,
            )
            scanLegacyClaudeCommands(artifactsByPhysicalPath, locations, issues)
            scanRules(artifactsByPhysicalPath, locations, issues)
            scanMcpConfigurations(artifactsByPhysicalPath, locations, issues)
        }

        return UserEnvironmentScanResult(
            userHome = normalizedUserHome,
            artifacts = artifactsByPhysicalPath.values.sortedWith(
                compareBy<UserConfigurationArtifact>({ it.type.ordinal }, { it.name.lowercase(Locale.ROOT) })
                    .thenBy { it.path.toString().lowercase(Locale.ROOT) },
            ),
            locations = locations.sortedWith(
                compareBy<UserConfigurationLocation>({ it.tool.ordinal }, { it.type.ordinal })
                    .thenBy { it.path?.toString()?.lowercase(Locale.ROOT).orEmpty() },
            ),
            issues = issues.toList(),
            durationMillis = timedResult.duration.inWholeMilliseconds,
        )
    }

    /**
     * 用系统文件管理器打开用户级配置所在目录。
     *
     * @param configurationPath 必须位于当前用户主目录内，且是本次 UI 快照中传回的现存文件或目录。
     * @return 实际打开的目录；文件路径会转换为父目录。
     * @throws IllegalArgumentException 路径越过用户主目录、失效、为符号链接或类型不受支持时抛出。
     * 本方法只启动文件管理器，不修改任何配置。
     */
    fun openConfigurationFolder(configurationPath: Path): Path {
        val normalized = configurationPath.absolute().normalize()
        require(normalized.startsWith(normalizedUserHome)) { "用户级配置路径超出当前用户目录：$normalized" }
        require(!Files.isSymbolicLink(normalized)) { "不打开符号链接形式的用户级配置：$normalized" }
        return localFolderOpener.openFolderFor(normalized)
    }

    /**
     * 扫描一个目录型 Skill 根的一层直接子目录。
     *
     * Agent Skills 的一个 Skill 由 `<root>/<name>/SKILL.md` 定义；只枚举一层既符合协议，也避免
     * 深入执行脚本或误把 Skill 内引用资料中的另一个 `SKILL.md` 当成独立用户制品。
     */
    private fun scanSkillRoot(
        root: Path,
        tools: Set<ToolType>,
        description: String,
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        tools.forEach { tool -> locations += location(tool, ArtifactType.SKILL, root, description) }
        if (!isReadableDirectory(root)) return

        runCatching {
            Files.list(root).use { children ->
                children
                    .filter { child ->
                        Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(child)
                    }
                    .forEach { skillDirectory ->
                        val descriptor = skillDirectory.resolve(SKILL_DESCRIPTOR_FILE_NAME)
                        if (!Files.isRegularFile(descriptor, LinkOption.NOFOLLOW_LINKS) ||
                            Files.isSymbolicLink(descriptor)
                        ) {
                            return@forEach
                        }
                        addSkillArtifact(skillDirectory, descriptor, tools, description, artifacts, issues)
                    }
            }
        }.onFailure { error ->
            issues += ScanIssue(root, error.message ?: "无法读取用户 Skill 目录")
        }
    }

    /**
     * 将一个已经命中标准入口的目录转换为用户级 Skill；frontmatter 损坏不阻断目录 Hash 与展示。
     */
    private fun addSkillArtifact(
        skillDirectory: Path,
        descriptor: Path,
        tools: Set<ToolType>,
        description: String,
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        issues: MutableList<ScanIssue>,
    ) {
        val fingerprint = runCatching { fileHasher.hash(skillDirectory) }.getOrElse { error ->
            issues += ScanIssue(skillDirectory, error.message ?: "计算用户 Skill Hash 失败")
            return
        }
        val metadata = runCatching { SkillFrontmatterParser.parse(descriptor) }.getOrElse { error ->
            issues += ScanIssue(descriptor, error.message ?: "解析用户 Skill 的 SKILL.md 失败")
            emptyMap()
        }
        val fallbackName = skillDirectory.fileName.toString()
        val name = runCatching { SkillNamePolicy.resolve(metadata, fallbackName) }.getOrElse { error ->
            // 用户级扫描不能因一个损坏 Skill 阻断其它工具配置；保留目录身份供界面定位，但导入会
            // 再次校验并拒绝非法显式 name，不能把回退结果冒充成已验证的中央身份。
            issues += ScanIssue(descriptor, error.message ?: "用户 Skill name 无效")
            fallbackName
        }
        putMergedArtifact(
            artifacts,
            UserConfigurationArtifact(
                name = name,
                type = ArtifactType.SKILL,
                tools = tools,
                path = skillDirectory.absolute().normalize(),
                contentFingerprint = fingerprint,
                metadata = metadata,
                recognitionReason = description,
            ),
        )
    }

    /** 扫描 Claude Code 仍兼容的 `~/.claude/commands/**/*.md` 单文件命令。 */
    private fun scanLegacyClaudeCommands(
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        val root = normalizedUserHome.resolve(".claude/commands")
        locations += location(
            ToolType.CLAUDE,
            ArtifactType.SKILL,
            root,
            "Claude Code 兼容的旧版用户命令目录；建议逐步迁移为目录型 Skill。",
        )
        scanRegularFiles(
            root = root,
            maxDepth = MAX_NESTED_RULE_DEPTH,
            accepts = { file -> file.fileName.toString().endsWith(MARKDOWN_EXTENSION, ignoreCase = true) },
            onFile = { file ->
                addFingerprintArtifact(
                    name = file.fileName.toString().substringBeforeLast('.'),
                    type = ArtifactType.SKILL,
                    tools = setOf(ToolType.CLAUDE),
                    path = file,
                    reason = "Claude Code 兼容命令 ~/.claude/commands/**/*.md",
                    artifacts = artifacts,
                    issues = issues,
                )
            },
            issues = issues,
        )
    }

    /** 扫描三个工具可由文件系统观察的用户级 Rule/Guidance/执行策略。 */
    private fun scanRules(
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        scanActiveCodexGuidance(artifacts, locations, issues)
        scanRuleDirectory(
            tool = ToolType.CODEX,
            root = normalizedUserHome.resolve(".codex/guidance"),
            extension = MARKDOWN_EXTENSION,
            description = "AI Sync Tool 等客户端维护的 Codex 模块化用户 Guidance；由用户 AGENTS 入口引用后生效。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )
        scanRuleDirectory(
            tool = ToolType.CODEX,
            root = normalizedUserHome.resolve(".codex/rules"),
            extension = CODEX_POLICY_EXTENSION,
            description = "Codex 命令执行策略；它不是项目 Guidance，但仍属于用户级 Rule 能力。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )

        // Cursor User Rules 由产品 Customize 设置维护，官方没有公开稳定的独立文件目录。界面必须
        // 如实展示这一边界，不能猜测内部数据库或把项目 `.cursor/rules` 冒充成用户目录。
        locations += UserConfigurationLocation(
            tool = ToolType.CURSOR,
            type = ArtifactType.RULE,
            path = null,
            state = UserConfigurationLocationState.PRODUCT_SETTINGS_ONLY,
            description = "Cursor User Rules 位于 Customize 产品设置，当前没有可安全扫描的独立目录。",
        )
        // 本地插件是 Cursor 官方插件协议暴露的文件化规则入口，与云端 Customize User Rules 是两套
        // 独立能力。这里只扫描设置选中的应用插件 rules 子目录，不枚举或认领其它插件或旧名称。
        scanRuleDirectory(
            tool = ToolType.CURSOR,
            root = normalizedUserHome.resolve(
                ".cursor/plugins/local/$normalizedCursorUserRulePluginName/rules",
            ),
            extension = CURSOR_RULE_EXTENSION,
            description = "AI Sync Tool 管理的 Cursor 本地插件用户规则；不代表云端 Customize User Rules。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )

        scanExactRule(
            tool = ToolType.CLAUDE,
            path = normalizedUserHome.resolve(".claude/CLAUDE.md"),
            description = "Claude Code 用户级 Guidance。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )
        scanRuleDirectory(
            tool = ToolType.CLAUDE,
            root = normalizedUserHome.resolve(".claude/rules"),
            extension = MARKDOWN_EXTENSION,
            description = "Claude Code 模块化用户规则目录。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )
    }

    /**
     * 按 Codex 同层规则只登记真正生效的用户 Guidance。
     *
     * 两个约定位置都会进入 locations 供用户了解目录结构，但 `AGENTS.override.md` 存在时不会再把
     * `AGENTS.md` 作为第二条有效 Rule 展示，避免项目关系页误报为“两份用户规则同时加载”。
     */
    private fun scanActiveCodexGuidance(
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        val overridePath = normalizedUserHome.resolve(".codex/AGENTS.override.md")
        val fallbackPath = normalizedUserHome.resolve(".codex/AGENTS.md")
        locations += location(
            ToolType.CODEX,
            ArtifactType.RULE,
            overridePath,
            "Codex 用户级 Guidance 覆盖文件；存在时优先于同目录 AGENTS.md。",
        )
        locations += location(
            ToolType.CODEX,
            ArtifactType.RULE,
            fallbackPath,
            "Codex 用户级 Guidance；AGENTS.override.md 不存在时使用。",
        )
        val activePath = when {
            isReadableRegularFile(overridePath) -> overridePath
            isReadableRegularFile(fallbackPath) -> fallbackPath
            else -> null
        } ?: return
        addFingerprintArtifact(
            name = activePath.fileName.toString(),
            type = ArtifactType.RULE,
            tools = setOf(ToolType.CODEX),
            path = activePath,
            reason = if (activePath == overridePath) {
                "Codex 当前生效的用户级 Guidance 覆盖文件。"
            } else {
                "Codex 当前生效的用户级 Guidance。"
            },
            artifacts = artifacts,
            issues = issues,
        )
    }

    /** 登记并按需扫描一个固定 Rule 文件。 */
    private fun scanExactRule(
        tool: ToolType,
        path: Path,
        description: String,
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        locations += location(tool, ArtifactType.RULE, path, description)
        if (!isReadableRegularFile(path)) return
        addFingerprintArtifact(
            name = path.fileName.toString(),
            type = ArtifactType.RULE,
            tools = setOf(tool),
            path = path,
            reason = description,
            artifacts = artifacts,
            issues = issues,
        )
    }

    /** 登记并递归扫描一个受限深度的 Rule 目录。 */
    private fun scanRuleDirectory(
        tool: ToolType,
        root: Path,
        extension: String,
        description: String,
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        locations += location(tool, ArtifactType.RULE, root, description)
        scanRegularFiles(
            root = root,
            maxDepth = MAX_NESTED_RULE_DEPTH,
            accepts = { file -> file.fileName.toString().endsWith(extension, ignoreCase = true) },
            onFile = { file ->
                addFingerprintArtifact(
                    name = file.fileName.toString().substringBeforeLast('.'),
                    type = ArtifactType.RULE,
                    tools = setOf(tool),
                    path = file,
                    reason = description,
                    artifacts = artifacts,
                    issues = issues,
                )
            },
            issues = issues,
        )
    }

    /**
     * 登记三种用户级 MCP 配置。
     *
     * 配置通过统一解析器拆分为 Server 级安全来源，使同名 Server 能在用户列表跨工具聚合。解析器
     * 会保留官方 Header/环境变量的 Literal/显式引用语义；本服务仍只保存名称、transport 和告警
     * 数量，不保存 Server 正文，也不计算整个配置文件 Hash。特别是 `~/.claude.json` 同时承载
     * 用户级和本地项目状态，绝不能把它当作普通可同步制品正文处理。
     */
    private fun scanMcpConfigurations(
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        scanMcpFile(
            tool = ToolType.CODEX,
            path = normalizedUserHome.resolve(".codex/config.toml"),
            description = "Codex 用户配置中的 MCP Server；展示 Server 名称与路径，不计算整文件 Hash。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )
        scanMcpFile(
            tool = ToolType.CURSOR,
            path = normalizedUserHome.resolve(".cursor/mcp.json"),
            description = "Cursor 用户级 MCP 配置；展示 Server 名称与路径，不计算整文件 Hash。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )
        scanMcpFile(
            tool = ToolType.CLAUDE,
            path = normalizedUserHome.resolve(".claude.json"),
            description = "Claude Code 用户/本地作用域混合配置；只识别 MCP 入口，不读取或比较密钥正文。",
            artifacts = artifacts,
            locations = locations,
            issues = issues,
        )
    }

    /**
     * 扫描单个 MCP 文件并按 Server 生成物理来源。
     *
     * 统一解析器只在本次调用内产生 Server 模型；这里只把名称、transport 和告警数量转成 UI 安全
     * 元数据，Literal/Header 正文不会进入扫描快照。同一配置文件可产生多个来源，因此物理去重键
     * 必须包含 Server 逻辑名称。
     */
    private fun scanMcpFile(
        tool: ToolType,
        path: Path,
        description: String,
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        locations: MutableList<UserConfigurationLocation>,
        issues: MutableList<ScanIssue>,
    ) {
        locations += location(tool, ArtifactType.MCP, path, description)
        if (!isReadableRegularFile(path)) return
        val parseResult = runCatching { mcpConfigurationParser.parse(tool, path) }.getOrElse { error ->
            issues += ScanIssue(path, error.message ?: "无法解析用户 MCP 配置")
            return
        }

        parseResult.document.servers.forEach { server ->
            putMergedArtifact(
                artifacts,
                UserConfigurationArtifact(
                    name = server.name,
                    type = ArtifactType.MCP,
                    tools = setOf(tool),
                    path = path.absolute().normalize(),
                    // MCP 文件可能直接包含敏感值；禁止用整个正文 Hash 作为普通 UI 对比证据。
                    contentFingerprint = null,
                    metadata = mapOf(
                        "mcp.transport" to server.transport.name,
                        "mcp.warningCount" to parseResult.warnings.size.toString(),
                        "security.fingerprintOmitted" to "true",
                    ),
                    recognitionReason = "$description Server：${server.name}",
                ),
            )
        }
    }

    /** 为普通 Skill/Rule 文件计算安全指纹并加入结果。 */
    private fun addFingerprintArtifact(
        name: String,
        type: ArtifactType,
        tools: Set<ToolType>,
        path: Path,
        reason: String,
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        issues: MutableList<ScanIssue>,
    ) {
        val fingerprint = runCatching { fileHasher.hash(path) }.getOrElse { error ->
            issues += ScanIssue(path, error.message ?: "计算用户级配置 Hash 失败")
            return
        }
        putMergedArtifact(
            artifacts,
            UserConfigurationArtifact(
                name = name,
                type = type,
                tools = tools,
                path = path.absolute().normalize(),
                contentFingerprint = fingerprint,
                recognitionReason = reason,
            ),
        )
    }

    /**
     * 合并同一物理来源被多个兼容规则命中的工具集合。
     *
     * 当前标准目录定义通常不会重复命中，但保留合并逻辑可以防止 Windows 路径大小写或未来兼容
     * 目录重叠时在用户环境列表显示两条完全相同的物理资源。
     */
    private fun putMergedArtifact(
        artifacts: MutableMap<String, UserConfigurationArtifact>,
        artifact: UserConfigurationArtifact,
    ) {
        /*
         * 一个 MCP 配置文件可包含多个 Server，不能继续只按 path 去重；否则后遍历的 Server 会覆盖
         * 前一个。Skill/Rule 仍以路径为物理身份，MCP 再加入规范化 Server 名称。
         */
        val logicalSuffix = if (artifact.type == ArtifactType.MCP) {
            ":${artifact.name.trim().lowercase(Locale.ROOT)}"
        } else {
            ""
        }
        val key = "${artifact.type}:${artifact.path.toString().lowercase(Locale.ROOT)}$logicalSuffix"
        val existing = artifacts[key]
        artifacts[key] = if (existing == null) {
            artifact
        } else {
            existing.copy(
                tools = existing.tools + artifact.tools,
                recognitionReason = listOf(existing.recognitionReason, artifact.recognitionReason)
                    .distinct()
                    .joinToString("；"),
            )
        }
    }

    /** 在受限深度内枚举普通文件；符号链接目录和文件均不进入回调。 */
    private fun scanRegularFiles(
        root: Path,
        maxDepth: Int,
        accepts: (Path) -> Boolean,
        onFile: (Path) -> Unit,
        issues: MutableList<ScanIssue>,
    ) {
        if (!isReadableDirectory(root)) return
        runCatching {
            Files.walk(root, maxDepth).use { paths ->
                paths
                    .filter { path ->
                        path != root &&
                            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                            !Files.isSymbolicLink(path) &&
                            accepts(path)
                    }
                    .forEach(onFile)
            }
        }.onFailure { error ->
            issues += ScanIssue(root, error.message ?: "无法读取用户级配置目录")
        }
    }

    /** 根据文件/目录是否存在生成稳定 location 状态，不把“尚未创建”误报为错误。 */
    private fun location(
        tool: ToolType,
        type: ArtifactType,
        path: Path,
        description: String,
    ): UserConfigurationLocation {
        val normalized = path.absolute().normalize()
        val present = !Files.isSymbolicLink(normalized) &&
            (Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS) ||
                Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS))
        return UserConfigurationLocation(
            tool = tool,
            type = type,
            path = normalized,
            state = if (present) UserConfigurationLocationState.PRESENT else UserConfigurationLocationState.MISSING,
            description = description,
        )
    }

    /** 目录必须真实存在、可读且不是符号链接才允许枚举。 */
    private fun isReadableDirectory(path: Path): Boolean =
        !Files.isSymbolicLink(path) &&
            Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) &&
            Files.isReadable(path)

    /** 文件必须真实存在、可读且不是符号链接才允许读取或 Hash。 */
    private fun isReadableRegularFile(path: Path): Boolean =
        !Files.isSymbolicLink(path) &&
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
            Files.isReadable(path)

    private companion object {
        /** Agent Skills 标准入口文件名。 */
        const val SKILL_DESCRIPTOR_FILE_NAME = "SKILL.md"

        /** Claude 命令与模块化规则使用的扩展名。 */
        const val MARKDOWN_EXTENSION = ".md"

        /** Cursor 本地插件与项目 Rule 共同采用的 MDC 扩展名。 */
        const val CURSOR_RULE_EXTENSION = ".mdc"

        /** Codex `~/.codex/rules` 命令执行策略扩展名。 */
        const val CODEX_POLICY_EXTENSION = ".rules"

        /** 用户 Rule/旧命令目录的最大遍历深度，限制异常目录对页面加载时间的影响。 */
        const val MAX_NESTED_RULE_DEPTH = 8
    }
}
