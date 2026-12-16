package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class R34FavoritesTest {
    private val favorites = R34Favorites()
    private val video = Video(Site.R34, "42", "Example", "/video/42/example/")
    private val user = "first"
    private val before = favorites.session(user)
    private fun parse(html: String) = AccountParser.actions(Site.R34, Jsoup.parse(html, Site.R34.base))

    @Test fun shelfOverridesPublicDetailAndOnlySuccessfulWritesChangeMembership() = runTest {
        val detail = parse("""<link rel="canonical" href="/video/42/example/">""")
            .copy(playlists = setOf("7"))
        favorites.listed(user, before, listOf(video))
        fun resolved() = favorites.resolve(user, video.id, detail)
        assertTrue(resolved().favorite)
        assertFalse(favorites.resolve(user, "99", detail).favorite)
        val failure = runCatching {
            favorites.change(user, video.id, !resolved().favorite, null) { rejected() }
        }.exceptionOrNull()
        assertTrue(failure is AccountError)
        assertTrue(resolved().favorite)
        favorites.change(user, video.id, !resolved().favorite, null) { fields ->
            assertEquals(mapOf("action" to "delete_from_favourites", "video_id" to "42",
                "fav_type" to "0", "playlist_id" to "0"), fields)
            assertTrue(resolved().favorite)
        }
        assertEquals(detail, favorites.resolve(user, video.id, detail.copy(favorite = true)))
        assertTrue(runCatching { favorites.listed(user, before, listOf(video)) }.exceptionOrNull() is AccountError)
        assertFalse(resolved().favorite)
        favorites.change(user, video.id, true, null) { assertEquals("add_to_favourites", it["action"]) }
        assertTrue(resolved().favorite)
    }

    @Test fun removingFromPlaylistDoesNotUnfavoriteOrInvalidateShelfRead() = runTest {
        favorites.listed(user, before, listOf(video))
        favorites.change(user, video.id, false, "7") { fields ->
            assertEquals("10", fields["fav_type"])
            assertEquals("7", fields["playlist_id"])
            assertEquals("", fields["album_id"])
        }
        assertTrue(favorites.resolve(user, video.id, Actions()).favorite)
        assertEquals(before.stamp, favorites.session(user).stamp)
    }

    @Test fun logoutAndAccountChangesDiscardShelfHintsAndLateWrites() = runTest {
        favorites.listed(user, before, listOf(video))
        favorites.session(null)
        favorites.session(user)
        assertFalse(favorites.resolve(user, video.id, Actions()).favorite)
        val failure = runCatching {
            favorites.change(user, video.id, true, null) { favorites.session("second") }
        }.exceptionOrNull()
        assertTrue(failure is AccountError)
        assertFalse(favorites.resolve("second", video.id, Actions()).favorite)
    }

    @Test fun explicitAddRetiresShelfHintButMissingOrUnrelatedControlsDoNot() = runTest {
        favorites.listed(user, before, listOf(video))
        val missing = parse("""<div class="video-info">
            <a class="button_fav" hidden></a>
            <a class="button_fav" data-fav-type="10"></a>
            <div class="item"><a class="button_fav"></a></div></div>""")
        assertFalse(missing.hasFavoriteControl)
        suspend fun read(actions: Actions) = favorites.load(video.id, { user }) { actions }
        assertTrue(read(missing).favorite)
        val add = parse("""<div class="video-info"><a class="button_fav" title="Add to favorites"></a></div>""")
        assertTrue(add.hasFavoriteControl)
        assertFalse(read(add).favorite)
        assertEquals(false, favorites.cached(user, video.id).favorite)
        assertFalse(read(missing).favorite)
        favorites.listed(user, favorites.session(user), listOf(video))
        assertTrue(read(missing).favorite)
    }

    @Test fun detailUsesCurrentVisibleFavoriteControlOnly() {
        val html = """<a class="button_fav delete"></a><div id="tab_video_info">
            <a class="button_fav delete" data-fav-type="10"></a>
            <a class="button_fav delete hidden"></a>
            <button class="button_fav" aria-label="Add to favourites"></button></div>"""
        assertTrue(parse(html).hasFavoriteControl)
        assertFalse(parse(html).favorite)
        assertTrue(parse(html.replace("Add to", "Remove from")).favorite)
    }
}
