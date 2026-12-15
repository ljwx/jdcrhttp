package com.jdcr.jdcrhttp.response

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JdcrSseLineParserTest {

    @Test
    fun parsesEventFieldsAndJoinsMultipleDataLines() {
        val parser = JdcrSseLineParser()

        assertNull(parser.accept(": keep-alive"))
        assertNull(parser.accept("id: event-7"))
        assertNull(parser.accept("event: message"))
        assertNull(parser.accept("data: first"))
        assertNull(parser.accept("data: second"))
        assertNull(parser.accept("retry: 1500"))

        val event = parser.accept("")

        requireNotNull(event)
        assertEquals("event-7", event.id)
        assertEquals("message", event.event)
        assertEquals("first\nsecond", event.data)
        assertEquals(1500L, event.retry)
    }

    @Test
    fun supportsFieldsWithoutColonAndRemovesOneOptionalSpace() {
        val parser = JdcrSseLineParser()

        parser.accept("event")
        parser.accept("data:  value")
        val event = parser.accept("")

        requireNotNull(event)
        assertEquals("", event.event)
        assertEquals(" value", event.data)
    }

    @Test
    fun finishFlushesAnIncompleteEventAndThenReturnsNull() {
        val parser = JdcrSseLineParser()

        parser.accept("data: final")

        val event = parser.finish()

        requireNotNull(event)
        assertEquals("final", event.data)
        assertNull(parser.finish())
    }

    @Test
    fun blankLinesWithoutEventDataAreIgnored() {
        val parser = JdcrSseLineParser()

        assertNull(parser.accept(""))
        assertNull(parser.accept(": comment"))
        assertNull(parser.accept(""))
    }

    @Test(expected = JdcrSseTooLargeException::class)
    fun eventDataLimitIsEnforced() {
        JdcrSseLineParser(maxEventChars = 5).accept("data: 12345")
    }

    @Test(expected = IllegalArgumentException::class)
    fun eventLimitMustBePositive() {
        JdcrSseLineParser(maxEventChars = 0)
    }
}
