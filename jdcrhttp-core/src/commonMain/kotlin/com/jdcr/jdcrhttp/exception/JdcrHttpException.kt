package com.jdcr.jdcrhttp.exception

import com.jdcr.jdcrhttp.response.FailureReason

class JdcrHttpException(
    val reason: FailureReason,
    val code: Int? = null,
    val responseBody: String? = null,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
