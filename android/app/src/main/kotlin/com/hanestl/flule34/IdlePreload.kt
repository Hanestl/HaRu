package com.hanestl.flule34

import androidx.compose.runtime.*
import com.hanestl.flule34.account.*
import com.hanestl.flule34.feed.*
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.SiteApi
import com.hanestl.flule34.network.VerificationRequired
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.EventListener
import java.io.IOException

// Scrolling or changing a local screen is not a network event. Only lifecycle and
// focus transitions can interrupt an otherwise quiet foreground window.
internal data class IdleWindow(val resumed: Boolean = false, val focused: Boolean = false) {
    val allowed get() = resumed && focused
}

internal class ForegroundLoads : EventListener() {
    // A revision captures even a short request whose start/end were conflated by StateFlow.
    data class State(val count: Int = 0, val revision: Long = 0, val streaming: Boolean = false) {
        val quiet get() = count == 0 && !streaming
    }
    val state = MutableStateFlow(State())
    fun streaming(active: Boolean) { state.update { it.copy(streaming = active) } }
    override fun callStart(call: Call) { state.update { it.copy(count = it.count + 1, revision = it.revision + 1) } }
    override fun callEnd(call: Call) { state.update { it.copy(count = it.count - 1) } }
    override fun callFailed(call: Call, ioe: IOException) = callEnd(call)
}

internal class IdlePreloader(private val clock: () -> Long = ::accountClockMs) {
    private val serial = Mutex()
    private val attempts = mutableMapOf<Any, Long>()
    private val pausedUntil = java.util.concurrent.ConcurrentHashMap<Site, Long>()

    // Both OkHttp and the idle coroutine can pause a site. Never shorten an existing hold.
    private fun pause(site: Site, wait: Long) {
        pausedUntil.merge(site, clock() + wait, ::maxOf)
    }

    fun rateLimited(site: Site, retryAfterMs: Long?) {
        pause(site, (retryAfterMs ?: 0L).coerceIn(120_000L, 86_400_000L))
    }

    enum class Priority { SUBSCRIPTIONS, PROFILES, UPDATES, AVATARS, HOME, LIBRARY, OTHER }
    internal class Task(val key: Any, val needed: () -> Boolean, val site: Site = Site.R34,
                        val priority: Priority = Priority.OTHER, val nextCheck: (() -> Long)? = null,
                        val load: suspend () -> Unit)

    // Interleave the sites within a tier. Keep only one request active at a time.
    private fun ordered(tasks: List<Task>): List<Task> = buildList {
        for (tier in Priority.entries) {
            val groups = tasks.filter { it.priority == tier }.groupBy { it.site }.values
            repeat(groups.maxOfOrNull { it.size } ?: 0) { index ->
                for (group in groups) group.getOrNull(index)?.let { add(it) }
            }
        }
    }

    private fun backOff(site: Site, failure: Exception) {
        val wait = when {
            failure is VerificationRequired || failure is AccountError && failure.label in
                setOf(R.string.account_verify, R.string.account_required) -> 300_000L
            failure is HttpFailure && failure.status in setOf(403, 429) -> return rateLimited(site, failure.retryAfterMs)
            failure is IOException && failure !is AccountError -> 30_000L
            else -> return
        }
        pause(site, wait)
    }

