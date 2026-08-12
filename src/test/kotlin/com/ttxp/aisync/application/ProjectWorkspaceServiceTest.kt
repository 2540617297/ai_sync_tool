package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.infrastructure.LocalFolderOpener
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteProjectRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 验证工作区应用服务的“先扫描、后登记”规则以及 SQLite 缓存持久化。
 *
 * 所有场景均使用独立临时目录和数据库，确保测试不会读取或修改开发者真实项目与用户数据库。
 */
class ProjectWorkspaceServiceTest {
    /**
     * 场景：工作区包含两个带 Codex Skill 的 Maven 微服务。
     * 预期：两个目录均登记、缓存各自制品，并且重新打开 SQLite 后仍可读取项目与扫描结果。
     */
    @Test
    fun `registers and refreshes multiple projects with persistent cache`() {
        val temp = Files.createTempDirectory("ai-sync-workspace-integration")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            createService(workspace.resolve("order-service"), "order-skill")
            createService(workspace.resolve("stock-service"), "stock-skill")

            val database = SqliteDatabase(temp.resolve("sync.db"))
            val repository = SqliteProjectRepository(database)
            val service = ProjectWorkspaceService(repository)

            val result = service.registerWorkspace(workspace, refreshAfterRegistration = true)

            assertEquals(2, result.projects.size)
            assertEquals(2, result.discoveredDirectoryCount)
            assertEquals(0, result.skippedWithoutArtifactsCount)
            assertEquals(2, result.refreshedCount)
            assertTrue(result.issues.isEmpty())
            assertTrue(service.listProjects().all { it.artifactCount == 1 })

            val firstProject = result.projects.first()
            val cached = service.getCachedScanResult(firstProject.id)
            assertNotNull(cached)
            assertEquals(1, cached.artifacts.size)

            val reloadedRepository = SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db")))
            assertEquals(2, reloadedRepository.listProjects().size)
            assertNotNull(reloadedRepository.getCachedScanResult(firstProject.id))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：三个构建项目中两个分别包含 Skill 和 MCP、一个只有 `pom.xml`；另有一个无构建文件但
     * 包含 `AGENTS.md` 的配置型项目，以及两个分别只有 `.idea`、`.vscode` 的 IDE 空目标目录。
     * 预期：候选数为 6，登记三个有制品项目和两个 IDE 空目标，仅普通空 Maven 项目被跳过。
     */
    @Test
    fun `only registers candidate directories containing managed artifacts`() {
        val temp = Files.createTempDirectory("ai-sync-artifact-filter")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            createService(workspace.resolve("skill-service"), "review-skill")

            val mcpProject = Files.createDirectories(workspace.resolve("mcp-service"))
            Files.writeString(mcpProject.resolve("pom.xml"), "<project />")
            Files.createDirectories(mcpProject.resolve(".cursor"))
            Files.writeString(mcpProject.resolve(".cursor/mcp.json"), "{\"mcpServers\":{}}")

            val emptyProject = Files.createDirectories(workspace.resolve("plain-service"))
            Files.writeString(emptyProject.resolve("pom.xml"), "<project />")

            val configOnlyProject = Files.createDirectories(workspace.resolve("config-only-service"))
            Files.writeString(configOnlyProject.resolve("AGENTS.md"), "# Project rules")
            Files.createDirectories(workspace.resolve("idea-only-service/.idea"))
            Files.createDirectories(workspace.resolve("vscode-only-service/.vscode"))

            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )
            val result = service.registerWorkspace(workspace)

            assertEquals(6, result.discoveredDirectoryCount)
            assertEquals(1, result.skippedWithoutArtifactsCount)
            assertEquals(5, result.projects.size)
            assertEquals(5, result.refreshedCount)
            assertEquals(
                setOf(
                    "skill-service",
                    "mcp-service",
                    "config-only-service",
                    "idea-only-service",
                    "vscode-only-service",
                ),
                service.listProjects().map { it.name }.toSet(),
            )
            assertTrue(result.issues.isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户手动登记一个只有构建文件、没有 AI 配置或 IDE 标志的普通目录。
     * 预期：尊重用户的明确选择，以 0 制品登记并保存空扫描缓存；自动发现规则不参与判断。
     */
    @Test
    fun `manual registration accepts directory without managed artifacts or project markers`() {
        val temp = Files.createTempDirectory("ai-sync-manual-filter")
        try {
            val plainProject = Files.createDirectories(temp.resolve("plain-service"))
            Files.writeString(plainProject.resolve("pom.xml"), "<project />")
            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )

            val registered = service.registerDirectoryAsProject(plainProject)

            assertEquals("plain-service", registered.name)
            assertEquals(ProjectBuildSystem.MAVEN, registered.buildSystem)
            assertEquals(0, registered.artifactCount)
            assertNotNull(registered.lastScannedAt)
            assertEquals(0, service.getCachedScanResult(registered.id)?.artifacts?.size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户手动选择一个只有 `.idea`、尚未初始化任何 AI 配置的项目。
     * 预期：项目以 0 制品登记并保存空扫描缓存，为后续中央 Skill/MCP/Rule 同步提供目标。
     */
    @Test
    fun `manual registration accepts ide project without managed artifacts`() {
        val temp = Files.createTempDirectory("ai-sync-manual-ide-target")
        try {
            val ideProject = Files.createDirectories(temp.resolve("idea-service"))
            Files.createDirectories(ideProject.resolve(".idea"))
            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )

            val registered = service.registerDirectoryAsProject(ideProject)

            assertEquals("idea-service", registered.name)
            assertEquals(0, registered.artifactCount)
            assertNotNull(registered.lastScannedAt)
            assertEquals(0, service.getCachedScanResult(registered.id)?.artifacts?.size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户在“已登记项目”列表右键打开项目目录。
     * 预期：服务从数据库重新解析项目并把规范化根目录交给文件管理器，不修改登记数据。
     */
    @Test
    fun `opens root folder of registered project`() {
        val temp = Files.createTempDirectory("ai-sync-open-project-folder")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("idea-service"))
            Files.createDirectories(projectRoot.resolve(".idea"))
            val openedFolders = mutableListOf<Path>()
            val service = ProjectWorkspaceService(
                repository = SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )
            val registered = service.registerDirectoryAsProject(projectRoot)

            val opened = service.openProjectFolder(registered.id)

            assertEquals(projectRoot.toAbsolutePath().normalize(), opened)
            assertEquals(listOf(projectRoot.toAbsolutePath().normalize()), openedFolders)
            assertEquals(1, service.listProjects().size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户从当前项目的单文件 Rule 详情点击“打开所在文件夹”。
     * 预期：服务复核路径属于项目根后，把文件父目录交给系统文件管理器；项目登记和文件内容保持不变。
     */
    @Test
    fun `opens parent folder for scanned file inside registered project`() {
        val temp = Files.createTempDirectory("ai-sync-open-scanned-path")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("idea-service"))
            Files.createDirectories(projectRoot.resolve(".idea"))
            val ruleFile = projectRoot.resolve("AGENTS.md")
            Files.writeString(ruleFile, "# Project rule")
            val openedFolders = mutableListOf<Path>()
            val service = ProjectWorkspaceService(
                repository = SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )
            val registered = service.registerDirectoryAsProject(projectRoot)

            val opened = service.openScannedPathFolder(registered.id, ruleFile)

            assertEquals(projectRoot.toAbsolutePath().normalize(), opened)
            assertEquals(listOf(projectRoot.toAbsolutePath().normalize()), openedFolders)
            assertEquals("# Project rule", Files.readString(ruleFile))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：调用方提交一个真实存在但位于当前项目根之外的扫描路径。
     * 预期：服务在启动文件管理器前拒绝越界路径，不打开任何目录，也不修改项目登记。
     */
    @Test
    fun `rejects scanned path outside registered project`() {
        val temp = Files.createTempDirectory("ai-sync-reject-scanned-path")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("idea-service"))
            Files.createDirectories(projectRoot.resolve(".idea"))
            val outsideFile = temp.resolve("outside.md")
            Files.writeString(outsideFile, "# Outside")
            val openedFolders = mutableListOf<Path>()
            val service = ProjectWorkspaceService(
                repository = SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
                localFolderOpener = LocalFolderOpener(openedFolders::add),
            )
            val registered = service.registerDirectoryAsProject(projectRoot)

            val error = assertFailsWith<IllegalArgumentException> {
                service.openScannedPathFolder(registered.id, outsideFile)
            }

            assertTrue(error.message.orEmpty().contains("扫描路径超出项目根目录"))
            assertTrue(openedFolders.isEmpty())
            assertEquals(1, service.listProjects().size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目 `AAA/BBB` 最初以自身作为工作区，随后迁移到祖先目录 `AAA`，并尝试迁移到
     * 无关的同级目录 `CCC`。
     * 预期：祖先目录迁移成功且不改变项目根路径；无关目录被拒绝，已保存的工作区保持为 `AAA`。
     */
    @Test
    fun `migrates project only to workspace containing its root path`() {
        val temp = Files.createTempDirectory("ai-sync-migrate-workspace")
        try {
            val containingWorkspace = Files.createDirectories(temp.resolve("AAA"))
            val projectRoot = Files.createDirectories(containingWorkspace.resolve("BBB"))
            val anchorProject = Files.createDirectories(containingWorkspace.resolve("anchor"))
            val unrelatedWorkspace = Files.createDirectories(temp.resolve("CCC"))
            val unrelatedAnchor = Files.createDirectories(unrelatedWorkspace.resolve("anchor"))
            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )
            // 迁移下拉框只允许已有工作区，因此先用另一个项目建立 AAA 工作区节点。
            service.registerDirectoryAsProject(anchorProject, containingWorkspace)
            service.registerDirectoryAsProject(unrelatedAnchor, unrelatedWorkspace)
            val registered = service.registerDirectoryAsProject(projectRoot)

            val migrated = service.migrateProjectWorkspace(registered.id, containingWorkspace)

            assertEquals(projectRoot.toAbsolutePath().normalize(), migrated.rootPath)
            assertEquals(containingWorkspace.toAbsolutePath().normalize(), migrated.workspacePath)
            assertTrue(containingWorkspace.toAbsolutePath().normalize() in service.listRecentDirectories())

            val error = assertFailsWith<IllegalArgumentException> {
                service.migrateProjectWorkspace(registered.id, unrelatedWorkspace)
            }
            assertTrue(error.message.orEmpty().contains("目标工作区必须包含当前项目目录"))
            assertEquals(
                containingWorkspace.toAbsolutePath().normalize(),
                service.listProjects().single { it.id == registered.id }.workspacePath,
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：`AAA` 已是现有工作区，内部另有一个 `nested` 工作区包含两个项目，同时还存在无关的
     * `CCC` 工作区。
     * 预期：单项目和整个 `nested` 节点都只能选择 `AAA`；整体迁移在一次操作中更新两个项目，
     * `CCC` 不会出现在候选中。
     */
    @Test
    fun `lists existing eligible workspaces and migrates a whole workspace atomically`() {
        val temp = Files.createTempDirectory("ai-sync-whole-workspace-migration")
        try {
            val workspaceA = Files.createDirectories(temp.resolve("AAA"))
            val anchorProject = Files.createDirectories(workspaceA.resolve("anchor"))
            val nestedWorkspace = Files.createDirectories(workspaceA.resolve("nested"))
            val nestedProjectOne = Files.createDirectories(nestedWorkspace.resolve("service-one"))
            val nestedProjectTwo = Files.createDirectories(nestedWorkspace.resolve("service-two"))
            val workspaceC = Files.createDirectories(temp.resolve("CCC"))
            val unrelatedProject = Files.createDirectories(workspaceC.resolve("unrelated"))
            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )
            service.registerDirectoryAsProject(anchorProject, workspaceA)
            val firstNested = service.registerDirectoryAsProject(nestedProjectOne, nestedWorkspace)
            service.registerDirectoryAsProject(nestedProjectTwo, nestedWorkspace)
            service.registerDirectoryAsProject(unrelatedProject, workspaceC)

            assertEquals(listOf(workspaceA.toAbsolutePath().normalize()), service.findProjectWorkspaceMigrationTargets(firstNested.id))
            assertEquals(listOf(workspaceA.toAbsolutePath().normalize()), service.findWorkspaceMigrationTargets(nestedWorkspace))

            assertEquals(2, service.migrateWorkspace(nestedWorkspace, workspaceA))
            val migratedProjects = service.listProjects().filter { it.name.startsWith("service-") }
            assertTrue(migratedProjects.all { it.workspacePath == workspaceA.toAbsolutePath().normalize() })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：`AAA` 已是现有工作区，用户随后手动登记 `AAA/manual-service`，并从 `AAA/discovery`
     * 执行自动发现。
     * 预期：服务能识别 `AAA` 为可归集候选；用户确认后，手动项目和自动发现项目均归入 `AAA`，
     * 自动发现自身的候选与制品过滤逻辑保持不变。
     */
    @Test
    fun `detects containing workspace for manual and discovered registrations after confirmation`() {
        val temp = Files.createTempDirectory("ai-sync-registration-workspace-choice")
        try {
            val workspace = Files.createDirectories(temp.resolve("AAA"))
            val anchorProject = Files.createDirectories(workspace.resolve("anchor"))
            val manualProject = Files.createDirectories(workspace.resolve("manual-service"))
            val discoveryRoot = Files.createDirectories(workspace.resolve("discovery"))
            val discoveredProject = discoveryRoot.resolve("discovered-service")
            createService(discoveredProject, "review-skill")
            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )
            service.registerDirectoryAsProject(anchorProject, workspace)

            assertEquals(listOf(workspace.toAbsolutePath().normalize()), service.findContainingWorkspaces(manualProject))
            val manual = service.registerDirectoryAsProject(manualProject, workspace)
            val discovered = service.registerWorkspace(
                workspacePath = discoveryRoot,
                registrationWorkspacePath = workspace,
            )

            assertEquals(workspace.toAbsolutePath().normalize(), manual.workspacePath)
            assertEquals(listOf("discovered-service"), discovered.projects.map(RegisteredProject::name))
            assertTrue(discovered.projects.all { it.workspacePath == workspace.toAbsolutePath().normalize() })
            assertEquals(1, discovered.projects.single().artifactCount)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：工作区中的 TM03 和 tmsv6-tm03-srv 都是独立 IDE/AI 配置项目。
     * 预期：两者分别登记，扫描缓存各自只有一个 Skill，子项目 Skill 不得进入父项目缓存。
     */
    @Test
    fun `registers nested independent projects with isolated artifact caches`() {
        val temp = Files.createTempDirectory("ai-sync-nested-project-registration")
        try {
            val workspace = Files.createDirectories(temp.resolve("workspace"))
            val parent = Files.createDirectories(workspace.resolve("TM03"))
            Files.createDirectories(parent.resolve(".idea"))
            val parentSkill = parent.resolve(".cursor/skills/parent-skill/SKILL.md")
            Files.createDirectories(parentSkill.parent)
            Files.writeString(parentSkill, "# Parent")
            val child = Files.createDirectories(parent.resolve("tmsv6-tm03-srv"))
            Files.createDirectories(child.resolve(".idea"))
            val childSkill = child.resolve(".cursor/skills/child-skill/SKILL.md")
            Files.createDirectories(childSkill.parent)
            Files.writeString(childSkill, "# Child")
            val service = ProjectWorkspaceService(
                SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db"))),
            )

            val result = service.registerWorkspace(workspace)

            assertEquals(setOf("TM03", "tmsv6-tm03-srv"), result.projects.map { it.name }.toSet())
            val registeredByName = service.listProjects().associateBy { it.name }
            val parentCache = service.getCachedScanResult(registeredByName.getValue("TM03").id)
            val childCache = service.getCachedScanResult(registeredByName.getValue("tmsv6-tm03-srv").id)
            assertEquals(listOf("parent-skill"), parentCache?.artifacts?.map { it.name })
            assertEquals(listOf("child-skill"), childCache?.artifacts?.map { it.name })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 创建一个最小 Maven 微服务测试夹具，并在标准 Codex 路径写入单个 Skill。
     *
     * @param root 临时项目根目录，测试结束后由调用方递归清理。
     * @param skillName 同时用作目录名和 frontmatter `name` 的非空名称。
     * 该方法的文件写入副作用仅发生在调用方提供的测试临时目录。
     */
    private fun createService(root: Path, skillName: String) {
        Files.createDirectories(root)
        Files.writeString(root.resolve("pom.xml"), "<project />")
        val skillFile = root.resolve(".agents/skills/$skillName/SKILL.md")
        Files.createDirectories(skillFile.parent)
        Files.writeString(skillFile, "---\nname: $skillName\n---\n# Skill")
    }
}
