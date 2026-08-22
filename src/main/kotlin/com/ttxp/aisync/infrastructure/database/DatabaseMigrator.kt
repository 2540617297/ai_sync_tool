package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.infrastructure.ApplicationVersionProvider
import java.sql.Connection
import java.security.MessageDigest
import java.time.Instant

/**
 * 使用“冻结完整基线 + 只增不改迁移链”初始化或升级应用 SQLite 数据库。
 *
 * 1.0.0 正式首版只声明一个最终 V1 基线，不携带任何预发布数据库升级脚本。从正式版开始，
 * 后续结构变化必须追加新的迁移资源，禁止改写已发布的 V1。每个脚本的 SHA-256 会直接写入
 * [SCHEMA_HISTORY_TABLE]，后续版本若误改历史脚本，启动会在业务仓储读取数据前明确失败。
 *
 * 空数据库可以直接使用最新 B<N> 完整基线；已有正式数据库仍逐条执行缺失迁移，禁止用基线覆盖用户
 * 数据。迁移器只操作应用 SQLite 文件，不读取或修改任何被管理项目。每个脚本与历史记录在同一事务
 * 内提交，任一 SQL 失败都会整体回滚；已安装版本必须构成从 V1 开始的连续前缀，禁止跳过数据回填。
 */
class DatabaseMigrator(
    private val migrations: List<Migration> = listOf(
        Migration(1, "initial application schema", "/db/migration/V1__initial_schema.sql", "1.0.0"),
        Migration(2, "user skill sync audit", "/db/migration/V2__user_skill_sync_audit.sql", "1.0.2"),
        Migration(3, "user mcp sync audit", "/db/migration/V3__user_mcp_sync_audit.sql", "1.0.2"),
        Migration(4, "user rule sync audit", "/db/migration/V4__user_rule_sync_audit.sql", "1.0.4"),
    ),
    private val baselines: List<DatabaseBaseline> = listOf(
        DatabaseBaseline(3, "application 1.0.2 complete schema", "/db/baseline/B3__app_1_0_2_full_schema.sql", "1.0.2"),
        DatabaseBaseline(4, "application 1.0.4 complete schema", "/db/baseline/B4__app_1_0_4_full_schema.sql", "1.0.4"),
    ),
    private val installedByAppVersion: String = ApplicationVersionProvider().currentVersion().toString(),
) {
    init {
        val declaredVersions = migrations.map(Migration::version)
        require(declaredVersions == (1..declaredVersions.size).toList()) {
            "数据库迁移必须按 V1 起始、版本连续且无重复的顺序声明：$declaredVersions"
        }
        require(baselines.map(DatabaseBaseline::version) == baselines.map(DatabaseBaseline::version).distinct().sorted()) {
            "完整数据库基线必须按版本递增且无重复：${baselines.map(DatabaseBaseline::version)}"
        }
        require(baselines.all { baseline -> baseline.version in declaredVersions }) {
            "完整数据库基线只能指向当前迁移链中的版本：${baselines.map(DatabaseBaseline::version)}"
        }
    }

    /**
     * 初始化空数据库，或在未来从已安装的连续版本前缀追加迁移。
     *
     * 已安装脚本不会重复运行；每条历史记录的 checksum 必须与当前内置资源完全一致。
     *
     * @param connection 已打开的 SQLite 连接；调用期间会短暂切换自动提交状态，返回前恢复。
     * @throws java.sql.SQLException 建表、SQL 执行、历史写入或事务提交失败时抛出。
     * @throws IllegalStateException 数据库记录了当前程序未知的版本时抛出。
     */
    fun migrate(connection: Connection) {
        ensureHistorySchema(connection)

        val declaredByVersion = migrations.associateBy(Migration::version)
        var installed = readInstalledMigrations(connection)
        if (installed.isEmpty() && hasNoBusinessSchema(connection)) {
            // 空库直接使用最新完整结构快照，避免未来新安装重复执行大量历史数据转换；已有正式库
            // 即使没有历史行也不得套用基线覆盖，仍由连续迁移及其约束自行暴露问题。
            baselines.lastOrNull()?.let { baseline -> applyBaseline(connection, baseline, declaredByVersion) }
            installed = readInstalledMigrations(connection)
        }
        val installedVersions = installed.map(InstalledMigration::version)
        check(installedVersions.all(declaredByVersion::containsKey)) {
            "数据库包含当前程序不支持的结构版本：$installedVersions；请升级应用后重试，禁止用旧版本打开新数据库。"
        }
        val expectedPrefix = migrations.take(installedVersions.size).map(Migration::version)
        check(installedVersions == expectedPrefix) {
            "数据库迁移历史不是从 V1 开始的连续前缀：$installedVersions；为避免跳过数据回填，已停止启动。"
        }
        validateInstalledChecksums(installed, declaredByVersion)
        validateInstalledBaseline(connection)

        migrations.sortedBy(Migration::version)
            .filterNot { migration -> migration.version in installedVersions }
            .forEach { migration -> applyMigration(connection, migration) }
        backfillIntroducedVersions(connection)
    }

    /**
     * 创建迁移器自有历史表，并为 V1.0.1 已发布的四列旧表幂等补齐版本归属字段。
     *
     * 这些列只描述迁移框架自身，不改变任何业务表或用户数据，因此由迁移器在读取版本链前维护，
     * 避免“记录升级框架的脚本必须先依赖升级后的记录框架”形成循环依赖。
     */
    private fun ensureHistorySchema(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS $SCHEMA_HISTORY_TABLE (
                    version INTEGER PRIMARY KEY,
                    description TEXT NOT NULL,
                    introduced_in_app_version TEXT,
                    installed_by_app_version TEXT,
                    installation_type TEXT NOT NULL DEFAULT 'MIGRATION',
                    installed_at TEXT NOT NULL,
                    checksum TEXT NOT NULL
                )
                """.trimIndent(),
            )
        }
        val existingColumns = tableColumns(connection, SCHEMA_HISTORY_TABLE)
        val additions = listOf(
            "introduced_in_app_version" to "TEXT",
            "installed_by_app_version" to "TEXT",
            "installation_type" to "TEXT NOT NULL DEFAULT 'MIGRATION'",
        )
        additions.filterNot { (name, _) -> name in existingColumns }.forEach { (name, definition) ->
            connection.createStatement().use { statement ->
                statement.execute("ALTER TABLE $SCHEMA_HISTORY_TABLE ADD COLUMN $name $definition")
            }
        }
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS $BASELINE_HISTORY_TABLE (
                    version INTEGER PRIMARY KEY,
                    description TEXT NOT NULL,
                    introduced_in_app_version TEXT NOT NULL,
                    installed_by_app_version TEXT NOT NULL,
                    installed_at TEXT NOT NULL,
                    checksum TEXT NOT NULL
                )
                """.trimIndent(),
            )
        }
    }

    /** 只有迁移器历史表存在时才视为空业务库；任何其它用户表都会阻止完整基线捷径。 */
    private fun hasNoBusinessSchema(connection: Connection): Boolean = connection.createStatement().use { statement ->
        statement.executeQuery(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT IN ('$SCHEMA_HISTORY_TABLE', '$BASELINE_HISTORY_TABLE', 'sqlite_sequence')",
        ).use { result -> result.next(); result.getInt(1) == 0 }
    }

    /**
     * 在单事务内把空库初始化到基线版本，并登记其覆盖的每条原始迁移校验和。
     *
     * 后续版本仍按普通迁移继续执行；历史行保持连续前缀，因此旧程序打开新库时仍会因未知版本拒绝。
     */
    private fun applyBaseline(
        connection: Connection,
        baseline: DatabaseBaseline,
        declaredByVersion: Map<Int, Migration>,
    ) {
        val resource = loadResource(baseline.resourcePath, "完整数据库基线 B${baseline.version}")
        val previousAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            executeSqlResource(connection, resource.bytes)
            (1..baseline.version).forEach { version ->
                val migration = checkNotNull(declaredByVersion[version]) { "基线缺少迁移定义 V$version" }
                insertHistoryRow(
                    connection = connection,
                    migration = migration,
                    checksum = loadMigrationResource(migration).checksum,
                    installationType = "BASELINE",
                )
            }
            connection.prepareStatement(
                """
                INSERT INTO $BASELINE_HISTORY_TABLE(
                    version, description, introduced_in_app_version, installed_by_app_version, installed_at, checksum
                ) VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setInt(1, baseline.version)
                statement.setString(2, baseline.description)
                statement.setString(3, baseline.introducedInAppVersion)
                statement.setString(4, installedByAppVersion)
                statement.setString(5, Instant.now().toString())
                statement.setString(6, resource.checksum)
                statement.executeUpdate()
            }
            connection.commit()
        } catch (error: Exception) {
            connection.rollback()
            throw error
        } finally {
            connection.autoCommit = previousAutoCommit
        }
    }

    /**
     * 在一个事务内执行单个 UTF-8 SQL 资源，并仅在全部结构成功后记录版本。
     *
     * @param connection 初始化专用连接，调用前不应存在外部事务。
     * @param migration 内置、可信且按整数版本排序的迁移描述。
     */
    private fun applyMigration(connection: Connection, migration: Migration) {
        val resource = loadMigrationResource(migration)

        val previousAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            executeSqlResource(connection, resource.bytes)
            insertHistoryRow(connection, migration, resource.checksum, "MIGRATION")
            connection.commit()
        } catch (error: Exception) {
            connection.rollback()
            throw error
        } finally {
            connection.autoCommit = previousAutoCommit
        }
    }

    /** 执行可信 UTF-8 SQL；迁移资源不允许用户输入或字符串内分号。 */
    private fun executeSqlResource(connection: Connection, bytes: ByteArray) {
        bytes.toString(Charsets.UTF_8)
            .split(';')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .forEach { command -> connection.createStatement().use { statement -> statement.execute(command) } }
    }

    /** 写入一条带应用版本归属的迁移历史；BASELINE 表示结构来自完整初始化快照。 */
    private fun insertHistoryRow(
        connection: Connection,
        migration: Migration,
        checksum: String,
        installationType: String,
    ) {
        require(installationType in setOf("MIGRATION", "BASELINE")) { "未知迁移安装类型：$installationType" }
        connection.prepareStatement(
            """
            INSERT INTO $SCHEMA_HISTORY_TABLE(
                version, description, introduced_in_app_version, installed_by_app_version,
                installation_type, installed_at, checksum
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setInt(1, migration.version)
            statement.setString(2, migration.description)
            statement.setString(3, migration.introducedInAppVersion)
            statement.setString(4, installedByAppVersion)
            statement.setString(5, installationType)
            statement.setString(6, Instant.now().toString())
            statement.setString(7, checksum)
            statement.executeUpdate()
        }
    }

    /** 按版本顺序读取已安装迁移及其不可空 SHA-256 摘要。 */
    private fun readInstalledMigrations(connection: Connection): List<InstalledMigration> {
        return connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT version, description, checksum FROM $SCHEMA_HISTORY_TABLE ORDER BY version",
            ).use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            InstalledMigration(
                                version = resultSet.getInt("version"),
                                description = resultSet.getString("description"),
                                checksum = resultSet.getString("checksum"),
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * 对已有摘要执行不可变校验。
     *
     * 摘要不同说明同版本资源被改写，继续打开可能让新库与旧库产生不同约束或 Hash 语义，
     * 因此必须在任何业务读写前中止。
     */
    private fun validateInstalledChecksums(
        installed: List<InstalledMigration>,
        declaredByVersion: Map<Int, Migration>,
    ) {
        installed.forEach { record ->
            val migration = checkNotNull(declaredByVersion[record.version])
            val expected = loadMigrationResource(migration).checksum
            check(record.checksum == expected) {
                "数据库迁移 V${record.version} 的内置脚本已被改写；为保护现有缓存和同步基线，已停止启动。"
            }
        }
    }

    /** 已通过完整基线初始化的数据库必须继续携带完全一致的冻结基线资源。 */
    private fun validateInstalledBaseline(connection: Connection) {
        val declared = baselines.associateBy(DatabaseBaseline::version)
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT version, checksum FROM $BASELINE_HISTORY_TABLE ORDER BY version").use { result ->
                while (result.next()) {
                    val version = result.getInt("version")
                    val baseline = checkNotNull(declared[version]) { "数据库包含当前程序未知的完整基线 B$version" }
                    val expected = loadResource(baseline.resourcePath, "完整数据库基线 B$version").checksum
                    check(result.getString("checksum") == expected) {
                        "完整数据库基线 B$version 的内置脚本已被改写；为保护正式用户数据，已停止启动。"
                    }
                }
            }
        }
    }

    /** 为 V1.0.1 四列历史表补写可确定的首次发布版本；实际安装版本无法反推时保持 NULL。 */
    private fun backfillIntroducedVersions(connection: Connection) {
        connection.prepareStatement(
            "UPDATE $SCHEMA_HISTORY_TABLE SET introduced_in_app_version = ? " +
                "WHERE version = ? AND introduced_in_app_version IS NULL",
        ).use { statement ->
            migrations.forEach { migration ->
                statement.setString(1, migration.introducedInAppVersion)
                statement.setInt(2, migration.version)
                statement.executeUpdate()
            }
        }
    }

    /**
     * 读取可信 classpath 迁移资源并计算稳定 SHA-256。
     *
     * SQL 执行仍使用打包资源原始字节；摘要只把 CRLF/CR 规范化为 LF，避免同一冻结脚本因 Windows
     * checkout 或构建机换行策略不同产生假漂移。除换行外的注释、空白和 SQL 内容都属于不可变资源。
     */
    private fun loadMigrationResource(migration: Migration): MigrationResource =
        loadResource(migration.resourcePath, "数据库迁移 V${migration.version}")

    /** 读取可信类路径 SQL，并对规范化换行后的内容计算稳定 SHA-256。 */
    private fun loadResource(resourcePath: String, label: String): MigrationResource {
        val bytes = javaClass.getResourceAsStream(resourcePath)
            ?.use { input -> input.readBytes() }
            ?: error("找不到$label：$resourcePath")
        val canonicalChecksumBytes = bytes.toString(Charsets.UTF_8)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .toByteArray(Charsets.UTF_8)
        val checksum = MessageDigest.getInstance("SHA-256")
            .digest(canonicalChecksumBytes)
            .joinToString("") { byte -> "%02x".format(byte) }
        return MigrationResource(bytes, checksum)
    }

    /** 读取 SQLite 表列名；表名只来自迁移器常量，不接受外部输入。 */
    private fun tableColumns(connection: Connection, table: String): Set<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA table_info('$table')").use { result ->
                buildSet { while (result.next()) add(result.getString("name")) }
            }
        }

    private companion object {
        const val SCHEMA_HISTORY_TABLE: String = "schema_history"
        const val BASELINE_HISTORY_TABLE: String = "schema_baseline_history"
    }
}

