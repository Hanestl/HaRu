package com.hanestl.flule34

import androidx.compose.runtime.*
import com.hanestl.flule34.account.*
import com.hanestl.flule34.feed.*
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.SiteApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.EventListener
import java.io.IOException

// A revision also captures short interactions or completed requests conflated by StateFlow.
internal data class IdleWindow(
    val resumed: Boolean = false, val focused: Boolean = false, val touching: Boolean = false,
    val revision: Long = 0,
) {
    val allowed get() = resumed && focused && !touching
}

internal class ForegroundLoads : EventListener() {
    data class State(val count: Int = 0, val revision: Long = 0)
    val state = MutableStateFlow(State())
    override fun callStart(call: Call) { state.update { State(it.count + 1, it.revision + 1) } }
    override fun callEnd(call: Call) { state.update { it.copy(count = it.count - 1) } }
    override fun callFailed(call: Call, ioe: IOException) = callEnd(call)
}

internal class IdlePreloader(private val clock: () -> Long = ::accountClockMs) {
    private val serial = Mutex()
    private val attempts = mutableMapOf<Any, Long>()

    internal class Task(val key: Any, val needed: () -> Boolean, val load: suspend () -> Unit)

    // Run one finite pass per idle period. A foreground request always takes priority,
    // including over blocking account reads, which use a dedicated OkHttp dispatcher.
    suspend fun observe(
        window: StateFlow<IdleWindow>, loads: StateFlow<ForegroundLoads.State>,
        cancelCalls: () -> Unit, tasks: () -> List<Task>,
    ) {
        combine(window, loads) { activity, network -> activity.allowed && network.count == 0 }
            .onEach { cancelCalls() }
            .collectLatest { allowed ->
                if (!allowed) return@collectLatest
                delay(3_000)
                serial.withLock {
                    attempts.entries.removeAll { clock() - it.value >= 60_000 }
                    for (task in tasks()) {
                        currentCoroutineContext().ensureActive()
                        if (!window.value.allowed || loads.value.count != 0) break
                        if (task.key in attempts || !task.needed()) continue
                        try {
                            task.load()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Do not display an error or retry a failing target on every tap.
                        }
                        currentCoroutineContext().ensureActive()
                        attempts[task.key] = clock()
                        delay(1_200)
                    }
                }
            }
    }
}

@Composable
internal fun IdlePreload(
    enabled: Boolean, window: StateFlow<IdleWindow>, feeds: Map<Site, FeedState>,
    profiles: Map<Site, ProfileSlot>, sessions: Map<Site, String>,
) {
    if (!enabled) return
    val app = app()
    val channels = mapOf(Site.R34 to homeChannels(Site.R34), Site.HANIME to homeChannels(Site.HANIME))
    val orientation = ContentOrientation.from(app.prefs.getString("defaultOrientation", null))
    DisposableEffect(app, feeds, profiles, orientation) {
        onDispose { app.preloadDispatcher.cancelAll() }
    }
    LaunchedEffect(app, feeds, profiles, orientation, channels) {
        feeds.getValue(Site.R34).syncHomeOrientation(orientation)
        app.idlePreloader.observe(window, app.foregroundLoads.state, app.preloadDispatcher::cancelAll) {
            buildList {
                for (site in Site.entries) {
                    val slot = profiles.getValue(site)
                    val owner = slot.id
                    val session = sessions.getValue(site)
                    val account by lazy { AccountApi(app, site, background = true) }
                    val publicApi by lazy { SiteApi(app.preloadClient) }
                    fun current() = app.prefs.getString("account_${site.name}_id", null)?.takeIf { it.isNotBlank() } == owner
                    if (owner != null) {
                        add(IdlePreloader.Task(slot, { current() && !slot.freshDetails() }) {
                            slot.preload(::current) { account.profile() }
                        })
                        for (shelf in libraryShelves(site)) {
                            val key = firstShelfKey(site, session, owner, shelf)
                            add(IdlePreloader.Task(key, { current() && libraryCache.lookup(key) == null }) {
                                libraryCache.preload(key) {
                                    account.page(shelf, 1).also { check(current()) }
                                }
                            })
                        }
                    }
                    val state = feeds.getValue(site)
                    for ((index, channel) in channels.getValue(site).withIndex()) {
                        if (channel.following && site.searchOwner(owner) == null) continue
                        val listing = state.homeListing(site, channel, index)
                        add(IdlePreloader.Task(sessions to listing.cacheKey(), { current() && state.canPreload(listing) }) {
                            val first = if (channel.following) FeedPage(account.page(Shelf.UPDATES, 1).videos)
                                else publicApi.feedPage(site, "", 1, listing.params())
                            currentCoroutineContext().ensureActive()
                            if (current() && state.canPreload(listing)) state.timeline(listing).acceptIdlePage(first)
                        })
                    }
                }
            }
        }
    }
}
