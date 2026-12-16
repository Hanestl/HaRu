package com.hanestl.flule34.account

import com.hanestl.flule34.Video

// A shelf hit establishes favorite membership, not the contents of the playlist picker.
internal data class R34Buttons(val actions: Actions? = null, val favorite: Boolean? = actions?.favorite)

// A public video page may omit the membership control. Keep account evidence out of
// the shared Detail model, across the separate AccountApi instances used by each screen.
internal class R34Favorites(
    private val capacity: Int = 128,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Membership(val value: Boolean, val stamp: Long, val writtenAt: Long? = null)

    private class Entry {
        var actions: Actions? = null
        var control: Membership? = null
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
    // Only shelf hits and writes need to outlive the bounded detail cache.
    private val known = mutableMapOf<String, Membership>()
    private var revision = 0L
    private var sessionStart = 0L
    private var shelfStart = 0L

    @Synchronized fun session(user: String?, renew: Boolean = false): Long {
        if (renew || user != owner) {
            details.clear()
            known.clear()
            owner = user
            revision = ++sequence
            sessionStart = revision
            shelfStart = revision
        }
        return revision
    }

    @Synchronized fun listed(user: String, before: Long, videos: List<Video>) {
        if (owner != user) requireLogin()
        // Never restore a removal from a page request started before the write.
        if (before < shelfStart) rejected()
        for (video in videos) {
            val state = membership(video.id)
            // Equal stamps mean the shelf started after that detail began. A page
            // cannot prove removal or settle a pending write on the detail endpoint.
            if (state != null && (before < state.stamp || state.writtenAt != null)) continue
            known[video.id] = Membership(true, before)
        }
    }

    private fun membership(id: String) = known[id] ?: details[id]?.control

    @Synchronized fun resolve(user: String?, id: String, parsed: Actions): Actions {
        if (user == null || user != owner) return parsed
        val favorite = membership(id)?.value ?: return parsed
        return parsed.copy(favorite = favorite)
    }

    @Synchronized fun cached(user: String?, id: String): R34Buttons {
        if (owner != user) return R34Buttons()
        val actions = details[id]?.actions?.let { resolve(user, id, it) }
        return R34Buttons(actions, membership(id)?.value ?: actions?.favorite)
    }

    private fun observe(id: String, slot: Entry, request: Long, startedAt: Long, favorite: Boolean) {
        val state = membership(id)
        if (state != null) {
            if (request <= state.stamp) return
            // Ignore lagging reads until the detail confirms the write, but do not
            // pin the local value forever if another client changed it meanwhile.
            val writtenAt = state.writtenAt
            if (writtenAt != null && state.value != favorite && startedAt - writtenAt < 30_000L) return
        }
        val observed = Membership(favorite, request)
        if (id in known) known[id] = observed else slot.control = observed
    }

    // Capture the owner and session together. A late response cannot recreate an evicted
    // entry, cross a logout/login (even to the same user), or undo a newer refresh.
    suspend fun load(id: String, currentUser: () -> String?, fetch: suspend () -> Actions): Actions {
        val user: String?
        val before: Long
        val slot: Entry
        val request: Long
        val startedAt: Long
        synchronized(this) {
            user = currentUser()
            before = session(user)
            slot = entry(id)
            request = ++sequence
            // session() snapshots this stamp for shelf requests. Multiple pages
            // between detail starts carry equivalent positive-only evidence.
            revision = request
            startedAt = nowMillis()
        }
        val parsed = fetch()
        synchronized(this) {
            if (user != currentUser() || user != owner || before < sessionStart) requireLogin()
            if (details[id] !== slot) rejected()
            if (request > slot.published) {
                if (user != null && parsed.hasFavoriteControl) {
                    observe(id, slot, request, startedAt, parsed.favorite)
                }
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
                revision = ++sequence
                shelfStart = revision
                known[id] = Membership(add, revision, nowMillis())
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
