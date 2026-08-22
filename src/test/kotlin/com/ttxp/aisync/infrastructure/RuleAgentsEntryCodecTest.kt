package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RuleApplicationScope
import com.ttxp.aisync.domain.RuleRoutingHeadingLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证无逐 Rule 标记的 AGENTS 辅助入口具有稳定 Hash 和保守降级发现行为。 */
class RuleAgentsEntryCodecTest {
    private val codec = RuleAgentsEntryCodec()

    /** 相同逻辑字段在路径分隔符和概要换行不同的情况下仍生成相同入口身份。 */
    @Test
    fun `encodes deterministic entry with normalized path and summary`() {
        val first = codec.encode(
            title = " Java 编码规范 ",
            summary = "修改 Java 源码时适用\n的注释要求。",
            referencePath = ".codex\\guidance\\java--01hxyz.md",
        )
        val second = codec.encode(
            title = "Java 编码规范",
            summary = "修改 Java 源码时适用 的注释要求。",
            referencePath = ".codex/guidance/java--01hxyz.md",
        )

        assertEquals(first.contentHash, second.contentHash)
        assertEquals(first.markdown, second.markdown)
        assertTrue(!first.markdown.contains("处理相关任务前，必须完整读取并遵守"))
    }

    /** 必输范围写入强制读取提示，并与默认范围形成不同入口 Hash。 */
    @Test
    fun `required scope emits mandatory guidance sentence and changes hash`() {
        val defaultEntry = codec.encode("Java 规范", "修改 Java 时适用。", ".codex/guidance/java.md")
        val requiredEntry = codec.encode(
            "Java 规范",
            "修改 Java 时适用。",
            ".codex/guidance/java.md",
            RuleApplicationScope.REQUIRED,
        )

        assertTrue(requiredEntry.markdown.contains("处理相关任务前，必须完整读取并遵守："))
        assertTrue(defaultEntry.contentHash != requiredEntry.contentHash)
    }

    /** 一级、二级、三级标题生成对应 Markdown 前缀，并形成不同的入口逻辑 Hash。 */
    @Test
    fun `heading level controls markdown prefix and entry identity`() {
        val level1 = codec.encode(
            title = "Java 规范",
            summary = "修改 Java 时适用。",
            referencePath = ".codex/guidance/java.md",
            headingLevel = RuleRoutingHeadingLevel.LEVEL_1,
        )
        val level2 = codec.encode(
            title = "Java 规范",
            summary = "修改 Java 时适用。",
            referencePath = ".codex/guidance/java.md",
            headingLevel = RuleRoutingHeadingLevel.LEVEL_2,
        )
        val level3 = codec.encode(
            title = "Java 规范",
            summary = "修改 Java 时适用。",
            referencePath = ".codex/guidance/java.md",
            headingLevel = RuleRoutingHeadingLevel.LEVEL_3,
        )

        assertTrue(level1.markdown.startsWith("# Java 规范\n"))
        assertTrue(level2.markdown.startsWith("## Java 规范\n"))
        assertTrue(level3.markdown.startsWith("### Java 规范\n"))
        assertTrue(setOf(level1.contentHash, level2.contentHash, level3.contentHash).size == 3)
    }

    /** manifest 缺失时依次识别完整条目、人工改写后的稳定 ref、标题概要和真正缺失。 */
    @Test
    fun `discovers existing entry conservatively without manifest`() {
        val desired = codec.encode("数据库规范", "修改迁移脚本时适用。", ".codex/guidance/database--01.md")

        assertEquals(RuleAgentsEntryDiscovery.EXACT_ENTRY, codec.discover(desired.markdown, desired))
        assertEquals(
            RuleAgentsEntryDiscovery.REFERENCE_PATH,
            codec.discover("人工标题\n\n[规则](.codex/guidance/database--01.md)", desired),
        )
        assertEquals(
            RuleAgentsEntryDiscovery.TITLE_AND_SUMMARY,
            codec.discover("数据库规范\n\n修改迁移脚本时适用。", desired),
        )
        assertEquals(RuleAgentsEntryDiscovery.MISSING, codec.discover("# 项目说明", desired))
    }

    /** 绝对路径和父目录跳转不能被渲染为项目 AGENTS 引用。 */
    @Test
    fun `rejects unsafe reference paths`() {
        assertFailsWith<IllegalArgumentException> { codec.encode("规则", "概要", "../outside.md") }
        assertFailsWith<IllegalArgumentException> { codec.encode("规则", "概要", "C:/outside.md") }
    }

    /** 有历史时只替换唯一旧条目；manifest 缺失时仅真正缺失才追加，人工现场不会被重复写入。 */
    @Test
    fun `plans conservative append replace and manual preservation`() {
        val old = codec.encode("旧标题", "旧概要", ".codex/guidance/java--01.md")
        val desired = codec.encode("新标题", "新概要", ".codex/guidance/java--01.md")

        val replaced = codec.planMutation("# 项目\n\n${old.markdown}", old, desired)
        assertEquals(RuleAgentsMutationType.REPLACE, replaced.type)
        assertTrue(replaced.desiredText.contains("# 新标题"))

        val manual = codec.planMutation("# 人工入口\n\n[规则](.codex/guidance/java--01.md)", old, desired)
        assertEquals(RuleAgentsMutationType.PRESERVE_MANUAL, manual.type)

        val discovered = codec.planMutation("# 人工入口\n\n[规则](.codex/guidance/java--01.md)", null, desired)
        assertEquals(RuleAgentsMutationType.DISCOVERED, discovered.type)

        val appended = codec.planMutation("# 项目", null, desired)
        assertEquals(RuleAgentsMutationType.APPEND, appended.type)
        assertTrue(appended.desiredText.contains("# 新标题"))
    }

