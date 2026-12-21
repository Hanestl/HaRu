package com.hanestl.flule34

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.account.Comment
import com.hanestl.flule34.account.Comments
import com.hanestl.flule34.account.accountApi
import com.hanestl.flule34.feed.FeedTile
import com.hanestl.flule34.translate.Translations
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

// Use a real Activity frame clock: the Compose test clock can run many scroll steps per draw.
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class PerceivedBenchmarkTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val videos = List(180) { i ->
        Video(Site.HANIME, "offline-$i", "Sample $i " + "Mountain trail ".repeat(i % 4), "",
            duration = "12:34", views = "12345", rating = 92, ratingVotes = 123, publishedLabel = "2025-01-01")
    }
    private val children = List(120) { i ->
        Comment("child-$i", "Guest $i", "Reply $i. " + "Offline discussion. ".repeat(i % 3), "Today", "", likes = i)
    }
    private val parent = Comment("parent", "Guest", "Thread", "Today", "", replies = children.size)

    @Test fun offlineGridAndReplies() {
        val app = runner.targetContext.applicationContext as HaruApp
        assumeTrue(app.packageName.endsWith(".regression.nativedebug"))
        val options = Translations.get(app).options
        val saved = options.value
        try {
            options.value = saved.copy(automatic = emptySet())
            repeat(3) { index ->
                val result = CompletableDeferred<List<String>>()
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity -> launchRound(activity, result) }
                    val lines = runBlocking { withTimeout(60_000) { result.await() } }
                    for (line in lines) runner.sendStatus(2, Bundle().apply {
                        putString("stream", "PerceivedBenchmark round=${index + 1} $line\n")
                    })
                }
            }
        } finally {
            options.value = saved
        }
    }

    private fun launchRound(activity: ComponentActivity, result: CompletableDeferred<List<String>>) {
        val window = activity.window
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val discussion = mutableStateOf(false)
        val label = activity.resources.getQuantityString(R.plurals.account_replies, children.size, children.size)
        activity.setContent {
            val grid = rememberLazyStaggeredGridState()
            val list = rememberLazyListState()
            val root = LocalView.current as ViewRootForTest
            MaterialTheme {
                if (!discussion.value) {
                    VideoMasonry(videos, 2, state = grid) { video, compact ->
                        FeedTile(video, hidden = false, preview = false, open = {}, showPreview = {}, compact = compact)
                    }
                } else {
                    Comments(accountApi(Site.HANIME), videos.first(), listOf(parent), list,
                        sessionActive = { false }) { id ->
                        check(id == parent.id)
                        children
                    }
                }
            }
            LaunchedEffect(Unit) {
                val frames = Frames(window)
                try {
                    window.addOnFrameMetricsAvailableListener(frames, Handler(Looper.getMainLooper()))
                    while (!window.decorView.hasWindowFocus() || grid.layoutInfo.visibleItemsInfo.isEmpty()) nextFrame()
                    check(root.view.isHardwareAccelerated)
                    val density = activity.resources.displayMetrics.density
                    val lines = mutableListOf("model=${Build.MODEL} api=${Build.VERSION.SDK_INT} " +
                        "window=${root.view.width}x${root.view.height} density=$density hz=${root.view.display?.refreshRate}")
                    repeat(8) { nextFrame() }
                    lines += frames.scroll("grid", grid, 64f * density)
                    discussion.value = true
                    while (list.layoutInfo.visibleItemsInfo.isEmpty()) nextFrame()
                    repeat(8) { nextFrame() }
                    val button = checkNotNull(root.semanticsOwner.rootSemanticsNode.findText(label))
                    val click = checkNotNull(button.config[SemanticsActions.OnClick].action)
                    lines += frames.measure("expand120") { expand(window, list, click) }
                    val reply = checkNotNull(root.semanticsOwner.rootSemanticsNode.findText(children.first().text))
                    check(!reply.boundsInRoot.isEmpty)
                    repeat(8) { nextFrame() }
                    lines += frames.scroll("replies", list, 48f * density)
                    result.complete(lines)
                } catch (failure: Throwable) {
                    result.completeExceptionally(failure)
                } finally {
                    window.removeOnFrameMetricsAvailableListener(frames)
                }
            }
        }
    }

    private fun SemanticsNode.findText(text: String): SemanticsNode? {
        if (config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) return this
        return this.children.firstNotNullOfOrNull { it.findText(text) }
    }

    // The original layout grows a single row. A lazy thread adds rows instead. Wait for the
    // changed layout to be submitted to the renderer, then check the first reply outside timing.
    private suspend fun expand(window: Window, list: LazyListState, click: () -> Boolean): Long {
        val initial = list.layoutInfo.visibleItemsInfo.first().size
        val observer = window.decorView.viewTreeObserver
        val committed = CompletableDeferred<Long>()
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val layout = list.layoutInfo
                if (layout.totalItemsCount > 1 || layout.visibleItemsInfo.first().size > initial) {
                    observer.removeOnPreDrawListener(this)
                    observer.registerFrameCommitCallback { committed.complete(System.nanoTime()) }
                }
                return true
            }
        }
        observer.addOnPreDrawListener(listener)
        try {
            check(click())
            return committed.await()
        } finally {
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
        }
    }

    private data class Frame(val vsync: Long, val duration: Long, val reportsLost: Int)

    private class Frames(private val window: Window) : Window.OnFrameMetricsAvailableListener {
        private val samples = mutableListOf<Frame>()

        override fun onFrameMetricsAvailable(window: Window, metrics: FrameMetrics, dropped: Int) {
            samples += Frame(metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP),
                metrics.getMetric(FrameMetrics.TOTAL_DURATION), dropped)
        }

        suspend fun scroll(name: String, state: ScrollableState, step: Float) = measure(name) {
            var distance = 0f
            state.scroll {
                repeat(96) { index ->
                    if (index > 0) nextFrame()
                    distance += scrollBy(step)
                }
            }
            check(distance >= step * 95) { "$name stopped early at $distance px" }
            nextFrame()
        }

        suspend fun measure(name: String, action: suspend () -> Long): String {
            val startVsync = nextFrame()
            val start = System.nanoTime()
            val end = action()
            // A later marker draw drains asynchronous reports. Never count the marker as work.
            withTimeout(5_000) {
                while ((samples.lastOrNull()?.vsync ?: 0L) < end) {
                    window.decorView.invalidate()
                    nextFrame()
                }
            }
            val frames = samples.filter { it.vsync in startVsync until end && it.duration > 0 }
            val durations = frames.map { it.duration }.sorted()
            check(durations.isNotEmpty()) { "No FrameMetrics for $name" }
            fun ms(ns: Long) = String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0)
            fun percentile(p: Int) = ms(durations[(durations.size * p - 1) / 100])
            return "$name elapsed=${ms(end - start)} frames=${frames.size} " +
                "p50=${percentile(50)} p90=${percentile(90)} p95=${percentile(95)} max=${ms(durations.last())} " +
                "over16.67ms=${durations.count { it > 16_666_667 }} over33.33ms=${durations.count { it > 33_333_333 }} " +
                "metricReportsLost=${frames.sumOf { it.reportsLost }}"
        }
    }

    private companion object {
        suspend fun nextFrame() = withFrameNanos { it }
    }
}
