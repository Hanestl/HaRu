package com.hanestl.flule34.account

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HanimeInteractionCacheTest {
    @Test fun buttonsAndCommentsExpireIndependentlyAndLateReadsCannotUndoClear() = runTest {
        var now = 0L
        val snapshots = HanimeInteractionCache(clock = { now })
        val token = snapshots.session { owner }
        snapshots.loadComments(token, video) { listOf(row) }
        now += 5_000
        snapshots.loadButtons(token, video) { Actions(liked = true) }
        now = INTERACTION_FRESH_MS
        assertNull(snapshots.comments(owner, video))
        assertEquals(true, snapshots.buttons(owner, video)?.liked)
        now += 5_000
        assertNull(snapshots.buttons(owner, video))
        val late = runCatching { snapshots.loadComments(token, video) { snapshots.clear(); listOf(row) } }
        assertTrue(late.isFailure)
        assertNull(snapshots.comments(owner, video))
    }

    private val cache = HanimeInteractionCache(capacity = 2)
    private val owner = "first"
    private val session = cache.session { owner }
    private val video = "42"
    private val row = Comment("1", "author", "body", "date", "")
    private val target = FollowTarget("artist", "7", "", "")

    @Test fun warmStateSurvivesFailuresAndEmptyCommentsAreNotAMiss() = runTest {
        assertNull(cache.buttons(owner, video))
        assertNull(cache.comments(owner, video))
        val actions = Actions(liked = true, likes = 5)
        cache.loadButtons(session, video) { actions }
        cache.loadComments(session, video) { emptyList() }
        assertTrue(runCatching { cache.loadButtons(session, video) { rejected() } }.isFailure)
        assertTrue(runCatching { cache.loadComments(session, video) { rejected() } }.isFailure)
        assertEquals(actions, cache.buttons(owner, video))
        assertEquals(emptyList<Comment>(), cache.comments(owner, video))
        cache.loadComments(session, video) { listOf(row) }
        assertEquals(listOf(row), cache.comments(owner, video))
    }

    @Test fun completedNewerReadsWinIndependentlyForButtonsAndDiscussion() = runTest {
        val latest = Actions(favorite = true)
        val result = cache.loadButtons(session, video) {
            cache.loadButtons(session, video) { latest }
            val comments = cache.loadComments(session, video) {
                cache.loadComments(session, video) { listOf(row) }
                emptyList()
            }
            assertEquals(listOf(row), comments)
            Actions()
        }
        assertEquals(latest, result)
        assertEquals(latest, cache.buttons(owner, video))
        assertEquals(listOf(row), cache.comments(owner, video))
    }

    @Test fun writeDuringRefreshUpdatesBothCallerAndCacheWithoutBlockingNewReads() = runTest {
        val original = Actions(disliked = true, likes = 8, dislikes = 1)
        cache.loadButtons(session, video) { original }
        val updated = cache.loadButtons(session, video) {
            cache.update(session, video) { it.withMembership(true, null) }
            cache.update(session, video) { it.withMembership(true, "list") }
            cache.update(session, video) { it.withRating(true, true) }
            original
        }
        assertEquals(Actions(favorite = true, liked = true, likes = 9, playlists = setOf("list")), updated)
        assertEquals(updated, cache.buttons(owner, video))
        assertEquals(updated, updated.withRating(true, true))
        assertEquals(8, updated.withRating(true, false).likes)
        assertEquals(0, Actions(disliked = true).withRating(false, false).dislikes)
        assertEquals(original, cache.loadButtons(session, video) { original })
    }

    @Test fun creatingPlaylistRetiresOnlyFirstVideoButtonsEvenIfPickerRefreshIsCancelled() = runTest {
        val original = Actions(playlists = setOf("old"))
        cache.loadButtons(session, video) { original }
        cache.loadButtons(session, "other") { original }
        cache.loadComments(session, video) { listOf(row) }
        val stale = runCatching {
            cache.loadButtons(session, video) {
                cache.playlistCreated(session, video)
                original
            }
        }
        assertTrue(stale.exceptionOrNull() is AccountError)
        val cancelled = runCatching {
            cache.loadButtons(session, video) { throw kotlinx.coroutines.CancellationException() }
        }
        assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertNull(cache.buttons(owner, video))
        assertEquals(original, cache.buttons(owner, "other"))
        assertEquals(listOf(row), cache.comments(owner, video))
        val fresh = original.withMembership(true, "new")
        cache.loadButtons(session, video) { fresh }
        assertEquals(fresh, cache.buttons(owner, video))
    }

    @Test fun artistAndPlaylistChangesReachOtherCachedVideos() = runTest {
        val original = Actions(targets = listOf(target), playlists = setOf("5", "6"))
        cache.loadButtons(session, video) { original }
        cache.loadButtons(session, "other") { original }
        val result = cache.loadButtons(session, video) {
            cache.follow(session, target.id, true)
            cache.deletePlaylist(session, "5")
            original
        }
        assertEquals(original.copy(subscribed = true, playlists = setOf("6")), result)
        assertEquals(result, cache.buttons(owner, "other"))
    }

    @Test fun replyCountSurvivesAnOlderReadAndVoteRefreshCanReplaceIt() = runTest {
        cache.loadComments(session, video) { listOf(row) }
        val result = cache.loadComments(session, video) {
            cache.discussionChanged(session, video, row.id)
            listOf(row)
        }
        assertEquals(listOf(row.copy(replies = 1)), result)
        assertEquals(result, cache.comments(owner, video))
        cache.discussionChanged(session, video)
        val voted = listOf(row.copy(replies = 1, liked = true, likes = 1))
        cache.loadComments(session, video) { voted }
        assertEquals(voted, cache.comments(owner, video))
    }

    @Test fun logoutAndSameOwnerReloginDiscardOldReadsAndWrites() = runTest {
        cache.loadButtons(session, video) { Actions(liked = true) }
        cache.loadComments(session, video) { listOf(row) }
        assertNull(cache.buttons(null, video))
        assertNull(cache.comments("second", video))
        val stale = runCatching {
            cache.loadComments(session, video) {
                val guest = cache.session { null }
                assertNull(cache.comments(null, video))
                cache.loadComments(guest, video) { emptyList() }
                cache.session { owner }
                listOf(row)
            }
        }
        assertTrue(stale.exceptionOrNull() is AccountError)
        assertTrue(runCatching { cache.update(session, video) { it.copy(favorite = true) } }.isFailure)
        assertNull(cache.buttons(owner, video))
        assertNull(cache.comments(owner, video))
    }

    @Test fun evictionDropsBothSlotsAndOldReadCannotReplaceReopenedVideo() = runTest {
        cache.loadButtons(session, video) { Actions(liked = true) }
        cache.loadComments(session, video) { listOf(row) }
        val stale = runCatching {
            cache.loadButtons(session, video) {
                cache.loadButtons(session, "2") { Actions() }
                cache.loadButtons(session, "3") { Actions() }
                cache.loadButtons(session, video) { Actions() }
                Actions(liked = true)
            }
        }
        assertTrue(stale.exceptionOrNull() is AccountError)
        assertEquals(Actions(), cache.buttons(owner, video))
        assertNull(cache.comments(owner, video))
    }
}
