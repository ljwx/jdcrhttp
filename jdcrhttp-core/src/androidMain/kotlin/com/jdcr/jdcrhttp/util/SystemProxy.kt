package com.jdcr.jdcrhttp.util

import android.content.Context
import android.net.ConnectivityManager
import io.ktor.client.engine.ProxyBuilder
import io.ktor.client.engine.ProxyConfig
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol

fun JdcrHttpUtils.getSystemProxy(context: Context): ProxyConfig? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    manager?.defaultProxy?.let { proxyInfo ->
        val hostProxy = proxyInfo.host
        val portProxy = proxyInfo.port
        if (!hostProxy.isNullOrBlank() && portProxy > 0) {
            val proxyUrl = URLBuilder().apply {
                protocol = URLProtocol.HTTP
                host = proxyInfo.host
                port = proxyInfo.port
            }.build()
            return ProxyBuilder.http(proxyUrl)
        }
    }
    return null
}
