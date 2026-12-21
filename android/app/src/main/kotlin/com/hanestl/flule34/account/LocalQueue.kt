package com.hanestl.flule34.account

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hanestl.flule34.Detail
import com.hanestl.flule34.LocalPlayFrom
import com.hanestl.flule34.R
import com.hanestl.flule34.Video
import com.hanestl.flule34.storage.storageId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Freeze the whole filtered list, not the visible grid page. Changes to folders or
// viewing progress behind the player must not change the current item or its successor.
internal class LocalQueue(source: List<Video>) {
    val videos = source.distinctBy { it.storageId }

    fun start(from: Video?) = if (from == null) videos.firstOrNull()
        else videos.firstOrNull { it.storageId == from.storageId }
}

// Recheck after suspension. Only a confirmed deletion may turn a failed detail into a skip.
internal suspend fun queueDetail(
    video: Video, invalid: () -> Set<String>, load: suspend (Video) -> Detail,
): Detail? {
    currentCoroutineContext().ensureActive()
    if (video.storageId in invalid()) return null
    val detail = try { load(video) } catch (e: CancellationException) { throw e } catch (e: Exception) {
        if (video.storageId !in invalid()) throw e
        null
    }
    currentCoroutineContext().ensureActive()
    return detail?.takeIf { video.storageId !in invalid() }
}

// A pager may compose multiple queue hosts. Only the host that started the session
// should reopen it on rotation, and no media URLs or video lists belong in a Bundle.
private class LocalQueueStore : ViewModel() {
    var slot: String? = null
    var active by mutableStateOf<QueueSession?>(null)
}

private class StartQueue(val from: Video?)

@Composable
internal fun LocalQueueHost(
    load: suspend () -> List<Video>,
    content: @Composable (play: (Video?) -> Unit) -> Unit,
) {
    val slot = rememberSaveable { UUID.randomUUID().toString() }
    val store = viewModel { LocalQueueStore() }
    val activity = LocalActivity.current
    val context = LocalContext.current
    var request by remember { mutableStateOf<StartQueue?>(null) }
    val play = remember(store) { { from: Video? ->
        if (request == null && store.active == null) request = StartQueue(from)
    } }
    fun close() {
        if (store.slot == slot) {
            store.active = null
            store.slot = null
        }
    }
    DisposableEffect(store, slot, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) close() }
    }
    CompositionLocalProvider(LocalPlayFrom provides play) { content(play) }
    request?.let { start ->
        Dialog(onDismissRequest = { request = null }) { CircularProgressIndicator() }
        LaunchedEffect(start) {
            try {
                val loaded = load()
                val queue = withContext(Dispatchers.Default) { LocalQueue(loaded) }
                val first = queue.start(start.from)
                if (request !== start) return@LaunchedEffect
                if (first == null) {
                    val label = if (start.from == null) R.string.local_queue_empty else R.string.local_queue_missing
                    Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                } else {
                    store.slot = slot
                    store.active = QueueSession(first, queue)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                if (request === start) Toast.makeText(context, R.string.local_queue_failed, Toast.LENGTH_SHORT).show()
            } finally { if (request === start) request = null }
        }
    }
    val session = store.active
    if (session != null && store.slot == slot) {
        PlaylistDialog(requireNotNull(session.local).videos, session.current, end = true, loadMore = {},
            close = ::close, title = "", session = session)
    }
}
