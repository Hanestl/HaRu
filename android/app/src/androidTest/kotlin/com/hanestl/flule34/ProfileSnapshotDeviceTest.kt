package com.hanestl.flule34

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.account.Profile
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ProfileSnapshotDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app = runner.targetContext.applicationContext as HaruApp
    private val directory get() = File(app.cacheDir, "test-profile-snapshots-only").apply { mkdirs() }
    private val fixtureName = "Demo profile 42"
    private val sample = Site.R34

    // Invoke the two stages separately. A single process cannot pass both stages.
    @Test fun coldStartShowsNameBeforeNetwork() {
        val stage = InstrumentationRegistry.getArguments().getString("haruProfileStage")
        assumeTrue(stage == "seed" || stage == "restore")
        check(app.packageName.endsWith(".regression.nativedebug"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val snapshots = ProfileSnapshots(directory, scope, { if (it == sample) "42" else null }, { false })
        val marker = File(directory, "seed-process")
        try {
            if (stage == "seed") {
                runBlocking {
                    snapshots.clear()
                    snapshots.signedIn(sample, Profile("42", fixtureName, stats = listOf("not stored"), subscriberCount = 88L))
                    scope.coroutineContext.job.children.toList().joinAll()
                    check(snapshots.diskBytes() > 0)
                }
                marker.writeText(process)
                return
            }
            check(marker.readText() != process)
            runBlocking { snapshots.restore() }
            check(snapshots.summary(sample, "42")?.name == fixtureName)
            val started = CompletableDeferred<Unit>()
            ui.setContent {
                MaterialTheme {
                    val values = mapOf("account_R34_id" to "42")
                    val slots = rememberProfileSlots(values, snapshots)
                    ProfileHub(values, slots, loadProfile = {
                        started.complete(Unit)
                        awaitCancellation()
                    }) { error("Unexpected navigation") }
                }
            }
            ui.onNodeWithText(fixtureName).assertIsDisplayed()
            check(!started.isCompleted)
            runBlocking { snapshots.clear() }
            ui.waitUntil(5000) { started.isCompleted }
            ui.onNodeWithText(fixtureName).assertDoesNotExist()
            marker.delete()
        } finally { scope.cancel() }
    }

    @Test fun diskIsScopedToCurrentOwnerAndIgnoresLateWrites() = runBlocking {
        val owners = mutableMapOf(Site.R34 to "42", Site.HANIME to "42")
        var hidden = false
        fun store() = ProfileSnapshots(directory, this, { owners[it] }, { hidden })
        suspend fun drain() = coroutineContext.job.children.toList().joinAll()
        val saved = store()
        saved.clear()
        try {
            val avatar = "https://images.rule34video.com/contents/avatars/1/abc.png"
            saved.signedIn(sample, Profile("42", fixtureName, avatar, stats = listOf("sensitive")))
            saved.signedIn(Site.HANIME, Profile("42", "Other site", "https://hanime1.me/avatar.png?private=1"))
            drain()
            val cold = store()
            cold.restore()
            check(cold.summary(sample, "42")?.avatar == avatar)
            check(cold.summary(Site.HANIME, "42")?.avatar == "")
            check(cold.summary(Site.HANIME, "42")?.name == "Other site")
            check(cold.summary(sample, "43") == null)
            hidden = true
            cold.publish(sample, cold.revision(sample), Profile("42", "Private"))
            hidden = false
            check(cold.summary(sample, "42")?.name == fixtureName)
            val beforeSwitch = cold.revision(sample)
            owners[sample] = "43"
            cold.accountChanged(sample, "43")
            owners[sample] = "42"
            cold.accountChanged(sample, "42")
            cold.publish(sample, beforeSwitch, Profile("42", "Late"))
            drain()
            val reopened = store()
            reopened.restore()
            check(reopened.summary(sample, "42") == null)
            check(reopened.summary(Site.HANIME, "42")?.name == "Other site")
            val beforeClear = reopened.revision(sample)
            reopened.publish(sample, beforeClear, Profile("42", fixtureName))
            reopened.clear()
            reopened.publish(sample, beforeClear, Profile("42", "Stale"))
            drain()
            check(reopened.diskBytes() == 0L)
        } finally {
            drain()
            saved.clear()
        }
    }

    private companion object { val process = java.util.UUID.randomUUID().toString() }
}
