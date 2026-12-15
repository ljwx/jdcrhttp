package com.jdcr.jdcrwebsocket.client

import com.jdcr.jdcrhttp.client.JdcrEngineConfig
import com.jdcr.jdcrhttp.client.platformHttpClient
import com.jdcr.jdcrhttp.config.JdcrHttpConfig
import com.jdcr.jdcrhttp.config.JdcrHttpConfigTimeout
import com.jdcr.jdcrhttp.util.JdcrHttpLog
import com.jdcr.jdcrhttp.util.JdcrHttpUtils
import com.jdcr.jdcrwebsocket.config.JdcrWebSocketConfig
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.websocket.WebSockets

object JdcrWebSocketFactory {

    fun getDefaultWebSocket(
        config: JdcrWebSocketConfig = JdcrWebSocketConfig(),
        configureEngine: JdcrEngineConfig.() -> Unit = {},
        configureClient: HttpClientConfig<*>.() -> Unit = {},
    ): HttpClient {
        val engine = JdcrHttpConfig(
            proxy = config.proxy,
            trustAllCertificates = config.trustAllCertificates,
            timeout = JdcrHttpConfigTimeout(connectTimeoutMs = config.connectTimeoutMs),
        )
        return platformHttpClient(engine, configureEngine) {
            install(HttpTimeout) { connectTimeoutMillis = config.connectTimeoutMs }
            install(WebSockets) {
                pingIntervalMillis = config.ping.pingInterval // 用上配置，不再硬编码
                maxFrameSize = config.maxFrameSize
            }

            if (config.logEnable) {
                install(Logging) {
                    level = LogLevel.INFO
                    logger = object : Logger {
                        override fun log(message: String) {
                            JdcrHttpLog.i(
                                JdcrHttpUtils.sanitizeLogMessage(
                                    message,
                                    "****",
                                )
                            )
                        }
                    }
                }
            }

            configureClient() // 外层传入：在所有内置插件之后追加 Ktor 配置

        }
    }

}
