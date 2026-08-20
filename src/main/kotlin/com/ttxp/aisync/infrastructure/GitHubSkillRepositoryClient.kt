package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.DiscoverableRepositorySkill
import com.ttxp.aisync.domain.SkillRepository
import java.io.InputStream
import java.net.URI
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Duration
import java.util.Comparator
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 下载、受限解压并扫描一个公开 GitHub Skill 仓库。
 *
 * 该客户端只在系统临时目录中工作，不知道中央数据库和项目目录。所有仓库字段在进入 URL 前经过
 * 白名单校验；HTTP 重定向仅允许从 `github.com` 到 GitHub 官方归档域名，响应体、ZIP 条目、单文件
 * 和解压后总量均有硬上限。调用方必须关闭 [DownloadedSkillRepository] 清理临时内容。
 *
 * 当前版本不读取或保存 GitHub Token，因此只支持公开仓库。实例不保存可变下载状态，可由后台
 * IO 协程调用；同一仓库的 UI 操作仍应串行，避免重复消耗带宽。
 */
class GitHubSkillRepositoryClient(
    private val downloader: SkillRepositoryArchiveDownloader = JdkGitHubArchiveDownloader(),
    private val fileHasher: FileHasher = FileHasher(),
) {
    /**
     * 下载并扫描仓库中的全部 Skill。
     *
     * @param repository 已持久化的公开 GitHub 仓库配置；必须处于启用状态。
     * @return 持有仓库临时快照和每个 Skill 真实目录的关闭句柄。
     * @throws IllegalArgumentException 仓库坐标、归档结构或 Skill 路径不安全时抛出。
     * @throws java.io.IOException 网络落盘、ZIP 解压或文件读取失败时抛出。
     * 临时目录在任意失败路径都会尽力清理；本方法不修改中央制品库。
     */
    fun download(repository: SkillRepository): DownloadedSkillRepository {
        require(repository.enabled) { "Skill 仓库已停用：${repository.coordinate}" }
        validateRepositoryCoordinates(repository.owner, repository.name, repository.branch)

        val temporaryRoot = Files.createTempDirectory("ai-sync-skill-repo-")
        return try {
            val archive = temporaryRoot.resolve("repository.zip")
            val resolvedBranch = downloader.download(repository, archive)
            val extractedRoot = temporaryRoot.resolve("contents")
            Files.createDirectory(extractedRoot)
            extractArchive(archive, extractedRoot)
            val repositoryRoot = resolveRepositoryRoot(extractedRoot)
            val discovered = discoverSkills(repository, repositoryRoot)
            require(discovered.isNotEmpty()) { "仓库 ${repository.coordinate} 中没有发现普通 SKILL.md。" }
            DownloadedSkillRepository(
                repository = repository,
                resolvedBranch = resolvedBranch,
                skills = discovered.map { it.first },
                pathsByDirectory = discovered.associate { it.first.directory to it.second },
                temporaryRoot = temporaryRoot,
            )
        } catch (error: Exception) {
            runCatching { deleteRepositoryTemporaryTree(temporaryRoot) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    /** 逐条解压并按实际写入字节计费；重复路径使用 CREATE_NEW 直接失败，避免覆盖顺序影响结果。 */
    private fun extractArchive(archive: Path, extractedRoot: Path) {
        var entryCount = 0
        var totalBytes = 0L
        ZipInputStream(Files.newInputStream(archive)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                entryCount += 1
                require(entryCount <= MAX_ARCHIVE_ENTRIES) {
                    "Skill 仓库 ZIP 条目数超过上限 $MAX_ARCHIVE_ENTRIES。"
                }
                val target = resolveArchiveEntry(extractedRoot, entry.name)
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    var fileBytes = 0L
                    Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            fileBytes += count
                            totalBytes += count
                            require(fileBytes <= MAX_ARCHIVE_FILE_BYTES) {
                                "Skill 仓库单文件解压后超过 ${MAX_ARCHIVE_FILE_BYTES / MEBIBYTE} MiB：${entry.name}"
                            }
                            require(totalBytes <= MAX_ARCHIVE_TOTAL_BYTES) {
                                "Skill 仓库解压后总大小超过 ${MAX_ARCHIVE_TOTAL_BYTES / MEBIBYTE} MiB。"
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                input.closeEntry()
            }
        }
        require(entryCount > 0) { "Skill 仓库 ZIP 为空。" }
    }

    /** ZIP 条目在剥离前不可信；统一路径分隔符后拒绝绝对路径、盘符和任何逃出临时根的结果。 */
    private fun resolveArchiveEntry(extractedRoot: Path, rawName: String): Path {
        val portable = rawName.replace('\\', '/')
        require(portable.isNotBlank() && !portable.startsWith('/')) { "Skill 仓库包含非法 ZIP 路径：$rawName" }
        require(!WINDOWS_DRIVE_PREFIX.containsMatchIn(portable)) { "Skill 仓库 ZIP 不允许盘符路径：$rawName" }
        val target = extractedRoot.resolve(portable).normalize()
        require(target != extractedRoot && target.startsWith(extractedRoot)) { "Skill 仓库 ZIP 路径越界：$rawName" }
        return target
    }

    /** GitHub 归档通常只有一层 `<repo>-<ref>` 包装目录；异常多根归档仍从解压根扫描。 */
    private fun resolveRepositoryRoot(extractedRoot: Path): Path {
        val children = Files.list(extractedRoot).use { stream -> stream.toList() }
        return if (children.size == 1 && Files.isDirectory(children.single(), LinkOption.NOFOLLOW_LINKS)) {
            children.single()
        } else {
            extractedRoot
        }
    }

    /**
     * 递归发现含普通 SKILL.md 的目录；命中后停止深入该子树，避免把一个 Skill 自带的示例目录
     * 误识别成第二个并列 Skill。隐藏目录和统一忽略目录不会参与仓库发现。
     */
    private fun discoverSkills(
        repository: SkillRepository,
        repositoryRoot: Path,
    ): List<Pair<DiscoverableRepositorySkill, Path>> {
        val results = mutableListOf<Pair<DiscoverableRepositorySkill, Path>>()
        Files.walkFileTree(repositoryRoot, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir != repositoryRoot) {
                    val name = dir.fileName?.toString().orEmpty()
                    if (name.startsWith('.') || ScanIgnoreRules.shouldIgnoreDirectory(dir)) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                }
                require(!Files.isSymbolicLink(dir) && attrs.isDirectory) { "Skill 仓库包含链接或特殊目录：$dir" }
                val manifest = dir.resolve(SKILL_MANIFEST)
                if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
                    require(Files.size(manifest) <= MAX_MANIFEST_BYTES) {
                        "仓库中的 SKILL.md 超过 ${MAX_MANIFEST_BYTES / 1024} KiB：$manifest"
                    }
                    validateDiscoveredSkillTree(dir)
                    val relative = repositoryRoot.relativize(dir).toString().replace('\\', '/')
                    val installName = if (relative.isBlank()) repository.name else dir.fileName.toString()
                    validateInstallName(installName)
                    val metadata = SkillFrontmatterParser.parse(manifest)
                    // 仓库列表与最终中央导入必须共享同一逻辑身份；否则卡片显示 name、下载却按目录名
                    // 建档，会导致状态无法关联。非法显式 name 直接使本次只读刷新失败并提示修复仓库。
                    val displayName = SkillNamePolicy.resolve(metadata, installName)
                    val description = metadata["description"].orEmpty().trim().take(MAX_DESCRIPTION_CHARS)
                    results += DiscoverableRepositorySkill(
                        repositoryId = repository.id,
                        directory = relative,
                        installName = installName,
                        displayName = displayName,
                        description = description,
                        contentHash = fileHasher.hash(dir),
                    ) to dir
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }
        })
        val duplicateInstallNames = results
            .groupBy { (skill, _) -> skill.installName.lowercase(Locale.ROOT) }
            .filterValues { matches -> matches.size > 1 }
        require(duplicateInstallNames.isEmpty()) {
            val names = duplicateInstallNames.values.joinToString { matches ->
                matches.joinToString(" / ") { (skill, _) -> skill.directory }
            }
            "仓库中存在会写入同一中央目录的同名 Skill，请调整仓库结构后重试：$names"
        }
        return results.sortedBy { (skill, _) -> skill.directory.lowercase(Locale.ROOT) }
    }

    /** 对最终会进入中央库的整棵 Skill 再执行链接/特殊文件校验，不能只校验 SKILL.md。 */
    private fun validateDiscoveredSkillTree(root: Path) {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(dir) && attrs.isDirectory) { "仓库 Skill 包含链接或特殊目录：$dir" }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(file) && attrs.isRegularFile) { "仓库 Skill 包含链接或特殊文件：$file" }
                return FileVisitResult.CONTINUE
            }
        })
    }

    private companion object {
        const val SKILL_MANIFEST: String = "SKILL.md"
        const val MAX_ARCHIVE_ENTRIES: Int = 10_000
        const val MAX_ARCHIVE_FILE_BYTES: Long = 64L * 1024L * 1024L
        const val MAX_ARCHIVE_TOTAL_BYTES: Long = 256L * 1024L * 1024L
        const val MAX_MANIFEST_BYTES: Long = 512L * 1024L
        const val MAX_DESCRIPTION_CHARS: Int = 500
        const val COPY_BUFFER_BYTES: Int = 16 * 1024
        const val MEBIBYTE: Long = 1024L * 1024L
        val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:")
    }
}

