package com.ttxp.aisync.ui.sync

import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantFileDiff
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证同步 Diff 窗口把“中央在左、项目在右”的文件分类正确翻译为实际写入方向。 */
class SkillSyncDiffPresentationTest {
    /**
     * 中央独有文件会新增到项目，项目独有文件会在单独删除授权后删除，两侧文件不同则会覆盖修改。
     * 统计方向不能沿用普通左右副本文案，否则会误导用户对接管风险的判断。
     */
    @Test
    fun `summarizes file differences in central to project direction`() {
        val files = listOf(
            file("new.md", SkillVariantFileChangeType.ONLY_LEFT),
            file("changed.md", SkillVariantFileChangeType.MODIFIED),
            file("extra-a.md", SkillVariantFileChangeType.ONLY_RIGHT),
            file("extra-b.md", SkillVariantFileChangeType.ONLY_RIGHT),
        )

        val summary = summarizeSkillSyncDiff(files)

        assertEquals(1, summary.added)
        assertEquals(1, summary.modified)
        assertEquals(2, summary.deleted)
        assertEquals(4, summary.total)
    }

    /** 构造无需逐行正文的文件级展示夹具；本测试只验证方向统计。 */
    private fun file(path: String, type: SkillVariantFileChangeType): SkillVariantFileDiff =
        SkillVariantFileDiff(
            relativePath = path,
            changeType = type,
            leftHash = "central-$path",
            rightHash = "target-$path",
            previewLines = emptyList(),
            previewMessage = null,
        )
}
