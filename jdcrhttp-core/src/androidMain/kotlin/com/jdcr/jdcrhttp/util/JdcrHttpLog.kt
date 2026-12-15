package com.jdcr.jdcrhttp.util

import com.jdcr.jdcrlog.JdcrLogBase

actual object JdcrHttpLog : JdcrLogBase() {

    init {
        setDefaultTag("http")
    }

    actual fun i(msg: String) = i(msg, null)
    actual fun w(msg: String) = super.w(msg, null)
}
