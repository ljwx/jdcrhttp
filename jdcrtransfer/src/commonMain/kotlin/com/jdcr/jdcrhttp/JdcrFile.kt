package com.jdcr.jdcrhttp

import kotlin.time.TimeSource
import okio.FileSystem
import okio.Path.Companion.toPath

expect open class JdcrFile(pathname: String)
internal expect val JdcrFile.fullPath: String
internal expect fun readProperties(file: JdcrFile): Map<String, String>
internal expect fun writeProperties(file: JdcrFile, values: Map<String, String>)

internal expect val fs: FileSystem
internal val JdcrFile.localPath get() = fullPath.toPath()
internal fun JdcrFile.size() = fs.metadataOrNull(localPath)?.size ?: 0L
internal fun JdcrFile.remove() = fs.delete(localPath)
private val origin = TimeSource.Monotonic.markNow()
internal fun nanoTime() = origin.elapsedNow().inWholeNanoseconds
