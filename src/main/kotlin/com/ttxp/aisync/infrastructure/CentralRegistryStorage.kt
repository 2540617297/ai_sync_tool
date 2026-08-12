package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ArtifactNamespace
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.CentralArtifact
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.util.UUID

/**
 * 管理中央制品库中的内容快照、导入暂存区和删除回收区。
 *
 * 不可变 Revision、MCP、Rule 和回收审计从固定 [registryRoot] 派生；可人工维护的 Skill 正文则从
 * [skillWorkingRoot] 派生。两个根都在构造时固定并独立做边界校验，因此用户把 Skill 放到其它磁盘
 * 时不会扩大到任意项目路径。公开方法是阻塞文件操作，应由应用服务在 IO 调度器调用。
 */
class CentralRegistryStorage(
    private val registryRoot: Path = AppPaths.dataDirectory().resolve("registry"),
    /*
     * 构造方显式传入隔离 registry（尤其是测试）时，Skill 默认仍跟随该 registry，避免意外访问
     * 真实用户目录。生产 createDefault 会显式传入 AppPaths.skillWorkingDirectory() 以启用自定义值。
     */
    private val configuredSkillWorkingRoot: Path = registryRoot.resolve("local").resolve("skills"),
    private val safeDirectories: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val atomicMover: AtomicPathMover = NioAtomicPathMover,
) {
    /** 返回用户可直接复制和编辑 Skill 的平铺中央目录；方法只计算路径，不创建目录。 */
    fun skillWorkingRoot(): Path = configuredSkillWorkingRoot.toAbsolutePath().normalize()

    /**
     * 根据 Skill 展示目录名计算平铺工作路径。
     *
     * 名称必须是单个普通路径片段，禁止绝对路径、`.`、`..` 和嵌套目录。Windows 不允许的字符
     * 会在后续创建目录时由 NIO 明确失败，方法不会静默替换名称导致两个 Skill 合并。
     */
    fun skillWorkingPath(directoryName: String): Path {
        val trimmed = directoryName.trim()
        require(trimmed.isNotEmpty()) { "Skill 目录名不能为空" }
        val segment = Path.of(trimmed)
        require(!segment.isAbsolute && segment.nameCount == 1 && trimmed !in setOf(".", "..")) {
            "Skill 名称不能包含路径片段：$directoryName"
        }
        val target = skillWorkingRoot().resolve(trimmed).toAbsolutePath().normalize()
        require(target.parent == skillWorkingRoot()) { "中央 Skill 工作路径越界：$target" }
        return target
    }

    /**
     * 枚举平铺中央目录中可被人工刷新识别的一级 Skill。
     *
     * @return 直接包含普通 `SKILL.md` 的真实一级目录，按目录名不区分大小写排序。
     */
    fun listManualSkillDirectories(): List<Path> {
        val root = skillWorkingRoot()
        Files.createDirectories(root)
        return Files.newDirectoryStream(root).use { entries ->
            entries.asSequence()
                .filter { candidate ->
                    val attributes = Files.readAttributes(
                        candidate,
                        BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                    attributes.isDirectory && !attributes.isOther && !Files.isSymbolicLink(candidate)
                }
                .filter { directory ->
                    Files.isRegularFile(directory.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS)
                }
                .map { it.toAbsolutePath().normalize() }
                .sortedBy { it.fileName.toString().lowercase() }
                .toList()
        }
    }

    /**
     * 验证一个平铺 Skill 工作目录可以被完整 Hash、复制和同步。
     *
     * `SKILL.md` 必须位于根目录且为普通文件；受管树中出现链接、Junction 或特殊文件时直接失败。
     * 统一忽略目录仍不进入受管内容，但其根节点若本身是链接也会被拒绝，避免链接伪装成缓存目录。
     */
    fun validateSkillWorkingDirectory(path: Path) {
        val root = path.toAbsolutePath().normalize()
        val rootAttributes = Files.readAttributes(root, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        require(rootAttributes.isDirectory && !rootAttributes.isOther && !Files.isSymbolicLink(root)) {
            "中央 Skill 不是普通目录：$root"
        }
        require(Files.isRegularFile(root.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS)) {
            "中央 Skill 缺少普通文件 SKILL.md：$root"
        }
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(dir) && !attrs.isOther) { "中央 Skill 包含链接或特殊目录：$dir" }
                return if (dir != root && ScanIgnoreRules.shouldIgnoreDirectory(dir)) {
                    FileVisitResult.SKIP_SUBTREE
                } else {
                    FileVisitResult.CONTINUE
                }
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(file) && attrs.isRegularFile) { "中央 Skill 包含链接或特殊文件：$file" }
                return FileVisitResult.CONTINUE
            }
        })
    }

    /**
     * 把项目 Skill 根和明确的外部文件/目录快照映射组装为一次性中央导入来源。
     *
     * 组装目录位于 registry 内部 `.assembly`，不会写来源项目。目标路径必须由调用方完成业务校验，
     * 本方法仍独立执行根内边界、覆盖和链接检查；任何失败都会清理 staging。返回句柄只供本次导入
     * 使用，调用方必须在 `finally/use` 中关闭，不能把临时路径保存到 SQLite。
     *
     * @param sourcePath 未物化的项目 Skill 根。
     * @param targetToSource Skill 根内目标相对路径到项目来源普通文件/真实目录的映射。
     * @param expectedRootHash 扫描缓存记录的未物化 Skill 根 Hash。
     * @param expectedPackagedHash 扫描缓存记录的最终虚拟目录 Hash。
     */
    fun prepareSkillImportAssembly(
        sourcePath: Path,
        targetToSource: Map<String, Path>,
        expectedRootHash: String,
        expectedPackagedHash: String,
        fileHasher: FileHasher,
    ): PreparedSkillImportAssembly {
        validateSkillWorkingDirectory(sourcePath)
        require(fileHasher.hash(sourcePath) == expectedRootHash) { "项目 Skill 根内容已变化，请先刷新项目" }
        val assemblyRoot = normalizedRegistryRoot().resolve(".assembly")
        val staging = assemblyRoot.resolve(UUID.randomUUID().toString()).toAbsolutePath().normalize()
        require(staging.parent == assemblyRoot) { "中央 Skill 组装路径越界：$staging" }
        Files.createDirectories(assemblyRoot)
        return try {
            safeDirectories.copyTree(sourcePath, staging)
            val normalizedMappings = targetToSource.entries
                .map { (rawTarget, source) -> normalizeAssemblyRelativePath(rawTarget) to source }
                .sortedBy { (target, _) -> target.toString() }
            val targetIdentities = mutableListOf<String>()
            normalizedMappings.forEach { (targetRelative, _) ->
                val identity = targetRelative.toString().replace('\\', '/').lowercase()
                require(targetIdentities.none { existing ->
                    existing == identity ||
                        existing.startsWith("$identity/") ||
                        identity.startsWith("$existing/")
                }) { "多个外部依赖目标重叠：$targetRelative" }
                targetIdentities += identity
            }
            normalizedMappings.forEach { (targetRelative, rawSource) ->
                val target = staging.resolve(targetRelative).normalize()
                require(target.startsWith(staging) && target != staging) { "外部依赖目标越出 Skill 根：$targetRelative" }
                require(!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    "外部依赖目标与 Skill 自有内容冲突：$targetRelative"
                }
                val source = rawSource.toAbsolutePath().normalize()
                val attributes = Files.readAttributes(
                    source,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
                require((attributes.isRegularFile || attributes.isDirectory) && !attributes.isOther && !Files.isSymbolicLink(source)) {
                    "外部依赖来源不是普通文件或真实目录：$source"
                }
                // copyTree 对文件和目录使用同一严格规则：不覆盖、不跟随链接、跳过统一忽略项；
                // 失败由外层 catch 清理整个 assembly，不能留下半份目录快照。
                safeDirectories.copyTree(source, target)
            }
            validateSkillWorkingDirectory(staging)
            require(fileHasher.hash(staging) == expectedPackagedHash) {
                "Skill 外部依赖组装结果与扫描缓存 Hash 不一致，请刷新项目后重试"
            }
            PreparedSkillImportAssembly(staging) {
                if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                    safeDirectories.deleteCreatedPath(staging, normalizedRegistryRoot())
                }
            }
        } catch (error: Exception) {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { safeDirectories.deleteCreatedPath(staging, normalizedRegistryRoot()) }
                    .exceptionOrNull()
                    ?.let(error::addSuppressed)
            }
            throw error
        }
    }

    /** 历史快照根位于可编辑 `local/skills` 之外，防止被人工刷新或项目同步误识别。 */
    fun skillHistoryRoot(storageKey: String): Path {
        require(storageKey.matches(Regex("[a-z0-9-]+"))) { "非法中央库 storageKey：$storageKey" }
        return normalizedRegistryRoot().resolve(".history").resolve("skills").resolve(storageKey)
    }

    /** 返回一条 Skill Revision 的 rN 历史目录。 */
    fun skillHistoryPath(storageKey: String, catalogRevision: Long): Path {
        require(catalogRevision > 0) { "Skill Revision 必须大于 0：$catalogRevision" }
        return skillHistoryRoot(storageKey).resolve("r$catalogRevision").toAbsolutePath().normalize()
    }

    /**
     * 将一份已校验 Skill 内容保存为不可变 rN 历史快照。
     *
     * 相同 rN 已存在时只允许其 Hash 与期望值完全一致；不支持原子移动时安全失败。复制过程中发现
     * 符号链接、Junction 或特殊文件会失败并清理 staging，不会生成缺文件的历史版本。
     */
    fun copySkillHistorySnapshot(
        sourcePath: Path,
        storageKey: String,
        catalogRevision: Long,
        expectedHash: String,
        fileHasher: FileHasher,
    ): SnapshotCopyResult {
        val target = skillHistoryPath(storageKey, catalogRevision)
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) { "Skill 历史路径不是目录：$target" }
            require(fileHasher.hash(target) == expectedHash) { "Skill 历史 r$catalogRevision Hash 损坏：$target" }
            return SnapshotCopyResult(target, created = false)
        }

        val staging = normalizedRegistryRoot().resolve(".staging").resolve(UUID.randomUUID().toString())
        Files.createDirectories(staging.parent)
        return try {
            safeDirectories.copyTree(sourcePath, staging)
            require(fileHasher.hash(staging) == expectedHash) { "Skill 历史 staging Hash 与来源不一致：$sourcePath" }
            Files.createDirectories(target.parent)
            atomicMover.move(staging, target)
            SnapshotCopyResult(target, created = true)
        } catch (error: Exception) {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                safeDirectories.deleteCreatedPath(staging, normalizedRegistryRoot())
            }
            throw error
        }
    }

    /**
     * 把项目副本或旧 ACTIVE 快照安全安装为平铺中央工作目录。
     *
     * 返回的句柄必须由调用方在 SQLite 提交后 [PreparedSkillReplacement.commit]，数据库失败时调用
     * [PreparedSkillReplacement.rollback]。这样文件系统和 SQLite 两个独立资源可以通过补偿保持一致。
     */
    fun prepareSkillWorkingReplacement(
        sourcePath: Path,
        targetPath: Path,
        expectedSourceHash: String,
        expectedCurrentHash: String?,
        fileHasher: FileHasher,
    ): PreparedSkillReplacement {
        val root = skillWorkingRoot()
        Files.createDirectories(root)
        val target = targetPath.toAbsolutePath().normalize()
        require(target.parent == root) { "中央 Skill 工作路径越界：$target" }
        safeDirectories.validateTarget(root, target)

        val existed = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        if (existed) {
            require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) { "中央 Skill 工作目标不是目录：$target" }
            val currentHash = fileHasher.hash(target)
            require(expectedCurrentHash != null && currentHash == expectedCurrentHash) {
                "中央 Skill 工作目录存在未刷新的人工修改：$target"
            }
        } else {
            require(expectedCurrentHash == null) { "中央 Skill 工作目录已丢失：$target" }
        }

        val token = UUID.randomUUID().toString()
        val staging = target.parent.resolve(".${target.fileName}.ai-sync-staging-$token")
        val rollback = target.takeIf { existed }?.let { target.parent.resolve(".${target.fileName}.ai-sync-rollback-$token") }
        require(!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) { "中央 Skill staging 已存在：$staging" }
        rollback?.let { require(!Files.exists(it, LinkOption.NOFOLLOW_LINKS)) { "中央 Skill rollback 已存在：$it" } }

        try {
            safeDirectories.copyTree(sourcePath, staging)
            require(fileHasher.hash(staging) == expectedSourceHash) { "中央 Skill staging Hash 与来源不一致：$sourcePath" }
            if (rollback != null) atomicMover.move(target, rollback)
            try {
                atomicMover.move(staging, target)
            } catch (installError: Exception) {
                if (rollback != null && !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    atomicMover.move(rollback, target)
                }
                throw installError
            }
            require(fileHasher.hash(target) == expectedSourceHash) { "中央 Skill 安装后 Hash 校验失败：$target" }
            return PreparedSkillReplacement(
                targetPath = target,
                rollbackPath = rollback,
                registryRoot = root,
                safeDirectories = safeDirectories,
                atomicMover = atomicMover,
            )
        } catch (error: Exception) {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                safeDirectories.deleteCreatedPath(staging, root)
            }
            throw error
        }
    }

    /**
     * 在隔离副本中应用一组已有文件修改，再按整个目录准备中央 Skill 工作区替换。
     *
     * 该方法不会逐个覆盖真实工作文件：先复制当前目录到受控临时目录，在副本内校验并写入所有
     * 正文，再复用 [prepareSkillWorkingReplacement] 将完整目录严格原子安装。返回句柄仍须由调用方
     * 在 SQLite 提交后 `commit`，失败时 `rollback`，从而保证多文件修改不会只成功一部分。
     *
     * @param targetPath 当前中央 Skill 平铺工作目录，必须是 [skillWorkingRoot] 的直接子目录。
     * @param expectedCurrentHash 编辑器打开时的整个目录 Hash，用于拒绝外部并发修改。
     * @param replacements 相对路径到新文件字节的映射；只允许替换目录内已经存在的普通文件，不
     * 支持借编辑器创建、删除文件或跨目录写入。
     * @param fileHasher 目录身份计算器；忽略规则与扫描、Revision 协议保持一致。
     * @return 已安装新目录但尚待数据库提交的补偿句柄。
     * @throws IllegalArgumentException 路径越界、文件不存在、当前 Hash 变化或目录结构非法时抛出。
     * @throws java.nio.file.AtomicMoveNotSupportedException 文件系统不支持严格原子移动时安全失败。
     */
    fun prepareEditedSkillWorkingReplacement(
        targetPath: Path,
        expectedCurrentHash: String,
        replacements: Map<String, ByteArray>,
        fileHasher: FileHasher,
    ): PreparedSkillReplacement {
        require(replacements.isNotEmpty()) { "中央 Skill 编辑内容不能为空。" }
        val root = skillWorkingRoot()
        val target = targetPath.toAbsolutePath().normalize()
        require(target.parent == root) { "中央 Skill 工作路径越界：$target" }
        safeDirectories.validateTarget(root, target)
        require(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) { "中央 Skill 工作目录不存在：$target" }

        val assembly = root.resolve(".${target.fileName}.ai-sync-edit-source-${UUID.randomUUID()}")
        require(!Files.exists(assembly, LinkOption.NOFOLLOW_LINKS)) { "中央 Skill 编辑临时目录已存在：$assembly" }
        try {
            safeDirectories.copyTree(target, assembly)
            replacements.forEach { (relativePathText, bytes) ->
                val relativePath = Path.of(relativePathText).normalize()
                require(relativePathText.isNotBlank() && !relativePath.isAbsolute) {
                    "中央 Skill 编辑文件必须使用非空相对路径：$relativePathText"
                }
                require(relativePath.nameCount > 0 && relativePath.none { part -> part.toString() == ".." }) {
                    "中央 Skill 编辑文件路径包含越界片段：$relativePathText"
                }
                val editedFile = assembly.resolve(relativePath).normalize()
                require(editedFile.startsWith(assembly) && editedFile != assembly) {
                    "中央 Skill 编辑文件路径越界：$relativePathText"
                }
                require(Files.isRegularFile(editedFile, LinkOption.NOFOLLOW_LINKS)) {
                    "中央 Skill 编辑文件不存在或不是普通文件：$relativePathText"
                }
                // 临时目录尚未对用户可见，可直接截断写入；真正工作目录只通过后续目录级原子移动切换。
                Files.write(editedFile, bytes, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
            }
            validateSkillWorkingDirectory(assembly)
            val editedHash = fileHasher.hash(assembly)
            return prepareSkillWorkingReplacement(
                sourcePath = assembly,
                targetPath = target,
                expectedSourceHash = editedHash,
                expectedCurrentHash = expectedCurrentHash,
                fileHasher = fileHasher,
            )
        } finally {
            // 安装流程返回后已不依赖 assembly；清理失败只会留下隐藏临时副本，不影响可回滚句柄语义。
            if (Files.exists(assembly, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { safeDirectories.deleteCreatedPath(assembly, root) }
            }
        }
    }

    /** 固定根路径只归一化一次语义，避免各方法对相对构造参数产生不同解释。 */
    private fun normalizedRegistryRoot(): Path = registryRoot.toAbsolutePath().normalize()
    /**
     * 把已经脱敏和规范化的单文件内容写入中央不可变快照。
     *
     * @param namespace 目标命名空间。
     * @param type 制品类型。
     * @param storageKey 受控制品目录键。
     * @param contentHash 制品 Revision 的身份 Hash，用于幂等对象路径。MCP 等于 canonical 内容 Hash；
     * Rule v2 为来源原文 Hash，以保证同工具往返不变，因此不要求等于 JSON 容器 [content] 的 Hash。
     * @param fileName 快照内文件名，只允许普通文件名，不得包含目录片段。
     * @param content 已脱敏规范化内容；MCP 调用方不得传入原始含密钥配置。
     * @return 快照位置及是否新建。
     */
    fun writeArtifactSnapshot(
        namespace: ArtifactNamespace,
        type: ArtifactType,
        storageKey: String,
        contentHash: String,
        fileName: String,
        content: ByteArray,
    ): SnapshotCopyResult = writeArtifactSnapshotFiles(
        namespace = namespace,
        type = type,
        storageKey = storageKey,
        contentHash = contentHash,
        files = mapOf(fileName to content),
    )

    /**
     * 把一组已经校验的内存文件一次性写成不可变 Revision 目录。
     *
     * 新版 Rule 使用 `rule.json + content.md`，原始 Cursor MDC 还会附带 `source.mdc`。所有文件先写入同一个
     * staging 目录，完成后再整体移动到对象目录，避免应用崩溃时留下只包含部分文件的快照。
     *
     * @param files 相对快照根目录的普通文件名到字节内容映射；首版禁止子目录、空集合和重复名称。
     * @return 对象目录及是否由本次调用创建；已存在相同 Hash 时不改写任何文件。
     */
    fun writeArtifactSnapshotFiles(
        namespace: ArtifactNamespace,
        type: ArtifactType,
        storageKey: String,
        contentHash: String,
        files: Map<String, ByteArray>,
    ): SnapshotCopyResult {
        require(files.isNotEmpty()) { "中央制品快照至少包含一个文件" }
        files.keys.forEach { fileName ->
            require(fileName.isNotBlank() && Path.of(fileName).nameCount == 1) { "非法快照文件名：$fileName" }
        }
        val target = artifactRoot(namespace, type, storageKey).resolve("objects").resolve(contentHash).normalize()
        require(target.startsWith(registryRoot.toAbsolutePath().normalize())) { "中央库目标路径越界" }
        if (Files.exists(target)) return SnapshotCopyResult(target, created = false)
        val staging = registryRoot.resolve(".staging").resolve(UUID.randomUUID().toString()).toAbsolutePath().normalize()
        Files.createDirectories(staging)
        return try {
            // LinkedHashMap 调用方可以控制人工查看顺序，但快照身份由上层 Hash 决定，与写入顺序无关。
            files.forEach { (fileName, content) -> Files.write(staging.resolve(fileName), content) }
            Files.createDirectories(target.parent)
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(staging, target)
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                staging.toFile().deleteRecursively()
                return SnapshotCopyResult(target, created = false)
            }
            SnapshotCopyResult(target, created = true)
        } catch (error: Exception) {
            staging.toFile().deleteRecursively()
            throw error
        }
    }

    /**
     * 删除一次尚未写入数据库的孤立快照，主要用于导入事务失败补偿。
     *
     * @param snapshotPath 必须位于 company/local 的受控制品分区内；方法会递归删除该 Hash 快照。
     */
    fun removeSnapshot(snapshotPath: Path) {
        val normalizedRoot = registryRoot.toAbsolutePath().normalize()
        val normalizedSnapshot = snapshotPath.toAbsolutePath().normalize()
        val allowedRoots = ArtifactNamespace.entries.flatMap { namespace ->
            ArtifactType.entries.map { type ->
                normalizedRoot.resolve(namespace.name.lowercase()).resolve(type.directoryName())
            }
        }
        val historyRoot = normalizedRoot.resolve(".history")
        require(
            allowedRoots.any(normalizedSnapshot::startsWith) || normalizedSnapshot.startsWith(historyRoot),
        ) { "拒绝删除中央库之外的路径：$normalizedSnapshot" }
        normalizedSnapshot.toFile().deleteRecursively()
    }

    /**
     * 将中央制品拥有的文件移动到回收区，为后续数据库事务提供可恢复的文件阶段。
     *
     * 平铺 Skill 同时拥有“可编辑工作目录”和“.history 不可变历史”两棵目录，因此使用同一个
     * 回收批次分别保存为 `working`、`history`；MCP 和 Rule 仍整体移动其制品根。
     * 任一目录移动失败时会按相反顺序恢复此前已经移动的目录，保证数据库删除开始前文件现场完整。
     *
     * @param artifact 需要移除的中央制品；`workingPath` 非空表示采用新版平铺 Skill 布局。
     * @param requireMissingSkillWorkingPath 为 `true` 时仅允许处理工作目录已明确不存在的 Skill，且不把
     * 后续并发出现的同路径目录纳入本批回收。该模式供“刷新中央目录”清理孤立元数据使用，避免用户
     * 在扫描后重新创建目录时，新内容被旧记录的清理动作误移动。
     * @return [StagedArtifactRemoval]；全部目录原本都不存在时 `moved=false`，数据库仍可清理孤立元数据。
     * @throws java.io.IOException 移动或失败补偿失败时抛出，此时数据库删除尚未发生。
     * @throws IllegalArgumentException 缺失目录模式用于非 Skill、工作路径越界或路径未被证明缺失时抛出。
     */
    fun stageArtifactRemoval(
        artifact: CentralArtifact,
        requireMissingSkillWorkingPath: Boolean = false,
    ): StagedArtifactRemoval {
        val trashRoot = normalizedRegistryRoot().resolve(".trash")
        val trashPath = trashRoot.resolve(
            "${artifact.id}-${Instant.now().toEpochMilli()}-${UUID.randomUUID()}",
        ).normalize()
        require(trashPath.startsWith(trashRoot)) { "中央制品回收路径越界：$trashPath" }

        val artifactStorageRoot = artifactRoot(artifact.namespace, artifact.type, artifact.storageKey)
        val targets = if (artifact.type == ArtifactType.SKILL) {
            // 工作目录名面向用户，通常不同于稳定 storageKey；历史目录始终按 storageKey 隔离。
            val workingPath = requireNotNull(artifact.workingPath) {
                "中央 Skill 缺少 working_path，拒绝按其它布局猜测删除：${artifact.name}"
            }.toAbsolutePath().normalize()
            require(workingPath.parent == skillWorkingRoot()) {
                "拒绝移动中央 Skill 根之外的 working_path：$workingPath"
            }
            if (requireMissingSkillWorkingPath) {
                /*
                 * `notExists` 与 `!exists` 的语义不同：只有前者为 true 才代表文件系统明确确认路径缺失；
                 * 权限或短暂 I/O 故障导致“无法判断”时必须保留元数据。缺失模式只回收历史目录，
                 * 即使检查之后同路径被用户重新创建，也不会把这份新内容当作旧制品的一部分移走。
                 */
                require(Files.notExists(workingPath, LinkOption.NOFOLLOW_LINKS)) {
                    "中央 Skill 工作目录未被证明已移除，拒绝自动清理：$workingPath"
                }
                listOf(RemovalTarget(skillHistoryRoot(artifact.storageKey), "history"))
            } else {
                listOf(
                    RemovalTarget(workingPath, "working"),
                    RemovalTarget(skillHistoryRoot(artifact.storageKey), "history"),
                )
            }
        } else {
            require(!requireMissingSkillWorkingPath) { "缺失工作目录清理模式只适用于中央 Skill" }
            listOf(RemovalTarget(artifactStorageRoot, "artifact"))
        }.filter { target -> Files.exists(target.originalPath, LinkOption.NOFOLLOW_LINKS) }

        if (targets.isEmpty()) {
            return StagedArtifactRemoval(trashPath = null, moves = emptyList())
        }

        val completedMoves = mutableListOf<StagedPathMove>()
        try {
            if (targets.size == 1 && targets.single().trashName == "artifact") {
                // MCP/Rule 继续整体回收制品根，保持它们既有恢复和审计路径不变。
                Files.createDirectories(trashPath.parent)
                moveDirectory(targets.single().originalPath, trashPath)
                completedMoves += StagedPathMove(targets.single().originalPath, trashPath)
            } else if (skillWorkingRoot().startsWith(normalizedRegistryRoot())) {
                /*
                 * 默认布局仍把 working/history 放入同一 registry 回收批次，保持既有审计路径和恢复
                 * 结构兼容；只有真正跨出 registry 的自定义 Skill 根才需要分卷回收。
                 */
                Files.createDirectories(trashPath)
                targets.forEach { target ->
                    val itemTrashPath = trashPath.resolve(target.trashName).normalize()
                    require(itemTrashPath.parent == trashPath) { "中央制品回收子路径越界：$itemTrashPath" }
                    moveDirectory(target.originalPath, itemTrashPath)
                    completedMoves += StagedPathMove(target.originalPath, itemTrashPath)
                }
            } else {
                /*
                 * Skill 工作目录可能位于另一块磁盘，不能先移到 registry 的回收区再假装保持原子性。
                 * 工作正文进入自身根下的隐藏回收批次，历史 rN 进入 registry 回收批次；两者分别
                 * 保持同卷原子移动，数据库失败时仍按 moves 倒序恢复。
                 */
                val workingTrashBatch = skillWorkingRoot()
                    .resolve(SKILL_LOCAL_TRASH_DIRECTORY)
                    .resolve(trashPath.fileName.toString())
                    .normalize()
                targets.forEach { target ->
                    val batchRoot = if (target.trashName == "working") workingTrashBatch else trashPath
                    Files.createDirectories(batchRoot)
                    val itemTrashPath = batchRoot.resolve(target.trashName).normalize()
                    require(itemTrashPath.parent == batchRoot) { "中央制品回收子路径越界：$itemTrashPath" }
                    moveDirectory(target.originalPath, itemTrashPath)
                    completedMoves += StagedPathMove(target.originalPath, itemTrashPath)
                }
            }
            return StagedArtifactRemoval(trashPath = trashPath, moves = completedMoves.toList())
        } catch (error: Exception) {
            restoreMovedPaths(completedMoves, error)
            // 多目录回收会预建多个同卷批次目录；只清理恢复后确认为空的目录。
            completedMoves.map { it.trashPath.parent }.distinct().forEach { batchRoot ->
                runCatching { Files.deleteIfExists(batchRoot) }.exceptionOrNull()?.let(error::addSuppressed)
            }
            runCatching { Files.deleteIfExists(trashPath) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    /**
     * 数据库删除失败时把已暂存的制品目录恢复到原位置。
     *
     * 原目录已重新出现时拒绝覆盖并抛出异常，避免并发操作造成数据丢失。
     */
    fun restoreStagedRemoval(staged: StagedArtifactRemoval) {
        if (!staged.moved) return
        restoreMovedPaths(staged.moves)
        staged.moves.map { it.trashPath.parent }.distinct().forEach { batchRoot ->
            // 恢复后批次根必须为空；普通 delete 不会递归触碰任何未知并发文件。
            if (Files.exists(batchRoot, LinkOption.NOFOLLOW_LINKS)) Files.delete(batchRoot)
        }
        staged.trashPath?.let { path ->
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Files.delete(path)
        }
    }

    /**
     * 按逆序恢复一组已移动目录；逆序能先恢复更晚移动的独立历史目录，便于保持阶段操作对称。
     *
     * @param moves 已完成的原路径到回收路径映射。
     * @param primaryError 可空的原始异常；非空时恢复异常作为 suppressed 附加，避免掩盖首个失败原因。
     */
    private fun restoreMovedPaths(moves: List<StagedPathMove>, primaryError: Throwable? = null) {
        var firstRestoreError: Throwable? = null
        moves.asReversed().forEach { move ->
            val restore = runCatching {
                if (!Files.exists(move.trashPath, LinkOption.NOFOLLOW_LINKS)) return@runCatching
                check(!Files.exists(move.originalPath, LinkOption.NOFOLLOW_LINKS)) {
                    "无法恢复中央制品，原路径已存在：${move.originalPath}"
                }
                Files.createDirectories(move.originalPath.parent)
                moveDirectory(move.trashPath, move.originalPath)
            }.exceptionOrNull()
            if (restore != null) {
                if (primaryError != null) {
                    primaryError.addSuppressed(restore)
                } else if (firstRestoreError == null) {
                    firstRestoreError = restore
                } else {
                    firstRestoreError.addSuppressed(restore)
                }
            }
        }
        // 即使一条恢复失败也继续尝试其它独立目录，最后再报告首个错误和其余 suppressed 现场。
        if (primaryError == null) firstRestoreError?.let { error -> throw error }
    }

    /** 根据命名空间和受控 storageKey 计算中央制品根目录。 */
    private fun artifactRoot(namespace: ArtifactNamespace, type: ArtifactType, storageKey: String): Path {
        require(storageKey.matches(Regex("[a-z0-9-]+"))) { "非法中央库 storageKey：$storageKey" }
        return registryRoot
            .resolve(namespace.name.lowercase())
            .resolve(type.directoryName())
            .resolve(storageKey)
            .toAbsolutePath()
            .normalize()
    }

    /** 中央库类型分区名称保持既有复数目录约定。 */
    private fun ArtifactType.directoryName(): String = when (this) {
        ArtifactType.SKILL -> "skills"
        ArtifactType.MCP -> "mcps"
        ArtifactType.RULE -> "rules"
    }

    /** 将外部依赖目标转换为安全的 staging 相对路径。 */
    private fun normalizeAssemblyRelativePath(path: String): Path {
        val normalized = path.replace('\\', '/').removePrefix("./")
        require(normalized.isNotBlank() && !normalized.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
            "外部依赖目标必须是 Skill 根内相对路径：$path"
        }
        val segments = normalized.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." }) {
            "外部依赖目标包含越界或空片段：$path"
        }
        return Path.of(segments.first(), *segments.drop(1).toTypedArray())
    }

    /**
     * 优先使用同卷原子移动；文件系统不支持时退化为普通目录移动。
     * 普通移动仍不会覆盖已存在目标，确保回收与恢复过程不静默丢失内容。
     */
    private fun moveDirectory(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target)
        }
    }

    companion object {
        /**
         * 自定义 Skill 根中的隐藏回收目录。
         *
         * 刷新器只识别直接含 `SKILL.md` 的一级目录，因此该内部目录不会被误登记为中央 Skill。
         */
        private const val SKILL_LOCAL_TRASH_DIRECTORY = ".ai-sync-tool-trash"
    }
}

