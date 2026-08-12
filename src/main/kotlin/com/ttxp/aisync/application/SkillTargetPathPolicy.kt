package com.ttxp.aisync.application

import com.ttxp.aisync.domain.CodexSkillDirectory
import com.ttxp.aisync.domain.CursorSkillDirectory
import com.ttxp.aisync.domain.ToolType
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale

/**
 * 将中央 Skill 名称映射为各工具的项目级标准目标目录。
 *
 * 面向新人的背景说明：不同 AI 工具约定的 Skill 存放位置不一样——Codex 可由设置选择
 * `.codex/skills/<name>` 或 `.agents/skills/<name>`，Cursor 可选择 `.cursor/skills/<name>` 或
 * `.agents/skills/<name>`，Claude Code用 `.claude/skills/<name>`。本对象就是把
 * “中央 Skill 名称 + 目标工具”这两个输入，转换成一个统一、安全的相对路径字符串，
 * 是订阅、同步计划中所有需要“落到项目里具体哪个目录”的地方唯一的路径生成入口。
 *
 * 路径策略集中在应用层，避免 UI、数据库和未来执行器各自拼接目录。生成结果始终为项目相对路径，
 * 并通过 [resolveInsideProject] 防止绝对路径和 `..` 越界。策略变更会更新订阅目标路径，但不会移动文件。
 *
 * 安全性是本类存在的主要理由：Skill 名称理论上可能来自用户输入或外部导入，如果不加处理直接
 * 拼接到路径里，恶意或者意外的名称（比如包含 `../../etc/passwd` 这样的片段）就可能让同步
 * 目标“逃出”项目目录，写到系统其他位置。本类通过“先清洗成安全目录名，再解析后校验必须落在
 * 项目根目录内”两层防线来杜绝这种风险。
 */
object SkillTargetPathPolicy {
    /** Windows 保留设备名；即使带扩展名也不能直接作为目录名。 */
    private val windowsReservedNames = setOf(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
    )

    /**
     * 生成工具标准相对路径。
     *
     * @param tool Codex、Cursor 或 Claude Code；不能为空。
     * @param normalizedArtifactName 已按 Locale.ROOT 归一化的非空中央制品名。
     * @param codexDirectory Codex 项目 Skill 根；只在 [ToolType.CODEX] 时生效，其它工具忽略。
     * @param cursorDirectory Cursor 项目 Skill 根；只在 [ToolType.CURSOR] 时生效，其它工具忽略。
     * @return 使用 `/` 分隔的相对目录，例如 `.codex/skills/java-review`。
     * @throws IllegalArgumentException 名称为空时抛出。
     */
    fun relativePath(
        tool: ToolType,
        normalizedArtifactName: String,
        codexDirectory: CodexSkillDirectory = CodexSkillDirectory.DOT_CODEX,
        cursorDirectory: CursorSkillDirectory = CursorSkillDirectory.DOT_CURSOR,
    ): String {
        require(normalizedArtifactName.isNotBlank()) { "中央 Skill 名称不能为空" }
        val directoryName = safeDirectoryName(normalizedArtifactName)
        return when (tool) {
            ToolType.CODEX -> "${codexDirectory.relativeRoot}/$directoryName"
            ToolType.CURSOR -> "${cursorDirectory.relativeRoot}/$directoryName"
            ToolType.CLAUDE -> ".claude/skills/$directoryName"
        }
    }

    /**
     * 将订阅相对路径解析到项目内部并执行越界检查。
     *
     * @param projectRoot 已登记项目根目录，可以不存在但必须是绝对化后可规范化的路径。
     * @param relativePath 数据库存储的 `/` 分隔相对路径。
     * @return 位于项目根目录内的绝对规范化路径。
     * @throws IllegalArgumentException 路径为空、为绝对路径、包含父级跳转或解析后越界时抛出。
     */
    fun resolveInsideProject(projectRoot: Path, relativePath: String): Path {
        require(relativePath.isNotBlank()) { "订阅目标相对路径不能为空" }
        // 数据库里统一用 `/` 存储相对路径（跨平台友好），这里换成当前操作系统的分隔符
        // （Windows 是 `\`），再调用 normalize() 折叠掉多余的 `.` 片段，方便下面统一判断。
        val relative = Path.of(relativePath.replace('/', java.io.File.separatorChar)).normalize()
        require(!relative.isAbsolute) { "订阅目标不能是绝对路径：$relativePath" }
        // normalize() 只会折叠形如 `a/./b` 这样的多余片段，并不会消除 `..`（父目录跳转）；
        // 因此这里必须显式检查路径的每一段名字，防止例如 `../../secrets` 之类试图跳出
        // 项目根目录的相对路径被接受。
        require(relative.none { it.toString() == ".." }) { "订阅目标不能包含父目录跳转：$relativePath" }

        val normalizedRoot = projectRoot.toAbsolutePath().normalize()
        val target = normalizedRoot.resolve(relative).normalize()
        // 这是最后一道防线：即使前面的字符串级检查有遗漏（例如某些操作系统特有的路径写法），
        // 只要最终解析出的绝对路径没有落在项目根目录“内部”，就统一拒绝。
        // target != normalizedRoot 是为了避免把整个项目根目录本身当成同步目标，
        // 同步目标必须是根目录下的某个子路径。
        require(target.startsWith(normalizedRoot) && target != normalizedRoot) {
            "订阅目标路径越界：$relativePath"
        }
        return target
    }

    /**
     * 清理非法目录字符并处理中文等无法生成 ASCII slug 的名称。
     *
     * 空 slug 使用名称 SHA-256 前 12 位，既避免目录为空，也让同名映射保持确定性。
     */
    private fun safeDirectoryName(normalizedName: String): String {
        // 先只保留字母、数字、点、短横线、下划线，把其他字符（包括中文、空格、斜杠等）
        // 统一替换成短横线，再去掉首尾多余的分隔符，最后限制长度，避免生成
        // 在某些文件系统上过长而无法创建的目录名。
        var slug = normalizedName.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('.', '-', '_')
            .take(64)
        if (slug.isEmpty()) {
            // 名称如果全部由不支持的字符组成（例如纯中文名），上面的清洗会把 slug 清空；
            // 这种情况下改用名称本身的 SHA-256 摘要生成一个稳定、确定性的目录名，
            // 保证同一个名称每次都会生成相同的目标目录，不会因为随机数而产生不一致。
            val suffix = MessageDigest.getInstance("SHA-256")
                .digest(normalizedName.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(12)
            slug = "skill-$suffix"
        }
        // Windows 系统对 CON、PRN、NUL 等设备名有特殊保留，即使带扩展名也无法作为普通
        // 目录/文件名使用；这里检测到命中就加前缀规避，防止在 Windows 上创建目标目录失败。
        if (slug.substringBefore('.').lowercase(Locale.ROOT) in windowsReservedNames) {
            slug = "skill-$slug"
        }
        return slug
    }
}
