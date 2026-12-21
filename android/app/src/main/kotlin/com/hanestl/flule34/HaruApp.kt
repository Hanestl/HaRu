package com.hanestl.flule34

import android.app.Application
import android.content.SharedPreferences
import com.hanestl.flule34.downloads.DownloadSlots
import com.hanestl.flule34.downloads.parallelism
import com.hanestl.flule34.downloads.restoreDownloads
import com.hanestl.flule34.network.SiteApi
import com.hanestl.flule34.network.createClient
import com.hanestl.flule34.storage.LocalStore
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient

class HaruApp : Application(), SingletonImageLoader.Factory {
    val prefs: SharedPreferences by lazy { getSharedPreferences("haru", MODE_PRIVATE) }
    val store by lazy { LocalStore(this) }
    internal val playbackCache by lazy { com.hanestl.flule34.player.PlaybackCache(this) }
    internal val profileSnapshots by lazy { ProfileSnapshots(this, appScope) }
    internal val cacheMaintenance by lazy { CacheMaintenance(this) }
    internal val downloadSlots = DownloadSlots { parallelism }
    internal val idlePreloader = IdlePreloader()
    internal val foregroundLoads = ForegroundLoads()
    internal val preloadDispatcher = okhttp3.Dispatcher()
    val client: OkHttpClient by lazy { createClient(this).newBuilder().eventListener(foregroundLoads).build() }
    internal val preloadClient by lazy {
        client.newBuilder().dispatcher(preloadDispatcher).eventListener(okhttp3.EventListener.NONE)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // Background reads must not retry a rate limit or treat a challenge as an empty page.
                if (response.code == 429 || response.code == 403 ||
                    response.header("cf-mitigated").equals("challenge", true)) {
                    response.close()
                    throw com.hanestl.flule34.network.HttpFailure(if (response.code == 429) 429 else 403,
                        com.hanestl.flule34.network.retryAfterMs(response.header("Retry-After")))
                }
                response
            }
            .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
    }
    val api by lazy { SiteApi(client, VideoAvailability.index) }
    internal val subscriptionAvatars by lazy {
        com.hanestl.flule34.account.SubscriptionAvatars(client, java.io.File(cacheDir, "subscription-avatars-v1"))
    }
    internal val subscriptionAvatarPreloader by lazy { com.hanestl.flule34.account.SubscriptionAvatarPreloader(this) }
    internal val diagnostics by lazy { DiagnosticLog(java.io.File(noBackupFilesDir, "diagnostics")) }
    internal fun logEvent(event: DiagnosticEvent, status: Int = 0) {
        appScope.launch(Dispatchers.IO) {
            runCatching { diagnostics.record(event, status) }
        }
    }
    val ready = MutableStateFlow(false)
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Started by the first visible UI, never by download workers or debug tests.
    internal val startupRelease = appScope.async(start = CoroutineStart.LAZY) {
        val channel = prefs.getString("updateChannel", "stable")
        try {
            latest(channel == "prerelease")?.let { channel to it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            withContext(Dispatchers.IO) {
                importSettings()
                // Independent disk indexes. Join before exposing private data or starting preloads.
                coroutineScope {
                    launch { PageSnapshots.initialize(this@HaruApp) }
                    launch { profileSnapshots.restore() }
                    launch { subscriptionAvatars.restore() }
                    VideoAvailability.initialize(this@HaruApp)
                }
            }
            logEvent(DiagnosticEvent.START)
            playbackCache.start()
            ready.value = true
            restoreDownloads(this@HaruApp)
        }
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .build()
}
