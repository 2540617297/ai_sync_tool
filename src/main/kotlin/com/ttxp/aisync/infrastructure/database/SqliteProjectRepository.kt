package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ArtifactScope
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.DiscoveredArtifact
import com.ttxp.aisync.domain.ProjectBuildSystem
import com.ttxp.aisync.domain.ProjectScanResult
import com.ttxp.aisync.domain.RegisteredProject
import com.ttxp.aisync.domain.ScanIssue
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.WorkspaceProjectCandidate
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Statement
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * [ProjectRepository] 基于 SQLite 的默认实现。
 *
 * 每个公开方法都通过 [SqliteDatabase.connect] 获取独立连接并使用 `use { }` 包裹，
 * 保证方法结束（包括异常路径）时连接一定会被关闭；涉及多条写语句的方法会显式打开事务
 * （见 [inTransaction]），避免中途失败导致数据只写了一半。
 */
class SqliteProjectRepository(
    private val database: SqliteDatabase,
) : ProjectRepository {
    /**
     * 使用 `INSERT ... ON CONFLICT(root_path) DO UPDATE` 语句实现“存在则更新、不存在则插入”。
     *
     * 项目主键 ID 由 [stableProjectId] 根据根路径确定性生成，而不是每次随机生成 UUID，
     * 这样同一个项目目录无论刷新多少次都会得到同一个数据库 ID，外键关联的标签、订阅等
     * 数据不会因为重新扫描而失效。
     */
    override fun upsertProject(
        candidate: WorkspaceProjectCandidate,
        workspacePath: Path,
    ): RegisteredProject = database.connect().use { connection ->
        val rootPath = candidate.rootPath.toAbsolutePath().normalize()
        val normalizedWorkspace = workspacePath.toAbsolutePath().normalize()
        val id = stableProjectId(rootPath)

        connection.prepareStatement(
            """
            INSERT INTO project(id, name, root_path, workspace_path, build_system)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(root_path) DO UPDATE SET
                name = excluded.name,
                workspace_path = excluded.workspace_path,
                build_system = excluded.build_system
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, id)
            statement.setString(2, candidate.name)
            statement.setString(3, rootPath.toString())
            statement.setString(4, normalizedWorkspace.toString())
            statement.setString(5, candidate.buildSystem.name)
            statement.executeUpdate()
        }

        findProjectByRoot(connection, rootPath) ?: error("项目登记后无法读取：$rootPath")
    }

    /** 按名称（忽略大小写）和根路径排序返回全部项目，供“已登记项目”列表展示使用。 */
    override fun listProjects(): List<RegisteredProject> = database.connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT * FROM project ORDER BY name COLLATE NOCASE, root_path").use { resultSet ->
                buildList {
                    while (resultSet.next()) add(resultSet.toProject(connection))
                }
            }
        }
    }

    /** 按主键精确查找单个项目；未命中时返回 `null`。 */
    override fun findProject(projectId: String): RegisteredProject? = database.connect().use { connection ->
        connection.prepareStatement("SELECT * FROM project WHERE id = ?").use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { resultSet ->
                if (resultSet.next()) resultSet.toProject(connection) else null
            }
        }
    }

    /**
     * 在同一事务中修改项目树归属并刷新目录历史。
     *
     * 该方法只更新 SQLite 元数据，不移动或改写项目文件；路径包含关系由应用服务统一校验，仓储
     * 不访问文件系统，便于保持数据库职责单一。
     */
    override fun updateWorkspacePath(projectId: String, workspacePath: Path): RegisteredProject {
        updateProjectsWorkspacePath(setOf(projectId), workspacePath)
        return findProject(projectId) ?: error("迁移工作区后无法读取项目：$projectId")
    }

    /**
     * 批量工作区迁移使用单个 SQLite 事务，避免应用退出或中途失败时一个树节点被拆成两部分。
     * 最近目录历史与项目更新一同提交；本方法不访问或移动任何真实项目文件。
     */
    override fun updateProjectsWorkspacePath(projectIds: Set<String>, workspacePath: Path): Int {
        require(projectIds.isNotEmpty()) { "批量迁移的项目集合不能为空。" }
        val normalizedWorkspace = workspacePath.toAbsolutePath().normalize()
        return database.connect().use { connection ->
            connection.inTransaction {
                val updatedCount = connection.prepareStatement(
                    "UPDATE project SET workspace_path = ? WHERE id = ?",
                ).use { statement ->
                    projectIds.sorted().sumOf { projectId ->
                        statement.setString(1, normalizedWorkspace.toString())
                        statement.setString(2, projectId)
                        statement.executeUpdate()
                    }
                }
                check(updatedCount == projectIds.size) {
                    "批量迁移项目数量不一致：期望 ${projectIds.size}，实际 $updatedCount"
                }

                connection.prepareStatement(
                    """
                    INSERT INTO recent_directory(path, last_used_at)
                    VALUES (?, ?)
                    ON CONFLICT(path) DO UPDATE SET last_used_at = excluded.last_used_at
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, normalizedWorkspace.toString())
                    statement.setString(2, Instant.now().toString())
                    statement.executeUpdate()
                }
                updatedCount
            }
        }
    }

    /**
     * 删除单个项目；外键级联会自动清理关联的标签、扫描缓存、订阅和同步基线。
     * 项目不存在时 `executeUpdate` 影响行数为 0，方法安静返回，不视为错误。
     */
    override fun removeProject(projectId: String) {
        database.connect().use { connection ->
            connection.prepareStatement("DELETE FROM project WHERE id = ?").use { statement ->
                statement.setString(1, projectId)
                statement.executeUpdate()
            }
        }
    }

    /**
     * 在单条 SQL 中删除全部项目登记。
     *
     * SQLite 外键会级联清理标签、扫描缓存、订阅与同步基线，并把中央 Revision 的来源项目置空；
     * `recent_directory` 没有项目外键，因此用户仍可从下拉框重新选择以前的工作区。
     */
    override fun removeAllProjects(): Int = database.connect().use { connection ->
        connection.createStatement().use { statement -> statement.executeUpdate("DELETE FROM project") }
    }

    /**
     * 以路径为唯一键保存目录历史；重复选择时只更新时间，不产生重复下拉项。
     */
    override fun rememberDirectory(path: Path) {
        val normalizedPath = path.toAbsolutePath().normalize()
        database.connect().use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO recent_directory(path, last_used_at)
                VALUES (?, ?)
                ON CONFLICT(path) DO UPDATE SET last_used_at = excluded.last_used_at
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, normalizedPath.toString())
                statement.setString(2, Instant.now().toString())
                statement.executeUpdate()
            }
        }
    }

    /**
     * 读取最近目录时不检查文件系统状态：离线磁盘或暂时断开的网络盘仍应保留历史，真正使用时
     * 再由应用服务给出明确的“目录不存在”错误。
     */
    override fun listRecentDirectories(limit: Int): List<Path> {
        require(limit > 0) { "最近目录返回数量必须大于 0：$limit" }
        return database.connect().use { connection ->
            connection.prepareStatement(
                "SELECT path FROM recent_directory ORDER BY last_used_at DESC, path COLLATE NOCASE LIMIT ?",
            ).use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { resultSet ->
                    buildList {
                        while (resultSet.next()) add(Path.of(resultSet.getString("path")))
                    }
                }
            }
        }
    }

    /**
     * 采用“先删全部旧标签、再批量插入新标签”的整体替换策略，而不是逐个比较增删，
     * 因为标签数量通常很小，整体替换实现简单且不容易出现遗漏；两步操作放在同一事务内，
     * 避免出现“旧标签已删但新标签插入失败”的中间状态。
     * 插入前对标签做清洗：去除首尾空白、过滤空字符串、按大小写不敏感去重并排序，
     * 保证“Java, java, JAVA ”这类用户输入只会保留一条规范化结果。
     */
    override fun updateTags(projectId: String, tags: Set<String>): RegisteredProject =
        database.connect().use { connection ->
            connection.inTransaction {
                connection.prepareStatement("DELETE FROM project_tag WHERE project_id = ?").use { statement ->
                    statement.setString(1, projectId)
                    statement.executeUpdate()
                }

                connection.prepareStatement("INSERT INTO project_tag(project_id, tag) VALUES (?, ?)").use { statement ->
                    tags.map(String::trim)
                        .filter(String::isNotEmpty)
                        .distinctBy { it.lowercase(Locale.ROOT) }
                        .sortedWith(String.CASE_INSENSITIVE_ORDER)
                        .forEach { tag ->
                            statement.setString(1, projectId)
                            statement.setString(2, tag)
                            statement.addBatch()
                        }
                    // addBatch + executeBatch：把多条 INSERT 打包成一次批处理提交给驱动，
                    // 比逐条 executeUpdate 减少一次往返数据库的开销；标签为空集合时批次为空，
                    // executeBatch 直接返回空结果，不会报错。
                    statement.executeBatch()
                }
            }
            findProject(connection, projectId) ?: error("找不到项目：$projectId")
        }

    /**
     * 用最新扫描结果整体替换扫描缓存：先清空该项目旧的制品/问题缓存表，再写入新数据，
     * 最后更新 `project` 表上的统计列（最近扫描时间、制品数、问题数），全部放在一个事务内，
     * 避免应用中途退出导致“缓存表已更新但统计列还是旧值”这类不一致状态。
     */
    override fun replaceScanResult(projectId: String, result: ProjectScanResult) {
        database.connect().use { connection ->
            connection.inTransaction {
                deleteOldScanCache(connection, projectId)
                val scannedAt = Instant.now()

                connection.prepareStatement(
                    """
                    INSERT INTO project_scan_cache(project_id, scanned_at, scanned_file_count, duration_millis)
                    VALUES (?, ?, ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, projectId)
                    statement.setString(2, scannedAt.toString())
                    statement.setInt(3, result.scannedFileCount)
                    statement.setLong(4, result.durationMillis)
                    statement.executeUpdate()
                }

                result.artifacts.forEach { artifact -> insertArtifact(connection, projectId, artifact) }
                result.issues.forEach { issue -> insertIssue(connection, projectId, issue) }

                connection.prepareStatement(
                    """
                    UPDATE project
                    SET last_scanned_at = ?, artifact_count = ?, issue_count = ?
                    WHERE id = ?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, scannedAt.toString())
                    statement.setInt(2, result.artifacts.size)
                    statement.setInt(3, result.issues.size)
                    statement.setString(4, projectId)
                    check(statement.executeUpdate() == 1) { "找不到需要缓存扫描结果的项目：$projectId" }
                }
            }
        }
    }

    /**
     * 读取扫描缓存时使用带标签的 lambda（`connectionBlock@`），
     * 以便在“项目不存在”或“从未扫描过”这两种中间步骤里可以直接 `return@connectionBlock null`
     * 提前结束，而不需要把后续查询层层嵌套在 if-else 里。
     */
    override fun getCachedScanResult(projectId: String): ProjectScanResult? =
        database.connect().use connectionBlock@ { connection ->
            val projectRoot = connection.prepareStatement("SELECT root_path FROM project WHERE id = ?").use { statement ->
                statement.setString(1, projectId)
                statement.executeQuery().use { resultSet ->
                    if (resultSet.next()) {
                        Path.of(resultSet.getString("root_path"))
                    } else {
                        // 项目本身已不存在（例如已被移除登记），没有缓存可言，直接返回 null。
                        return@connectionBlock null
                    }
                }
            }

            val scanStats = connection.prepareStatement(
                "SELECT scanned_file_count, duration_millis FROM project_scan_cache WHERE project_id = ?",
            ).use { statement ->
                statement.setString(1, projectId)
                statement.executeQuery().use { resultSet ->
                    // 项目存在但从未成功缓存过扫描结果（例如刚登记还没扫描过），同样返回 null。
                    if (!resultSet.next()) return@connectionBlock null
                    resultSet.getInt("scanned_file_count") to resultSet.getLong("duration_millis")
                }
            }

            ProjectScanResult(
                projectRoot = projectRoot,
                artifacts = loadArtifacts(connection, projectId),
                issues = loadIssues(connection, projectId),
                scannedFileCount = scanStats.first,
                durationMillis = scanStats.second,
            )
        }

    /** 按根路径查找项目；用于 [upsertProject] 写入后立即读回最新状态。 */
    private fun findProjectByRoot(connection: Connection, rootPath: Path): RegisteredProject? =
        connection.prepareStatement("SELECT * FROM project WHERE root_path = ?").use { statement ->
            statement.setString(1, rootPath.toString())
            statement.executeQuery().use { resultSet ->
                if (resultSet.next()) resultSet.toProject(connection) else null
            }
        }

    /**
     * 复用同一连接（而不是重新调用 [findProject] 再开一个连接）按主键查找项目，
     * 供事务内部方法（如 [updateTags]）在提交前读回最新结果使用，避免嵌套事务或连接冲突。
     */
    private fun findProject(connection: Connection, projectId: String): RegisteredProject? =
        connection.prepareStatement("SELECT * FROM project WHERE id = ?").use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { resultSet ->
                if (resultSet.next()) resultSet.toProject(connection) else null
            }
        }

    /**
     * 清空该项目在三张扫描缓存表中的旧数据，为写入新扫描结果做准备。
     * 三张表都以 `project_id` 关联，按顺序删除即可，不存在需要担心的外键依赖顺序问题。
     */
    private fun deleteOldScanCache(connection: Connection, projectId: String) {
        listOf(
            "DELETE FROM discovered_artifact_cache WHERE project_id = ?",
            "DELETE FROM scan_issue_cache WHERE project_id = ?",
            "DELETE FROM project_scan_cache WHERE project_id = ?",
        ).forEach { sql ->
            connection.prepareStatement(sql).use { statement ->
                statement.setString(1, projectId)
                statement.executeUpdate()
            }
        }
    }

    /**
     * 写入单条制品缓存记录及其元数据键值对。
     *
     * 使用 `Statement.RETURN_GENERATED_KEYS` 获取数据库自动生成的自增主键 `id`，
     * 因为元数据表 `artifact_metadata_cache` 需要用这个主键作为外键关联到具体的制品行。
     */
    private fun insertArtifact(
        connection: Connection,
        projectId: String,
        artifact: DiscoveredArtifact,
    ) {
        val artifactId = connection.prepareStatement(
            """
            INSERT INTO discovered_artifact_cache(
                project_id, name, type, tool, scope, path, checksum, recognition_reason
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            Statement.RETURN_GENERATED_KEYS,
        ).use { statement ->
            statement.setString(1, projectId)
            statement.setString(2, artifact.name)
            statement.setString(3, artifact.type.name)
            statement.setString(4, artifact.tool.name)
            statement.setString(5, artifact.scope.name)
            statement.setString(6, artifact.path.toString())
            statement.setString(7, artifact.checksum)
            statement.setString(8, artifact.recognitionReason)
            statement.executeUpdate()
            statement.generatedKeys.use { keys ->
                check(keys.next()) { "写入制品缓存后未返回 ID" }
                keys.getLong(1)
            }
        }

        connection.prepareStatement(
            """
            INSERT INTO artifact_metadata_cache(artifact_cache_id, metadata_key, metadata_value)
            VALUES (?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            // 按 key 排序后再批量插入，纯粹是为了让同一制品的元数据在数据库里以稳定顺序存放，
            // 方便人工排查数据时阅读，不影响功能正确性。
            artifact.metadata.toSortedMap().forEach { (key, value) ->
                statement.setLong(1, artifactId)
                statement.setString(2, key)
                statement.setString(3, value)
                statement.addBatch()
            }
            statement.executeBatch()
        }
    }

    /** 写入一条扫描问题记录（例如某个配置文件损坏、无法解析）。 */
    private fun insertIssue(connection: Connection, projectId: String, issue: ScanIssue) {
        connection.prepareStatement(
            "INSERT INTO scan_issue_cache(project_id, path, message) VALUES (?, ?, ?)",
        ).use { statement ->
            statement.setString(1, projectId)
            statement.setString(2, issue.path.toString())
            statement.setString(3, issue.message)
            statement.executeUpdate()
        }
    }

    /**
     * 读取该项目缓存的全部制品，并为每条制品分别再查询一次其元数据（[loadMetadata]）。
     * 先把结果集物化为内部行对象 [CachedArtifactRow]，是因为需要在关闭当前 `ResultSet`/`PreparedStatement`
     * 之后再对每一行发起新的元数据查询，避免同一连接上出现结果集互相干扰的问题。
     */
    private fun loadArtifacts(connection: Connection, projectId: String): List<DiscoveredArtifact> {
        val rows = connection.prepareStatement(
            "SELECT * FROM discovered_artifact_cache WHERE project_id = ? ORDER BY type, tool, name",
        ).use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            CachedArtifactRow(
                                id = resultSet.getLong("id"),
                                name = resultSet.getString("name"),
                                type = ArtifactType.valueOf(resultSet.getString("type")),
                                tool = ToolType.valueOf(resultSet.getString("tool")),
                                scope = ArtifactScope.valueOf(resultSet.getString("scope")),
                                path = Path.of(resultSet.getString("path")),
                                checksum = resultSet.getString("checksum"),
                                recognitionReason = resultSet.getString("recognition_reason"),
                            ),
                        )
                    }
                }
            }
        }

        return rows.map { row ->
            DiscoveredArtifact(
                name = row.name,
                type = row.type,
                tool = row.tool,
                scope = row.scope,
                path = row.path,
                checksum = row.checksum,
                metadata = loadMetadata(connection, row.id),
                recognitionReason = row.recognitionReason,
            )
        }
    }

    /** 读取单个制品缓存行关联的全部元数据键值对（例如 Skill frontmatter 中的 description 等）。 */
    private fun loadMetadata(connection: Connection, artifactId: Long): Map<String, String> =
        connection.prepareStatement(
            "SELECT metadata_key, metadata_value FROM artifact_metadata_cache WHERE artifact_cache_id = ?",
        ).use { statement ->
            statement.setLong(1, artifactId)
            statement.executeQuery().use { resultSet ->
                buildMap {
                    while (resultSet.next()) {
                        put(resultSet.getString("metadata_key"), resultSet.getString("metadata_value"))
                    }
                }
            }
        }

    /** 按写入顺序（`ORDER BY id`）读取该项目缓存的全部扫描问题。 */
    private fun loadIssues(connection: Connection, projectId: String): List<ScanIssue> =
        connection.prepareStatement(
            "SELECT path, message FROM scan_issue_cache WHERE project_id = ? ORDER BY id",
        ).use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(ScanIssue(Path.of(resultSet.getString("path")), resultSet.getString("message")))
                    }
                }
            }
        }

    /** 把当前结果集所在行转换为 [RegisteredProject]，并额外查询该项目的标签集合。 */
    private fun ResultSet.toProject(connection: Connection): RegisteredProject {
        val id = getString("id")
        return RegisteredProject(
            id = id,
            name = getString("name"),
            rootPath = Path.of(getString("root_path")),
            workspacePath = Path.of(getString("workspace_path")),
            buildSystem = ProjectBuildSystem.valueOf(getString("build_system")),
            tags = loadTags(connection, id),
            lastScannedAt = getString("last_scanned_at")?.let(Instant::parse),
            artifactCount = getInt("artifact_count"),
            issueCount = getInt("issue_count"),
        )
    }

    /** 按标签字母顺序（不区分大小写）读取该项目的标签集合。 */
    private fun loadTags(connection: Connection, projectId: String): Set<String> =
        connection.prepareStatement(
            "SELECT tag FROM project_tag WHERE project_id = ? ORDER BY tag COLLATE NOCASE",
        ).use { statement ->
            statement.setString(1, projectId)
            statement.executeQuery().use { resultSet ->
                buildSet {
                    while (resultSet.next()) add(resultSet.getString("tag"))
                }
            }
        }

    /**
     * 根据项目根路径确定性地生成一个稳定 UUID，作为项目的数据库主键。
     *
     * 之所以不用 [UUID.randomUUID]，是因为同一个项目目录被重新扫描或“发现并扫描”多次时，
     * 需要产生完全相同的 ID 才能命中 `ON CONFLICT(root_path)` 逻辑并保留原有的标签、订阅等
     * 关联数据；[UUID.nameUUIDFromBytes] 对相同输入字节始终产生相同 UUID（版本 3，基于 MD5），
     * 恰好满足这个确定性需求。统一转小写是为了在 Windows 上让大小写不同但指向同一目录的路径
     * 生成相同 ID。
     */
    private fun stableProjectId(rootPath: Path): String {
        val normalizedKey = rootPath.toString().lowercase(Locale.ROOT)
        return UUID.nameUUIDFromBytes(normalizedKey.toByteArray(StandardCharsets.UTF_8)).toString()
    }

    /**
     * 在一个显式事务中执行 [block]：成功则提交，抛出异常则回滚，最终恢复连接原本的
     * autoCommit 状态。用于封装“多条写语句必须整体成功或整体失败”的场景，
     * 避免每个方法都重复编写相同的 try/commit/rollback/finally 结构。
     */
    private inline fun <T> Connection.inTransaction(block: () -> T): T {
        val previousAutoCommit = autoCommit
        autoCommit = false
        return try {
            val value = block()
            commit()
            value
        } catch (error: Exception) {
            rollback()
            throw error
        } finally {
            autoCommit = previousAutoCommit
        }
    }
}

/** [loadArtifacts] 使用的内部行对象，先从数据库物化基础字段，再单独补充元数据 Map。 */
private data class CachedArtifactRow(
    val id: Long,
    val name: String,
    val type: ArtifactType,
    val tool: ToolType,
    val scope: ArtifactScope,
    val path: Path,
    val checksum: String,
    val recognitionReason: String,
)
