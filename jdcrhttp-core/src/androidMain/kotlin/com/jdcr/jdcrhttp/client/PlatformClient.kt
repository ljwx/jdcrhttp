package com.jdcr.jdcrhttp.client

import com.jdcr.jdcrhttp.config.JdcrHttpConfig
import com.jdcr.jdcrhttp.proxy.JdcrTrustAllManager
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.CIOEngineConfig
import io.ktor.client.engine.cio.endpoint

actual typealias JdcrEngineConfig = CIOEngineConfig

actual fun platformHttpClient(
    config: JdcrHttpConfig,
    configureEngine: JdcrEngineConfig.() -> Unit,
    configureClient: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(CIO) {
    engine {
        proxy = config.proxy
        if (config.trustAllCertificates) https { trustManager = JdcrTrustAllManager }
        maxConnectionsCount = config.engine.maxConnectionsCount
        requestTimeout = 0
        endpoint {
            connectTimeout = config.timeout.connectTimeoutMs
            socketTimeout = config.timeout.socketTimeoutMs
            connectAttempts = config.engine.retryTimes + 1
            maxConnectionsPerRoute = config.engine.maxConnectionsPerRoute
            pipelineMaxSize = config.engine.pipelineMaxSize
            keepAliveTime = config.engine.keepAliveTimeMs
            allowHalfClose = config.engine.allowHalfClose
        }
        configureEngine()
    }
    configureClient()
}
