package com.hanestl.flule34

import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal data class Inspection(val checked: Int = 0, val uncertain: Int = 0, val stopped: Boolean = false)

// An explicit, cancellable read of a single folder. Never run this from composition or startup.
internal suspend fun inspectFolder(
    videos: List<Video>, check: suspend (Video) -> Boolean, progress: (Inspection) -> Unit,
): Inspection {
    var uncertain = 0
    var consecutive = 0
    videos.forEachIndexed { i, video ->
        if (i > 0) delay(350)
        currentCoroutineContext().ensureActive()
        val known = try { check(video) } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { false }
        if (known) consecutive = 0 else {
            uncertain++
            consecutive++
        }
        val state = Inspection(i + 1, uncertain, consecutive >= 3 && i < videos.lastIndex)
        progress(state)
        if (state.stopped) return state
    }
    return Inspection(videos.size, uncertain)
}

// Freeze the scope of the confirmation. A concurrent recheck may rescue an item, but
// a later discovery must never add a video that the user did not agree to remove.
internal fun invalidInFolder(videos: List<Video>, invalid: Set<String>): List<Video> =
    videos.filter { it.storageId in invalid }.distinctBy { it.storageId }
