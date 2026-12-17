package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.download.JdcrDownloadRequest
import com.jdcr.jdcrhttp.download.JdcrDownloadState
import com.jdcr.jdcrhttp.download.JdcrFileDownloader
import com.jdcr.jdcrhttp.request.JdcrRequestBuilder
import com.jdcr.jdcrhttp.request.JdcrRequestOptions
import com.jdcr.jdcrhttp.response.JdcrHttpResult
import com.jdcr.jdcrhttp.response.getRequestFailResult
import com.jdcr.jdcrhttp.upload.JdcrFileUploader
import com.jdcr.jdcrhttp.upload.JdcrUploadRequest
import com.jdcr.jdcrhttp.upload.JdcrUploadState
import io.ktor.client.call.body
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.util.reflect.TypeInfo
import io.ktor.util.reflect.typeInfo
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class JdcrTransferClient(val session: JdcrHttpSession) {
    private val fileDownloader = JdcrFileDownloader(
        clientProvider = { session.client },
        resolveUrl = session::resolveUrl,
    )

    private val fileUploader = JdcrFileUploader(
        clientProvider = { session.client },
        resolveUrl = session::resolveUrl,
    )

    /** 返回冷 Flow；取消收集会取消请求，并保留可安全续传的临时文件。 */
    fun downloadFile(
        request: JdcrDownloadRequest,
        block: JdcrRequestBuilder.() -> Unit = {},
    ): Flow<JdcrDownloadState> = transferFlow(request.pathOrUrl, block, failed = { error ->
        JdcrDownloadState.Failed(request.destination, error, partialFile = null, canResume = false)
    }) { options ->
        fileDownloader.download(request, options)
    }

    /**
     * 返回冷 Flow；取消收集会取消进行中的上传。
     *
     * [JdcrRequestBuilder] 可用于 Header / Query / Timeout / Auth；
     * 请求体由 [JdcrUploadRequest] 决定，builder 里的 body 会被忽略。
     *
     * 响应类型 [T] 支持 data class（JSON）、[String]、[ByteArray]、[Unit]。
     */
    inline fun <reified T> uploadFile(
        request: JdcrUploadRequest,
        noinline block: JdcrRequestBuilder.() -> Unit = {},
    ): Flow<JdcrUploadState<T>> = transferFlow(request.pathOrUrl, block, failed = { error ->
        JdcrUploadState.Failed(error, bytesUploaded = 0L)
    }) { options ->
        val responseType = T::class
        val responseTypeInfo = typeInfo<T>()
        uploadFileInternal(request, options) { response ->
            parseUploadResponse(response, responseType, responseTypeInfo)
        }
    }

    // 配置在调用时只求值一次。捕获范围不包含网络执行和下游收集器。
    @PublishedApi
    internal inline fun <S> transferFlow(
        pathOrUrl: String,
        block: JdcrRequestBuilder.() -> Unit,
        crossinline failed: (JdcrHttpResult.Failure) -> S,
        create: (JdcrRequestOptions) -> Flow<S>,
    ): Flow<S> {
        val options = try {
            JdcrRequestBuilder().apply(block).build()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return flow { emit(failed(getRequestFailResult(pathOrUrl, error))) }
        }
        return create(options)
    }

    @PublishedApi
    internal fun <T> uploadFileInternal(
        request: JdcrUploadRequest,
        options: JdcrRequestOptions,
        parseResponse: suspend (HttpResponse) -> T,
    ): Flow<JdcrUploadState<T>> = fileUploader.upload(request, options, parseResponse)

    @PublishedApi
    internal suspend fun <T> parseUploadResponse(
        response: HttpResponse,
        type: KClass<*>,
        typeInfo: TypeInfo,
    ): T {
        @Suppress("UNCHECKED_CAST")
        return when (type) {
            Unit::class -> Unit as T
            String::class -> response.bodyAsText() as T
            ByteArray::class -> response.body<ByteArray>() as T
            else -> response.body(typeInfo)
        }
    }

}
