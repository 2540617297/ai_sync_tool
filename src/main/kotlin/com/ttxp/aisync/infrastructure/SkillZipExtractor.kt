package com.ttxp.aisync.infrastructure

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Comparator
import java.util.zip.ZipInputStream

/**
 * 把用户选择的 ZIP 安全解包为一次性 Skill 导入目录。
 *
 * ZIP 只是输入载体，不会直接进入中央仓库。解包器先阻断绝对路径、父目录穿越、重复文件和解压炸弹，
 * 再要求压缩包根目录或唯一一级包装目录直接包含普通 `SKILL.md`。调用方必须通过 [SkillZipExtraction.close]
 * 清理临时目录，并继续使用中央 Skill 的结构、Hash、Revision 与原子替换校验完成真实导入。
 *
 * 实例不保存状态，可由多个后台任务并发调用；每次调用都使用独立系统临时目录。
 */
class SkillZipExtractor {
    /**
     * 解包一个本地 ZIP，并定位其中唯一可导入的 Skill 根目录。
     *
     * @param zipFile 用户明确选择的 ZIP 普通文件；不可为空，不接受符号链接或其它扩展名。
     * @return 持有临时目录的解包结果；调用方使用完毕后必须关闭。
     * @throws IllegalArgumentException 文件类型、条目路径、包体上限或 Skill 根结构不符合约束时抛出。
     * @throws java.io.IOException ZIP 读取、临时文件创建或清理失败时抛出。
     * 本方法只读源 ZIP、只写系统临时目录，不修改中央库、项目或用户配置。
     */
    fun extract(zipFile: Path): SkillZipExtraction {
        val source = zipFile.toAbsolutePath().normalize()
        require(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) { "请选择可读取的普通 ZIP 文件：$source" }
        require(source.fileName.toString().endsWith(".zip", ignoreCase = true)) { "Skill 压缩包必须使用 .zip 扩展名。" }

        val temporaryRoot = Files.createTempDirectory("ai-sync-skill-zip-")
        return try {
            val extractedRoot = temporaryRoot.resolve("contents")
            Files.createDirectory(extractedRoot)
            extractEntries(source, extractedRoot)
            val skillRoot = resolveSkillRoot(extractedRoot)
            val skillName = if (skillRoot == extractedRoot) {
                // 根级 SKILL.md 没有包装目录可提供名称，因此采用用户可见的 ZIP 文件名。
                source.fileName.toString().removeSuffixCaseInsensitive(".zip")
            } else {
                skillRoot.fileName.toString()
            }
            SkillZipExtraction(skillRoot, skillName, temporaryRoot)
        } catch (error: Exception) {
            runCatching { deleteTemporaryTree(temporaryRoot) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    /** 逐条流式解压并在写盘过程中执行数量和解压后体积上限，避免先信任 ZIP 声明尺寸。 */
    private fun extractEntries(zipFile: Path, extractedRoot: Path) {
        var entryCount = 0
        var totalBytes = 0L
        ZipInputStream(Files.newInputStream(zipFile)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                entryCount += 1
                require(entryCount <= MAX_ENTRY_COUNT) { "Skill ZIP 条目数超过上限 $MAX_ENTRY_COUNT。" }
                val target = resolveEntryTarget(extractedRoot, entry.name)
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    var fileBytes = 0L
                    Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_SIZE_BYTES)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            fileBytes += count
                            totalBytes += count
                            require(fileBytes <= MAX_FILE_BYTES) {
                                "Skill ZIP 单文件解压后超过 ${MAX_FILE_BYTES / MEBIBYTE} MiB：${entry.name}"
                            }
                            require(totalBytes <= MAX_TOTAL_BYTES) {
                                "Skill ZIP 解压后总大小超过 ${MAX_TOTAL_BYTES / MEBIBYTE} MiB。"
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                input.closeEntry()
            }
        }
        require(entryCount > 0) { "Skill ZIP 不能为空。" }
    }

    /** 把 ZIP 的 `/` 与恶意 Windows `\\` 分隔符统一后验证目标仍严格位于临时根内。 */
    private fun resolveEntryTarget(extractedRoot: Path, rawName: String): Path {
        val portableName = rawName.replace('\\', '/')
        require(portableName.isNotBlank()) { "Skill ZIP 包含空条目名。" }
        require(!portableName.startsWith('/')) { "Skill ZIP 不允许绝对路径条目：$rawName" }
        require(!WINDOWS_DRIVE_PREFIX.containsMatchIn(portableName)) { "Skill ZIP 不允许盘符路径条目：$rawName" }
        val target = extractedRoot.resolve(portableName).normalize()
        require(target != extractedRoot && target.startsWith(extractedRoot)) { "Skill ZIP 条目越过解压目录：$rawName" }
        return target
    }

    /** 接受“根级 Skill”或常见的“ZIP/单一目录/Skill”两种结构，拒绝歧义的多 Skill 包。 */
    private fun resolveSkillRoot(extractedRoot: Path): Path {
        if (Files.isRegularFile(extractedRoot.resolve(SKILL_MANIFEST), LinkOption.NOFOLLOW_LINKS)) return extractedRoot
        val children = Files.list(extractedRoot).use { stream -> stream.toList() }
        require(children.size == 1 && Files.isDirectory(children.single(), LinkOption.NOFOLLOW_LINKS)) {
            "Skill ZIP 必须在根目录包含 $SKILL_MANIFEST，或只包含一个直接含该文件的顶层目录。"
        }
        val wrappedRoot = children.single()
        require(Files.isRegularFile(wrappedRoot.resolve(SKILL_MANIFEST), LinkOption.NOFOLLOW_LINKS)) {
            "Skill ZIP 的顶层目录必须直接包含普通 $SKILL_MANIFEST。"
        }
        return wrappedRoot
    }

    private companion object {
        /** 与增强识别目录快照一致的文件数量级，并额外容纳目录条目。 */
        const val MAX_ENTRY_COUNT: Int = 4_000
        /** 单个文件最多 64 MiB，避免恶意压缩包耗尽本地磁盘。 */
        const val MAX_FILE_BYTES: Long = 64L * 1024L * 1024L
        /** 单个 Skill ZIP 解压后全部普通文件最多 256 MiB。 */
        const val MAX_TOTAL_BYTES: Long = 256L * 1024L * 1024L
        const val COPY_BUFFER_SIZE_BYTES: Int = 8 * 1024
        const val MEBIBYTE: Long = 1024L * 1024L
        const val SKILL_MANIFEST: String = "SKILL.md"
        val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:")
    }
}

/**
 * 一次 ZIP 解包的临时 Skill 根。
 *
 * @property skillRoot 已完成路径安全校验的临时 Skill 根目录。
 * @property skillName `SKILL.md.name` 缺失时的导入回退名；包装目录优先，否则使用 ZIP 文件名。
 * @property temporaryRoot 仅供 [close] 清理的系统临时根，不能作为中央工作路径持久化。
 */
class SkillZipExtraction internal constructor(
    val skillRoot: Path,
    val skillName: String,
    private val temporaryRoot: Path,
) : AutoCloseable {
    /** 删除本次解包创建的全部临时内容；重复调用在目录已不存在时保持幂等。 */
    override fun close() {
        deleteTemporaryTree(temporaryRoot)
    }
}

/** 仅删除由本模块创建并持有精确身份的临时树，子项按深度倒序处理。 */
private fun deleteTemporaryTree(root: Path) {
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
    Files.walk(root).use { paths ->
        paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
    }
}

/** 大小写无关地移除已验证存在的文件扩展名，保留名称其余字符原样。 */
private fun String.removeSuffixCaseInsensitive(suffix: String): String =
    if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length) else this
