package com.ttxp.aisync.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 验证 GitHub 标签与安装包版本使用同一套语义版本解析和比较规则。 */
class ApplicationVersionTest {
    /**
     * 场景：GitHub 已存在大写 V 标签，后续发布改用常规小写 v，并可能带构建元数据。
     * 预期：三种文本都解析为相同正式版本，避免仅因标签风格变化产生虚假更新。
     */
    @Test
    fun `version parser accepts release tag prefixes and ignores build metadata`() {
        val expected = ApplicationVersion(0, 4, 1)

        assertEquals(expected, ApplicationVersion.parse("V0.4.1"))
        assertEquals(expected, ApplicationVersion.parse("v0.4.1"))
        assertEquals(expected, ApplicationVersion.parse("0.4.1+build.7"))
    }

    /**
     * 场景：比较跨两位次版本和同版本的 beta/正式版本。
     * 预期：使用数字而非字符串比较，并确保正式版高于预发布版。
     */
    @Test
    fun `version comparison follows semantic precedence`() {
        assertTrue(ApplicationVersion.parse("0.10.0") > ApplicationVersion.parse("0.9.9"))
        assertTrue(ApplicationVersion.parse("1.0.0") > ApplicationVersion.parse("1.0.0-beta.2"))
        assertTrue(ApplicationVersion.parse("1.0.0-beta.10") > ApplicationVersion.parse("1.0.0-beta.2"))
    }

    /** 非三段版本会使更新身份含糊，必须在任何远端 URL 进入 UI 前拒绝。 */
    @Test
    fun `invalid or ambiguous versions are rejected`() {
        assertFailsWith<IllegalArgumentException> { ApplicationVersion.parse("0.4") }
        assertFailsWith<IllegalArgumentException> { ApplicationVersion.parse("release-0.4.1") }
        assertFailsWith<IllegalArgumentException> { ApplicationVersion.parse("01.4.1") }
    }
}
