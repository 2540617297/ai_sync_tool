package com.ttxp.aisync.ui.projects

import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.RegisteredProject
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证项目页按来源工作区构建稳定的两级树，避免同一批项目散落在扁平列表中。 */
class ProjectTreeGroupingTest {
    /**
     * 场景：用户连续点击“当前用户环境”或普通工作区根节点的任意行内位置。
     * 预期：两类一级节点复用同一状态转换，第一次折叠子节点，第二次重新展开；转换不修改项目登记。
     */
    @Test
    fun `toggles every project tree root with the same transition`() {
        val collapsed = toggleProjectTreeNodeExpanded(true)
        val expandedAgain = toggleProjectTreeNodeExpanded(collapsed)

        assertEquals(false, collapsed)
        assertEquals(true, expandedAgain)
    }

    /**
     * 场景：三个项目分别来自两个工作区，且同一工作区的输入顺序与名称排序相反。
     * 预期：输出两个工作区节点；同源项目处于同一节点，并按项目名稳定排序。
     */
    @Test
    fun `groups projects by normalized workspace path`() {
        val workspaceA = Path.of("D:/workspace-a")
        val workspaceB = Path.of("D:/workspace-b")
        val projects = listOf(
            project("2", "stock-service", workspaceA.resolve("stock-service"), workspaceA),
            project("3", "billing-service", workspaceB.resolve("billing-service"), workspaceB),
            project("1", "order-service", workspaceA.resolve("order-service"), workspaceA.resolve(".")),
        )

        val groups = groupProjectsByWorkspace(projects)

        assertEquals(2, groups.size)
        assertEquals(listOf("order-service", "stock-service"), groups[0].projects.map(RegisteredProject::name))
        assertEquals(listOf("billing-service"), groups[1].projects.map(RegisteredProject::name))
    }

    /**
     * 场景：A05 仍为当前高亮项，但用户直接右键 A06。
     * 预期：菜单打开回调观察到的选中 ID 已经是 A06，避免菜单目标与高亮项目不一致。
     */
    @Test
    fun `right click selects target project before opening context menu`() {
        val target = project("A06", "A06", Path.of("D:/workspace/A06"), Path.of("D:/workspace"))
        var selectedProjectId = "A05"
        var selectionObservedWhenMenuOpened: String? = null

        selectProjectBeforeOpeningContextMenu(
            project = target,
            onProjectSelected = { selectedProjectId = it.id },
            openMenu = { selectionObservedWhenMenuOpened = selectedProjectId },
        )

        assertEquals("A06", selectedProjectId)
        assertEquals("A06", selectionObservedWhenMenuOpened)
    }

    /**
     * 场景：树中有两个工作区，查询先命中一个项目名称，再命中工作区显示名称。
     * 预期：项目命中时只保留匹配项目及其父工作区；工作区命中时保留该工作区全部子项目。
     */
    @Test
    fun `filters tree by workspace and project names while preserving hierarchy`() {
        val workspaceA = Path.of("D:/WMS-workspace")
        val workspaceB = Path.of("D:/TMS-workspace")
        val groups = groupProjectsByWorkspace(
            listOf(
                project("1", "order-service", workspaceA.resolve("order-service"), workspaceA),
                project("2", "stock-service", workspaceA.resolve("stock-service"), workspaceA),
                project("3", "route-service", workspaceB.resolve("route-service"), workspaceB),
            ),
        )

        val projectMatches = filterProjectTree(groups, "stock")
        val workspaceMatches = filterProjectTree(groups, "wms-WORKSPACE")

        assertEquals(1, projectMatches.size)
        assertEquals(listOf("stock-service"), projectMatches.single().projects.map(RegisteredProject::name))
        assertEquals(1, workspaceMatches.size)
        assertEquals(
            listOf("order-service", "stock-service"),
            workspaceMatches.single().projects.map(RegisteredProject::name),
        )
        assertEquals("WMS-workspace", workspaceDisplayName(workspaceMatches.single().workspacePath))
    }

    /**
     * 创建无需访问真实文件系统的项目快照。
     *
     * @param id 测试项目唯一 ID，非空。
     * @param name 用于断言树内排序的显示名称，非空。
     * @param rootPath 项目根路径，只参与分组结果展示，不要求实际存在。
     * @param workspacePath 来源工作区路径，规范化后决定一级树节点。
     * @return 制品数和问题数均为 0、未扫描过的项目快照；无文件或数据库副作用。
     */
    private fun project(
        id: String,
        name: String,
        rootPath: Path,
        workspacePath: Path,
    ): RegisteredProject = RegisteredProject(
        id = id,
        name = name,
        rootPath = rootPath,
        workspacePath = workspacePath,
        buildSystem = ProjectBuildSystem.UNKNOWN,
        tags = emptySet(),
        lastScannedAt = null,
        artifactCount = 0,
        issueCount = 0,
    )
}
