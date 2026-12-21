package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class SubscriptionPresentationTest {
    private val row = CollectionItem("artist:72", "Studio", "/search?query=Alias")

    private fun resolve(item: CollectionItem = row, name: String = "Studio", id: String = "72",
                        status: String = "1", user: String = "9", extra: String = ""): String? {
        val doc = Jsoup.parse("""
            <a id="video-artist-name" href="/search?query=Alias">$name</a>
            <input name="subscribe-artist-id" value="$id">
            <input name="subscribe-status" value="$status">
            <input name="subscribe-user-id" value="$user">$extra
        """, Site.HANIME.base)
        return AccountApi.subscribedArtistId(item, doc, "9")
    }

    @Test fun explicitActionUsesTheSubscribedArtistOnTheMatchingDetail() {
        assertEquals("72", resolve())
        assertEquals("72", resolve(name = "Alias", status = "true"))
        assertEquals("72", resolve(CollectionItem("39", "39", ""), name = "39"))
        assertNull(resolve(name = "Studio Extra"))
        assertNull(resolve(id = "39"))
        assertNull(resolve(row.copy(path = "/search?query=Other")))
        assertNull(resolve(user = "10"))
        assertNull(resolve(status = "0"))
        assertNull(resolve(status = ""))
        assertNull(resolve(status = "unknown"))
    }

    @Test fun ambiguousOrMissingSubscriptionDataNeverSelectsAnArtist() {
        val snapshot = CollectionItem("Studio", "Studio", "")
        for (invalid in listOf("", "0", "-2", "42a")) assertNull(resolve(snapshot, id = invalid))
        assertNull(resolve(snapshot, extra = "<input id=subscribe-artist-id value=99>"))
        assertNull(resolve(snapshot, extra = "<input id=subscribe-status value=0>"))
        assertNull(resolve(snapshot, extra = "<a id=video-artist-name>Other</a>"))
        assertNull(AccountApi.subscribedArtistId(snapshot, Jsoup.parse("<input name=subscribe-artist-id value=72>"), "9"))
    }

    @Test fun artistOrderUsesTheOfficialLinkAndDoesNotAssumeUploadDate() {
        assertEquals("最新上市", artistSourceOrder("", "zh"))
        assertEquals("最新上市", artistSourceOrder("/search?query=Studio", "zh"))
        assertEquals("最新上传", artistSourceOrder("/search?query=Studio&sort=最新上傳", "zh"))
        assertNull(artistSourceOrder("/search?query=Studio&sort=unknown", "zh"))
    }

    @Test fun historyUsesRemoteWatchOrderNotPublicationDatesOrViewCounts() {
        val remote = PlaylistOrder.entries.filterNot { it.sortsLoadedRows(history = true) }
        assertEquals(listOf("latest", "popular", "oldest"), remote.map { it.historyParameter })
        assertEquals(listOf(PlaylistOrder.SOURCE), PlaylistOrder.entries.filterNot { it.sortsLoadedRows(false) })
        assertEquals(R.string.shelf_watched_asc, PlaylistOrder.OLDEST.sortLabel(history = true))
        assertEquals(R.string.shelf_published_asc, PlaylistOrder.OLDEST.sortLabel(history = false))
        assertEquals(R.string.shelf_published_desc, PlaylistOrder.NEWEST.sortLabel(history = false))
        assertEquals(R.string.account_popular, PlaylistOrder.VIEWS.sortLabel(history = true))
        assertEquals(R.string.feed_views, PlaylistOrder.VIEWS.sortLabel(history = false))
        assertEquals(R.string.shelf_default_order, RuleListSort.SOURCE.label)
    }
}
