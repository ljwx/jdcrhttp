package com.jdcr.jdcrhttp.client

import com.jdcr.jdcrhttp.config.JdcrHttpConfig
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

expect class JdcrEngineConfig

expect fun platformHttpClient(
    config: JdcrHttpConfig,
    configureEngine: JdcrEngineConfig.() -> Unit,
    configureClient: HttpClientConfig<*>.() -> Unit,
): HttpClient
