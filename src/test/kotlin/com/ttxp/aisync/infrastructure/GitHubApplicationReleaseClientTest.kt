package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.ApplicationVersion
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/** 验证 GitHub Release JSON 的字段、MSI digest 和外部链接安全边界。 */
class GitHubApplicationReleaseClientTest {
    /**
     * 场景：解析当前仓库真实接口的最小等价结构，其中 MSI 使用 application/octet-stream。
     * 预期：按扩展名识别 MSI，保留 GitHub digest，不依赖不稳定的 content-type。
     */
    @Test
    fun `valid latest release parses msi and digest`() {
        val release = GitHubApplicationReleaseClient().parseRelease(
            releaseJson(
                downloadUrl = "https://github.com/2540617297/ai_sync_tool/releases/download/V0.4.1/AI.Sync.Tool-0.4.1.msi",
                digest = "sha256:a2d65f227f3a74b1623e74ed7f6d03b02b085da64fe7cd33679f5828365d86b6",
            ).toByteArray(),
        )

        assertEquals(ApplicationVersion.parse("0.4.1"), release.version)
        val installer = assertNotNull(release.installer)
        assertEquals("AI.Sync.Tool-0.4.1.msi", installer.name)
        assertEquals("a2d65f227f3a74b1623e74ed7f6d03b02b085da64fe7cd33679f5828365d86b6", installer.sha256)
    }

    /** 远端 JSON 不能把“下载 MSI”按钮变成任意站点跳转器。 */
    @Test
    fun `non github installer url is rejected`() {
        assertFailsWith<IOException> {
            GitHubApplicationReleaseClient().parseRelease(
                releaseJson(
                    downloadUrl = "https://example.com/AI.Sync.Tool-0.4.1.msi",
                    digest = "sha256:a2d65f227f3a74b1623e74ed7f6d03b02b085da64fe7cd33679f5828365d86b6",
                ).toByteArray(),
            )
        }
    }

    /** digest 存在但不是完整 SHA-256 时必须拒绝，不能在 UI 中展示伪造的校验信息。 */
    @Test
    fun `malformed digest is rejected`() {
        assertFailsWith<IOException> {
            GitHubApplicationReleaseClient().parseRelease(
                releaseJson(
                    downloadUrl = "https://github.com/2540617297/ai_sync_tool/releases/download/V0.4.1/AI.Sync.Tool-0.4.1.msi",
                    digest = "sha256:1234",
                ).toByteArray(),
            )
        }
    }

    /** 构造字段与 GitHub Latest Release API 一致的固定响应，不访问真实网络。 */
    private fun releaseJson(downloadUrl: String, digest: String): String =
        """
        {
          "tag_name": "V0.4.1",
          "name": "AI Sync Tool v0.4.1",
          "body": "测试版本",
          "html_url": "https://github.com/2540617297/ai_sync_tool/releases/tag/V0.4.1",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "AI.Sync.Tool-0.4.1.msi",
              "browser_download_url": "$downloadUrl",
              "digest": "$digest",
              "size": 151840576
            }
          ]
        }
        """.trimIndent()
}
