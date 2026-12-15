package com.jdcr.jdcrhttp.client

import com.jdcr.jdcrhttp.config.JdcrHttpConfig
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig

actual typealias JdcrEngineConfig = DarwinClientEngineConfig

actual fun platformHttpClient(
    config: JdcrHttpConfig,
    configureEngine: JdcrEngineConfig.() -> Unit,
    configureClient: HttpClientConfig<*>.() -> Unit,
): HttpClient {
    require(!config.trustAllCertificates) { "Darwin 使用系统证书校验" }
    return HttpClient(Darwin) {
        engine {
            proxy = config.proxy
            configureEngine()
        }
        configureClient()
    }
}
