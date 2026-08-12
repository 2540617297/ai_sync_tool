package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.domain.DiscoverableRepositorySkill
import com.ttxp.aisync.domain.SkillRepository
import com.ttxp.aisync.domain.SkillRepositorySnapshot
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * 验证 Skill 仓库窗口在刷新结果与左侧选择发生切换时恢复当前仓库缓存，并拒绝错配快照。
 *
 * 测试不访问 GitHub、SQLite 或中央目录，只覆盖 Compose Lazy 列表之前的选择边界；这样仓库点击事件
 * 切换 ID 或恢复会话缓存时，UI 不会把其它仓库快照传入延迟构建的列表区间。
 */
class SkillRepositoryDialogTest {
    /**
     * 场景：第一个仓库已刷新，随后用户点击第二个仓库。
     * 预期：旧快照立即变为不可展示，而不是继续进入使用非空断言的 LazyColumn。
     */
    @Test
    fun `hides previous snapshot when another repository is selected`() {
        val firstRepository = repository("repository-1", "first")
        val firstSnapshot = snapshot(firstRepository)

        assertEquals(firstSnapshot, repositorySnapshotForSelection(firstSnapshot, firstRepository.id))
        assertNull(repositorySnapshotForSelection(firstSnapshot, "repository-2"))
    }

    /**
     * 场景：窗口初始加载、仓库切换清理或仓库列表为空时没有远程快照/选择。
     * 预期：所有过渡状态都返回 null，由界面展示“选择并刷新”占位内容且不抛异常。
     */
    @Test
    fun `returns no display snapshot during empty selection transitions`() {
        val firstSnapshot = snapshot(repository("repository-1", "first"))

        assertNull(repositorySnapshotForSelection(null, "repository-1"))
        assertNull(repositorySnapshotForSelection(firstSnapshot, null))
        assertNull(repositorySnapshotForSelection(null, null))
    }

    /**
     * 场景：两个仓库均刷新成功，用户从第一个切到第二个再切回第一个。
     * 预期：每次都按稳定 ID 恢复各自快照，不需要再次访问 GitHub；错误键值映射被身份校验拒绝。
     */
    @Test
    fun `restores cached snapshot after switching repositories`() {
        val first = snapshot(repository("repository-1", "first"))
        val second = snapshot(repository("repository-2", "second"))
        val cache = mapOf(first.repository.id to first, second.repository.id to second)

        assertEquals(first, repositorySnapshotFromCache(cache, "repository-1"))
        assertEquals(second, repositorySnapshotFromCache(cache, "repository-2"))
        assertEquals(first, repositorySnapshotFromCache(cache, "repository-1"))
        assertNull(repositorySnapshotFromCache(mapOf("repository-1" to second), "repository-1"))
    }

    /**
     * 场景：刷新结果包含名称、目录和说明不同的多个 Skill，用户输入一个或多个查询词。
     * 预期：查询不区分大小写并对多个词执行 AND 匹配；空查询保留远程快照原顺序。
     */
    @Test
    fun `filters repository skills by name directory and description`() {
        val first = skill("skills/java-review", "Java Review", "Reviews JVM code")
        val second = skill("skills/docs", "Docs", "Writes documentation")
        val skills = listOf(first, second)

        assertEquals(skills, filterRepositorySkills(skills, "  "))
        assertEquals(listOf(first), filterRepositorySkills(skills, "JAVA jvm"))
        assertEquals(listOf(second), filterRepositorySkills(skills, "skills/docs"))
        assertEquals(emptyList(), filterRepositorySkills(skills, "python"))
    }

    /**
     * 场景：仓库和 Skill 都提供“查看”，其中 Skill 目录包含需要 URL 编码的空格。
     * 预期：仓库跳转到主页，Skill 跳转到精确 `SKILL.md`；错误仓库身份不能构造 Skill 链接。
     */
    @Test
    fun `builds github repository and encoded skill manifest urls`() {
        val repository = repository("repository-1", "skills")
        val snapshot = SkillRepositorySnapshot(repository, "feature/docs", emptyList())
        val skill = skill("skills/code review", "Review", "Review code", repository.id)

        assertEquals("https://github.com/example/skills", githubRepositoryUrl(repository))
        assertEquals(
            "https://github.com/example/skills/blob/feature/docs/skills/code%20review/SKILL.md",
            githubSkillManifestUrl(snapshot, skill),
        )
        assertFailsWith<IllegalArgumentException> {
            githubSkillManifestUrl(snapshot, skill.copy(repositoryId = "repository-2"))
        }
    }

    /** 创建不依赖真实时间和数据库的公开仓库测试模型。 */
    private fun repository(id: String, name: String): SkillRepository = SkillRepository(
        id = id,
        owner = "example",
        name = name,
        branch = "main",
        enabled = true,
        createdAt = Instant.EPOCH,
        updatedAt = Instant.EPOCH,
    )

    /** 创建含一个 Skill 的稳定刷新快照，用于模拟右侧 Lazy 列表已经显示内容。 */
    private fun snapshot(repository: SkillRepository): SkillRepositorySnapshot = SkillRepositorySnapshot(
        repository = repository,
        resolvedBranch = repository.branch,
        skills = listOf(
            DiscoverableRepositorySkill(
                repositoryId = repository.id,
                directory = "skills/demo",
                installName = "demo",
                displayName = "Demo",
                description = "测试 Skill",
                contentHash = "a".repeat(64),
            ),
        ),
    )

    /** 创建查询和网页地址测试使用的仓库 Skill；不要求对应 GitHub 页面真实存在。 */
    private fun skill(
        directory: String,
        displayName: String,
        description: String,
        repositoryId: String = "repository-1",
    ): DiscoverableRepositorySkill = DiscoverableRepositorySkill(
        repositoryId = repositoryId,
        directory = directory,
        installName = directory.substringAfterLast('/'),
        displayName = displayName,
        description = description,
        contentHash = "b".repeat(64),
    )
}
