package com.hanestl.flule34.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.hanestl.flule34.Detail
import com.hanestl.flule34.DetailBody
import com.hanestl.flule34.DetailRequest
import com.hanestl.flule34.DetailTabs
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlayerCollapseFlingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun cachedFailureRetriesWithoutReplacingPlayingMedia() {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("warm-", ".wav", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Cached", file.toURI().toString())
        val cached = Detail(video, listOf(Stream(file.path, "720p")))
        val fresh = Detail(video.copy(title = "Updated"), listOf(Stream(video.url, "1080p")))
        val handle = PlaybackPauseHandle()
        val requests = mutableListOf<Boolean>()
        try {
            silentWav(file)
            ui.setContent {
                MaterialTheme {
                    DetailRequest(video, back = {}, cached = { cached }, load = { refresh ->
                        requests += refresh
                        if (!refresh) throw java.net.SocketTimeoutException()
                        fresh
                    }) { data, feedback ->
                        Column {
                            VideoPlayer(data, pauseHandle = handle)
                            feedback()
                            Text(data.video.title)
                        }
                    }
                }
            }
            ui.waitUntil(10_000) { ui.runOnUiThread { handle.current?.playbackState == Player.STATE_READY } }
            ui.onNodeWithText(video.title).assertExists()
            val player = ui.runOnIdle {
                requireNotNull(handle.current).apply {
                    seekTo(12_000)
                    play()
                }
            }
            ui.waitUntil(5_000) { ui.runOnUiThread { player.isPlaying && player.currentPosition >= 12_200 } }
            val media = ui.runOnIdle { requireNotNull(player.currentMediaItem) }
            ui.onNode(hasClickAction() and hasAnyAncestor(hasTestTag("detail-refresh-error"))).performClick()
            ui.onNodeWithText(fresh.video.title).assertExists()
            ui.onNodeWithTag("detail-refresh-error").assertDoesNotExist()
            ui.runOnIdle {
                assertEquals(listOf(false, true), requests)
                assertSame(player, handle.current)
                assertSame(media, player.currentMediaItem)
                assertTrue(player.isPlaying && player.currentPosition >= 12_200)
            }
        } finally {
            ui.runOnIdle { handle.pause() }
            file.delete()
        }
    }

    @Test fun reverseFlickAfterDoubleTapResumesAndExpandsPartlyHiddenPlayer() {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("fling-", ".wav", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Offline", file.toURI().toString())
        val data = Detail(video, listOf(Stream(file.path, "720p")))
        val handle = PlaybackPauseHandle()
        lateinit var list: LazyListState
        try {
            silentWav(file)
            ui.setContent {
                MaterialTheme {
                    list = rememberLazyListState()
                    DetailBody(data, list, playback = handle, comments = {}) {
                        LazyColumn(Modifier.fillMaxSize().testTag("overview"), state = list) {
                            items(100) { Spacer(Modifier.fillMaxWidth().height(48.dp)) }
                        }
                    }
                }
            }
            ui.waitUntil(10_000) { ui.runOnUiThread { handle.current?.playbackState == Player.STATE_READY } }
            ui.runOnIdle { handle.pause() }
            val overview = ui.onNodeWithTag("overview")
            fun viewportHeight() = ui.onNodeWithTag("detail-player-viewport").fetchSemanticsNode().boundsInRoot.height
            val full = viewportHeight()
            overview.performTouchInput { swipe(center, center.copy(y = center.y - 64.dp.toPx()), 500) }
            val partial = viewportHeight()
            assertTrue(partial > 0f && partial < full)
            ui.onNodeWithTag("inline-gestures").performTouchInput { doubleClick(center.copy(y = height * .2f)) }
            ui.waitUntil(5_000) { ui.runOnUiThread { handle.current?.isPlaying == true } }
            overview.performTouchInput { swipe(center, center.copy(y = center.y - 72.dp.toPx()), 48) }
            assertEquals(partial, viewportHeight(), 1f)
            ui.runOnIdle { assertTrue(list.canScrollBackward) }
            // The drag is shorter than the two rows: only inertia can expand the player.
            overview.performScrollToIndex(2)
            assertEquals(partial, viewportHeight(), 1f)
            overview.performTouchInput { swipe(center, center.copy(y = center.y + 72.dp.toPx()), 48) }
            ui.runOnIdle { assertFalse(list.canScrollBackward) }
            assertEquals(full, viewportHeight(), 1f)
        } finally {
            ui.runOnIdle { handle.pause() }
            file.delete()
        }
    }

    @Test fun detailIndicatorTracksDragBeforeAndAfterSelectionChanges() {
        ui.setContent {
            MaterialTheme {
                val pager = rememberPagerState { 2 }
                Column {
                    DetailTabs(pager) {}
                    HorizontalPager(pager, Modifier.fillMaxSize().testTag("pages")) {
                        Spacer(Modifier.fillMaxSize())
                    }
                }
            }
        }
        val pages = ui.onNodeWithTag("pages")
        val bounds = pages.fetchSemanticsNode().boundsInRoot
        fun progress() = (ui.onNodeWithTag("detail-tab-indicator").fetchSemanticsNode().boundsInRoot.center.x -
            bounds.left) / bounds.width * 2f - .5f
        assertEquals(0f, progress(), .01f)
        pages.performTouchInput {
            down(center.copy(x = width * .9f))
            moveTo(center.copy(x = width * .6f), delayMillis = 100)
        }
        try {
            assertTrue(progress() in .1f.. .4f)
            pages.performTouchInput { moveTo(center.copy(x = width * .15f), delayMillis = 100) }
            assertTrue(progress() in .55f.. .85f)
        } finally {
            pages.performTouchInput { up() }
        }
        assertEquals(1f, progress(), .01f)
    }

    @Test fun shortFlickCarriesThroughPlayerAndListInBothDirections() {
        lateinit var list: LazyListState
        val heightPx = with(ui.density) { 144.dp.toPx() }
        val player = PlayerCollapseState(heightPx) { !list.canScrollBackward }
        player.updatePlayback(paused = true, fullscreen = false)
        ui.setContent {
            list = rememberLazyListState()
            HorizontalPager(rememberPagerState { 2 }, Modifier.fillMaxSize().nestedScroll(player)) { page ->
                if (page == 0) {
                    LazyColumn(Modifier.fillMaxSize().testTag("overview"), state = list) {
                        items(100) { Spacer(Modifier.fillMaxWidth().height(48.dp)) }
                    }
                }
            }
        }
        val overview = ui.onNodeWithTag("overview")
        // The drag alone cannot fold the player or, on the way back, even reach row zero.
        overview.performTouchInput { swipe(center, center.copy(y = center.y - 72.dp.toPx()), 48) }
        ui.runOnIdle {
            assertEquals(heightPx, player.hiddenPx, .01f)
            assertTrue(list.canScrollBackward)
        }
        overview.performScrollToIndex(2)
        ui.runOnIdle { assertEquals(heightPx, player.hiddenPx, .01f) }
        overview.performTouchInput { swipe(center, center.copy(y = center.y + 72.dp.toPx()), 48) }
        ui.runOnIdle {
            assertFalse(list.canScrollBackward)
            assertEquals(0f, player.hiddenPx, .01f)
        }
    }
}
