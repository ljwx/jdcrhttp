package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.JdcrHttpManager.Companion.manager
import com.jdcr.jdcrhttp.client.JdcrHttpClientFactory
import com.jdcr.jdcrhttp.config.JdcrHttpConfig
import io.ktor.client.HttpClient
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

class JdcrHttpManager(
    client: HttpClient,
    baseUrl: String,
) : JdcrHttpCore(client, baseUrl) {
    override fun destroyClient() {
        synchronized(lock) {
            if (manager === this) manager = null
        }
        super.destroyClient()
    }

    companion object {
        private val lock = SynchronizedObject()
        @Volatile
        private var manager: JdcrHttpManager? = null

        fun initInstance(
            baseUrl: String,
            client: HttpClient? = null,
            config: JdcrHttpConfig = JdcrHttpConfig(),
        ): JdcrHttpManager = synchronized(lock) {
            check(manager == null) { "JdcrHttpManager 已初始化，如需切换请先 destroyClient" }
            JdcrHttpManager(client ?: JdcrHttpClientFactory.getDefaultHttp(config), baseUrl)
                .also { manager = it }
        }

        fun isInitialized(): Boolean = manager != null

        fun instance(): JdcrHttpManager = requireNotNull(manager) { "请先调用 JdcrHttpManager.initInstance()" }
    }
}