/**
 * 仓库 ZIP 的可替换下载边界。
 *
 * 测试可注入本地固定 ZIP，生产实现则执行受限 HTTPS 下载。实现必须完整创建 [destination]，失败时
 * 可以留下部分文件，由持有临时根的上层统一清理。
 */
fun interface SkillRepositoryArchiveDownloader {
    /** 下载仓库归档并返回实际使用的分支；不得修改临时根之外的路径。 */
    fun download(repository: SkillRepository, destination: Path): String
}

/** 使用 JDK 17 HttpClient 下载公开 GitHub branch ZIP，不依赖系统 Git 或 GitHub CLI。 */
class JdkGitHubArchiveDownloader(
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
) : SkillRepositoryArchiveDownloader {
    /**
     * 使用显式代理选择器创建下载器。
     *
     * [HttpClient] 在构建后不可修改代理；选择器自身会在每次请求时读取最新应用设置，因此设置保存
     * 后无需重建下载器。连接和请求超时仍与直连保持一致，避免代理故障无限占用仓库窗口。
     *
     * @param proxySelector 已组合应用设置、环境变量、系统代理和直连优先级的选择器。
     */
    constructor(proxySelector: ProxySelector) : this(
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(proxySelector)
            .build(),
    )

    /**
     * 最多跟随三次 GitHub 官方重定向，并按实际读取字节限制压缩体为 128 MiB。
     * 非 2xx、非官方重定向、超时或超限均失败；不会回退到其它分支，避免配置与实际来源不一致。
     */
    override fun download(repository: SkillRepository, destination: Path): String {
        validateRepositoryCoordinates(repository.owner, repository.name, repository.branch)
        var uri = buildArchiveUri(repository)
        repeat(MAX_REDIRECTS + 1) { redirectIndex ->
            val request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(60))
                .header("Accept", "application/zip")
                .header("User-Agent", "AI-Sync-Tool/skill-repository")
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            response.body().use { body ->
                when {
                    response.statusCode() in 200..299 -> {
                        Files.newOutputStream(destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                            copyDownloadedArchive(body, output)
                        }
                        return repository.branch
                    }
                    response.statusCode() in 300..399 && redirectIndex < MAX_REDIRECTS -> {
                        val location = response.headers().firstValue("Location").orElseThrow {
                            IllegalStateException("GitHub Skill 仓库重定向缺少 Location。")
                        }
                        val redirected = uri.resolve(location)
                        require(redirected.scheme.equals("https", ignoreCase = true) && redirected.host in ALLOWED_DOWNLOAD_HOSTS) {
                            "拒绝把 Skill 仓库下载重定向到非 GitHub 域名：${redirected.host}"
                        }
                        uri = redirected
                    }
                    else -> error("下载 GitHub Skill 仓库失败，HTTP ${response.statusCode()}：${repository.coordinate}")
                }
            }
        }
        error("GitHub Skill 仓库重定向次数超过上限 $MAX_REDIRECTS。")
    }

    /** 分块复制并按实际响应字节计费，不能信任可能缺失或伪造的 Content-Length。 */
    private fun copyDownloadedArchive(input: InputStream, output: java.io.OutputStream) {
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return
            if (count == 0) continue
            total += count
            require(total <= MAX_ARCHIVE_DOWNLOAD_BYTES) {
                "GitHub Skill 仓库压缩体超过 ${MAX_ARCHIVE_DOWNLOAD_BYTES / 1024 / 1024} MiB。"
            }
            output.write(buffer, 0, count)
        }
    }

    /** branch 逐段编码，保留合法 `/` 层级但禁止它改变 owner/repository 路径。 */
    private fun buildArchiveUri(repository: SkillRepository): URI {
        val encodedBranch = repository.branch.split('/').joinToString("/") { segment ->
            java.net.URLEncoder.encode(segment, Charsets.UTF_8).replace("+", "%20")
        }
        return URI.create(
            "https://github.com/${repository.owner}/${repository.name}/archive/refs/heads/$encodedBranch.zip",
        )
    }

    private companion object {
        const val MAX_REDIRECTS: Int = 3
        const val MAX_ARCHIVE_DOWNLOAD_BYTES: Long = 128L * 1024L * 1024L
        val ALLOWED_DOWNLOAD_HOSTS: Set<String> = setOf("github.com", "codeload.github.com")
    }
}

