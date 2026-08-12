package com.ttxp.aisync.infrastructure

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * 同盘目录切换的最小抽象，主要用于让故障回滚测试可以稳定模拟 Windows 文件占用。
 */
fun interface AtomicPathMover {
    /**
     * 使用文件系统原子重命名把 [source] 移到 [target]。
     *
     * 实现不得降级为逐文件复制或非原子移动；不支持时必须抛出异常，让上层保留旧目标。
     */
    fun move(source: Path, target: Path)
}

/** Java NIO 的严格原子移动实现；不使用 `REPLACE_EXISTING`，防止意外覆盖未记录路径。 */
object NioAtomicPathMover : AtomicPathMover {
    /** {@inheritDoc} */
    override fun move(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (unsupported: AtomicMoveNotSupportedException) {
            throw IllegalStateException("当前文件系统不支持同盘原子目录替换：$source -> $target", unsupported)
        }
    }
}

/**
 * 同步执行器专用的安全文件树操作。
 *
 * 复制不跟随符号链接，也不会复制被统一忽略规则排除的缓存。删除仅允许调用方明确传入的目标，
 * 并拒绝删除项目根本身；这里不提供任意字符串拼接的删除接口，降低路径逃逸风险。
 */
class SafeDirectoryOperations {
    /**
     * 复核目标位于项目根内且路径链没有符号链接、junction 或其它特殊文件。
     *
     * @param projectRoot 已登记项目根，必须存在且为真实目录。
     * @param target 要创建或替换的目标绝对路径，必须严格位于项目根之下。
     * @throws IllegalArgumentException 路径越界、根不存在或命中特殊链接时抛出。
     */
    fun validateTarget(projectRoot: Path, target: Path) {
        val root = projectRoot.toAbsolutePath().normalize()
        val normalizedTarget = target.toAbsolutePath().normalize()
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) { "项目根目录不存在：$root" }
        require(normalizedTarget.startsWith(root) && normalizedTarget != root) { "同步目标越过项目边界：$normalizedTarget" }

        var cursor: Path? = normalizedTarget
        while (cursor != null && cursor.startsWith(root)) {
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                val attributes = Files.readAttributes(cursor, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                // Windows junction 在部分 JDK/文件系统组合中表现为 symbolicLink 或 isOther；两者均拒绝。
                require(!Files.isSymbolicLink(cursor) && !attributes.isOther) { "同步路径包含符号链接或 junction：$cursor" }
            }
            if (cursor == root) break
            cursor = cursor.parent
        }

        val existingParent = generateSequence(normalizedTarget.parent) { it.parent }
            .firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
            ?: error("找不到同步目标的现有父目录：$normalizedTarget")
        require(existingParent.toRealPath().startsWith(root.toRealPath())) { "同步目标真实父目录越过项目边界：$existingParent" }
    }

    /**
     * 把文件或目录快照复制到不存在的 [target]。
     *
     * 源树中出现符号链接或特殊文件时直接失败，而不是跳过后产生与中央 Hash 不一致的半份副本。
     * 方法可能创建目标；失败时调用方应通过 [deleteCreatedPath] 清理该 staging/备份目录。
     */
    fun copyTree(source: Path, target: Path) {
        val normalizedSource = source.toAbsolutePath().normalize()
        val normalizedTarget = target.toAbsolutePath().normalize()
        require(Files.exists(normalizedSource, LinkOption.NOFOLLOW_LINKS)) { "复制源不存在：$normalizedSource" }
        require(!Files.exists(normalizedTarget, LinkOption.NOFOLLOW_LINKS)) { "复制目标已经存在：$normalizedTarget" }
        normalizedTarget.parent?.let(Files::createDirectories)

        if (Files.isRegularFile(normalizedSource, LinkOption.NOFOLLOW_LINKS)) {
            Files.copy(normalizedSource, normalizedTarget, StandardCopyOption.COPY_ATTRIBUTES)
            return
        }
        require(Files.isDirectory(normalizedSource, LinkOption.NOFOLLOW_LINKS)) { "复制源不是普通文件或目录：$normalizedSource" }
        Files.walkFileTree(normalizedSource, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(dir) && !attrs.isOther) { "复制源包含链接或特殊目录：$dir" }
                if (dir != normalizedSource && ScanIgnoreRules.shouldIgnoreDirectory(dir)) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                val relative = normalizedSource.relativize(dir)
                Files.createDirectories(normalizedTarget.resolve(relative))
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!Files.isSymbolicLink(file) && attrs.isRegularFile) { "复制源包含链接或特殊文件：$file" }
                if (!ScanIgnoreRules.shouldIgnoreFile(file)) {
                    Files.copy(file, normalizedTarget.resolve(normalizedSource.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES)
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    /**
     * 删除由当前同步作业创建或明确接管的文件树。
     *
     * @param path 待删除路径；不存在时幂等返回。
     * @param forbiddenRoot 项目根或备份根的保护边界，禁止删除边界本身及其祖先。
     */
    fun deleteCreatedPath(path: Path, forbiddenRoot: Path) {
        val normalized = path.toAbsolutePath().normalize()
        val protected = forbiddenRoot.toAbsolutePath().normalize()
        require(normalized != protected && normalized.startsWith(protected)) {
            "拒绝删除受保护路径：$normalized"
        }
        if (!Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(normalized, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /**
     * 从 [start] 向上删除同步过程新建的空父目录，最多到 [boundary] 的下一层，绝不删除边界本身。
     *
     * 目录一旦包含任何用户文件便停止，避免 CREATE 失败清理 `.codex/skills` 或 `.agents/skills` 时误删已有配置。
     */
    fun deleteEmptyParents(start: Path?, boundary: Path) {
        val protected = boundary.toAbsolutePath().normalize()
        var current = start?.toAbsolutePath()?.normalize()
        while (current != null && current != protected && current.startsWith(protected)) {
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) break
            Files.newDirectoryStream(current).use { entries -> if (entries.iterator().hasNext()) return }
            Files.delete(current)
            current = current.parent
        }
    }
}
