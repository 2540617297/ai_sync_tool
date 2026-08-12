package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证企业部署可以显式固定 AI CLI 入口，避免旧 PATH shim 抢占新版安装。 */
class AiCliCommandResolverTest {
    /** JVM 属性指定的绝对普通文件必须优先于 PATH 和桌面应用兜底目录。 */
    @Test
    fun `explicit codex path overrides discovered executable`() {
        val executable = Files.createTempFile("ai-sync-codex-", ".exe").toAbsolutePath().normalize()
        val property = "ai.sync.cli.codex.path"
        val previous = System.getProperty(property)
        try {
            System.setProperty(property, executable.toString())

            val command = PlatformAiCliCommandResolver.resolve(ToolType.CODEX, listOf("--version"))

            assertEquals(executable.toString(), command.first())
            assertEquals("--version", command[1])
        } finally {
            if (previous == null) System.clearProperty(property) else System.setProperty(property, previous)
        }
    }
}
