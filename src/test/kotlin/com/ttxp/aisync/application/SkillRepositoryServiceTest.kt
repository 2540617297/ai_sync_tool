package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactImportChange
import com.ttxp.aisync.domain.RepositorySkillCentralState
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.GitHubSkillRepositoryClient
import com.ttxp.aisync.infrastructure.SkillRepositoryArchiveDownloader
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteSkillRepositoryStore
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 验证公开 Skill 仓库从配置、发现到中央 Revision 的完整纵向链路。 */
class SkillRepositoryServiceTest {
    /**
     * 场景：用户添加 owner/repository，仓库 ZIP 中包含两个嵌套 Skill。
     *
     * 预期：刷新只读发现两个 `SKILL.md`；下载其中一个后直接生成中央 r1，不写任何项目目录；远端
     * 内容改变后状态变为“可更新”，再次下载生成 r2，删除仓库配置仍保留中央工作目录和历史。
     */
    @Test
    fun `discovers repository skills and downloads updates into central library`() {
        val root = Files.createTempDirectory("skill-repository-service-test")
        try {
            val firstArchive = root.resolve("first.zip")
            writeRepositoryZip(
                firstArchive,
                mapOf(
                    "demo-main/skills/review-bundle/SKILL.md" to skill("review", "first version"),
                    "demo-main/skills/review-bundle/scripts/check.txt" to "v1",
                    "demo-main/skills/docs/SKILL.md" to skill("docs", "documentation helper"),
                ),
            )
            val secondArchive = root.resolve("second.zip")
            writeRepositoryZip(
                secondArchive,
                mapOf(
                    "demo-main/skills/review-bundle/SKILL.md" to skill("review", "second version"),
                    "demo-main/skills/review-bundle/scripts/check.txt" to "v2",
                    "demo-main/skills/docs/SKILL.md" to skill("docs", "documentation helper"),
                ),
            )
            var currentArchive = firstArchive
            val database = SqliteDatabase(root.resolve("data/sync.db"))
            val centralService = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(root.resolve("registry")),
            )
            val client = GitHubSkillRepositoryClient(
                downloader = SkillRepositoryArchiveDownloader { _, destination ->
                    Files.copy(currentArchive, destination, StandardCopyOption.COPY_ATTRIBUTES)
                    "main"
                },
            )
            val service = SkillRepositoryService(
                store = SqliteSkillRepositoryStore(database),
                client = client,
                centralArtifactService = centralService,
            )

            val repository = service.addRepository("https://github.com/example/demo.git", "main")
            assertEquals("example/demo@main", repository.coordinate)
            assertEquals(repository.id, service.listRepositories().single().id)

            val firstSnapshot = service.refreshRepository(repository.id)
            assertEquals(listOf("skills/docs", "skills/review-bundle"), firstSnapshot.skills.map { it.directory })
            val reviewV1 = firstSnapshot.skills.single { it.installName == "review-bundle" }
            assertEquals("review", reviewV1.displayName)
            assertEquals(RepositorySkillCentralState.NOT_DOWNLOADED, service.centralState(reviewV1))
            assertEquals(firstSnapshot, service.cachedRepositoryView(repository.id)?.snapshot)
            assertEquals(
                RepositorySkillCentralState.NOT_DOWNLOADED,
                service.cachedRepositoryView(repository.id)?.centralStates?.get(reviewV1.directory),
            )
            assertEquals(
                RepositorySkillCentralState.NOT_DOWNLOADED,
                service.cachedRepositoryView(repository.id)?.centralStates?.get("skills/docs"),
                "单行状态查询不能清掉同仓库其它 Skill 的缓存状态",
            )

            val firstInstall = service.downloadToCentralLibraryWithConfirmation(repository.id, reviewV1)
            assertEquals(ArtifactImportChange.CREATED_REVISION, firstInstall.change)
            assertEquals("review", firstInstall.artifact.name)
            val firstWorkingPath = requireNotNull(firstInstall.artifact.workingPath)
            assertEquals("review", firstWorkingPath.fileName.toString())
            assertEquals(RepositorySkillCentralState.CURRENT, service.centralState(reviewV1))
            assertEquals(
                RepositorySkillCentralState.CURRENT,
                service.cachedRepositoryView(repository.id)?.centralStates?.get(reviewV1.directory),
            )
            assertEquals("v1", Files.readString(firstWorkingPath.resolve("scripts/check.txt")))

            currentArchive = secondArchive
            val secondSnapshot = service.refreshRepository(repository.id)
            val reviewV2 = secondSnapshot.skills.single { it.installName == "review-bundle" }
            assertEquals(RepositorySkillCentralState.UPDATE_AVAILABLE, service.centralState(reviewV2))

            val secondInstall = service.downloadToCentralLibraryWithConfirmation(repository.id, reviewV2)
            assertEquals(ArtifactImportChange.CREATED_REVISION, secondInstall.change)
            assertEquals(2L, secondInstall.revision.catalogRevision)
            assertEquals("v2", Files.readString(secondInstall.artifact.workingPath!!.resolve("scripts/check.txt")))

            service.removeRepository(repository.id)
            assertTrue(service.listRepositories().isEmpty())
            assertNull(service.cachedRepositoryView(repository.id), "删除仓库后不能保留应用级会话缓存")
            assertTrue(Files.isDirectory(secondInstall.artifact.workingPath), "删除仓库不能删除中央 Skill")
            assertEquals(2, centralService.listRevisions(secondInstall.artifact.id).size)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：远端仓库在用户刷新列表后、点击下载前已经改变同一路径内容。
     *
     * 预期：执行前重新下载发现 Hash 漂移后安全失败，中央库保持为空，不能把用户没核对过的新内容
     * 当成旧卡片代表的版本安装。
     */
    @Test
    fun `rejects repository skill changed after discovery`() {
        val root = Files.createTempDirectory("skill-repository-stale-test")
        try {
            val firstArchive = root.resolve("first.zip")
            val changedArchive = root.resolve("changed.zip")
            writeRepositoryZip(firstArchive, mapOf("demo-main/review/SKILL.md" to skill("review", "first")))
            writeRepositoryZip(changedArchive, mapOf("demo-main/review/SKILL.md" to skill("review", "changed")))
            var currentArchive = firstArchive
            val database = SqliteDatabase(root.resolve("data/sync.db"))
            val centralService = CentralArtifactService(
                SqliteCentralArtifactRepository(database),
                CentralRegistryStorage(root.resolve("registry")),
            )
            val service = SkillRepositoryService(
                SqliteSkillRepositoryStore(database),
                GitHubSkillRepositoryClient(
                    SkillRepositoryArchiveDownloader { _, destination ->
                        Files.copy(currentArchive, destination)
                        "main"
                    },
                ),
                centralService,
            )
            val repository = service.addRepository("example/demo", "main")
            val staleSkill = service.refreshRepository(repository.id).skills.single()

            currentArchive = changedArchive
            val error = assertFailsWith<IllegalStateException> {
                service.downloadToCentralLibrary(repository.id, staleSkill)
            }
            assertTrue(error.message.orEmpty().contains("已更新"))
            assertTrue(centralService.listLocalArtifacts().isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** GitHub URL 解析拒绝查询参数和额外目录，避免把非仓库 URL 误当作下载坐标。 */
    @Test
    fun `parses canonical repository inputs and rejects ambiguous urls`() {
        assertEquals("anthropics" to "skills", SkillRepositoryService.parseRepositoryInput("anthropics/skills"))
        assertEquals(
            "anthropics" to "skills",
            SkillRepositoryService.parseRepositoryInput("https://github.com/anthropics/skills.git"),
        )
        assertFailsWith<IllegalArgumentException> {
            SkillRepositoryService.parseRepositoryInput("https://github.com/anthropics/skills/tree/main")
        }
        assertFailsWith<IllegalArgumentException> {
            SkillRepositoryService.parseRepositoryInput("https://github.com/anthropics/skills?token=secret")
        }
    }

    /** 创建模拟 GitHub 自带单一包装目录的 UTF-8 ZIP；不在测试中访问真实网络。 */
    private fun writeRepositoryZip(path: java.nio.file.Path, entries: Map<String, String>) {
        ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8).use { output ->
            entries.forEach { (name, content) ->
                output.putNextEntry(ZipEntry(name))
                output.write(content.toByteArray(StandardCharsets.UTF_8))
                output.closeEntry()
            }
        }
    }

    /** 生成带标准 name/description frontmatter 的最小 Skill 正文。 */
    private fun skill(name: String, description: String): String =
        "---\nname: $name\ndescription: $description\n---\n# $name\n"
}
