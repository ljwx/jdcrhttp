package com.jdcr.jdcrhttp.response

import com.jdcr.jdcrhttp.util.JdcrHttpUtils.sanitizeLogMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class LogRedactionTest {
    @Test fun headersStayOnTheirOwnLines() {
        val input = "-> Cookie: id=secret\r\n  x-api-key: value\r\nAuthorization:\r\nNext: ok"
        assertEquals("-> Cookie: **\r\n  x-api-key: **\r\nAuthorization: **\r\nNext: ok", sanitizeLogMessage(input, "**"))
    }

    @Test fun escapedQuotesDoNotExposeSuffix() {
        val input = """{"password":"a\"b","name":"ok"}"""
        assertEquals("""{"password":"**","name":"ok"}""", sanitizeLogMessage(input, "**"))
    }

    @Test fun replacementIsLiteral() {
        assertEquals("Bearer $1", sanitizeLogMessage("Bearer abc", "$1"))
    }
}
