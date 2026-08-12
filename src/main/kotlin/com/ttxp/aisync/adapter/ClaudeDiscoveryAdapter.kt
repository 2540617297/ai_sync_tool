package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path

/**
 * 根据 Claude Code 官方项目目录约定识别 Skill、Rule 和 MCP 配置。
 *
 * 当前适配器只处理扫描根目录以内的项目级文件，不读取用户目录 `~/.claude` 或 `~/.claude.json`。
 * 支持 `.claude/skills/<name>/SKILL.md`、兼容的 `.claude/commands/**/*.md`、`CLAUDE.md`、
 * `CLAUDE.local.md`、`.claude/rules/**/*.md` 和项目 `.mcp.json`。适配器只判断路径，不解析或执行内容。
 */
class ClaudeDiscoveryAdapter : ToolDiscoveryAdapter {
    /** 当前适配器生成的所有候选项都归属于 Claude Code。 */
    override val toolType: ToolType = ToolType.CLAUDE

    /**
     * 判断普通文件是否符合 Claude Code 的项目制品目录约定。
     *
     * @param projectRoot 当前扫描的绝对规范化根目录，不能为 `null`。
     * @param file 位于 [projectRoot] 内且已通过普通文件、忽略目录和符号链接检查的路径。
     * @return 匹配时返回候选制品，否则返回 `null`；本方法不会修改或执行文件。
     * @throws IllegalArgumentException 当 [file] 不在 [projectRoot] 中、无法计算相对路径时可能抛出，
     * 上层扫描服务会把异常记录为非致命扫描问题。
     */
    override fun recognize(projectRoot: Path, file: Path): ArtifactCandidate? {
        val relative = projectRoot.relativize(file).normalize()
        val segments = relative.map { it.toString() }
        val lowerSegments = segments.map(String::lowercase)
        val fileName = file.fileName.toString()

        recognizeDirectorySkill(file, segments, lowerSegments, fileName)?.let { return it }
        recognizeLegacyCommand(file, segments, lowerSegments, fileName)?.let { return it }
        recognizeRule(projectRoot, file, segments, lowerSegments, fileName)?.let { return it }

        if (fileName.equals(PROJECT_MCP_FILE_NAME, ignoreCase = true)) {
            val projectName = file.parent?.fileName?.toString()
            return ArtifactCandidate(
                name = projectName?.let { "$it Claude MCP 配置" } ?: "Claude MCP 配置",
                type = ArtifactType.MCP,
                tool = toolType,
                artifactPath = file,
                recognitionReason = "Claude Code 项目级 MCP 文件 .mcp.json",
            )
        }

        return null
    }

    /**
     * 识别 `.claude/skills/<name>/SKILL.md` 目录型技能。
     *
     * @param file 当前待识别的普通文件。
     * @param segments 文件相对于扫描根目录的原始路径片段，用于确认 Skill 名称目录存在。
     * @param lowerSegments [segments] 的小写副本，用于在 Windows 上执行不区分大小写的目录判断。
     * @param fileName 文件名，不包含父目录。
     * @return 命中时以 Skill 所在目录作为 Hash 根目录；未命中返回 `null`。
     * 本方法不读取文件内容，也没有文件系统副作用。
     */
    private fun recognizeDirectorySkill(
        file: Path,
        segments: List<String>,
        lowerSegments: List<String>,
        fileName: String,
    ): ArtifactCandidate? {
        if (!fileName.equals(SKILL_DESCRIPTOR_FILE_NAME, ignoreCase = true)) return null

        val claudeIndex = lowerSegments.indexOf(CLAUDE_DIRECTORY_NAME)
        if (claudeIndex < 0) return null
        val skillsIndex = claudeIndex + 1
        if (lowerSegments.getOrNull(skillsIndex) != SKILLS_DIRECTORY_NAME || skillsIndex >= segments.lastIndex) return null

        return ArtifactCandidate(
            name = file.parent.fileName.toString(),
            type = ArtifactType.SKILL,
            tool = toolType,
            artifactPath = file.parent,
            descriptorPath = file,
            recognitionReason = "位于 .claude/skills 目录且包含 SKILL.md",
        )
    }

    /**
     * 将仍受 Claude Code 支持的 `.claude/commands/**/*.md` 识别为兼容型 Skill。
     *
     * @param file 当前待识别的 Markdown 文件。
     * @param segments 文件相对于扫描根目录的原始路径片段。
     * @param lowerSegments [segments] 的小写副本，用于定位 `.claude/commands` 目录。
     * @param fileName 文件名，不包含父目录。
     * @return 命中时返回单文件 Skill 候选项，未命中返回 `null`。
     * 旧命令是单文件制品，因此 [ArtifactCandidate.artifactPath] 指向 Markdown 文件本身。
     * 本方法不读取或执行命令内容。
     */
    private fun recognizeLegacyCommand(
        file: Path,
        segments: List<String>,
        lowerSegments: List<String>,
        fileName: String,
    ): ArtifactCandidate? {
        if (!fileName.endsWith(MARKDOWN_EXTENSION, ignoreCase = true)) return null

        val claudeIndex = lowerSegments.indexOf(CLAUDE_DIRECTORY_NAME)
        if (claudeIndex < 0) return null
        val commandsIndex = claudeIndex + 1
        if (lowerSegments.getOrNull(commandsIndex) != COMMANDS_DIRECTORY_NAME || commandsIndex >= segments.lastIndex) {
            return null
        }

        return ArtifactCandidate(
            name = fileName.substringBeforeLast('.'),
            type = ArtifactType.SKILL,
            tool = toolType,
            artifactPath = file,
            descriptorPath = file,
            recognitionReason = "Claude Code 兼容命令 .claude/commands/**/*.md",
        )
    }

    /**
     * 识别 `CLAUDE.md`、`CLAUDE.local.md` 和 `.claude/rules/**/*.md` 规则文件。
     *
     * @param projectRoot 当前扫描根目录，用于区分项目根规则和子目录规则。
     * @param file 当前待识别的普通文件。
     * @param segments 文件相对于扫描根目录的原始路径片段。
     * @param lowerSegments [segments] 的小写副本，用于定位 `.claude/rules` 目录。
     * @param fileName 文件名，不包含父目录。
     * @return 命中时返回单文件 Rule 候选项，否则返回 `null`。
     * 本方法不解析规则 frontmatter，也不会修改规则文件。
     */
    private fun recognizeRule(
        projectRoot: Path,
        file: Path,
        segments: List<String>,
        lowerSegments: List<String>,
        fileName: String,
    ): ArtifactCandidate? {
        if (fileName.equals(CLAUDE_RULE_FILE_NAME, ignoreCase = true) ||
            fileName.equals(CLAUDE_LOCAL_RULE_FILE_NAME, ignoreCase = true)
        ) {
            val isLocalRule = fileName.equals(CLAUDE_LOCAL_RULE_FILE_NAME, ignoreCase = true)
            val name = when {
                isLocalRule && file.parent == projectRoot -> "Claude 本地项目规则"
                isLocalRule -> "${file.parent.fileName} Claude 本地规则"
                file.parent == projectRoot || file.parent.fileName.toString().equals(CLAUDE_DIRECTORY_NAME, true) ->
                    "Claude 项目规则"
                else -> "${file.parent.fileName} Claude 规则"
            }
            return ArtifactCandidate(
                name = name,
                type = ArtifactType.RULE,
                tool = toolType,
                artifactPath = file,
                recognitionReason = if (isLocalRule) {
                    "Claude Code 本地项目规则 CLAUDE.local.md，通常不应同步给其他项目"
                } else {
                    "Claude Code 项目规则 CLAUDE.md"
                },
            )
        }

        if (!fileName.endsWith(MARKDOWN_EXTENSION, ignoreCase = true)) return null
        val claudeIndex = lowerSegments.indexOf(CLAUDE_DIRECTORY_NAME)
        if (claudeIndex < 0) return null
        val rulesIndex = claudeIndex + 1
        if (lowerSegments.getOrNull(rulesIndex) != RULES_DIRECTORY_NAME || rulesIndex >= segments.lastIndex) return null

        return ArtifactCandidate(
            name = fileName.substringBeforeLast('.'),
            type = ArtifactType.RULE,
            tool = toolType,
            artifactPath = file,
            recognitionReason = "Claude Code 模块化规则 .claude/rules/**/*.md",
        )
    }

    private companion object {
        /** Claude Code 项目配置目录名。 */
        const val CLAUDE_DIRECTORY_NAME = ".claude"

        /** Claude Code 目录型技能的父目录名。 */
        const val SKILLS_DIRECTORY_NAME = "skills"

        /** Claude Code 旧版单文件命令目录名。 */
        const val COMMANDS_DIRECTORY_NAME = "commands"

        /** Claude Code 模块化规则目录名。 */
        const val RULES_DIRECTORY_NAME = "rules"

        /** Agent Skills 标准规定的技能入口文件名。 */
        const val SKILL_DESCRIPTOR_FILE_NAME = "SKILL.md"

        /** Claude Code 共享项目规则文件名。 */
        const val CLAUDE_RULE_FILE_NAME = "CLAUDE.md"

        /** Claude Code 不建议进入共享同步的本地项目规则文件名。 */
        const val CLAUDE_LOCAL_RULE_FILE_NAME = "CLAUDE.local.md"

        /** Claude Code 项目级 MCP 配置文件名。 */
        const val PROJECT_MCP_FILE_NAME = ".mcp.json"

        /** Claude Skill、命令和规则使用的 Markdown 扩展名。 */
        const val MARKDOWN_EXTENSION = ".md"
    }
}
