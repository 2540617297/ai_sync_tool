package com.ttxp.aisync.infrastructure

import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 验证 Codex/Claude 受管区块协议的字节保留、幂等合并和损坏拒绝。
 * 测试只处理内存字节，不读写用户项目。
 */
class ManagedRuleBlockCodecTest {
    /**
     * 场景：一个含 BOM、CRLF 和项目手写说明的 AGENTS.md 同时新增两条 Rule，再更新其中一条。
     * 预期：项目说明逐字保留、区块按稳定 ID 排列、更新不重复追加且另一条区块 Hash 不变。
     */
    @Test
    fun `merges multiple blocks without changing project owned content`() {
        val codec = ManagedRuleBlockCodec()
        val local = "\uFEFF# 项目说明\r\n\r\n运行 ./gradlew test\r\n".toByteArray(StandardCharsets.UTF_8)

        val first = codec.merge(
            local,
            mapOf(
                "rule-b" to "## B\n\n- 第二条\n".toByteArray(),
                "rule-a" to "## A\n\n- 第一条\n".toByteArray(),
            ),
        )
        val firstText = first.bytes.toString(StandardCharsets.UTF_8)
        assertTrue(firstText.startsWith("\uFEFF# 项目说明\r\n\r\n运行 ./gradlew test\r\n"))
        assertTrue(firstText.indexOf("id=rule-a") < firstText.indexOf("id=rule-b"))
        assertTrue(firstText.contains("## A\r\n\r\n- 第一条\r\n"))
        val oldBHash = first.blockHashes.getValue("rule-b")

        val updated = codec.merge(first.bytes, mapOf("rule-a" to "## A\n\n- 已更新\n".toByteArray()))
        val parsed = codec.parse(updated.bytes)
        assertEquals(2, parsed.blocks.size)
        assertEquals(oldBHash, parsed.blocks.getValue("rule-b").bodyHash)
        assertTrue(parsed.blocks.getValue("rule-a").body.contains("已更新"))
    }

    /** 损坏或嵌套标记无法证明管理边界，必须在任何写入前拒绝。 */
    @Test
    fun `rejects malformed and nested markers`() {
        val codec = ManagedRuleBlockCodec()
        assertFailsWith<IllegalArgumentException> {
            codec.parse("<!-- ai-sync-tool:rule:start id=a schema=1 -->\n正文\n".toByteArray())
        }
        assertFailsWith<IllegalArgumentException> {
            codec.parse(
                """
                <!-- ai-sync-tool:rule:start id=a schema=1 -->
                <!-- ai-sync-tool:rule:start id=b schema=1 -->
                <!-- ai-sync-tool:rule:end id=b -->
                <!-- ai-sync-tool:rule:end id=a -->
                """.trimIndent().toByteArray(),
            )
        }
    }
}
