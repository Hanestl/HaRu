package com.hanestl.flule34.storage

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.hanestl.flule34.Video
import com.hanestl.flule34.Site
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.account.PlaylistLength
import com.hanestl.flule34.account.PlaylistOrder
import com.hanestl.flule34.translate.TranslationQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PAGE_SIZE = 48

// SQL pages simple filters directly. Keep only sorted storage IDs across complex result pages.
internal class LocalVideoSource(
    private val store: LocalStore, private val libraryId: Long,
    private val loadVideos: (suspend LocalStore.(Long) -> List<Video>)? = null,
    private val site: Site? = null,
) {
    private var source: List<Video>? = null
    private class Selection(val filter: PlaylistFilter, val translations: TranslationQuery?, val ids: List<String>)
    private var selection: Selection? = null

    // Use exactly the same predicate and order as the paged grid, not its loaded prefix.
    suspend fun all(filter: PlaylistFilter, translations: TranslationQuery? = null) =
        page(filter, Int.MAX_VALUE, 0, translations)

    private fun List<Video>.withinSite() = if (site == null) this else filter { it.site == site }

    suspend fun page(filter: PlaylistFilter, limit: Int, offset: Int, translations: TranslationQuery? = null): List<Video> {
        require(limit > 0 && offset >= 0)
        if (loadVideos != null) {
            val all = source ?: loadVideos.invoke(store, libraryId).also { source = it }
            return withContext(Dispatchers.Default) {
                filter.select(all.withinSite(), translations).drop(offset).take(limit)
            }
        }
        if (site == null && !filter.active) return store.videos(libraryId, limit, offset)
        if (site == null && filter.query.isBlank() && filter.length == PlaylistLength.ANY && !filter.custom.active &&
            filter.order in listOf(PlaylistOrder.SOURCE, PlaylistOrder.RATING, PlaylistOrder.VOTES)) {
            return store.filteredVideos(libraryId, filter, limit, offset, keysOnly = false)
        }
        val ids = selection?.takeIf { it.filter == filter && it.translations === translations }?.ids ?: run {
            val keys = store.filteredVideos(libraryId, filter, Int.MAX_VALUE, 0, keysOnly = true)
            withContext(Dispatchers.Default) {
                filter.select(keys.withinSite(), translations).map { it.storageId }
            }.also { selection = Selection(filter, translations, it) }
        }
        val start = offset.coerceAtMost(ids.size)
        return store.videosById(libraryId, ids.subList(start, start + minOf(limit, ids.size - start)))
    }
}

internal class LocalPages<T> {
    val rows = mutableStateListOf<T>()
    private var more by mutableStateOf(true)
    private var failed by mutableStateOf(false)
    private var offset = 0
    private var last: T? = null
    private val seen = mutableSetOf<String>()

    @Composable
    fun Content(
        firstVisible: () -> Int, keyOf: (T) -> String,
        load: suspend (limit: Int, offset: Int, last: T?) -> List<T>,
        empty: @Composable () -> Unit,
        content: @Composable (List<T>, (@Composable () -> Unit)?) -> Unit,
    ) {
        // On return from playback, restore enough rows before measuring the lazy layout.
        val initial = remember(this) { firstVisible() + PAGE_SIZE }
        var request by remember(this) { mutableIntStateOf(0) }
        var loading by remember(this) { mutableStateOf(true) }
        LaunchedEffect(this, request) {
            try {
                val count = if (offset == 0) initial else PAGE_SIZE
                val page = load(count + 1, offset, last)
                val items = page.take(count)
                // Advance past consumed rows only, never past the look-ahead item.
                last = items.lastOrNull()
                rows.addAll(items.filter { seen.add(keyOf(it)) })
                offset += items.size
                more = page.size > count
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            } finally {
                loading = false
            }
        }
        fun advance() {
            if (loading) return
            loading = true
            failed = false
            request++
        }
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    failed -> Retry { advance() }
                    loading -> CircularProgressIndicator()
                    else -> empty()
                }
            }
        } else {
            val footer: (@Composable () -> Unit)? = if (!more) null else {
                {
                    if (failed) Retry { advance() } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (!loading) LaunchedEffect(request) { advance() }
                    }
                }
            }
            content(rows, footer)
        }
    }
}
