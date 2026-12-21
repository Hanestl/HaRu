package com.hanestl.flule34.storage

import com.hanestl.flule34.Video
import java.util.WeakHashMap

// Main tracks actual play or a deliberate seek. A restored position alone is never a new play.
internal class PlaybackHistory(val videoId: String) {
    @Volatile var valid = true
        private set
    private var interacted = false
    val canSave get() = valid && interacted

    fun played() { interacted = true }
    fun reset() { interacted = false }
    fun invalidate() { valid = false }
}

// A held player and a pending final write may both outlive their screen. Keep no permanent
// list of deleted IDs, and revoke only existing sessions after a successful database commit.
internal class PlaybackHistories {
    private val sessions = WeakHashMap<PlaybackHistory, Unit>()

    @Synchronized fun open(video: Video) = PlaybackHistory(video.storageId).also { sessions[it] = Unit }

    @Synchronized fun invalidate(videos: List<Video>? = null) {
        sessions.keys.forEach { session ->
            if (videos == null || videos.any { it.storageId == session.videoId }) session.invalidate()
        }
    }
}
