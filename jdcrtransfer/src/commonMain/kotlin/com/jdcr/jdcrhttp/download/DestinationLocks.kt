package com.jdcr.jdcrhttp.download

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path

/** 同进程多个客户端写同一目标时串行，最后一位等待者离开即释放记录。 */
internal object DestinationLocks {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val guard = SynchronizedObject()
    private val entries = mutableMapOf<Path, Entry>()

    suspend fun withLock(path: Path, block: suspend () -> Unit) {
        val entry = synchronized(guard) {
            entries.getOrPut(path) { Entry() }.also { it.users++ }
        }
        try {
            entry.mutex.withLock { block() }
        } finally {
            synchronized(guard) {
                if (--entry.users == 0) entries.remove(path)
            }
        }
    }
}
