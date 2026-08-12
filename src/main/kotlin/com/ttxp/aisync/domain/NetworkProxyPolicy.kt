package com.ttxp.aisync.domain

import java.net.URI
import java.util.Locale

/**
 * 应用内 HTTP 代理设置的规范化与安全边界。
 *
 * 当前只接受不含认证信息的 HTTP CONNECT 代理。即使目标是 HTTPS，常见本机代理地址仍应写成
 * `http://127.0.0.1:7890`；目标 TLS 会穿过 CONNECT 隧道建立。禁止用户名、密码、查询和路径，
 * 防止凭据以明文进入启动 Properties、异常信息或普通日志。
 */
object NetworkProxyPolicy {
    /**
     * 校验并规范化用户填写的代理地址。
     *
     * @param value 设置页输入；空白表示关闭应用内显式代理并启用后续自动来源。
     * @return 规范化的 `http://host:port`，空白输入返回 `null`。
     * @throws IllegalArgumentException 协议、主机、端口或 URI 结构不符合安全约束时抛出。
     */
    fun normalize(value: String?): String? {
        val trimmed = value?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        require(trimmed.none(Char::isISOControl) && trimmed.none(Char::isWhitespace)) {
            "代理地址不能包含空白或控制字符。"
        }
        val uri = runCatching { URI.create(trimmed) }
            .getOrElse { throw IllegalArgumentException("代理地址格式无效，请使用 http://主机:端口。") }
        require(uri.scheme?.lowercase(Locale.ROOT) == "http") {
            "代理地址当前只支持 http://主机:端口。"
        }
        require(!uri.host.isNullOrBlank()) { "代理地址必须包含有效主机。" }
        require(uri.port in 1..65535) { "代理地址必须包含 1–65535 范围内的端口。" }
        require(uri.userInfo == null) { "代理地址不能包含用户名或密码。" }
        require(uri.query == null && uri.fragment == null && (uri.path.isNullOrEmpty() || uri.path == "/")) {
            "代理地址不能包含路径、查询参数或 fragment。"
        }
        return URI("http", null, uri.host.lowercase(Locale.ROOT), uri.port, null, null, null).toASCIIString()
    }
}
