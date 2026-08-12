package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.SkillDependencySourceKind
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * 扫描与 Hash 计算共用的“忽略规则”，用来跳过构建产物、版本控制、IDE 配置和缓存等与
 * AI 制品无关、且体积可能很大或频繁变化的目录/文件。
 *
 * 这些规则会被 [FileHasher]（计算目录 Hash 时）、项目扫描服务（发现制品时）以及
 * [FileDiffService]（比较文件差异时）复用，确保“扫描发现”“内容 Hash”“差异比较”三处对
 * “哪些文件应该被忽略”的理解完全一致，不会出现互相矛盾的判断。
 */
object ScanIgnoreRules {
    /**
     * 需要整体跳过的目录名集合（不区分大小写）。
     *
     * 选择这些目录的原因：
     * - `.git`：版本控制内部数据，体积大且与 AI 制品无关；
     * - `.gradle`、`build`、`target`、`out`：构建缓存/产物，内容会随每次构建变化，纳入 Hash
     *   计算毫无意义且拖慢扫描；
     * - `.idea`、`.vscode`（后者未在此列出，因为它作为“项目标志”单独处理）：IDE 私有配置；
     * - `.ai-sync-tool`：本应用自身可能被误放在项目内部的数据目录，避免自我扫描；
     * - `node_modules`：前端依赖，体量巨大且与 AI 制品无关；
     * - `logs`、`cache`：运行时产生的临时数据，内容不稳定。
     */
    private val ignoredDirectories = setOf(
        ".git",
        ".gradle",
        ".idea",
        ".ai-sync-tool",
        "build",
        "target",
        "out",
        "node_modules",
        "logs",
        "cache",
    )

    /** 判断某个目录是否属于上述忽略名单；比较前统一转小写以兼容 Windows 大小写不敏感的目录名。 */
    fun shouldIgnoreDirectory(path: Path): Boolean =
        path.fileName?.toString()?.lowercase() in ignoredDirectories

    /**
     * 判断单个文件是否应当被忽略。
     *
     * 忽略日志、临时文件、编辑器交换文件和 Windows 缩略图缓存，这些文件内容会频繁变化但
     * 与 AI 制品无关，纳入 Hash 计算只会导致“内容其实没变但 Hash 却变了”的误判。
     */
    fun shouldIgnoreFile(path: Path): Boolean {
        val name = path.fileName?.toString()?.lowercase().orEmpty()
        return name.endsWith(".log") ||
            name.endsWith(".tmp") ||
            name.endsWith(".swp") ||
            name == "thumbs.db"
    }
}

/**
 * 基础设施层的内容 Hash 计算器，为文件和目录（Skill 通常是一个目录）统一提供 SHA-256 校验值。
 *
 * 该 Hash 是整个应用判断“内容是否一致”的基础：制品库页面用它比较不同项目的同名 Skill 副本，
 * 中央仓库用它决定要不要创建新 Revision，同步计划引擎用它判断目标是否需要更新。
 * 选择 SHA-256 是因为其冲突概率极低、Java 标准库原生支持，且计算速度对本工具处理的文本类
 * 配置文件/脚本体量完全足够。
 */
class FileHasher {
    /**
     * 根据路径类型自动选择计算方式：普通文件按字节流计算，目录按“目录 Hash”计算。
     *
     * @param path 待计算 Hash 的路径，必须已经存在。
     * @return 64 位十六进制小写 SHA-256 字符串。
     * @throws IllegalArgumentException 当路径既不是普通文件也不是目录时抛出（例如不存在、
     * 是特殊设备文件等）。
     */
    fun hash(path: Path): String = when {
        Files.isRegularFile(path) -> hashFile(path)
        Files.isDirectory(path) -> hashDirectory(path)
        else -> throw IllegalArgumentException("无法计算 Hash，路径不是普通文件或目录：$path")
    }

    /**
     * 计算单个文件内容的 SHA-256。
     *
     * 使用固定大小的缓冲区分块读取（而不是一次性把整个文件读入内存），是为了避免遇到超大文件
     * 时占用过多内存；`input.read` 返回负数表示已经读到文件末尾。
     */
    fun hashFile(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // Files.newInputStream 返回的流实现了 Closeable；use{} 是 Kotlin 标准库提供的资源管理写法，
        // 无论 lambda 正常结束还是抛出异常都会自动调用 close()，等价于 Java 的 try-with-resources。
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        return digest.digest().toHex()
    }

