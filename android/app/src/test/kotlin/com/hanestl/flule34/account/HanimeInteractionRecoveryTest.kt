package com.hanestl.flule34.account

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HanimeInteractionRecoveryTest {
    private val cache = HanimeInteractionCache()
    private val owner = "viewer"
    private val session = cache.session { owner }
    private val video = "42"
    private val row = Comment("1", "author", "body", "date", "")

    @Test fun failedReadAfterVoteBlocksOnlyThatRowUntilFreshRead() = runTest {
        val votes = TopLevelVotes()
        var writes = 0
        val oldRead = votes.read {
            assertTrue(votes.submit(row.id) { writes++ })
            assertTrue(runCatching { votes.read { rejected() } }.exceptionOrNull() is AccountError)
            listOf(row)
        }
        assertNull(oldRead)
        assertFalse(votes.canVote(row.id))
        assertTrue(votes.canVote("2"))
        assertFalse(votes.submit(row.id) { writes++ })
        val fresh = listOf(row.copy(liked = true, likes = 1))
        assertEquals(fresh, votes.read { fresh })
        assertEquals(1, writes)
        assertTrue(votes.canVote(row.id))
    }

    @Test fun rejectedVoteLeavesVotingAvailable() = runTest {
        val votes = TopLevelVotes()
        assertTrue(runCatching { votes.submit(row.id) { rejected() } }.exceptionOrNull() is AccountError)
        assertTrue(votes.canVote(row.id))
    }

    @Test fun successfulRootVoteRetiresWarmAndInFlightRowsButReplyVoteDoesNot() = runTest {
        cache.loadComments(session, video) { listOf(row) }
        cache.voted(session, video, row.copy(type = "reply"))
        assertEquals(listOf(row), cache.comments(owner, video))
        val stale = runCatching {
            cache.loadComments(session, video) {
                cache.voted(session, video, row)
                listOf(row)
            }
        }
        assertTrue(stale.exceptionOrNull() is AccountError)
        assertTrue(runCatching { cache.loadComments(session, video) { rejected() } }.isFailure)
        assertNull(cache.comments(owner, video))
        val fresh = listOf(row.copy(disliked = true))
        assertEquals(fresh, cache.loadComments(session, video) { fresh })
    }

    @Test fun ratingAlreadySetUsesPreflightTotalsWithoutAnotherIncrement() = runTest {
        val warm = Actions(favorite = true, likes = 3, disliked = true, dislikes = 1)
        cache.loadButtons(session, video) { warm }
        val current = Actions(liked = true, likes = 20, dislikes = 6)
        cache.ratingChanged(session, video, current, positive = true, enable = true)
        assertEquals(current.copy(favorite = true), cache.buttons(owner, video))
    }

    @Test fun switchingRatingUsesFreshCountsAndRetainsOtherWritesDuringPreflight() = runTest {
        val artist = FollowTarget("artist", "7", "", "")
        val warm = Actions(likes = 3, targets = listOf(artist))
        cache.loadButtons(session, video) { warm }
        val current = Actions(liked = true, likes = 20, dislikes = 6, playlists = setOf("old"))
        val result = cache.loadButtons(session, video) {
            cache.update(session, video) { it.withMembership(true, "new").withMembership(true, null) }
            cache.follow(session, artist.id, true)
            cache.ratingChanged(session, video, current, positive = false, enable = true)
            warm
        }
        assertEquals(warm.copy(likes = 19, disliked = true, dislikes = 7, favorite = true,
            playlists = setOf("new"), subscribed = true), result)
        assertEquals(result, cache.buttons(owner, video))
    }
}
