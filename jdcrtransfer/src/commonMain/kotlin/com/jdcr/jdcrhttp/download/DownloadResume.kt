package com.jdcr.jdcrhttp.download

import com.jdcr.jdcrhttp.JdcrFile
import com.jdcr.jdcrhttp.fs
import com.jdcr.jdcrhttp.localPath
import com.jdcr.jdcrhttp.readProperties
import com.jdcr.jdcrhttp.remove
import com.jdcr.jdcrhttp.size
import com.jdcr.jdcrhttp.writeProperties
import okio.ByteString.Companion.encodeUtf8

internal data class ResumeContext(
    val offset: Long,
    val metadata: DownloadMetadata?,
)

internal data class DownloadMetadata(
    val sourceKey: String,
    val validator: DownloadValidator,
)

internal data class DownloadValidator(
    val kind: ValidatorKind,
    val value: String,
)

internal enum class ValidatorKind {
    ETAG,
    LAST_MODIFIED,
}

/** 失败时只读检查。只有持有目标文件锁的下载流程可以清理或写入断点。 */
internal object DownloadResume {
    private const val METADATA_SOURCE = "source"
    private const val METADATA_VALIDATOR_KIND = "validatorKind"
    private const val METADATA_VALIDATOR_VALUE = "validatorValue"

    private fun DownloadMetadata.matches(url: String) =
        sourceKey == urlKey(url) && validator.value.isNotBlank()

    fun canResume(request: JdcrDownloadRequest, resolveUrl: (String) -> String): Boolean {
        val metadata = readMetadata(request.metadataFile)
        return request.partialFile.size() > 0L && metadata != null &&
            metadata.matches(resolveUrl(request.pathOrUrl))
    }

    fun save(request: JdcrDownloadRequest, url: String, validator: DownloadValidator?) {
        if (validator == null) {
            request.metadataFile.remove()
        } else {
            writeMetadata(request.metadataFile, DownloadMetadata(urlKey(url), validator))
        }
    }

    fun prepare(
        request: JdcrDownloadRequest,
        url: String,
    ): ResumeContext {
        if (!request.resume || fs.metadataOrNull(request.partialFile.localPath)?.isRegularFile != true || request.partialFile.size() <= 0L) {
            request.metadataFile.remove()
            return ResumeContext(0L, null)
        }

        val metadata = readMetadata(request.metadataFile)
        if (metadata == null || !metadata.matches(url)) {
            discard(request)
            return ResumeContext(0L, null)
        }
        return ResumeContext(request.partialFile.size(), metadata)
    }

    fun discard(request: JdcrDownloadRequest) {
        request.partialFile.remove()
        request.metadataFile.remove()
    }

    private fun writeMetadata(file: JdcrFile, metadata: DownloadMetadata) {
        writeProperties(file, mapOf(
            METADATA_SOURCE to metadata.sourceKey,
            METADATA_VALIDATOR_KIND to metadata.validator.kind.name,
            METADATA_VALIDATOR_VALUE to metadata.validator.value,
        ))
    }

    private fun readMetadata(file: JdcrFile): DownloadMetadata? = runCatching {
        val properties = readProperties(file)
        DownloadMetadata(
            sourceKey = properties.get(METADATA_SOURCE) ?: return null,
            validator = DownloadValidator(
                kind = ValidatorKind.valueOf(
                    properties.get(METADATA_VALIDATOR_KIND) ?: return null
                ),
                value = properties.get(METADATA_VALIDATOR_VALUE) ?: return null,
            )
        )
    }.getOrNull()

    private fun urlKey(url: String) = url.encodeUtf8().sha256().hex()
}
