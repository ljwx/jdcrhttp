package com.jdcr.jdcrhttp.response

import com.jdcr.jdcrhttp.exception.JdcrHttpException
import com.jdcr.jdcrhttp.util.JdcrHttpLog
import com.jdcr.jdcrhttp.util.JdcrHttpUtils
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.RedirectResponseException
import io.ktor.client.plugins.ServerResponseException
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.network.sockets.SocketTimeoutException
import io.ktor.serialization.ContentConvertException
import io.ktor.util.network.UnresolvedAddressException
import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.serialization.SerializationException
import kotlin.coroutines.cancellation.CancellationException

@PublishedApi
internal fun String.sanitizeMessage() = JdcrHttpUtils.sanitizeLogMessage(this, "****")

suspend inline fun <reified T> handleRequestResult(
    pathOrUrl: String,
    execute: () -> T
): JdcrHttpResult<T> {
    return try {
        JdcrHttpResult.Success(execute())
    } catch (e: CancellationException) {
        JdcrHttpLog.i("协程网络请求取消:${pathOrUrl.sanitizeMessage()}")
        throw e
    } catch (e: Exception) {
        getRequestFailResult(pathOrUrl, e)
    }
}

@PublishedApi
internal suspend fun readErrorBodyOrNull(
    response: HttpResponse,
): String? {
    return try {
        response.bodyAsText()
            .takeIf { it.isNotBlank() }?.sanitizeMessage()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private fun failure(
    reason: FailureReason,
    message: String,
    cause: Throwable? = null,
    code: Int? = null,
    responseBody: String? = null,
) = JdcrHttpResult.Failure(
    JdcrHttpException(reason, code, responseBody, message, cause)
)

suspend fun getRequestFailResult(
    pathOrUrl: String,
    e: Exception
): JdcrHttpResult.Failure {
    return when (e) {

        is CancellationException -> throw e

        is ClientRequestException -> {
            // 4xx 错误（400, 401, 403, 404 等）
            // 前提：expectSuccess = true
            val responseBody = readErrorBodyOrNull(response = e.response)
            val status = e.response.status
            val message = "客户端错误:${pathOrUrl.sanitizeMessage()},$status,$responseBody"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.HTTP,
                code = status.value,
                message = responseBody ?: e.message,
                responseBody = responseBody,
                cause = e
            )
        }

        is ServerResponseException -> {
            // 5xx 错误（500, 502, 503 等）
            // 前提：expectSuccess = true
            val responseBody = readErrorBodyOrNull(response = e.response)
            val status = e.response.status
            val message = "服务端错误:${pathOrUrl.sanitizeMessage()},$status,$responseBody"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.HTTP,
                code = status.value,
                message = responseBody ?: e.message,
                responseBody = responseBody,
                cause = e
            )
        }

        is UnresolvedAddressException -> {
            // 无法访问
            val message = "接口地址异常:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.CONNECTION,
                message = message,
                cause = e
            )
        }

        is HttpRequestTimeoutException -> {
            // 请求超时
            val message = "请求超时:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.TIMEOUT,
                message = message,
                cause = e
            )
        }

        is ConnectTimeoutException -> {
            // 连接超时
            val message = "连接超时:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.TIMEOUT,
                message = message,
                cause = e
            )
        }

        is SocketTimeoutException -> {
            // Socket超时
            val message = "Socket超时:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.TIMEOUT,
                message = message,
                cause = e
            )
        }

        is IOException -> {
            // 网络异常（断网、DNS 解析失败等）
            val message = "网络异常:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.NETWORK,
                message = message,
                cause = e
            )
        }

        is SerializationException, is ContentConvertException -> {
            // JSON 解析失败
            val message = "Json解析失败:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.SERIALIZATION,
                message = message,
                cause = e
            )
        }

        is RedirectResponseException -> {
            val responseBody = readErrorBodyOrNull(response = e.response)
            val status = e.response.status
            val message = "重定向响应异常:${pathOrUrl.sanitizeMessage()},$status,$responseBody"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.HTTP,
                code = status.value,
                responseBody = responseBody,
                message = responseBody ?: e.message,
                cause = e
            )
        }

        is NoTransformationFoundException -> {
            // 可能是wss使用了https
            val message = "可能是http协议错了:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.CONNECTION,
                message = message,
                cause = e
            )
        }

        is ClosedSendChannelException,
        is ClosedReceiveChannelException -> {
            val message = "WebSocket通道已关闭:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e) //针对ws
            failure(
                reason = FailureReason.WEBSOCKET_CLOSED,
                message = message,
                cause = e
            )
        }

        is WebSocketException -> {
            // WebSocket 独有的异常（比如握手失败 400/401/403 等）
            val message = "WebSocket异常:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.CONNECTION,
                message = message,
                cause = e
            )
        }

        else -> {
            // 兜底捕获
            val message = "未知异常:${pathOrUrl.sanitizeMessage()}"
            JdcrHttpLog.w(message, e)
            failure(
                reason = FailureReason.UNKNOWN,
                message = message,
                cause = e
            )
        }

    }
}