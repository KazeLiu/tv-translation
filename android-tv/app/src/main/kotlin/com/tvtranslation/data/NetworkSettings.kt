package com.tvtranslation.data

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URISyntaxException

@Serializable
data class NetworkSettings(
    val globalProxy: String = "",
    val githubProxy: String = "",
) {
    init {
        if (globalProxy.isNotEmpty()) {
            val uri = try {
                URI(globalProxy)
            } catch (_: URISyntaxException) {
                null
            }
            require(uri != null && uri.scheme in listOf("http", "socks5") && uri.host != null &&
                uri.port in 1..65535 && uri.userInfo == null && uri.path in listOf("", "/") &&
                uri.query == null && uri.fragment == null) {
                "总代理请填写 http://主机:端口 或 socks5://主机:端口"
            }
        }
        if (githubProxy.isNotEmpty()) {
            val prefix = githubProxy.toHttpUrlOrNull()
            require(prefix != null && prefix.isHttps && prefix.username.isEmpty() &&
                prefix.password.isEmpty() && prefix.query == null && prefix.fragment == null &&
                githubProxy.endsWith('/')) { "GitHub 加速前缀请使用以 / 结尾的 HTTPS 地址" }
        }
    }

    // Subtitle requests carry a token and must never be rewritten to a GitHub gateway.
    val transport: OkHttpClient by lazy {
        if (globalProxy.isEmpty()) http
        else http.newBuilder().proxySelector(ExternalProxy(URI(globalProxy))).build()
    }

    val content: OkHttpClient by lazy {
        if (githubProxy.isEmpty()) return@lazy transport
        transport.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val github = host == "github.com" || host.endsWith(".github.com") ||
                host == "githubusercontent.com" || host.endsWith(".githubusercontent.com")
            if (github && !request.url.toString().startsWith(githubProxy)) {
                chain.proceed(request.newBuilder().url(githubProxy + request.url).build())
            } else chain.proceed(request)
        }.build()
    }
}

private class ExternalProxy(address: URI) : ProxySelector() {
    private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val proxy = Proxy(
        if (address.scheme == "socks5") Proxy.Type.SOCKS else Proxy.Type.HTTP,
        InetSocketAddress.createUnresolved(address.host.removeSurrounding("[", "]"), address.port)
    )

    override fun select(uri: URI): List<Proxy> {
        val host = uri.host?.removeSurrounding("[", "]") ?: return listOf(Proxy.NO_PROXY)
        // Resolve only literals here. Public hostnames must reach the proxy even if local DNS fails.
        val local = when {
            host == "localhost" || host.endsWith(".local") -> true
            ':' in host || ipv4.matches(host) -> {
                val ip = InetAddress.getByName(host)
                ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress ||
                    (ip.address.size == 16 && (ip.address[0].toInt() and 0xfe) == 0xfc)
            }
            else -> false
        }
        return listOf(if (local) Proxy.NO_PROXY else proxy)
    }

    override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
}
