package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.NetworkProxyPolicy
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale

/**
 * 为应用主动 HTTP 请求选择代理，并把不同来源收敛为稳定优先级。
 *
 * 顺序固定为“应用设置 → 环境变量 → JVM/操作系统默认代理 → 直连”。这里的“后续来源”只在更高
 * 优先级未配置时参与选择；已经配置但连接失败的代理不会静默降级到直连，避免用户以为流量经过代理
 * 时实际绕过。环境变量代理对 HTTPS 目标优先读取 `HTTPS_PROXY`，缺失时回退 `HTTP_PROXY`，并遵守
 * `NO_PROXY`。应用设置属于用户显式强制选择，不受进程环境中的 `NO_PROXY` 覆盖。
 *
 * @param configuredProxyProvider 每次请求读取最新应用代理；因此保存设置后无需重启或重建服务。
 * @param environmentProvider 环境变量读取器；测试可注入隔离映射，生产默认读取当前进程环境。
 * @param systemProxySelector JVM 启动时可见的操作系统代理选择器；空值表示直接连接。
 */
class ApplicationProxySelector(
    private val configuredProxyProvider: () -> String?,
    private val environmentProvider: (String) -> String? = ::readProcessEnvironment,
    private val systemProxySelector: ProxySelector? = ProxySelector.getDefault(),
) : ProxySelector() {
    /**
     * 为单个目标返回唯一优先来源。
     *
     * @param uri JDK HttpClient 准备访问的目标 URI，不得为空且必须包含主机。
     * @return 包含显式 HTTP 代理、系统选择结果或 [Proxy.NO_PROXY] 的非空列表。
     */
    override fun select(uri: URI): List<Proxy> {
        require(!uri.host.isNullOrBlank()) { "网络请求目标缺少主机。" }

        configuredProxyProvider()?.trim()?.takeIf(String::isNotEmpty)?.let { configured ->
            return listOf(toHttpProxy(NetworkProxyPolicy.normalize(configured)!!))
        }

        val noProxy = environmentValue("NO_PROXY")
        if (!shouldBypassEnvironmentProxy(uri, noProxy)) {
            environmentProxyUrl(uri)?.let { proxyUrl ->
                // 环境变量可能由外部脚本写坏；无效值不进入异常和日志，继续尝试系统代理。
                runCatching { NetworkProxyPolicy.normalize(proxyUrl) }
                    .getOrNull()
                    ?.let { normalized -> return listOf(toHttpProxy(normalized)) }
            }
        }

        val systemSelection = runCatching { systemProxySelector?.select(uri).orEmpty() }.getOrDefault(emptyList())
        return systemSelection.takeIf(List<Proxy>::isNotEmpty) ?: listOf(Proxy.NO_PROXY)
    }

    /** 把系统代理连接失败通知交还其来源；应用/环境代理不记录地址或错误正文。 */
    override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {
        runCatching { systemProxySelector?.connectFailed(uri, sa, ioe) }
    }

    /** HTTPS 目标优先 HTTPS_PROXY，未设置时沿用 HTTP_PROXY；同时兼容常见小写变量名。 */
    private fun environmentProxyUrl(uri: URI): String? {
        val primary = if (uri.scheme.equals("https", ignoreCase = true)) "HTTPS_PROXY" else "HTTP_PROXY"
        return environmentValue(primary) ?: environmentValue("HTTP_PROXY")
    }

    private fun environmentValue(name: String): String? =
        environmentProvider(name)?.trim()?.takeIf(String::isNotEmpty)
            ?: environmentProvider(name.lowercase(Locale.ROOT))?.trim()?.takeIf(String::isNotEmpty)

    /**
     * 实现 Git/Curl 常见的 NO_PROXY 主机规则：`*`、精确主机、`.example.com`、`host:port`。
     * 当前 GitHub 下载不需要 CIDR；无法识别的条目只忽略，不得扩大绕过范围。
     */
    private fun shouldBypassEnvironmentProxy(uri: URI, noProxy: String?): Boolean {
        if (noProxy.isNullOrBlank()) return false
        val host = uri.host.lowercase(Locale.ROOT).trim('[', ']')
        val effectivePort = if (uri.port >= 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
        return noProxy.split(',').any { rawRule ->
            val rule = rawRule.trim().lowercase(Locale.ROOT)
            if (rule == "*") return@any true
            val (ruleHost, rulePort) = splitNoProxyRule(rule)
            if (ruleHost.isEmpty() || (rulePort != null && rulePort != effectivePort)) return@any false
            val domain = ruleHost.trimStart('.').trim('[', ']')
            host == domain || host.endsWith(".$domain")
        }
    }

    /** 仅把末尾单个冒号后的数字解释为端口，避免把裸 IPv6 地址拆坏。 */
    private fun splitNoProxyRule(rule: String): Pair<String, Int?> {
        if (rule.startsWith('[')) {
            val closing = rule.indexOf(']')
            if (closing > 0 && rule.getOrNull(closing + 1) == ':') {
                return rule.substring(0, closing + 1) to rule.substring(closing + 2).toIntOrNull()
            }
            return rule to null
        }
        if (rule.count { character -> character == ':' } == 1) {
            val separator = rule.lastIndexOf(':')
            val port = rule.substring(separator + 1).toIntOrNull()
            if (port != null) return rule.substring(0, separator) to port
        }
        return rule to null
    }

    private fun toHttpProxy(normalizedUrl: String): Proxy {
        val uri = URI.create(normalizedUrl)
        return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(uri.host, uri.port))
    }

    private companion object {
        /** 独立函数便于默认函数引用，且不会在类初始化时提前枚举或缓存环境变量。 */
        fun readProcessEnvironment(name: String): String? = System.getenv(name)
    }
}
