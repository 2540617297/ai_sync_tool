package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Path

/** MCP 项目级标准配置路径及项目边界校验策略。 */
object McpTargetPathPolicy {
    /**
     * 返回目标工具的项目级 MCP 相对文件路径。
     *
     * @param tool Codex、Cursor 或 Claude Code。
     * @return 使用 `/` 分隔的固定相对路径。
     */
    fun relativePath(tool: ToolType): String = when (tool) {
        ToolType.CODEX -> ".codex/config.toml"
        ToolType.CURSOR -> ".cursor/mcp.json"
        ToolType.CLAUDE -> ".mcp.json"
    }

    /**
     * 把固定相对路径解析到项目内；复用 Skill 策略的完整绝对路径、`..` 和边界检查。
     *
     * @param projectRoot 已登记项目根目录。
     * @param relativePath 数据库存储的目标相对路径。
     * @return 项目内部绝对规范化文件路径。
     */
    fun resolveInsideProject(projectRoot: Path, relativePath: String): Path =
        SkillTargetPathPolicy.resolveInsideProject(projectRoot, relativePath)
}
