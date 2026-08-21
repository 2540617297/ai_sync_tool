package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.McpEnvFileValueChoice
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SyncOperationType
import com.ttxp.aisync.domain.SyncState
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserMcpSyncAuditStatus
import com.ttxp.aisync.domain.UserMcpSyncSourceKind
import com.ttxp.aisync.infrastructure.CentralRegistryStorage
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.McpSafeConfigurationWriter
import com.ttxp.aisync.infrastructure.database.SqliteCentralArtifactRepository
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import com.ttxp.aisync.infrastructure.database.SqliteUserSkillSyncAuditRepository
import com.ttxp.aisync.infrastructure.database.SqliteUserMcpSyncAuditRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证中央 Skill 到用户级目标的一次性规划、原子写入与执行前并发保护。
 *
 * 测试使用隔离临时用户目录和中央仓储，不访问开发机真实 Codex/Cursor/Claude 配置。
 */
class CentralUserConfigurationSyncServiceTest {
    /**
     * 场景：中央 Skill 在 Codex 用户目录中缺失，执行后再次规划应为 IN_SYNC；之后用户手工修改，
     * 旧计划必须失效，未携带本次计划接管授权的新计划也不能覆盖该目录。
     */
    @Test
    fun `plans creates and protects changed user skill`() {
        val temp = Files.createTempDirectory("ai-sync-central-user-skill")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val source = Files.createDirectories(userHome.resolve("source/review"))
            Files.writeString(source.resolve("SKILL.md"), "---\nname: review\n---\n# central")
            val hasher = FileHasher()
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val audits = SqliteUserSkillSyncAuditRepository(database)
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = central.importUserSkill(
                source = UserConfigurationArtifact(
                    name = "review",
                    type = ArtifactType.SKILL,
                    tools = setOf(ToolType.CODEX),
                    path = source,
                    contentFingerprint = hasher.hash(source),
                    recognitionReason = "测试中央来源",
                ),
                userHome = userHome,
            )
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                codexSkillDirectory = CodexSkillDirectory.DOT_CODEX,
                cursorSkillDirectory = CursorSkillDirectory.DOT_CURSOR,
                backupsRoot = temp.resolve("backups"),
                userSkillSyncAuditRepository = audits,
            )

            val createPlan = service.plan(imported.artifact.id, ArtifactType.SKILL, ToolType.CODEX)
            assertEquals(SyncState.MISSING, createPlan.state)
            assertEquals(SyncOperationType.CREATE, createPlan.operationType)
            assertEquals(listOf(FileChangeType.ADD), createPlan.fileDiffs.map { diff -> diff.changeType })
            val preview = service.buildSkillDiffPreview(createPlan)
            assertEquals(listOf(SkillVariantFileChangeType.ONLY_LEFT), preview.map { diff -> diff.changeType })

            val batchId = "user-skill-batch"
            val createResult = service.execute(createPlan, allowUnmanagedOverwrite = false, batchId = batchId)
            assertTrue(createResult.changed)
            val targetFile = userHome.resolve(".codex/skills/review/SKILL.md")
            assertTrue(Files.isRegularFile(targetFile))
            assertEquals(SyncState.IN_SYNC, service.plan(imported.artifact.id, ArtifactType.SKILL, ToolType.CODEX).state)

            val noChange = service.execute(
                service.plan(imported.artifact.id, ArtifactType.SKILL, ToolType.CODEX),
                allowUnmanagedOverwrite = false,
                batchId = batchId,
            )
            assertFalse(noChange.changed)

            val confirmedSnapshot = service.plan(imported.artifact.id, ArtifactType.SKILL, ToolType.CODEX)
            Files.writeString(targetFile, "---\nname: review\n---\n# local edit")
            assertFailsWith<IllegalArgumentException> {
                service.execute(confirmedSnapshot, allowUnmanagedOverwrite = true)
            }
            val unmanaged = service.plan(imported.artifact.id, ArtifactType.SKILL, ToolType.CODEX)
            assertEquals(SyncState.UNMANAGED, unmanaged.state)
            assertFailsWith<IllegalArgumentException> {
                service.execute(unmanaged, allowUnmanagedOverwrite = false)
            }

