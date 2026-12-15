package com.jdcr.jdcrhttp

import com.jdcr.jdcrhttp.download.JdcrDownloadState
import com.jdcr.jdcrhttp.upload.JdcrUploadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class TransferStateTest {

    @Test
    fun downloadProgressFractionHandlesMissingAndInvalidTotals() {
        assertNull(
            JdcrDownloadState.Progress(
                destination = File("download.bin"),
                bytesDownloaded = 10L,
                totalBytes = null,
                bytesPerSecond = 1L,
            ).fraction
        )
        assertNull(
            JdcrDownloadState.Progress(
                destination = File("download.bin"),
                bytesDownloaded = 10L,
                totalBytes = 0L,
                bytesPerSecond = 1L,
            ).fraction
        )
        assertEquals(
            0.25f,
            JdcrDownloadState.Progress(
                destination = File("download.bin"),
                bytesDownloaded = 25L,
                totalBytes = 100L,
                bytesPerSecond = 1L,
            ).fraction,
        )
        assertEquals(
            1.0f,
            JdcrDownloadState.Progress(
                destination = File("download.bin"),
                bytesDownloaded = 125L,
                totalBytes = 100L,
                bytesPerSecond = 1L,
            ).fraction,
        )
    }

    @Test
    fun uploadProgressFractionIsClampedToZeroThroughOne() {
        assertEquals(
            0.5f,
            JdcrUploadState.Progress(
                bytesUploaded = 50L,
                totalBytes = 100L,
                bytesPerSecond = 1L,
            ).fraction,
        )
        assertEquals(
            0.0f,
            JdcrUploadState.Progress(
                bytesUploaded = -1L,
                totalBytes = 100L,
                bytesPerSecond = 1L,
            ).fraction,
        )
        assertEquals(
            1.0f,
            JdcrUploadState.Progress(
                bytesUploaded = 101L,
                totalBytes = 100L,
                bytesPerSecond = 1L,
            ).fraction,
        )
    }
}
