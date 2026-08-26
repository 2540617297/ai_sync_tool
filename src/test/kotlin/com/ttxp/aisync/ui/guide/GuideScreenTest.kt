package com.ttxp.aisync.ui.guide

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 验证指南的静态内容顺序与关键安全语义，防止后续调整界面时把业务流程写反。 */
class GuideScreenTest {
    /**
     * 场景：指南渲染核心概念关系带。
     * 预期：项目事实先进入中央制品库，再选择订阅范围并生成需要确认的同步计划。
     */
    @Test
    fun `concepts follow the real governance flow`() {
        assertEquals(
            listOf("项目", "中央制品库", "订阅与编排", "同步计划"),
            guideConcepts.map(GuideConcept::title),
        )
        assertEquals("确认后再执行", guideConcepts.last().description)
    }

    /**
     * 场景：用户打开内置快速开始教程。
     * 预期：图文教程包含可定位的七步链路，并明确区分只读扫描、三类中央制品、计划确认和安全执行，
     * 不能把订阅描述成直接写入。
     */
    @Test
    fun `quick start tutorial preserves planning and execution boundaries`() {
        val quickStart = guideTutorials.first()

        assertEquals("快速开始：完成第一次安全同步", quickStart.title)
        assertEquals(7, quickStart.steps.size)
        assertTrue(quickStart.summary.contains("7 个真实界面步骤"))
        assertTrue(quickStart.steps.all { step -> step.location.isNotBlank() })
        assertTrue(quickStart.steps.any { step -> "只读扫描" in step.result })
        assertTrue(quickStart.steps.any { step -> "仍未写入目标" in step.result })
        assertTrue(quickStart.steps.any { step -> "重新规划" in step.result })
        assertTrue(quickStart.steps.any { step -> "安全写入" in step.result })
        assertEquals(
            setOf(GuideIllustration.ARTIFACT_LIBRARY, GuideIllustration.MCP_LIBRARY, GuideIllustration.RULE_LIBRARY),
            quickStart.steps.map(GuideTutorialStep::illustration).toSet().intersect(
                setOf(GuideIllustration.ARTIFACT_LIBRARY, GuideIllustration.MCP_LIBRARY, GuideIllustration.RULE_LIBRARY),
            ),
        )
    }

    /**
     * 场景：发布构建打包指南教程使用的真实页面图片。
     * 预期：每一种教程业务阶段都映射到可读取的 classpath PNG，避免安装后打开教程才发现空图。
     */
    @Test
    fun `every tutorial illustration has a packaged page image`() {
        val resources = GuideIllustration.entries.map(::guideScreenshotResource)

        assertEquals(6, resources.toSet().size)
        resources.forEach { path ->
            assertTrue(
                GuideScreenTest::class.java.getResource(path)?.openStream()?.use { input -> input.read() >= 0 } == true,
                "教程页面图片未打包或为空：$path",
            )
        }
    }

    /**
     * 场景：用户在 V1.0.5 安装包中打开“指南 → 更新日志”。
     * 预期：摘要覆盖同名 Skill 导入 Diff 确认、Hash 绑定、仓库重试、批量移除和右键菜单修复；
     * 数据库说明必须明确本版未新增结构且继续使用 B4。
     */
    @Test
    fun `v1 0 5 release notes describe the current package changes`() {
        val notes = guideReleaseNotes.joinToString("\n")

        assertTrue(notes.contains("文件级和逐行 Diff"))
        assertTrue(notes.contains("完整 Hash"))
        assertTrue(notes.contains("重新下载"))
        assertTrue(notes.contains("批量处理"))
        assertTrue(notes.contains("逐项保留独立 Hash 复核"))
        assertTrue(notes.contains("右键菜单"))
        assertTrue(notes.contains("数据库结构未变化"))
        assertTrue(notes.contains("B4"))
        assertTrue(notes.contains("V1→V4"))
        assertTrue(!notes.contains("用户级协议"))
    }
}
