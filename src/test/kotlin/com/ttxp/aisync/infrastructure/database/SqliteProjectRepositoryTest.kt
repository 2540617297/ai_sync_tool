package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 验证项目、标签和扫描缓存能够在最新版数据库结构中完整往返。 */
class SqliteProjectRepositoryTest {
    /**
     * 场景：从空目录初始化数据库，保存项目、标签、制品缓存和扫描问题，再删除项目。
     * 预期：冻结 V1 与后续连续迁移初始化成功；标签大小写去重；缓存字段可恢复；删除项目后外键级联清理缓存。
     */
    @Test
    fun `migrates empty database and persists project tags and scan cache`() {
        val temp = Files.createTempDirectory("ai-sync-db-test")
        try {
            val projectRoot = Files.createDirectories(temp.resolve("service-a"))
            val skillRoot = Files.createDirectories(projectRoot.resolve(".agents/skills/review"))
            Files.writeString(skillRoot.resolve("SKILL.md"), "# Review")

            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val repository = SqliteProjectRepository(database)
            // V1～V3 与 B3 保持冻结；1.0.4 空库直接通过 B4 安装包含用户级 Rule 审计的最终结构。
            assertEquals(4, database.schemaVersion())

            val registered = repository.upsertProject(
                WorkspaceProjectCandidate(
                    name = "service-a",
                    rootPath = projectRoot,
                    buildSystem = ProjectBuildSystem.MAVEN,
                    detectionReason = "pom.xml",
                ),
                workspacePath = temp,
            )
            repository.updateTags(registered.id, setOf("Java", "WMS", "java"))

            val scanResult = ProjectScanResult(
                projectRoot = projectRoot,
                artifacts = listOf(
                    DiscoveredArtifact(
                        name = "review",
                        type = ArtifactType.SKILL,
                        tool = ToolType.CODEX,
                        scope = ArtifactScope.PROJECT,
                        path = skillRoot,
                        checksum = "a".repeat(64),
                        metadata = mapOf("description" to "Review Java"),
                        recognitionReason = "test",
                    ),
                ),
                issues = listOf(ScanIssue(projectRoot.resolve("broken.json"), "格式损坏")),
                scannedFileCount = 9,
                durationMillis = 12,
            )
            repository.replaceScanResult(registered.id, scanResult)

            val persisted = repository.findProject(registered.id)
            assertNotNull(persisted)
            assertEquals(setOf("Java", "WMS"), persisted.tags)
            assertEquals(1, persisted.artifactCount)
            assertEquals(1, persisted.issueCount)
            assertNotNull(persisted.lastScannedAt)

            val cached = repository.getCachedScanResult(registered.id)
            assertNotNull(cached)
            assertEquals(9, cached.scannedFileCount)
            assertEquals("Review Java", cached.artifacts.single().metadata["description"])
            assertEquals("格式损坏", cached.issues.single().message)

            repository.removeProject(registered.id)
            assertTrue(repository.listProjects().isEmpty())
            assertNull(repository.getCachedScanResult(registered.id))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户先后选择两个工作区，重复选择第一个，再执行“移除全部项目”。
     * 预期：历史按最近使用排序且路径不重复；项目及缓存被移除，但目录历史继续保留。
     */
    @Test
    fun `persists recent directories and keeps them after removing all projects`() {
        val temp = Files.createTempDirectory("ai-sync-recent-directory-test")
        try {
            val firstWorkspace = Files.createDirectories(temp.resolve("workspace-a"))
            val secondWorkspace = Files.createDirectories(temp.resolve("workspace-b"))
            val firstProjectRoot = Files.createDirectories(firstWorkspace.resolve("service-a"))
            val secondProjectRoot = Files.createDirectories(firstWorkspace.resolve("service-b"))
            val repository = SqliteProjectRepository(SqliteDatabase(temp.resolve("sync.db")))

            listOf(firstProjectRoot, secondProjectRoot).forEach { projectRoot ->
                repository.upsertProject(
                    WorkspaceProjectCandidate(
                        name = projectRoot.fileName.toString(),
                        rootPath = projectRoot,
                        buildSystem = ProjectBuildSystem.UNKNOWN,
                        detectionReason = "test",
                    ),
                    workspacePath = firstWorkspace,
                )
            }
            repository.rememberDirectory(firstWorkspace)
            repository.rememberDirectory(secondWorkspace)
            repository.rememberDirectory(firstWorkspace)

            assertEquals(
                listOf(firstWorkspace.toAbsolutePath().normalize(), secondWorkspace.toAbsolutePath().normalize()),
                repository.listRecentDirectories(20),
            )
            assertEquals(2, repository.removeAllProjects())
            assertTrue(repository.listProjects().isEmpty())
            assertEquals(2, repository.listRecentDirectories(20).size)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
