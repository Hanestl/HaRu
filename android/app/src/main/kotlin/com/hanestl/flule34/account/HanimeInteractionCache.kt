package com.hanestl.flule34.account

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Shared by detail, card menus and library actions. Only parsed state is retained,
// never the source document, forms, or expanded reply threads.
internal class HanimeInteractionCache(
    private val capacity: Int = 48,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    class Session(val owner: String?)
    private var session = Session(null)
    private var sequence = 0L
    private class Slot<T : Any> {
        var value: T? = null
        var loadedAt = 0L
        fun fresh(now: Long): T? = value?.takeIf { now - loadedAt in 0L until INTERACTION_FRESH_MS }
        var published = 0L
    }
    private class Entry {
        val buttons = Slot<Actions>()
        val comments = Slot<List<Comment>>()
    }
    private val entries = LinkedHashMap<String, Entry>(capacity, .75f, true)

    @Synchronized fun session(renew: Boolean = false, currentUser: () -> String?): Session {
        val owner = currentUser()
        if (renew || owner != session.owner) {
            entries.clear()
            session = Session(owner)
        }
        return session
    }

    @Synchronized fun checkSession(expected: Session) {
        if (session !== expected) requireLogin()
    }

    @Synchronized fun clear() = entries.clear()

    @Synchronized fun buttons(owner: String?, id: String) =
        if (session.owner == owner) entries[id]?.buttons?.fresh(clock()) else null

    @Synchronized fun comments(owner: String?, id: String) =
        if (session.owner == owner) entries[id]?.comments?.fresh(clock()) else null

    suspend fun loadButtons(expected: Session, id: String, fetch: suspend () -> Actions) =
        read(expected, id, Entry::buttons, fetch)

    suspend fun loadComments(expected: Session, id: String, fetch: suspend () -> List<Comment>) =
        read(expected, id, Entry::comments, fetch)

    private suspend fun <T : Any> read(expected: Session, id: String, select: (Entry) -> Slot<T>,
                                       fetch: suspend () -> T): T {
        val entry: Entry
        val request: Long
        synchronized(this) {
            checkSession(expected)
            entry = entries.getOrPut(id) { Entry() }
            if (entries.size > capacity) entries.remove(entries.keys.first())
            request = ++sequence
        }
        val result = fetch()
        currentCoroutineContext().ensureActive()
        synchronized(this) {
            checkSession(expected)
            if (entries[id] !== entry) rejected()
            val slot = select(entry)
            // Return the winner to the caller too: an old response must not roll back the UI.
            if (request > slot.published) {
                slot.value = result
                slot.loadedAt = clock()
                slot.published = request
            }
            return slot.value ?: rejected()
        }
    }

    private fun <T : Any> Slot<T>.change(transform: (T) -> T?) {
        value = value?.let(transform)
        published = ++sequence
    }

    @Synchronized fun update(expected: Session, id: String, change: (Actions) -> Actions) {
        checkSession(expected)
        entries[id]?.buttons?.change(change)
    }

    fun ratingChanged(expected: Session, id: String, preflight: Actions, positive: Boolean, enable: Boolean) {
        val rating = preflight.withRating(positive, enable)
        // Membership and subscription writes may have completed during the preflight.
        update(expected, id) {
            it.copy(liked = rating.liked, disliked = rating.disliked, likes = rating.likes, dislikes = rating.dislikes)
        }
    }

    @Synchronized fun follow(expected: Session, artist: String, enable: Boolean) {
        checkSession(expected)
        for (entry in entries.values) {
            val actions = entry.buttons.value
            if (actions == null || actions.targets.any { it.id == artist }) {
                entry.buttons.change { it.copy(subscribed = enable) }
            }
        }
    }

    @Synchronized fun playlistCreated(expected: Session, firstVideo: String) {
        checkSession(expected)
        // The create response has no playlist ID. Retire older reads as well as the warm value.
        entries[firstVideo]?.buttons?.change { null }
    }

    @Synchronized fun deletePlaylist(expected: Session, playlist: String) {
        checkSession(expected)
        for (entry in entries.values) entry.buttons.change { it.copy(playlists = it.playlists - playlist) }
    }

    @Synchronized fun voted(expected: Session, id: String, comment: Comment) {
        checkSession(expected)
        // Retire stale form fields, including in-flight reads, before the UI reloads.
        if (comment.type == "comment") entries[id]?.comments?.change { null }
    }

    @Synchronized fun discussionChanged(expected: Session, id: String, replyTo: String? = null) {
        checkSession(expected)
        entries[id]?.comments?.change { rows ->
            if (replyTo == null) rows else rows.map {
                if (it.id == replyTo) it.copy(replies = it.replies + 1) else it
            }
        }
    }
}

internal fun Actions.withMembership(add: Boolean, playlist: String?) =
    if (playlist == null) copy(favorite = add)
    else copy(playlists = if (add) playlists + playlist else playlists - playlist)

internal fun Actions.withRating(positive: Boolean, enable: Boolean): Actions {
    val like = if (positive) enable else liked && !enable
    val dislike = if (!positive) enable else disliked && !enable
    fun count(value: Int, before: Boolean, after: Boolean) = when {
        before == after -> value
        after -> value + 1
        else -> (value - 1).coerceAtLeast(0)
    }
    return copy(liked = like, disliked = dislike, likes = count(likes, liked, like),
        dislikes = count(dislikes, disliked, dislike))
}
