package com.ttxp.aisync.application

import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.SkillFrontmatterParser
import com.ttxp.aisync.infrastructure.SkillNamePolicy
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale

/**
 * 计算一个中央 Skill 在单个 Codex 项目中需要同步的全部目标目录。
 *
 * 扫描来源与同步目标是两个独立概念：扫描始终识别 `.agents/skills` 和 `.codex/skills`，而同步首先
 * 包含设置选择的目录，再保留项目中已经存在的另一份同名 Skill。这样既不会因为切换设置遗留旧副本，
 * 也不会在项目从未使用另一目录时无条件制造双份文件。返回的每个相对路径随后对应一条内部订阅、
 * 一份独立基线和一条可单独备份/回滚的执行记录。
 */
object CodexSkillSyncTargetPolicy {
    /** Codex 当前支持的两个项目级 Skill 根；顺序不代表同步优先级。 */
    private val supportedDirectories = listOf(
        CodexSkillDirectory.DOT_CODEX,
        CodexSkillDirectory.DOT_AGENTS,
    )

    /**
     * 返回设置目标与项目已有同名目标的有序并集。
     *
     * 规则如下：设置目标永远排在第一位；另一目标仅在其同名目录真实存在、是普通目录且不是符号链接
     * 时加入。因此“两边都没有”只返回设置目标，“只有设置侧”仍只返回一个，“只有非设置侧”或
     * “两边都有”则返回两个。方法只读取目录状态，不创建、移动或删除项目文件。
     *
     * @param projectRoot 已登记项目根；允许相对路径，内部会转为绝对规范化路径。
     * @param normalizedArtifactName 中央制品规范化名称，由目标路径策略清洗为安全目录名。
     * @param configuredDirectory 用户设置选择的 Codex Skill 根。
     * @return 使用 `/` 分隔的安全项目相对路径，数量恒为 1 或 2，且设置目标位于首位。
     */
    fun relativePaths(
        projectRoot: Path,
        normalizedArtifactName: String,
        configuredDirectory: CodexSkillDirectory,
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

    /** 使用统一路径策略生成不存在目标的标准相对路径。 */
    private fun generatedTarget(
        normalizedArtifactName: String,
        directory: CodexSkillDirectory,
    ): String = SkillTargetPathPolicy.relativePath(
        tool = ToolType.CODEX,
        normalizedArtifactName = normalizedArtifactName,
        codexDirectory = directory,
    )

    /**
     * 在一个标准根下寻找逻辑名称对应的真实一级 Skill 目录。
     *
     * 先检查路径策略生成的标准目录，命中时无需解析正文；否则只遍历根目录的直接子目录，读取普通
     * `SKILL.md` 的 frontmatter `name`，缺失 name 时使用文件夹名。解析失败的非标准目录不会凭猜测
     * 纳入同步，仍由项目扫描问题提示用户修复。多个异常副本同名时按绝对路径稳定排序并只取一个，
     * 保证每个标准根最多产生一个目标绑定。
     */
    private fun findExistingTarget(
        projectRoot: Path,
        normalizedArtifactName: String,
        directory: CodexSkillDirectory,
    ): String? {
        val generated = generatedTarget(normalizedArtifactName, directory)
        val generatedAbsolute = SkillTargetPathPolicy.resolveInsideProject(projectRoot, generated)
        if (isManagedSkillDirectory(generatedAbsolute)) return generated

        val skillRoot = projectRoot.resolve(directory.relativeRoot).toAbsolutePath().normalize()
        if (!Files.isDirectory(skillRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(skillRoot)) return null
        val match = Files.newDirectoryStream(skillRoot).use { entries ->
            entries.asSequence()
                .filter(::isManagedSkillDirectory)
                // 执行器会在同一根下创建 `.name.ai-sync-staging-*` / rollback 临时目录；这些目录即使
                // 含合法 SKILL.md 也不是项目副本，纳入后会在提交前错误改写订阅目标。
                .filterNot { candidate -> candidate.fileName.toString().startsWith(".") }
                .mapNotNull { candidate ->
                    val descriptor = candidate.resolve("SKILL.md")
                    // 一个标准根可能同时包含多个互不相关的 Skill。解析失败或显式 name 不满足公共
                    // 格式时，只能排除当前候选；不能让损坏的旁路目录阻断其它合法制品的同步规划。
                    val logicalName = runCatching {
                        val metadata = SkillFrontmatterParser.parse(descriptor)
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

    /** 目标必须是非链接目录并直接包含普通 SKILL.md，避免把占位目录或链接当作可同步副本。 */
    private fun isManagedSkillDirectory(path: Path): Boolean =
        Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(path) &&
            Files.isRegularFile(path.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(path.resolve("SKILL.md"))
}
