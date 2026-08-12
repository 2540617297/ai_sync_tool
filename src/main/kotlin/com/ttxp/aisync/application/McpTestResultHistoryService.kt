package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.infrastructure.FileMcpTestResultRepository
import java.time.Instant

/**
 * 中央 MCP 在当前电脑上的最近一次预览测试记录。
 *
 * 记录按“中央制品 + 目标工具”保留最近一条，并绑定执行测试时的 ACTIVE Revision。它只用于制品库
 * 右侧展示本机证据，不参与中央 Revision、同步 Hash 或部署状态判断。CLI 诊断原文和任何认证值都
 * 不属于该模型，避免把预览窗口中的排障信息扩大为持久日志。
 *
 * @property artifactId 中央 MCP 制品 ID，不可为空。
 * @property revisionId 测试时 ACTIVE Revision 的稳定 ID；用于判断结果是否已经过期。
 * @property catalogRevision 测试时供界面展示的 Revision 序号，从 1 开始。
 * @property tool 生成目标配置并执行 CLI 检查的目标工具。
 * @property testedAt 测试完成时间，使用 UTC Instant 持久化。
 * @property status CLI 与协议合并后的最终状态。
 * @property cliValidationStatus 目标 CLI 配置检查状态；准备阶段失败时可为空。
 * @property cliValidationMessage 已脱敏的 CLI 稳定说明，不含外部命令原文。
 * @property protocolProbeStatus MCP initialize/tools/list 探测状态；未执行时可为空。
 * @property protocolProbeMessage 已脱敏的协议稳定说明，不含响应正文。
 * @property toolNames tools/list 返回的有界工具名，不含描述和参数 Schema。
 * @property toolsCapabilityDeclared false 表示 Server 未声明 tools，true 表示执行过 tools/list。
 * @property toolListTruncated 工具列表是否因服务端分页或本地安全上限而不完整。
 */
data class McpTestResultRecord(
    val artifactId: String,
    val revisionId: String,
    val catalogRevision: Long,
    val tool: ToolType,
    val testedAt: Instant,
    val status: McpPreviewCliTestStatus,
    val cliValidationStatus: McpToolValidationStatus?,
    val cliValidationMessage: String?,
    val protocolProbeStatus: McpPreviewServerProbeStatus?,
    val protocolProbeMessage: String?,
    val toolNames: List<String>,
    val toolsCapabilityDeclared: Boolean?,
    val toolListTruncated: Boolean,
) {
    /** 真实 MCP initialize 已成功；该结论不受目标 CLI 是否安装影响。 */
    val protocolConnected: Boolean get() = protocolProbeStatus == McpPreviewServerProbeStatus.CONNECTED
}

/**
 * 允许预览结果归档到主页面的中央身份。
 *
 * 只有从中央 MCP 主页面打开 ACTIVE Revision 预览时才创建该对象。新建或编辑窗口中的未保存草稿
 * 没有可信 Revision 身份，不能把测试结果归到中央制品上。
 */
data class McpTestResultTarget(
    val artifactId: String,
    val revisionId: String,
    val catalogRevision: Long,
)

/**
 * MCP 测试结果持久化端口。
 *
 * 实现必须按 artifactId + tool 原子替换最近结果，并保证并发测试不同工具时不会互相覆盖。
 */
interface McpTestResultRepository {
    /** 返回当前电脑保存的全部最近结果；不存在存储文件时返回空列表。 */
    fun loadAll(): List<McpTestResultRecord>

    /** 插入或替换同一中央制品、同一目标工具的最近结果。 */
    fun upsert(record: McpTestResultRecord)
}

/**
 * 把一次预览测试投影为可持久化的安全摘要。
 *
 * @property repository 本机结果仓储；默认使用应用数据根下的原子 JSON 文件。
 */
class McpTestResultHistoryService(
    private val repository: McpTestResultRepository = FileMcpTestResultRepository(),
) {
    /** 读取所有本机结果，供 MCP 主页面按 artifactId 分组。 */
    fun listAll(): List<McpTestResultRecord> = repository.loadAll()

    /**
     * 保存一次测试的安全投影。
     *
     * @param target 打开预览时捕获的中央 ACTIVE Revision 身份。
     * @param result 已完成的单工具预览结果；其 diagnosticLog 会被明确丢弃。
     * @param testedAt 测试完成时间；生产使用当前时间，测试可注入固定 Instant。
     * @return 已写入仓储、可立即回填 Compose 状态的记录。
     *
     * 仓储写入失败时抛出异常。调用方仍可在预览窗口查看本次内存结果，但不得假装主页面已保存。
     */
    fun save(
        target: McpTestResultTarget,
        result: McpPreviewCliTestResult,
        testedAt: Instant = Instant.now(),
    ): McpTestResultRecord {
        require(target.artifactId.isNotBlank()) { "MCP 测试结果缺少中央制品 ID" }
        require(target.revisionId.isNotBlank()) { "MCP 测试结果缺少 Revision ID" }
        require(target.catalogRevision > 0L) { "MCP 测试结果 Revision 序号无效" }
        val record = McpTestResultRecord(
            artifactId = target.artifactId,
            revisionId = target.revisionId,
            catalogRevision = target.catalogRevision,
            tool = result.tool,
            testedAt = testedAt,
            status = result.status,
            cliValidationStatus = result.cliValidationStatus,
            cliValidationMessage = result.cliValidationMessage,
            protocolProbeStatus = result.protocolProbeStatus,
            protocolProbeMessage = result.protocolProbeMessage,
            toolNames = result.toolNames.distinct(),
            toolsCapabilityDeclared = result.toolsCapabilityDeclared,
            toolListTruncated = result.toolListTruncated,
        )
        repository.upsert(record)
        return record
    }
}
