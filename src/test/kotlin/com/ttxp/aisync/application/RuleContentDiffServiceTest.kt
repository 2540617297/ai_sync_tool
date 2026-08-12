package com.ttxp.aisync.application

import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.RuleContentDiffLineType
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 验证 Rule 正文 Diff 的变化分类、逐行统计、上下文裁剪和异常内容降级。
 *
 * 测试只传内存字节，不创建项目文件；因此能精确验证“null 表示不存在”与“空文件表示存在”的区别，
 * 也不会把本机换行风格带入断言。
 */
class RuleContentDiffServiceTest {
    /** 当前正文不存在时应输出 CREATE，并把全部期望行标记为新增。 */
    @Test
    fun `builds create preview from absent content`() {
        val result = RuleContentDiffService().compare(null, utf8("# Rule\n\n- first\n"))

        assertEquals(RuleContentChangeType.CREATE, result.changeType)
        assertEquals(3, result.addedLineCount)
        assertEquals(0, result.removedLineCount)
        assertTrue(result.lines.all { it.type == RuleContentDiffLineType.ADDED })
        assertEquals(listOf(1, 2, 3), result.lines.map { it.afterLineNumber })
    }

    /** 中央正文更新时应同时展示删除行和新增行，并保留附近未变化上下文。 */
    @Test
    fun `builds contextual update preview`() {
        val result = RuleContentDiffService().compare(
            utf8("header\nold rule\nmiddle\ntail\n"),
            utf8("header\nnew rule\nmiddle\ntail\n"),
        )

        assertEquals(RuleContentChangeType.UPDATE, result.changeType)
        assertEquals(1, result.addedLineCount)
        assertEquals(1, result.removedLineCount)
        assertTrue(result.lines.any { it.type == RuleContentDiffLineType.REMOVED && it.text == "old rule" })
        assertTrue(result.lines.any { it.type == RuleContentDiffLineType.ADDED && it.text == "new rule" })
        assertTrue(result.lines.any { it.type == RuleContentDiffLineType.CONTEXT && it.text == "header" })
    }

    /** 删除受管区块时应输出 DELETE，所有现有正文行都属于删除行。 */
    @Test
    fun `builds delete preview for managed block removal`() {
        val result = RuleContentDiffService().compare(utf8("one\ntwo\n"), null)

        assertEquals(RuleContentChangeType.DELETE, result.changeType)
        assertEquals(0, result.addedLineCount)
        assertEquals(2, result.removedLineCount)
        assertTrue(result.lines.all { it.type == RuleContentDiffLineType.REMOVED })
    }

    /** 非 UTF-8 项目内容不能用替换字符伪造 Diff；计划应保留变化方向并明确关闭逐行预览。 */
    @Test
    fun `degrades invalid utf8 without throwing`() {
        val invalidUtf8 = byteArrayOf(0xC3.toByte(), 0x28)
        val result = RuleContentDiffService().compare(invalidUtf8, utf8("valid"))

        assertEquals(RuleContentChangeType.UPDATE, result.changeType)
        assertNotNull(result.unavailableReason)
        assertTrue(result.lines.isEmpty())
        assertEquals(null, result.addedLineCount)
        assertEquals(null, result.removedLineCount)
    }

    /** 字节不同但逻辑行相同时应解释为换行格式变化，避免界面只显示无法理解的零行更新。 */
    @Test
    fun `explains newline only update`() {
        val result = RuleContentDiffService().compare(utf8("one\r\ntwo\r\n"), utf8("one\ntwo\n"))

        assertEquals(RuleContentChangeType.UPDATE, result.changeType)
        assertEquals(0, result.addedLineCount)
        assertEquals(0, result.removedLineCount)
        assertEquals(RuleContentDiffLineType.SEPARATOR, result.lines.single().type)
        assertTrue(result.lines.single().text.contains("换行"))
    }

    /** 固定 UTF-8 编码，避免测试平台默认字符集影响字节比较。 */
    private fun utf8(text: String): ByteArray = text.toByteArray(StandardCharsets.UTF_8)
}
