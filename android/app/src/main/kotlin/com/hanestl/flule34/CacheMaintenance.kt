package com.hanestl.flule34

import com.hanestl.flule34.account.AccountApi
import com.hanestl.flule34.account.clearInteractionSnapshots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Explicitly scoped to disposable data. Credentials, progress, downloads and the
// local library have separate owners and must never be swept by a cache operation.
internal class CacheMaintenance(private val app: HaruApp) {
    suspend fun videoBytes(): Long = app.playbackCache.diskBytes()
    suspend fun clearVideos() = app.playbackCache.clear()

    suspend fun pageBytes(): Long = PageSnapshots.diskBytes() + app.profileSnapshots.diskBytes()

    suspend fun clearPages() {
        app.preloadDispatcher.cancelAll()
        app.api.clearCache()
        clearInteractionSnapshots()
        withContext(Dispatchers.IO) {
            for (site in Site.entries) AccountApi(app, site).activityCache.invalidate()
        }
        PageSnapshots.clear()
        app.profileSnapshots.clear()
    }
}
