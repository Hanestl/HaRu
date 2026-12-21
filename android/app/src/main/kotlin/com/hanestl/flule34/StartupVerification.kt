package com.hanestl.flule34

import androidx.compose.runtime.*
import com.hanestl.flule34.account.OfficialPage
import com.hanestl.flule34.account.accountSessions
import com.hanestl.flule34.feed.FeedState
import com.hanestl.flule34.feed.homeChannels
import com.hanestl.flule34.network.HanimePage
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.startupChallenge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Process lifetime. Completing or dismissing a verification is final for this launch.
internal class StartupGate {
    var consumed by mutableStateOf(false)
        private set
    var page by mutableStateOf<HanimePage?>(null)
        private set

    fun resolve(challenge: HanimePage?) {
        if (consumed) return
        consumed = true
        page = challenge
    }

    fun dismiss() {
        consumed = true
        page = null
    }
}

internal val startupGate = StartupGate()

@Composable
internal fun StartupCheck(
    gate: StartupGate, window: StateFlow<IdleWindow>, enabled: Boolean,
    check: suspend () -> HanimePage?, onVerified: () -> Unit,
    show: @Composable (HanimePage, () -> Unit, () -> Unit) -> Unit,
) {
    val currentCheck by rememberUpdatedState(check)
    if (!enabled) {
        SideEffect { gate.dismiss() }
        return
    }
    if (!gate.consumed) LaunchedEffect(gate, window) {
        window.map { it.allowed }.distinctUntilChanged().collectLatest { foreground ->
            if (!foreground || gate.consumed) return@collectLatest
            val challenge = try {
                currentCheck()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            currentCoroutineContext().ensureActive()
            if (window.value.allowed) gate.resolve(challenge)
        }
    }
    gate.page?.let { page ->
        show(page, gate::dismiss) {
            if (gate.page != null) {
                gate.dismiss()
                onVerified()
            }
        }
    }
}

@Composable
internal fun StartupVerification(window: StateFlow<IdleWindow>, enabled: Boolean, feed: FeedState) {
    val app = app()
    val channels = homeChannels(Site.HANIME)
    StartupCheck(startupGate, window, enabled, {
        val sessions = accountSessions.getValue(Site.HANIME)
        val owner = { app.prefs.getString("account_${Site.HANIME.name}_id", null) }
        val token = sessions.capture(owner)
        app.client.startupChallenge().also { sessions.check(token, owner) }
    }, {
        // Preserve scroll positions and successful pages. Retry only interrupted loads.
        feed.verificationRevision++
        channels.getOrNull(feed.index)?.let { channel ->
            val timeline = feed.timeline(feed.homeListing(Site.HANIME, channel, feed.index))
            if (timeline.failed != 0 && timeline.issue == LoadIssue.VERIFY) timeline.request(false)
        }
    }) { page, close, done ->
        OfficialPage(Site.HANIME, page.path, false, close, done, startup = true)
    }
}
