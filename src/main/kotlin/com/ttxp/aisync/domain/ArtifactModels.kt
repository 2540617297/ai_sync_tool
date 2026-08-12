package com.ttxp.aisync.domain

import java.nio.file.Path

/**
 * 应用能够识别和管理的 AI 编程工具。
 *
 * 该枚举用于标记制品来源并选择对应的目录识别适配器；它不表示本机已经安装相应 CLI。
 *
 * @property displayName 在桌面界面中展示的工具名称。
 */
enum class ToolType(val displayName: String) {
    /** OpenAI Codex CLI 及其项目配置。 */
    CODEX("Codex"),

    /** Cursor 编辑器/CLI 及其项目配置。 */
    CURSOR("Cursor"),

    /** Anthropic Claude Code 及其项目配置。 */
    CLAUDE("Claude"),
}

/**
 * 可以被发现、比较并在后续版本中同步的制品种类。
 *
 * @property displayName 面向用户的简短类型名称。
 */
enum class ArtifactType(val displayName: String) {
    /** 包含可复用工作流及配套文件的技能。 */
    SKILL("Skill"),

    /** Model Context Protocol 服务器配置。 */
    MCP("MCP"),

    /** 约束 AI 行为或项目开发方式的规则文件。 */
    RULE("Rule"),
}

/**
 * 制品生效范围。
 *
 * 当前扫描页面只读取 [PROJECT]；[USER] 为后续扫描用户中央配置保留。
 *
 * @property displayName 界面展示名称。
 */
enum class ArtifactScope(val displayName: String) {
    /** 仅对某个项目或项目子目录生效。 */
    PROJECT("项目级"),

    /** 对当前操作系统用户的多个项目生效。 */
    USER("用户级"),
}

/**
 * 从项目现场只读识别出的制品快照。
 *
 * 该模型不代表制品已经进入中央库，也不会触发任何同步写入。
 *
 * @param name frontmatter 或路径推导出的制品名称。
 * @param type 制品种类。
 * @param tool 识别该路径和格式的工具。
 * @param scope 制品生效范围。
 * @param path 制品文件或目录的绝对规范化路径。
 * @param checksum 文件或完整受管目录内容的 SHA-256，小写十六进制格式。
 * @param metadata 从 frontmatter 等安全读取的非密钥元数据。
 * @param recognitionReason 告知用户该文件为何被识别成对应制品。
 */
data class DiscoveredArtifact(
    val name: String,
    val type: ArtifactType,
    val tool: ToolType,
    val scope: ArtifactScope,
    val path: Path,
    val checksum: String,
    val metadata: Map<String, String> = emptyMap(),
    val recognitionReason: String,
)

/**
 * 扫描单个路径时产生的非致命问题。
 *
 * @param path 发生读取、解析或 Hash 失败的文件系统路径。
 * @param message 可直接展示给用户的脱敏错误说明。
 */
data class ScanIssue(
    val path: Path,
    val message: String,
)

/**
 * 一次项目扫描的不可变结果。
 *
 * @param projectRoot 本次扫描使用的绝对根目录。
 * @param artifacts 成功识别且完成 Hash 的制品。
 * @param issues 扫描期间收集的非致命问题。
 * @param scannedFileCount 进入适配器识别流程的普通文件数量，不包含被忽略或层级外文件。
 * @param durationMillis 扫描耗时，单位为毫秒。
 */
data class ProjectScanResult(
    val projectRoot: Path,
    val artifacts: List<DiscoveredArtifact>,
    val issues: List<ScanIssue>,
    val scannedFileCount: Int,
    val durationMillis: Long,
)

/**
 * AI 工具 CLI 的本机安装信息。
 *
 * 当前扫描阶段尚未填充该模型，它为后续 CLI 检测和对话适配保留。
 *
 * @param tool 安装对应的工具类型。
 * @param executable 可执行文件绝对路径。
 * @param version CLI 报告的版本；命令不可用或无法解析时为 `null`。
 */
data class ToolInstallation(
    val tool: ToolType,
    val executable: Path,
    val version: String?,
)
