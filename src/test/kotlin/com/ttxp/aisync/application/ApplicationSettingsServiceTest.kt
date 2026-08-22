package com.ttxp.aisync.application

import com.ttxp.aisync.domain.AppColorPreset
import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 验证新版设置服务的外观保存和中央 Skill 目录切换安全语义。
 *
 * 每个测试使用临时设置文件、SQLite 和 Skill 目录；不会读取或修改真实 `~/.ai-sync-tool`。
 */
class ApplicationSettingsServiceTest {
    /**
     * 场景：用户把 Codex Rule 目录改为项目内团队目录，并尝试保存父级跳转。
     * 预期：合法目录持久化且要求重启，非法目录在写设置文件前被拒绝。
     */
    @Test
    fun `codex rule directory update is persisted and traversal is rejected`() {
        val temp = createTempDirectory("ai-sync-codex-rule-directory")
        val current = ApplicationSettings(dataDirectory = temp.resolve("data"))
        AppPaths.initialize(current)
        try {
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(
                store = store,
                database = SqliteDatabase(temp.resolve("data/sync.db")),
            )

            val result = service.save(current.copy(codexRuleDirectory = ".team/codex-rules"))

            assertTrue(result.restartRequired)
            assertEquals(".team/codex-rules", store.load().codexRuleDirectory)
            assertFailsWith<IllegalArgumentException> {
                service.save(result.settings.copy(codexRuleDirectory = "../outside"))
            }
            assertEquals(".team/codex-rules", store.load().codexRuleDirectory)
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：用户修改 Cursor 用户级 Rule 插件名，并尝试输入含路径分隔符或大写字符的名称。
     * 预期：安全名称持久化且要求重启；非法名称在设置文件写入前被拒绝，已保存值保持不变。
     */
    @Test
    fun `cursor user rule plugin name update requires restart and rejects unsafe names`() {
        val temp = createTempDirectory("ai-sync-cursor-user-rule-plugin")
        val current = ApplicationSettings(dataDirectory = temp.resolve("data"))
        AppPaths.initialize(current)
        try {
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(
                store = store,
                database = SqliteDatabase(temp.resolve("data/sync.db")),
            )

            val result = service.save(current.copy(cursorUserRulePluginName = "team-user-rules"))

            assertTrue(result.restartRequired)
            assertEquals("team-user-rules", store.load().cursorUserRulePluginName)
            assertFailsWith<IllegalArgumentException> {
                service.save(result.settings.copy(cursorUserRulePluginName = "../TeamRules"))
            }
            assertEquals("team-user-rules", store.load().cursorUserRulePluginName)
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：应用数据目录使用默认派生的中央 Skill 根，用户只选择另一个应用数据目录。
     * 预期：服务只保存下次启动使用的定位指针，不复制中央 Skill、不创建新数据目录内容，也不改写
     * 旧 SQLite 的 working_path；因此切回旧数据目录时仍能恢复原有完整关系。
     */
    @Test
    fun `data directory update preserves old data root without implicit skill migration`() {
        val temp = createTempDirectory("ai-sync-data-root-switch")
        val oldDataRoot = temp.resolve("old-data")
        val newDataRoot = temp.resolve("new-data")
        val oldSkill = oldDataRoot.resolve("registry/local/skills/java-review")
        Files.createDirectories(oldSkill)
        Files.writeString(oldSkill.resolve("SKILL.md"), "---\nname: java-review\n---\n旧数据根中央正文。")
        Files.createDirectories(newDataRoot)

        val current = ApplicationSettings(dataDirectory = oldDataRoot)
        AppPaths.initialize(current)
        try {
            val database = SqliteDatabase(oldDataRoot.resolve("sync.db"))
            insertCentralSkill(database, oldSkill)
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(store = store, database = database)

            val result = service.save(current.copy(dataDirectory = newDataRoot))

            assertTrue(result.restartRequired)
            assertEquals(0, result.copiedSkillCount)
            assertEquals(newDataRoot.toAbsolutePath().normalize(), store.load().dataDirectory)
            assertTrue(Files.notExists(newDataRoot.resolve("registry/local/skills/java-review")))
            assertTrue(Files.notExists(newDataRoot.resolve("sync.db")))
            database.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT working_path FROM artifact WHERE id = 'skill-1'").use { rows ->
                        assertTrue(rows.next())
                        assertEquals(oldSkill.toAbsolutePath().normalize().toString(), rows.getString(1))
                    }
                }
            }
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：已有 Codex Skill 订阅和成功基线，用户把项目目标根从默认 `.codex/skills` 切换为
     * `.agents/skills`。
     * 预期：设置保存要求重启；新设置目标新增独立绑定，项目中真实存在的 `.codex/skills` 绑定和
     * 基线继续保留，两边后续都会同步；项目文件不由设置服务移动或删除。
     */
    @Test
    fun `codex skill directory update keeps existing target and adds configured target`() {
        val temp = createTempDirectory("ai-sync-codex-skill-directory")
        val dataRoot = temp.resolve("data")
        val centralSkillRoot = temp.resolve("central-skills")
        val centralSkill = centralSkillRoot.resolve("java-review")
        val projectRoot = temp.resolve("project")
        val existingProjectSkill = projectRoot.resolve(".codex/skills/java-review/SKILL.md")
        Files.createDirectories(centralSkill)
        Files.writeString(centralSkill.resolve("SKILL.md"), "---\nname: java-review\n---\n中央版本。")
        Files.createDirectories(existingProjectSkill.parent)
        Files.writeString(existingProjectSkill, "项目现有版本。")

        val current = ApplicationSettings(
            dataDirectory = dataRoot,
            skillWorkingDirectory = centralSkillRoot,
            codexSkillDirectory = CodexSkillDirectory.DOT_CODEX,
        )
        AppPaths.initialize(current)
        try {
            val database = SqliteDatabase(dataRoot.resolve("sync.db"))
            insertSkillSubscriptionFixture(
                database = database,
                projectRoot = projectRoot,
                workingPath = centralSkill,
                targetTool = ToolType.CODEX,
                targetRelativePath = ".codex/skills/java-review",
            )
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(store = store, database = database)

            val result = service.save(current.copy(codexSkillDirectory = CodexSkillDirectory.DOT_AGENTS))

            assertTrue(result.restartRequired)
            assertEquals(2, result.retargetedCodexSkillSubscriptionCount)
            assertEquals(CodexSkillDirectory.DOT_AGENTS, store.load().codexSkillDirectory)
            assertTrue(Files.isRegularFile(existingProjectSkill))
            assertEquals("项目现有版本。", Files.readString(existingProjectSkill))
            database.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "SELECT target_relative_path FROM subscription WHERE project_id = 'project-1' ORDER BY target_relative_path",
                    ).use { rows ->
                        val paths = buildList { while (rows.next()) add(rows.getString(1)) }
                        assertEquals(listOf(".agents/skills/java-review", ".codex/skills/java-review"), paths)
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM sync_baseline WHERE subscription_id = 'subscription-1'").use { rows ->
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt(1), "未换物理路径的旧绑定应保留可信基线")
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM sync_baseline").use { rows ->
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt(1), "新增设置目标在首次确认同步前不能伪造基线")
                    }
                }
            }
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：已有 Cursor Skill 订阅和成功基线，用户把项目主目标从 `.cursor/skills` 切换为
     * `.agents/skills`。
     * 预期：保存要求重启；新主目标新增独立绑定，项目中真实存在的旧 Cursor 副本及其基线继续保留；
     * 设置服务不移动、不覆盖项目文件。
     */
    @Test
    fun `cursor skill directory update keeps existing target and adds configured target`() {
        val temp = createTempDirectory("ai-sync-cursor-skill-directory")
        val dataRoot = temp.resolve("data")
        val centralSkillRoot = temp.resolve("central-skills")
        val centralSkill = centralSkillRoot.resolve("java-review")
        val projectRoot = temp.resolve("project")
        val existingProjectSkill = projectRoot.resolve(".cursor/skills/java-review/SKILL.md")
        Files.createDirectories(centralSkill)
        Files.writeString(centralSkill.resolve("SKILL.md"), "---\nname: java-review\n---\n中央版本。")
        Files.createDirectories(existingProjectSkill.parent)
        Files.writeString(existingProjectSkill, "Cursor 项目现有版本。")

        val current = ApplicationSettings(
            dataDirectory = dataRoot,
            skillWorkingDirectory = centralSkillRoot,
            cursorSkillDirectory = CursorSkillDirectory.DOT_CURSOR,
        )
        AppPaths.initialize(current)
        try {
            val database = SqliteDatabase(dataRoot.resolve("sync.db"))
            insertSkillSubscriptionFixture(
                database = database,
                projectRoot = projectRoot,
                workingPath = centralSkill,
                targetTool = ToolType.CURSOR,
                targetRelativePath = ".cursor/skills/java-review",
            )
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(store = store, database = database)

            val result = service.save(current.copy(cursorSkillDirectory = CursorSkillDirectory.DOT_AGENTS))

            assertTrue(result.restartRequired)
            assertEquals(2, result.retargetedCursorSkillSubscriptionCount)
            assertEquals(CursorSkillDirectory.DOT_AGENTS, store.load().cursorSkillDirectory)
            assertEquals("Cursor 项目现有版本。", Files.readString(existingProjectSkill))
            database.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "SELECT target_relative_path FROM subscription WHERE project_id = 'project-1' ORDER BY target_relative_path",
                    ).use { rows ->
                        val paths = buildList { while (rows.next()) add(rows.getString(1)) }
                        assertEquals(listOf(".agents/skills/java-review", ".cursor/skills/java-review"), paths)
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM sync_baseline").use { rows ->
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt(1), "新增 Cursor 主目标在首次确认同步前不能伪造基线")
                    }
                }
            }
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：只调整字号和主题色。
     * 预期：不复制目录、不要求重启，设置文件立即保存新外观。
     */
    @Test
    fun `appearance only update does not require restart`() {
        val temp = createTempDirectory("ai-sync-appearance")
        val current = ApplicationSettings(
            dataDirectory = temp.resolve("data"),
            skillWorkingDirectory = temp.resolve("skills"),
        )
        AppPaths.initialize(current)
        try {
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(
                store = store,
                database = SqliteDatabase(temp.resolve("data").resolve("sync.db")),
            )

            val result = service.save(
                current.copy(
                    textScalePercent = 113,
                    colorPreset = AppColorPreset.TEAL,
                ),
            )

            assertEquals(false, result.restartRequired)
            assertEquals(0, result.copiedSkillCount)
            assertEquals(113, store.load().textScalePercent)
            assertEquals(AppColorPreset.TEAL, store.load().colorPreset)
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：用户连续拖动到三个不同百分比，并在每次松开滑杆时保存。
     * 预期：每次调用均不要求重启，最终持久化值严格等于最后一次滑杆位置。
     */
    @Test
    fun `consecutive appearance updates persist the latest selection`() {
        val temp = createTempDirectory("ai-sync-appearance-sequence")
        val current = ApplicationSettings(
            dataDirectory = temp.resolve("data"),
            skillWorkingDirectory = temp.resolve("skills"),
        )
        AppPaths.initialize(current)
        try {
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(
                store = store,
                database = SqliteDatabase(temp.resolve("data").resolve("sync.db")),
            )

            listOf(86, 104, 117).forEach { percent ->
                val result = service.save(service.load().copy(textScalePercent = percent))
                assertEquals(false, result.restartRequired)
            }

            assertEquals(117, store.load().textScalePercent)
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 场景：已有一条登记中央 Skill，用户把平铺工作根切换到其它目录。
     * 预期：正文复制后 Hash 不变、旧目录保留、SQLite working_path 整批切到新根，并要求重启。
     */
    @Test
    fun `skill directory update copies content and rebinds database path`() {
        val temp = createTempDirectory("ai-sync-skill-relocation")
        val dataRoot = temp.resolve("data")
        val oldSkillRoot = temp.resolve("old-skills")
        val newSkillRoot = temp.resolve("new-skills")
        val oldSkill = oldSkillRoot.resolve("java-review")
        Files.createDirectories(oldSkill.resolve("scripts"))
        Files.writeString(oldSkill.resolve("SKILL.md"), "---\nname: java-review\n---\n检查代码。")
        Files.writeString(oldSkill.resolve("scripts").resolve("check.ps1"), "Write-Output 'ok'")

        val current = ApplicationSettings(
            dataDirectory = dataRoot,
            skillWorkingDirectory = oldSkillRoot,
        )
        AppPaths.initialize(current)
        try {
            val database = SqliteDatabase(dataRoot.resolve("sync.db"))
            insertCentralSkill(database, oldSkill)
            val store = ApplicationSettingsStore(temp.resolve("settings.properties"))
            store.save(current)
            val service = ApplicationSettingsService(store = store, database = database)

            val result = service.save(current.copy(skillWorkingDirectory = newSkillRoot))

            assertTrue(result.restartRequired)
            assertEquals(1, result.copiedSkillCount)
            assertTrue(Files.exists(oldSkill.resolve("SKILL.md")))
            assertEquals(
                Files.readString(oldSkill.resolve("SKILL.md")),
                Files.readString(newSkillRoot.resolve("java-review").resolve("SKILL.md")),
            )
            database.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT working_path FROM artifact WHERE id = 'skill-1'").use { resultSet ->
                        assertTrue(resultSet.next())
                        assertEquals(
                            newSkillRoot.resolve("java-review").toAbsolutePath().normalize().toString(),
                            resultSet.getString(1),
                        )
                    }
                }
            }
            assertEquals(newSkillRoot.toAbsolutePath().normalize(), store.load().skillWorkingDirectory)
        } finally {
            AppPaths.initialize(ApplicationSettings())
        }
    }

    /**
     * 为目录迁移测试插入一条最小合法 central Skill。
     *
     * 该夹具只验证 working_path 重绑定，不创建 Revision 或订阅；active_version_id 合法为空。
     */
    private fun insertCentralSkill(database: SqliteDatabase, workingPath: java.nio.file.Path) {
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO artifact(
                    id, namespace, type, name, normalized_name, storage_key, working_path,
                    last_refreshed_at, active_version_id, created_at, updated_at
                ) VALUES (?, 'LOCAL', 'SKILL', ?, ?, ?, ?, ?, NULL, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                val now = Instant.now().toString()
                statement.setString(1, "skill-1")
                statement.setString(2, "java-review")
                statement.setString(3, "java-review")
                statement.setString(4, "skill-java-review")
                statement.setString(5, workingPath.toAbsolutePath().normalize().toString())
                statement.setString(6, now)
                statement.setString(7, now)
                statement.setString(8, now)
                statement.executeUpdate()
            }
        }
    }

    /**
     * 为工具目录切换测试创建项目、ACTIVE Skill、订阅和成功基线的完整最小关系。
     * 所有 ID 与 Hash 都是隔离测试常量，不读取真实项目，也不要求正文 Hash 与夹具字符串对应。
     *
     * @param database 临时 SQLite。
     * @param projectRoot 临时项目根。
     * @param workingPath 临时中央 Skill 工作目录。
     * @param targetTool 要创建订阅的 Codex 或 Cursor 工具。
     * @param targetRelativePath 与工具匹配的初始项目相对目标。
     */
    private fun insertSkillSubscriptionFixture(
        database: SqliteDatabase,
        projectRoot: java.nio.file.Path,
        workingPath: java.nio.file.Path,
        targetTool: ToolType,
        targetRelativePath: String,
    ) {
        require(targetTool == ToolType.CODEX || targetTool == ToolType.CURSOR) {
            "目录切换夹具只支持 Codex 或 Cursor：$targetTool"
        }
        database.connect().use { connection ->
            val now = Instant.now().toString()
            connection.autoCommit = false
            try {
                connection.prepareStatement(
                    """
                    INSERT INTO project(
                        id, name, root_path, workspace_path, build_system,
                        last_scanned_at, artifact_count, issue_count
                    ) VALUES ('project-1', 'project', ?, ?, 'UNKNOWN', NULL, 0, 0)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, projectRoot.toAbsolutePath().normalize().toString())
                    statement.setString(2, projectRoot.toAbsolutePath().normalize().toString())
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    """
                    INSERT INTO artifact(
                        id, namespace, type, name, normalized_name, storage_key, working_path,
                        last_refreshed_at, active_version_id, created_at, updated_at
                    ) VALUES ('skill-1', 'LOCAL', 'SKILL', 'java-review', 'java-review', 'skill-java-review', ?, ?, 'version-1', ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, workingPath.toAbsolutePath().normalize().toString())
                    statement.setString(2, now)
                    statement.setString(3, now)
                    statement.setString(4, now)
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    """
                    INSERT INTO artifact_version(
                        id, artifact_id, catalog_revision, content_hash, source_project_id,
                        source_path, storage_path, status, created_at
                    ) VALUES ('version-1', 'skill-1', 1, 'central-hash', NULL, NULL, ?, 'ACTIVE', ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, workingPath.toAbsolutePath().normalize().toString())
                    statement.setString(2, now)
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    """
                    INSERT INTO subscription(
                        id, project_id, artifact_id, target_tool, target_relative_path,
                        enabled, created_at, updated_at
                    ) VALUES ('subscription-1', 'project-1', 'skill-1', ?, ?, 1, ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, targetTool.name)
                    statement.setString(2, targetRelativePath)
                    statement.setString(3, now)
                    statement.setString(4, now)
                    statement.executeUpdate()
                }
                connection.prepareStatement(
                    """
                    INSERT INTO sync_baseline(
                        subscription_id, artifact_version_id, central_hash, target_hash, synced_at
                    ) VALUES ('subscription-1', 'version-1', 'central-hash', 'target-hash', ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, now)
                    statement.executeUpdate()
                }
                connection.commit()
            } catch (error: Exception) {
                connection.rollback()
                throw error
            } finally {
                connection.autoCommit = true
            }
        }
    }
}
