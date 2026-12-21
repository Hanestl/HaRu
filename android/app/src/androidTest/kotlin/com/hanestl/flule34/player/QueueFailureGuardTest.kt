package com.hanestl.flule34.player

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.PlaylistDialog
import com.hanestl.flule34.account.QueueSession
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.VerificationRequired
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QueueFailureGuardTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun oldEpisodeEndingDoesNotReplaceManualFailureOrRetryTheWrongItem() {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".regression.nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("guard-", ".wav", app.cacheDir)
        val videos = List(3) { Video(Site.R34, UUID.randomUUID().toString(), "Item $it", file.toURI().toString()) }
        val session = QueueSession(videos.first())
        val loads = mutableListOf<Video>()
        val shown = mutableStateOf(true)
        val key = "rememberPlaybackProgress"
        val original = app.prefs.all[key] as? Boolean
        try {
            silentWav(file)
            app.prefs.edit().putBoolean(key, false).apply()
            ui.setContent {
                if (shown.value) MaterialTheme {
                    PlaylistDialog(videos, videos.first(), true, { error("No page expected") }, {}, "Offline",
                        session = session, modePrefs = null, loadDetail = { video ->
                            loads += video
                            if (video == videos.last() && loads.size == 2) throw HttpFailure(429)
                            if (video == videos.last()) throw VerificationRequired("https://example.invalid/")
                            Detail(video, listOf(Stream(file.path, "720p")))
                        })
                }
            }
            ui.waitUntil(10_000) { ui.runOnUiThread { session.pause.current?.isPlaying == true } }
            ui.onNodeWithTag("queue-list-tab").performClick()
            ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("queue-items"))).performScrollToIndex(2)
            ui.onNodeWithTag("queue-entry-2").performScrollTo().performClick()
            ui.waitUntil(5_000) { ui.runOnUiThread { session.failure?.issue == LoadIssue.RATE_LIMIT } }
            ui.runOnIdle {
                val player = requireNotNull(session.pause.current)
                player.seekTo(player.duration - 250L)
            }
            ui.waitUntil(5_000) { ui.runOnUiThread { session.pause.current?.playbackState == Player.STATE_ENDED } }
            ui.runOnIdle {
                assertEquals(listOf(videos.first(), videos.last()), loads)
                assertEquals(videos.last().id, session.failure?.request?.targetId)
            }
            ui.onNodeWithText(app.getString(R.string.haru_retry)).performClick()
            ui.waitUntil(5_000) { ui.runOnUiThread { session.failure?.issue == LoadIssue.VERIFY } }
            ui.onNodeWithText(app.getString(R.string.feed_verify)).assertIsDisplayed()
            ui.runOnIdle { assertEquals(listOf(videos.first(), videos.last(), videos.last()), loads) }
        } finally {
            ui.runOnIdle { shown.value = false }
            ui.waitForIdle()
            val edit = app.prefs.edit()
            if (original == null) edit.remove(key) else edit.putBoolean(key, original)
            edit.apply()
            file.delete()
        }
    }
}
