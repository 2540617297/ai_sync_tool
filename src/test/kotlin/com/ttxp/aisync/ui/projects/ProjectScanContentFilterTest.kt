package com.ttxp.aisync.ui.projects

import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import androidx.compose.ui.unit.dp
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证项目页只筛选当前项目扫描缓存，并保证数量与实际可点击明细行一致。
 *
 * 测试使用纯内存领域对象，不访问文件系统、SQLite 或 Compose 运行时，因此可以稳定覆盖页面展示策略，
 * 同时避免把制品库的跨项目聚合语义误引入项目页。
 */
class ProjectScanContentFilterTest {
    /**
     * 场景：正常项目没有扫描问题，以及另一个项目存在一个非致命解析问题。
     * 预期：零问题时不占用筛选栏空间；出现问题时恢复专用入口，诊断能力没有被删除。
     */
    @Test
    fun `shows issue filter only when scan issues exist`() {
        assertEquals(
            listOf(
                ProjectScanContentFilter.ALL,
                ProjectScanContentFilter.SKILL,
                ProjectScanContentFilter.MCP,
                ProjectScanContentFilter.RULE,
            ),
            visibleProjectContentFilters(0),
        )
        assertTrue(ProjectScanContentFilter.ISSUES in visibleProjectContentFilters(1))
    }

    /**
     * 场景：当前项目包含两个 Skill、一个 MCP、一个 Rule 和一个扫描问题。
     * 预期：“全部”计入制品与问题，其它分类只统计自身类型，所有数字都等于下方可见行数。
     */
    @Test
    fun `counts artifacts and issues for current project filters`() {
        val result = scanResult()

        assertEquals(5, result.itemCount(ProjectScanContentFilter.ALL))
        assertEquals(2, result.itemCount(ProjectScanContentFilter.SKILL))
        assertEquals(1, result.itemCount(ProjectScanContentFilter.MCP))
        assertEquals(1, result.itemCount(ProjectScanContentFilter.RULE))
        assertEquals(1, result.itemCount(ProjectScanContentFilter.ISSUES))
    }

    /**
     * 场景：依次选择 Skill、MCP、Rule 和问题分类。
     * 预期：制品分类保持扫描顺序且不混入问题；问题分类不混入任何制品；原始扫描缓存保持不变。
     */
    @Test
    fun `filters current project entries without mutating scan cache`() {
        val result = scanResult()
        val originalArtifacts = result.artifacts.toList()

        assertEquals(
            listOf("review-skill", "sql-skill"),
            result.artifactsFor(ProjectScanContentFilter.SKILL).map(DiscoveredArtifact::name),
        )
        assertEquals(
            listOf("flux-db"),
            result.artifactsFor(ProjectScanContentFilter.MCP).map(DiscoveredArtifact::name),
        )
        assertEquals(
            listOf("java-standard"),
            result.artifactsFor(ProjectScanContentFilter.RULE).map(DiscoveredArtifact::name),
        )
        assertTrue(result.artifactsFor(ProjectScanContentFilter.ISSUES).isEmpty())
        assertEquals(listOf("frontmatter 解析失败"), result.issuesFor(ProjectScanContentFilter.ISSUES).map(ScanIssue::message))
        assertTrue(result.issuesFor(ProjectScanContentFilter.SKILL).isEmpty())
        assertEquals(originalArtifacts, result.artifacts)
    }

    /**
     * 场景：右侧项目现场首次获得 800dp 可用宽度。
     * 预期：四个初始数据列完整使用扣除 28dp 行末操作区后的空间，名称列最大；用户拖动后的实际
     * 列宽由共享表格状态维护，不影响这里验证的首次比例分配策略。
     */
    @Test
    fun `table columns consume the available project detail width`() {
        val availableWidth = 800.dp

        val columns = calculateArtifactTableColumns(availableWidth)
        val dataWidth = columns.name + columns.type + columns.tool + columns.scope

        assertEquals(772f, dataWidth.value, absoluteTolerance = 0.001f)
        assertTrue(columns.name > columns.scope)
        assertTrue(columns.scope > columns.tool)
        assertTrue(columns.tool > columns.type)
    }

    /**
     * 构造包含三种制品和一个问题的当前项目扫描缓存。
     *
     * @return 路径仅用于展示和稳定断言的不可变结果，不要求这些路径在测试机器上真实存在。
     */
    private fun scanResult(): ProjectScanResult {
        val root = Path.of("D:/workspace/order-service")
        return ProjectScanResult(
            projectRoot = root,
            artifacts = listOf(
                artifact(root, "review-skill", ArtifactType.SKILL, ToolType.CODEX, ".agents/skills/review-skill"),
                artifact(root, "sql-skill", ArtifactType.SKILL, ToolType.CURSOR, ".cursor/skills/sql-skill"),
                artifact(root, "flux-db", ArtifactType.MCP, ToolType.CODEX, ".codex/config.toml"),
                artifact(root, "java-standard", ArtifactType.RULE, ToolType.CLAUDE, "CLAUDE.md"),
            ),
            issues = listOf(ScanIssue(root.resolve(".cursor/rules/broken.mdc"), "frontmatter 解析失败")),
            scannedFileCount = 9,
            durationMillis = 25,
        )
    }

    /**
     * 构造一个项目级扫描制品。
     *
     * @param root 项目根目录，仅用于解析测试路径。
     * @param name 制品显示名称。
     * @param type Skill、MCP 或 Rule 类型。
     * @param tool 发现该制品的目标工具。
     * @param relativePath 相对项目根的文件或目录路径。
     * @return 使用固定 SHA-256 和空元数据的不可变制品，无 IO 副作用。
     */
    private fun artifact(
        root: Path,
        name: String,
        type: ArtifactType,
        tool: ToolType,
        relativePath: String,
    ): DiscoveredArtifact = DiscoveredArtifact(
        name = name,
        type = type,
        tool = tool,
        scope = ArtifactScope.PROJECT,
        path = root.resolve(relativePath),
        checksum = "a".repeat(64),
        recognitionReason = "测试夹具",
    )
}
