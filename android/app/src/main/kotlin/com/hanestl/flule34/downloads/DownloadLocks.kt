package com.hanestl.flule34.downloads

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// A worker owns only the file lock. An action may cancel that worker before waiting
// for its file; never acquire an action lock from inside a file lock.
internal val downloadActions = DownloadLocks()
internal val downloadFiles = DownloadLocks()

internal class DownloadLocks {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val entries = mutableMapOf<String, Entry>()

    suspend fun <T> withLock(id: String, block: suspend () -> T): T {
        // Count waiters as well as owners, including a waiter cancelled before acquisition.
        val entry = synchronized(entries) {
            entries.getOrPut(id) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(id)
            }
        }
    }
}
