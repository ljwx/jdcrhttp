package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.auth.JdcrAuthSession
import com.jdcr.jdcrhttp.auth.JdcrTokens
import com.jdcr.jdcrhttp.client.JdcrHttpClientFactory
import com.jdcr.jdcrhttp.config.JdcrHttpConfig
import com.jdcr.jdcrhttp.config.JdcrHttpConfigAuth
import com.jdcr.jdcrhttp.config.JdcrHttpConfigRetry
import com.jdcr.jdcrhttp.download.JdcrDownloadRequest
import com.jdcr.jdcrhttp.download.JdcrDownloadState
import com.jdcr.jdcrhttp.upload.JdcrUploadRequest
import com.jdcr.jdcrhttp.upload.JdcrUploadState
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferQueueTest {
    @get:Rule val dir = TemporaryFolder()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val executor = Executors.newCachedThreadPool()
    private val origin = "http://127.0.0.1:${server.address.port}"
    private val auth = JdcrAuthSession(origin, JdcrTokens("first"))
    private val started = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val requests = CopyOnWriteArrayList<String>()
    private val bodies = CopyOnWriteArrayList<ByteArray>()
    private val config = JdcrHttpConfig(
        auth = JdcrHttpConfigAuth(session = auth),
        retry = JdcrHttpConfigRetry(maxRetries = 2, retryOn5xx = true),
    )
    private val http = JdcrHttpSession(JdcrHttpClientFactory.getDefaultHttp(config), origin)
    private val files = JdcrTransferClient(http)

    @Before fun start() {
        server.executor = executor
        server.createContext("/") { call ->
            call.use {
                val path = call.requestURI.path
                requests += path
                bodies += call.requestBody.readBytes()
                if (path == "/wait") {
                    started.complete(Unit)
                    runBlocking { release.await() }
                }
                val data = call.requestHeaders.getFirst("Authorization").orEmpty().encodeToByteArray()
                call.sendResponseHeaders(if (path == "/fail") 503 else 200, data.size.toLong())
                call.responseBody.write(data)
            }
        }
        server.start()
    }

    @After fun stop() {
        release.complete(Unit)
        http.close()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun queued(block: suspend CoroutineScope.(JdcrTransferQueue) -> Unit) = runBlocking {
        withTimeout(15_000) {
            JdcrTransferQueue(files, this, maxConcurrent = 1).use { block(it) }
        }
    }

    @Test fun failedConfigurationIsCapturedOnceWithoutNetworkOrFileChanges() = queued { queue ->
        val file = dir.newFile().apply { writeText("original") }
        val download = JdcrDownloadRequest("bad", file, overwriteExisting = true)
        val upload = JdcrUploadRequest.binary("bad", file)
        var calls = 0
        val events = files.downloadFile(download) {
            calls++
            header("", "dynamic")
        }
        assertEquals(1, calls)
        repeat(2) {
            val failure = assertIs<JdcrDownloadState.Failed>(events.single())
            assertIs<IllegalArgumentException>(failure.error.exception.cause)
        }
        assertEquals(1, calls)
        val task = queue.enqueueUpload<Unit>(upload) { error("credentials unavailable") }
        val failed = assertIs<TransferStatus.Failed<*>>(task.await())
        assertEquals(0L, assertIs<JdcrUploadState.Failed>(failed.detail).bytesUploaded)
        assertEquals("credentials unavailable", failed.error.cause?.message)
        assertEquals("original", file.readText())
        assertTrue(requests.isEmpty())
        assertIs<TransferStatus.Completed<*>>(queue.enqueueUpload<String>(upload).await())
    }

    @Test fun configurationDoesNotInterceptCancellationOrFatalErrors() = queued { queue ->
        val file = dir.newFile()
        assertFailsWith<CancellationException> {
            queue.enqueueDownload(JdcrDownloadRequest("bad", file)) { throw CancellationException("stop") }
        }
        assertFailsWith<AssertionError> {
            files.uploadFile<Unit>(JdcrUploadRequest.binary("bad", file)) { throw AssertionError("fatal") }
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun mixedTasksShareSlotsAndPreserveContent() = queued { queue ->
        val output = dir.newFile().apply { delete() }
        val input = dir.newFile().apply { writeBytes(ByteArray(180_000) { it.toByte() }) }
        val first = queue.enqueueDownload(JdcrDownloadRequest("wait", output))
        started.await()
        val binary = queue.enqueueUpload<String>(JdcrUploadRequest.binary("binary", input))
        val form = queue.enqueueUpload<String>(JdcrUploadRequest.multipart("form", input, fields = mapOf("title" to "abc")))
        assertEquals(TransferStatus.Queued, binary.state.value)
        assertEquals(listOf("/wait"), requests.toList())
        release.complete(Unit)
        assertIs<TransferStatus.Completed<*>>(first.await())
        assertEquals("Bearer first", output.readText())
        val done = assertIs<TransferStatus.Completed<*>>(binary.await())
        assertEquals("Bearer first", assertIs<JdcrUploadState.Completed<*>>(done.result).data)
        assertIs<TransferStatus.Completed<*>>(form.await())
        assertEquals(listOf("/wait", "/binary", "/form"), requests.toList())
        assertContentEquals(input.readBytes(), bodies[1])
        val multipart = bodies[2].toString(Charsets.ISO_8859_1)
        assertTrue(multipart.contains("abc") && multipart.contains(input.readText(Charsets.ISO_8859_1)))
    }

    @Test fun cancelAndCloseNeverStartPendingRequests() = queued { queue ->
        val request = JdcrUploadRequest.binary("pending", dir.newFile())
        val active = queue.enqueueDownload(JdcrDownloadRequest("wait", dir.newFile(), overwriteExisting = true))
        started.await()
        val cancelled = queue.enqueueUpload<Unit>(request)
        cancelled.cancel()
        assertEquals(TransferStatus.Cancelled, cancelled.await())
        val pending = queue.enqueueUpload<Unit>(request)
        queue.close()
        assertEquals(TransferStatus.Cancelled, pending.await())
        assertEquals(TransferStatus.Cancelled, active.await())
        var configured = 0
        val lateUpload = queue.enqueueUpload<Unit>(request) { configured++ }
        val lateDownload = queue.enqueueDownload(JdcrDownloadRequest("late", dir.newFile())) { configured++ }
        assertEquals(0, configured)
        for (task in listOf(lateDownload, lateUpload)) {
            assertEquals(TransferStatus.Cancelled, task.state.value)
            assertEquals(TransferStatus.Cancelled, task.await())
        }
        assertEquals(listOf("/wait"), requests.toList())
    }

    @Test fun closingDuringConfigurationDoesNotStartRequest() = queued { queue ->
        var configured = 0
        val task = queue.enqueueUpload<Unit>(JdcrUploadRequest.binary("late", dir.newFile())) {
            configured++
            queue.close()
        }
        assertEquals(1, configured)
        assertEquals(TransferStatus.Cancelled, task.state.value)
        assertEquals(TransferStatus.Cancelled, task.await())
        assertTrue(requests.isEmpty())
    }

    @Test fun staleUploadCannotUseAnotherLogin() = queued { queue ->
        val active = queue.enqueueDownload(JdcrDownloadRequest("wait", dir.newFile(), overwriteExisting = true))
        started.await()
        val stale = queue.enqueueUpload<Unit>(JdcrUploadRequest.binary("stale", dir.newFile()))
        auth.signIn(JdcrTokens("second"))
        release.complete(Unit)
        active.await()
        assertEquals(TransferStatus.Cancelled, stale.await())
        assertEquals(listOf("/wait"), requests.toList())
    }

    @Test fun failedPutIsNotRetriedAndReleasesSlot() = queued { queue ->
        val input = dir.newFile().apply { writeText("payload") }
        val failure = queue.enqueueUpload<Unit>(JdcrUploadRequest.binary("fail", input))
        val next = queue.enqueueUpload<String>(JdcrUploadRequest.binary("next", input))
        val detail = assertIs<TransferStatus.Failed<*>>(failure.await()).detail
        assertEquals(503, assertIs<JdcrUploadState.Failed>(detail).error.code)
        assertIs<TransferStatus.Completed<*>>(next.await())
        assertEquals(listOf("/fail", "/next"), requests.toList())
    }
}
