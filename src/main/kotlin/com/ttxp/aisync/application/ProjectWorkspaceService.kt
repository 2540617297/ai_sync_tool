package com.ttxp.aisync.application

import com.ttxp.aisync.domain.BatchRefreshResult
import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.ProjectOperationIssue
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import com.ttxp.aisync.domain.WorkspaceRegistrationResult
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.database.ProjectRepository
import com.ttxp.aisync.infrastructure.database.SqliteAiRecognitionRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.absolute
import kotlin.io.path.isDirectory

/**
 * 将持久化的人工确认 AI 制品叠加到一次标准项目扫描。
 *
 * 默认实现保持快照原样，便于不启用 AI 识别的测试或嵌入场景；桌面应用会注入
 * [ProjectAiRecognitionService.overlayLatestConfirmedArtifacts]，保证普通刷新不会丢失非标准目录资产。
 */
fun interface ConfirmedAiArtifactOverlay {
    /** 返回仍满足当前协议和实时 Hash 的完整扫描快照；实现不得写项目文件。 */
    fun apply(projectId: String, scanResult: ProjectScanResult): ProjectScanResult

    companion object {
        /** 不改变扫描结果的默认实现。 */
        val NONE = ConfirmedAiArtifactOverlay { _, scanResult -> scanResult }
    }
}

/**
 * 协调工作区项目发现、制品扫描、项目登记和扫描缓存的应用服务。
 *
 * 面向新人的定位说明：本类是“项目管理”功能背后真正做事的地方，UI（Compose 界面）按钮点击后
 * 最终都会调用这里的方法。之所以要单独抽出一个“服务类”，而不是让界面代码直接操作数据库和文件系统，
 * 是因为：
 * 1. 界面代码应该只关心“怎么显示、怎么响应点击”，不应该掺杂“怎么发现项目、怎么写数据库”这类
 *    与展示无关的业务逻辑，否则界面代码会越写越乱、也无法脱离 UI 框架单独测试。
 * 2. 把业务规则集中在服务层，多个界面（甚至未来的命令行工具）都可以复用同一套逻辑，
 *    保证“发现并扫描”“手动登记”等行为在任何入口下表现一致。
 *
 * [WorkspaceDiscoveryService] 只负责根据 Git/Maven/Gradle 标志找出候选目录；本服务随后调用
 * [ProjectDiscoveryService] 做只读制品扫描。自动工作区发现以“至少发现一个 Skill、MCP、Rule，
 * 或候选是 `.idea/.vscode` IDE 工程或项目级 AI 工具目录”作为登记门槛；用户明确执行手动登记时，
 * 任意有效目录都可作为空同步目标，不再应用自动发现门槛。这两种门槛的差异对应 README 中
 * “发现并扫描”与“手动登记”两种登记方式：前者要保护用户不被无关的普通源码目录刷屏，
 * 后者尊重用户的明确选择，哪怕目录里什么制品都没有也允许登记。
 * 所有数据库写入通过 [ProjectRepository] 完成，服务不会写入或删除真实项目目录。
 *
 * 该类不保存可变共享状态。底层仓储支持并发连接时，可由不同后台任务调用；同一项目的并发刷新
 * 仍应由 UI 层串行化，避免后完成的旧扫描结果覆盖较新的缓存。
 */
