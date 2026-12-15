package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.client.JdcrHttpClientFactory
import com.jdcr.jdcrhttp.client.JdcrHttpLogLevel
import com.jdcr.jdcrhttp.client.logSwitchKey
import com.jdcr.jdcrhttp.request.JdcrRequestBuilder
import com.jdcr.jdcrhttp.request.applyJdcrRequest
import com.jdcr.jdcrhttp.response.JdcrHttpResult
import com.jdcr.jdcrhttp.response.JdcrSSEEvent
import com.jdcr.jdcrhttp.response.JdcrSseConnection
import com.jdcr.jdcrhttp.response.asSseEventsResult
import com.jdcr.jdcrhttp.response.getRequestFailResult
import com.jdcr.jdcrhttp.response.handleRequestResult
import com.jdcr.jdcrhttp.response.readSseLine
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.auth.authProvider
import io.ktor.client.plugins.auth.providers.BearerAuthProvider
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.put
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpStatement
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

open class JdcrHttpSession(
    val client: HttpClient = JdcrHttpClientFactory.getDefaultHttp(),
    override val baseUrl: String = "",
) : IJdcrHttpManager, AutoCloseable {
    @PublishedApi
    internal val sseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun clearBearerTokenCache() {
        client.authProvider<BearerAuthProvider>()?.clearToken()
    }

    suspend inline fun <reified T> get(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<T> = handleRequestResult<T>(pathOrUrl) {
        client.get {
            url(resolveUrl(pathOrUrl))
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.body()
    }

    @PublishedApi
    internal fun HttpRequestBuilder.sseRequestConfig(pathOrUrl: String) {
        timeout {
            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        }
        url(resolveUrl(pathOrUrl))
        header(HttpHeaders.Accept, "text/event-stream")
        header(HttpHeaders.CacheControl, "no-cache")
        header(HttpHeaders.AcceptEncoding, "identity")
    }

    @PublishedApi
    internal suspend inline fun sseResponseHandler(
        response: HttpResponse,
        onLine: suspend (String) -> Unit,
        onClosed: suspend () -> Unit
    ) {
        val channel = response.bodyAsChannel()
        while (!channel.isClosedForRead) {
            val line = channel.readSseLine() ?: break
            onLine(line)
        }
        onClosed()
    }

    suspend inline fun getSSE(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
        crossinline onLine: suspend (String) -> Unit,
        crossinline onClosed: suspend () -> Unit,
    ): JdcrHttpResult<Unit> = handleRequestResult(pathOrUrl) {
        client.prepareGet {
            sseRequestConfig(pathOrUrl)
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.execute { response ->
            sseResponseHandler(response, onLine, onClosed)
        }
    }

    suspend inline fun <reified T> post(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<T> = handleRequestResult<T>(pathOrUrl) {
        client.post {
            url(resolveUrl(pathOrUrl))
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.body()
    }

    suspend inline fun postSSE(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
        crossinline onLine: suspend (String) -> Unit,
        crossinline onClosed: suspend () -> Unit,
    ): JdcrHttpResult<Unit> = handleRequestResult(pathOrUrl) {
        client.preparePost {
            sseRequestConfig(pathOrUrl)
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.execute { response ->
            sseResponseHandler(response, onLine, onClosed)
        }
    }

    suspend inline fun <reified T> put(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<T> = handleRequestResult<T>(pathOrUrl) {
        client.put {
            url(resolveUrl(pathOrUrl))
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.body()
    }

    suspend inline fun <reified T> patch(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<T> = handleRequestResult<T>(pathOrUrl) {
        client.patch {
            url(resolveUrl(pathOrUrl))
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.body()
    }

    suspend inline fun <reified T> delete(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<T> = handleRequestResult<T>(pathOrUrl) {
        client.delete {
            url(resolveUrl(pathOrUrl))
            val options = JdcrRequestBuilder()
                .apply(block)
                .build()
            applyJdcrRequest(options)
        }.body()
    }

    fun changeLogLevel(level: JdcrHttpLogLevel) {
        val log = requireNotNull(client.attributes.getOrNull(logSwitchKey)) { "仅支持工厂创建的客户端" }
        require(level == JdcrHttpLogLevel.NONE || level == log.level) { "更换 Ktor 日志级别需新建客户端" }
        log.enabled = level != JdcrHttpLogLevel.NONE
    }

    @PublishedApi
    internal suspend fun openSSEConnection(
        pathOrUrl: String,
        createStatement: suspend () -> HttpStatement,
    ): JdcrHttpResult<JdcrSseConnection> =
        handleRequestResult(pathOrUrl) {

            val events = Channel<JdcrHttpResult<JdcrSSEEvent>>(Channel.BUFFERED)
            val connected = CompletableDeferred<Unit>()

            val readJob = sseScope.launch {
                try {
                    createStatement().execute { response ->
                        connected.complete(Unit)
                        response.bodyAsChannel()
                            .asSseEventsResult(pathOrUrl)
                            .collect { events.send(it) }
                    }
                    events.close()
                } catch (e: CancellationException) {
                    connected.completeExceptionally(e)
                    events.close(e)
                    throw e
                } catch (e: Exception) {
                    if (!connected.isCompleted) {
                        connected.completeExceptionally(e)
                        events.close(e)
                        return@launch
                    }
                    events.send(getRequestFailResult(pathOrUrl, e))
                    events.close()
                }
            }
            readJob.invokeOnCompletion { cause ->
                if (!connected.isCompleted) {
                    val connectionFailure = cause ?: IllegalStateException(
                        "SSE readJob在连接建立前结束"
                    )
                    connected.completeExceptionally(connectionFailure)
                }

                // launch 在执行代码块之前就被取消时，原来的 catch/finally 不一定执行
                if (cause != null) {
                    events.close(cause)
                }
            }

            val connection = JdcrSseConnection(
                pathOrUrl,
                events.receiveAsFlow().onCompletion {
                    readJob.cancel()
                },
                readJob
            )

            try {
                connected.await()
            } catch (e: Exception) {
                readJob.cancel()
                throw e
            }

            connection
        }

    suspend inline fun getSSEConnection(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<JdcrSseConnection> =
        openSSEConnection(pathOrUrl) {
            client.prepareGet {
                sseRequestConfig(pathOrUrl)
                val options = JdcrRequestBuilder()
                    .apply(block)
                    .build()
                applyJdcrRequest(options)
            }
        }

    suspend inline fun postSSEConnection(
        pathOrUrl: String,
        crossinline block: JdcrRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<JdcrSseConnection> =
        openSSEConnection(pathOrUrl) {
            client.preparePost {
                sseRequestConfig(pathOrUrl)
                val options = JdcrRequestBuilder()
                    .apply(block)
                    .build()
                applyJdcrRequest(options)
            }
        }

    final override fun close() = destroyClient()

    override fun destroyClient() {
        sseScope.cancel()
        client.close()
    }
}
