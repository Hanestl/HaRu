package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import org.jsoup.Jsoup

// An empty page, even page one, may be an unpopulated shell. Only trust a zero
// total on the unique, owner-verified favorites list itself. Never stitch together
// pages from independent readers or treat a pagination 404 as an inventory.
internal fun confirmsEmptyFavorites(user: String, number: Int, html: String): Boolean {
    if (number != 1 || !html.contains("data-total", ignoreCase = true)) return false
    val doc = Jsoup.parse(html, Site.R34.base)
    val list = doc.select("[id=list_videos_my_favourite_videos_items]").singleOrNull() ?: return false
    if (list.attr("data-total") != "0" || AccountParser.profile(Site.R34, doc)?.id != user) return false
    val paging = "#list_videos_my_favourite_videos_pagination, .pagination, [rel=next], a[href*=/my/favourites/videos/2/]"
    if (doc.selectFirst(paging) != null || list.ownText().isNotBlank()) return false
    if (list.childrenSize() == 0) return true
    val message = list.children().singleOrNull() ?: return false
    return message.childrenSize() == 0 && message.`is`(".no-results, .no-videos, .empty-results, .no_results, .no_videos") &&
        !message.`is`(".item, [data-url], [data-video-card-id], [href], [data-total]")
}

// A shelf hit establishes favorite membership, not the contents of the playlist picker.
internal data class R34Buttons(val actions: Actions? = null, val favorite: Boolean? = actions?.favorite)

