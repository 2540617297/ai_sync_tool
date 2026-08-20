package com.ttxp.aisync.application

import com.ttxp.aisync.adapter.ArtifactCandidate
import com.ttxp.aisync.adapter.ClaudeDiscoveryAdapter
import com.ttxp.aisync.adapter.CodexDiscoveryAdapter
import com.ttxp.aisync.adapter.CursorDiscoveryAdapter
import com.ttxp.aisync.adapter.ToolDiscoveryAdapter
import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.RuleConfigurationParser
import com.ttxp.aisync.infrastructure.ScanIgnoreRules
import com.ttxp.aisync.infrastructure.SkillFrontmatterParser
import com.ttxp.aisync.infrastructure.SkillNamePolicy
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.absolute
import kotlin.io.path.isDirectory
import kotlin.time.measureTimedValue

/**
 * 对用户选择的项目或工作区执行只读制品发现。
 *
 * 小白读者可以把本类理解为“扫描仪”：给定一个项目根目录，它会像文件管理器一样逐层打开子目录，
 * 挨个文件判断“这是不是 Codex/Cursor/Claude 认识的 Skill、MCP 或 Rule 配置”，
 * 如果是就记录下来，最终汇总成一份 [ProjectScanResult] 报告返回。
 *
 * 服务通过 [ToolDiscoveryAdapter] 识别 Codex、Cursor、Claude Code 的 Skill、MCP 和 Rule，再使用
 * [FileHasher] 计算稳定的内容摘要。发现阶段限制目录深度以避免误扫大型源码树；发现 Skill 后，
 * Skill 自身的目录 Hash 仍由 [FileHasher] 完整计算，确保深层脚本或参考资料的变化不会漏检。
 *
 * 架构分层说明（面向新人）：本类属于 `application`（应用服务）层，只做“读文件 + 组装结果”，
 * 不包含任何界面代码，也不会主动弹窗或打印日志给用户看。它的调用方通常是同层的
 * [ProjectWorkspaceService]，再往上才是 UI 层（Compose 界面）。这样分层的好处是：扫描逻辑可以
 * 脱离界面单独写单元测试，将来即使换一套 UI 框架，这部分代码也不需要改动。
 *
 * 整个扫描过程严格“只读”：不会创建、修改、删除用户项目目录中的任何文件，符合 README 中
 * “只读项目扫描器”的首版产品定位。
 *
 * @param adapters 参与识别的工具适配器。适配器只能读取文件，不得修改扫描目录。
 * @param fileHasher 文件及目录内容摘要计算器。
 * @param mcpConfigurationParser MCP 结构化解析器；只读取候选配置，不读取环境变量或连接 Server。
 * @param ruleConfigurationParser Rule Overlay 解析器；只读取 Markdown/frontmatter，不执行规则内容。
 * @param maxDiscoveryDepth 从扫描根目录开始允许进入的最大目录层级；根目录记为第 0 层，必须大于等于 0。
 * 当前实现不保存可变共享状态；当传入的适配器和 Hash 计算器线程安全时，本服务可并发调用。
 */
