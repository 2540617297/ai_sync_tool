package com.ttxp.aisync.application

import com.ttxp.aisync.domain.McpServerDefinition

/**
 * SecretRef 执行期解析器。
 *
 * 解析只服务于应用启动的受控子进程，且只读取当前进程继承的环境变量。返回 Map 的键是目标占位符
 * 来源键，值只应立即交给 [ProcessBuilder] 环境；调用方不得持久化、展示或记录该 Map。
 * Java 的进程环境 API 只能接受 String，因此这些短生命周期值无法主动清零，使用范围必须保持
 * 在单次验证或会话启动调用栈内。
 */
class McpSecretResolver(
    private val environmentLookup: (String) -> String? = System::getenv,
    private val inspector: McpSecretRefInspector = McpSecretRefInspector { reference ->
        McpSecretSourceKeyPolicy.isSafeForProcessInjection(reference.sourceKey) &&
            !environmentLookup(reference.sourceKey).isNullOrEmpty()
    },
) {
    /**
     * 解析一个 Server 的全部 SecretRef。
     *
     * @param server 已完成脱敏的统一 MCP Server。
     * @return 可注入环境变量和缺失来源键；同一键只解析一次，绝不包含引用 ID 或配置正文。
     */
    fun resolve(server: McpServerDefinition): McpSecretResolution = resolve(server, emptySet())

    /**
     * 解析 Server 的显式密钥引用及调用方补充的环境变量来源键。
     *
     * HTTP/SSE 的 `environmentHeaders` 只保存“Header 名 → 环境变量名”，没有独立 [SecretRef] 对象，
     * 但协议探测仍需从当前进程环境取得值。补充键只允许用于
     * 当前受控连接，不会写回 Server、SQLite、配置正文或返回消息。
     *
     * @param server 已完成脱敏的统一 MCP Server。
     * @param additionalSourceKeys 无独立 SecretRef 模型的环境变量来源键，例如 environmentHeaders。
     * @return 可立即注入子进程或 HTTP Header 的短生命周期值及缺失键。
     * @throws IllegalArgumentException 任一来源键不满足安全环境变量策略时抛出。
     */
    fun resolve(
        server: McpServerDefinition,
        additionalSourceKeys: Set<String>,
    ): McpSecretResolution {
        require(additionalSourceKeys.all(McpSecretSourceKeyPolicy::isSafeForProcessInjection)) {
            "补充环境变量来源键不允许进入受控连接"
        }
        val resolved = linkedMapOf<String, String>()
        val missing = linkedSetOf<String>()
        val sourceKeys = (
            inspector.references(server).map { reference -> reference.sourceKey } +
                additionalSourceKeys
            ).distinct()
        sourceKeys.forEach { sourceKey ->
            if (sourceKey in resolved || sourceKey in missing) return@forEach
            if (!McpSecretSourceKeyPolicy.isSafeForProcessInjection(sourceKey)) {
                missing += sourceKey
                return@forEach
            }
            val environmentValue = environmentLookup(sourceKey)?.takeIf(String::isNotEmpty)
            if (environmentValue != null) {
                resolved[sourceKey] = environmentValue
            } else {
                missing += sourceKey
            }
        }
        return McpSecretResolution(resolved, missing.toList())
    }
}

/**
 * 一次执行期 SecretRef 解析结果。
 *
 * [environment] 含短生命周期明文，只允许交给安全命令执行边界；[missingSourceKeys] 可安全展示。
 */
data class McpSecretResolution(
    val environment: Map<String, String>,
    val missingSourceKeys: List<String>,
)

/**
 * SecretRef 来源键进入子进程环境前的统一安全策略。
 *
 * 除可移植环境变量格式外，禁止覆盖可执行搜索路径、动态库注入、Java 启动参数和 Windows 命令
 * 解释器变量。解析器、管理服务和最终命令执行器分别检查，形成纵深防御。
 */
object McpSecretSourceKeyPolicy {
    /**
     * @param sourceKey 中央 SecretRef 声明的来源键。
     * @return 可以作为普通 Secret 环境变量注入时为 `true`。
     */
    fun isSafeForProcessInjection(sourceKey: String): Boolean =
        SOURCE_KEY_PATTERN.matches(sourceKey) && sourceKey.uppercase() !in RESERVED_ENVIRONMENT_KEYS

    /** 与 MCP 占位符兼容的跨平台环境变量格式。 */
    private val SOURCE_KEY_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /** 改写这些键可能在目标 MCP 配置运行前改变待启动的程序或 JVM 行为。 */
    private val RESERVED_ENVIRONMENT_KEYS = setOf(
        "PATH",
        "PATHEXT",
        "COMSPEC",
        "SYSTEMROOT",
        "WINDIR",
        "LD_PRELOAD",
        "LD_LIBRARY_PATH",
        "DYLD_INSERT_LIBRARIES",
        "JAVA_TOOL_OPTIONS",
        "JDK_JAVA_OPTIONS",
        "_JAVA_OPTIONS",
    )
}
