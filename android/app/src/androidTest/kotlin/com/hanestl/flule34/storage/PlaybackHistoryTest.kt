package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test

class PlaybackHistoryTest {
    private val video = Video(Site.R34, "42", "Clip", "${Site.R34.base}/video/42/clip/")
    private val other = Video(Site.HANIME, "42", "Other", "${Site.HANIME.base}/watch?v=42")

    private fun isolated(test: suspend LocalStore.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("history-", ".sqlite", context.cacheDir)
        try {
            LocalStore(context, file.absolutePath).use { store -> runBlocking { store.test() } }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test fun onlySuccessfulDeletesRevokeHeldPlayersAndPendingWrites() = isolated {
        val held = playbackHistory(video)
        val differentSite = playbackHistory(other)
        check(!held.canSave)
        held.played()
        check(held.canSave)
        record(video, 9_000, 60_000)
        recordVisit(video) { true }
        withDb { it.execSQL("CREATE TRIGGER reject BEFORE DELETE ON playback_positions BEGIN SELECT RAISE(ABORT, 'test'); END") }
        check(runCatching { removeLocal(LocalShelf.BROWSE, listOf(video)) }.isFailure)
        check(held.canSave && position(video) == 9_000L && containsLocal(LocalShelf.BROWSE, video))
        withDb { it.execSQL("DROP TRIGGER reject") }
        clearVisits()
        check(held.canSave && position(video) == 9_000L)
        removeLocal(LocalShelf.BROWSE, listOf(video))
        check(!held.valid && differentSite.valid)
        record(video, 11_000, 60_000) { held.valid }
        check(position(video) == 0L)
        val reopened = playbackHistory(video)
        check(reopened.valid && !reopened.canSave)
        reopened.played()
        record(video, 12_000, 60_000) { reopened.canSave }
        check(position(video) == 12_000L)
        clearHistory()
        check(!reopened.valid && !differentSite.valid)
        val beforeFirstSave = playbackHistory(video)
        clearLocal(LocalShelf.BROWSE)
        check(!beforeFirstSave.valid)
    }

    @Test fun progressOnlyRefreshesRelevantShelvesAndNeverChangesBookmarkMembership() = isolated {
        val history = shelfRevision(LocalShelf.BROWSE)
        val later = shelfRevision(LocalShelf.LATER)
        setLocal(LocalShelf.LATER, video, true)
        check(history.value == 0L && later.value == 1L)
        recordVisit(video) { true }
        record(other, 9_000, 60_000)
        check(history.value == 2L && later.value == 1L)
        record(video, 15_000, 60_000)
        check(history.value == 3L && later.value == 2L && laterMembershipRevision.value == 1L)
        check(localVideos(LocalShelf.LATER).single().positionMs == 15_000L)
        val held = playbackHistory(video)
        markCompleted(listOf(video), true)
        check(!held.valid && localVideos(LocalShelf.LATER).single().completed)
        check(laterMembershipRevision.value == 1L)
        clearCompletedLater()
        check(laterMembershipRevision.value == 2L && history.value == 4L)
    }
}