    /**
     * 验证目标：manifest 中的入口 Hash 与中央未变时，现场 ref 仍必须被复核。
     * 场景：用户分别只删除标准链接行、或删除整个生成入口；其他项目说明保持不变。
     * 预期：前者原位补回 ref 而不复制标题，后者重新追加完整入口。
     */
    @Test
    fun `restores unchanged manifest managed entry when reference is removed`() {
        val desired = codec.encode("数据库规范", "修改迁移脚本时适用。", ".codex/guidance/database.md")
        val referenceLine = "- [${desired.referencePath}](${desired.referencePath})\n"
        val withoutReference = "# 项目\n\n" + desired.markdown.removeSuffix(referenceLine)

        val repairedLine = codec.planMutation(withoutReference, desired, desired)
        assertEquals(RuleAgentsMutationType.REPLACE, repairedLine.type)
        assertEquals(2, Regex(Regex.escape(desired.referencePath)).findAll(repairedLine.desiredText).count())
        assertEquals(1, repairedLine.desiredText.lineSequence().count { it == "# 数据库规范" })

        val repairedCrLf = codec.planMutation(withoutReference.replace("\n", "\r\n"), desired, desired)
        assertEquals(RuleAgentsMutationType.REPLACE, repairedCrLf.type)
        assertTrue(repairedCrLf.desiredText.contains("[${desired.referencePath}](${desired.referencePath})\r\n"))

        val restoredEntry = codec.planMutation("# 项目\n\n保留人工说明。\n", desired, desired)
        assertEquals(RuleAgentsMutationType.APPEND, restoredEntry.type)
        assertTrue(restoredEntry.desiredText.startsWith("# 项目\n\n保留人工说明。\n"))
        assertTrue(restoredEntry.desiredText.contains(desired.markdown))
    }

    /**
     * 验证目标：历史入口只剩标题和简介时仍能识别缺失的 REQUIRED 提示与 ref。
     * 场景：manifest 身份未变，文件末尾没有换行，且现场标题层级与中央期望不同。
     * 预期：生成可执行修复，保留现场标题层级，并补齐提示和引用而不复制入口。
     */
    @Test
    fun `restores required suffix from unique title and summary at end of file`() {
        val desired = codec.encode(
            title = "java-dev-standards",
            summary = "Java 代码开发规范。在编写、修改、重构或审查 Java 代码（*.java）时使用此规则",
            referencePath = ".codex/guidance/java-dev-standards.md",
            applicationScope = RuleApplicationScope.REQUIRED,
            headingLevel = RuleRoutingHeadingLevel.LEVEL_1,
        )
        val agentsText = "# 项目说明\r\n\r\n### ${desired.title}\r\n\r\n${desired.summary}"

        val repaired = codec.planMutation(agentsText, desired, desired)

        assertEquals(RuleAgentsMutationType.REPLACE, repaired.type)
        assertTrue(repaired.desiredText.contains("### ${desired.title}\r\n"))
        assertTrue(repaired.desiredText.contains("处理相关任务前，必须完整读取并遵守：\r\n"))
        assertTrue(repaired.desiredText.contains("[${desired.referencePath}](${desired.referencePath})\r\n"))
        assertEquals(1, repaired.desiredText.lineSequence().count { it == "### ${desired.title}" })
    }

    /**
     * 验证目标：疑似受管入口被进一步人工改写且 ref 完全缺失时，不猜测覆盖人工片段。
     * 场景：标题、简介和 REQUIRED 提示均追加文字，入口前还有人工行，文件末尾没有换行。
     * 预期：生成需要逐卡授权的文件尾追加计划，完整保留原文并追加唯一标准入口。
     */
    @Test
    fun `plans approved append after manually changed entry with missing reference`() {
        val desired = codec.encode(
            title = "java-dev-standards",
            summary = "Java 代码开发规范。在编写、修改、重构或审查 Java 代码（*.java）时使用此规则",
            referencePath = ".codex/guidance/java-dev-standards.md",
            applicationScope = RuleApplicationScope.REQUIRED,
        )
        val manual = buildString {
            append("# 项目说明\r\n\r\n测试\r\n")
            append("### java-dev-standards测试\r\n\r\n")
            append("${desired.summary} 测试\r\n\r\n")
            append("处理相关任务前，必须完整读取并遵守：测试")
        }

        val planned = codec.planMutation(manual, desired, desired)

        assertEquals(RuleAgentsMutationType.APPEND_AFTER_MANUAL, planned.type)
        assertTrue(planned.desiredText.startsWith(manual))
        assertTrue(planned.desiredText.contains("\r\n\r\n# ${desired.title}\r\n"))
        assertEquals(2, Regex(Regex.escape(desired.referencePath)).findAll(planned.desiredText).count())
    }
}