// A public video page may omit the membership control. Keep account evidence out of
// the shared Detail model, across the separate AccountApi instances used by each screen.
internal class R34Favorites(
    private val capacity: Int = 128,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class Snapshot(val stamp: Long, val startedAt: Long)

    private data class Membership(val value: Boolean, val stamp: Long, val observedAt: Long,
                                  val writtenAt: Long? = null) {
        fun protectedAt(startedAt: Long) = writtenAt != null && startedAt - writtenAt < 30_000L
    }

    private class Entry {
        var actions: Actions? = null
        var loadedAt = 0L
        var control: Membership? = null
        var published = 0L
        val playlistWrites = mutableMapOf<String, Membership>()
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
    private val known = object : LinkedHashMap<String, Membership>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Membership>?) = size > 4096
    }
    private var revision = 0L
    private var sessionStart = 0L
    private var shelfStart = 0L

    @Synchronized fun clear() {
        details.clear()
        known.clear()
        shelfStart = ++sequence
    }

    @Synchronized fun session(user: String?, renew: Boolean = false): Snapshot {
        if (renew || user != owner) {
            details.clear()
            known.clear()
            owner = user
            revision = ++sequence
            sessionStart = revision
            shelfStart = revision
        }
        return Snapshot(revision, nowMillis())
    }

    // A complete empty shelf and a positive page may race even in the same millisecond.
    @Synchronized fun beginShelf(user: String): Snapshot {
        val before = session(user)
        revision = ++sequence
        return before.copy(stamp = revision)
    }

    @Synchronized fun listed(user: String, before: Snapshot, videos: List<Video>, confirmedEmpty: Boolean = false) {
        if (owner != user) requireLogin()
        // Never restore a removal from a page request started before the write.
        if (before.stamp < shelfStart) rejected()
        if (confirmedEmpty && videos.isEmpty()) {
            // Block late pages even for ids that were not yet cached. Preserve newer
            // controls, shelf hits and local writes still in their propagation window.
            shelfStart = before.stamp
            val removed = Membership(false, before.stamp, nowMillis())
            fun reconcile(state: Membership?) =
                if (state != null && (state.stamp > before.stamp || state.protectedAt(before.startedAt))) state else removed
            for (entry in known.entries) entry.setValue(reconcile(entry.value))
            for ((id, slot) in details) {
                if (id !in known) slot.control = reconcile(slot.control)
            }
            return
        }
        for (video in videos) {
            val state = membership(video.id)
            // Ordinary pages prove inclusion only. Use request start, not arrival.
            if (state != null && (before.stamp < state.stamp || state.protectedAt(before.startedAt))) continue
            known[video.id] = Membership(true, before.stamp, nowMillis())
        }
    }

    private fun membership(id: String) = (known[id] ?: details[id]?.control)?.takeIf {
        nowMillis() - it.observedAt in 0L until INTERACTION_FRESH_MS
    }

    @Synchronized fun resolve(user: String?, id: String, parsed: Actions): Actions {
        if (user == null || user != owner) return parsed
        val favorite = membership(id)?.value ?: return parsed
        return parsed.copy(favorite = favorite)
    }

    @Synchronized fun cached(user: String?, id: String): R34Buttons {
        if (owner != user) return R34Buttons()
        val actions = details[id]?.takeIf { nowMillis() - it.loadedAt in 0L until INTERACTION_FRESH_MS }
            ?.actions?.let { resolve(user, id, it) }
        return R34Buttons(actions, membership(id)?.value ?: actions?.favorite)
    }

    private fun observe(id: String, slot: Entry, request: Long, startedAt: Long, favorite: Boolean) {
        val state = membership(id)
        if (state != null) {
            if (request <= state.stamp) return
            // Ignore lagging reads until the detail confirms the write, but do not
            // pin the local value forever if another client changed it meanwhile.
            if (state.value != favorite && state.protectedAt(startedAt)) return
        }
        val observed = Membership(favorite, request, nowMillis())
        if (id in known) known[id] = observed else slot.control = observed
    }

    // Capture the owner and session together. A late response cannot recreate an evicted
    // entry, cross a logout/login (even to the same user), or undo a newer refresh.
    suspend fun load(id: String, currentUser: () -> String?, fetch: suspend () -> Actions): Actions {
        val user: String?
        val before: Snapshot
        val slot: Entry
        val request: Long
        val startedAt: Long
        synchronized(this) {
            user = currentUser()
            before = session(user)
            slot = entry(id)
            request = ++sequence
            revision = request
            startedAt = before.startedAt
        }
        val parsed = fetch()
        synchronized(this) {
            if (user != currentUser() || user != owner || before.stamp < sessionStart) requireLogin()
            if (details[id] !== slot) rejected()
            if (request > slot.published) {
                if (user != null && parsed.hasFavoriteControl) {
                    observe(id, slot, request, startedAt, parsed.favorite)
                }
                // Each list has its own grace period. Older requests can neither
                // confirm a write nor undo it, even if they arrive after expiry.
                var lists = parsed.playlists
                val writes = slot.playlistWrites.iterator()
                while (writes.hasNext()) {
                    val (playlist, pending) = writes.next()
                    val matches = (playlist in lists) == pending.value
                    if (request > pending.stamp && (matches || !pending.protectedAt(startedAt))) {
                        writes.remove()
                    } else if (!matches) {
                        lists = if (pending.value) lists + playlist else lists - playlist
                    }
                }
                slot.loadedAt = nowMillis()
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
            if (user != owner || before.stamp < sessionStart) requireLogin()
            // A deleted list can no longer confirm an earlier add. Retire that override
            // and prevent an in-flight detail response from adding the list back.
            val deletion = nowMillis().let { Membership(false, ++sequence, it, it) }
            for (slot in details.values) {
                slot.playlistWrites[playlist] = deletion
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
            if (user != owner || before.stamp < sessionStart) requireLogin()
            if (playlist == null) {
                revision = ++sequence
                shelfStart = revision
                known[id] = nowMillis().let { Membership(add, revision, it, it) }
            } else {
                val slot = entry(id)
                slot.playlistWrites[playlist] = nowMillis().let { Membership(add, ++sequence, it, it) }
                slot.actions = slot.actions?.let { state ->
                    state.copy(playlists = if (add) state.playlists + playlist else state.playlists - playlist)
                }
            }
        }
    }
}
