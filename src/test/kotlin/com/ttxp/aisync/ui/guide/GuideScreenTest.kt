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
     * 场景：用户在 V1.0.1 安装包中打开“指南 → 更新日志”。
     * 预期：摘要覆盖本次 envFile、MCP 来源刷新、项目登记确认、编排清理和 Rule 引用修复，且明确
     * 本次没有数据库迁移；不能继续展示 V1.0.0 初版说明。
     */
    @Test
    fun `v1 0 1 release notes describe the current package changes`() {
        val notes = guideReleaseNotes.joinToString("\n")

        assertTrue(notes.contains("envFile"))
        assertTrue(notes.contains("项目发现"))
        assertTrue(notes.contains("二次确认"))
        assertTrue(notes.contains("清空编排"))
        assertTrue(notes.contains("AGENTS.md"))
        assertTrue(notes.contains("不修改数据库结构"))
        assertTrue(!notes.contains("1.0.0 正式初版"))
    }
}
