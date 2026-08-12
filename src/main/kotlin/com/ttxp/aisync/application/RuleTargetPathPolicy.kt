package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.CodexRuleDirectoryPolicy
import com.ttxp.aisync.infrastructure.AppPaths
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale

/**
 * 将中央 Rule 名称映射为三种工具的项目级标准目标文件。
 *
 * Cursor 与 Claude 使用各自标准路径；新版 Codex Rule 正文使用独立 Guidance，根 `AGENTS.md` 只维护
 * 辅助引用。独立目标发生安全化名称碰撞时，规划服务必须在保存订阅前阻断。所有结果都是项目相对
 * 路径，最终解析复用 [SkillTargetPathPolicy.resolveInsideProject] 的越界防护。
 */
object RuleTargetPathPolicy {
    /**
     * 为新版 Codex 模块化 Guidance 生成稳定项目路径。
     *
     * 文件名只使用首次订阅时的安全化 Rule 名称，不附加内部 ID 或 Hash。订阅会持久化最终路径，
     * 后续元数据变化不会搬移目标；若两个名称安全化后碰撞，订阅创建阶段必须显式阻断并要求重命名。
     */
    fun codexGuidanceRelativePath(
        normalizedArtifactName: String,
        rootDirectory: String = AppPaths.codexRuleDirectory(),
    ): String =
        "${CodexRuleDirectoryPolicy.normalize(rootDirectory)}/${safeFileStem(normalizedArtifactName)}.md"

    /**
     * 把用户输入或导入文件名收敛成三端可共享的安全文件主体。
     * 返回值不包含扩展名；UI、快照编码器和订阅规划必须复用本方法，避免三处产生不同文件名。
     */
    fun sharedFileStem(value: String): String = safeFileStem(value.substringBeforeLast('.'))

    /**
     * 还原旧版已经落盘的 Codex Guidance 路径，仅用于 manifest 丢失后的兼容证明。
     *
     * 新订阅不得再调用本方法生成路径；返回值必须结合订阅基线 Hash 精确校验，不能只因旧文件名存在
     * 就认领现场。保留该算法可以重建清单而不移动或删除用户已经部署的历史 Guidance。
     */
    fun legacyCodexGuidanceRelativePath(normalizedArtifactName: String, artifactId: String): String {
        require(artifactId.isNotBlank()) { "中央 Rule ID 不能为空" }
        val stem = safeFileStem(normalizedArtifactName).take(LEGACY_CODEX_GUIDANCE_STEM_LENGTH)
        return ".codex/guidance/$stem--${sha256(artifactId).take(HASH_SUFFIX_LENGTH)}.md"
    }

    /**
     * 生成目标 Rule 相对路径。
     *
     * @param tool 目标工具。
     * @param normalizedArtifactName 非空中央规则归一化 Rule 名称；Codex 虽不使用名称，仍要求调用方传入有效身份。
     * @return 使用 `/` 分隔的项目相对文件路径。
     */
    fun relativePath(tool: ToolType, normalizedArtifactName: String): String {
        require(normalizedArtifactName.isNotBlank()) { "中央 Rule 名称不能为空" }
        val fileStem = safeFileStem(normalizedArtifactName)
        return when (tool) {
            ToolType.CODEX -> "AGENTS.md"
            ToolType.CURSOR -> ".cursor/rules/$fileStem.mdc"
            ToolType.CLAUDE -> ".claude/rules/$fileStem.md"
        }
    }

    /** 把订阅路径解析到项目内部；绝对路径、父级跳转和项目根目标均会被拒绝。 */
    fun resolveInsideProject(projectRoot: Path, relativePath: String): Path =
        SkillTargetPathPolicy.resolveInsideProject(projectRoot, relativePath)

    /**
     * 生成跨平台安全文件名；纯中文名称使用 Hash，避免生成空文件名或依赖本机字符集。
     * 保留点、短横线和下划线，最多 64 字符；Windows 设备名统一增加 `rule-` 前缀。
     */
    private fun safeFileStem(normalizedName: String): String {
        var stem = normalizedName.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('.', '-', '_')
            .take(MAX_FILE_STEM_LENGTH)
        if (stem.isEmpty()) {
            val suffix = sha256(normalizedName).take(HASH_SUFFIX_LENGTH)
            stem = "rule-$suffix"
        }
        if (stem.substringBefore('.').lowercase(Locale.ROOT) in WINDOWS_RESERVED_NAMES) stem = "rule-$stem"
        return stem
    }

    /** 纯中文等无法直接安全化的名称使用短 Hash 兜底，避免生成空文件名。 */
    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private const val MAX_FILE_STEM_LENGTH: Int = 64
    private const val HASH_SUFFIX_LENGTH: Int = 12
    /** 旧版为 Hash 后缀预留的可读名称长度；只用于还原既有路径。 */
    private const val LEGACY_CODEX_GUIDANCE_STEM_LENGTH: Int = 48
    private val WINDOWS_RESERVED_NAMES = setOf(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
    )
}
