package com.jdcr.jdcrhttp.auth

import com.jdcr.jdcrhttp.JdcrHttpSession
import com.jdcr.jdcrhttp.config.JdcrHttpConfigAuth
import com.jdcr.jdcrhttp.response.JdcrHttpResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class AuthSessionTest {
    private val host = "https://api.test"

    @Test
    fun concurrent401sRefreshOnceAndReplayEachReadOnce() = runTest {
        var refreshes = 0
        val auth = JdcrAuthSession(host, JdcrTokens("old")) {
            refreshes++
            JdcrTokens("new")
        }
        val bothSent = CompletableDeferred<Unit>()
        val first = CompletableDeferred<Unit>()
        val engine = MockEngine {
            if (it.headers[HttpHeaders.Authorization] == "Bearer old") {
                if (!first.complete(Unit)) bothSent.complete(Unit)
                bothSent.await()
                respond("", HttpStatusCode.Unauthorized)
            } else respondOk(it.headers[HttpHeaders.Authorization].orEmpty())
        }
        val client = HttpClient(engine) {
            expectSuccess = true
            install(jdcrAuth(JdcrHttpConfigAuth(session = auth)))
        }
        JdcrHttpSession(client, host).use { http ->
            val results = List(2) { async { http.get<String>("items") } }.awaitAll()
            assertEquals(List(2) { JdcrHttpResult.Success("Bearer new") }, results)
            assertEquals(1, refreshes)
            assertEquals(4, engine.requestHistory.size)
        }
    }

    @Test
    fun delayedRefreshCannotResurrectOrSwitchAnAccount() = runTest {
        for (switch in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val auth = JdcrAuthSession(host, JdcrTokens("first")) {
                started.complete(Unit)
                resume.await()
                JdcrTokens("late")
            }
            val engine = MockEngine { respond("", HttpStatusCode.Unauthorized) }
            HttpClient(engine) { install(jdcrAuth(JdcrHttpConfigAuth(session = auth))) }.use { client ->
                val read = async { client.get(host).status }
                started.await()
                auth.signOut()
                if (switch) auth.signIn(JdcrTokens("second"))
                resume.complete(Unit)
                assertEquals(HttpStatusCode.Unauthorized, read.await())
                assertEquals(if (switch) "second" else null, auth.login.value?.tokens?.accessToken)
                assertEquals(1, engine.requestHistory.size)
            }
        }
    }

    @Test
    fun authModesAndOriginAreIndependentOfTheGlobalFallback() = runTest {
        val auth = JdcrAuthSession(host, JdcrTokens("one"))
        val engine = MockEngine { respondOk(it.headers[HttpHeaders.Authorization] ?: "none") }
        val client = HttpClient(engine) { install(jdcrAuth(JdcrHttpConfigAuth(session = auth))) }
        JdcrHttpSession(client, host).use { http ->
            assertEquals(JdcrHttpResult.Success("Bearer one"), http.get<String>("me"))
            for (url in listOf("http://api.test", "https://api.test:8443", "https://cdn.test")) {
                assertEquals(JdcrHttpResult.Success("none"), http.get<String>(url))
            }
            assertEquals(JdcrHttpResult.Success("none"), http.get<String>("public") { excludeAuth() })
            assertEquals(JdcrHttpResult.Success("Manual"), http.get<String>("manual") {
                manualAuth()
                header(HttpHeaders.Authorization, "Manual")
            })
            auth.signOut()
            assertEquals(JdcrHttpResult.Success("none"), http.get<String>("me"))
        }
        assertTrue("sensitive" !in JdcrTokens("sensitive").toString())
    }

    @Test
    fun customHeaderDoesNotFollowCrossOriginRedirect() = runTest {
        val auth = JdcrAuthSession(host, JdcrTokens("private"))
        val engine = MockEngine {
            if (it.url.host == "api.test") respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://cdn.test/file"))
            else respondOk()
        }
        HttpClient(engine) {
            install(jdcrAuth(JdcrHttpConfigAuth(session = auth, enableDefaultPlugin = false, disableDefaultAndCustomKey = "X-Key")))
        }.use { client ->
            client.get(host)
            assertEquals("private", engine.requestHistory.first().headers["X-Key"])
            assertNull(engine.requestHistory.last().headers["X-Key"])
        }
    }

    @Test
    fun writeDoesNotRetryAndRejectedRefreshClearsLogin() = runTest {
        val auth = JdcrAuthSession(host, JdcrTokens("old")) { null }
        val engine = MockEngine { respond("", HttpStatusCode.Unauthorized) }
        HttpClient(engine) { install(jdcrAuth(JdcrHttpConfigAuth(session = auth))) }.use { client ->
            client.put(host)
            assertEquals("old", auth.login.value?.tokens?.accessToken)
            client.get(host)
            assertNull(auth.login.value)
            assertEquals(2, engine.requestHistory.size)
        }
    }

    @Test
    fun concurrentRefreshFailurePreservesCredentialsAndAllowsLaterRecovery() = runTest {
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        val auth = JdcrAuthSession(host, JdcrTokens("old")) {
            if (++attempts == 1) {
                release.await()
                throw kotlinx.io.IOException("offline")
            }
            JdcrTokens("recovered")
        }
        val sent = requireNotNull(auth.login.value)
        val requests = List(3) {
            async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                runCatching { auth.renew(sent) }.exceptionOrNull()
            }
        }
        release.complete(Unit)
        assertTrue(requests.awaitAll().all { it is kotlinx.io.IOException })
        assertEquals(1, attempts)
        assertEquals(sent, auth.login.value)
        assertEquals("recovered", auth.renew(sent)?.accessToken)
        assertEquals(2, attempts)
    }

    @Test
    fun providerReturningNullDoesNotFallBackToGlobalCredentials() = runTest {
        val engine = MockEngine { respondOk() }
        @Suppress("DEPRECATION")
        val legacy = JdcrHttpAuthUtils
        val previous = legacy.getGlobalToken()
        try {
            legacy.setGlobalToken("legacy")
            HttpClient(engine) { install(jdcrAuth(JdcrHttpConfigAuth(provider = { null }))) }
                .use { it.get(host) }
            assertNull(engine.requestHistory.single().headers[HttpHeaders.Authorization])
        } finally {
            legacy.setGlobalToken(previous)
        }
    }
}
