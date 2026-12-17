package com.jdcr.jdcrwebsocket

import com.jdcr.jdcrhttp.response.getOrThrow
import com.jdcr.jdcrwebsocket.client.JdcrWebSocketFactory
import com.jdcr.jdcrwebsocket.data.WsEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebSocketManagerTest {
    private fun upgrade() = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, "done")
        }
    })

    @Test fun destroyBeforeHandshakeResponseRejectsLateSession() = checkLateSession {
        connectConnection("events")
    }

    @Suppress("DEPRECATION")
    @Test fun destroyBeforeLegacyHandshakeSkipsReadyCallback() = checkLateSession {
        connect("events", onMessage = {}, onReady = { error("Unexpected session") })
    }

    private fun checkLateSession(connect: suspend JdcrWebSocketManager.() -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val manager = JdcrWebSocketManager(
                server.url("/").toString().replaceFirst("http", "ws"),
                JdcrWebSocketFactory.getDefaultWebSocket(),
            )
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    manager.destroyClient()
                    return upgrade()
                }
            }
            try {
                withTimeout(5_000) {
                    assertFailsWith<CancellationException> { manager.connect() }
                    assertEquals(1, server.requestCount)
                }
            } finally {
                manager.destroyClient()
            }
        }
    }

    @Test fun destroyClosesEventStreamEvenBeforeFirstCollection() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(upgrade())
            val manager = JdcrWebSocketManager(
                server.url("/").toString().replaceFirst("http", "ws"),
                JdcrWebSocketFactory.getDefaultWebSocket(),
            )
            withTimeout(5_000) {
                val connection = try {
                    manager.connectConnection("events").getOrThrow()
                } finally {
                    manager.destroyClient()
                }
                assertTrue(connection.events.toList().all { it.getOrThrow() is WsEvent.Open })
                assertFailsWith<CancellationException> { manager.connectConnection("events") }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun singletonCanBeReopenedAfterDestroy() {
        repeat(2) {
            val manager = JdcrWebSocketManager.initInstance("wss://socket.test/")
            try {
                assertEquals("wss://socket.test/events", manager.resolveUrl("events"))
                assertFailsWith<IllegalStateException> { JdcrWebSocketManager.initInstance("wss://other.test") }
            } finally {
                manager.destroyClient()
            }
            assertFalse(JdcrWebSocketManager.isInitialized())
        }
    }
}
