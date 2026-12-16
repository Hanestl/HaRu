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
    internal val downloadSlots = DownloadSlots { parallelism }
    internal val idlePreloader = IdlePreloader()
    internal val foregroundLoads = ForegroundLoads()
    internal val preloadDispatcher = okhttp3.Dispatcher()
    val client: OkHttpClient by lazy { createClient(this).newBuilder().eventListener(foregroundLoads).build() }
    internal val preloadClient by lazy {
        client.newBuilder().dispatcher(preloadDispatcher).eventListener(okhttp3.EventListener.NONE)
            .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
    }
    val api by lazy { SiteApi(client) }
    internal val subscriptionAvatars by lazy { com.hanestl.flule34.account.SubscriptionAvatars(client) }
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
            withContext(Dispatchers.IO) { importSettings() }
            logEvent(DiagnosticEvent.START)
            ready.value = true
            restoreDownloads(this@HaruApp)
        }
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .build()
}
