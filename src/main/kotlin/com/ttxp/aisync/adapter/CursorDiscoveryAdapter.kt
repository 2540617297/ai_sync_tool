package com.ttxp.aisync.adapter

import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path

/**
 * 识别 Cursor 编辑器/CLI 项目配置约定的适配器。
 *
 * 依据 README 的扫描范围说明，当前只识别以下三类文件：
 * - `.cursor/skills/<skill-name>/SKILL.md`：目录型 Skill，整目录参与内容 Hash；
 * - `.cursor/rules` 目录下的 `.mdc` 文件：Cursor 项目规则文件（Markdown + 前置元数据的格式）；
 * - `.cursor/mcp.json`：Cursor 项目级 MCP 配置文件，固定路径，不需要像 Codex 那样再判断内容。
 *
 * 本适配器只做路径匹配，不解析 `.mdc` 头信息、也不解析 `mcp.json` 内容，属于纯粹的“认路径”职责。
 */
class CursorDiscoveryAdapter : ToolDiscoveryAdapter {
    /** 本适配器产生的候选项统一归属于 Cursor 工具。 */
    override val toolType: ToolType = ToolType.CURSOR

    /**
     * 按顺序尝试匹配 Skill、Rule、MCP 三种约定，命中第一个即返回。
     *
     * @param projectRoot 当前扫描项目的根目录。
     * @param file 待识别的普通文件，已由扫描服务过滤掉忽略目录和符号链接。
     * @return 命中任意一种约定时返回对应候选项；否则返回 `null`。
     */
    override fun recognize(projectRoot: Path, file: Path): ArtifactCandidate? {
        // 计算相对路径片段以判断目录层级关系；normalize() 去掉多余的 "." 片段。
        val relative = projectRoot.relativize(file).normalize()
        val segments = relative.map { it.toString() }
        // 统一转小写比较，兼容 Windows 大小写不敏感的目录命名习惯。
        val lowerSegments = segments.map(String::lowercase)
        val fileName = file.fileName.toString()

        if (fileName.equals("SKILL.md", ignoreCase = true)) {
            val cursorIndex = lowerSegments.indexOf(".cursor")
            val skillsIndex = lowerSegments.indexOf("skills")
            // 要求 "skills" 紧跟在 ".cursor" 之后，且后面还有具体的技能目录名，
            // 避免把无关目录中偶然同名的 "skills" 子目录误判为 Cursor Skill。
            if (cursorIndex >= 0 && skillsIndex == cursorIndex + 1 && skillsIndex < segments.lastIndex) {
                return ArtifactCandidate(
                    // Skill 名称取自其所在目录名，符合 Agent Skills 标准约定（描述文件名固定为 SKILL.md）。
                    name = file.parent.fileName.toString(),
                    type = ArtifactType.SKILL,
                    tool = toolType,
                    artifactPath = file.parent,
                    descriptorPath = file,
                    recognitionReason = "位于 .cursor/skills 目录且包含 SKILL.md",
                )
            }
        }

        // Cursor 规则文件固定位于 .cursor/rules/ 一级目录下（不要求恰好两段，size >= 3 允许更深层子目录），
        // 且必须以 .mdc 结尾，这是 Cursor 官方规则文件的专用扩展名。
        if (lowerSegments.size >= 3 &&
            lowerSegments[0] == ".cursor" &&
            lowerSegments[1] == "rules" &&
            fileName.endsWith(".mdc", ignoreCase = true)
        ) {
            return ArtifactCandidate(
                // 规则名称使用文件名去掉扩展名，例如 "code-style.mdc" -> "code-style"。
                name = fileName.substringBeforeLast('.'),
                type = ArtifactType.RULE,
                tool = toolType,
                artifactPath = file,
                recognitionReason = "Cursor 项目规则 .cursor/rules/*.mdc",
            )
        }

        // Cursor 的项目级 MCP 配置文件路径是固定且唯一的（不像 Codex 需要再判断内容），
        // 直接比较完整的两段路径即可。
        if (lowerSegments == listOf(".cursor", "mcp.json")) {
            return ArtifactCandidate(
                name = "Cursor MCP 配置",
                type = ArtifactType.MCP,
                tool = toolType,
                artifactPath = file,
                recognitionReason = "Cursor 项目 MCP 文件 .cursor/mcp.json",
            )
        }

        return null
    }
}
