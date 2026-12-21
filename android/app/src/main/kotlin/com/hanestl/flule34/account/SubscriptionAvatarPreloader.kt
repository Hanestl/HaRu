package com.hanestl.flule34.account

import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.HttpException
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import coil3.size.Scale
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.LayoutColumns
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.Site
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.fetchPage
import com.hanestl.flule34.network.publicChecks
import com.hanestl.flule34.network.resolvePage
import com.hanestl.flule34.network.retryAfterMs
import com.hanestl.flule34.siteAvatarRequest
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

internal fun subscriptionAvatarDp(compact: Boolean) = if (compact) 38 else 44

internal suspend fun HaruApp.preloadSubscriptionAvatars(items: List<CollectionItem>, current: () -> Boolean) {
    if (items.isEmpty()) return
    val columns = LayoutColumns.SUBSCRIPTIONS.read(prefs)
    val size = (subscriptionAvatarDp(columns == 2) * resources.displayMetrics.density).roundToInt()
    subscriptionAvatars.preloadFirstScreen(items, columns, {
        current() && foregroundLoads.state.value.count == 0 && !prefs.getBoolean(PRIVATE_MODE, false)
    }, subscriptionAvatarPreloader::profile) { subscriptionAvatarPreloader.decode(it, size) }
}

// Use only the foreground loader’s caches, never its fetcher or event listener.
// Both profile and bitmap calls stay on the idle dispatcher and carry no cookies.
internal class SubscriptionAvatarPreloader(private val app: HaruApp) {
    private val client = app.preloadClient.publicChecks()
    private val loader by lazy {
        val shared = SingletonImageLoader.get(app)
        ImageLoader.Builder(app)
            .memoryCache { shared.memoryCache }
            .diskCache { shared.diskCache }
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .build()
    }

    suspend fun profile(path: String): String = withContext(Dispatchers.IO) {
        val url = Site.R34.resolvePage(path)
        val page = client.fetchPage(url, probe = true)
        if (!page.isSuccessful) {
            if (page.code == 404 || page.code == 410) return@withContext ""
            throw HttpFailure(page.code, retryAfterMs(page.headers["Retry-After"]))
        }
        val doc = Jsoup.parse(page.body, url.toString())
        if (path.startsWith("/members/")) AccountParser.memberAvatar(doc) else AccountParser.modelAvatar(doc)
    }

    suspend fun decode(image: String, size: Int): Boolean {
        val request = siteAvatarRequest(app, Site.R34, image).newBuilder().size(size).scale(Scale.FILL).build()
        val result = loader.execute(request)
        when (val error = (result as? ErrorResult)?.throwable) {
            is HttpFailure -> throw error // The idle interceptor carries Retry-After.
            is HttpException -> if (error.response.code in setOf(403, 429, 503)) throw HttpFailure(error.response.code)
        }
        return result is SuccessResult
    }
}