            val takeover = service.execute(unmanaged, allowUnmanagedOverwrite = true, batchId = batchId)
            assertTrue(takeover.changed)
            assertTrue(takeover.backupPath != null && Files.isDirectory(takeover.backupPath))
            assertTrue(Files.readString(targetFile).contains("# central"))
            val auditRecords = audits.listByBatchId(batchId)
            assertEquals(3, auditRecords.size)
            assertTrue(auditRecords.all { record -> record.status == com.ttxp.aisync.domain.UserSkillSyncAuditStatus.SUCCEEDED })
            assertEquals(
                listOf(SyncOperationType.CREATE, SyncOperationType.NO_CHANGE, SyncOperationType.CONFLICT),
                auditRecords.map { record -> record.operationType },
            )
            assertEquals(takeover.backupPath, auditRecords.last().backupPath)
            assertEquals(createPlan.centralContentHash, auditRecords.last().actualTargetHash)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户级 Skill 已通过重规划和确认，但底层严格原子移动失败。
     * 预期：目标保持缺失，独立审计进入 FAILED 并保存安全错误摘要，不遗留 STARTED 假象或正文。
     */
    @Test
    fun `records failed user skill synchronization before target mutation`() {
        val temp = Files.createTempDirectory("ai-sync-central-user-skill-audit-failure")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val source = Files.createDirectories(userHome.resolve("source/review"))
            Files.writeString(source.resolve("SKILL.md"), "---\nname: review\n---\n# central")
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val audits = SqliteUserSkillSyncAuditRepository(database)
            val hasher = FileHasher()
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = central.importUserSkill(
                source = UserConfigurationArtifact(
                    name = "review",
                    type = ArtifactType.SKILL,
                    tools = setOf(ToolType.CODEX),
                    path = source,
                    contentFingerprint = hasher.hash(source),
                    recognitionReason = "测试审计失败来源",
                ),
                userHome = userHome,
            )
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                backupsRoot = temp.resolve("backups"),
                atomicMover = AtomicPathMover { _, _ -> error("atomic move unavailable") },
                userSkillSyncAuditRepository = audits,
            )
            val plan = service.plan(imported.artifact.id, ArtifactType.SKILL, ToolType.CODEX)

            assertFailsWith<IllegalStateException> {
                service.execute(plan, allowUnmanagedOverwrite = false, batchId = "failed-batch")
            }

            assertFalse(Files.exists(requireNotNull(plan.targetPath)))
            val audit = audits.listByBatchId("failed-batch").single()
            assertEquals(com.ttxp.aisync.domain.UserSkillSyncAuditStatus.FAILED, audit.status)
            assertTrue(audit.errorMessage.orEmpty().contains("atomic move unavailable"))
            assertEquals(null, audit.backupPath)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor 用户共享配置已有其它 Server 和未知顶层字段，中央 MCP 首次投放后又发生同名
     * Server 本地漂移。
     *
     * 预期：首次同步只新增目标 Server；其它内容保持存在。漂移后必须携带本次计划接管授权，接管仍只更新同名
     * Server，并生成旧共享配置备份。
     */
    @Test
    fun `updates one user mcp server without replacing shared configuration`() {
        val temp = Files.createTempDirectory("ai-sync-central-user-mcp")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val importFile = temp.resolve("central-mcp.json")
            Files.writeString(importFile, """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""")
            val database = SqliteDatabase(temp.resolve("data/sync.db"))
            val audits = SqliteUserMcpSyncAuditRepository(database)
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(database),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val candidate = central.prepareMcpFileImport(importFile).single()
            val imported = central.importMcpFileCandidate(candidate)
            val target = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(target.parent)
            Files.writeString(
                target,
                """{"theme":"keep","mcpServers":{"other":{"command":"other-mcp"}}}""",
            )
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                backupsRoot = temp.resolve("skill-backups"),
                mcpWriter = McpSafeConfigurationWriter(backupRoot = temp.resolve("mcp-backups")),
                userMcpSyncAuditRepository = audits,
            )

