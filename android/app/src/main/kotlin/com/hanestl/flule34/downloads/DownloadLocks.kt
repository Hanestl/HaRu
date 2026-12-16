package com.hanestl.flule34.downloads

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Workers never take the action lock. Serialize the final publish with retiring a
// generation, but release that lock before cancelling work or waiting for a file.
internal val downloadActions = DownloadLocks()
internal val downloadFiles = DownloadLocks()
internal val downloadPublications = DownloadLocks()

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
