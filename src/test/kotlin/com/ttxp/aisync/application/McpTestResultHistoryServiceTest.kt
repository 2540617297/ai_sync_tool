package com.ttxp.aisync.application

import com.ttxp.aisync.domain.ToolType
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证预览测试结果转换为持久摘要时只保留主页面需要的安全信息。
 *
 * 测试使用内存仓储，不访问真实应用数据根，也不启动任何 CLI 或 MCP Server。
 */
class McpTestResultHistoryServiceTest {
    /**
     * 场景：Codex CLI 检查失败，但 MCP initialize 与 tools/list 成功，同时结果携带完整诊断日志。
     * 预期：归档记录保留 Revision、联通状态和工具名，但模型根本不提供诊断日志字段，认证上下文不会
     * 因主页面持久化而扩大生命周期。
     */
    @Test
    fun `stores revision bound safe projection and excludes diagnostic log`() {
        val repository = RecordingMcpTestResultRepository()
        val service = McpTestResultHistoryService(repository)
        val testedAt = Instant.parse("2026-07-31T12:30:00Z")
        val result = McpPreviewCliTestResult(
            tool = ToolType.CODEX,
            status = McpPreviewCliTestStatus.CONNECTED_WITH_CLI_WARNING,
            message = "协议已连接，但 CLI 超时。",
            diagnosticLog = "Authorization: Bearer should-never-persist",
            cliValidationStatus = McpToolValidationStatus.COMMAND_FAILED,
            cliValidationMessage = "Codex CLI 执行超时。",
            protocolProbeStatus = McpPreviewServerProbeStatus.CONNECTED,
            protocolProbeMessage = "STDIO Server 已完成 initialize 并返回 2 个工具。",
            toolNames = listOf("query", "health", "query"),
            toolsCapabilityDeclared = true,
        )

        val saved = service.save(
            target = McpTestResultTarget("artifact-1", "revision-3", 3L),
            result = result,
            testedAt = testedAt,
        )

        assertEquals("artifact-1", saved.artifactId)
        assertEquals("revision-3", saved.revisionId)
        assertEquals(3L, saved.catalogRevision)
        assertEquals(testedAt, saved.testedAt)
        assertEquals(listOf("query", "health"), saved.toolNames)
        assertTrue(saved.protocolConnected)
        assertEquals(saved, repository.records.single())
        assertFalse(saved.toString().contains("should-never-persist"))
    }

    /** 只记录测试写入，模拟基础设施仓储端口。 */
    private class RecordingMcpTestResultRepository : McpTestResultRepository {
        val records = mutableListOf<McpTestResultRecord>()

        override fun loadAll(): List<McpTestResultRecord> = records.toList()

        override fun upsert(record: McpTestResultRecord) {
            records.removeAll { it.artifactId == record.artifactId && it.tool == record.tool }
            records += record
        }
    }
}
