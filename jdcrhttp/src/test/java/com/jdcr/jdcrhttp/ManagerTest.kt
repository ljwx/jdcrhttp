package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.response.JdcrHttpResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking

class ManagerTest {
    @Test fun compatibilityEntryOwnsOnlyItsOwnSingleton() = runBlocking {
        val client = HttpClient(MockEngine { respondOk(it.url.toString()) })
        JdcrHttpManager.initInstance("https://api.test/", client).use { manager ->
            JdcrHttpManager(HttpClient(MockEngine { respondOk() }), "https://other.test").close()
            assertSame(manager, JdcrHttpManager.instance())
            assertFailsWith<IllegalStateException> { JdcrHttpManager.initInstance("https://other.test") }
            assertEquals(JdcrHttpResult.Success("https://api.test/me"), manager.get<String>("/me"))
            manager.clearBearerTokenCache()
        }
        assertFalse(JdcrHttpManager.isInitialized())
    }
}
