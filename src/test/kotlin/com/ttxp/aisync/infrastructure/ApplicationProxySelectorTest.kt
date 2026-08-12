package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.NetworkProxyPolicy
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 验证应用代理、环境变量、系统代理和直连之间不会发生优先级倒置或意外绕过。 */
class ApplicationProxySelectorTest {
    /**
     * 场景：应用设置、HTTPS_PROXY 和系统代理同时存在。
     * 预期：用户显式保存的应用代理优先，环境和系统来源均不覆盖它。
     */
    @Test
    fun `configured proxy overrides environment and system proxy`() {
        val selector = ApplicationProxySelector(
            configuredProxyProvider = { "http://127.0.0.1:9001" },
            environmentProvider = mapEnvironment("HTTPS_PROXY" to "http://127.0.0.1:9002"),
            systemProxySelector = fixedSystemProxy(9003),
        )

        assertEquals(9001, selector.select(GITHUB_URI).single().port())
    }

    /**
     * 场景：没有应用设置，进程同时提供 HTTPS_PROXY 和 HTTP_PROXY。
     * 预期：HTTPS GitHub 目标使用 HTTPS_PROXY；小写变量名也按相同规则读取。
     */
    @Test
    fun `https environment proxy precedes http and system proxy`() {
        val selector = ApplicationProxySelector(
            configuredProxyProvider = { null },
            environmentProvider = mapEnvironment(
                "https_proxy" to "http://127.0.0.1:9011",
                "HTTP_PROXY" to "http://127.0.0.1:9012",
            ),
            systemProxySelector = fixedSystemProxy(9013),
        )

        assertEquals(9011, selector.select(GITHUB_URI).single().port())
    }

    /**
     * 场景：环境代理存在，但 NO_PROXY 精确包含 GitHub；系统代理仍可用。
     * 预期：只绕过环境变量这一层并继续使用系统代理，而不是无条件直连。
     */
    @Test
    fun `no proxy bypasses environment source and continues to system proxy`() {
        val selector = ApplicationProxySelector(
            configuredProxyProvider = { null },
            environmentProvider = mapEnvironment(
                "HTTPS_PROXY" to "http://127.0.0.1:9021",
                "NO_PROXY" to "localhost,.github.com:443",
            ),
            systemProxySelector = fixedSystemProxy(9022),
        )

        assertEquals(9022, selector.select(GITHUB_URI).single().port())
    }

    /**
     * 场景：所有代理来源均为空。
     * 预期：返回显式 DIRECT，保证 HttpClient 始终获得非空选择结果。
     */
    @Test
    fun `missing sources fall back to direct connection`() {
        val selector = ApplicationProxySelector(
            configuredProxyProvider = { null },
            environmentProvider = { null },
            systemProxySelector = null,
        )

        assertEquals(Proxy.NO_PROXY, selector.select(GITHUB_URI).single())
    }

    /**
     * 场景：用户输入带认证信息、SOCKS 协议或缺少端口的地址。
     * 预期：保存前全部拒绝，避免明文凭据落入启动设置或宣称支持 HttpClient 未实现的代理协议。
     */
    @Test
    fun `configured proxy policy rejects unsafe or unsupported forms`() {
        assertFailsWith<IllegalArgumentException> {
            NetworkProxyPolicy.normalize("http://user:password@127.0.0.1:7890")
        }
        assertFailsWith<IllegalArgumentException> { NetworkProxyPolicy.normalize("socks5://127.0.0.1:7890") }
        assertFailsWith<IllegalArgumentException> { NetworkProxyPolicy.normalize("http://127.0.0.1") }
    }

    /** 构造大小写敏感的隔离环境映射；选择器自身负责兼容大写和小写变量名。 */
    private fun mapEnvironment(vararg entries: Pair<String, String>): (String) -> String? {
        val values = mapOf(*entries)
        return values::get
    }

    /** 返回只声明一个本机 HTTP 代理的系统选择器，测试不读取真实 Windows 代理。 */
    private fun fixedSystemProxy(port: Int): ProxySelector = object : ProxySelector() {
        private val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", port))

        override fun select(uri: URI): List<Proxy> = listOf(proxy)

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
    }

    /** 提取未解析 InetSocketAddress 的端口；测试不建立任何真实网络连接。 */
    private fun Proxy.port(): Int = (address() as InetSocketAddress).port

    private companion object {
        val GITHUB_URI: URI = URI.create("https://github.com/anthropics/skills")
    }
}
