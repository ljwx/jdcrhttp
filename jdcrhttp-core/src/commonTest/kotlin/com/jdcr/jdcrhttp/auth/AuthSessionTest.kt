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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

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
    fun cancellingFirstReaderDoesNotCancelSharedRefresh() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val auth = JdcrAuthSession(host, JdcrTokens("old")) {
            calls++
            started.complete(Unit)
            release.await()
            JdcrTokens("new")
        }
        val engine = MockEngine { respond("", HttpStatusCode.Unauthorized) }
        HttpClient(engine) { install(jdcrAuth(JdcrHttpConfigAuth(session = auth))) }.use { client ->
            val sent = requireNotNull(auth.login.value)
            val reader = async { client.get(host) }
            started.await()
            val follower = async(start = CoroutineStart.UNDISPATCHED) { auth.renew(sent) }
            reader.cancelAndJoin()
            release.complete(Unit)
            assertEquals("new", follower.await()?.accessToken)
            assertEquals("new", auth.login.value?.tokens?.accessToken)
            assertEquals(1, calls)
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test
    fun onlyLastClientClosingStopsSharedRefreshAndLoginCanBeReused() = runTest {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val auth = JdcrAuthSession(host, JdcrTokens("old")) {
            if (started.complete(Unit)) {
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
            JdcrTokens("new")
        }
        fun open() = HttpClient(MockEngine { respond("", HttpStatusCode.Unauthorized) }) {
            install(jdcrAuth(JdcrHttpConfigAuth(session = auth)))
        }
        val sent = requireNotNull(auth.login.value)
        open().use { first ->
            open().use { second ->
                val reader = async { first.get(host) }
                started.await()
                first.close()
                assertTrue(!stopped.isCompleted)
                assertEquals(sent, auth.login.value)
                second.close()
                reader.join()
                assertTrue(stopped.isCompleted)
            }
        }
        open().use { assertEquals("new", auth.renew(sent)?.accessToken) }
    }

    @Test
    fun reopeningClientDoesNotJoinCancelledRefreshDuringCleanup() = runTest {
        val started = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val auth = JdcrAuthSession(host, JdcrTokens("old")) {
            if (started.complete(Unit)) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleaning.complete(Unit)
                        finish.await()
                    }
                }
            }
            JdcrTokens("new")
        }
        val sent = requireNotNull(auth.login.value)
        auth.attachClient()
        val old = async { auth.renew(sent) }
        started.await()
        auth.detachClient()
        cleaning.await()
        auth.attachClient()
        try {
            assertEquals("new", auth.renew(sent)?.accessToken)
            finish.complete(Unit)
            old.join()
            assertTrue(old.isCancelled)
            assertEquals("new", auth.login.value?.tokens?.accessToken)
        } finally {
            finish.complete(Unit)
            auth.detachClient()
        }
    }

    @Test
    fun switchingLoginStopsOldRefreshAndPreservesOriginal401() = runTest {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val auth = JdcrAuthSession(host, JdcrTokens("old")) {
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }
        val engine = MockEngine { respond("", HttpStatusCode.Unauthorized) }
        HttpClient(engine) { install(jdcrAuth(JdcrHttpConfigAuth(session = auth))) }.use { client ->
            val reader = async { client.get(host).status }
            started.await()
            auth.signIn(JdcrTokens("next"))
            assertEquals(HttpStatusCode.Unauthorized, reader.await())
            assertTrue(stopped.isCompleted)
            assertEquals("next", auth.login.value?.tokens?.accessToken)
            assertEquals(1, engine.requestHistory.size)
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
        auth.attachClient()
        try {
            val requests = List(3) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { auth.renew(sent) }.exceptionOrNull()
                }
            }
            release.complete(Unit)
            assertTrue(requests.awaitAll().all { it is kotlinx.io.IOException })
            assertEquals(1, attempts)
            assertEquals(sent, auth.login.value)
            assertEquals("recovered", auth.renew(sent)?.accessToken)
            assertEquals(2, attempts)
        } finally {
            auth.detachClient()
        }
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
