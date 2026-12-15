package com.jdcr.jdcrhttp

import java.util.Properties

actual typealias JdcrFile = java.io.File
internal actual val JdcrFile.fullPath: String get() = absolutePath

// 兼容旧版本已落盘的 Properties 转义和编码。
internal actual fun readProperties(file: JdcrFile): Map<String, String> {
    val properties = Properties()
    file.inputStream().use(properties::load)
    return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
}

internal actual fun writeProperties(file: JdcrFile, values: Map<String, String>) {
    file.outputStream().use { stream ->
        Properties().apply { putAll(values) }.store(stream, null)
        stream.fd.sync()
    }
}

internal actual val fs: okio.FileSystem = okio.FileSystem.SYSTEM
