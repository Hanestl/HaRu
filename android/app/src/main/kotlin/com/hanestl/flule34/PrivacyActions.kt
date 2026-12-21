package com.hanestl.flule34

import android.content.SharedPreferences
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.hanestl.flule34.player.disablePlaybackHistory
import com.hanestl.flule34.storage.LocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Flutter stored R34V searches under the numeric user ID. Hanime IDs can overlap.
internal fun Site.searchOwner(id: String?): String? {
    if (id.isNullOrBlank() || !id.all { it in '0'..'9' }) return null
    return if (this == Site.HANIME) "hanime1:$id" else id
}

internal suspend fun clearImageCache(loader: ImageLoader) = withContext(Dispatchers.IO) {
    loader.memoryCache?.clear()
    loader.diskCache?.clear()
}

internal enum class PrivacyPage(val title: Int, val route: String) {
    HISTORY(R.string.privacy_preferences, "privacy/history"),
    LOGIN(R.string.websignin_credentials, "privacy/credentials"),
    CLEANUP(R.string.privacy_cleanup, "privacy/cleanup"),
}

internal enum class SearchPolicy(val label: Int, val account: Boolean, val guest: Boolean) {
    NEVER(R.string.privacy_never, false, false),
    SIGNED_IN(R.string.privacy_signed_in, true, false),
    SIGNED_OUT(R.string.privacy_signed_out, false, true),
    ALWAYS(R.string.privacy_always, true, true);

    companion object {
        fun read(values: Map<String, *>): SearchPolicy = entries.single {
            it.account == (values["saveSearchHistory"] != false) && it.guest == (values[SAVE_GUEST_SEARCH] == true)
        }
    }
}

// A selection contains a captured account ID, not just a site name. Never reinterpret
// it as the newly active account if sign-in changes while the sheet is open.
internal data class SearchScope(val site: Site, val owner: String) {
    val guest get() = owner == site.guestSearchKey
    fun validFor(id: String?) = guest || site.searchOwner(id) == owner
    fun matchesAccount(values: Map<String, *>): Boolean = validFor(values["account_${site.name}_id"] as? String)
    fun matchesAccount(prefs: SharedPreferences): Boolean = validFor(prefs.getString("account_${site.name}_id", null))
}

internal fun searchScopes(values: Map<String, *>): List<SearchScope> = Site.entries.flatMap { site ->
    listOfNotNull(site.searchOwner(values["account_${site.name}_id"] as? String), site.guestSearchKey)
        .map { SearchScope(site, it) }
}

internal data class HistoryCounts(val visits: Long, val progress: Long, val searches: Map<SearchScope, Long>)

internal suspend fun LocalStore.historyCounts(scopes: List<SearchScope>) = transaction { db ->
    fun count(table: String, vararg args: String): Long =
        db.rawQuery("SELECT count(*) FROM $table", args).use { it.moveToFirst(); it.getLong(0) }
    HistoryCounts(count("local_shelf_videos WHERE profile=? AND shelf=?", "local", "BROWSE"),
        count("playback_positions WHERE completed=1 OR position_ms>0"),
        scopes.associateWith { count("search_histories WHERE user_id=?", it.owner) })
}

internal suspend fun LocalStore.clearSelectedSearches(selected: Set<SearchScope>, prefs: SharedPreferences) {
    require(selected.isNotEmpty())
    transaction { db ->
        check(selected.all { it.matchesAccount(prefs) })
        selected.forEach { db.delete("search_histories", "user_id=?", arrayOf(it.owner)) }
        check(selected.all { it.matchesAccount(prefs) })
    }
}

internal enum class PrivacyAction(val title: Int, val hint: Int) {
    DISABLE(R.string.haru_remember, R.string.privacy_disable_hint),
    PROGRESS(R.string.privacy_progress, R.string.privacy_clear_progress_hint),
    VISITS(R.string.device_clear_visits, R.string.device_clear_visits_hint),
    IMAGES(R.string.privacy_images, R.string.privacy_images_hint),
    VIDEOS(R.string.prefs_videos, R.string.prefs_clear_videos),
    PAGES(R.string.prefs_pages, R.string.prefs_clear_pages),
    SEARCH(R.string.privacy_queries, R.string.privacy_search_hint);

    suspend fun execute(app: HaruApp, selected: Set<SearchScope>) {
        when (this) {
            DISABLE -> disablePlaybackHistory(app.prefs, app.store)
            PROGRESS -> app.store.clearHistory()
            VISITS -> app.store.clearVisits()
            IMAGES -> {
                app.profileSnapshots.avatars.clear()
                app.subscriptionAvatars.clear()
                clearImageCache(SingletonImageLoader.get(app))
            }
            VIDEOS -> app.cacheMaintenance.clearVideos()
            PAGES -> app.cacheMaintenance.clearPages()
            SEARCH -> app.store.clearSelectedSearches(selected, app.prefs)
        }
    }
}
