package com.jdcr.jdcrwebsocket

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class WebSocketManagerTest {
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