/**
 * 一次仓库下载会话；Skill 路径只能在会话关闭前交给中央导入服务使用。
 *
 * @property repository 来源仓库配置。
 * @property resolvedBranch 实际下载分支。
 * @property skills 当前快照发现的全部 Skill。
 */
class DownloadedSkillRepository internal constructor(
    val repository: SkillRepository,
    val resolvedBranch: String,
    val skills: List<DiscoverableRepositorySkill>,
    private val pathsByDirectory: Map<String, Path>,
    private val temporaryRoot: Path,
) : AutoCloseable {
    /**
     * 返回快照中某个精确 Skill 的临时目录，并同时复核 repositoryId、目录和 Hash。
     * 该校验让用户点击刷新后的旧卡片不能在下一次下载内容已变化时静默安装其它版本。
     */
    fun resolveSkill(expected: DiscoverableRepositorySkill, fileHasher: FileHasher = FileHasher()): Path {
        require(expected.repositoryId == repository.id) { "Skill 不属于当前仓库：${expected.displayName}" }
        val path = pathsByDirectory[expected.directory] ?: error("仓库刷新后已找不到 Skill：${expected.directory}")
        check(fileHasher.hash(path) == expected.contentHash) {
            "仓库 Skill 内容已变化，请刷新仓库列表后重新下载：${expected.displayName}"
        }
        return path
    }

    /** 清理下载 ZIP 和全部解压内容；重复关闭保持幂等。 */
    override fun close() {
        deleteRepositoryTemporaryTree(temporaryRoot)
    }
}

