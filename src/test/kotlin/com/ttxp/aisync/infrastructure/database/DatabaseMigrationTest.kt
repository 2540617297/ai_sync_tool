package com.ttxp.aisync.infrastructure.database

import java.nio.file.Files
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证正式 V1 基线与后续连续迁移能初始化、升级数据库，并保护已安装脚本的不可变性。 */
class DatabaseMigrationTest {
    /**
     * 场景：在完全空白目录首次打开 1.0.5 应用数据库。
     * 预期：直接使用 B4 完整基线；所有业务表完整，V1～V4 历史连续且包含原迁移 SHA-256，
     * 实际安装版本记录当前程序版本而不是 B4 首次发布版本。
     */
    @Test
    fun `initializes complete schema through the latest migration`() {
        val temp = Files.createTempDirectory("ai-sync-initial-schema-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            assertEquals(4, database.schemaVersion())
            database.connect().use { connection ->
                val tables = connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { result ->
                        buildSet { while (result.next()) add(result.getString("name")) }
                    }
                }
                assertTrue(
                    tables.containsAll(
                        setOf(
                            "project", "artifact", "subscription", "sync_baseline", "rule_artifact_metadata",
                            "sync_job", "sync_execution", "ai_recognition_run", "recognized_asset",
                            "recognized_asset_member", "recognized_asset_dependency", "project_ai_access_policy",
                            "project_ai_asset_decision", "mcp_removal_audit", "skill_removal_audit",
                            "user_skill_sync_audit", "user_mcp_sync_audit", "user_rule_sync_audit",
                            "schema_baseline_history",
                        ),
                    ),
                )
                assertFalse("recognized_asset_relation" in tables)
                assertFalse("recognized_relation_evidence" in tables)

                val ruleMetadataColumns = tableColumns(connection, "rule_artifact_metadata")
                assertEquals(setOf("artifact_id", "title", "rule_kind", "updated_at"), ruleMetadataColumns)
                val executionColumns = tableColumns(connection, "sync_execution")
                assertTrue(
                    executionColumns.containsAll(
                        setOf("manifest_path", "rollback_metadata_captured", "installed_container_hash"),
                    ),
                )
                assertTrue("source_kind" in tableColumns(connection, "recognized_asset_dependency"))
                assertTrue(
                    listOf("project_id", "artifact_id", "target_tool", "target_relative_path") in
                        subscriptionUniqueIndexColumns(connection),
                )

                val migrationChecksums = connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "SELECT version, checksum, introduced_in_app_version, installed_by_app_version, " +
                            "installation_type FROM schema_history ORDER BY version",
                    ).use { result ->
                        buildList {
                            while (result.next()) {
                                add(
                                    listOf(
                                        result.getInt("version").toString(),
                                        result.getString("checksum"),
                                        result.getString("introduced_in_app_version"),
                                        result.getString("installed_by_app_version"),
                                        result.getString("installation_type"),
                                    ),
                                )
                            }
                        }
                    }
                }
                assertEquals(listOf("1", "2", "3", "4"), migrationChecksums.map { it[0] })
                assertTrue(migrationChecksums.all { row -> row[1].length == 64 })
                assertEquals(listOf("1.0.0", "1.0.2", "1.0.2", "1.0.4"), migrationChecksums.map { it[2] })
                assertTrue(migrationChecksums.all { row -> row[3] == "1.0.5" && row[4] == "BASELINE" })
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT version, checksum FROM schema_baseline_history").use { result ->
                        assertTrue(result.next())
                        assertEquals(4, result.getInt("version"))
                        assertEquals(64, result.getString("checksum").length)
                    }
                }
            }
            // 重复启动只能校验同一冻结基线和迁移前缀，不得再次执行 DDL 或增加历史行。
            val reopened = SqliteDatabase(database.databasePath)
            reopened.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT COUNT(*) FROM schema_history").use { result ->
                        assertTrue(result.next())
                        assertEquals(4, result.getInt(1))
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM schema_baseline_history").use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：现有 V1.0.1 数据库只安装冻结 V1，随后使用包含 V2～V4 的 V1.0.5 当前程序打开。
     * 预期：不使用空库基线，只依次追加 Skill/MCP/Rule 用户审计；V1 实际安装版本不被伪造。
     */
    @Test
    fun `upgrades an installed v1 database by appending user skill sync audit`() {
        val temp = Files.createTempDirectory("ai-sync-v1-to-v2-test")
        try {
            val databasePath = temp.resolve("sync.db")
            installLegacyV1Database(databasePath)

            val upgraded = SqliteDatabase(databasePath)
            assertEquals(4, upgraded.schemaVersion())
            upgraded.connect().use { connection ->
                val tables = connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { result ->
                        buildSet { while (result.next()) add(result.getString("name")) }
                    }
                }
                assertTrue("user_skill_sync_audit" in tables)
                assertTrue("user_mcp_sync_audit" in tables)
                assertTrue("user_rule_sync_audit" in tables)
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "SELECT version, installed_by_app_version, installation_type FROM schema_history ORDER BY version",
                    ).use { result ->
                        val rows = buildList {
                            while (result.next()) {
                                add(Triple(result.getInt(1), result.getString(2), result.getString(3)))
                            }
                        }
                        assertEquals(
                            listOf(
                                // V1.0.1 的旧四列表没有实际安装版本，升级不能凭空猜测；首次发布版本
                                // 可以由冻结迁移定义可靠回填。
                                Triple(1, null, "MIGRATION"),
                                // V2/V3 首次发布于 1.0.2，V4 首次发布于 1.0.4；本数据库由当前
                                // 1.0.5 应用实际执行这些迁移，两类版本事实不能混淆。
                                Triple(2, "1.0.5", "MIGRATION"),
                                Triple(3, "1.0.5", "MIGRATION"),
                                Triple(4, "1.0.5", "MIGRATION"),
                            ),
                            rows,
                        )
                    }
                    statement.executeQuery(
                        "SELECT introduced_in_app_version FROM schema_history WHERE version = 1",
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals("1.0.0", result.getString(1))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：V1.0.3 的空库已通过 B3 完整基线安装 V1～V3，随后由 V1.0.5 打开。
     * 预期：保留 B3 基线历史与原迁移校验和，只把 V4 作为 MIGRATION 追加；绝不会因为
     * 当前已提供 B4 就重建或覆盖旧库。
     */
    @Test
    fun `upgrades a v1 0 3 b3 database by appending v4 without replacing its baseline`() {
        val temp = Files.createTempDirectory("ai-sync-b3-to-v4-test")
        try {
            val databasePath = temp.resolve("sync.db")
            val v1_0_3Migrator = DatabaseMigrator(
                migrations = listOf(
                    Migration(1, "initial application schema", "/db/migration/V1__initial_schema.sql", "1.0.0"),
                    Migration(2, "user skill sync audit", "/db/migration/V2__user_skill_sync_audit.sql", "1.0.2"),
                    Migration(3, "user mcp sync audit", "/db/migration/V3__user_mcp_sync_audit.sql", "1.0.2"),
                ),
                baselines = listOf(
                    DatabaseBaseline(
                        3,
                        "application 1.0.2 complete schema",
                        "/db/baseline/B3__app_1_0_2_full_schema.sql",
                        "1.0.2",
                    ),
                ),
                installedByAppVersion = "1.0.3",
            )
            assertEquals(3, SqliteDatabase(databasePath, v1_0_3Migrator).schemaVersion())

            val upgraded = SqliteDatabase(databasePath)
            assertEquals(4, upgraded.schemaVersion())
            upgraded.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "SELECT version, installation_type, installed_by_app_version " +
                            "FROM schema_history ORDER BY version",
                    ).use { result ->
                        val rows = buildList {
                            while (result.next()) {
                                add(Triple(result.getInt(1), result.getString(2), result.getString(3)))
                            }
                        }
                        assertEquals(
                            listOf(
                                Triple(1, "BASELINE", "1.0.3"),
                                Triple(2, "BASELINE", "1.0.3"),
                                Triple(3, "BASELINE", "1.0.3"),
                                Triple(4, "MIGRATION", "1.0.5"),
                            ),
                            rows,
                        )
                    }
                    statement.executeQuery("SELECT version FROM schema_baseline_history").use { result ->
                        assertTrue(result.next())
                        assertEquals(3, result.getInt(1))
                        assertFalse(result.next())
                    }
                    statement.executeQuery(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'user_rule_sync_audit'",
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：开发机或先行安装已经执行 V2，并在 Skill 审计表中保存一条正式记录。
     * 预期：当前程序追加 V3/V4，原 V2 行和校验和保持不变，不能因启用 B3 而重建数据库。
     */
    @Test
    fun `upgrades an installed v2 database to v3 without using complete baseline`() {
        val temp = Files.createTempDirectory("ai-sync-v2-to-v3-test")
        try {
            val databasePath = temp.resolve("sync.db")
            val v2Migrator = DatabaseMigrator(
                migrations = listOf(
                    Migration(1, "initial application schema", "/db/migration/V1__initial_schema.sql", "1.0.0"),
                    Migration(2, "user skill sync audit", "/db/migration/V2__user_skill_sync_audit.sql", "1.0.2"),
                ),
                baselines = emptyList(),
                installedByAppVersion = "1.0.2",
            )
            val v2Database = SqliteDatabase(databasePath, v2Migrator)
            v2Database.connect().use { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO user_skill_sync_audit(
                        id, batch_id, artifact_id, active_version_id, skill_name, target_tool, target_path,
                        operation_type, expected_central_hash, status, created_at
                    ) VALUES ('keep-v2', 'batch', 'artifact', 'version', 'skill', 'CODEX', 'target',
                        'CREATE', 'safe-hash', 'SUCCEEDED', '2026-08-20T00:00:00Z')
                    """.trimIndent(),
                ).use { statement -> statement.executeUpdate() }
            }

            val upgraded = SqliteDatabase(databasePath)

            assertEquals(4, upgraded.schemaVersion())
            upgraded.connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT COUNT(*) FROM user_skill_sync_audit WHERE id = 'keep-v2'").use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM user_mcp_sync_audit").use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1))
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM user_rule_sync_audit").use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1))
                    }
                    statement.executeQuery("SELECT COUNT(*) FROM schema_baseline_history").use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：同一版本分别通过 B4 完整基线，以及 V1→V4 连续迁移创建。
     * 预期：除迁移器历史表外，所有业务表、索引和触发器的最终 SQLite DDL 完全一致。
     */
    @Test
    fun `complete baseline matches incremental migration schema`() {
        val temp = Files.createTempDirectory("ai-sync-baseline-parity-test")
        try {
            val baselineDatabase = SqliteDatabase(temp.resolve("baseline.db"))
            val incrementalMigrator = DatabaseMigrator(
                migrations = listOf(
                    Migration(1, "initial application schema", "/db/migration/V1__initial_schema.sql", "1.0.0"),
                    Migration(2, "user skill sync audit", "/db/migration/V2__user_skill_sync_audit.sql", "1.0.2"),
                    Migration(3, "user mcp sync audit", "/db/migration/V3__user_mcp_sync_audit.sql", "1.0.2"),
                    Migration(4, "user rule sync audit", "/db/migration/V4__user_rule_sync_audit.sql", "1.0.4"),
                ),
                baselines = emptyList(),
                installedByAppVersion = "1.0.2",
            )
            val incrementalDatabase = SqliteDatabase(temp.resolve("incremental.db"), incrementalMigrator)

            assertEquals(schemaObjects(incrementalDatabase), schemaObjects(baselineDatabase))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：V5 在创建一张探针表后遇到 SQL 语法错误。
     * 预期：整条迁移和历史行同时回滚，数据库继续停留在 V4，不能残留半升级表。
     */
    @Test
    fun `rolls back schema and history when one migration command fails`() {
        val temp = Files.createTempDirectory("ai-sync-migration-rollback-test")
        try {
            val databasePath = temp.resolve("sync.db")
            SqliteDatabase(databasePath)
            val failingMigrator = DatabaseMigrator(
                migrations = listOf(
                    Migration(1, "initial application schema", "/db/migration/V1__initial_schema.sql", "1.0.0"),
                    Migration(2, "user skill sync audit", "/db/migration/V2__user_skill_sync_audit.sql", "1.0.2"),
                    Migration(3, "user mcp sync audit", "/db/migration/V3__user_mcp_sync_audit.sql", "1.0.2"),
                    Migration(4, "user rule sync audit", "/db/migration/V4__user_rule_sync_audit.sql", "1.0.4"),
                    Migration(5, "failing test migration", "/db/migration/V4__failing_test_migration.sql", "1.0.4"),
                ),
                baselines = listOf(
                    DatabaseBaseline(
                        3,
                        "application 1.0.2 complete schema",
                        "/db/baseline/B3__app_1_0_2_full_schema.sql",
                        "1.0.2",
                    ),
                ),
                installedByAppVersion = "1.0.2",
            )

            assertFailsWith<Exception> { SqliteDatabase(databasePath, failingMigrator) }

            DriverManager.getConnection("jdbc:sqlite:${databasePath.toAbsolutePath().normalize()}").use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_history").use { result ->
                        assertTrue(result.next())
                        assertEquals(4, result.getInt(1))
                    }
                    statement.executeQuery(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'migration_transaction_probe'",
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1))
                    }
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：数据库记录了当前程序未声明的未来结构版本。
     * 预期：当前应用在访问业务表前明确拒绝打开，不跳过未知回填。
     */
    @Test
    fun `rejects unknown future schema versions`() {
        val temp = Files.createTempDirectory("ai-sync-unknown-schema-test")
        try {
            val databasePath = temp.resolve("sync.db")
            Class.forName("org.sqlite.JDBC")
            DriverManager.getConnection("jdbc:sqlite:${databasePath.toAbsolutePath().normalize()}").use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute(
                        "CREATE TABLE schema_history(" +
                            "version INTEGER PRIMARY KEY, description TEXT NOT NULL, installed_at TEXT NOT NULL, " +
                            "checksum TEXT NOT NULL)",
                    )
                }
                connection.prepareStatement("INSERT INTO schema_history VALUES (?, ?, ?, ?)").use { statement ->
                    statement.setInt(1, 99)
                    statement.setString(2, "future")
                    statement.setString(3, "2026-08-02T00:00:00Z")
                    statement.setString(4, "a".repeat(64))
                    statement.executeUpdate()
                }
            }

            val error = assertFailsWith<IllegalStateException> { SqliteDatabase(databasePath) }
            assertTrue(error.message.orEmpty().contains("禁止用旧版本打开新数据库"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：首版 V1 历史行的 checksum 被人工破坏，等价于安装包误改了已发布基线。
     * 预期：应用在仓储访问前停止启动，避免同一版本号对应不同数据库结构。
     */
    @Test
    fun `rejects tampered migration checksum`() {
        val temp = Files.createTempDirectory("ai-sync-migration-checksum-test")
        try {
            val databasePath = temp.resolve("sync.db")
            SqliteDatabase(databasePath).connect().use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("UPDATE schema_history SET checksum = 'tampered' WHERE version = 1")
                }
            }

            val error = assertFailsWith<IllegalStateException> { SqliteDatabase(databasePath) }
            assertTrue(error.message.orEmpty().contains("内置脚本已被改写"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 读取表的精确列集合；测试拒绝仅因 SQL 查询未使用旧列就误判为已经删除结构。 */
    private fun tableColumns(connection: Connection, tableName: String): Set<String> {
        val escapedName = tableName.replace("'", "''")
        return connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA table_info('$escapedName')").use { result ->
                buildSet { while (result.next()) add(result.getString("name")) }
            }
        }
    }

    /** 读取订阅唯一索引的有序列签名，不依赖 SQLite 自动生成的索引名称。 */
    private fun subscriptionUniqueIndexColumns(connection: Connection): Set<List<String>> {
        val names = connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA index_list('subscription')").use { result ->
                buildList { while (result.next()) if (result.getInt("unique") == 1) add(result.getString("name")) }
            }
        }
        return names.mapTo(linkedSetOf()) { name ->
            val escapedName = name.replace("'", "''")
            connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA index_info('$escapedName')").use { result ->
                    buildList { while (result.next()) add(result.getString("name")) }
                }
            }
        }
    }

    /** 读取业务 SQLite 对象的规范 DDL；迁移器自己的历史表由其它断言单独验证。 */
    private fun schemaObjects(database: SqliteDatabase): List<Triple<String, String, String>> =
        database.connect().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT type, name, COALESCE(sql, '') AS ddl FROM sqlite_master " +
                        "WHERE name NOT IN ('schema_history', 'schema_baseline_history') " +
                        "AND name NOT LIKE 'sqlite_%' ORDER BY type, name",
                ).use { result ->
                    buildList {
                        while (result.next()) {
                            add(Triple(result.getString("type"), result.getString("name"), result.getString("ddl")))
                        }
                    }
                }
            }
        }

    /**
     * 使用正式 V1 SQL 和当时发布的四列 schema_history 创建真实旧库夹具。
     *
     * 不能调用当前 [DatabaseMigrator] 代替，因为当前迁移器会提前创建新版元数据列，无法证明
     * V1.0.1 用户现场能够原地补列升级。
     */
    private fun installLegacyV1Database(databasePath: java.nio.file.Path) {
        Class.forName("org.sqlite.JDBC")
        val bytes = javaClass.getResourceAsStream("/db/migration/V1__initial_schema.sql")
            ?.use { input -> input.readBytes() }
            ?: error("测试缺少冻结 V1 迁移资源")
        val checksum = MessageDigest.getInstance("SHA-256")
            .digest(
                bytes.toString(Charsets.UTF_8)
                    .replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .toByteArray(Charsets.UTF_8),
            )
            .joinToString("") { byte -> "%02x".format(byte) }
        DriverManager.getConnection("jdbc:sqlite:${databasePath.toAbsolutePath().normalize()}").use { connection ->
            connection.autoCommit = false
            try {
                connection.createStatement().use { statement ->
                    statement.execute(
                        "CREATE TABLE schema_history(" +
                            "version INTEGER PRIMARY KEY, description TEXT NOT NULL, installed_at TEXT NOT NULL, " +
                            "checksum TEXT NOT NULL)",
                    )
                }
                bytes.toString(Charsets.UTF_8)
                    .split(';')
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .forEach { command ->
                        connection.createStatement().use { statement -> statement.execute(command) }
                    }
                connection.prepareStatement(
                    "INSERT INTO schema_history(version, description, installed_at, checksum) VALUES (1, ?, ?, ?)",
                ).use { statement ->
                    statement.setString(1, "initial application schema")
                    statement.setString(2, "2026-08-01T00:00:00Z")
                    statement.setString(3, checksum)
                    statement.executeUpdate()
                }
                connection.commit()
            } catch (error: Exception) {
                connection.rollback()
                throw error
            }
        }
    }
}
