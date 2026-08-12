package com.ttxp.aisync.infrastructure.database

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * 应用本地 SQLite 数据库的连接入口，是基础设施层数据库子模块的最底层组件。
 *
 * 上层的各个仓储类（`Sqlite*Repository`）都通过持有一个 [SqliteDatabase] 实例来获取连接，
 * 而不是自己拼接 JDBC URL 或管理迁移逻辑，从而把“数据库在哪里”“怎么连接”“需不需要升级结构”
 * 这些关注点集中在一处。
 *
 * 构造时会立即：
 * 1. 确保数据库文件所在目录存在；
 * 2. 加载 SQLite JDBC 驱动类；
 * 3. 打开一次连接并执行 [DatabaseMigrator]，把数据库结构升级到最新版本。
 *
 * 这样只要应用成功创建了 [SqliteDatabase] 实例，后续所有仓储都可以放心假设表结构已经是最新的，
 * 不需要在每个查询前重复检查。
 *
 * @property databasePath SQLite 数据库文件的路径，通常是 [com.ttxp.aisync.infrastructure.AppPaths.databasePath]。
 */
class SqliteDatabase(
    val databasePath: Path,
    private val migrator: DatabaseMigrator = DatabaseMigrator(),
) {
    init {
        // 数据库文件路径可能包含尚不存在的父目录（例如用户首次启动应用），需要先创建目录，
        // 否则后续 DriverManager.getConnection 会因为找不到目录而失败。
        val normalizedPath = databasePath.toAbsolutePath().normalize()
        normalizedPath.parent?.let(Files::createDirectories)
        // 显式加载 JDBC 驱动类，触发其静态初始化块向 DriverManager 注册自身；
        // 部分环境下（例如打包后的可执行程序）无法依赖“类路径扫描自动发现驱动”这一默认行为，
        // 显式 Class.forName 更稳妥。
        Class.forName("org.sqlite.JDBC")
        // 立即建一次连接并执行迁移，保证对象构造完成后数据库结构已经是最新版本；
        // connect() 返回的 Connection 用 use{} 包裹，迁移完成后立刻关闭，不长期占用连接。
        connect().use(migrator::migrate)
    }

    /**
     * 打开一个新的 SQLite 连接。
     *
     * 每次调用都会创建独立连接（而不是复用单一长连接），这样上层仓储方法可以各自使用
     * `connection.use { }` 独立管理连接生命周期，互不干扰，也更契合 SQLite 单文件、
     * 轻量级连接的使用方式。
     *
     * 连接建立后立即设置两个 PRAGMA：
     * - `foreign_keys = ON`：SQLite 默认不强制外键约束，必须显式开启才能让级联删除
     *   （例如移除项目时级联清理标签、扫描缓存、订阅）真正生效；
     * - `busy_timeout = 5000`：当数据库文件被其他连接锁住时，最多等待 5000 毫秒再重试，
     *   而不是立刻抛出“database is locked”错误，缓解桌面应用中偶发的并发写入冲突。
     *
     * @return 已完成上述初始化的新连接，调用方负责在使用后关闭（通常通过 `use { }`）。
     */
    fun connect(): Connection = DriverManager
        .getConnection("jdbc:sqlite:${databasePath.toAbsolutePath().normalize()}")
        .also { connection ->
            connection.createStatement().use { statement ->
                statement.execute("PRAGMA foreign_keys = ON")
                statement.execute("PRAGMA busy_timeout = 5000")
            }
        }

    /**
     * 查询当前数据库已安装的最高迁移版本号，主要用于诊断和展示当前数据库结构版本。
     *
     * @return `schema_history` 表中的最大版本号；数据库尚未执行过任何迁移时返回 0
     * （通过 `COALESCE(MAX(version), 0)` 避免空表查询返回 SQL NULL）。
     */
    fun schemaVersion(): Int = connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_history").use { resultSet ->
                resultSet.next()
                resultSet.getInt(1)
            }
        }
    }
}
