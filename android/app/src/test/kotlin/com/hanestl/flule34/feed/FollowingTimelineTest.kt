package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.FollowingUpdates
import com.hanestl.flule34.network.FeedPage
import org.junit.Assert.*
import org.junit.Test

class FollowingTimelineTest {
    private val following = Channel("following", "1", "Following")

    @Test fun followReopensEmptyFirstPageAndUnfollowDropsPreviouslyLoadedVideos() {
        for (site in Site.entries) {
            val state = FeedState()
            fun request() = state.homeListing(site, following, 0)
            val empty = request()
            state.acceptPreload(empty, FeedPage(emptyList()))
            assertFalse(state.timeline(empty).more)

            FollowingUpdates.invalidate(site)
            val subscribed = request()
            assertTrue(state.canPreload(subscribed))
            assertEquals(1, state.timeline(subscribed).next)
            val video = Video(site, "1", "Video", "")
            state.acceptPreload(subscribed, FeedPage(listOf(video)))
            assertEquals(listOf(video), state.timeline(request()).videos)

            FollowingUpdates.invalidate(site)
            val removed = state.timeline(request())
            assertTrue(removed.videos.isEmpty())
            assertEquals(1, removed.next)
            assertTrue(removed.more)
        }
    }

    @Test fun latePreloadCannotPublishAfterUnfollowOrThrottleFreshRequest() {
        val state = FeedState()
        val old = state.homeListing(Site.R34, following, 0)
        val pending = state.timeline(old)
        assertTrue(state.canPreload(old))
        FollowingUpdates.invalidate(Site.R34)
        val fresh = state.homeListing(Site.R34, following, 0)
        assertNotEquals(old.cacheKey(), fresh.cacheKey())
        assertFalse(state.canPreload(old))
        state.acceptPreload(old, FeedPage(listOf(Video(Site.R34, "old", "Old", ""))))
        assertTrue(pending.videos.isEmpty())
        assertTrue(state.canPreload(fresh))
        assertTrue(state.timeline(fresh).videos.isEmpty())
    }

    @Test fun subscriptionChangePreservesOtherSiteAndPublicChannel() {
        val state = FeedState()
        val latest = Channel("path", "/latest-updates/", "Latest")
        val publicPage = state.timeline(state.homeListing(Site.R34, latest, 1))
        val otherSite = state.timeline(state.homeListing(Site.HANIME, following, 0))
        FollowingUpdates.invalidate(Site.R34)
        assertSame(publicPage, state.timeline(state.homeListing(Site.R34, latest, 1)))
        assertSame(otherSite, state.timeline(state.homeListing(Site.HANIME, following, 0)))
    }
}
