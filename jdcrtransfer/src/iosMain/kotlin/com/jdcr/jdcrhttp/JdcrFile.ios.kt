package com.jdcr.jdcrhttp

import kotlinx.serialization.json.Json

actual open class JdcrFile actual constructor(val pathname: String) {
    init { require(pathname.startsWith("/")) { "请使用沙盒内的绝对路径" } }
    override fun equals(other: Any?) = other is JdcrFile && pathname == other.pathname
    override fun hashCode() = pathname.hashCode()
    override fun toString() = pathname
}
internal actual val JdcrFile.fullPath: String get() = pathname

internal actual fun readProperties(file: JdcrFile): Map<String, String> =
    fs.read(file.localPath) { Json.decodeFromString(readUtf8()) }

internal actual fun writeProperties(file: JdcrFile, values: Map<String, String>) {
    fs.write(file.localPath) { writeUtf8(Json.encodeToString(values)) }
}

internal actual val fs: okio.FileSystem = okio.FileSystem.SYSTEM
