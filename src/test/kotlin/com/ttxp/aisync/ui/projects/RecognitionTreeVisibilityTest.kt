package com.ttxp.aisync.ui.projects

import com.ttxp.aisync.domain.RecognitionPathEntry
import com.ttxp.aisync.domain.RecognitionPathRole
import com.ttxp.aisync.domain.RecognitionSource
import com.ttxp.aisync.domain.RecognizedAsset
import com.ttxp.aisync.domain.RecognizedAssetKind
import com.ttxp.aisync.domain.RecognizedAssetMember
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证物理目录树的展开过滤、短名称和分支引导线。 */
class RecognitionTreeVisibilityTest {
    /**
     * 用户已左键选择 A 后右键 B，必须先把 B 设为选中高亮，再显示绑定 B 的菜单。
     *
     * 该顺序保护“视觉对象 = 菜单动作对象”，避免添加到 Skill 时误以为仍在操作 A。
     */
    @Test
    fun `selects right-clicked path before opening its context menu`() {
        val events = mutableListOf<String>()

        selectRecognitionPathBeforeOpeningContextMenu(
            onSelected = { events += "select-b" },
            openMenu = { events += "open-b-menu" },
        )

        assertEquals(listOf("select-b", "open-b-menu"), events)
    }

    /** 根展开时显示一级节点，继续展开 `skills` 后才显示其后代。 */
    @Test
    fun `filters entries by expanded ancestors`() {
        val entries = listOf(
            entry(".", true, 0),
            entry("README.md", false, 1),
            entry("skills", true, 1),
            entry("skills/reviewer", true, 2),
            entry("skills/reviewer/SKILL.md", false, 3),
        )

        assertEquals(listOf("."), visibleRecognitionPathEntries(entries, emptySet()).map { it.relativePath })
        assertEquals(
            listOf(".", "README.md", "skills"),
            visibleRecognitionPathEntries(entries, setOf(".")).map { it.relativePath },
        )
        assertEquals(
            listOf(".", "README.md", "skills", "skills/reviewer"),
            visibleRecognitionPathEntries(entries, setOf(".", "skills")).map { it.relativePath },
        )
        assertEquals(setOf(".", "skills", "skills/reviewer"), recognitionDirectoriesWithChildren(entries))
    }

    /**
     * 多层兄弟节点必须使用 `├─/└─/│` 表达延续关系，短名称不能重复展示完整相对路径。
     */
    @Test
    fun `builds stable branch prefixes and concise names`() {
        val entries = listOf(
            entry(".", true, 0),
            entry("README.md", false, 1),
            entry("skills", true, 1),
            entry("skills/query", true, 2),
            entry("skills/query/SKILL.md", false, 3),
            entry("skills/review", true, 2),
            entry("skills/review/SKILL.md", false, 3),
        )

        assertEquals("项目根目录", recognitionTreeDisplayName(entries[0]))
        assertEquals("SKILL.md", recognitionTreeDisplayName(entries[4]))
        assertEquals("├─ ", recognitionTreeBranchPrefix(entries[1], entries))
        assertEquals("└─ ", recognitionTreeBranchPrefix(entries[2], entries))
        assertEquals("   ├─ ", recognitionTreeBranchPrefix(entries[3], entries))
        assertEquals("      └─ ", recognitionTreeBranchPrefix(entries[6], entries))
    }

    /**
     * 点击目录型资产应优先定位显式资产根，并返回让该根可见所需展开的完整祖先链。
     */
    @Test
    fun `focuses asset root and expands all of its ancestors`() {
        val entries = listOf(
            entry(".", true, 0),
            entry("company", true, 1),
            entry("company/skills", true, 2),
            entry("company/skills/reviewer", true, 3),
            entry("company/skills/reviewer/SKILL.md", false, 4),
        )
        val asset = asset(
            root = "company/skills/reviewer",
            members = listOf(
                RecognizedAssetMember("company/skills/reviewer/SKILL.md", RecognitionPathRole.ENTRY, entryPoint = true),
            ),
        )

        val target = recognitionAssetFocusPath(asset, entries)

        assertEquals("company/skills/reviewer", target)
        assertEquals(setOf(".", "company", "company/skills"), recognitionDirectoryAncestors(target!!))
        assertEquals(
            setOf(".", "company", "company/skills", "company/skills/reviewer"),
            recognitionDirectoriesToExpandForFocus(target, entries),
        )
        assertEquals(
            listOf(".", "company", "company/skills", "company/skills/reviewer", "company/skills/reviewer/SKILL.md"),
            visibleRecognitionPathEntries(
                entries,
                recognitionDirectoriesToExpandForFocus(target, entries),
            ).map(RecognitionPathEntry::relativePath),
        )
    }

    /**
     * 跨目录资产没有单一根时优先定位入口成员；精确行被目录快照截断时退回最深的已知祖先。
     */
    @Test
    fun `focuses entry member and falls back to deepest known ancestor`() {
        val entries = listOf(
            entry(".", true, 0),
            entry("scripts", true, 1),
            entry("scripts/tools", true, 2),
            entry("references", true, 1),
        )
        val asset = asset(
            root = null,
            members = listOf(
                RecognizedAssetMember("references/guide.md", RecognitionPathRole.REFERENCE),
                RecognizedAssetMember("scripts/tools/run.ps1", RecognitionPathRole.ENTRY, entryPoint = true),
            ),
        )

        assertEquals("scripts/tools", recognitionAssetFocusPath(asset, entries))
    }

    /** 构造带最小稳定元数据的逻辑资产，测试只关注目录定位候选顺序。 */
    private fun asset(root: String?, members: List<RecognizedAssetMember>) = RecognizedAsset(
        id = "asset",
        name = "asset",
        kind = RecognizedAssetKind.TOOL_BUNDLE,
        rootRelativePath = root,
        members = members,
        source = RecognitionSource.USER,
        confidence = 1.0,
    )

    /** 构造不带资产标签的树行，测试只关注目录层级可见性。 */
    private fun entry(path: String, directory: Boolean, depth: Int) = RecognitionPathEntry(
        path,
        directory,
        depth,
        emptySet(),
        null,
    )
}
