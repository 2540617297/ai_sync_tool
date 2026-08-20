package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpConfigurationParser
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteUserMcpSyncAuditRepository
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证用户级 Skill/MCP 单目标补齐的路径、冲突和密钥安全边界。
 *
 * 所有来源、目标和备份都位于独立临时用户目录；测试不会读取或修改开发机真实用户配置。
 */
class UserConfigurationSyncServiceTest {
    /**
     * 场景：只有 Cursor 用户目录存在目录型 Skill，Codex 用户目录尚未创建。
     * 预期：服务按设置选择 `.codex/skills`，通过 staging 安装完整目录，并保持来源与目标 Hash 一致。
     */
    @Test
    fun `creates missing codex user skill from cursor source`() {
        val userHome = createTempDirectory("user-sync-skill")
        try {
            val source = userHome.resolve(".cursor/skills/review").createDirectories()
            source.resolve("SKILL.md").writeText("---\nname: review\n---\nReview code.")
            source.resolve("references").createDirectories().resolve("guide.md").writeText("Guide")
            val hasher = FileHasher()
            val service = skillService(userHome, hasher)
            val artifact = skillArtifact(source, hasher.hash(source))

            val result = service.synchronize(artifact, ToolType.CODEX)
            val target = userHome.resolve(".codex/skills/review")

            assertEquals(UserConfigurationSyncAction.CREATED, result.action)
            assertEquals(target, result.targetPath)
            assertTrue(Files.isRegularFile(target.resolve("SKILL.md")))
            assertEquals(hasher.hash(source), hasher.hash(target))
        } finally {
            // 临时目录只包含本测试创建的来源、目标与 staging，不会触碰真实用户目录。
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：目标工具已经存在同名但正文不同的 Skill，而扫描快照仍显示目标缺失。
     * 预期：执行前重新规划发现冲突并拒绝覆盖，目标原内容保持不变。
     */
    @Test
    fun `refuses to overwrite conflicting user skill`() {
        val userHome = createTempDirectory("user-sync-skill-conflict")
        try {
            val source = userHome.resolve(".cursor/skills/review").createDirectories()
            source.resolve("SKILL.md").writeText("---\nname: review\n---\nCursor version.")
            val target = userHome.resolve(".codex/skills/review").createDirectories()
            target.resolve("SKILL.md").writeText("---\nname: review\n---\nCodex version.")
            val hasher = FileHasher()
            val service = skillService(userHome, hasher)

            assertFailsWith<IllegalStateException> {
                service.synchronize(skillArtifact(source, hasher.hash(source)), ToolType.CODEX)
            }
            assertTrue(target.resolve("SKILL.md").readText().contains("Codex version."))
        } finally {
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor 用户 MCP 中存在一个直接 Token 的 Server，Codex 配置尚不存在。
     * 预期：只新增该 Server并保持 Literal；不会根据 TOKEN 字段名擅自转换为环境变量引用。
     */
    @Test
    fun `adds mcp server to missing user tool while preserving literal value`() {
        val userHome = createTempDirectory("user-sync-mcp")
        try {
            val source = userHome.resolve(".cursor").createDirectories().resolve("mcp.json")
            source.writeText(
                """{"mcpServers":{"github":{"command":"node","args":["server.js"],"env":{"TOKEN":"plain-secret"}}}}""",
            )
            val database = SqliteDatabase(userHome.resolve("data/sync.db"))
            val audits = SqliteUserMcpSyncAuditRepository(database)
            val service = UserConfigurationSyncService(
                userHome = userHome,
                mcpWriter = McpSafeConfigurationWriter(backupRoot = userHome.resolve(".backups")),
                userMcpSyncAuditRepository = audits,
            )
            val artifact = UserConfigurationArtifact(
                name = "github",
                type = ArtifactType.MCP,
                tools = setOf(ToolType.CURSOR),
                path = source,
                contentFingerprint = null,
                recognitionReason = "测试 Cursor 用户 MCP",
            )

            val result = service.synchronize(artifact, ToolType.CODEX, batchId = "cross-tool-mcp")
            val target = userHome.resolve(".codex/config.toml")
            val parsed = McpConfigurationParser().parse(ToolType.CODEX, target)

            assertEquals(UserConfigurationSyncAction.CREATED, result.action)
            assertEquals(0, result.secretReferenceCount)
            assertEquals("github", parsed.document.servers.single().name)
            assertTrue(target.readText().contains("plain-secret"))
            assertTrue(target.readText().contains("TOKEN"))
            val audit = audits.listByBatchId("cross-tool-mcp").single()
            assertEquals(UserMcpSyncSourceKind.USER_TOOL, audit.sourceKind)
            assertEquals(UserMcpSyncAuditStatus.SUCCEEDED, audit.status)
            assertEquals(ToolType.CURSOR, audit.sourceTool)
            assertEquals(ToolType.CODEX, audit.targetTool)
            assertFalse(
                String(Files.readAllBytes(database.databasePath), Charsets.ISO_8859_1).contains("plain-secret"),
                "用户级 MCP 审计不得把 Literal 密钥值写入 SQLite",
            )
        } finally {
            userHome.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户选择把 Cursor MCP 补齐到 Codex，但 Codex 已存在不同命令的同名 Server。
     * 预期：拒绝覆盖且目标不变；本次明确执行尝试以 CONFLICT/FAILED 留下不含正文的操作审计。
     */
    @Test
    fun `records failed audit when user mcp target conflicts`() {
        val userHome = createTempDirectory("user-sync-mcp-conflict")
        try {
            val source = userHome.resolve(".cursor").createDirectories().resolve("mcp.json")
            source.writeText("""{"mcpServers":{"docs":{"command":"source-command"}}}""")
            val target = userHome.resolve(".codex").createDirectories().resolve("config.toml")
            target.writeText("[mcp_servers.docs]\ncommand = \"target-command\"\n")
            val database = SqliteDatabase(userHome.resolve("data/sync.db"))
            val audits = SqliteUserMcpSyncAuditRepository(database)
            val service = UserConfigurationSyncService(
                userHome = userHome,
                mcpWriter = McpSafeConfigurationWriter(backupRoot = userHome.resolve(".backups")),
                userMcpSyncAuditRepository = audits,
            )
            val artifact = UserConfigurationArtifact(
                name = "docs",
                type = ArtifactType.MCP,
                tools = setOf(ToolType.CURSOR),
                path = source,
                contentFingerprint = null,
                recognitionReason = "测试用户级 MCP 冲突审计",
            )

            assertFailsWith<IllegalStateException> {
                service.synchronize(artifact, ToolType.CODEX, batchId = "cross-tool-conflict")
            }

            assertTrue(target.readText().contains("target-command"))
            assertFalse(target.readText().contains("source-command"))
            val audit = audits.listByBatchId("cross-tool-conflict").single()
            assertEquals(UserMcpSyncAuditStatus.FAILED, audit.status)
            assertEquals(com.ttxp.aisync.domain.SyncOperationType.CONFLICT, audit.operationType)
            assertTrue(audit.errorMessage.orEmpty().contains("拒绝自动覆盖"))
        } finally {
            userHome.toFile().deleteRecursively()
        }
    }

    /** 创建使用固定目录选项的 Skill 同步服务，确保测试结果不受本机设置影响。 */
    private fun skillService(
        userHome: java.nio.file.Path,
        hasher: FileHasher,
    ): UserConfigurationSyncService = UserConfigurationSyncService(
        userHome = userHome,
        codexSkillDirectory = CodexSkillDirectory.DOT_CODEX,
        cursorSkillDirectory = CursorSkillDirectory.DOT_CURSOR,
        fileHasher = hasher,
        mcpWriter = McpSafeConfigurationWriter(backupRoot = userHome.resolve(".backups")),
    )

    /** 构造一个只归属 Cursor 的用户 Skill 扫描快照。 */
    private fun skillArtifact(
        source: java.nio.file.Path,
        fingerprint: String,
    ): UserConfigurationArtifact = UserConfigurationArtifact(
        name = "review",
        type = ArtifactType.SKILL,
        tools = setOf(ToolType.CURSOR),
        path = source,
        contentFingerprint = fingerprint,
        recognitionReason = "测试 Cursor 用户 Skill",
    )
}
