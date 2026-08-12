package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path

/**
 * 识别 OpenAI Codex CLI 项目配置约定的适配器。
 *
 * 依据 README 的扫描范围说明，当前识别以下三类制品入口：
 * - `.agents/skills/<skill-name>/SKILL.md` 或 `.codex/skills/<skill-name>/SKILL.md`：目录型 Skill，
 *   两种项目布局都参与发现，整目录参与内容 Hash；
 * - `AGENTS.md`，以及项目根 `.codex/guidance/<name>.md`：Codex 项目规则文件；前者可以出现在项目根或
 *   任意非独立子项目目录，后者是本应用模块化 Rule 同步协议写入的独立 Guidance 正文；
 * - `.codex/config.toml`：当文件内容包含 `mcp_servers` 配置段时才视为 MCP 制品。
 *
 * 本适配器只做路径与（针对 MCP 配置）关键字匹配判断，不解析 TOML 结构、不解析 Skill frontmatter，
 * 这些工作分别交给专门的解析器或留给使用者自行查看原始文件。
 */
class CodexDiscoveryAdapter : ToolDiscoveryAdapter {
    /** 本适配器产生的候选项统一归属于 Codex 工具。 */
    override val toolType: ToolType = ToolType.CODEX

    /**
     * 按顺序尝试匹配 Skill、Rule、MCP 三种约定，命中第一个即返回。
     *
     * @param projectRoot 当前扫描项目的根目录。
     * @param file 待识别的普通文件，已由扫描服务过滤掉忽略目录和符号链接。
     * @return 命中任意一种约定时返回对应候选项；否则返回 `null`。
     */
    override fun recognize(projectRoot: Path, file: Path): ArtifactCandidate? {
        // 计算 file 相对 projectRoot 的路径片段，才能判断它是否位于任一 Codex Skill 兼容目录下；
        // normalize() 消除 "." 片段，保证片段列表与真实目录层级一致。
        val relative = projectRoot.relativize(file).normalize()
        val segments = relative.map { it.toString() }
        // Windows 文件系统大小写不敏感，这里统一转小写再比较目录名，避免 ".Agents" 之类的写法被漏判。
        val lowerSegments = segments.map(String::lowercase)
        val fileName = file.fileName.toString()

        if (fileName.equals("SKILL.md", ignoreCase = true)) {
            /*
             * 扫描只接受官网目录 `.agents/skills` 与产品设置支持的 `.codex/skills`。这里匹配完整的
             * 相邻目录对，避免路径中其它位置恰好出现 `skills` 时误判。
             * `rootIndex + 2 < lastIndex` 确保根目录和 SKILL.md 之间至少存在一个 Skill 目录。
             */
            val skillRootIndex = lowerSegments.indices.firstOrNull { index ->
                index + 2 < segments.lastIndex &&
                    (lowerSegments[index] to lowerSegments[index + 1]) in CODEX_SKILL_ROOT_SEGMENTS
            }
            if (skillRootIndex != null) {
                val matchedRoot = "${segments[skillRootIndex]}/${segments[skillRootIndex + 1]}"
                return ArtifactCandidate(
                    // Skill 名称取自其所在目录名，而不是 SKILL.md 文件名本身，符合 Agent Skills 标准约定。
                    name = file.parent.fileName.toString(),
                    type = ArtifactType.SKILL,
                    tool = toolType,
                    artifactPath = file.parent,
                    descriptorPath = file,
                    recognitionReason = "位于 $matchedRoot 目录且包含 SKILL.md",
                )
            }
        }

        if (fileName.equals("AGENTS.md", ignoreCase = true)) {
            // 区分“项目根规则”和“某子目录规则”，方便用户在制品列表中快速定位规则的生效范围。
            val ruleName = if (file.parent == projectRoot) "项目根规则" else "${file.parent.fileName} 目录规则"
            return ArtifactCandidate(
                name = ruleName,
                type = ArtifactType.RULE,
                tool = toolType,
                artifactPath = file,
                recognitionReason = "Codex 项目规则文件 AGENTS.md",
            )
        }

        if (isCodexGuidanceRule(lowerSegments, fileName)) {
            /*
             * Guidance 文件本身才是一条模块化 Rule 的完整正文；AGENTS.md 只是可选的辅助引用入口。
             * 使用文件名主体作为发现名称，使扫描结果能与中央 Rule 的稳定 targetFileStem 对齐，
             * 同时仍由 artifactPath 保留精确物理身份，避免同名 Guidance 被错误去重。
             */
            return ArtifactCandidate(
                name = fileName.substringBeforeLast('.'),
                type = ArtifactType.RULE,
                tool = toolType,
                artifactPath = file,
                recognitionReason = "Codex 模块化规则 .codex/guidance/*.md",
            )
        }

        // .codex/config.toml 除了 MCP 配置外还可能包含其他 Codex 设置；只有确认其中存在
        // mcp_servers 配置段时才登记为 MCP 制品，避免把纯粹的个人偏好配置也当作可同步的 AI 制品。
        if (lowerSegments.takeLast(2) == listOf(".codex", "config.toml") && containsMcpConfiguration(file)) {
            return ArtifactCandidate(
                name = "Codex MCP 配置",
                type = ArtifactType.MCP,
                tool = toolType,
                artifactPath = file,
                recognitionReason = ".codex/config.toml 中包含 mcp_servers 配置",
            )
        }

        return null
    }