/** GitHub owner/repository/branch 会进入 URL，必须在唯一收敛点使用严格白名单校验。 */
internal fun validateRepositoryCoordinates(owner: String, name: String, branch: String) {
    require(owner.isNotBlank() && owner.length <= 39 && owner.all { it.isAsciiLetterOrDigit() || it == '-' }) {
        "GitHub owner 只允许 1-39 位字母、数字或连字符。"
    }
    require(name.isNotBlank() && name.length <= 100 && name !in setOf(".", "..")) {
        "GitHub 仓库名不能为空、`.` 或 `..`。"
    }
    require(name.all { it.isAsciiLetterOrDigit() || it in setOf('.', '-', '_') }) {
        "GitHub 仓库名包含不支持的字符。"
    }
    require(branch.isNotBlank() && branch.length <= 255 && !branch.startsWith('/') && !branch.endsWith('/')) {
        "GitHub 分支不能为空，也不能以 `/` 开头或结尾。"
    }
    require(!branch.contains("//") && !branch.contains("@{") && branch.split('/').all { segment ->
        segment.isNotBlank() && segment !in setOf(".", "..") && !segment.startsWith('.') &&
            !segment.endsWith('.') && !segment.endsWith(".lock", ignoreCase = true) &&
            segment.all { char -> char.isAsciiLetterOrDigit() || char in setOf('-', '_', '.') }
    }) {
        "GitHub 分支包含不安全的路径片段或字符。"
    }
}

/** GitHub 坐标只允许 ASCII 字母数字，避免未编码 Unicode 直接进入 URI 路径。 */
private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

/** 中央平铺目录只接受一个可维护名称，拒绝路径、控制字符和 Windows 文件名保留字符。 */
private fun validateInstallName(name: String) {
    require(name.isNotBlank() && name.length <= 120 && name !in setOf(".", "..")) { "Skill 安装目录名无效：$name" }
    require(name.none { it.isISOControl() || it in "<>:\"/\\|?*" }) { "Skill 安装目录名包含不安全字符：$name" }
}

/** 只删除本模块创建的精确临时根；按深度倒序避免父目录先删。 */
private fun deleteRepositoryTemporaryTree(root: Path) {
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
    Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
}
