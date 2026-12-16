package com.hanestl.flule34.account

import com.hanestl.flule34.Video

// A shelf hit establishes favorite membership, not the contents of the playlist picker.
internal data class R34Buttons(val actions: Actions? = null, val favorite: Boolean? = actions?.favorite)

// A public video page may omit the membership control. Keep account evidence out of
// the shared Detail model, across the separate AccountApi instances used by each screen.
internal class R34Favorites(private val capacity: Int = 128) {
    private class Entry {
        var actions: Actions? = null
        var published = 0L
        var lastWrite = 0L
        val playlistWrites = mutableMapOf<String, Boolean>()
    }

    private val details = LinkedHashMap<String, Entry>(capacity, .75f, true)
    private var sequence = 0L
    private fun entry(id: String): Entry {
        val result = details.getOrPut(id) { Entry() }
        if (details.size > capacity) details.remove(details.keys.first())
        return result
    }

    private var owner: String? = null
    private val known = mutableMapOf<String, Boolean>()
    private var revision = 0L
    private var sessionStart = 0L

    @Synchronized fun session(user: String?, renew: Boolean = false): Long {
        if (renew || user != owner) {
            details.clear()
            known.clear()
            owner = user
            sessionStart = ++revision
        }
        return revision
    }

    @Synchronized fun listed(user: String, before: Long, videos: List<Video>) {
        if (owner != user) requireLogin()
        // Never restore a removal from a page request started before the write.
        if (before != revision) rejected()
        for (video in videos) known[video.id] = true
    }

    @Synchronized fun resolve(user: String?, id: String, parsed: Actions): Actions {
        if (user == null || user != owner) return parsed
        val favorite = known[id] ?: return parsed
        return parsed.copy(favorite = favorite)
    }

    @Synchronized fun cached(user: String?, id: String): R34Buttons {
        if (owner != user) return R34Buttons()
        val actions = details[id]?.actions?.let { resolve(user, id, it) }
        return R34Buttons(actions, known[id] ?: actions?.favorite)
    }

    // Capture the owner and session together. A late response cannot recreate an evicted
    // entry, cross a logout/login (even to the same user), or undo a newer refresh.
    suspend fun load(id: String, currentUser: () -> String?, fetch: suspend () -> Actions): Actions {
        val user: String?
        val before: Long
        val slot: Entry
        val request: Long
        synchronized(this) {
            user = currentUser()
            before = session(user)
            slot = entry(id)
            request = ++sequence
        }
        val parsed = fetch()
        synchronized(this) {
            if (user != currentUser() || user != owner || before < sessionStart) requireLogin()
            if (details[id] !== slot) rejected()
            if (request > slot.published) {
                // Some detail responses lag behind validated playlist writes. Keep a
                // per-list override until a subsequent read confirms the change.
                var lists = parsed.playlists
                val writes = slot.playlistWrites.iterator()
                while (writes.hasNext()) {
                    val (playlist, add) = writes.next()
                    if ((playlist in lists) != add) lists = if (add) lists + playlist else lists - playlist
                    else if (request > slot.lastWrite) writes.remove()
                }
                slot.actions = parsed.copy(playlists = lists, comments = emptyList())
                slot.published = request
            }
            return resolve(user, id, checkNotNull(slot.actions)).copy(comments = parsed.comments)
        }
    }

    suspend fun deletePlaylist(user: String, playlist: String, write: suspend () -> Unit) {
        val before = session(user)
        write()
        synchronized(this) {
            if (user != owner || before < sessionStart) requireLogin()
            // A deleted list can no longer confirm an earlier add. Retire that override
            // and prevent an in-flight detail response from adding the list back.
            val deletedAt = ++sequence
            for (slot in details.values) {
                slot.playlistWrites[playlist] = false
                slot.lastWrite = deletedAt
                slot.actions = slot.actions?.let { it.copy(playlists = it.playlists - playlist) }
            }
        }
    }

    suspend fun change(user: String, id: String, add: Boolean, playlist: String?,
                       write: suspend (Map<String, String>) -> Unit) {
        val fields = mutableMapOf("action" to if (add) "add_to_favourites" else "delete_from_favourites",
            "video_id" to id, "fav_type" to if (playlist == null) "0" else "10",
            "playlist_id" to (playlist ?: "0"))
        if (playlist != null) fields["album_id"] = ""
        val before = session(user)
        write(fields)
        synchronized(this) {
            if (user != owner || before < sessionStart) requireLogin()
            if (playlist == null) {
                known[id] = add
                revision++
            } else {
                val slot = entry(id)
                slot.lastWrite = ++sequence
                slot.playlistWrites[playlist] = add
                slot.actions = slot.actions?.let { state ->
                    state.copy(playlists = if (add) state.playlists + playlist else state.playlists - playlist)
                }
            }
        }
    }
}
