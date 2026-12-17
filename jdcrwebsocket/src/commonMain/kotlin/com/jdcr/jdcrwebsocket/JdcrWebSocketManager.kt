package com.jdcr.jdcrwebsocket

import com.jdcr.jdcrhttp.IJdcrHttpManager
import com.jdcr.jdcrhttp.exception.JdcrHttpException
import com.jdcr.jdcrhttp.response.FailureReason
import com.jdcr.jdcrhttp.response.JdcrHttpResult
import com.jdcr.jdcrhttp.response.getRequestFailResult
import com.jdcr.jdcrhttp.response.handleRequestResult
import com.jdcr.jdcrhttp.util.JdcrHttpLog
import com.jdcr.jdcrwebsocket.client.JdcrWebSocketFactory
import com.jdcr.jdcrwebsocket.config.JdcrWebSocketConfig
import com.jdcr.jdcrwebsocket.data.JdcrWsConnection
import com.jdcr.jdcrwebsocket.data.WsEvent
import com.jdcr.jdcrwebsocket.data.WsMessage
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

fun WebSocketSession.incomingText(): Flow<String> = flow {
    val channel: ReceiveChannel<Frame> = incoming
    for (frame in channel) {
        when (frame) {
            is Frame.Text -> emit(frame.readText())
            is Frame.Close -> break
            else -> Unit
        }
    }
}

