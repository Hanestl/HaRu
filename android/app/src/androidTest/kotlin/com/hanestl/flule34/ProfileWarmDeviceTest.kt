package com.hanestl.flule34

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.account.Profile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ProfileWarmDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app = runner.targetContext.applicationContext as HaruApp

    @Test fun ruleProfileUsesWarmDetailsWithoutStartingASecondRead() {
        val slot = ProfileSlot("42", ProfileSummary("Saved", "", System.currentTimeMillis(), 0))
        val visible = mutableStateOf(false)
        var reads = 0
        ui.setContent {
            MaterialTheme {
                LaunchedEffect(Unit) {
                    slot.preload({ true }) {
                        reads++
                        Profile("42", "Warmed", subscribers = "17")
                    }
                    visible.value = true
                }
                if (visible.value) ProfileDetails(Site.R34, slot, readMember = {
                    reads++
                    error("Unexpected foreground load")
                }) {}
            }
        }
        ui.waitUntil(3_000) { visible.value }
        ui.onNodeWithText("Warmed").assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.account_logout)).assertIsEnabled()
        ui.runOnIdle {
            check(slot.ready(Site.R34) && slot.member?.subscribers == "17")
            check(reads == 1 && slot.readRevision == 1L)
        }
    }

    @Test fun delayedReadLeavesProfileControlsEnabled() {
        val slot = ProfileSlot("42", ProfileSummary("Example", "", System.currentTimeMillis(), 0))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val visible = mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                LaunchedEffect(Unit) {
                    slot.preload({ true }, { 0L }) {
                        started.complete(Unit)
                        finish.await()
                        Profile("42", "Confirmed")
                    }
                }
                if (visible.value) ProfileDetails(Site.HANIME, slot, readMember = { error("Duplicate read") }) {}
            }
        }
        ui.waitUntil(3_000) { started.isCompleted }
        ui.runOnIdle { visible.value = true }
        try {
            ui.onNodeWithText("Example").assertIsDisplayed()
            ui.onNodeWithText(ui.activity.getString(R.string.hub_edit_account)).assertIsEnabled()
            ui.onNodeWithText(ui.activity.getString(R.string.account_logout)).assertIsEnabled()
        } finally { finish.complete(Unit) }
        ui.waitUntil(3_000) { slot.ready(Site.HANIME) }
        ui.onNodeWithText("Confirmed").assertIsDisplayed()
        ui.runOnIdle { check(slot.readRevision == 1L) }
    }

    // Explicit opt-in. Only use the isolated app’s existing signed-in sessions. Never log
    // personal names, profile text, user IDs, cookies, endpoints or the Compose tree.
    @Test fun bothSitesAreReadyBeforeOpening() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("haruProfileWarm") == "true")
        check(app.packageName.endsWith(".regression.nativedebug"))
        ui.waitUntil(15_000) { app.ready.value }
        check(!app.prefs.getBoolean(PRIVATE_MODE, false) && app.prefs.getBoolean("idlePreload", true))
        val owners = Site.entries.associateWith { site ->
            checkNotNull(app.prefs.getString("account_${site.name}_id", null)?.takeIf { it.isNotBlank() })
        }
        // Simulate a fresh nickname after process restart. No test data is published to disk.
        val slots = owners.mapValues { (site, id) ->
            val cached = app.profileSnapshots.summary(site, id)
            ProfileSlot(id, ProfileSummary(cached?.name ?: "Example", "", System.currentTimeMillis(), 0))
        }
        val open = mutableStateOf<Site?>(null)
        val window = MutableStateFlow(IdleWindow(resumed = true, focused = true))
        fun report(result: String) = runner.sendStatus(2, Bundle().apply {
            putString("stream", "ProfileWarm: $result\n")
        })
        var stage = "warm"
        val start = SystemClock.elapsedRealtime()
        try {
            ui.setContent {
                MaterialTheme {
                    if (open.value == null) {
                        LaunchedEffect(Unit) {
                            app.idlePreloader.observe(window, app.foregroundLoads.state, app.preloadDispatcher::cancelAll) {
                                slots.map { (site, slot) ->
                                    val task = app.profileWarmTask(site, slot)
                                    IdlePreloader.Task(task.key, task.needed, site, task.priority, task.nextCheck) {
                                        try {
                                            task.load()
                                            report("${site.name} ready=${slot.ready(site)} details=${slot.freshDetails()} " +
                                                "elapsedMs=${SystemClock.elapsedRealtime() - start}")
                                        } catch (failure: Exception) {
                                            if (failure !is CancellationException) {
                                                val reason = when ((failure as? com.hanestl.flule34.account.AccountError)?.label) {
                                                    R.string.account_required -> "login-required"
                                                    R.string.account_verify -> "verification"
                                                    R.string.account_failure -> "invalid-response"
                                                    else -> failure.javaClass.simpleName
                                                }
                                                report("${site.name} failure=$reason")
                                            }
                                            throw failure
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val site = checkNotNull(open.value)
                        ProfileDetails(site, slots.getValue(site), readMember = { error("Unexpected foreground read") }) {}
                    }
                }
            }
            val complete = try {
                ui.waitUntil(75_000) { slots.all { (site, slot) -> slot.ready(site) } }
                true
            } catch (_: ComposeTimeoutException) { false }
            report("both-ready=$complete elapsedMs=${SystemClock.elapsedRealtime() - start}")
            for ((site, slot) in slots.filter { (site, slot) -> slot.ready(site) }) {
                stage = site.name
                val before = ui.runOnIdle { slot.readRevision }
                check(before > 0 && slot.member?.id == owners[site])
                ui.runOnIdle { open.value = site }
                ui.waitForIdle()
                ui.onNodeWithText(ui.activity.getString(R.string.account_logout)).assertIsEnabled()
                ui.runOnIdle {
                    check(slot.ready(site) && slot.readRevision == before)
                    check(app.prefs.getString("account_${site.name}_id", null) == owners[site])
                    if (site == Site.HANIME) check(slot.member?.subscriberCount != null)
                }
                report("${site.name} reused=true")
            }
            stage = "both-ready"
            check(complete)
        } catch (failure: Throwable) {
            report("stage=$stage readyR=${slots.getValue(Site.R34).ready(Site.R34)} " +
                "readyH=${slots.getValue(Site.HANIME).freshDetails()} countH=${slots.getValue(Site.HANIME).freshCount()}")
            throw AssertionError("ProfileWarm: stage=$stage type=${failure.javaClass.simpleName}")
        } finally { window.value = IdleWindow() }
    }
}
