package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.download.JdcrDownloadRequest
import com.jdcr.jdcrhttp.download.JdcrDownloadState
import com.jdcr.jdcrhttp.request.JdcrRequestBuilder
import com.jdcr.jdcrhttp.upload.JdcrUploadRequest
import com.jdcr.jdcrhttp.upload.JdcrUploadState
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow

/** 保留旧版直接调用入口。 */
open class JdcrHttpCore(client: HttpClient, baseUrl: String) : JdcrHttpSession(client, baseUrl) {
    val transfers = JdcrTransferClient(this)

    fun downloadFile(
        request: JdcrDownloadRequest,
        block: JdcrRequestBuilder.() -> Unit = {},
    ): Flow<JdcrDownloadState> = transfers.downloadFile(request, block)

    inline fun <reified T> uploadFile(
        request: JdcrUploadRequest,
        noinline block: JdcrRequestBuilder.() -> Unit = {},
    ): Flow<JdcrUploadState<T>> = transfers.uploadFile(request, block)
}
