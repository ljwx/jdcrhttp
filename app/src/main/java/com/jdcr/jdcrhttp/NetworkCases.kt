package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.auth.*
import com.jdcr.jdcrhttp.client.JdcrHttpClientFactory
import com.jdcr.jdcrhttp.client.JdcrHttpLogLevel
import com.jdcr.jdcrhttp.config.*
import com.jdcr.jdcrhttp.download.*
import com.jdcr.jdcrhttp.response.*
import com.jdcr.jdcrhttp.upload.*
import com.jdcr.jdcrwebsocket.JdcrWebSocketManager
import com.jdcr.jdcrwebsocket.client.JdcrWebSocketFactory
import com.jdcr.jdcrwebsocket.data.WsEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.*
import okio.Buffer
import okio.ByteString
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val bytes = ByteArray(128 * 1024) { it.toByte() }
private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

private class Fixture(val server: MockWebServer, val file: File) {
    val url = "http://127.0.0.1:${server.port}"
    val refreshes = AtomicInteger()
    val auth = JdcrAuthSession(url, JdcrTokens("old")) {
        refreshes.incrementAndGet()
        delay(50)
        JdcrTokens("new")
    }
    val http = JdcrHttpManager(
        JdcrHttpClientFactory.getDefaultHttp(JdcrHttpConfig(
            auth = JdcrHttpConfigAuth(session = auth),
            log = JdcrHttpConfigLog(JdcrHttpLogLevel.NONE),
            timeout = JdcrHttpConfigTimeout(requestTimeoutMs = 4000, socketTimeoutMs = 4000)
        )), url
    )
    fun respond(text: String, code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(text))
    fun received() = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)) { "未收到请求" }
    fun fileResponse() = MockResponse().setBody(Buffer().write(bytes)).setHeader("ETag", "\"demo\"")
}

