package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.download.JdcrDownloadRequest
import com.jdcr.jdcrhttp.download.JdcrDownloadState
import com.jdcr.jdcrhttp.download.JdcrFileDownloader
import com.jdcr.jdcrhttp.request.JdcrRequestBuilder
import com.jdcr.jdcrhttp.request.JdcrRequestOptions
import com.jdcr.jdcrhttp.upload.JdcrFileUploader
import com.jdcr.jdcrhttp.upload.JdcrUploadRequest
import com.jdcr.jdcrhttp.upload.JdcrUploadState
import io.ktor.client.call.body
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.util.reflect.TypeInfo
import io.ktor.util.reflect.typeInfo
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow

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
    ): Flow<JdcrDownloadState> {
        val options = JdcrRequestBuilder()
            .apply(block)
            .build()
        return fileDownloader.download(request, options)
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
    ): Flow<JdcrUploadState<T>> {
        val options = JdcrRequestBuilder()
            .apply(block)
            .build()
        val responseType = T::class
        val responseTypeInfo = typeInfo<T>()
        return uploadFileInternal(request, options) { response ->
            parseUploadResponse(response, responseType, responseTypeInfo)
        }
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
