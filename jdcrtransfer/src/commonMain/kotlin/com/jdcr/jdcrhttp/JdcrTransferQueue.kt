package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.auth.bindLogin
import com.jdcr.jdcrhttp.download.JdcrDownloadRequest
import com.jdcr.jdcrhttp.download.JdcrDownloadState
import com.jdcr.jdcrhttp.request.JdcrRequestBuilder
import com.jdcr.jdcrhttp.upload.JdcrUploadRequest
import com.jdcr.jdcrhttp.upload.JdcrUploadState
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

sealed interface TransferStatus<out S> {
    data object Queued : TransferStatus<Nothing>
    data class Running<S>(val progress: S) : TransferStatus<S>
    data class Completed<S>(val result: S) : TransferStatus<S>
    data class Failed<S>(val error: Throwable, val detail: S? = null) : TransferStatus<S>
    data object Cancelled : TransferStatus<Nothing>
}

class TransferTask<S> internal constructor(val state: StateFlow<TransferStatus<S>>, private val job: Job) {
    fun cancel() = job.cancel()
    suspend fun await(): TransferStatus<S> {
        job.join()
        return state.value
    }
}

/** 上传、下载共用 FIFO 并发额度。关闭队列不关闭外部持有的 HTTP 会话。 */
class JdcrTransferQueue(
    @PublishedApi internal val transfers: JdcrTransferClient,
    parent: CoroutineScope,
    maxConcurrent: Int = 3,
) : AutoCloseable {
    private val permits = Semaphore(maxConcurrent)
    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)

    fun enqueueDownload(
        request: JdcrDownloadRequest,
        block: JdcrRequestBuilder.() -> Unit = {},
    ): TransferTask<JdcrDownloadState> =
        cancelledIfClosed<JdcrDownloadState>() ?: enqueue(transfers.downloadFile(request, block)) { event ->
            when (event) {
                is JdcrDownloadState.Completed -> TransferStatus.Completed(event)
                is JdcrDownloadState.Failed -> TransferStatus.Failed(event.error.exception, event)
                else -> TransferStatus.Running(event)
            }
        }

    inline fun <reified T> enqueueUpload(
        request: JdcrUploadRequest,
        noinline block: JdcrRequestBuilder.() -> Unit = {},
    ): TransferTask<JdcrUploadState<T>> =
        cancelledIfClosed<JdcrUploadState<T>>() ?: enqueue(transfers.uploadFile<T>(request, block)) { event ->
            when (event) {
                is JdcrUploadState.Completed -> TransferStatus.Completed(event)
                is JdcrUploadState.Failed -> TransferStatus.Failed(event.error.exception, event)
                else -> TransferStatus.Running(event)
            }
        }

    @PublishedApi
    internal fun <S> cancelledIfClosed(): TransferTask<S>? {
        if (lifetime.isActive) return null
        val state = MutableStateFlow<TransferStatus<S>>(TransferStatus.Cancelled)
        return TransferTask(state.asStateFlow(), Job().apply { cancel() })
    }

    @PublishedApi
    internal fun <S> enqueue(events: Flow<S>, status: (S) -> TransferStatus<S>): TransferTask<S> {
        // 配置块执行期间也可能关闭队列，提交前再核对。
        cancelledIfClosed<S>()?.let { return it }
        val state = MutableStateFlow<TransferStatus<S>>(TransferStatus.Queued)
        val binding = transfers.session.client.bindLogin()
        // 在调用线程按入队顺序申请许可。实际文件 I/O 由传输 Flow 调度。
        val job = scope.launch(binding ?: EmptyCoroutineContext, start = CoroutineStart.UNDISPATCHED) {
            permits.withPermit {
                ensureActive()
                try {
                    binding?.ensureCurrent()
                    events.collect { state.value = status(it) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    state.value = TransferStatus.Failed(error)
                }
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException && (state.value is TransferStatus.Running || state.value == TransferStatus.Queued)) {
                state.value = TransferStatus.Cancelled
            }
        }
        return TransferTask(state.asStateFlow(), job)
    }

    override fun close() = lifetime.cancel()
}
