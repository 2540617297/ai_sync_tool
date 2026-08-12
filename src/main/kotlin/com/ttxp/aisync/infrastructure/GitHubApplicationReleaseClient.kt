package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.ApplicationInstallerAsset
import com.ttxp.aisync.domain.ApplicationRelease
import com.ttxp.aisync.domain.ApplicationVersion
import java.io.IOException
import java.net.URI
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale

/**
 * 读取 AI Sync Tool 公开仓库的最新正式 GitHub Release。
 *
 * 客户端只访问固定的 GitHub API 地址，不接受用户输入的 owner、仓库或下载域名；请求体限制为
 * 1 MiB，解析后只保留版本、更新说明、发布页和 MSI 摘要。`/releases/latest` 不返回草稿和
 * Pre-release，正好对应稳定更新通道。该类不下载或执行安装包，也不写项目和应用数据目录。
 *
 * @param client 已配置连接超时和应用代理选择器的 JDK HttpClient。
 * @param objectMapper 只用于解析 GitHub 的公开 JSON 响应。
 * @param endpoint 固定 Latest Release API；测试可替换为本地端点。
 */
class GitHubApplicationReleaseClient(
    private val client: HttpClient = defaultHttpClient(),
    private val objectMapper: ObjectMapper = ObjectMapper(),
    private val endpoint: URI = LATEST_RELEASE_ENDPOINT,
) {
    /** 使用现有应用代理策略构建客户端；代理设置变更后选择器会在每次请求时读取最新配置。 */
    constructor(proxySelector: ProxySelector) : this(client = defaultHttpClient(proxySelector))

    /**
     * 请求并验证最新正式 Release 元数据。
     *
     * @return 可用于版本比较和 UI 展示的 Release 摘要。
     * @throws IOException 网络失败、响应过大、HTTP 非 200 或响应结构不可信时抛出。
     * 失败消息不包含响应正文，避免远端内容进入普通错误提示或日志。
     */
    fun fetchLatest(): ApplicationRelease {
        val request = HttpRequest.newBuilder(endpoint)
            .timeout(REQUEST_TIMEOUT)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .GET()
            .build()
        val response = try {
            client.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("检查更新被中断。", error)
        }
        response.body().use { body ->
            if (response.statusCode() != 200) {
                throw IOException("GitHub 更新接口返回 HTTP ${response.statusCode()}。")
            }
            val bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1)
            if (bytes.size > MAX_RESPONSE_BYTES) {
                throw IOException("GitHub 更新响应超过 ${MAX_RESPONSE_BYTES / 1024} KiB 安全上限。")
            }
            return parseRelease(bytes)
        }
    }

    /**
     * 解析受限响应体；该入口保持 internal 供固定 JSON 单元测试覆盖边界，不执行网络请求。
     *
     * @param payload 已完成大小限制的 UTF-8 JSON 字节。
     * @return 通过字段、HTTPS 域名和版本校验的 Release。
     * @throws IOException JSON 损坏、Release 状态或 URL 不符合稳定更新协议时抛出。
     */
    internal fun parseRelease(payload: ByteArray): ApplicationRelease {
        val root = try {
            objectMapper.readTree(payload)
        } catch (error: Exception) {
            throw IOException("GitHub 更新响应不是有效 JSON。", error)
        }
        if (!root.isObject) throw IOException("GitHub 更新响应根节点必须是对象。")
        if (root.path("draft").asBoolean(false) || root.path("prerelease").asBoolean(false)) {
            throw IOException("GitHub latest 接口返回了草稿或预发布版本。")
        }
        val tagName = requiredText(root, "tag_name", MAX_TAG_LENGTH)
        val version = try {
            ApplicationVersion.parse(tagName)
        } catch (error: IllegalArgumentException) {
            throw IOException("GitHub Release 标签不是受支持的应用版本：$tagName", error)
        }
        val releasePageUrl = validatedGitHubUrl(requiredText(root, "html_url", MAX_URL_LENGTH), "发布页")
        val title = optionalText(root, "name", MAX_TITLE_LENGTH).ifBlank { tagName }
        val notes = optionalText(root, "body", MAX_NOTES_LENGTH)
        val installer = root.path("assets")
            .takeIf(JsonNode::isArray)
            ?.firstOrNull { asset -> asset.path("name").asText().lowercase(Locale.ROOT).endsWith(".msi") }
            ?.let(::parseInstaller)
        return ApplicationRelease(
            version = version,
            tagName = tagName,
            title = title,
            notes = notes,
            releasePageUrl = releasePageUrl,
            installer = installer,
        )
    }

    /** MSI 名称和地址必须存在；digest 可缺省，但存在时只能接受 GitHub 的 sha256 十六进制格式。 */
    private fun parseInstaller(asset: JsonNode): ApplicationInstallerAsset {
        val name = requiredText(asset, "name", MAX_ASSET_NAME_LENGTH)
        val downloadUrl = validatedGitHubUrl(
            requiredText(asset, "browser_download_url", MAX_URL_LENGTH),
            "安装包下载",
        )
        val rawDigest = optionalText(asset, "digest", MAX_DIGEST_LENGTH)
        val sha256 = when {
            rawDigest.isBlank() -> null
            SHA256_DIGEST.matches(rawDigest) -> rawDigest.substringAfter(':').lowercase(Locale.ROOT)
            else -> throw IOException("GitHub MSI digest 不是受支持的 sha256 格式。")
        }
        return ApplicationInstallerAsset(
            name = name,
            downloadUrl = downloadUrl,
            sha256 = sha256,
            sizeBytes = asset.path("size").asLong(0L).coerceAtLeast(0L),
        )
    }

    /** 只允许 GitHub 官方 HTTPS 页面；更新 UI 不能把远端 JSON 变成任意协议或任意站点跳转器。 */
    private fun validatedGitHubUrl(raw: String, label: String): String {
        val uri = runCatching { URI.create(raw) }
            .getOrElse { cause -> throw IOException("GitHub $label URL 格式不合法。", cause) }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host?.lowercase(Locale.ROOT) !in ALLOWED_HOSTS) {
            throw IOException("GitHub $label URL 不是允许的 HTTPS 域名。")
        }
        return uri.toASCIIString()
    }

    private fun requiredText(root: JsonNode, field: String, maxLength: Int): String {
        val value = optionalText(root, field, maxLength)
        if (value.isBlank()) throw IOException("GitHub 更新响应缺少 $field。")
        return value
    }

    /** 截断只用于可选展示字段；身份、URL 等必填字段超过上限时必须失败，不能静默改变其含义。 */
    private fun optionalText(root: JsonNode, field: String, maxLength: Int): String {
        val node = root.path(field)
        if (node.isMissingNode || node.isNull) return ""
        if (!node.isTextual) throw IOException("GitHub 更新字段 $field 必须是文本。")
        val value = node.asText().trim()
        if (value.length > maxLength) {
            if (field == "body") return value.take(maxLength) + "\n…"
            throw IOException("GitHub 更新字段 $field 超过长度上限。")
        }
        return value
    }

    private companion object {
        val LATEST_RELEASE_ENDPOINT: URI =
            URI.create("https://api.github.com/repos/2540617297/ai_sync_tool/releases/latest")
        val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(20)
        const val MAX_RESPONSE_BYTES: Int = 1024 * 1024
        const val MAX_TAG_LENGTH: Int = 80
        const val MAX_TITLE_LENGTH: Int = 200
        const val MAX_NOTES_LENGTH: Int = 12_000
        const val MAX_ASSET_NAME_LENGTH: Int = 240
        const val MAX_URL_LENGTH: Int = 2_048
        const val MAX_DIGEST_LENGTH: Int = 80
        const val USER_AGENT: String = "AI-Sync-Tool/update-check"
        val SHA256_DIGEST: Regex = Regex("^sha256:[0-9a-fA-F]{64}$")
        val ALLOWED_HOSTS: Set<String> = setOf("github.com", "api.github.com")

        /** 默认客户端用于独立测试或无设置仓储场景；生产组装会传入应用代理选择器。 */
        fun defaultHttpClient(proxySelector: ProxySelector? = null): HttpClient {
            val builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
            proxySelector?.let(builder::proxy)
            return builder.build()
        }
    }
}
