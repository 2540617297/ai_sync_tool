package com.ttxp.aisync.infrastructure.database

import java.sql.Connection
import java.security.MessageDigest
import java.time.Instant

/**
 * 使用只增不改的版本链初始化应用 SQLite 数据库。
 *
 * 1.0.0 正式首版只声明一个最终 V1 基线，不携带任何预发布数据库升级脚本。从正式版开始，
 * 后续结构变化必须追加新的迁移资源，禁止改写已发布的 V1。每个脚本的 SHA-256 会直接写入
 * [SCHEMA_HISTORY_TABLE]，后续版本若误改历史脚本，启动会在业务仓储读取数据前明确失败。
 *
 * 迁移器只操作应用 SQLite 文件，不读取或修改任何被管理项目。每个脚本与历史记录在同一事务内提交，
 * 任一 SQL 失败都会整体回滚；已安装版本必须构成从 V1 开始的连续前缀，禁止跳过数据回填。
 */
class DatabaseMigrator(
    private val migrations: List<Migration> = listOf(
        Migration(1, "initial application schema", "/db/migration/V1__initial_schema.sql"),
    ),
) {
    init {
        val declaredVersions = migrations.map(Migration::version)
        require(declaredVersions == (1..declaredVersions.size).toList()) {
            "数据库迁移必须按 V1 起始、版本连续且无重复的顺序声明：$declaredVersions"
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
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS $SCHEMA_HISTORY_TABLE (
                    version INTEGER PRIMARY KEY,
                    description TEXT NOT NULL,
                    installed_at TEXT NOT NULL,
                    checksum TEXT NOT NULL
                )
                """.trimIndent(),
            )
        }

        val declaredByVersion = migrations.associateBy(Migration::version)
        val installed = readInstalledMigrations(connection)
        val installedVersions = installed.map(InstalledMigration::version)
        check(installedVersions.all(declaredByVersion::containsKey)) {
            "数据库包含当前程序不支持的结构版本：$installedVersions；请升级应用后重试，禁止用旧版本打开新数据库。"
        }
        val expectedPrefix = migrations.take(installedVersions.size).map(Migration::version)
        check(installedVersions == expectedPrefix) {
            "数据库迁移历史不是从 V1 开始的连续前缀：$installedVersions；为避免跳过数据回填，已停止启动。"
        }
        validateInstalledChecksums(installed, declaredByVersion)

        migrations.sortedBy(Migration::version)
            .filterNot { migration -> migration.version in installedVersions }
            .forEach { migration -> applyMigration(connection, migration) }

    }

    /**
     * 在一个事务内执行单个 UTF-8 SQL 资源，并仅在全部结构成功后记录版本。
     *
     * @param connection 初始化专用连接，调用前不应存在外部事务。
     * @param migration 内置、可信且按整数版本排序的迁移描述。
     */
    private fun applyMigration(connection: Connection, migration: Migration) {
        val resource = loadMigrationResource(migration)
        val sql = resource.bytes.toString(Charsets.UTF_8)

        val previousAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            // 内置 SQL 不包含用户输入或字符串内分号；逐条执行是 SQLite JDBC 对多语句资源的明确要求。
            sql.split(';')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .forEach { command ->
                    connection.createStatement().use { statement -> statement.execute(command) }
                }
            connection.prepareStatement(
                "INSERT INTO $SCHEMA_HISTORY_TABLE(version, description, installed_at, checksum) VALUES (?, ?, ?, ?)",
            ).use { statement ->
                statement.setInt(1, migration.version)
                statement.setString(2, migration.description)
                statement.setString(3, Instant.now().toString())
                statement.setString(4, resource.checksum)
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

    /**
     * 读取可信 classpath 迁移资源并计算稳定 SHA-256。
     *
     * SQL 执行仍使用打包资源原始字节；摘要只把 CRLF/CR 规范化为 LF，避免同一冻结脚本因 Windows
     * checkout 或构建机换行策略不同产生假漂移。除换行外的注释、空白和 SQL 内容都属于不可变资源。
     */
    private fun loadMigrationResource(migration: Migration): MigrationResource {
        val bytes = javaClass.getResourceAsStream(migration.resourcePath)
            ?.use { input -> input.readBytes() }
            ?: error("找不到数据库迁移资源：${migration.resourcePath}")
        val canonicalChecksumBytes = bytes.toString(Charsets.UTF_8)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .toByteArray(Charsets.UTF_8)
        val checksum = MessageDigest.getInstance("SHA-256")
            .digest(canonicalChecksumBytes)
            .joinToString("") { byte -> "%02x".format(byte) }
        return MigrationResource(bytes, checksum)
    }

    private companion object {
        const val SCHEMA_HISTORY_TABLE: String = "schema_history"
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
 */
data class Migration(
    val version: Int,
    val description: String,
    val resourcePath: String,
)