/** 单条已安装迁移的最小诊断投影；description 仅供未来错误信息扩展，不参与结构判断。 */
private data class InstalledMigration(
    val version: Int,
    val description: String,
    val checksum: String,
)

/** 内置迁移资源的原始执行字节及换行规范化 SHA-256，避免执行内容和校验内容来自两次不同读取。 */
private data class MigrationResource(
    val bytes: ByteArray,
    val checksum: String,
)

/**
 * 一个按整数版本排序的内置数据库基线描述。
 *
 * @property version 写入 `schema_history` 的稳定整数版本。
 * @property description 供诊断查看的简短结构说明。
 * @property resourcePath classpath 中以 `/` 开头的 UTF-8 SQL 资源路径。
 * @property introducedInAppVersion 首次随哪个正式应用版本发布；发布后与脚本一起冻结。
 */
data class Migration(
    val version: Int,
    val description: String,
    val resourcePath: String,
    val introducedInAppVersion: String = "unknown",
)

/**
 * 一个只供空数据库使用的完整结构快照。
 *
 * @property version 快照包含到哪个连续迁移版本。
 * @property description 面向诊断和发布检查的稳定说明。
 * @property resourcePath classpath 中完整初始化 SQL 的绝对资源路径。
 * @property introducedInAppVersion 首次携带该快照的应用版本。
 */
data class DatabaseBaseline(
    val version: Int,
    val description: String,
    val resourcePath: String,
    val introducedInAppVersion: String,
)
