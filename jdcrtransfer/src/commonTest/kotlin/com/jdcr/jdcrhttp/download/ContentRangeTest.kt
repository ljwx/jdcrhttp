package com.jdcr.jdcrhttp.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ContentRangeTest {
    @Test
    fun contentRangeParsersAcceptValidRangesAndRejectInvalidOnes() {
        assertEquals(
            ParsedContentRange(start = 10L, endInclusive = 19L, total = 100L),
            parseContentRange("bytes 10-19/100"),
        )
        assertEquals(
            ParsedContentRange(start = 10L, endInclusive = 19L, total = null),
            parseContentRange("bytes 10-19/*"),
        )
        assertEquals(null, parseContentRange("bytes 20-19/100"))
        assertEquals(null, parseContentRange("bytes 10-100/100"))
        assertEquals(null, parseContentRange("invalid"))
        assertEquals(100L, parseUnsatisfiedContentRange("bytes */100"))
        assertEquals(null, parseUnsatisfiedContentRange("bytes 0-99/100"))
    }

    @Test
    fun onlyAsteriskCanRepresentAnUnknownTotal() {
        assertNull(parseContentRange("bytes 0-9/9223372036854775808"))
        assertNull(parseUnsatisfiedContentRange("bytes */9223372036854775808"))
        assertNull(parseUnsatisfiedContentRange("bytes */*"))
        assertEquals(0L, parseUnsatisfiedContentRange("bytes */0"))
    }

    @Test
    fun nextByteOffsetMustFitInLong() {
        assertNull(parseContentRange("bytes 0-${Long.MAX_VALUE}/*"))
        assertNull(parseContentRange("bytes 2-${Long.MAX_VALUE}/*"))
        assertNull(parseContentRange("bytes 0-9223372036854775808/*"))
        assertEquals(
            ParsedContentRange(0L, Long.MAX_VALUE - 1L, Long.MAX_VALUE),
            parseContentRange("BYTES 0-${Long.MAX_VALUE - 1}/${Long.MAX_VALUE}"),
        )
    }

    @Test
    fun partialRangeMatchesRequestedOffsetAndOptionalLength() {
        val range = ParsedContentRange(10L, 19L, null)
        assertEquals(range, checkedPartialRange("bytes 10-19/*", 10L, null))
        assertEquals(range, checkedPartialRange("bytes 10-19/*", 10L, 10L))
        assertEquals(
            ParsedContentRange(0L, Long.MAX_VALUE - 1, Long.MAX_VALUE),
            checkedPartialRange("bytes 0-${Long.MAX_VALUE - 1}/${Long.MAX_VALUE}", 0L, Long.MAX_VALUE),
        )
    }

    @Test
    fun invalidPartialHeadersFailBeforeTransfer() {
        assertFailsWith<JdcrDownloadProtocolException> { checkedPartialRange(null, 0L, null) }
        assertFailsWith<JdcrDownloadProtocolException> { checkedPartialRange("bytes 10-19/20", 9L, 10L) }
        assertFailsWith<JdcrDownloadProtocolException> { checkedPartialRange("bytes 10-19/*", 10L, 9L) }
        assertFailsWith<JdcrDownloadProtocolException> { checkedPartialRange("bytes 0-9/9223372036854775808", 0L, 10L) }
    }
}
