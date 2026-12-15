package com.jdcr.jdcrhttp.response

import com.jdcr.jdcrhttp.exception.JdcrHttpException

sealed interface JdcrHttpResult<out T> {

    data class Success<T>(val data: T) : JdcrHttpResult<T>

    data class Failure(val exception: JdcrHttpException) : JdcrHttpResult<Nothing> {
        val reason: FailureReason
            get() = exception.reason

        val code: Int?
            get() = exception.code

        val responseBody: String?
            get() = exception.responseBody

        val message: String
            get() = exception.message.orEmpty()
    }

}

enum class FailureReason {
    HTTP,
    BUSINESS,
    NETWORK,
    TIMEOUT,
    SERIALIZATION,
    CONNECTION,
    WEBSOCKET_CLOSED,
    UNKNOWN,
}

inline val JdcrHttpResult<*>.isSuccess: Boolean
    get() = this is JdcrHttpResult.Success

fun <T> JdcrHttpResult<T>.getOrNull(): T? =
    when (this) {
        is JdcrHttpResult.Success -> data
        is JdcrHttpResult.Failure -> null
    }

fun <T> JdcrHttpResult<T>.failureOrNull():
        JdcrHttpResult.Failure? =
    this as? JdcrHttpResult.Failure

fun <T> JdcrHttpResult<T>.exceptionOrNull(): JdcrHttpException? =
    (this as? JdcrHttpResult.Failure)?.exception

fun <T> JdcrHttpResult<T>.getOrDefault(default: T): T =
    when (this) {
        is JdcrHttpResult.Success -> data
        is JdcrHttpResult.Failure -> default
    }

inline fun <T> JdcrHttpResult<T>.getOrElse(
    action: (JdcrHttpResult.Failure) -> T,
): T = when (this) {
    is JdcrHttpResult.Success -> data
    is JdcrHttpResult.Failure -> action(this)
}

fun <T> JdcrHttpResult<T>.getOrThrow(): T =
    when (this) {
        is JdcrHttpResult.Success -> data
        is JdcrHttpResult.Failure -> throw exception
    }

inline fun <T, R> JdcrHttpResult<T>.map(transform: (T) -> R): JdcrHttpResult<R> =
    when (this) {
        is JdcrHttpResult.Success -> JdcrHttpResult.Success(transform(data))
        is JdcrHttpResult.Failure -> this
    }

inline fun <T> JdcrHttpResult<T>.onSuccess(action: (T) -> Unit): JdcrHttpResult<T> {
    if (this is JdcrHttpResult.Success) action(data)
    return this
}

inline fun <T> JdcrHttpResult<T>.onFailure(action: (JdcrHttpResult.Failure) -> Unit): JdcrHttpResult<T> {
    if (this is JdcrHttpResult.Failure) action(this)
    return this
}

inline fun <T, R> JdcrHttpResult<T>.fold(
    onSuccess: (T) -> R,
    onFailure: (JdcrHttpResult.Failure) -> R,
): R = when (this) {
    is JdcrHttpResult.Success -> onSuccess(data)
    is JdcrHttpResult.Failure -> onFailure(this)
}