    /**
     * 计算一个目录（典型场景是目录型 Skill）的“整体内容 Hash”。
     *
     * 单个文件的 Hash 只能代表这一个文件；但 Skill 往往由多个文件组成（SKILL.md + 脚本 + 参考资料），
     * 只要任意受管文件发生变化都应该视为“Skill 内容变了”。算法步骤：
     * 1. 遍历目录树，收集所有“相对路径 -> 文件 Hash”的键值对（跳过忽略目录/文件和符号链接）；
     * 2. 按相对路径字符串排序，消除文件系统遍历顺序不确定带来的影响，保证同样的文件集合无论
     *    在哪台机器、哪次运行都能算出相同的最终 Hash；
     * 3. 把排序后的“相对路径 + 分隔符 + 文件 Hash + 换行”依次写入同一个 SHA-256 摘要，
     *    得到能代表整个目录内容的单一 Hash 值。
     *
     * 不跟随符号链接是为了避免出现目录自引用形成的死循环，以及避免读取跳出项目边界的内容。
     *
     * @param root 目录根路径，必须真实存在。
     * @return 代表整个目录内容的 64 位十六进制 SHA-256 字符串。
     */
    fun hashDirectory(root: Path): String {
        val entries = collectDirectoryEntries(root)
        return hashDirectoryEntries(entries)
    }

