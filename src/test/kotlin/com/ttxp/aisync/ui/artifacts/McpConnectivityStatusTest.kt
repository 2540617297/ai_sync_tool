package com.ttxp.aisync.ui.artifacts

import com.ttxp.aisync.application.McpPreviewCliTestStatus
import com.ttxp.aisync.application.McpPreviewServerProbeStatus
import com.ttxp.aisync.application.McpTestResultRecord
import com.ttxp.aisync.application.McpToolValidationStatus
import com.ttxp.aisync.domain.ToolType
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 验证 MCP 主列表“联通状态”只依据当前 Revision 的真实协议探测证据。
 *
 * 测试使用内存记录，不读取结果文件、不启动 CLI，也不连接 MCP Server。
 */
class McpConnectivityStatusTest {
    /**
     * 场景：中央 MCP 主表展示用户真正关心的三个用户级同步状态。
     * 预期：Codex、Cursor、Claude 分别以 Global 列标识用户全局配置，Revision 列从主表移除，
     * 避免把项目配置或版本元数据误认成用户目录的同步状态。
     */
    @Test
    fun `mcp table exposes per tool user sync columns`() {
        assertEquals(
            listOf("名称", "传输", "Codex Global", "Cursor Global", "Claude Global", "联通状态", "项目", "状态"),
            McpLibraryTableHeaders,
        )
    }

    /**
     * 场景：当前 Revision 的 Codex 协议探测成功，Cursor 探测失败。
     * 预期：任一真实 initialize 成功即可显示已联通，CLI 成败和其它目标失败不能覆盖有效证据。
     */
    @Test
    fun `current connected probe wins over other tool failures`() {
        val records = listOf(
            record("revision-2", ToolType.CODEX, McpPreviewServerProbeStatus.CONNECTED),
            record("revision-2", ToolType.CURSOR, McpPreviewServerProbeStatus.HANDSHAKE_FAILED),
        )

        assertEquals(McpConnectivityStatus.CONNECTED, mcpConnectivityStatus("revision-2", records))
    }

    /**
     * 场景：当前 Revision 已执行协议探测，但所有目标都未完成握手。
     * 预期：显示未联通，不能因为 CLI 配置检查通过而显示成功。
     */
    @Test
    fun `current protocol failures are shown as not connected`() {
        val records = listOf(
            record("revision-2", ToolType.CLAUDE, McpPreviewServerProbeStatus.START_FAILED),
        )

        assertEquals(McpConnectivityStatus.NOT_CONNECTED, mcpConnectivityStatus("revision-2", records))
    }

    /**
     * 场景：只有上一版 Revision 的成功记录，当前已经切换到新 Revision。
     * 预期：显示结果过期，旧配置的联通证据不能继续代表当前配置。
     */
    @Test
    fun `old revision result is marked stale`() {
        val records = listOf(
            record("revision-1", ToolType.CODEX, McpPreviewServerProbeStatus.CONNECTED),
        )

        assertEquals(McpConnectivityStatus.STALE, mcpConnectivityStatus("revision-2", records))
    }

    /**
     * 场景：当前 Revision 只有不兼容等准备阶段结果，协议探测从未开始。
     * 预期：显示未执行，与真实连接失败区分。
     */
    @Test
    fun `current result without protocol probe is shown as not executed`() {
        val records = listOf(
            record("revision-2", ToolType.CODEX, protocolStatus = null),
        )

        assertEquals(McpConnectivityStatus.NOT_EXECUTED, mcpConnectivityStatus("revision-2", records))
    }

    /**
     * 场景：当前 MCP 从未测试，随后中央制品被停用。
     * 预期：ACTIVE 时显示未测试，停用后显示已停用。
     */
    @Test
    fun `missing records and inactive artifact have distinct labels`() {
        assertEquals(McpConnectivityStatus.NOT_TESTED, mcpConnectivityStatus("revision-2", emptyList()))
        assertEquals(McpConnectivityStatus.INACTIVE, mcpConnectivityStatus(null, emptyList()))
    }

    /** 创建一条列表状态计算所需的最小安全测试记录。 */
    private fun record(
        revisionId: String,
        tool: ToolType,
        protocolStatus: McpPreviewServerProbeStatus?,
    ): McpTestResultRecord = McpTestResultRecord(
        artifactId = "artifact-1",
        revisionId = revisionId,
        catalogRevision = revisionId.substringAfterLast('-').toLong(),
        tool = tool,
        testedAt = Instant.parse("2026-07-31T12:00:00Z"),
        status = when (protocolStatus) {
            McpPreviewServerProbeStatus.CONNECTED -> McpPreviewCliTestStatus.PASSED
            null -> McpPreviewCliTestStatus.INCOMPATIBLE
            else -> McpPreviewCliTestStatus.CONNECTION_FAILED
        },
        cliValidationStatus = McpToolValidationStatus.VALID,
        cliValidationMessage = "CLI 配置检查完成。",
        protocolProbeStatus = protocolStatus,
        protocolProbeMessage = protocolStatus?.name,
        toolNames = if (protocolStatus == McpPreviewServerProbeStatus.CONNECTED) listOf("query") else emptyList(),
        toolsCapabilityDeclared = protocolStatus == McpPreviewServerProbeStatus.CONNECTED,
        toolListTruncated = false,
    )
}
