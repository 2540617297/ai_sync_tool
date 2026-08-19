package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.ToolType

/**
 * 统一 MCP Server 写入各目标工具前的可逆兼容性策略。
 *
 * Codex/Cursor 继续沿用已验证的模型映射；Claude 项目 JSON 只接受官方结构能够无损表达的字段。
 * 规划器和 writer 共用本策略，确保界面预览与最终安全门不会得出不同结论。
 */
object McpTargetCompatibilityPolicy {
    /**
     * @param tool 目标工具。
     * @param server 中央统一 MCP Server。
     * @return 可安全展示的问题列表；空集合表示当前 writer 可以无损序列化。
     */
    fun issues(tool: ToolType, server: McpServerDefinition): List<String> {
        val duplicateBearerAuthorization = server.bearerToken != null && (
            server.headers.keys.any { it.equals("Authorization", ignoreCase = true) } ||
                server.environmentHeaders.keys.any { it.equals("Authorization", ignoreCase = true) }
            )
        val sharedIssues = buildList {
            // 标准 bearerToken 会由 writer 自行生成 Authorization。再声明同名 Header 会形成两个
            // 相互竞争的认证来源，因此所有目标都必须在规划阶段阻断，而不是猜测覆盖顺序。
            if (duplicateBearerAuthorization) {
                add("Bearer Token 不能与额外 Authorization Header 同时声明，请只保留一种认证方式。")
            }
        }
        val toolIssues = when (tool) {
            ToolType.CURSOR -> buildList {
                // Cursor 官方 mcp.json 未提供 Codex enabled/required 文件字段。默认启用和非强制启动
                // 可以通过省略字段无损表达；反向语义没有等价配置，必须阻断而不是写入非官方字段。
                if (server.enabled == false) add("Cursor MCP 配置无法表达 enabled=false。")
                if (server.required == true) add("Cursor MCP 配置无法表达 required=true。")
            }
            ToolType.CODEX -> buildList {
                /*
                 * Cursor 的 envFile 由宿主在启动 Server 前读取；Codex 没有等价字段。正常显式导入会
                 * 在中央边界只提取变量名并移除此字段；若旧 Revision 仍携带它，writer 不能展开值或
                 * 直接丢弃，否则会泄密或让 Server 缺少运行所需环境变量，因此要求先完成转换。
                 */
                if (server.unknownFields.containsKey(CURSOR_ENV_FILE_KEY)) {
                    add("Cursor envFile 需先转换：清除该路径，把其中所需变量名添加为环境变量引用，并将实际值注入 Codex 启动环境。")
                }
                // Codex `env_vars` 只能把同名进程变量转发给 MCP 子进程，无法表达
                // `目标变量名 -> 另一个来源变量名` 的别名关系。静默转换会让 Server 收到错误变量名，
                // 因此必须在计划阶段阻断，而不能等写后 Hash 校验才暴露问题。
                server.environment.forEach { (targetKey, value) ->
                    val secret = value as? com.ttxp.aisync.domain.McpConfigValue.Secret ?: return@forEach
                    if (targetKey != secret.reference.sourceKey) {
                        add("Codex MCP env_vars 不支持把 ${secret.reference.sourceKey} 重命名为 $targetKey。")
                    }
                }
                // Codex 分别用 http_headers 与 env_http_headers 表达静态值和环境变量来源。同一个
                // Header 同时出现在两张表时合并优先级不够明确，必须在写入前阻断而不是静默覆盖。
                val duplicateHeaders = server.headers.keys
                    .filter { header -> server.environmentHeaders.keys.any { it.equals(header, ignoreCase = true) } }
                if (duplicateHeaders.isNotEmpty()) {
                    add("Codex MCP Header 不能同时声明普通/SecretRef 配置与 envHeaders：${duplicateHeaders.joinToString()}。")
                }
            }
            ToolType.CLAUDE -> buildList {
                /*
                 * Claude Code 的项目 .mcp.json 支持在 env 等字段中使用 `${VAR}`，但不支持让单个
                 * Server 加载 envFile。正常导入会先转换成变量名引用；旧 Revision 未转换时，禁止
                 * writer 展开值或把 Cursor 专属字段原样写入 Claude 后假装同步成功。
                 */
                if (server.unknownFields.containsKey(CURSOR_ENV_FILE_KEY)) {
                    add("Cursor envFile 需先转换：清除该路径，把其中所需变量名添加为环境变量引用，并将实际值注入 Claude 启动环境。")
                }
                if (server.name.equals(CLAUDE_RESERVED_SERVER_NAME, ignoreCase = true)) {
                    add("Claude Code 保留 MCP Server 名称 workspace，不能创建或接管。")
                }
                if (server.workingDirectory != null) add("Claude Code 项目 MCP 不支持统一模型中的工作目录字段。")
                if (server.forwardedEnvironmentVariables.isNotEmpty()) add("Claude Code 项目 MCP 不支持 envVars 转发字段。")
                if (server.environmentHeaders.isNotEmpty()) add("Claude Code 项目 MCP 不支持 envHeaders 字段。")
                // Claude 项目 MCP 同样没有 Codex 开关字段；默认值可安全省略，只有改变默认行为的值阻断。
                if (server.enabled == false) add("Claude Code 项目 MCP 无法表达 enabled=false。")
                if (server.required == true) add("Claude Code 项目 MCP 无法表达 required=true。")
                if (server.enabledTools.isNotEmpty() || server.disabledTools.isNotEmpty()) {
                    add("Claude Code 项目 MCP 不支持 enabledTools/disabledTools 字段。")
                }
            }
        }
        return sharedIssues + toolIssues
    }

    /** Claude Code 文档声明的保留 Server 名，避免与其内部工作区作用域发生冲突。 */
    private const val CLAUDE_RESERVED_SERVER_NAME = "workspace"

    /** Cursor 单 Server dotenv 文件字段；路径可以保留，但应用绝不能读取其中的变量值。 */
    private const val CURSOR_ENV_FILE_KEY = "envFile"
}
