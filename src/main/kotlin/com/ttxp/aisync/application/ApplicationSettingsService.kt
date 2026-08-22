package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ApplicationSettings
import com.ttxp.aisync.domain.ApplicationSettingsUpdateResult
import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CodexRuleDirectoryPolicy
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.CursorUserRulePluginNamePolicy
import com.ttxp.aisync.domain.NetworkProxyPolicy
import com.ttxp.aisync.domain.TextScalePolicy
import com.ttxp.aisync.infrastructure.AppPaths
import com.ttxp.aisync.infrastructure.ApplicationSettingsStore
import com.ttxp.aisync.infrastructure.AtomicPathMover
import com.ttxp.aisync.infrastructure.FileHasher
import com.ttxp.aisync.infrastructure.NioAtomicPathMover
import com.ttxp.aisync.infrastructure.SafeDirectoryOperations
import com.ttxp.aisync.infrastructure.database.SqliteDatabase
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.sql.Connection
import java.util.UUID

/**
 * 新版设置页的应用服务。
 *
 * 服务负责三类边界：
 * 1. 启动设置的读取与原子持久化；
 * 2. 自定义目录的路径、链接和嵌套关系校验；
 * 3. 中央 Skill 工作根切换时复制一级 Skill、复核完整目录 Hash，并在 SQLite 事务中更新
 *    `artifact.working_path`；
 * 4. Codex/Cursor Skill 项目根切换时协调设置目标与项目已有同名目标的独立绑定，但不触碰项目文件。
 *
 * 数据根切换不会在应用运行中复制 SQLite、备份或 SecretRef。旧数据目录完整保留，新路径在下一次
 * 启动使用；如果新路径已有一套有效 `sync.db`，应用会继续使用它，否则按全新数据目录初始化。
 * 中央 Skill 工作目录与此不同：它是用户直接维护的正文，因此切换时复制并校验内容，旧目录仍保留
 * 作为人工可恢复副本。
 */
