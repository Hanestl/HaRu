package com.hanestl.flule34.feed

import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.*
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.LoadIssue
import java.io.File
import java.net.UnknownHostException
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Invoke with -e snapshotPhase seed and then -e snapshotPhase verify in separate processes.
// A dedicated directory and a fixture clock avoid touching the device clock or actual home data.
class HomeSnapshotRestartTest {
    @Test fun expiredPreviewCanSurviveAProcessButNotAnEmptyRefresh() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val phase = InstrumentationRegistry.getArguments().getString("snapshotPhase")
        assumeTrue(context.packageName.endsWith(".regression.nativedebug") && phase in setOf("seed", "verify"))
        val dir = File(context.cacheDir, "snapshot-restart-fixture")
        val marker = File(context.cacheDir, "snapshot-restart-fixture.pid")
        val listing = Listing(Site.R34, Channel("path", "/latest-updates/", "Latest"), "", Filters(), "")
        val video = Video(Site.R34, "412", "Fixture", "https://rule34video.com/video/412/clip/")
        val time = if (phase == "seed") 10_000_000L else 10_240_000L
        val pid = Process.myPid()
        runBlocking(Dispatchers.IO) {
            coroutineScope {
                val disk = PageSnapshotStore(dir, { null }, { false }, { time }, this)
                if (phase == "seed") {
                    disk.clear()
                    Timeline(listing, disk) { time }.loadPage(1, false) { FeedPage(listOf(video)) }
                } else {
                    check(marker.readText().trim().toInt() != pid)
                    disk.restore()
                    val timeline = Timeline(listing, disk) { time }
                    check(timeline.videos.isEmpty() && timeline.next == 1)
                    check(timeline.expiredPreview()?.content?.videos == listOf(video))
                    check(disk.publicCard(Site.R34, video.id) == null)
                    timeline.loadPage(1, false) { throw UnknownHostException() }
                    check(timeline.issue == LoadIssue.UNREACHABLE && timeline.expiredPreview() != null)
                    timeline.loadPage(1, false) { FeedPage(emptyList()) }
                    check(timeline.failed == 0 && timeline.videos.isEmpty())
                }
            }
            if (phase == "seed") {
                check(dir.listFiles()?.size == 1)
                marker.writeText(pid.toString())
            } else {
                check(dir.listFiles().isNullOrEmpty())
                marker.delete()
                dir.delete()
            }
        }
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "snapshotPhase=$phase pid=$pid\n") })
    }
}
