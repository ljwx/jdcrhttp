package com.jdcr.jdcrhttp.download

import com.jdcr.jdcrhttp.JdcrTransferClient
import com.jdcr.jdcrhttp.response.FailureReason
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class JdcrFileDownloaderIntegrationTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val managers = mutableListOf<JdcrTransferClient>()

    @Test
    fun staleSourceIsOnlyDiscardedWhenPreparingTheNextRequest() {
        val target = temporaryFolder.newFolder("different-url").resolve("payload.bin")
        val request = JdcrDownloadRequest(URL, target, overwriteExisting = true)
        seedPartial(request, "$URL?old", byteArrayOf(1, 2), ETAG)
        assertFalse(DownloadResume.canResume(request) { it })
        assertTrue(request.metadataFile.exists())
        assertTrue(request.partialFile.exists())
        assertEquals(0L, DownloadResume.prepare(request, URL).offset)
        assertFalse(request.metadataFile.exists())
        assertFalse(request.partialFile.exists())
    }

    @Test
    fun corruptedValidatorRestartsWithoutSendingRange() = runBlocking {
        val request = JdcrDownloadRequest(URL, temporaryFolder.newFile(), overwriteExisting = true)
        seedPartial(request, URL, byteArrayOf(1), ETAG)
        request.metadataFile.writeText("source=" + sha256(URL.toByteArray()) + "\nvalidatorKind=BAD\nvalidatorValue=x")
        val engine = MockEngine {
            assertFalse(it.headers.contains(HttpHeaders.Range))
            assertFalse(it.headers.contains(HttpHeaders.IfRange))
            respond(ByteReadChannel("new"), headers = responseHeaders(HttpHeaders.ContentLength to "3"))
        }
        requireCompleted(newManager(engine).downloadFile(request).toList())
        assertEquals("new", request.destination.readText())
        assertFalse(request.metadataFile.exists())
    }

    @After
    fun tearDown() {
        managers.forEach { it.session.close() }
    }

    @Test
    fun existingDestinationCompletesWithoutStartingANetworkRequest() = runBlocking {
        val requestCount = AtomicInteger()
        val engine = MockEngine {
            requestCount.incrementAndGet()
            error("Existing destination must not trigger a request")
        }
        val destination = temporaryFolder.newFolder("existing").resolve("payload.bin")
        destination.writeText("already downloaded")
        val request = JdcrDownloadRequest(URL, destination)

        val states = newManager(engine).downloadFile(request).toList()
        val completed = requireCompleted(states)

        assertTrue(completed.fromExistingFile)
        assertEquals(destination.length(), completed.bytesDownloaded)
        assertEquals(0, requestCount.get())
    }

    @Test
    fun interruptedDownloadResumesWithRangeAndIfRange() = runBlocking {
        val payload = testPayload(48 * 1024)
        val prefixSize = 12 * 1024
        val callCount = AtomicInteger()
        val receivedRange = AtomicReference<String?>()
        val receivedIfRange = AtomicReference<String?>()
        val engine = MockEngine { request ->
            when (callCount.incrementAndGet()) {
                1 -> respond(
                    content = ByteReadChannel(payload.copyOf(prefixSize)),
                    status = HttpStatusCode.OK,
                    headers = responseHeaders(
                        HttpHeaders.ETag to ETAG,
                        HttpHeaders.ContentLength to payload.size.toString(),
                    ),
                )

                2 -> {
                    receivedRange.set(request.headers[HttpHeaders.Range])
                    receivedIfRange.set(request.headers[HttpHeaders.IfRange])
                    respond(
                        content = ByteReadChannel(payload.copyOfRange(prefixSize, payload.size)),
                        status = HttpStatusCode.PartialContent,
                        headers = responseHeaders(
                            HttpHeaders.ETag to ETAG,
                            HttpHeaders.ContentRange to
                                "bytes $prefixSize-${payload.lastIndex}/${payload.size}",
                            HttpHeaders.ContentLength to (payload.size - prefixSize).toString(),
                        ),
                    )
                }

                else -> error("Unexpected request")
            }
        }
        val destination = temporaryFolder.newFolder("resume").resolve("payload.bin")
        val request = JdcrDownloadRequest(URL, destination, overwriteExisting = true)
        val manager = newManager(engine)

        val firstAttempt = manager.downloadFile(request).toList()
        val firstFailure = firstAttempt.filterIsInstance<JdcrDownloadState.Failed>().single()
        assertTrue(firstFailure.canResume)
        assertEquals(prefixSize.toLong(), requireNotNull(firstFailure.partialFile).length())

        val resumedAttempt = manager.downloadFile(request).toList()
        val started = resumedAttempt.filterIsInstance<JdcrDownloadState.Started>().single()
        val completed = requireCompleted(resumedAttempt)

        assertTrue(started.resumed)
        assertEquals(prefixSize.toLong(), started.bytesDownloaded)
        assertEquals("bytes=$prefixSize-", receivedRange.get())
        assertEquals(ETAG, receivedIfRange.get())
        assertEquals(payload.size.toLong(), completed.bytesDownloaded)
        assertArrayEquals(payload, destination.readBytes())
        assertFalse(request.partialFile.exists())
        assertFalse(request.metadataFile.exists())
    }

    @Test
    fun fullResponseReplacesPartialWhenServerIgnoresRange() = runBlocking {
        val payload = "complete replacement response".toByteArray()
        val oldPartial = "old partial".toByteArray()
        val receivedRange = AtomicReference<String?>()
        val engine = MockEngine { request ->
            receivedRange.set(request.headers[HttpHeaders.Range])
            respond(
                content = ByteReadChannel(payload),
                status = HttpStatusCode.OK,
                headers = responseHeaders(
                    HttpHeaders.ETag to NEW_ETAG,
                    HttpHeaders.ContentLength to payload.size.toString(),
                ),
            )
        }
        val destination = temporaryFolder.newFolder("ignored-range").resolve("payload.bin")
        val request = JdcrDownloadRequest(URL, destination, overwriteExisting = true)
        seedPartial(request, URL, oldPartial, ETAG)

        val states = newManager(engine).downloadFile(request).toList()
        val started = states.filterIsInstance<JdcrDownloadState.Started>().single()
        requireCompleted(states)

        assertEquals("bytes=${oldPartial.size}-", receivedRange.get())
        assertFalse(started.resumed)
        assertEquals(0L, started.bytesDownloaded)
        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun rangeNotSatisfiableCompletesAnAlreadyDownloadedPartial() = runBlocking {
        val payload = testPayload(16 * 1024)
        val engine = MockEngine {
            respond(
                content = ByteReadChannel.Empty,
                status = HttpStatusCode.RequestedRangeNotSatisfiable,
                headers = responseHeaders(
                    HttpHeaders.ContentRange to "bytes */${payload.size}",
                ),
            )
        }
        val destination = temporaryFolder.newFolder("already-complete").resolve("payload.bin")
        val request = JdcrDownloadRequest(URL, destination, overwriteExisting = true)
        seedPartial(request, URL, payload, ETAG)

        val states = newManager(engine).downloadFile(request).toList()
        val completed = requireCompleted(states)

        assertEquals(payload.size.toLong(), completed.bytesDownloaded)
        assertArrayEquals(payload, destination.readBytes())
        assertFalse(request.partialFile.exists())
        assertFalse(request.metadataFile.exists())
    }

    @Test
    fun rangeNotSatisfiableCannotPublishSameLengthPartialWithChangedValidator() = runBlocking {
        val partial = testPayload(512)
        val engine = MockEngine {
            respond(
                content = ByteReadChannel.Empty,
                status = HttpStatusCode.RequestedRangeNotSatisfiable,
                headers = responseHeaders(
                    HttpHeaders.ContentRange to "bytes */${partial.size}",
                    HttpHeaders.ETag to NEW_ETAG,
                ),
            )
        }
        val destination = temporaryFolder.newFile().apply { writeText("previous") }
        val request = JdcrDownloadRequest(URL, destination, overwriteExisting = true)
        seedPartial(request, URL, partial, ETAG)

        val failed = newManager(engine).downloadFile(request).toList().last() as JdcrDownloadState.Failed
        assertTrue(failed.error.exception.cause is JdcrDownloadProtocolException)
        assertEquals("previous", destination.readText())
        assertArrayEquals(partial, request.partialFile.readBytes())
        assertTrue(request.metadataFile.exists())
    }

    @Test
    fun invalidContentRangeFailsWithoutChangingThePartialFile() = runBlocking {
        val partial = "existing partial".toByteArray()
        val responseBody = "invalid suffix".toByteArray()
        val engine = MockEngine {
            respond(
                content = ByteReadChannel(responseBody),
                status = HttpStatusCode.PartialContent,
                headers = responseHeaders(
                    HttpHeaders.ETag to ETAG,
                    HttpHeaders.ContentRange to "bytes 0-${responseBody.lastIndex}/100",
                    HttpHeaders.ContentLength to responseBody.size.toString(),
                ),
            )
        }
        val destination = temporaryFolder.newFolder("invalid-range").resolve("payload.bin")
        val request = JdcrDownloadRequest(URL, destination, overwriteExisting = true)
        seedPartial(request, URL, partial, ETAG)

        val states = newManager(engine).downloadFile(request).toList()
        val failed = states.filterIsInstance<JdcrDownloadState.Failed>().single()

        assertEquals(FailureReason.UNKNOWN, failed.error.reason)
        assertTrue(failed.error.exception.cause is JdcrDownloadProtocolException)
        assertTrue(failed.canResume)
        assertArrayEquals(partial, request.partialFile.readBytes())
        assertFalse(destination.exists())
    }

    @Test
    fun checksumMismatchDeletesUnsafePartialFile() = runBlocking {
        val payload = "content with an unexpected checksum".toByteArray()
        val engine = MockEngine {
            respond(
                content = ByteReadChannel(payload),
                status = HttpStatusCode.OK,
                headers = responseHeaders(
                    HttpHeaders.ETag to ETAG,
                    HttpHeaders.ContentLength to payload.size.toString(),
                ),
            )
        }
        val destination = temporaryFolder.newFolder("checksum").resolve("payload.bin")
        val request = JdcrDownloadRequest(
            pathOrUrl = URL,
            destination = destination,
            overwriteExisting = true,
            expectedSha256 = "0".repeat(64),
        )

        val states = newManager(engine).downloadFile(request).toList()
        val failed = states.filterIsInstance<JdcrDownloadState.Failed>().single()

        assertTrue(failed.error.exception.cause is JdcrDownloadChecksumException)
        assertFalse(failed.canResume)
        assertFalse(request.partialFile.exists())
        assertFalse(request.metadataFile.exists())
        assertFalse(destination.exists())
    }

    @Test
    fun downloadsToTheSameDestinationAreSerialized() = runBlocking {
        val requestCount = AtomicInteger()
        val activeRequests = AtomicInteger()
        val maximumActiveRequests = AtomicInteger()
        val engine = MockEngine {
            val active = activeRequests.incrementAndGet()
            maximumActiveRequests.updateAndGet { current -> maxOf(current, active) }
            val call = requestCount.incrementAndGet()
            try {
                delay(150L)
                val body = "response-$call".toByteArray()
                respond(
                    content = ByteReadChannel(body),
                    status = HttpStatusCode.OK,
                    headers = responseHeaders(
                        HttpHeaders.ETag to "\"file-$call\"",
                        HttpHeaders.ContentLength to body.size.toString(),
                    ),
                )
            } finally {
                activeRequests.decrementAndGet()
            }
        }
        val destination = temporaryFolder.newFolder("serialized").resolve("payload.bin")
        val request = JdcrDownloadRequest(URL, destination, overwriteExisting = true)
        val manager = newManager(engine)

        listOf(
            async(Dispatchers.Default) { manager.downloadFile(request).toList() },
            async(Dispatchers.Default) { manager.downloadFile(request).toList() },
        ).awaitAll().forEach { states ->
            requireCompleted(states)
        }

        assertEquals(2, requestCount.get())
        assertEquals(1, maximumActiveRequests.get())
        assertTrue(destination.readText() in setOf("response-1", "response-2"))
    }

    private fun newManager(engine: MockEngine): JdcrTransferClient {
        val client = HttpClient(engine) {
            install(HttpTimeout)
        }
        return JdcrTransferClient(com.jdcr.jdcrhttp.JdcrHttpSession(client)).also(managers::add)
    }

    private fun requireCompleted(states: List<JdcrDownloadState>): JdcrDownloadState.Completed {
        states.filterIsInstance<JdcrDownloadState.Completed>().singleOrNull()?.let { return it }
        val failure = states.filterIsInstance<JdcrDownloadState.Failed>().singleOrNull()
        error(
            "Expected a completed download, states=$states, " +
                "failure=${failure?.error?.exception?.stackTraceToString()}"
        )
    }

    private fun seedPartial(
        request: JdcrDownloadRequest,
        url: String,
        bytes: ByteArray,
        validator: String,
    ) {
        request.partialFile.writeBytes(bytes)
        val properties = Properties().apply {
            setProperty("source", sha256(url.toByteArray()))
            setProperty("validatorKind", "ETAG")
            setProperty("validatorValue", validator)
        }
        request.metadataFile.outputStream().use { properties.store(it, null) }
    }

    private fun responseHeaders(vararg values: Pair<String, String>): Headers = Headers.build {
        values.forEach { (name, value) -> append(name, value) }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun testPayload(size: Int): ByteArray = ByteArray(size) { index ->
        (index % 251).toByte()
    }

    private companion object {
        const val URL = "https://example.test/file"
        const val ETAG = "\"file-v1\""
        const val NEW_ETAG = "\"file-v2\""
    }
}
