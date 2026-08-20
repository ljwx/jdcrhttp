package com.jdcr.jdcrwebsocket

import com.jdcr.jdcrwebsocket.data.WsEvent
import io.ktor.websocket.CloseReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WsEventTest {

    @Test
    fun textEventSimpleInfoClampsRequestedRange() {
        val event = WsEvent.Text("0123456789")

        assertEquals("0123", event.getSimpleInfo(endIndex = 4))
        assertEquals("0123456789", event.getSimpleInfo(startIndex = -10, endIndex = 100))
        assertEquals("", event.getSimpleInfo(startIndex = 100, endIndex = 200))
        assertEquals("", event.getSimpleInfo(startIndex = 8, endIndex = 3))
        assertEquals("", event.getSimpleInfo(endIndex = -1))
    }

    @Test
    fun closedEventRecognizesOnlyNormalCloseCode() {
        val normal = WsEvent.Closed(
            reason = "done",
            code = CloseReason.Codes.NORMAL.code,
        )
        val abnormal = WsEvent.Closed(
            reason = "failure",
            code = 1001,
        )

        assertTrue(normal.isNormal)
        assertFalse(abnormal.isNormal)
    }
}