/** Skill 快照复制结果。 */
data class SnapshotCopyResult(
    val path: Path,
    val created: Boolean,
)

/**
 * 一次中央 Skill 导入的临时物化目录句柄。
 *
 * [close] 只删除 registry 内部本次创建的 `.assembly` 子目录，不影响来源项目、中央工作目录或历史
 * rN。调用方应使用 `use`，确保中央导入成功、失败或数据库补偿异常时都不会残留临时内容。
 */
class PreparedSkillImportAssembly internal constructor(
    val path: Path,
    private val cleanup: () -> Unit,
) : AutoCloseable {
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        cleanup()
    }
}

/**
 * 已安装但尚未完成 SQLite 提交的中央 Skill 工作目录替换句柄。
 *
 * 该对象只允许一次终结：数据库提交成功后调用 [commit] 删除 rollback；数据库失败时调用 [rollback]
 * 恢复原工作目录。方法均限制删除目标位于 registry 根内，禁止把异常路径当成递归删除目标。
 */
class PreparedSkillReplacement internal constructor(
    val targetPath: Path,
    private val rollbackPath: Path?,
    private val registryRoot: Path,
    private val safeDirectories: SafeDirectoryOperations,
    private val atomicMover: AtomicPathMover,
) {
    private var completed: Boolean = false

    /**
     * 数据库已经提交后删除旧工作目录；持久历史快照不受影响。
     *
     * @return rollback 清理失败异常；此时新工作目录和数据库已经一致，调用方只能报告/稍后清理，
     * 不得再调用 [rollback] 把已提交数据库对应的正文撤回。
     */
    fun commit(): Throwable? {
        check(!completed) { "中央 Skill 替换已经结束：$targetPath" }
        // 先终结句柄，再做非权威 rollback 清理；即使删除失败，也禁止上层误把已提交操作倒回旧内容。
        completed = true
        return rollbackPath?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }?.let { rollback ->
            runCatching { safeDirectories.deleteCreatedPath(rollback, registryRoot) }.exceptionOrNull()
        }
    }

    /**
     * 数据库失败时恢复替换前现场。
     *
     * CREATE 场景删除本次新建工作目录；UPDATE 场景先删除新内容，再严格原子恢复 rollback。
     */
    fun rollback() {
        check(!completed) { "中央 Skill 替换已经结束：$targetPath" }
        if (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
            safeDirectories.deleteCreatedPath(targetPath, registryRoot)
        }
        rollbackPath?.let { rollback ->
            require(Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "中央 Skill rollback 不存在：$rollback" }
            atomicMover.move(rollback, targetPath)
        }
        completed = true
    }
}

/**
 * 中央制品删除的文件阶段记录。
 *
 * @property trashPath 本次回收批次路径；受管目录都已缺失时为 `null`。
 * @property moves 已完成的可逆移动；平铺 Skill 最多包含工作目录、历史目录和遗留对象目录。
 */
data class StagedArtifactRemoval(
    val trashPath: Path?,
    val moves: List<StagedPathMove>,
) {
    /** 至少一个受管目录已进入回收区时，数据库失败才需要执行恢复。 */
    val moved: Boolean get() = moves.isNotEmpty()
}

/** 一条可逆文件移动记录；路径均已在 [CentralRegistryStorage] 内完成边界校验。 */
data class StagedPathMove(
    val originalPath: Path,
    val trashPath: Path,
)

/** 删除阶段内部使用的目录和回收子目录名配对，不暴露给应用服务。 */
private data class RemovalTarget(
    val originalPath: Path,
    val trashName: String,
)