class ProjectDiscoveryService(
    private val adapters: List<ToolDiscoveryAdapter> = listOf(
        CodexDiscoveryAdapter(),
        CursorDiscoveryAdapter(),
        ClaudeDiscoveryAdapter(),
    ),
    private val fileHasher: FileHasher = FileHasher(),
    private val mcpConfigurationParser: McpConfigurationParser = McpConfigurationParser(),
    private val ruleConfigurationParser: RuleConfigurationParser = RuleConfigurationParser(),
    val maxDiscoveryDepth: Int = DEFAULT_MAX_DISCOVERY_DEPTH,
) {
    init {
        // Kotlin 的 `init` 代码块会在构造对象时立即执行，这里用来在对象创建的第一时间校验参数，
        // 避免带着一个非法的层级配置继续运行，等到真正扫描时才报错反而更难排查。
        require(maxDiscoveryDepth >= 0) { "最大扫描层级不能小于 0：$maxDiscoveryDepth" }
    }

    /**
     * 扫描指定目录并返回已发现制品、读取问题、文件数量和耗时。
     *
     * @param projectRoot 扫描根目录，支持相对路径；路径必须存在且是目录，不能为 `null`。
     * @return 本次扫描的只读快照。无法读取单个文件时会写入 `issues`，不会中断其他文件的扫描。
     * @throws IllegalArgumentException 当 [projectRoot] 不是有效目录，或服务配置的最大层级非法时抛出。
     * 本方法不跟随符号链接、不写入目标目录，所有扫描状态均为方法内局部变量。
     */
    fun scan(projectRoot: Path): ProjectScanResult {
        val normalizedRoot = projectRoot.absolute().normalize()
        require(normalizedRoot.isDirectory()) { "扫描路径不是有效目录：$normalizedRoot" }

        // issues 收集扫描过程中遇到的“非致命”问题（比如某个文件读取失败），
        // 采用可变列表是因为下面的文件访问回调（匿名内部类）需要不断往里面追加记录；
        // 方法返回前会通过 toList() 转成不可变列表再交给调用方，防止外部意外修改。
        val issues = mutableListOf<ScanIssue>()
        var scannedFileCount = 0

        // measureTimedValue 是 Kotlin 标准库提供的计时工具：执行传入的代码块并同时记录耗时，
        // 返回值 timedResult 既包含扫描结果 timedResult.value，也包含耗时 timedResult.duration，
        // 省去了自己手动记录开始/结束时间戳再做减法的重复代码。
        val timedResult = measureTimedValue {
            // linkedMapOf 是“保留插入顺序”的 Map；这里用 Map 而不是简单列表，是为了用
            // “工具:类型:制品路径” 拼成的 key 去重——同一个 Skill 目录可能被多个适配器
            // （Codex/Cursor/Claude）各扫到一次，用 putIfAbsent 保证第一次识别到的结果生效，
            // 不会因为重复访问同一路径而产生重复制品。
            val candidates = linkedMapOf<String, ArtifactCandidate>()

            // Files.walkFileTree 是 Java NIO2 提供的“深度优先遍历目录树”标准 API：
            // 每进入一个目录会先回调 preVisitDirectory，之后依次回调每个文件的 visitFile。
            // 通过在 preVisitDirectory 中返回 FileVisitResult.SKIP_SUBTREE，可以让遍历器
            // 直接跳过整个子目录，不再往下递归——这正是本方法限制扫描层级、跳过嵌套项目和
            // 忽略目录（如 .git、node_modules）的核心手段。
            Files.walkFileTree(normalizedRoot, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (dir != normalizedRoot && ProjectBoundaryRules.hasIndependentRootMarker(dir)) {
                        // 嵌套项目拥有自己的工具配置作用域，父项目扫描必须在其根目录处停止。
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    if (dir != normalizedRoot &&
                        (Files.isSymbolicLink(dir) || ScanIgnoreRules.shouldIgnoreDirectory(dir))
                    ) {
                        // 符号链接可能指向扫描根目录之外甚至构成循环引用，跳过可避免死循环或越界读取；
                        // ScanIgnoreRules 里维护了构建产物、缓存、依赖等应始终跳过的目录名单。
                        return FileVisitResult.SKIP_SUBTREE
                    }

                    // nameCount 表示“相对路径中包含几段目录名”，用来把抽象的“深度”换算成具体数字。
                    // 例如根目录本身是第 0 层，microservice/.agents/skills（或 .codex/skills）是第 3 层。
                    val directoryDepth = if (dir == normalizedRoot) {
                        0
                    } else {
                        normalizedRoot.relativize(dir).nameCount
                    }
                    if (directoryDepth > maxDiscoveryDepth) {
                        // 第 4 层目录中的普通文件仍需识别；只有准备进入第 5 层目录时才截断子树。
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (Files.isSymbolicLink(file) || !attrs.isRegularFile || ScanIgnoreRules.shouldIgnoreFile(file)) {
                        return FileVisitResult.CONTINUE
                    }

                    scannedFileCount++
                    // 同一个文件可能同时被多个适配器判断，例如 AGENTS.md 只对 Codex 适配器有意义，
                    // 因此遍历全部适配器逐一尝试识别，而不是遇到第一个匹配就提前退出。
                    adapters.forEach { adapter ->
                        // runCatching 把“可能抛异常的识别逻辑”包装成 Result，避免单个适配器的解析异常
                        // （例如配置文件格式损坏）导致整次扫描直接崩溃；异常会被转换成 issue 记录下来，
                        // 其他文件和其他适配器仍会继续正常处理。
                        runCatching { adapter.recognize(normalizedRoot, file) }
                            .onSuccess { candidate ->
                                if (candidate != null) {
                                    val key = "${candidate.tool}:${candidate.type}:${candidate.artifactPath.normalize()}"
                                    candidates.putIfAbsent(key, candidate)
                                }
                            }
                            .onFailure { error ->
                                issues += ScanIssue(file, error.message ?: "识别配置时发生未知错误")
                            }
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                    // 文件可能因为权限、占用或损坏链接等原因无法访问；这里只记录问题并继续遍历，
                    // 不会因为单个文件失败就中断整个项目的扫描。
                    issues += ScanIssue(file, exc.message ?: "无法读取文件")
                    return FileVisitResult.CONTINUE
                }
            })

            // 把按“工具 + 类型 + 物理路径”去重后的候选逐一转换成领域对象（计算 Hash、解析
            // frontmatter）。这里刻意不再按 Skill 逻辑名称合并：`.agents/skills` 与
            // `.codex/skills` 是项目中可能同时存在、内容也可能漂移的两个物理副本，扫描缓存必须
            // 如实保留，才能供项目详情和制品库对比。中央制品唯一性由中央库按规范化名称负责，
            // 不应在只读发现阶段隐藏任一现场副本。
            candidates.values.mapNotNull { candidate ->
                buildArtifact(candidate, issues)
            }.sortedWith(
                compareBy<DiscoveredArtifact>({ it.type.ordinal }, { it.tool.ordinal }, { it.name.lowercase() })
                    // 同项目同工具同名的双目录副本需要稳定排序，避免依赖文件系统遍历顺序。
                    .thenBy { artifact -> artifact.path.normalize().toString().lowercase() },
            )
        }

        return ProjectScanResult(
            projectRoot = normalizedRoot,
            artifacts = timedResult.value,
            issues = issues.toList(),
            scannedFileCount = scannedFileCount,
            durationMillis = timedResult.duration.inWholeMilliseconds,
        )
    }

    /**
     * 将适配器识别出的候选项转换为统一领域对象。
     *
     * @param candidate 已通过标准路径规则识别的候选制品。
     * @param issues 当前扫描的问题收集器；Hash 或 frontmatter 失败时会追加结构化问题。
     * @return 构建成功的制品；只有无法计算内容 Hash 时返回 `null`，frontmatter 损坏仍保留制品。
     * 该方法只读取候选文件，不执行 Skill 脚本，也不产生文件系统写入。
     */
    private fun buildArtifact(
        candidate: ArtifactCandidate,
        issues: MutableList<ScanIssue>,
    ): DiscoveredArtifact? {
        val checksum = runCatching { fileHasher.hash(candidate.artifactPath) }
            .getOrElse { error ->
                issues += ScanIssue(candidate.artifactPath, error.message ?: "计算 Hash 失败")
                return null
            }

        val metadata = when {
            candidate.type == ArtifactType.SKILL && candidate.descriptorPath != null -> {
                runCatching { SkillFrontmatterParser.parse(candidate.descriptorPath) }
                    .getOrElse { error ->
                        issues += ScanIssue(candidate.descriptorPath, error.message ?: "解析 SKILL.md 失败")
                        emptyMap()
                    }
            }
            candidate.type == ArtifactType.MCP -> parseMcpMetadata(candidate, issues)
            candidate.type == ArtifactType.RULE -> parseRuleMetadata(candidate, issues)
            else -> emptyMap()
        }

        val artifactName = if (candidate.type == ArtifactType.SKILL) {
            runCatching { SkillNamePolicy.resolve(metadata, candidate.name) }.getOrElse { error ->
                // 无效显式 name 不能成为跨项目归并身份；扫描仍保留物理目录供用户定位和修复，中央
                // 导入边界会再次解析并拒绝，避免一次旧缓存绕过协议安全门。
                issues += ScanIssue(candidate.descriptorPath ?: candidate.artifactPath, error.message ?: "Skill name 无效")
                candidate.name
            }
        } else {
            metadata["name"].orEmpty().ifBlank { candidate.name }
        }
        return DiscoveredArtifact(
            name = artifactName,
            type = candidate.type,
            tool = candidate.tool,
            scope = ArtifactScope.PROJECT,
            path = candidate.artifactPath,
            checksum = checksum,
            metadata = metadata,
            recognitionReason = candidate.recognitionReason,
        )
    }

    /**
     * 解析 MCP 候选并生成可安全持久化的摘要元数据。
     *
     * @param candidate 已识别的 Codex/Cursor/Claude MCP 文件候选。
     * @param issues 当前扫描问题集合；语法错误会追加一条脱敏问题，但仍保留原始制品 Hash 供用户定位。
     * @return 只包含 Server 名、数量、传输类型、SecretRef 数量和警告数的字符串 Map；不含任何密钥值。
     * 本方法只读取候选文件，不读取环境变量、不连接 Server，也不修改文件。
     */
    private fun parseMcpMetadata(
        candidate: ArtifactCandidate,
        issues: MutableList<ScanIssue>,
    ): Map<String, String> = runCatching {
        val result = mcpConfigurationParser.parse(candidate.tool, candidate.artifactPath)
        val secretReferenceCount = result.document.servers.sumOf { server ->
            server.environment.values.count { it is com.ttxp.aisync.domain.McpConfigValue.Secret } +
                server.headers.values.count { it is com.ttxp.aisync.domain.McpConfigValue.Secret } +
                if (server.bearerToken != null) 1 else 0
        }
        buildMap {
            put("mcp.serverCount", result.document.servers.size.toString())
            put("mcp.serverNames", result.document.servers.joinToString(",") { it.name })
            put("mcp.transports", result.document.servers.map { it.transport.name }.distinct().sorted().joinToString(","))
            put("mcp.secretRefCount", secretReferenceCount.toString())
            put("mcp.warningCount", result.warnings.size.toString())
            if (result.warnings.isNotEmpty()) put("mcp.warnings", result.warnings.joinToString(" | "))
        }
    }.getOrElse { error ->
        // 解析异常消息已由 McpConfigurationParser 截断且不包含正文；这里只记录文件级问题，
        // 不让单个损坏配置阻断项目中其它 Skill/Rule/MCP 的发现。
        issues += ScanIssue(candidate.artifactPath, error.message ?: "解析 MCP 配置失败")
        emptyMap()
    }

    /**
     * 解析 Rule 候选并生成工具 Overlay 摘要。
     *
     * @param candidate 已识别的 Codex/Cursor/Claude Rule 文件。
     * @param issues 当前扫描问题集合；frontmatter 结构损坏时追加问题并继续其它文件。
     * @return description、glob/path 数量、本地性、未知字段数和警告数等安全元数据，不包含规则正文。
     */
    private fun parseRuleMetadata(
        candidate: ArtifactCandidate,
        issues: MutableList<ScanIssue>,
    ): Map<String, String> = runCatching {
        val result = ruleConfigurationParser.parse(candidate.tool, candidate.artifactPath)
        buildMap {
            put("rule.bodyLength", result.document.commonBody.length.toString())
            put("rule.warningCount", result.warnings.size.toString())
            when (val overlay = result.document.overlay) {
                is com.ttxp.aisync.domain.RuleToolOverlay.Codex -> {
                    put("rule.directoryScope", overlay.directoryScope.toString())
                }
                is com.ttxp.aisync.domain.RuleToolOverlay.Cursor -> {
                    overlay.description?.let { put("rule.description", it) }
                    put("rule.globs", overlay.globs.joinToString(","))
                    put("rule.alwaysApply", overlay.alwaysApply?.toString().orEmpty())
                    put("rule.unknownFieldCount", overlay.unknownFrontmatter.size.toString())
                }
                is com.ttxp.aisync.domain.RuleToolOverlay.Claude -> {
                    put("rule.localOnly", overlay.localOnly.toString())
                    put("rule.paths", overlay.paths.joinToString(","))
                    put("rule.unknownFieldCount", overlay.unknownFrontmatter.size.toString())
                }
            }
            if (result.warnings.isNotEmpty()) put("rule.warnings", result.warnings.joinToString(" | "))
        }
    }.getOrElse { error ->
        issues += ScanIssue(candidate.artifactPath, error.message ?: "解析 Rule 配置失败")
        emptyMap()
    }

    companion object {
        /**
         * 默认发现深度为 4 层目录。
         *
         * 该值可以覆盖“工作区/微服务/.agents/skills/制品目录”（或 `.codex/skills`）这类常见布局，同时避免继续遍历
         * 微服务内部更深的源码、依赖和生成目录。
         */
        const val DEFAULT_MAX_DISCOVERY_DEPTH: Int = 4
    }
}
