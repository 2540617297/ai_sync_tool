package com.ttxp.aisync.application

import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.SkillFrontmatterParser
import com.ttxp.aisync.infrastructure.SkillNamePolicy
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale

/**
 * 计算一个中央 Skill 在单个 Cursor 项目中需要同步的全部目标目录。
 *
 * Cursor 同时支持 `.cursor/skills` 与 `.agents/skills`。同步始终包含设置选择的主目标；如果项目中
 * 另一标准根已经存在逻辑同名 Skill，则继续维护该物理副本，避免切换设置后遗留一个永远不再更新的
 * 旧版本。每个返回路径对应独立订阅、基线、备份和回滚记录，UI 仍合并成一个 Cursor 逻辑订阅。
 */
object CursorSkillSyncTargetPolicy {
    /** Cursor 设置页支持的两个项目级 Skill 根；顺序不代表运行时优先级。 */
    private val supportedDirectories = listOf(
        CursorSkillDirectory.DOT_CURSOR,
        CursorSkillDirectory.DOT_AGENTS,
    )

    /**
     * 返回设置目标与项目已有同名目标的有序并集。
     *
     * 设置目标始终排在第一位；另一目标只有在其同名目录真实存在、是普通目录且直接包含普通
     * `SKILL.md` 时才加入。方法只读取文件状态，不创建、移动、覆盖或删除项目文件。
     *
     * @param projectRoot 已登记项目根；内部会转为绝对规范化路径。
     * @param normalizedArtifactName 中央制品规范化名称，由统一路径策略清洗为安全目录名。
     * @param configuredDirectory 用户设置选择的 Cursor Skill 主目标根。
     * @return 使用 `/` 分隔的安全项目相对路径，数量恒为 1 或 2。
     */
    fun relativePaths(
        projectRoot: Path,
        normalizedArtifactName: String,
        configuredDirectory: CursorSkillDirectory,
    ): List<String> {
        val normalizedRoot = projectRoot.toAbsolutePath().normalize()
        val configuredPath = findExistingTarget(normalizedRoot, normalizedArtifactName, configuredDirectory)
            ?: generatedTarget(normalizedArtifactName, configuredDirectory)
        val result = linkedSetOf(configuredPath)

        supportedDirectories
            .filter { directory -> directory != configuredDirectory }
            .forEach { directory ->
                findExistingTarget(normalizedRoot, normalizedArtifactName, directory)?.let(result::add)
            }
        return result.toList()
    }

    /** 使用统一安全路径策略生成尚不存在的标准目标目录。 */
    private fun generatedTarget(
        normalizedArtifactName: String,
        directory: CursorSkillDirectory,
    ): String = SkillTargetPathPolicy.relativePath(
        tool = ToolType.CURSOR,
        normalizedArtifactName = normalizedArtifactName,
        cursorDirectory = directory,
    )

    /**
     * 在指定标准根下寻找逻辑同名的一级 Skill。
     *
     * 标准安全目录优先；否则读取直接子目录的 `SKILL.md` frontmatter `name`，缺失 name 时使用目录名。
     * 解析失败、符号链接、执行器 staging 目录和多个异常同名副本都不会被猜测性扩展为写入目标。
     */
    private fun findExistingTarget(
        projectRoot: Path,
        normalizedArtifactName: String,
        directory: CursorSkillDirectory,
    ): String? {
        val generated = generatedTarget(normalizedArtifactName, directory)
        val generatedAbsolute = SkillTargetPathPolicy.resolveInsideProject(projectRoot, generated)
        if (isManagedSkillDirectory(generatedAbsolute)) return generated

        val skillRoot = projectRoot.resolve(directory.relativeRoot).toAbsolutePath().normalize()
        if (!Files.isDirectory(skillRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(skillRoot)) return null
        val match = Files.newDirectoryStream(skillRoot).use { entries ->
            entries.asSequence()
                .filter(::isManagedSkillDirectory)
                // 同父 staging/rollback 目录只属于一次执行过程，即使含 SKILL.md 也不能成为长期订阅目标。
                .filterNot { candidate -> candidate.fileName.toString().startsWith(".") }
                .mapNotNull { candidate ->
                    // 候选间没有共同事务或身份关系。单个目录解析失败或声明非法 name 时只忽略该
                    // 候选，避免一个无关的损坏 Skill 让当前中央制品无法生成 Cursor 同步目标。
                    val logicalName = runCatching {
                        val metadata = SkillFrontmatterParser.parse(candidate.resolve("SKILL.md"))
                        SkillNamePolicy.resolve(metadata, candidate.fileName.toString())
                    }.getOrNull()?.trim()?.lowercase(Locale.ROOT) ?: return@mapNotNull null
                    candidate.takeIf { logicalName == normalizedArtifactName }
                }
                .sortedBy { candidate -> candidate.toString().lowercase(Locale.ROOT) }
                .firstOrNull()
        } ?: return null
        return projectRoot.relativize(match.toAbsolutePath().normalize())
            .joinToString("/") { segment -> segment.toString() }
    }

    /** 目标必须是非链接目录并直接包含普通 SKILL.md，避免占位目录或链接进入写入范围。 */
    private fun isManagedSkillDirectory(path: Path): Boolean =
        Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(path) &&
            Files.isRegularFile(path.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(path.resolve("SKILL.md"))
}
