package com.jdcr.jdcrhttp.response

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.serialization.ContentConvertException
import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CancellationException

class JdcrResultHandlerTest {

    @Test
    fun handleRequestResultWrapsSuccess() = runBlocking {
        val result = handleRequestResult("/test") { 42 }

        assertEquals(42, result.getOrNull())
    }

    @Test
    fun handleRequestResultConvertsOrdinaryException() = runBlocking {
        val cause = IllegalArgumentException("bad request setup")

        val result = handleRequestResult<Int>("/test") {
            throw cause
        }

        assertEquals(FailureReason.UNKNOWN, result.failureOrNull()?.reason)
        assertSame(cause, result.exceptionOrNull()?.cause)
    }

    @Test
    fun handleRequestResultRethrowsCancellation() = runBlocking {
        val cancellation = CancellationException("cancelled")

        try {
            handleRequestResult<Int>("/test") {
                throw cancellation
            }
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
            return@runBlocking
        }

        error("CancellationException should be rethrown")
    }

    @Test
    fun unknownExceptionBecomesUnknownFailureAndKeepsCause() = runBlocking {
        val cause = IllegalArgumentException("bad request setup")

        val failure = getRequestFailResult("/test", cause)

        assertEquals(FailureReason.UNKNOWN, failure.reason)
        assertSame(cause, failure.exception.cause)
        assertEquals("未知异常:/test", failure.message)
    }

    @Test
    fun networkExceptionBecomesNetworkFailure() = runBlocking {
        val cause = IOException("network down")

        val failure = getRequestFailResult("/test", cause)

        assertEquals(FailureReason.NETWORK, failure.reason)
        assertSame(cause, failure.exception.cause)
    }

    @Test
    fun timeoutExceptionsBecomeTimeoutFailure() = runBlocking {
        val requestTimeout = getRequestFailResult(
            "/test",
            HttpRequestTimeoutException("request timeout", 1_000L),
        )
        val connectTimeout = getRequestFailResult(
            "/test",
            ConnectTimeoutException("connect timeout", null),
        )

        assertEquals(FailureReason.TIMEOUT, requestTimeout.reason)
        assertEquals(FailureReason.TIMEOUT, connectTimeout.reason)
    }

    @Test
    fun serializationExceptionsBecomeSerializationFailure() = runBlocking {
        val serialization = SerializationException("invalid json")
        val conversion = ContentConvertException("invalid content", serialization)

        val serializationFailure = getRequestFailResult("/test", serialization)
        val conversionFailure = getRequestFailResult("/test", conversion)

        assertEquals(FailureReason.SERIALIZATION, serializationFailure.reason)
        assertSame(serialization, serializationFailure.exception.cause)
        assertEquals(FailureReason.SERIALIZATION, conversionFailure.reason)
        assertSame(conversion, conversionFailure.exception.cause)
    }

    @Test
    fun websocketExceptionBecomesConnectionFailure() = runBlocking {
        val cause = WebSocketException("handshake failed")

        val failure = getRequestFailResult("/socket", cause)

        assertEquals(FailureReason.CONNECTION, failure.reason)
        assertSame(cause, failure.exception.cause)
    }

    @Test
    fun cancellationIsNeverConvertedToFailure() = runBlocking {
        val cancellation = CancellationException("cancelled")

        try {
            getRequestFailResult("/test", cancellation)
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
            return@runBlocking
        }

        error("CancellationException should be rethrown")
    }
}