    // Lists get one finite pass per quiet window. Only signed-in accounts schedule a
    // deadline for stale details. Cancellation never leaves a timer in the background.
    suspend fun observe(
        window: StateFlow<IdleWindow>, loads: StateFlow<ForegroundLoads.State>,
        cancelCalls: () -> Unit, tasks: () -> List<Task>,
    ) {
        combine(window, loads) { activity, network ->
            if (activity.allowed && network.quiet) network.revision else null
        }.distinctUntilChanged()
            .onEach { cancelCalls() }
            .collectLatest { quietSince ->
                if (quietSince == null) return@collectLatest
                delay(1_500)
                var pass = ordered(tasks())
                while (pass.isNotEmpty()) {
                    serial.withLock {
                        attempts.entries.removeAll { clock() - it.value >= 60_000 }
                        for (task in pass) {
                            currentCoroutineContext().ensureActive()
                            val load = loads.value
                            if (!window.value.allowed || !load.quiet || load.revision != quietSince) return@collectLatest
                            if ((pausedUntil[task.site] ?: Long.MIN_VALUE) > clock()) continue
                            if (task.key in attempts || !task.needed()) continue
                            try {
                                task.load()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (failure: Exception) {
                                currentCoroutineContext().ensureActive()
                                backOff(task.site, failure)
                            }
                            currentCoroutineContext().ensureActive()
                            attempts[task.key] = clock()
                            delay(1_200)
                        }
                    }
                    pass = pass.filter { it.nextCheck != null }
                    val now = clock()
                    val next = pass.minOfOrNull { task ->
                        maxOf(task.nextCheck!!.invoke(), (pausedUntil[task.site] ?: now) - now,
                            attempts[task.key]?.let { it + 60_000 - now } ?: 0L)
                    } ?: break
                    delay(next.coerceAtLeast(1_500L))
                }
            }
    }
}

internal fun HaruApp.profileWarmTask(site: Site, slot: ProfileSlot): IdlePreloader.Task {
    val account by lazy { AccountApi(this, site, background = true) }
    val publicApi by lazy { SiteApi(preloadClient) }
    fun current() = slot.id != null && !prefs.getBoolean(PRIVATE_MODE, false) &&
        prefs.getBoolean("idlePreload", true) && prefs.getString("account_${site.name}_id", null) == slot.id
    return IdlePreloader.Task(slot.warmKey, { current() && !slot.ready(site) }, site,
        IdlePreloader.Priority.PROFILES, { slot.refreshIn(site) }) {
        val subscribers: (suspend (String) -> Long?)? = if (site == Site.HANIME) {
            { id -> publicApi.hanimeSubscribers(id) }
        } else null
        slot.preload(::current, subscribers) { account.profile() }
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
    DisposableEffect(app, feeds, profiles, orientation, sessions) {
        onDispose { app.preloadDispatcher.cancelAll() }
    }
    LaunchedEffect(app, feeds, profiles, orientation, channels, sessions) {
        feeds.getValue(Site.R34).syncHomeOrientation(orientation)
        app.idlePreloader.observe(window, app.foregroundLoads.state, app.preloadDispatcher::cancelAll) {
            buildList {
                for (site in Site.entries) {
                    val slot = profiles.getValue(site)
                    val owner = slot.id
                    val session = sessions.getValue(site)
                    val account by lazy { AccountApi(app, site, background = true) }
                    val publicApi by lazy { SiteApi(app.preloadClient) }
                    fun current() = !app.prefs.getBoolean(PRIVATE_MODE, false) &&
                        app.prefs.getBoolean("idlePreload", true) &&
                        app.prefs.getString("account_${site.name}_id", null)?.takeIf { it.isNotBlank() } == owner
                    if (owner != null) {
                        add(app.profileWarmTask(site, slot))
                        for (shelf in libraryShelves(site)) {
                            val key = firstShelfKey(site, session, owner, shelf)
                            val priority = when (shelf) {
                                Shelf.FOLLOWING -> IdlePreloader.Priority.SUBSCRIPTIONS
                                Shelf.HISTORY -> IdlePreloader.Priority.OTHER
                                else -> IdlePreloader.Priority.LIBRARY
                            }
                            add(IdlePreloader.Task(key, { current() && libraryCache.lookup(key) == null }, site, priority) {
                                libraryCache.preload(key) {
                                    account.page(shelf, 1).also { check(current()) }
                                }
                            })
                            if (shelf == Shelf.FOLLOWING && site == Site.R34) {
                                fun items() = libraryCache.lookup(key)?.takeIf { libraryCache.fresh(key, it) }
                                    ?.content?.items.orEmpty()
                                add(IdlePreloader.Task(key to "avatars", { current() && items().isNotEmpty() },
                                    site, IdlePreloader.Priority.AVATARS) {
                                    app.preloadSubscriptionAvatars(items(), ::current)
                                })
                            }
                        }
                    }
                    val state = feeds.getValue(site)
                    for ((index, channel) in channels.getValue(site).withIndex()) {
                        if (channel.following && site.searchOwner(owner) == null) continue
                        val listing = state.homeListing(site, channel, index)
                        val priority = when {
                            channel.following -> IdlePreloader.Priority.UPDATES
                            channel == channels.getValue(site).firstOrNull { !it.following } -> IdlePreloader.Priority.HOME
                            else -> IdlePreloader.Priority.OTHER
                        }
                        add(IdlePreloader.Task(sessions to listing.cacheKey(), { current() && state.canPreload(listing) },
                            site, priority) {
                            val generation = PageSnapshots.store?.generation
                            val first = if (channel.following) FeedPage(account.page(Shelf.UPDATES, 1).videos)
                            else publicApi.feedPage(site, "", 1, listing.params())
                            currentCoroutineContext().ensureActive()
                            if (current() && PageSnapshots.store?.generation == generation) state.acceptPreload(listing, first)
                        })
                    }
                }
            }
        }
    }
}
