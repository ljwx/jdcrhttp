package com.jdcr.jdcrhttp.util

actual object JdcrHttpLog {
    actual fun i(msg: String) = println(msg)
    actual fun w(msg: String) = println(msg)
}