internal fun networkCases(cache: File): List<DemoCase> {
    fun scenario(group: String, name: String, expected: String, run: suspend Fixture.() -> String) =
        DemoCase(group, name, expected) {
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                val file = File.createTempFile("http-test", ".bin", cache)
                file.delete()
                val fixture = Fixture(server, file)
                try {
                    fixture.http.use { fixture.run() }
                } finally {
                    listOf("", ".jdcr.part", ".jdcr.part.meta").forEach { File(file.path + it).delete() }
                }
            }
        }

    return listOf(
        scenario("请求与响应", "五种请求", "逐项核对查询参数、请求头、方法和三种请求体") {
            repeat(5) { respond("ok") }
            check(http.get<String>("echo") {
                parameter("p", 3)
                header("X-Flag", "one")
                appendHeader("X-Flag", "two")
                header("X-Drop", "unused")
                removeHeader("X-Drop")
                timeout(requestTimeoutMillis = 3000)
            }.getOrThrow() == "ok")
            val get = received()
            check(get.path == "/echo?p=3" && get.method == "GET" && get.getHeader("X-Drop") == null)
            check(get.headers.values("X-Flag").joinToString().contains("two"))
            http.post<String>("echo") { jsonBody("""{"id":1}""") }.getOrThrow()
            http.put<String>("echo") { byteArrayBody("put".toByteArray()) }.getOrThrow()
            http.patch<String>("echo") { textBody("patch") }.getOrThrow()
            http.delete<String>("echo") { emptyBody() }.getOrThrow()
            val seen = List(4) { received().let { it.method to it.body.readUtf8() } }
            check(seen == listOf("POST" to """{"id":1}""", "PUT" to "put", "PATCH" to "patch", "DELETE" to "")) { seen.toString() }
            "GET、POST、PUT、PATCH、DELETE 均已核对"
        },
        scenario("请求与响应", "错误映射", "服务返回 404 和 503，错误码保留且没有自动重复发送") {
            for (code in listOf(404, 503)) {
                respond("expected", code)
                val result = http.get<String>("missing")
                check(result.failureOrNull()?.code == code && result.exceptionOrNull() != null)
                check(result.getOrDefault("fallback") == "fallback")
            }
            check(server.requestCount == 2)
            "2 次请求，分别匹配 404 和 503"
        },
        scenario("登录态", "请求认证模式", "核对默认、排除、手写、退出和重新登录后的请求头") {
            repeat(5) { respond("ok") }
            http.get<String>("me").getOrThrow()
            http.get<String>("public") { excludeAuth() }.getOrThrow()
            http.get<String>("manual") { manualAuth(); header("Authorization", "custom") }.getOrThrow()
            auth.signOut()
            http.get<String>("me").getOrThrow()
            auth.signIn(JdcrTokens("second"))
            http.get<String>("me") { requireAuth() }.getOrThrow()
            check(List(5) { received().getHeader("Authorization") } == listOf("Bearer old", null, "custom", null, "Bearer second"))
            "5 种认证状态，未显示凭据"
        },
        scenario("登录态", "并发 401", "三个读请求同时过期，只刷新一次并分别重试") {
            val allOld = java.util.concurrent.CountDownLatch(3)
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.getHeader("Authorization") == "Bearer new") return MockResponse().setBody("ok")
                    allOld.countDown()
                    allOld.await(2, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(401)
                }
            }
            coroutineScope { List(3) { async { http.get<String>("me").getOrThrow() } }.awaitAll() }
            check(refreshes.get() == 1 && server.requestCount == 6)
            "3 次初始请求，1 次刷新，3 次重试"
        },
        scenario("文件传输", "下载与校验", "比对本地字节与 SHA-256，第二次复用文件") {
            server.enqueue(fileResponse())
            val request = JdcrDownloadRequest("file", file, expectedSha256 = sha(bytes))
            val events = http.downloadFile(request)
            check(server.requestCount == 0)
            val result = events.toList()
            check(result.last() is JdcrDownloadState.Completed && bytes.contentEquals(file.readBytes())) { result.last().toString() }
            check((http.downloadFile(request).last() as JdcrDownloadState.Completed).fromExistingFile)
            check(server.requestCount == 1)
            "${file.length()} 字节 · ${result.size} 个事件 · 1 次请求"
        },
        scenario("文件传输", "中断与续传", "在传输中途取消，核对 Range、If-Range 和最终文件") {
            server.enqueue(fileResponse().throttleBody(8192, 80, TimeUnit.MILLISECONDS))
            val request = JdcrDownloadRequest("file", file, expectedSha256 = sha(bytes), progressIntervalMillis = 1)
            http.downloadFile(request).first { it is JdcrDownloadState.Progress }
            received()
            val offset = File(file.path + ".jdcr.part").length().toInt()
            check(offset in 1 until bytes.size) { "未留下可续传分片，当前 $offset 字节" }
            server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"demo\"")
                .setHeader("Content-Range", "bytes $offset-${bytes.lastIndex}/${bytes.size}")
                .setBody(Buffer().write(bytes, offset, bytes.size - offset)))
            check(http.downloadFile(request).last() is JdcrDownloadState.Completed)
            val resume = received()
            check(resume.getHeader("Range") == "bytes=$offset-" && resume.getHeader("If-Range") == "\"demo\"")
            check(bytes.contentEquals(file.readBytes()))
            "从 $offset 字节恢复，SHA-256 一致"
        },
        scenario("文件传输", "上传与混合队列", "同一并发槽执行下载、二进制上传和表单上传，服务端校验内容") {
            server.enqueue(fileResponse())
            respond("binary")
            respond("form")
            coroutineScope {
                JdcrTransferQueue(http.transfers, this, 1).use { queue ->
                    val a = queue.enqueueDownload(JdcrDownloadRequest("file", file))
                    val b = queue.enqueueUpload<String>(JdcrUploadRequest.binary("put", file))
                    val c = queue.enqueueUpload<String>(JdcrUploadRequest.multipart("form", file, fields = mapOf("title" to "test")))
                    check(a.await() is TransferStatus.Completed)
                    check(b.await() is TransferStatus.Completed && c.await() is TransferStatus.Completed)
                }
            }
            check(received().method == "GET")
            check(received().body.readByteArray().contentEquals(bytes))
            val form = received().body
            check(form.indexOf(ByteString.of(*bytes)) >= 0 && "test" in form.readUtf8())
            "下载 → PUT → multipart · 128 KiB"
        },
        scenario("文件传输", "写操作失败", "上传遇到 401 时不自动重发") {
            file.writeBytes(bytes)
            respond("expired", 401)
            val result = http.uploadFile<String>(JdcrUploadRequest.binary("upload", file)).last()
            check(result is JdcrUploadState.Failed && result.error.code == 401 && server.requestCount == 1 && refreshes.get() == 0)
            "1 次 PUT，0 次重试"
        },
        scenario("长连接", "SSE 双向入口", "分别核对 GET、POST 事件流的多行内容和事件 ID") {
            repeat(2) { server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("id: 7\ndata: first\ndata: second\n\n")) }
            for (method in listOf("GET", "POST")) {
                val stream = (if (method == "GET") http.getSSEConnection("events") else http.postSSEConnection("events")).getOrThrow()
                try {
                    val event = stream.events.single().getOrThrow()
                    check(event.id == "7" && event.data == "first\nsecond" && received().method == method)
                } finally { stream.close() }
            }
            "GET、POST 均收到事件 7，正文两行"
        },
        scenario("长连接", "WebSocket 回声", "握手后发送文字与二进制帧，逐帧核对再关闭") {
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { webSocket.send(text) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) { webSocket.send(bytes) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            }))
            val manager = JdcrWebSocketManager(url.replaceFirst("http", "ws"), JdcrWebSocketFactory.getDefaultWebSocket())
            try {
                val conn = manager.connectConnection("echo").getOrThrow()
                try {
                    conn.configureHeartbeat(5000)
                    conn.sendText("demo").getOrThrow()
                    conn.sendBinary(byteArrayOf(1, 2)).getOrThrow()
                    val events = conn.events.take(3).map { it.getOrThrow() }.toList()
                    check(events.first() == WsEvent.Open && events[1] == WsEvent.Text("demo"))
                    check((events[2] as WsEvent.Binary).data.contentEquals(byteArrayOf(1, 2)))
                } finally { conn.close() }
            } finally { manager.destroyClient() }
            "握手成功，文本与二进制回声一致"
        }
    )
}