            val createPlan = service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR)
            assertEquals(SyncState.MISSING, createPlan.state)
            val created = service.execute(createPlan, allowUnmanagedOverwrite = false, batchId = "central-mcp-create")
            assertTrue(created.changed)
            val installed = Files.readString(target)
            assertTrue(installed.contains("\"theme\""))
            assertTrue(installed.contains("\"other\""))
            assertTrue(installed.contains("\"docs\""))
            assertEquals(SyncState.IN_SYNC, service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR).state)

            Files.writeString(
                target,
                """{"theme":"keep","mcpServers":{"other":{"command":"other-mcp"},"docs":{"command":"local-docs"}}}""",
            )
            val unmanaged = service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR)
            assertEquals(SyncState.UNMANAGED, unmanaged.state)
            assertTrue(unmanaged.mcpDifferences.isNotEmpty())
            // 用户级计划的双栏预览只允许携带被选中的同名 Server；共享文件其它内容仍由整文件 Hash
            // 保护，但不能因查看 Diff 暴露或混入当前 Server 的 canonical 正文。
            val preview = service.buildMcpDiffPreview(unmanaged)
            assertTrue(preview.sourceCanonicalText.contains("local-docs"))
            assertTrue(preview.centralCanonicalText.contains("docs-mcp"))
            assertFalse(preview.sourceCanonicalText.contains("other-mcp"))
            assertFalse(preview.sourceCanonicalText.contains("theme"))
            assertFailsWith<IllegalArgumentException> {
                service.execute(unmanaged, allowUnmanagedOverwrite = false)
            }
            val takeover = service.execute(unmanaged, allowUnmanagedOverwrite = true, batchId = "central-mcp-takeover")
            assertTrue(takeover.changed)
            assertTrue(takeover.backupPath != null && Files.isRegularFile(takeover.backupPath))
            val replaced = Files.readString(target)
            assertTrue(replaced.contains("\"theme\""))
            assertTrue(replaced.contains("\"other\""))
            assertTrue(replaced.contains("docs-mcp"))
            assertFalse(replaced.contains("local-docs"))
            val createAudit = audits.listByBatchId("central-mcp-create").single()
            assertEquals(UserMcpSyncSourceKind.CENTRAL, createAudit.sourceKind)
            assertEquals(UserMcpSyncAuditStatus.SUCCEEDED, createAudit.status)
            assertEquals(imported.artifact.id, createAudit.artifactId)
            assertTrue(createAudit.backupPath != null && Files.isRegularFile(createAudit.backupPath))
            val takeoverAudit = audits.listByBatchId("central-mcp-takeover").single()
            assertEquals(SyncOperationType.CONFLICT, takeoverAudit.operationType)
            assertEquals(UserMcpSyncAuditStatus.SUCCEEDED, takeoverAudit.status)
            assertTrue(takeoverAudit.backupPath != null && Files.isRegularFile(takeoverAudit.backupPath))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor 用户级 `~/.cursor/mcp.json` 已存在但内容为空（宿主常见占位文件）。
     *
     * 预期：计划为 MISSING/CREATE；执行后成功局部写入目标 Server，状态变为 IN_SYNC，不再因
     * “根节点必须是对象”失败。
     */
    @Test
    fun `creates user cursor mcp into blank existing mcp json`() {
        val temp = Files.createTempDirectory("ai-sync-central-user-blank-mcp")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val importFile = temp.resolve("central-mcp.json")
            Files.writeString(importFile, """{"mcpServers":{"flux-db-router":{"command":"flux-mcp"}}}""")
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val candidate = central.prepareMcpFileImport(importFile).single()
            val imported = central.importMcpFileCandidate(
                candidate,
                emptyMap(),
            )
            val target = userHome.resolve(".cursor/mcp.json")
            Files.createDirectories(target.parent)
            Files.writeString(target, "")
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                backupsRoot = temp.resolve("skill-backups"),
                mcpWriter = McpSafeConfigurationWriter(backupRoot = temp.resolve("mcp-backups")),
            )

            val createPlan = service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR)
            assertEquals(SyncState.MISSING, createPlan.state)
            assertEquals(SyncOperationType.CREATE, createPlan.operationType)

            val created = service.execute(createPlan, allowUnmanagedOverwrite = false)
            assertTrue(created.changed)
            assertTrue(Files.readString(target).contains("flux-db-router"))
            assertEquals(SyncState.IN_SYNC, service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR).state)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一个中央 MCP 先同步到 Cursor，再同步到会补 `enabled=true` 的 Codex，随后 Codex 被
     * 用户改为不同命令，Claude 用户配置始终未创建。
     *
     * 预期：两种工具的协议表示不同但首次都显示已同步；实际命令漂移后 Codex 才显示有差异。任一
     * 工具配置损坏只让该工具变为无法判断，不影响其它工具，也不泄露解析异常中的潜在配置正文。
     */
    @Test
    fun `inspects all user mcp targets with server level canonical comparison`() {
        val temp = Files.createTempDirectory("ai-sync-user-mcp-inspection")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val importFile = temp.resolve("central-mcp.json")
            Files.writeString(importFile, """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""")
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
            )
            val imported = central.importMcpFileCandidate(central.prepareMcpFileImport(importFile).single())
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                backupsRoot = temp.resolve("skill-backups"),
                mcpWriter = McpSafeConfigurationWriter(backupRoot = temp.resolve("mcp-backups")),
            )

            // 通过正式执行器生成 Cursor 同步副本，确保测试格式与生产 writer 完全一致。
            service.execute(
                service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR),
                allowUnmanagedOverwrite = false,
            )
            service.execute(
                service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CODEX),
                allowUnmanagedOverwrite = false,
            )
            assertEquals(
                SyncState.IN_SYNC,
                service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CODEX).state,
                "Codex 显式 enabled=true 与中央未声明状态具有相同运行语义",
            )

            val initiallySynced = service.inspectMcpUserSyncStates()
            val initialStates = initiallySynced.statesByArtifact.getValue(imported.artifact.id)
            assertEquals(CentralUserMcpSyncState.SYNCED, initialStates[ToolType.CURSOR])
            assertEquals(CentralUserMcpSyncState.SYNCED, initialStates[ToolType.CODEX])
            assertEquals(CentralUserMcpSyncState.NOT_SYNCED, initialStates[ToolType.CLAUDE])

            val codexTarget = userHome.resolve(".codex/config.toml")
            Files.writeString(codexTarget, "[mcp_servers.docs]\ncommand = \"local-docs\"\n")

            val inspected = service.inspectMcpUserSyncStates()
            val states = inspected.statesByArtifact.getValue(imported.artifact.id)
            assertEquals(CentralUserMcpSyncState.SYNCED, states[ToolType.CURSOR])
            assertEquals(CentralUserMcpSyncState.DIFFERENT, states[ToolType.CODEX])
            assertEquals(CentralUserMcpSyncState.NOT_SYNCED, states[ToolType.CLAUDE])
            assertTrue(inspected.warnings.isEmpty())

            Files.writeString(userHome.resolve(".cursor/mcp.json"), "not-json secret-token")
            val unreadable = service.inspectMcpUserSyncStates()
            assertEquals(
                CentralUserMcpSyncState.UNAVAILABLE,
                unreadable.statesByArtifact.getValue(imported.artifact.id)[ToolType.CURSOR],
            )
            assertTrue(unreadable.warnings.single().startsWith("Cursor 用户级 MCP 配置暂时无法比较"))
            assertFalse(unreadable.warnings.single().contains("secret-token"))
            assertEquals(
                CentralUserMcpSyncState.DIFFERENT,
                unreadable.statesByArtifact.getValue(imported.artifact.id)[ToolType.CODEX],
            )
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：从“用户级发现”导入 Cursor envFile，并把唯一变量选择为 Windows 用户环境变量。
     * 预期：中央只保存同名 SecretRef；导入后的用户级状态、同步计划和显式中央对比都通过实时 dotenv
     * 投影视为一致，因此 UI 应显示“已同步”而不是“导入更新”；从用户发现或中央库发起的双向 Diff
     * 也必须给出相同结论。投影不得改写原 Cursor 配置或泄露值。
     */
    @Test
    fun `treats user discovered cursor envFile environment choice as synchronized after import`() {
        val temp = Files.createTempDirectory("ai-sync-user-discovery-env-file-equivalence")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val cursorConfig = Files.createDirectories(userHome.resolve(".cursor")).resolve("mcp.json")
            Files.writeString(
                cursorConfig,
                """{"mcpServers":{"sonarqube":{"command":"java","envFile":".env"}}}""",
            )
            Files.writeString(userHome.resolve(".env"), "SONAR_TOKEN=must-stay-outside-central")
            val source = UserConfigurationArtifact(
                name = "sonarqube",
                type = ArtifactType.MCP,
                tools = setOf(ToolType.CURSOR),
                path = cursorConfig,
                contentFingerprint = null,
                metadata = mapOf("mcp.transport" to "STDIO", "mcp.warningCount" to "0"),
                recognitionReason = "测试用户级 Cursor envFile 来源",
            )
            val environmentValues = mutableMapOf<String, String>()
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                userEnvironmentVariableStore = object : com.ttxp.aisync.infrastructure.UserEnvironmentVariableStore {
                    override fun read(name: String): String? = environmentValues[name]
                    override fun write(name: String, value: String) { environmentValues[name] = value }
                    override fun remove(name: String) { environmentValues.remove(name) }
                },
            )
            val imported = central.importUserMcp(
                source = source,
                userHome = userHome,
                envFileChoices = mapOf("SONAR_TOKEN" to McpEnvFileValueChoice.USER_ENVIRONMENT),
            )
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                backupsRoot = temp.resolve("backups"),
                mcpWriter = McpSafeConfigurationWriter(backupRoot = temp.resolve("mcp-backups")),
            )

            val managed = central.listManagedMcps().single()
            assertEquals("must-stay-outside-central", environmentValues["SONAR_TOKEN"])
            assertTrue("envFile" !in requireNotNull(managed.server).unknownFields)
            assertFalse(
                Files.readString(requireNotNull(managed.activeRevision).storagePath.resolve("mcp.json"))
                    .contains("must-stay-outside-central"),
            )
            assertTrue(Files.readString(cursorConfig).contains("\"envFile\":\".env\""))
            assertEquals(
                CentralUserMcpSyncState.SYNCED,
                service.inspectMcpUserSyncStates().statesByArtifact.getValue(imported.artifact.id)[ToolType.CURSOR],
            )
            val plan = service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CURSOR)
            assertEquals(SyncState.IN_SYNC, plan.state)
            assertEquals(SyncOperationType.NO_CHANGE, plan.operationType)
            assertTrue(central.compareUserMcpWithCentral(source, userHome).differences.isEmpty())
            assertTrue(central.compareCentralMcpWithUser(imported.artifact.id, source, userHome).differences.isEmpty())
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 MCP 从 Cursor 导入并携带 `envFile`，用户把变量明确选择为 Windows 用户环境变量；
     * Codex 用户配置中仍存在一份旧式 envFile 配置，Claude 用户配置缺失。
     *
     * 预期：中央 Revision 已转换成三端 SecretRef，不再携带 Cursor 专属字段；三端都可同步。旧 Codex
     * 配置与转换后中央内容有差异，可经用户明确接管后改写成 Codex 原生 env_vars。
     */
    @Test
    fun `uses interactive envFile choice before comparing user targets`() {
        val temp = Files.createTempDirectory("ai-sync-user-mcp-env-file")
        try {
            val userHome = Files.createDirectories(temp.resolve("user"))
            val importFile = temp.resolve("cursor-mcp.json")
            Files.writeString(temp.resolve(".env"), "SONAR_TOKEN=must-not-enter-central")
            Files.writeString(
                importFile,
                """{"mcpServers":{"sonarqube":{"command":"java","envFile":".env"}}}""",
            )
            val central = CentralArtifactService(
                repository = SqliteCentralArtifactRepository(SqliteDatabase(temp.resolve("data/sync.db"))),
                storage = CentralRegistryStorage(temp.resolve("registry")),
                userEnvironmentVariableStore = object : com.ttxp.aisync.infrastructure.UserEnvironmentVariableStore {
                    private val values = mutableMapOf<String, String>()
                    override fun read(name: String): String? = values[name]
                    override fun write(name: String, value: String) { values[name] = value }
                    override fun remove(name: String) { values.remove(name) }
                },
            )
            val imported = central.importMcpFileCandidate(
                central.prepareMcpFileImport(importFile).single(),
                mapOf("SONAR_TOKEN" to com.ttxp.aisync.domain.McpEnvFileValueChoice.USER_ENVIRONMENT),
            )
            val codexTarget = userHome.resolve(".codex/config.toml")
            Files.createDirectories(codexTarget.parent)
            Files.writeString(
                codexTarget,
                """[mcp_servers.sonarqube]
command = "java"
envFile = ".env"
""",
            )
            val service = CentralUserConfigurationSyncService(
                centralArtifactService = central,
                userHome = userHome,
                backupsRoot = temp.resolve("skill-backups"),
                mcpWriter = McpSafeConfigurationWriter(backupRoot = temp.resolve("mcp-backups")),
            )

            val managed = central.listManagedMcps().single()
            assertEquals(ToolType.entries.toSet(), managed.supportedTools)
            assertTrue("envFile" !in requireNotNull(managed.server).unknownFields)
            assertEquals(
                "SONAR_TOKEN",
                (requireNotNull(managed.server).environment.getValue("SONAR_TOKEN") as com.ttxp.aisync.domain.McpConfigValue.Secret)
                    .reference.sourceKey,
            )
            assertFalse(String(Files.readAllBytes(requireNotNull(managed.activeRevision).storagePath.resolve("mcp.json"))).contains("must-not-enter-central"))

            val states = service.inspectMcpUserSyncStates().statesByArtifact.getValue(imported.artifact.id)
            assertEquals(CentralUserMcpSyncState.NOT_SYNCED, states[ToolType.CURSOR])
            assertEquals(CentralUserMcpSyncState.DIFFERENT, states[ToolType.CODEX])
            assertEquals(CentralUserMcpSyncState.NOT_SYNCED, states[ToolType.CLAUDE])

            val codexPlan = service.plan(imported.artifact.id, ArtifactType.MCP, ToolType.CODEX)
            assertEquals(SyncState.UNMANAGED, codexPlan.state)
            assertTrue(codexPlan.executionSupported)
            service.execute(codexPlan, allowUnmanagedOverwrite = true)
            assertTrue(Files.readString(codexTarget).contains("env_vars = [\"SONAR_TOKEN\"]"))
            assertFalse(Files.readString(codexTarget).contains("envFile"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
