package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.FileChangeType
import com.ttxp.aisync.domain.FileDiff
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * 以文件 SHA-256 清单比较中央快照和项目目标目录。
 *
 * 服务只读取文件，不跟随符号链接，并复用扫描忽略规则。返回结果用于预览未来同步可能产生的
 * 新增、修改和删除；它不是执行指令，[FileChangeType.DELETE] 只有在用户最终确认整份计划并由调用方
 * 传递删除授权后才可进入写入阶段。
 */
class FileDiffService(
    private val fileHasher: FileHasher = FileHasher(),
) {
    /**
     * 比较两棵文件树。
     *
     * @param centralRoot 中央 ACTIVE Revision 快照，必须是存在的普通文件或目录。
     * @param targetRoot 项目目标路径；不存在时按空目录处理。
     * @return 仅包含变化文件的稳定排序列表；内容完全一致时返回空列表。
     * @throws IllegalArgumentException 中央快照不存在或路径类型不受支持时抛出。
     * @throws java.io.IOException 文件遍历或读取失败时抛出；方法没有写入副作用。
     */
    fun compare(centralRoot: Path, targetRoot: Path): List<FileDiff> {
        val centralFiles = captureManifest(centralRoot, required = true)
        val targetFiles = captureManifest(targetRoot, required = false)
        // 取两个清单相对路径的并集，再按字符串排序，保证 Diff 列表在 UI 中的展示顺序稳定、可预测。
        val allPaths = (centralFiles.keys + targetFiles.keys).toSortedSet()

        return allPaths.mapNotNull { relativePath ->
            val centralHash = centralFiles[relativePath]
            val targetHash = targetFiles[relativePath]
            // 三种变化类型的判断依据：
            // - 中央没有但目标有 -> 如果真的同步会被删除（DELETE）；
            // - 中央有但目标没有 -> 同步后会新增（ADD）；
            // - 两边都有但 Hash 不同 -> 同步后内容会被覆盖（MODIFY）；
            // - 两边都有且 Hash 相同 -> 内容一致，不产生 Diff 条目（返回 null 由 mapNotNull 过滤掉）。
            val changeType = when {
                centralHash == null -> FileChangeType.DELETE
                targetHash == null -> FileChangeType.ADD
                centralHash != targetHash -> FileChangeType.MODIFY
                else -> return@mapNotNull null
            }
            FileDiff(relativePath, changeType, centralHash, targetHash)
        }
    }

    /**
     * 生成相对路径到文件 Hash 的不可变清单。
     *
     * 单文件快照使用文件名作为相对路径；目录快照将 Windows `\` 统一为 `/`，保证跨目录稳定比较。
     */
    private fun captureManifest(root: Path, required: Boolean): Map<String, String> {
        val normalizedRoot = root.toAbsolutePath().normalize()
        if (!Files.exists(normalizedRoot)) {
            require(!required) { "中央快照不存在：$normalizedRoot" }
            return emptyMap()
        }
        if (Files.isRegularFile(normalizedRoot)) {
            return mapOf(normalizedRoot.fileName.toString() to fileHasher.hashFile(normalizedRoot))
        }
        require(Files.isDirectory(normalizedRoot)) { "不支持的文件树根路径：$normalizedRoot" }

        val files = linkedMapOf<String, String>()
        Files.walkFileTree(normalizedRoot, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                dir: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                if (dir != normalizedRoot &&
                    (Files.isSymbolicLink(dir) || ScanIgnoreRules.shouldIgnoreDirectory(dir))
                ) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(
                file: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                if (!Files.isSymbolicLink(file) && attrs.isRegularFile && !ScanIgnoreRules.shouldIgnoreFile(file)) {
                    val relativePath = normalizedRoot.relativize(file).toString().replace('\\', '/')
                    files[relativePath] = fileHasher.hashFile(file)
                }
                return FileVisitResult.CONTINUE
            }
        })
        return files.toMap()
    }
}