    /**
     * 逐行扫描 TOML 文件，判断其中是否存在 `mcp_servers` 相关配置段。
     *
     * 这里没有引入完整的 TOML 解析库，而是采用简单的行前缀匹配：只要某一行去除前导空白后以
     * `[mcp_servers`（表头，如 `[mcp_servers.foo]`）或 `mcp_servers.`（内联表写法）开头即认为命中。
     * 这种轻量判断足以满足“是否包含 MCP 配置”的识别需求，避免为一次性判断引入额外解析依赖。
     *
     * @param file 待检查的 `.codex/config.toml` 文件路径。
     * @return 文件中任意一行匹配上述前缀即返回 `true`。
     */
    private fun containsMcpConfiguration(file: Path): Boolean =
        // useLines 会在读取完成后自动关闭底层的 BufferedReader，即使 lambda 中途 return，
        // 类似 Kotlin 中常见的 use{} 资源管理写法，避免文件句柄泄漏。
        Files.newBufferedReader(file).useLines { lines ->
            lines.any { line ->
                val normalized = line.trimStart().lowercase()
                normalized.startsWith("[mcp_servers") || normalized.startsWith("mcp_servers.")
            }
        }

    /**
     * 判断普通文件是否为项目根标准 Guidance 目录中的直接 `.md` 子项。
     *
     * @param lowerSegments 相对项目根路径的全小写片段；必须保留完整层级，不能只传文件名。
     * @param fileName 文件系统返回的原始文件名，用于不区分大小写地校验 Markdown 扩展名。
     * @return 仅当路径严格为 `.codex/guidance/<name>.md` 且名称主体非空时返回 `true`。
     *
     * 当前同步协议只会把一个 Rule 写成 Guidance 根目录的直接子文件，因此这里不递归接受更深目录，
     * 也不扫描 `.codex/rules/<policy>.rules`：后者是 Codex 命令执行策略，不属于可同步的 Guidance Rule。
     */
    private fun isCodexGuidanceRule(lowerSegments: List<String>, fileName: String): Boolean =
        lowerSegments.size == CODEX_GUIDANCE_PATH_SEGMENT_COUNT &&
            lowerSegments[0] == ".codex" &&
            lowerSegments[1] == "guidance" &&
            fileName.endsWith(".md", ignoreCase = true) &&
            fileName.length > MARKDOWN_EXTENSION_LENGTH

    private companion object {
        /**
         * 扫描支持的 Codex 项目 Skill 根片段。
         *
         * 同步设置仍只决定实际写入目标，不参与此集合的选择；因此切换设置后，另一个目录仍能作为
         * 只读项目副本被发现。重复名称的优先级由扫描服务在解析 frontmatter 后统一处理。
         */
        val CODEX_SKILL_ROOT_SEGMENTS = setOf(
            ".agents" to "skills",
            ".codex" to "skills",
        )

        /** `.codex/guidance/<file>` 由两个目录片段和一个文件片段组成。 */
        const val CODEX_GUIDANCE_PATH_SEGMENT_COUNT: Int = 3

        /** `.md` 扩展名长度，用于拒绝名称主体为空的异常文件。 */
        const val MARKDOWN_EXTENSION_LENGTH: Int = 3
    }
}