class JdcrWebSocketManager(
    override val baseUrl: String,
    private val client: HttpClient
) : IJdcrHttpManager {

    companion object {
        private val lock = SynchronizedObject()
        @Volatile
        private var manager: JdcrWebSocketManager? = null
        fun initInstance(
            baseUrl: String,
            client: HttpClient? = null,
            config: JdcrWebSocketConfig = JdcrWebSocketConfig(),
        ): JdcrWebSocketManager = synchronized(lock) {
            check(manager == null) { "JdcrWebSocketManager 已初始化，如需切换请先 destroyClient" }
            JdcrWebSocketManager(baseUrl, client ?: JdcrWebSocketFactory.getDefaultWebSocket(config))
                .also { manager = it }
        }

        fun isInitialized(): Boolean {
            return manager != null
        }

        fun instance(): JdcrWebSocketManager {
            return requireNotNull(manager) {
                "请先初始化,JdcrWebsocketManager.initInstance()"
            }
        }
    }

    @PublishedApi
    internal val wsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sessions =
        mutableMapOf<String, MutableSet<DefaultClientWebSocketSession>>()

    private val connections = mutableMapOf<String, MutableSet<JdcrWsConnection>>()
    private val connectionLock = SynchronizedObject()

    @Deprecated("Use connectConnection instead")
    suspend fun connect(
        pathOrUrl: String,
        request: HttpRequestBuilder.() -> Unit = {},
        onMessage: (WsMessage) -> Unit,
        onReady: suspend DefaultClientWebSocketSession.() -> Unit,
    ): JdcrHttpResult<Any> {
        wsScope.ensureActive()
        val url = resolveUrl(pathOrUrl)
        var session: DefaultClientWebSocketSession? = null
        try {
            session = client.webSocketSession(urlString = url, block = request)
            synchronized(connectionLock) {
                wsScope.ensureActive()
                sessions.getOrPut(url) { mutableSetOf() }.add(session)
            }
            try {
                coroutineScope {
                    launch {
                        for (frame in session.incoming) {
                            when (frame) {
                                is Frame.Ping -> JdcrHttpLog.i("🏓 收到 Ping")
                                is Frame.Pong -> JdcrHttpLog.i("🏓 收到 Pong")
                                is Frame.Close -> JdcrHttpLog.w("收到关闭帧:${frame.readReason()?.message ?: "未知原因"}")
                                is Frame.Text -> onMessage(WsMessage.Text(frame.readText()))
                                is Frame.Binary -> onMessage(WsMessage.Binary(frame.readBytes()))
                                else -> Unit
                            }
                        }
                    }
                    launch {
                        session.onReady()
                    }
                }

            } finally {
                synchronized(connectionLock) {
                    sessions[url]?.let { if (it.remove(session) && it.isEmpty()) sessions.remove(url) }
                }
                runCatching { session.close() }
            }
            return JdcrHttpResult.Success(Unit)
        } catch (e: CancellationException) {
            session?.cancel()
            throw e
        } catch (e: Exception) {
            session?.close()
            return getRequestFailResult(pathOrUrl, e)
        }
    }

    private fun removeConnection(url: String, connection: JdcrWsConnection) {
        synchronized(connectionLock) {
            connections[url]?.let { if (it.remove(connection) && it.isEmpty()) connections.remove(url) }
        }
    }

    suspend fun connectConnection(
        pathOrUrl: String,
        request: HttpRequestBuilder.() -> Unit = {},
    ): JdcrHttpResult<JdcrWsConnection> = handleRequestResult(pathOrUrl) {
        wsScope.ensureActive()
        val url = resolveUrl(pathOrUrl)
        val session = client.webSocketSession(urlString = url, block = request)
        val events = Channel<JdcrHttpResult<WsEvent>>(Channel.BUFFERED)
        val readJob = wsScope.launch(start = CoroutineStart.LAZY) {
            try {
                events.send(JdcrHttpResult.Success(WsEvent.Open))

                for (frame in session.incoming) {
                    when (frame) {
                        is Frame.Text -> {
                            events.send(JdcrHttpResult.Success(WsEvent.Text(frame.readText())))
                        }

                        is Frame.Binary -> {
                            events.send(JdcrHttpResult.Success(WsEvent.Binary(frame.readBytes())))
                        }

                        else -> Unit
                    }
                }

                val closeReason = session.closeReason.await()
                val closedEvent = WsEvent.Closed(
                    reason = closeReason?.message,
                    code = closeReason?.code,
                )
                if (closedEvent.isNormal) {
                    JdcrHttpLog.i(
                        "WebSocket正常关闭: code=${closedEvent.code}, reason=${closedEvent.reason}"
                    )
                } else {
                    JdcrHttpLog.w(
                        "WebSocket异常关闭: code=${closedEvent.code}, reason=${closedEvent.reason}"
                    )
                }
                events.send(JdcrHttpResult.Success(closedEvent))
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                events.close(e)
            } catch (e: Exception) {
                events.close(e)
            }
        }

        val connection = JdcrWsConnection(
            pathOrUrl = pathOrUrl,
            events = events.receiveAsFlow()
                .catch { cause ->
                    when (cause) {
                        is CancellationException -> {
                            currentCoroutineContext().ensureActive()
                            emit(
                                JdcrHttpResult.Failure(
                                    JdcrHttpException(
                                        FailureReason.WEBSOCKET_CLOSED,
                                        message = "WebSocket连接已关闭",
                                        cause = cause
                                    )
                                )
                            )
                        }

                        is Exception -> {
                            emit(getRequestFailResult(pathOrUrl = pathOrUrl, e = cause))
                        }

                        else -> throw cause
                    }
                }
                .onCompletion {
                    readJob.cancel()
                },
            session = session,
            readJob = readJob,
            onClose = { conn ->
                removeConnection(url, conn)
            },
        )
        synchronized(connectionLock) {
            if (wsScope.isActive) connections.getOrPut(url) { mutableSetOf() }.add(connection)
        }
        // 销毁可能发生在握手期间或读任务首次调度前，此时协程体的 finally 不会执行。
        readJob.invokeOnCompletion {
            events.close()
            session.cancel()
            removeConnection(url, connection)
        }
        wsScope.ensureActive()
        readJob.start()
        connection
    }

    suspend fun disconnect(pathOrUrl: String) {
        val url = resolveUrl(pathOrUrl)
        val snapshot = synchronized(connectionLock) {
            connections[url]?.toList().orEmpty()
        }
        snapshot.forEach { connection ->
            connection.close("手动断开连接")
        }
        //@Deprecated
        synchronized(connectionLock) { sessions.remove(url) }
            ?.forEach {
                runCatching {
                    it.close(
                        CloseReason(
                            CloseReason.Codes.NORMAL,
                            "手动断开连接"
                        )
                    )
                }
            }
    }

    suspend fun disconnectAllAwait() {
        val snapshot = synchronized(connectionLock) {
            connections.values.flatMap { it.toList() }
        }
        snapshot.forEach { connection ->
            connection.close("手动断开全部连接")
        }
        //@Deprecated
        cancelLegacySessions()
    }

    private fun cancelLegacySessions() {
        val snapshot = synchronized(connectionLock) {
            sessions.values.flatten().also { sessions.clear() }
        }
        snapshot.forEach { it.cancel() }
    }

    fun disconnectAll() {
        wsScope.launch {
            disconnectAllAwait()
        }
    }

    override fun destroyClient() {
        JdcrHttpLog.w("触发ws,destroyClient")
        wsScope.cancel()
        synchronized(connectionLock) {
            connections.clear()
        }
        cancelLegacySessions()
        client.close()
        synchronized(lock) {
            if (manager === this) manager = null
        }
    }

}
