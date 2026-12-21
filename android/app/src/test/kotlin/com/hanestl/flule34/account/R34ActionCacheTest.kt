package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class R34ActionCacheTest {
    @Test fun membershipExpiresAndClearingRetiresAnOlderRead() = runTest {
        val before = cache.beginShelf(owner)
        cache.listed(owner, before, listOf(video))
        time = INTERACTION_FRESH_MS - 1
        assertEquals(true, buttons().favorite)
        time++
        assertNull(buttons().favorite)
        read { control(false) }
        assertEquals(false, buttons().favorite)
        time += INTERACTION_FRESH_MS
        assertEquals(R34Buttons(), buttons())
        assertTrue(runCatching { read { cache.clear(); control(true) } }.isFailure)
        assertEquals(R34Buttons(), buttons())
    }

    private var time = 0L
    private val cache = R34Favorites(capacity = 2, nowMillis = { time })
    private val video = Video(Site.R34, "42", "Example", "/video/42/example/")
    private val owner = "first"
    private val id = video.id
    private fun buttons() = cache.cached(owner, id)
    private suspend fun read(fetch: suspend () -> Actions) = cache.load(id, { owner }, fetch)
    private fun control(selected: Boolean) = Actions(favorite = selected, hasFavoriteControl = true)

    @Test fun olderShelfDoesNotUndoNewerDetailOrLoseUnrelatedRows() = runTest {
        val oldPage = cache.session(owner)
        assertFalse(read { control(false) }.favorite)
        cache.listed(owner, oldPage, listOf(video, video.copy(id = "99")))
        assertEquals(false, buttons().favorite)
        assertEquals(true, cache.cached(owner, "99").favorite)
        val newer = read {
            cache.listed(owner, cache.session(owner), listOf(video))
            control(false)
        }
        assertTrue(newer.favorite)
        assertTrue(read { Actions() }.favorite)
        assertFalse(read { control(false) }.favorite)
    }

    @Test fun onlyMatchingPostWriteDetailCanEndImmediateLagProtection() = runTest {
        for (add in listOf(true, false)) {
            val beforeWrite = read {
                cache.change(owner, id, add, null) {}
                control(add)
            }
            assertEquals(add, beforeWrite.favorite)
            cache.listed(owner, cache.session(owner), listOf(video))
            assertEquals(add, read { Actions() }.favorite)
            assertEquals(add, read { control(!add) }.favorite)
            val late = read {
                assertEquals(add, read { control(add) }.favorite)
                control(!add)
            }
            assertEquals(add, late.favorite)
            assertEquals(!add, read { control(!add) }.favorite)
            assertEquals(!add, buttons().favorite)
        }
    }

    @Test fun unconfirmedWriteDoesNotMaskExternalChangesForever() = runTest {
        cache.change(owner, id, true, null) {}
        time = 29_999L
        val lagging = read {
            time = 30_000L
            control(false)
        }
        assertTrue(lagging.favorite)
        assertTrue(read { Actions() }.favorite)
        assertFalse(read { control(false) }.favorite)
        assertEquals(false, buttons().favorite)
    }

    @Test fun shelfHitAfterGraceRestoresFavoriteWithoutControlButDelayedPageCannot() = runTest {
        cache.change(owner, id, false, null) {}
        time = 29_999L
        val lagging = cache.session(owner)
        time = 31_000L
        cache.listed(owner, lagging, listOf(video))
        assertFalse(read { Actions() }.favorite)
        cache.listed(owner, cache.session(owner), listOf(video))
        assertTrue(read { Actions() }.favorite)
    }

    @Test fun playlistGraceIsPerListAndUsesRequestStart() = runTest {
        cache.change(owner, id, false, "7") {}
        time = 29_999L
        cache.change(owner, id, true, "8") {}
        val remote = Actions(playlists = setOf("7"))
        assertEquals(setOf("8"), read { time = 31_000L; remote }.playlists)
        assertEquals(setOf("7", "8"), read { remote }.playlists)
        time = 60_000L
        assertEquals(remote, read { remote })
    }

    @Test fun delayedReadsCannotOverrideOrConfirmANewerWriteEvenAfterGrace() = runTest {
        val oldShelf = cache.session(owner)
        val result = read {
            cache.change(owner, id, false, null) {}
            cache.change(owner, id, false, "7") {}
            time = 31_000L
            Actions(favorite = true, hasFavoriteControl = true, playlists = setOf("7"))
        }
        assertFalse(result.favorite)
        assertTrue(result.playlists.isEmpty())
        assertTrue(runCatching { cache.listed(owner, oldShelf, listOf(video)) }.isFailure)
    }

    @Test fun partialHintDoesNotInventPlaylistStateAndRefreshNeverCachesComments() = runTest {
        cache.listed(owner, cache.session(owner), listOf(video))
        assertEquals(R34Buttons(favorite = true), buttons())
        assertNull(cache.cached(owner, "other").favorite)
        val target = FollowTarget("user", "1", "Example", "/members/1/")
        val parsed = Actions(playlists = setOf("7"), targets = listOf(target),
            comments = listOf(Comment("1", "author", "body", "date", "avatar")))
        assertEquals(parsed.copy(favorite = true), read { parsed })
        val warm = buttons()
        assertEquals(parsed.copy(favorite = true, comments = emptyList()), warm.actions)
        assertTrue(runCatching { read { rejected() } }.exceptionOrNull() is AccountError)
        assertEquals(warm, buttons())
        assertTrue(runCatching { cache.change(owner, id, false, "7") { rejected() } }.isFailure)
        assertEquals(warm, buttons())
    }

    @Test fun inFlightRefreshMergesWritesIncludingConfirmedRemoval() = runTest {
        read { Actions(favorite = true) }
        val result = read {
            cache.change(owner, id, false, null) {}
            cache.change(owner, id, true, "7") {}
            assertEquals(Actions(playlists = setOf("7")), buttons().actions)
            Actions(favorite = true, playlists = setOf("8"))
        }
        assertFalse(result.favorite)
        assertEquals(setOf("7", "8"), result.playlists)
        assertEquals(result, buttons().actions)
        cache.change(owner, id, false, "7") {}
        assertEquals(setOf("8"), read { result }.playlists)
    }

    @Test fun readsStartedBeforeWriteCannotConfirmOrRevertIt() = runTest {
        val selected = Actions(playlists = setOf("7"))
        val result = read {
            read {
                cache.change(owner, id, true, "7") {}
                selected
            }
            Actions()
        }
        assertEquals(selected, result)
        assertEquals(selected, read { Actions() })
        assertEquals(selected, read { selected })
        assertEquals(Actions(), read { Actions() })
    }

    @Test fun deletingAPlaylistRetiresItsPendingMembershipAndOlderReads() = runTest {
        val other = Actions(playlists = setOf("8"))
        read { other }
        cache.change(owner, id, true, "7") {}
        val stale = read {
            cache.deletePlaylist(owner, "7") {}
            assertEquals(other, buttons().actions)
            other.copy(playlists = setOf("7", "8"))
        }
        assertEquals(other, stale)
        repeat(2) { assertEquals(other, read { other }) }
        cache.change(owner, id, true, "9") {}
        assertTrue(runCatching { cache.deletePlaylist(owner, "9") { rejected() } }.isFailure)
        assertEquals(setOf("8", "9"), read { other }.playlists)
    }

    @Test fun deletingWhileFirstReadLoadsKeepsUnrelatedMemberships() = runTest {
        val result = read {
            cache.deletePlaylist(owner, "7") {}
            Actions(playlists = setOf("7", "8"), favorite = true)
        }
        assertEquals(Actions(playlists = setOf("8"), favorite = true), result)
        assertEquals(result, buttons().actions)
    }

    @Test fun completedNewerReadWinsAndEvictionRejectsOldRead() = runTest {
        val newer = Actions(favorite = true, playlists = setOf("8"))
        assertEquals(newer, read { read { newer }; Actions() })
        assertEquals(newer, buttons().actions)
        val failure = runCatching {
            read {
                cache.load("2", { owner }) { Actions() }
                cache.load("3", { owner }) { Actions() }
                Actions(favorite = true)
            }
        }.exceptionOrNull()
        assertTrue(failure is AccountError)
        assertEquals(R34Buttons(), buttons())
    }

    @Test fun logoutAndReloginRejectLateResultsEvenForSameUser() = runTest {
        read { Actions(favorite = true) }
        assertEquals(R34Buttons(), cache.cached(null, id))
        assertEquals(R34Buttons(), cache.cached("second", id))
        val failure = runCatching {
            read {
                cache.session(null)
                cache.session(owner)
                Actions(favorite = true)
            }
        }.exceptionOrNull()
        assertTrue(failure is AccountError)
        assertEquals(R34Buttons(), buttons())
        cache.load(id, { null }) { Actions() }
        assertEquals(R34Buttons(), buttons())
    }
}
