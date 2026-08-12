package com.ttxp.aisync.infrastructure.database

import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 1.0.0 正式首版能从单一 V1 基线初始化数据库，并保护已安装脚本的不可变性。 */
class DatabaseMigrationTest {
    /**
     * 场景：在完全空白目录首次打开 1.0.0 应用数据库。
     * 预期：只安装最终 V1；所有业务表和约束完整，且 V1 历史行直接包含 SHA-256。
     */
    @Test
    fun `initializes complete schema from the single v1 baseline`() {
        val temp = Files.createTempDirectory("ai-sync-initial-schema-test")
        try {
            val database = SqliteDatabase(temp.resolve("sync.db"))
            assertEquals(1, database.schemaVersion())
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
                    statement.executeQuery("SELECT version, checksum FROM schema_history ORDER BY version").use { result ->
                        buildList {
                            while (result.next()) add(result.getInt("version") to result.getString("checksum"))
                        }
                    }
                }
                assertEquals(1, migrationChecksums.size)
                assertEquals(1, migrationChecksums.single().first)
                assertEquals(64, migrationChecksums.single().second.length)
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
}
