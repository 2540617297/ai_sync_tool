package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ProjectBuildSystem
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证工作区候选发现的边界：传统构建项目、IDE 项目、纯 AI 配置项目、嵌套模块和忽略目录。
 *
 * 测试只在独立临时目录创建夹具，不读取用户项目，也不经过项目登记数据库。
 */
class WorkspaceDiscoveryServiceTest {
    /** 测试使用产品默认的 3 层候选查找深度。 */
    private val service = WorkspaceDiscoveryService(maxDepth = 3)

    /**
     * 场景：工作区包含 Maven、Gradle、Git、IntelliJ IDEA、VS Code 项目以及 Maven 内部模块。
     * 预期：发现五个顶层项目，保留构建体系信息，且不把内部 module 和 build 目录登记为候选。
     */
    @Test
    fun `discovers independent services and does not register nested modules`() {
        val workspace = Files.createTempDirectory("ai-sync-workspace-test")
        try {
            write(workspace.resolve("service-a/pom.xml"), "<project />")
            write(workspace.resolve("service-a/module-a/pom.xml"), "<project />")
            write(workspace.resolve("group/service-b/settings.gradle.kts"), "rootProject.name = \"service-b\"")
            Files.createDirectories(workspace.resolve("service-c/.git"))
            Files.createDirectories(workspace.resolve("idea-service/.idea"))
            Files.createDirectories(workspace.resolve("vscode-service/.vscode"))
            write(workspace.resolve("build/ignored-service/pom.xml"), "<project />")

            val projects = service.discover(workspace)

            assertEquals(
                setOf("service-a", "service-b", "service-c", "idea-service", "vscode-service"),
                projects.map { it.name }.toSet(),
            )
            assertEquals(ProjectBuildSystem.MAVEN, projects.single { it.name == "service-a" }.buildSystem)
            assertEquals(ProjectBuildSystem.GRADLE, projects.single { it.name == "service-b" }.buildSystem)
            assertEquals(ProjectBuildSystem.UNKNOWN, projects.single { it.name == "service-c" }.buildSystem)
            assertEquals(ProjectBuildSystem.UNKNOWN, projects.single { it.name == "idea-service" }.buildSystem)
            assertEquals(ProjectBuildSystem.UNKNOWN, projects.single { it.name == "vscode-service" }.buildSystem)
            assertTrue(projects.single { it.name == "idea-service" }.allowsEmptyRegistration)
            assertTrue(projects.single { it.name == "vscode-service" }.allowsEmptyRegistration)
            assertFalse(projects.single { it.name == "service-c" }.allowsEmptyRegistration)
            assertFalse(projects.any { it.name == "module-a" })
            assertTrue(projects.all { it.rootPath.isAbsolute })
        } finally {
            workspace.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：项目没有 Git、pom.xml 或 Gradle 文件，仅包含各工具的标准 AI 配置入口。
     * 预期：两种 Codex Skill 扫描根、Cursor MCP、两种 Codex Rule、Claude Rule 六个目录都成为 UNKNOWN 构建体系候选；
     * 普通空目录不会被发现。
     */
    @Test
    fun `discovers configuration-only projects without build or git markers`() {
        val workspace = Files.createTempDirectory("ai-sync-config-only-workspace")
        try {
            write(workspace.resolve("skill-only/.codex/skills/review/SKILL.md"), "# Review")
            write(workspace.resolve("agents-skill-only/.agents/skills/review/SKILL.md"), "# Review")
            write(workspace.resolve("mcp-only/.cursor/mcp.json"), "{\"mcpServers\":{}}")
            write(workspace.resolve("codex-rule-only/AGENTS.md"), "# Rules")
            write(workspace.resolve("codex-guidance-only/.codex/guidance/review.md"), "# Review")
            write(workspace.resolve("claude-rule-only/.claude/rules/java.md"), "# Claude rules")
            Files.createDirectories(workspace.resolve("plain-directory"))

            val projects = service.discover(workspace)

            assertEquals(
                setOf(
                    "skill-only",
                    "agents-skill-only",
                    "mcp-only",
                    "codex-rule-only",
                    "codex-guidance-only",
                    "claude-rule-only",
                ),
                projects.map { it.name }.toSet(),
            )
            assertTrue(projects.all { it.buildSystem == ProjectBuildSystem.UNKNOWN })
            // AI 工具根目录本身代表独立配置作用域，可作为未来同步的空目标；仅 AGENTS.md 不放宽门槛。
            assertTrue(projects.single { it.name == "skill-only" }.allowsEmptyRegistration)
            assertTrue(projects.single { it.name == "agents-skill-only" }.allowsEmptyRegistration)
            assertTrue(projects.single { it.name == "mcp-only" }.allowsEmptyRegistration)
            assertTrue(projects.single { it.name == "claude-rule-only" }.allowsEmptyRegistration)
            assertTrue(projects.single { it.name == "codex-guidance-only" }.detectionReason.contains("Codex Guidance Rule"))
            assertFalse(projects.single { it.name == "codex-rule-only" }.allowsEmptyRegistration)
            assertFalse(projects.any { it.name == "plain-directory" })
        } finally {
            workspace.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：TM03 本身和其子目录 tmsv6-tm03-srv 都有独立 `.idea/.cursor` 作用域。
     * 预期：父子目录分别成为候选；只有 pom.xml、没有独立根标志的 module 仍归属于父项目。
     */
    @Test
    fun `discovers nested project when both parent and child have independent root markers`() {
        val workspace = Files.createTempDirectory("ai-sync-nested-boundary-workspace")
        try {
            Files.createDirectories(workspace.resolve("TM03/.idea"))
            write(workspace.resolve("TM03/.cursor/skills/parent-skill/SKILL.md"), "# Parent")
            Files.createDirectories(workspace.resolve("TM03/tmsv6-tm03-srv/.idea"))
            write(workspace.resolve("TM03/tmsv6-tm03-srv/.cursor/skills/child-skill/SKILL.md"), "# Child")
            write(workspace.resolve("TM03/plain-module/pom.xml"), "<project />")

            val projects = service.discover(workspace)

            assertEquals(setOf("TM03", "tmsv6-tm03-srv"), projects.map { it.name }.toSet())
            assertFalse(projects.any { it.name == "plain-module" })
            assertTrue(projects.all { it.allowsEmptyRegistration })
        } finally {
            workspace.toFile().deleteRecursively()
        }
    }

    /**
     * 在临时工作区创建文件并自动补齐父目录。
     *
     * @param path 必须位于当前测试临时目录内的目标文件路径。
     * @param content 使用 UTF-8 写入的测试内容，不能为 `null`。
     */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