class ProjectWorkspaceService(
    private val repository: ProjectRepository,
    private val workspaceDiscoveryService: WorkspaceDiscoveryService = WorkspaceDiscoveryService(),
    private val projectDiscoveryService: ProjectDiscoveryService = ProjectDiscoveryService(),
    private val localFolderOpener: LocalFolderOpener = LocalFolderOpener(),
    private val confirmedAiArtifactOverlay: ConfirmedAiArtifactOverlay = ConfirmedAiArtifactOverlay.NONE,
) {
    /** 项目页目录下拉框最多展示的历史条目数，防止长期使用后菜单无限增长。 */
    private val recentDirectoryLimit = 20

    /**
     * 返回数据库中全部项目登记。
     *
     * @return 按仓储定义顺序排列的不可变快照；数据库为空时返回空列表。
     * @throws java.sql.SQLException 当 SQLite 查询失败时由 JDBC 驱动抛出。
     * 该方法只读数据库，不访问项目目录。
     */
    fun listProjects(): List<RegisteredProject> = repository.listProjects()

    /**
     * 返回最近选择或提交过的目录，供项目页输入框下拉复用。
     *
     * @return 最多 20 条路径，按最近使用倒序；历史中的路径即使暂时不可访问也会返回。
     * @throws java.sql.SQLException SQLite 查询失败时抛出；本方法不访问目录内容。
     */
    fun listRecentDirectories(): List<Path> = repository.listRecentDirectories(recentDirectoryLimit)

    /**
     * 缓存用户刚从系统目录选择器确认的目录。
     *
     * @param path 必须存在且为目录；相对路径会先转成规范化绝对路径。
     * @return 被持久化的规范化绝对路径。
     * @throws IllegalArgumentException 路径不存在或不是目录时抛出。
     * @throws java.sql.SQLException SQLite 写入失败时抛出。该方法不会修改所选目录。
     */
    fun rememberSelectedDirectory(path: Path): Path {
        val normalizedPath = path.absolute().normalize()
        require(normalizedPath.isDirectory()) { "选择路径不是有效目录：$normalizedPath" }
        repository.rememberDirectory(normalizedPath)
        return normalizedPath
    }

    /**
     * 使用系统文件管理器打开一个已登记项目的根目录。
     *
     * @param projectId SQLite 项目主键，必须对应当前登记。
     * @return 实际打开的规范化绝对项目目录。
     * @throws IllegalStateException 项目不存在或当前桌面环境不支持目录打开时抛出。
     * @throws IllegalArgumentException 已登记根目录已经不存在或不是目录时抛出。
     * 方法只读取项目元数据并启动文件管理器，不修改项目目录或数据库。
     */
    fun openProjectFolder(projectId: String): Path {
        val project = repository.findProject(projectId) ?: error("找不到项目：$projectId")
        return localFolderOpener.openFolderFor(project.rootPath)
    }

    /**
     * 使用系统文件管理器打开当前项目扫描结果中的制品或问题所在目录。
     *
     * 该入口供项目页的制品详情和扫描问题详情复用。UI 只能提交当前登记项目 ID 与扫描缓存中的路径；
     * 服务会重新读取项目登记并执行绝对路径归一化，拒绝打开项目根目录之外的路径，避免缓存损坏或
     * 错误调用把“打开位置”扩大到任意文件系统目录。目录型制品直接打开自身，单文件制品或问题文件
     * 由 [LocalFolderOpener] 打开父目录。本方法只启动文件管理器，不修改项目文件或数据库。
     *
     * @param projectId SQLite 项目主键，必须对应当前有效登记。
     * @param scannedPath 扫描结果记录的制品目录或配置文件路径，不可为空且必须位于项目根目录内。
     * @return 实际交给系统文件管理器的规范化绝对目录。
     * @throws IllegalStateException 项目不存在或当前桌面环境不支持打开目录时抛出。
     * @throws IllegalArgumentException 路径越过项目根、路径失效或文件类型不受支持时抛出。
     * @throws java.io.IOException 系统文件管理器启动失败时由基础设施层抛出。
     */
    fun openScannedPathFolder(projectId: String, scannedPath: Path): Path {
        val project = repository.findProject(projectId) ?: error("找不到项目：$projectId")
        val normalizedProjectRoot = project.rootPath.absolute().normalize()
        val normalizedScannedPath = scannedPath.absolute().normalize()
        // 扫描详情只允许导航到当前项目现场。即使 SQLite 缓存被外部修改，也不能借此打开项目外路径。
        require(normalizedScannedPath.startsWith(normalizedProjectRoot)) {
            "扫描路径超出项目根目录：$normalizedScannedPath"
        }
        return localFolderOpener.openFolderFor(normalizedScannedPath)
    }

    /**
     * 修改项目在“已登记项目”树中的来源工作区归属，不移动真实项目目录。
     *
     * @param projectId SQLite 项目主键，必须对应当前登记。
     * @param targetWorkspacePath 目标必须是已有工作区，并且必须等于项目根目录或是项目根目录的祖先。
     * 例如项目 `E:\AAA\BBB` 可迁移到已有的 `E:\AAA`，不能迁移到无关的 `E:\CCC`。
     * @return 更新了 [RegisteredProject.workspacePath] 的项目快照；项目根路径和扫描缓存保持不变。
     * @throws IllegalStateException 项目不存在时抛出。
     * @throws IllegalArgumentException 目标不是有效目录，或目标路径不包含项目根目录时抛出。
     * @throws java.sql.SQLException SQLite 更新失败时抛出。该方法不读写项目内容，不具备文件移动副作用。
     */
    fun migrateProjectWorkspace(projectId: String, targetWorkspacePath: Path): RegisteredProject {
        val project = repository.findProject(projectId) ?: error("找不到项目：$projectId")
        require(targetWorkspacePath.toString().isNotBlank()) { "目标工作区不能为空。" }
        val normalizedWorkspace = targetWorkspacePath.absolute().normalize()
        require(normalizedWorkspace.isDirectory()) { "目标工作区不是有效目录：$normalizedWorkspace" }
        // “迁移工作区”只允许挑选系统里已经存在的工作区，不能凭空输入一个新路径，
        // 这样可以防止用户手写路径时打错字导致误建一个新的工作区节点。
        require(existingWorkspaces().any { samePath(it, normalizedWorkspace) }) {
            "目标不是已有工作区：$normalizedWorkspace"
        }
        val normalizedProjectRoot = project.rootPath.absolute().normalize()
        // Path.startsWith 在这里用来判断“目标目录是否是项目目录本身或者它的祖先目录”，
        // 这是树形结构必须满足的前提：工作区节点在逻辑上要能“装得下”它下面挂的项目。
        require(normalizedProjectRoot.startsWith(normalizedWorkspace)) {
            "目标工作区必须包含当前项目目录：项目为 $normalizedProjectRoot，目标为 $normalizedWorkspace"
        }
        return repository.updateWorkspacePath(projectId, normalizedWorkspace)
    }

    /**
     * 返回单项目可迁入的已有工作区。
     *
     * @param projectId 必须对应当前登记。
     * @return 能包含项目根目录且不同于当前归属的工作区，优先返回路径层级更深的最近祖先；不存在时
     * 返回空列表。该方法只读数据库，不访问文件内容。
     * @throws IllegalStateException 项目不存在时抛出。
     */
    fun findProjectWorkspaceMigrationTargets(projectId: String): List<Path> {
        val project = repository.findProject(projectId) ?: error("找不到项目：$projectId")
        val projectRoot = project.rootPath.absolute().normalize()
        return existingWorkspaces()
            .filter { workspace ->
                projectRoot.startsWith(workspace) && !samePath(workspace, project.workspacePath)
            }
            .sortedByDescending(Path::getNameCount)
    }

    /**
     * 返回整个来源工作区可迁入的已有工作区。
     *
     * @param sourceWorkspacePath 当前树节点路径，必须至少关联一个已登记项目。
     * @return 能同时包含该节点全部项目根目录、且不同于来源节点的已有工作区列表；不存在时为空。
     * @throws IllegalArgumentException 来源节点不存在时抛出。
     */
    fun findWorkspaceMigrationTargets(sourceWorkspacePath: Path): List<Path> {
        val source = sourceWorkspacePath.absolute().normalize()
        val sourceProjects = projectsInWorkspace(source)
        require(sourceProjects.isNotEmpty()) { "找不到需要迁移的工作区：$source" }
        return existingWorkspaces()
            .filter { candidate ->
                !samePath(candidate, source) && sourceProjects.all { project ->
                    project.rootPath.absolute().normalize().startsWith(candidate)
                }
            }
            .sortedByDescending(Path::getNameCount)
    }

    /**
     * 原子迁移一个树节点下的全部项目，不移动真实目录或替换扫描缓存。
     *
     * @param sourceWorkspacePath 当前来源工作区，必须至少包含一个项目。
     * @param targetWorkspacePath 必须是另一个已有工作区，并能包含来源节点的每个项目根目录。
     * @return 成功更新的项目数量。
     * @throws IllegalArgumentException 来源不存在、目标不是已有工作区、目标不包含全部项目或路径无效时抛出。
     */
    fun migrateWorkspace(
        sourceWorkspacePath: Path,
        targetWorkspacePath: Path,
    ): Int {
        val source = sourceWorkspacePath.absolute().normalize()
        val target = targetWorkspacePath.absolute().normalize()
        require(target.isDirectory()) { "目标工作区不是有效目录：$target" }
        val sourceProjects = projectsInWorkspace(source)
        require(sourceProjects.isNotEmpty()) { "找不到需要迁移的工作区：$source" }
        require(existingWorkspaces().any { samePath(it, target) }) { "目标不是已有工作区：$target" }
        require(!samePath(source, target)) { "目标工作区不能与当前工作区相同。" }
        require(sourceProjects.all { it.rootPath.absolute().normalize().startsWith(target) }) {
            "目标工作区必须包含当前工作区内的全部项目：$target"
        }
        return repository.updateProjectsWorkspacePath(sourceProjects.mapTo(mutableSetOf(), RegisteredProject::id), target)
    }

    /**
     * 查找能够包含待登记路径的已有工作区，供 UI 在登记前请求用户确认归集方式。
     *
     * @param targetPath “发现并扫描”的扫描根或“手动登记”的项目根，可为相对路径。
     * @return 严格祖先工作区列表，按离目标最近优先；与目标完全相同的工作区不需要再次确认，因此排除。
     */
    fun findContainingWorkspaces(targetPath: Path): List<Path> {
        val target = targetPath.absolute().normalize()
        return existingWorkspaces()
            .filter { workspace -> target.startsWith(workspace) && !samePath(target, workspace) }
            .sortedByDescending(Path::getNameCount)
    }

    /**
     * 从工作区发现候选目录，先扫描制品，再登记满足条件的项目或空配置目标。
     *
     * @param workspacePath 工作区目录，可为相对路径但必须存在且可读取，不能为 `null`。
     * @param refreshAfterRegistration 为 `true` 时把已经得到的扫描结果写入缓存；为 `false` 时仍会扫描
     * 候选目录以执行登记过滤，但不保存扫描详情，主要供测试或特殊批处理使用。
     * @param registrationWorkspacePath 候选项目在树中的归属工作区，默认等于扫描目录；用户确认归集时
     * 可以传入包含 [workspacePath] 的已有祖先工作区，但不能传入无关目录。
     * @return 候选总数、无制品且非 IDE 的跳过数、成功登记项目和非致命问题的汇总。
     * @throws IllegalArgumentException 当工作区不是有效目录时抛出。
     * @throws java.sql.SQLException 当候选发现之前的必要数据库操作失败时可能抛出；单候选失败通常被
     * 收集到返回值的 `issues` 中，不会阻断其他候选。
     *
     * 副作用仅限项目表和扫描缓存；不会修改工作区中的任何文件。已有但本次未发现制品的登记不会
     * 被自动删除，以保护用户标签和历史关联。
     */
    fun registerWorkspace(
        workspacePath: Path,
        refreshAfterRegistration: Boolean = true,
        registrationWorkspacePath: Path = workspacePath,
    ): WorkspaceRegistrationResult {
        val normalizedWorkspace = workspacePath.absolute().normalize()
        val candidates = workspaceDiscoveryService.discover(normalizedWorkspace)
        val normalizedRegistrationWorkspace = registrationWorkspacePath.absolute().normalize()
        require(normalizedRegistrationWorkspace.isDirectory()) {
            "登记归属工作区不是有效目录：$normalizedRegistrationWorkspace"
        }
        require(normalizedWorkspace.startsWith(normalizedRegistrationWorkspace)) {
            "登记归属工作区必须包含扫描目录：扫描目录为 $normalizedWorkspace，归属为 $normalizedRegistrationWorkspace"
        }
        // 发现规则已完成目录有效性校验；即使没有候选项目，也应保留用户实际使用过的工作区。
        repository.rememberDirectory(normalizedWorkspace)
        val registered = mutableListOf<RegisteredProject>()
        val issues = mutableListOf<ProjectOperationIssue>()
        var skippedWithoutArtifactsCount = 0
        var refreshedCount = 0

        // 依次处理每个候选目录：先扫描判断是否满足登记门槛，再决定是否写入数据库。
        // 使用 forEach + runCatching（而不是让异常直接抛出中断整个循环）是为了保证
        // “一个候选目录扫描失败，不影响其他候选目录继续登记”，最终把每个失败原因
        // 收集进 issues 供 UI 汇总展示。
        candidates.forEach { candidate ->
            runCatching {
                // 必须在 upsert 之前扫描；否则普通 Git/构建目录会短暂甚至永久进入项目表。
                val scanResult = projectDiscoveryService.scan(candidate.rootPath)
                if (scanResult.artifacts.isEmpty() && !candidate.allowsEmptyRegistration) {
                    // 普通空工程仍需过滤；IDE/AI 工具空作用域会继续登记，作为未来同步目标。
                    skippedWithoutArtifactsCount++
                    // return@runCatching 是 Kotlin 的“带标签返回”写法：只结束当前这个
                    // runCatching 代码块（相当于跳过本次候选后续步骤），而不是结束整个方法。
                    return@runCatching
                }

                val project = repository.upsertProject(candidate, normalizedRegistrationWorkspace)
                if (refreshAfterRegistration) {
                    // 复用过滤阶段的扫描快照，避免同一目录连续扫描两次导致结果或耗时不一致。
                    repository.replaceScanResult(project.id, confirmedAiArtifactOverlay.apply(project.id, scanResult))
                    refreshedCount++
                }
                registered += repository.findProject(project.id) ?: project
            }.onFailure { error ->
                issues += candidate.toIssue(error)
            }
        }

        return WorkspaceRegistrationResult(
            projects = registered,
            discoveredDirectoryCount = candidates.size,
            skippedWithoutArtifactsCount = skippedWithoutArtifactsCount,
            refreshedCount = refreshedCount,
            issues = issues,
        )
    }

    /**
     * 将用户明确选择的单个目录作为项目登记，并保存其当前只读扫描快照。
     *
     * @param projectPath 待登记目录，必须存在且为目录，不能为 `null`。
     * @param workspacePath 用于记录树形归属的工作区，默认与项目目录相同；必须是项目目录本身或祖先目录。
     * @param refreshAfterRegistration 是否把本次过滤扫描结果保存为项目缓存。
     * @return 成功登记后的最新项目记录。
     * @throws IllegalArgumentException 路径不存在或不是目录时抛出。目录可以不包含任何制品、构建文件、
     * IDE 标志或 AI 工具配置；此时仍会登记为制品数为 0 的同步目标。
     * @throws java.sql.SQLException 当项目或缓存写入失败时抛出。
     *
     * 该方法只读取项目并写入应用数据库，不修改项目内容。
     */
    fun registerDirectoryAsProject(
        projectPath: Path,
        workspacePath: Path = projectPath,
        refreshAfterRegistration: Boolean = true,
    ): RegisteredProject {
        val normalizedProject = projectPath.absolute().normalize()
        require(normalizedProject.isDirectory()) { "项目路径不是有效目录：$normalizedProject" }
        val normalizedWorkspace = workspacePath.absolute().normalize()
        require(normalizedWorkspace.isDirectory()) { "登记归属工作区不是有效目录：$normalizedWorkspace" }
        require(normalizedProject.startsWith(normalizedWorkspace)) {
            "登记归属工作区必须包含项目目录：项目为 $normalizedProject，归属为 $normalizedWorkspace"
        }
        // 手动登记代表用户已经明确确认目标目录，因此无需复用自动发现的制品/项目标志门槛。
        repository.rememberDirectory(normalizedProject)
        val scanResult = projectDiscoveryService.scan(normalizedProject)

        val candidate = WorkspaceProjectCandidate(
            name = normalizedProject.fileName?.toString() ?: normalizedProject.toString(),
            rootPath = normalizedProject,
            buildSystem = detectBuildSystem(normalizedProject),
            detectionReason = "用户手动登记",
            // 该候选不会进入自动发现过滤，但显式记录为可空有助于模型准确表达登记来源与意图。
            allowsEmptyRegistration = true,
        )
        val registered = repository.upsertProject(candidate, normalizedWorkspace)
        if (refreshAfterRegistration) {
            // 与工作区发现保持一致，使用过滤时的快照，避免重复扫描产生竞态。
            repository.replaceScanResult(registered.id, confirmedAiArtifactOverlay.apply(registered.id, scanResult))
        }
        return repository.findProject(registered.id) ?: registered
    }

    /**
     * 重新扫描一个已经登记的项目并原子替换其缓存。
     *
     * @param projectId SQLite 项目主键，必须对应现有登记。
     * @return 更新了扫描时间、制品数和问题数的项目记录。
     * @throws IllegalStateException 当项目 ID 不存在或刷新后无法读回记录时抛出。
     * @throws IllegalArgumentException 当原项目目录已经不存在时抛出。
     *
     * 刷新结果即使没有制品也会保存，但不会自动删除项目登记。
     */
    fun refreshProject(projectId: String): RegisteredProject {
        val project = repository.findProject(projectId) ?: error("找不到项目：$projectId")
        require(project.rootPath.isDirectory()) { "项目目录不存在：${project.rootPath}" }
        val scanResult = projectDiscoveryService.scan(project.rootPath)
        repository.replaceScanResult(projectId, confirmedAiArtifactOverlay.apply(projectId, scanResult))
        return repository.findProject(projectId) ?: error("刷新后无法读取项目：$projectId")
    }

    /**
     * 顺序刷新全部已登记项目，单项目失败不会阻断后续项目。
     *
     * @return 成功数量及逐项目错误；数据库为空时两个值均为空或 0。
     * 该方法可能读取大量文件，应始终从 IO 调度器调用。
     */
    fun refreshAll(): BatchRefreshResult {
        val issues = mutableListOf<ProjectOperationIssue>()
        var refreshedCount = 0
        // 与 registerWorkspace 中的思路一致：逐个项目刷新，单个项目目录被删除或损坏
        // 只会记为一条 issue，不会导致“全部刷新”整个操作失败、其他项目也刷新不到。
        repository.listProjects().forEach { project ->
            runCatching { refreshProject(project.id) }
                .onSuccess { refreshedCount++ }
                .onFailure { error -> issues += project.toIssue(error) }
        }
        return BatchRefreshResult(refreshedCount, issues)
    }

    /** 返回指定项目最近一次扫描缓存；尚未刷新或项目不存在时返回 `null`。 */
    fun getCachedScanResult(projectId: String): ProjectScanResult? =
        repository.getCachedScanResult(projectId)

    /** 更新项目标签并返回最新记录；标签会由仓储负责去空和去重。 */
    fun updateTags(projectId: String, tags: Set<String>): RegisteredProject =
        repository.updateTags(projectId, tags)

    /**
     * 仅移除应用数据库中的项目登记及其级联缓存，不删除真实项目目录。
     *
     * @param projectId 待移除的项目主键；不存在时为幂等空操作。
     */
    fun removeProject(projectId: String) = repository.removeProject(projectId)

    /**
     * 移除全部项目登记并返回实际移除数量。
     *
     * 该操作会通过数据库外键清理项目标签、扫描缓存、订阅和同步基线，但保留最近目录历史及
     * 中央制品快照；真实工作区和项目目录不会被读取、修改或删除。
     */
    fun removeAllProjects(): Int = repository.removeAllProjects()

    /**
     * 读取全部不同的来源工作区，并按规范化路径大小写不敏感去重。
     * “工作区”在数据库里并没有独立的表，它只是各个项目记录上的 `workspacePath` 字段；
     * 这里通过对所有项目的该字段去重，反推出当前系统里“存在哪些工作区”。
     */
    private fun existingWorkspaces(): List<Path> = repository.listProjects()
        .map { it.workspacePath.absolute().normalize() }
        .distinctBy { it.toString().lowercase(Locale.ROOT) }

    /** 返回严格属于指定工作区树节点的项目，不把嵌套工作区节点的项目误算到父节点。 */
    private fun projectsInWorkspace(workspacePath: Path): List<RegisteredProject> =
        repository.listProjects().filter { project -> samePath(project.workspacePath, workspacePath) }

    /**
     * Windows 路径按大小写不敏感语义比较；规范化同时消除 `.` 等价片段。
     * Windows 文件系统默认大小写不敏感（`E:\AAA` 与 `e:\aaa` 指向同一目录），
     * 但字符串默认比较是大小写敏感的，所以这里统一转成小写再比较，避免出现
     * “同一个目录被误判成两个不同工作区”的 Bug。
     */
    private fun samePath(left: Path, right: Path): Boolean =
        left.absolute().normalize().toString().lowercase(Locale.ROOT) ==
            right.absolute().normalize().toString().lowercase(Locale.ROOT)

    /** 根据项目根目录的标准构建文件推断展示用构建体系，不读取文件内容。 */
    private fun detectBuildSystem(projectPath: Path): ProjectBuildSystem = when {
        java.nio.file.Files.isRegularFile(projectPath.resolve("pom.xml")) -> ProjectBuildSystem.MAVEN
        java.nio.file.Files.isRegularFile(projectPath.resolve("settings.gradle.kts")) ||
            java.nio.file.Files.isRegularFile(projectPath.resolve("settings.gradle")) ||
            java.nio.file.Files.isRegularFile(projectPath.resolve("build.gradle.kts")) ||
            java.nio.file.Files.isRegularFile(projectPath.resolve("build.gradle")) -> ProjectBuildSystem.GRADLE
        else -> ProjectBuildSystem.UNKNOWN
    }

    /** 将已登记项目异常转换成批量操作可继续处理的结构化问题。 */
    private fun RegisteredProject.toIssue(error: Throwable): ProjectOperationIssue = ProjectOperationIssue(
        projectName = name,
        projectPath = rootPath,
        message = error.message ?: "刷新项目时发生未知错误",
    )

    /** 将尚未登记的候选目录异常转换成结构化问题，避免失败目录污染项目表。 */
    private fun WorkspaceProjectCandidate.toIssue(error: Throwable): ProjectOperationIssue = ProjectOperationIssue(
        projectName = name,
        projectPath = rootPath,
        message = error.message ?: "扫描候选项目时发生未知错误",
    )

    /** 创建使用默认用户数据库路径的桌面应用服务实例。 */
    companion object {
        /**
         * 初始化默认 SQLite 数据库并构造服务。
         *
         * @return 使用 `~/.ai-sync-tool/sync.db` 的服务实例。
         * @throws Exception 当目录创建、驱动加载或数据库迁移失败时抛出。
         */
        fun createDefault(): ProjectWorkspaceService {
            val database = SqliteDatabase(AppPaths.databasePath())
            val projectRepository = SqliteProjectRepository(database)
            val recognitionService = ProjectAiRecognitionService(
                projectRepository = projectRepository,
                recognitionRepository = SqliteAiRecognitionRepository(database),
            )
            return ProjectWorkspaceService(
                repository = projectRepository,
                confirmedAiArtifactOverlay = ConfirmedAiArtifactOverlay { projectId, scanResult ->
                    recognitionService.overlayLatestConfirmedArtifacts(projectId, scanResult)
                },
            )
        }
    }
}
