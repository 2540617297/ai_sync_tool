package com.ttxp.aisync.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** 验证 SHA-256 到展示颜色的映射稳定且忽略十六进制大小写。 */
class HashTextTest {
    /** 相同完整编码必须得到同一颜色下标，常见不同编码应能产生不同视觉颜色。 */
    @Test
    fun `maps equal hashes to the same deterministic color`() {
        val first = "bf6c1234567890abcdefbf6c1234567890abcdefbf6c1234567890abcdef1234"
        val sameWithUpperCase = first.uppercase()
        val different = "a17d9876543210abcdefa17d9876543210abcdefa17d9876543210abcdef5678"

        assertEquals(sha256ColorIndex(first), sha256ColorIndex(first))
        assertEquals(sha256ColorIndex(first), sha256ColorIndex(sameWithUpperCase))
        assertNotEquals(sha256ColorIndex(first), sha256ColorIndex(different))
    }
}