class ApplicationSettingsService(
    private val store: ApplicationSettingsStore = ApplicationSettingsStore(),
    private val database: SqliteDatabase = SqliteDatabase(AppPaths.databasePath()),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeDirectories: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val atomicMover: AtomicPathMover = NioAtomicPathMover,
) {
    /** 读取当前持久化设置；该方法不创建目录或数据库。 */
    fun load(): ApplicationSettings = store.load()

    /**
     * 校验并保存设置。
     *
     * 外观变化可以由 UI 立即应用。任一有效目录发生变化时，本方法返回 `restartRequired=true`；
     * 调用方应在成功提示后结束应用，避免当前进程中已经创建的仓储继续使用旧路径。
     *
     * @param requested 用户提交的完整设置；自定义路径必须是绝对路径。
     * @return 保存结果、中央 Skill 复制数量以及被协调的 Codex/Cursor Skill 物理订阅数量。
     * @throws IllegalArgumentException 路径相对、嵌套冲突、目标是链接/文件或字号百分比越界时抛出。
     * @throws IllegalStateException Skill 内容在复制期间变化、目标同名内容不同或数据库更新失败时抛出。
     */
    fun save(requested: ApplicationSettings): ApplicationSettingsUpdateResult {
        val normalized = normalizeAndValidate(requested)
        val previous = store.load()
        val currentDataRoot = AppPaths.dataDirectory()
        val currentSkillRoot = AppPaths.skillWorkingDirectory()
        val nextDataRoot = AppPaths.resolveDataDirectory(normalized)
        val nextSkillRoot = AppPaths.resolveSkillWorkingDirectory(normalized)
        val dataDirectoryChanged = currentDataRoot != nextDataRoot
        /*
         * 数据根变化且 Skill 工作目录使用默认值时，两个“解析后的 Skill 根”必然不同，但这不代表
         * 用户显式发起了中央 Skill 目录迁移。数据根切换必须保留旧目录整套数据，也不能改写旧
         * SQLite 中的 working_path；新数据根应在下次启动后读取自身数据库或按全新目录初始化。
         * 因此只有启动设置中的独立 Skill 根字段实际变化时，才执行复制与数据库重绑定协议。
         */
        val skillDirectoryChanged = previous.skillWorkingDirectory?.toAbsolutePath()?.normalize() !=
            normalized.skillWorkingDirectory?.toAbsolutePath()?.normalize()
        val codexSkillDirectoryChanged = previous.codexSkillDirectory != normalized.codexSkillDirectory
        val cursorSkillDirectoryChanged = previous.cursorSkillDirectory != normalized.cursorSkillDirectory
        val codexRuleDirectoryChanged = previous.codexRuleDirectory != normalized.codexRuleDirectory
        val cursorUserRulePluginNameChanged =
            previous.cursorUserRulePluginName != normalized.cursorUserRulePluginName

        val copiedSkills = if (skillDirectoryChanged) {
            copySkillWorkingDirectories(currentSkillRoot, nextSkillRoot)
        } else {
            0
        }

        /*
         * 先持久化启动指针，再更新当前数据库的 working_path。数据库失败时立即恢复旧指针；
         * 已复制的新目录作为安全副本保留，不做递归删除，避免清理过程误删用户并发放入的内容。
         */
        store.save(normalized)
        var retargetedSubscriptions = RetargetedSkillSubscriptionCounts()
        try {
            if (skillDirectoryChanged || codexSkillDirectoryChanged || cursorSkillDirectoryChanged) {
                retargetedSubscriptions = updateDatabasePathBindings(
                    sourceSkillRoot = currentSkillRoot,
                    targetSkillRoot = nextSkillRoot,
                    rebindCentralSkills = skillDirectoryChanged,
                    nextCodexDirectory = normalized.codexSkillDirectory,
                    retargetCodexSubscriptions = codexSkillDirectoryChanged,
                    nextCursorDirectory = normalized.cursorSkillDirectory,
                    retargetCursorSubscriptions = cursorSkillDirectoryChanged,
                )
            }
        } catch (error: Exception) {
            runCatching { store.save(previous) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }

        return ApplicationSettingsUpdateResult(
            settings = normalized,
            restartRequired =
                dataDirectoryChanged || skillDirectoryChanged ||
                    codexSkillDirectoryChanged || cursorSkillDirectoryChanged || codexRuleDirectoryChanged ||
                    cursorUserRulePluginNameChanged,
            copiedSkillCount = copiedSkills,
            retargetedCodexSkillSubscriptionCount = retargetedSubscriptions.codex,
            retargetedCursorSkillSubscriptionCount = retargetedSubscriptions.cursor,
        )
    }

    /**
     * 把可空路径规范化，并校验数据根与 Skill 根不会形成危险覆盖关系。
     *
     * Skill 根允许位于数据根内部（默认布局即如此），但数据根不得位于 Skill 根内部，否则刷新中央
     * Skill 时可能把 SQLite、备份和密文误当作制品子树。
     */
    private fun normalizeAndValidate(settings: ApplicationSettings): ApplicationSettings {
        fun normalizeOptional(path: Path?, label: String): Path? = path?.let {
            require(it.isAbsolute) { "${label}必须使用绝对路径：$it" }
            it.toAbsolutePath().normalize()
        }

        val normalized = settings.copy(
            dataDirectory = normalizeOptional(settings.dataDirectory, "应用数据目录"),
            skillWorkingDirectory = normalizeOptional(settings.skillWorkingDirectory, "中央 Skill 目录"),
            // Rule 目录是项目相对路径，不参与本机目录存在性检查；只做严格语法与越界防护。
            codexRuleDirectory = CodexRuleDirectoryPolicy.normalize(settings.codexRuleDirectory),
            // Cursor 用户 Rule 只允许改变固定父目录下的安全末级名称，不能借设置扩大写入边界。
            cursorUserRulePluginName = CursorUserRulePluginNamePolicy.normalize(
                settings.cursorUserRulePluginName,
            ),
            // 代理不需要重启，但必须与目录、外观一起通过同一次原子设置写入保存。
            proxyUrl = NetworkProxyPolicy.normalize(settings.proxyUrl),
        )
        require(TextScalePolicy.isSupported(normalized.textScalePercent)) {
            "文字大小必须位于 ${TextScalePolicy.MIN_PERCENT}%–${TextScalePolicy.MAX_PERCENT}%：" +
                "${normalized.textScalePercent}%"
        }
        val dataRoot = AppPaths.resolveDataDirectory(normalized)
        val skillRoot = AppPaths.resolveSkillWorkingDirectory(normalized)
        require(dataRoot != skillRoot) { "应用数据目录不能直接作为中央 Skill 目录。" }
        require(!dataRoot.startsWith(skillRoot)) {
            "应用数据目录不能位于中央 Skill 目录内部，否则数据库和备份可能被误识别为 Skill 内容。"
        }
        validateDirectoryCandidate(dataRoot, "应用数据目录")
        validateDirectoryCandidate(skillRoot, "中央 Skill 目录")
        return normalized
    }

    /**
     * 校验已存在路径不是文件、符号链接或 Junction；不存在路径会检查最近现有父目录。
     */
    private fun validateDirectoryCandidate(path: Path, label: String) {
        val existing = generateSequence(path) { candidate -> candidate.parent }
            .firstOrNull { candidate -> Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) }
            ?: error("${label}找不到可用父目录：$path")
        val attributes = Files.readAttributes(
            existing,
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS,
        )
        require(attributes.isDirectory && !attributes.isOther && !Files.isSymbolicLink(existing)) {
            "${label}包含文件、符号链接或 Junction：$existing"
        }
    }

    /**
     * 复制当前根下直接含 `SKILL.md` 的一级目录。
     *
     * 目标同名目录已存在时只接受完整 Hash 相同；缺失时先复制到目标同父 staging，再严格原子安装。
     * 复制前后均复核来源 Hash，用户在复制过程中编辑正文会使本次设置保存失败。
     */
    private fun copySkillWorkingDirectories(sourceRoot: Path, targetRoot: Path): Int {
        require(!targetRoot.startsWith(sourceRoot) && !sourceRoot.startsWith(targetRoot)) {
            "新旧中央 Skill 目录不能互相嵌套：$sourceRoot -> $targetRoot"
        }
        if (!Files.exists(sourceRoot, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(targetRoot)
            return 0
        }
        Files.createDirectories(targetRoot)
        val candidates = Files.newDirectoryStream(sourceRoot).use { entries ->
            entries.asSequence()
                .filter { path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) }
                .filter { path -> !Files.isSymbolicLink(path) }
                .filter { path -> Files.isRegularFile(path.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS) }
                .map { path -> path.toAbsolutePath().normalize() }
                .sortedBy { path -> path.fileName.toString().lowercase() }
                .toList()
        }

        candidates.forEach { source ->
            val sourceHash = fileHasher.hash(source)
            val target = targetRoot.resolve(source.fileName.toString()).toAbsolutePath().normalize()
            require(target.parent == targetRoot.toAbsolutePath().normalize()) { "中央 Skill 目标路径越界：$target" }
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target)) {
                    "新中央 Skill 目录存在同名文件或链接：$target"
                }
                require(fileHasher.hash(target) == sourceHash) {
                    "新中央 Skill 目录存在内容不同的同名 Skill：$target"
                }
            } else {
                val staging = targetRoot.resolve(".${source.fileName}.settings-staging-${UUID.randomUUID()}")
                try {
                    safeDirectories.copyTree(source, staging)
                    require(fileHasher.hash(staging) == sourceHash) { "中央 Skill staging Hash 校验失败：$source" }
                    require(fileHasher.hash(source) == sourceHash) { "中央 Skill 在目录切换期间发生变化：$source" }
                    atomicMover.move(staging, target)
                } catch (error: Exception) {
                    if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                        safeDirectories.deleteCreatedPath(staging, targetRoot)
                    }
                    throw error
                }
            }
        }
        return candidates.size
    }

    /**
     * 在单个 SQLite 事务中完成本次设置所需的全部路径元数据变更。
     *
     * 中央工作根变化时，使用原 `working_path` 末级目录名重绑定制品，并要求新旧正文 Hash 一致；
     * Codex/Cursor 项目根变化时，按“设置目标 + 项目已有另一目标”协调全部 Skill 路径绑定。
     * 任一分支失败都会整批回滚，避免设置文件已经指向新选项，但数据库只更新一部分记录。
     *
     * @return 两种工具协调后实际保留的物理目标绑定数量；未切换的工具计数为 0。
     */
    private fun updateDatabasePathBindings(
        sourceSkillRoot: Path,
        targetSkillRoot: Path,
        rebindCentralSkills: Boolean,
        nextCodexDirectory: CodexSkillDirectory,
        retargetCodexSubscriptions: Boolean,
        nextCursorDirectory: CursorSkillDirectory,
        retargetCursorSubscriptions: Boolean,
    ): RetargetedSkillSubscriptionCounts {
        database.connect().use { connection ->
            connection.autoCommit = false
            try {
                if (rebindCentralSkills) {
                    rebindRegisteredSkillPaths(connection, sourceSkillRoot, targetSkillRoot)
                }
                val retargetedCodex = if (retargetCodexSubscriptions) {
                    retargetCodexSkillSubscriptions(connection, nextCodexDirectory)
                } else {
                    0
                }
                val retargetedCursor = if (retargetCursorSubscriptions) {
                    retargetCursorSkillSubscriptions(connection, nextCursorDirectory)
                } else {
                    0
                }
                connection.commit()
                return RetargetedSkillSubscriptionCounts(
                    codex = retargetedCodex,
                    cursor = retargetedCursor,
                )
            } catch (error: Exception) {
                runCatching(connection::rollback).exceptionOrNull()?.let(error::addSuppressed)
                throw error
            } finally {
                connection.autoCommit = true
            }
        }
    }

    /**
     * 把已登记中央 Skill 的工作路径重绑定到新根；事务由调用方统一管理。
     *
     * @param connection 已关闭自动提交的 SQLite 连接，失败时调用方负责整体回滚。
     * @param sourceRoot 当前进程使用的中央 Skill 根。
     * @param targetRoot 已复制并校验完成的新中央 Skill 根。
     */
    private fun rebindRegisteredSkillPaths(connection: Connection, sourceRoot: Path, targetRoot: Path) {
        val bindings = loadSkillBindings(connection)
        bindings.forEach { binding ->
            val source = binding.workingPath
            require(source.parent == sourceRoot.toAbsolutePath().normalize()) {
                "中央 Skill ${binding.name} 的登记路径不属于当前工作根：$source"
            }
            val target = targetRoot.resolve(source.fileName.toString()).toAbsolutePath().normalize()
            require(Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                "中央 Skill 原工作目录不存在：$source"
            }
            require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                "中央 Skill 新工作目录不存在：$target"
            }
            require(fileHasher.hash(source) == fileHasher.hash(target)) {
                "中央 Skill 新旧目录内容不一致：${binding.name}"
            }
            connection.prepareStatement(
                "UPDATE artifact SET working_path = ?, updated_at = updated_at WHERE id = ? AND type = 'SKILL'",
            ).use { statement ->
                statement.setString(1, target.toString())
                statement.setString(2, binding.id)
                check(statement.executeUpdate() == 1) { "中央 Skill 路径更新失败：${binding.name}" }
            }
        }
    }

    /**
     * 在同一事务内按新设置协调全部 Codex Skill 物理目标绑定。
     *
     * 设置目标始终保留；项目中真实存在另一标准目录的同名 Skill 时也保留。路径未变的绑定继续使用
     * 原订阅 ID 和基线，因为证据仍指向同一物理目录；新增目标使用新 ID 且没有基线；不再需要的缺失
     * 目标会删除并级联清理其基线。方法只读取目录存在性并修改 SQLite，不移动、创建或删除项目文件。
     *
     * @param connection 已开启事务的 SQLite 连接。
     * @param directory 用户新选择的 Codex 项目 Skill 根。
     * @return 协调完成后保留的 Codex Skill 物理目标绑定数量。
     */
    private fun retargetCodexSkillSubscriptions(
        connection: Connection,
        directory: CodexSkillDirectory,
    ): Int {
        val bindings = connection.prepareStatement(
            """
            SELECT s.id, s.project_id, s.artifact_id, s.target_relative_path,
                   a.normalized_name, p.root_path
            FROM subscription s
            JOIN artifact a ON a.id = s.artifact_id
            JOIN project p ON p.id = s.project_id
            WHERE s.target_tool = 'CODEX' AND a.type = 'SKILL'
            ORDER BY s.project_id, s.artifact_id, s.target_relative_path
            """.trimIndent(),
        ).use { statement ->
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            SkillSubscriptionPathBinding(
                                id = resultSet.getString("id"),
                                projectId = resultSet.getString("project_id"),
                                artifactId = resultSet.getString("artifact_id"),
                                targetRelativePath = resultSet.getString("target_relative_path"),
                                normalizedName = resultSet.getString("normalized_name"),
                                projectRoot = Path.of(resultSet.getString("root_path")).toAbsolutePath().normalize(),
                            ),
                        )
                    }
                }
            }
        }
        if (bindings.isEmpty()) return 0

        val now = java.time.Instant.now().toString()
        var retainedCount = 0
        bindings.groupBy { binding -> binding.projectId to binding.artifactId }
            .forEach { (logicalKey, existing) ->
                val (projectId, artifactId) = logicalKey
                val first = existing.first()
                val desiredPaths = CodexSkillSyncTargetPolicy.relativePaths(
                    projectRoot = first.projectRoot,
                    normalizedArtifactName = first.normalizedName,
                    configuredDirectory = directory,
                )
                val desiredSet = desiredPaths.toSet()

                existing.filter { binding -> binding.targetRelativePath !in desiredSet }
                    .forEach { binding ->
                        connection.prepareStatement("DELETE FROM subscription WHERE id = ?").use { delete ->
                            delete.setString(1, binding.id)
                            delete.executeUpdate()
                        }
                    }
                desiredPaths.forEach { relativePath ->
                    if (existing.none { binding -> binding.targetRelativePath == relativePath }) {
                        connection.prepareStatement(
                            """
                            INSERT INTO subscription(
                                id, project_id, artifact_id, target_tool, target_relative_path,
                                enabled, created_at, updated_at
                            ) VALUES (?, ?, ?, 'CODEX', ?, 1, ?, ?)
                            """.trimIndent(),
                        ).use { insert ->
                            insert.setString(1, UUID.randomUUID().toString())
                            insert.setString(2, projectId)
                            insert.setString(3, artifactId)
                            insert.setString(4, relativePath)
                            insert.setString(5, now)
                            insert.setString(6, now)
                            insert.executeUpdate()
                        }
                    }
                }
                retainedCount += desiredPaths.size
            }
        return retainedCount
    }

    /**
     * 在同一事务内按新设置协调全部 Cursor Skill 物理目标绑定。
     *
     * 处理语义与 Codex 一致：设置目标始终保留，另一标准目录只有在项目中真实存在逻辑同名 Skill
     * 时才保留。路径未变的订阅 ID 和可信基线原样保留；新增目标没有伪造基线；不再需要的缺失绑定
     * 只从 SQLite 删除。整个过程不创建、移动、覆盖或删除项目文件。
     *
     * @param connection 已开启事务的 SQLite 连接。
     * @param directory 用户新选择的 Cursor 项目 Skill 根。
     * @return 协调完成后保留的 Cursor Skill 物理目标绑定数量。
     */
    private fun retargetCursorSkillSubscriptions(
        connection: Connection,
        directory: CursorSkillDirectory,
    ): Int {
        val bindings = connection.prepareStatement(
            """
            SELECT s.id, s.project_id, s.artifact_id, s.target_relative_path,
                   a.normalized_name, p.root_path
            FROM subscription s
            JOIN artifact a ON a.id = s.artifact_id
            JOIN project p ON p.id = s.project_id
            WHERE s.target_tool = 'CURSOR' AND a.type = 'SKILL'
            ORDER BY s.project_id, s.artifact_id, s.target_relative_path
            """.trimIndent(),
        ).use { statement ->
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            SkillSubscriptionPathBinding(
                                id = resultSet.getString("id"),
                                projectId = resultSet.getString("project_id"),
                                artifactId = resultSet.getString("artifact_id"),
                                targetRelativePath = resultSet.getString("target_relative_path"),
                                normalizedName = resultSet.getString("normalized_name"),
                                projectRoot = Path.of(resultSet.getString("root_path")).toAbsolutePath().normalize(),
                            ),
                        )
                    }
                }
            }
        }
        if (bindings.isEmpty()) return 0

        val now = java.time.Instant.now().toString()
        var retainedCount = 0
        bindings.groupBy { binding -> binding.projectId to binding.artifactId }
            .forEach { (logicalKey, existing) ->
                val (projectId, artifactId) = logicalKey
                val first = existing.first()
                val desiredPaths = CursorSkillSyncTargetPolicy.relativePaths(
                    projectRoot = first.projectRoot,
                    normalizedArtifactName = first.normalizedName,
                    configuredDirectory = directory,
                )
                val desiredSet = desiredPaths.toSet()

                existing.filter { binding -> binding.targetRelativePath !in desiredSet }
                    .forEach { binding ->
                        connection.prepareStatement("DELETE FROM subscription WHERE id = ?").use { delete ->
                            delete.setString(1, binding.id)
                            delete.executeUpdate()
                        }
                    }
                desiredPaths.forEach { relativePath ->
                    if (existing.none { binding -> binding.targetRelativePath == relativePath }) {
                        connection.prepareStatement(
                            """
                            INSERT INTO subscription(
                                id, project_id, artifact_id, target_tool, target_relative_path,
                                enabled, created_at, updated_at
                            ) VALUES (?, ?, ?, 'CURSOR', ?, 1, ?, ?)
                            """.trimIndent(),
                        ).use { insert ->
                            insert.setString(1, UUID.randomUUID().toString())
                            insert.setString(2, projectId)
                            insert.setString(3, artifactId)
                            insert.setString(4, relativePath)
                            insert.setString(5, now)
                            insert.setString(6, now)
                            insert.executeUpdate()
                        }
                    }
                }
                retainedCount += desiredPaths.size
            }
        return retainedCount
    }

    /** 查询采用新版平铺协议、且已经登记 working_path 的 local Skill。 */
    private fun loadSkillBindings(connection: Connection): List<SkillPathBinding> =
        connection.prepareStatement(
            """
            SELECT id, name, working_path
            FROM artifact
            WHERE namespace = 'LOCAL' AND type = 'SKILL' AND working_path IS NOT NULL
            ORDER BY name COLLATE NOCASE
            """.trimIndent(),
        ).use { statement ->
            statement.executeQuery().use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            SkillPathBinding(
                                id = resultSet.getString("id"),
                                name = resultSet.getString("name"),
                                workingPath = Path.of(resultSet.getString("working_path")).toAbsolutePath().normalize(),
                            ),
                        )
                    }
                }
            }
        }

    /** SQLite 路径重绑定的最小内部投影，不向 UI 暴露制品正文或 Revision。 */
    private data class SkillPathBinding(
        val id: String,
        val name: String,
        val workingPath: Path,
    )

    /** 设置事务中用于按逻辑订阅协调 Codex/Cursor 双目录绑定的数据库快照。 */
    private data class SkillSubscriptionPathBinding(
        val id: String,
        val projectId: String,
        val artifactId: String,
        val targetRelativePath: String,
        val normalizedName: String,
        val projectRoot: Path,
    )

    /** 单次设置事务协调完成后，两种可配置工具分别保留的物理 Skill 绑定数量。 */
    private data class RetargetedSkillSubscriptionCounts(
        val codex: Int = 0,
        val cursor: Int = 0,
    )
}
