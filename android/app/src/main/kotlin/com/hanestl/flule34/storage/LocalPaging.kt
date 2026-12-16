package com.hanestl.flule34.storage

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.PlaylistFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PAGE_SIZE = 48

// The default view reads only the requested SQL window. PlaylistFilter has Unicode,
// relative-date and duration semantics that cannot be reproduced by SQLite LIMIT + LIKE.
// Select globally off the main thread, reusing the source across edits and the result across pages.
internal class LocalVideoSource(
    private val store: LocalStore, private val libraryId: Long,
    private val loadVideos: (suspend LocalStore.(Long) -> List<Video>)? = null,
) {
    private var source: List<Video>? = null
    private var selection: Pair<PlaylistFilter, List<Video>>? = null

    suspend fun page(filter: PlaylistFilter, limit: Int, offset: Int): List<Video> {
        if (!filter.active && loadVideos == null) return store.videos(libraryId, limit, offset)
        val all = source ?: (loadVideos?.invoke(store, libraryId) ?: store.videos(libraryId)).also { source = it }
        val matches = selection?.takeIf { it.first == filter }?.second ?:
            withContext(Dispatchers.Default) { filter.select(all) }.also { selection = filter to it }
        return matches.subList(offset.coerceAtMost(matches.size), (offset + limit).coerceAtMost(matches.size))
    }
}

internal class LocalPages<T> {
    val rows = mutableStateListOf<T>()
    private var more by mutableStateOf(true)
    private var failed by mutableStateOf(false)
    private var offset = 0
    private val seen = mutableSetOf<String>()

    @Composable
    fun Content(
        firstVisible: () -> Int, emptyMessage: Int, keyOf: (T) -> String,
        load: suspend (limit: Int, offset: Int) -> List<T>,
        content: @Composable (List<T>, (@Composable () -> Unit)?) -> Unit,
    ) {
        // On return from playback, restore enough rows before measuring the lazy layout.
        val initial = remember(this) { firstVisible() + PAGE_SIZE }
        var request by remember(this) { mutableIntStateOf(0) }
        var loading by remember(this) { mutableStateOf(true) }
        LaunchedEffect(this, request) {
            try {
                val count = if (offset == 0) initial else PAGE_SIZE
                val page = load(count + 1, offset)
                val items = page.take(count)
                // Playback may update history while this screen is open and shift the SQL offset.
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
                    else -> Text(stringResource(emptyMessage))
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
