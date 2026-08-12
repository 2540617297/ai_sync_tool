package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import com.ttxp.aisync.infrastructure.ScanIgnoreRules
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.absolute
import kotlin.io.path.isDirectory

/**
 * 在用户选择的工作区中发现可能包含 AI 配置的项目根目录。
 *
 * 面向新人的类比：如果 [ProjectDiscoveryService] 是“逐个文件仔细检查的扫描仪”，
 * 那本类更像“先在工作区里快速找出哪些子目录看起来像是一个独立项目”的“侦察兵”——
 * 它只看目录里有没有 `.git`、`pom.xml` 这类“标志物”，判断速度很快，但并不深入读取文件内容。
 * 找到的候选目录之后会交给 [ProjectDiscoveryService] 做真正的只读制品扫描。
 *
 * 候选来源分为两类：传统工程/IDE 标志（Git、Maven、Gradle、IntelliJ IDEA、VS Code）和
 * 受支持工具的项目级配置入口。
 * 本服务只做低成本路径判断，不解析配置内容；[ProjectWorkspaceService] 会随后调用
 * [ProjectDiscoveryService] 完整扫描，并登记至少识别出一个 Skill/MCP/Rule 或具有独立空配置作用域的目录。
 *
 * 这种“先粗筛、再精扫”的两段式设计是为了性能：工作区可能包含几十个微服务目录，
 * 如果对每个子目录都立即做深度制品扫描会非常慢；先用便宜的文件存在性判断筛出候选，
 * 再对候选做完整扫描，可以显著减少不必要的 IO。
 *
 * @property maxDepth 从工作区根开始允许查找候选项目的最大目录层级，根目录为第 0 层。
 * 该类不保存可变状态，调用过程只读文件系统且不跟随符号链接。
 */
