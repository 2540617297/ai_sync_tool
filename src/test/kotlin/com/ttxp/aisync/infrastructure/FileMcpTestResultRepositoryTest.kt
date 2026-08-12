package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.application.McpPreviewCliTestStatus
import com.ttxp.aisync.application.McpPreviewServerProbeStatus
import com.ttxp.aisync.application.McpTestResultRecord
import com.ttxp.aisync.application.McpToolValidationStatus
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证 MCP 测试摘要文件的原子往返、按工具替换和损坏输入拒绝策略。
 *
 * 每个用例使用独立临时目录，不读取或覆盖真实
 * `~/.ai-sync-tool/state/mcp-test-results.json`。
 */
class FileMcpTestResultRepositoryTest {
    /**
     * 场景：同一中央 MCP 先后测试 Codex 与 Cursor，然后再次测试 Codex。
     * 预期：两个工具各保留最近一条，第二次 Codex 只替换 Codex，不丢失 Cursor；重新创建仓储实例
     * 仍能完整读回，证明主页面结果可以跨应用重启展示。
     */
    @Test
    fun `round trip keeps latest result per artifact and tool`() {
        val resultsFile = createTempDirectory("mcp-test-results").resolve("state/results.json")
        val repository = FileMcpTestResultRepository(resultsFile)
        repository.upsert(record(ToolType.CODEX, "revision-1", listOf("first")))
        repository.upsert(record(ToolType.CURSOR, "revision-1", listOf("cursor_tool")))
        repository.upsert(record(ToolType.CODEX, "revision-2", listOf("latest", "health"), catalogRevision = 2L))

        val restored = FileMcpTestResultRepository(resultsFile).loadAll()

        assertEquals(2, restored.size)
        assertEquals(listOf("latest", "health"), restored.single { it.tool == ToolType.CODEX }.toolNames)
        assertEquals("revision-2", restored.single { it.tool == ToolType.CODEX }.revisionId)
        assertEquals(listOf("cursor_tool"), restored.single { it.tool == ToolType.CURSOR }.toolNames)
        val raw = Files.readString(resultsFile)
        assertTrue(raw.contains("\"schemaVersion\" : 1"))
        assertFalse(raw.contains("diagnosticLog"))
        assertFalse(raw.contains("Authorization"))
    }

    /**
     * 场景：本机摘要文件被手工改成未知最终状态。
     * 预期：仓储明确拒绝整个文件，不能把未知值降级成通过或向右侧展示部分可信结果。
     */
    @Test
    fun `unknown persisted status is rejected`() {
        val resultsFile = createTempDirectory("mcp-test-results-invalid").resolve("results.json")
        FileMcpTestResultRepository(resultsFile).upsert(record(ToolType.CLAUDE, "revision-1", emptyList()))
        Files.writeString(
            resultsFile,
            Files.readString(resultsFile).replace("\"PASSED\"", "\"UNKNOWN_FUTURE_STATUS\""),
        )

        assertFailsWith<IllegalArgumentException> {
            FileMcpTestResultRepository(resultsFile).loadAll()
        }
    }

    /** 创建一条边界内的完整联通结果，调用方可切换工具、Revision 和工具列表。 */
    private fun record(
        tool: ToolType,
        revisionId: String,
        toolNames: List<String>,
        catalogRevision: Long = 1L,
    ): McpTestResultRecord = McpTestResultRecord(
        artifactId = "artifact-1",
        revisionId = revisionId,
        catalogRevision = catalogRevision,
        tool = tool,
        testedAt = Instant.parse("2026-07-31T12:00:00Z").plusSeconds(tool.ordinal.toLong()),
        status = McpPreviewCliTestStatus.PASSED,
        cliValidationStatus = McpToolValidationStatus.VALID,
        cliValidationMessage = "${tool.displayName} CLI 已识别配置。",
        protocolProbeStatus = McpPreviewServerProbeStatus.CONNECTED,
        protocolProbeMessage = "MCP initialize 成功。",
        toolNames = toolNames,
        toolsCapabilityDeclared = true,
        toolListTruncated = false,
    )
}