    /**
     * 计算“目录现有文件 + 外部文件目标映射”的虚拟目录 Hash。
     *
     * 该方法不会创建 staging 或修改 [root]，用于增强识别把根外依赖纳入项目扫描缓存 checksum。
     * [fileOverrides] 的键是最终 Skill 根内使用 `/` 分隔的相对路径，值是当前项目中的来源普通文件。
     * 为避免隐式覆盖，目标与根目录已有文件或其它映射碰撞时直接失败。
     *
     * @throws IllegalArgumentException 目标越界、来源不是普通文件/是链接、目标命中忽略规则或发生碰撞。
     */
    fun hashDirectoryWithExternalFiles(root: Path, fileOverrides: Map<String, Path>): String {
        require(fileOverrides.values.all { source -> Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) }) {
            "单文件虚拟 Hash 只能接收普通文件来源"
        }
        return hashDirectoryWithExternalSources(root, fileOverrides)
    }

    /**
     * 计算“Skill 根 + 外部文件/目录目标映射”的最终虚拟目录 Hash。
     *
     * 目录来源按统一忽略规则展开为目标目录下的受管文件集合；空目录没有目录 Hash 身份，因此由
     * [SkillExternalDependencyPolicy] 拒绝。不同映射目标不允许相同或互为祖先，避免物化顺序影响
     * 结果。该方法不创建目录、不复制来源。
     */
    fun hashDirectoryWithExternalSources(root: Path, sourceMappings: Map<String, Path>): String {
        val entries = collectDirectoryEntries(root).toMap(linkedMapOf()).toMutableMap()
        val reservedTargets = mutableListOf<String>()
        sourceMappings.toSortedMap().forEach { (rawTarget, source) ->
            val target = normalizeManagedRelativePath(rawTarget)
            val targetIdentity = target.lowercase()
            require(reservedTargets.none { reserved -> pathsOverlap(reserved, targetIdentity) }) {
                "多个外部依赖目标重叠：$target"
            }
            // Windows 路径大小写不敏感；即使在大小写敏感文件系统运行测试，也按目标部署语义提前
            // 阻断 `Guide.md` 与 `guide.md` 这种碰撞，避免虚拟 Hash 成功而真实 staging 失败。
            require(entries.keys.none { existing -> existing.equals(target, ignoreCase = true) }) {
                "外部依赖目标与 Skill 已有文件冲突：$target"
            }
            require(!Files.exists(root.resolve(target), LinkOption.NOFOLLOW_LINKS)) {
                "外部依赖目标与 Skill 已有目录或特殊路径冲突：$target"
            }
            var targetParent = Path.of(target).parent
            while (targetParent != null) {
                val parentText = targetParent.toString().replace('\\', '/')
                require(entries.keys.none { existing -> existing.equals(parentText, ignoreCase = true) }) {
                    "外部依赖目标的父路径是 Skill 已有文件：$parentText"
                }
                targetParent = targetParent.parent
            }
            val targetPath = Path.of(target)
            require(!ScanIgnoreRules.shouldIgnoreFile(targetPath)) { "外部依赖目标会被 Hash 忽略：$target" }
            require(targetPath.none { segment -> ScanIgnoreRules.shouldIgnoreDirectory(segment) }) {
                "外部依赖目标位于忽略目录：$target"
            }
            val sourceKind = when {
                Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) -> SkillDependencySourceKind.FILE
                Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) -> SkillDependencySourceKind.DIRECTORY
                else -> throw IllegalArgumentException("外部依赖来源不是普通文件或目录：$source")
            }
            SkillExternalDependencyPolicy.validateSource(source, sourceKind, source.fileName.toString())
            val expandedEntries = when (sourceKind) {
                SkillDependencySourceKind.FILE -> listOf(target to hashFile(source))
                SkillDependencySourceKind.DIRECTORY -> collectDirectoryEntries(source).map { (child, hash) ->
                    "$target/$child" to hash
                }
            }
            expandedEntries.forEach { (finalPath, hash) ->
                require(entries.keys.none { existing -> existing.equals(finalPath, ignoreCase = true) }) {
                    "外部依赖展开后与 Skill 内容冲突：$finalPath"
                }
                entries[finalPath] = hash
            }
            reservedTargets += targetIdentity
        }
        return hashDirectoryEntries(entries.entries.map { it.key to it.value })
    }

    /** 收集目录中全部受管文件的稳定相对路径和文件 Hash。 */
    private fun collectDirectoryEntries(root: Path): List<Pair<String, String>> {
        val entries = mutableListOf<Pair<String, String>>()

        // Files.walkFileTree + SimpleFileVisitor 是 Java NIO 提供的目录树遍历方式：
        // preVisitDirectory 在进入一个目录之前调用，可以通过返回值控制是否继续深入该目录；
        // visitFile 对遍历到的每个普通文件调用一次。
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                dir: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                // root 自身不应被当作"子目录"检查是否忽略（否则如果根目录名恰好叫 build 之类会被误跳过）；
                // 命中忽略规则或符号链接时返回 SKIP_SUBTREE，跳过整个子树而不是仅跳过这一层。
                if (dir != root && (Files.isSymbolicLink(dir) || ScanIgnoreRules.shouldIgnoreDirectory(dir))) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(
                file: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                if (!Files.isSymbolicLink(file) &&
                    attrs.isRegularFile &&
                    !ScanIgnoreRules.shouldIgnoreFile(file)
                ) {
                    // 统一把 Windows 路径分隔符 '\' 替换为 '/'，确保相同的目录结构无论在
                    // Windows 还是类 Unix 系统上计算出的相对路径字符串完全一致，从而 Hash 也一致。
                    val relativePath = root.relativize(file).toString().replace('\\', '/')
                    entries += relativePath to hashFile(file)
                }
                return FileVisitResult.CONTINUE
            }
        })
        return entries
    }

    /** 对已经完成边界校验的相对路径和文件 Hash 使用统一目录摘要算法。 */
    private fun hashDirectoryEntries(entries: List<Pair<String, String>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // 按相对路径排序后再逐条喂入摘要，是保证目录 Hash 与遍历顺序无关、结果确定性的关键步骤。
        entries.sortedBy { it.first }.forEach { (relativePath, fileHash) ->
            digest.update(relativePath.toByteArray(StandardCharsets.UTF_8))
            // 用 NUL 字节（0）和换行分隔路径与 Hash、以及不同条目之间的边界，
            // 防止不同的路径/Hash 组合拼接后产生相同字节序列（例如 "ab" + "c" 和 "a" + "bc"）。
            digest.update(0)
            digest.update(fileHash.toByteArray(StandardCharsets.US_ASCII))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().toHex()
    }

    /** 将用户输入的目标路径规范化为不可越界的 Skill 根内形式。 */
    private fun normalizeManagedRelativePath(path: String): String {
        val normalized = path.replace('\\', '/').removePrefix("./")
        require(normalized.isNotBlank() && !normalized.startsWith('/')) { "外部依赖目标必须是相对路径：$path" }
        val segments = normalized.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." }) {
            "外部依赖目标包含空片段或越界片段：$path"
        }
        require(!Regex("^[A-Za-z]:").containsMatchIn(normalized)) { "外部依赖目标不能包含盘符：$path" }
        return segments.joinToString("/")
    }

    /** 目标相同或互为祖先时，文件/目录物化会发生顺序相关覆盖，必须提前拒绝。 */
    private fun pathsOverlap(left: String, right: String): Boolean =
        left == right || left.startsWith("$right/") || right.startsWith("$left/")

    /** 把字节数组转换成小写十六进制字符串，例如 SHA-256 摘要的常见展示形式。 */
    private fun ByteArray.toHex(): String = joinToString(separator = "") { byte -> "%02x".format(byte) }
}
