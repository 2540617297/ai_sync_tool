package com.ttxp.aisync.ui.artifacts

import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证 Cursor globs 输入兼容官方逗号格式和旧版逐行格式。 */
class CursorRuleGlobInputTest {
    /** 混合分隔符、空白项和重复项应生成稳定且有序的 glob 列表。 */
    @Test
    fun `parses comma and newline separated cursor globs`() {
        assertEquals(
            listOf("**/*.kt", "src/**", "**/*.kts"),
            parseCursorGlobInput(" **/*.kt, src/**\r\n**/*.kts\n**/*.kt,  "),
        )
    }
}