class WorkspaceDiscoveryService(
    val maxDepth: Int = DEFAULT_MAX_DEPTH,
) {
    init {
        require(maxDepth >= 0) { "工作区发现层级不能小于 0：$maxDepth" }
    }

    /**
     * 查找工作区中的项目候选目录。
     *
     * @param workspaceRoot 已存在的工作区目录，可使用相对路径，不能为 `null`。
     * @return 按绝对路径排序的候选列表；没有工程/IDE 标志和 AI 配置入口时返回空列表。
     * @throws IllegalArgumentException 当 [workspaceRoot] 不存在或不是目录时抛出。
     * @throws java.io.IOException 当遍历工作区根本身失败时可能抛出；单目录访问限制由 NIO 访问器处理。
     *
     * 发现候选后仍会在深度限制内查找具有独立根标志的嵌套项目；只有 `pom.xml/build.gradle`
     * 的普通模块不会被重复登记。
     */
    fun discover(workspaceRoot: Path): List<WorkspaceProjectCandidate> {
        val normalizedRoot = workspaceRoot.absolute().normalize()
        require(normalizedRoot.isDirectory()) { "工作区路径不是有效目录：$normalizedRoot" }

        // 同样使用 Files.walkFileTree 做深度优先遍历，只重写 preVisitDirectory（不关心具体文件），
        // 因为候选判断只依据目录里是否存在特定文件/子目录，不需要逐个访问普通文件。
        val projects = mutableListOf<WorkspaceProjectCandidate>()
        Files.walkFileTree(normalizedRoot, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                dir: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                if (dir != normalizedRoot &&
                    (Files.isSymbolicLink(dir) || ScanIgnoreRules.shouldIgnoreDirectory(dir))
                ) {
                    return FileVisitResult.SKIP_SUBTREE
                }

                val depth = if (dir == normalizedRoot) 0 else normalizedRoot.relativize(dir).nameCount
                if (depth > maxDepth) return FileVisitResult.SKIP_SUBTREE

                detectProject(dir)?.let { candidate ->
                    // 判断当前目录是否已经落在某个“已识别项目”的内部：Maven/Gradle 多模块工程中，
                    // 子模块目录通常也带有 pom.xml/build.gradle，如果不加区分会把每个子模块都
                    // 当成独立项目重复登记。
                    val isNestedInsideKnownProject = projects.any { known ->
                        dir != known.rootPath && dir.startsWith(known.rootPath)
                    }
                    // Maven/Gradle 普通子模块属于父项目；带 IDE/Git/工具根的目录才建立独立配置边界。
                    if (!isNestedInsideKnownProject || ProjectBoundaryRules.hasIndependentRootMarker(dir)) {
                        projects += candidate
                    }
                }
                return FileVisitResult.CONTINUE
            }
        })

        // 遍历顺序取决于文件系统返回目录项的顺序（不保证稳定），因此统一按路径字符串排序，
        // 让同一个工作区多次发现的结果顺序一致，便于 UI 展示和测试比对。
        return projects.sortedBy { it.rootPath.toString().lowercase() }
    }

    /**
     * 根据传统工程/IDE 标志和 AI 配置入口判断单个目录是否为项目候选。
     *
     * @param directory 当前遍历到的绝对目录，必须位于工作区内。
     * @return 命中任一候选规则时返回候选模型，否则返回 `null`。
     * 此方法只检查固定相对路径是否存在，不读取配置正文；例如 `.codex/config.toml` 是否真的包含 MCP
     * 会由 Codex 适配器在后续完整扫描中确认。
     */
    private fun detectProject(directory: Path): WorkspaceProjectCandidate? {
        // 以下每个 has* 变量都只是“某个固定文件/目录是否存在”的布尔判断，
        // Files.exists/isRegularFile/isDirectory 都只访问文件系统元数据，不会读取文件内容，
        // 所以即使工作区很大，这一步判断的开销也很小。
        val hasGitRoot = Files.exists(directory.resolve(".git"))
        val hasMavenBuild = Files.isRegularFile(directory.resolve("pom.xml"))
        val hasGradleSettings = Files.isRegularFile(directory.resolve("settings.gradle.kts")) ||
            Files.isRegularFile(directory.resolve("settings.gradle"))
        val hasGradleBuild = Files.isRegularFile(directory.resolve("build.gradle.kts")) ||
            Files.isRegularFile(directory.resolve("build.gradle"))
        // IDE 元数据只用于扩大候选范围；后续制品扫描不会读取或执行其中的 IDE 配置。
        val hasIdeaProject = Files.isDirectory(directory.resolve(".idea"))
        val hasVscodeProject = Files.isDirectory(directory.resolve(".vscode"))
        val hasAiToolProject = listOf(".agents", ".codex", ".cursor", ".claude")
            .any { name -> Files.isDirectory(directory.resolve(name)) }
        val aiConfigurationReasons = detectAiConfigurationReasons(directory)

        // 构建体系只是给用户看的“标签”，不会影响是否登记；这里按 Maven 优先于 Gradle 的顺序判断，
        // 因为极少数目录可能同时存在两套构建文件，需要一个确定的展示优先级。
        val buildSystem = when {
            hasMavenBuild -> ProjectBuildSystem.MAVEN
            hasGradleSettings || hasGradleBuild -> ProjectBuildSystem.GRADLE
            hasGitRoot || hasIdeaProject || hasVscodeProject || hasAiToolProject || aiConfigurationReasons.isNotEmpty() ->
                ProjectBuildSystem.UNKNOWN
            else -> return null
        }

        // buildList 是 Kotlin 提供的简写写法，等价于先建一个可变列表、按条件 add 元素，
        // 最后转换成只读列表返回；这里用来拼出“为什么这个目录会被识别为候选”的可读原因列表，
        // 方便调试和未来在 UI 上展示识别依据。
        val reasons = buildList {
            if (hasGitRoot) add("Git 根目录")
            if (hasMavenBuild) add("pom.xml")
            if (hasGradleSettings) add("Gradle settings")
            else if (hasGradleBuild) add("Gradle build")
            if (hasIdeaProject) add("IntelliJ IDEA 项目")
            if (hasVscodeProject) add("VS Code 项目")
            if (hasAiToolProject) add("AI 工具项目目录")
            addAll(aiConfigurationReasons)
        }

        return WorkspaceProjectCandidate(
            name = directory.fileName?.toString() ?: directory.toString(),
            rootPath = directory.toAbsolutePath().normalize(),
            buildSystem = buildSystem,
            detectionReason = reasons.joinToString(" + "),
            // IDE/AI 工具目录都表示独立配置作用域，即使暂时为空也可作为后续同步目标。
            allowsEmptyRegistration = ProjectBoundaryRules.allowsEmptyRegistration(directory),
        )
    }

    /**
     * 收集目录直属的标准 AI 配置入口，用于发现没有 Git 或构建文件的配置型项目。
     *
     * @param directory 待判断项目根目录，不能为 `null`。
     * @return 命中的可读原因列表；返回非空只代表“值得完整扫描”，不保证一定能解析出制品。
     * 固定路径与当前 Codex、Cursor、Claude Code 适配器保持一致，新增工具入口时必须同步更新。
     */
    private fun detectAiConfigurationReasons(directory: Path): List<String> = buildList {
        // 官网和产品设置支持的目录任一存在，都应让配置型项目进入后续精确扫描；
        // 实际同步目标仍只读取设置，不由现场目录反向决定。
        if (
            Files.isDirectory(directory.resolve(".codex/skills")) ||
            Files.isDirectory(directory.resolve(".agents/skills"))
        ) add("Codex Skill")
        if (Files.isRegularFile(directory.resolve("AGENTS.md"))) add("Codex Rule")
        // Guidance 目录是本应用 Codex 模块化 Rule 的标准正文入口；显式记录原因，避免配置型项目
        // 虽因 `.codex` 根目录成为候选，却在界面上只显示含糊的“AI 工具项目目录”。
        if (Files.isDirectory(directory.resolve(".codex/guidance"))) add("Codex Guidance Rule")
        if (Files.isRegularFile(directory.resolve(".codex/config.toml"))) add("Codex 配置")

        if (Files.isDirectory(directory.resolve(".cursor/skills"))) add("Cursor Skill")
        if (Files.isDirectory(directory.resolve(".cursor/rules"))) add("Cursor Rule")
        if (Files.isRegularFile(directory.resolve(".cursor/mcp.json"))) add("Cursor MCP")

        if (Files.isDirectory(directory.resolve(".claude/skills"))) add("Claude Skill")
        if (Files.isDirectory(directory.resolve(".claude/commands"))) add("Claude Command")
        if (Files.isDirectory(directory.resolve(".claude/rules"))) add("Claude Rule")
        if (Files.isRegularFile(directory.resolve("CLAUDE.md")) ||
            Files.isRegularFile(directory.resolve("CLAUDE.local.md"))
        ) {
            add("Claude 项目规则")
        }
        if (Files.isRegularFile(directory.resolve(".mcp.json"))) add("Claude MCP")
    }

    /** 工作区候选查找默认最多进入 3 层，避免遍历大型源码树和依赖目录。 */
    companion object {
        /** 根目录为第 0 层；取值必须大于等于 0。 */
        const val DEFAULT_MAX_DEPTH: Int = 3
    }
}
