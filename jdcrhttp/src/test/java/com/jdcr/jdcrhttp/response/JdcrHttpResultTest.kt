package com.jdcr.jdcrhttp.response

import com.jdcr.jdcrhttp.exception.JdcrHttpException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JdcrHttpResultTest {

    @Test
    fun successAccessorsAndCallbacksUseData() {
        val result: JdcrHttpResult<Int> = JdcrHttpResult.Success(7)
        var successValue: Int? = null
        var failureCalled = false

        assertTrue(result.isSuccess)
        assertEquals(7, result.getOrNull())
        assertEquals(7, result.getOrDefault(0))
        assertNull(result.failureOrNull())
        assertNull(result.exceptionOrNull())
        assertEquals(7, result.getOrElse { error("failure callback should not run") })
        assertEquals("success:7", result.fold(
            onSuccess = { "success:$it" },
            onFailure = { "failure" },
        ))

        assertSame(result, result
            .onSuccess { successValue = it }
            .onFailure { failureCalled = true })
        assertEquals(7, successValue)
        assertFalse(failureCalled)
    }

    @Test
    fun failureExposesOneExceptionAndPreservesItAcrossOperations() {
        val cause = IllegalStateException("socket closed")
        val exception = JdcrHttpException(
            reason = FailureReason.NETWORK,
            code = null,
            responseBody = null,
            message = "network error",
            cause = cause,
        )
        val result: JdcrHttpResult<Int> = JdcrHttpResult.Failure(exception)
        var failureValue: JdcrHttpResult.Failure? = null

        assertFalse(result.isSuccess)
        assertNull(result.getOrNull())
        assertEquals(0, result.getOrDefault(0))
        assertSame(exception, result.exceptionOrNull())
        assertSame(exception, result.failureOrNull()?.exception)
        assertEquals(FailureReason.NETWORK, result.failureOrNull()?.reason)
        assertEquals("network error", result.failureOrNull()?.message)
        assertEquals("fallback", result.getOrElse { "fallback" })
        assertEquals("failure:NETWORK", result.fold(
            onSuccess = { "success" },
            onFailure = { "failure:${it.reason}" },
        ))

        val mapped = result.map { it.toString() }
        assertSame(result, mapped)
        assertSame(result, result
            .onSuccess { error("success callback should not run") }
            .onFailure { failureValue = it })
        assertSame(result, failureValue)
    }

    @Test
    fun getOrThrowThrowsTheFailureExceptionItself() {
        val exception = JdcrHttpException(
            reason = FailureReason.HTTP,
            code = 503,
            message = "server unavailable",
        )
        val result: JdcrHttpResult<Unit> = JdcrHttpResult.Failure(exception)

        try {
            result.getOrThrow()
        } catch (actual: JdcrHttpException) {
            assertSame(exception, actual)
            assertEquals(FailureReason.HTTP, actual.reason)
            assertEquals(503, actual.code)
            return
        }

        error("getOrThrow should throw the failure exception")
    }
}
