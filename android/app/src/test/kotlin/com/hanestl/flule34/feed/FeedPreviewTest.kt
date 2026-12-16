package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.SiteApi
import com.hanestl.flule34.network.VerificationRequired
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class FeedPreviewTest {
    private val video = Video(Site.HANIME, "fixture", "Local title", "")
    private val requests = mutableListOf<String>()

    private fun api(body: () -> String) = SiteApi(OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request().url.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("test").body(body().toResponseBody()).build()
    }.build())

    @Test fun cardsWithoutClipsUseTheWatchPageByIdAndReuseCachedSources() = runBlocking {
        val api = api {
            requireNotNull(javaClass.getResourceAsStream("/hanime_watch_202608_fragment.html"))
                .bufferedReader().use { it.readText() }
        }
        val card = api.parseVideos(Site.HANIME, """<a href="/watch?v=fixture">Local title</a>""").single()
        val url = resolvePreview(api, card, "")
        assertNotNull(url)
        assertEquals(url, resolvePreview(api, card, ""))
        assertEquals(listOf("${Site.HANIME.base}/watch?v=fixture"), requests)
        assertEquals("720p", api.detail(card).streams.single { it.url == url }.quality)
    }

    @Test fun embeddedClipWinsThenFailedClipFallsBackToLowestKnownQuality() = runBlocking {
        val api = api {
            """<video id="player"><source src="/unlabelled.mp4"><source size="720" src="/high.mp4">
               <source size="240" data-src="/low.mp4?key=a%2Bb&amp;n=2"></video>"""
        }
        val card = api.parseVideos(Site.HANIME, """
            <div class="video-item-container"><a href="/watch?v=fixture"><img src="/cover.jpg"></a>
            <video><source data-src="//cdn.example/clip.mp4"></video></div>
        """).single()
        val clip = requireNotNull(resolvePreview(api, card, ""))
        assertEquals("https://cdn.example/clip.mp4", clip)
        assertTrue(requests.isEmpty())
        assertEquals("${Site.HANIME.base}/low.mp4?key=a%2Bb&n=2", resolvePreview(api, card, clip))
        assertEquals(1, requests.size)
    }

    @Test fun cardMediaIsScopedToItsOwnItemAndPageLinksAreIgnored() {
        val cards = api { error("Unexpected request") }.parseVideos(Site.HANIME, """
            <article><a href="/watch?v=1" data-preview="/preferred.webm" data-url="/other.mp4"></a></article>
            <article><a href="/watch?v=2" data-url="/watch?v=2&amp;next=other.mp4"></a></article>
            <article><a href="/watch?v=3" data-url="/clip.mp4?token=abc"></a></article>
        """)
        assertEquals(listOf("${Site.HANIME.base}/preferred.webm", "", "${Site.HANIME.base}/clip.mp4?token=abc"),
            cards.map { it.preview })
    }

    @Test fun playbackFailureRefreshesCachedDetailsAndAvoidsABrokenSource() = runBlocking {
        val api = api {
            """<video id="player"><source size="360" src="/broken.mp4">
               <source size="480" src="/other-${requests.size}.mp4"></video>"""
        }
        val first = requireNotNull(resolvePreview(api, video, ""))
        assertEquals("${Site.HANIME.base}/broken.mp4", first)
        assertEquals("${Site.HANIME.base}/other-2.mp4", resolvePreview(api, video, first))
        assertEquals(2, requests.size)
    }

    @Test fun challengeAndMissingSourcesDoNotTriggerSearch() = runBlocking {
        val api = api { if (requests.size == 1) "<title>Just a moment...</title>" else "<video></video>" }
        assertTrue(runCatching { resolvePreview(api, video, "") }.exceptionOrNull() is VerificationRequired)
        assertTrue(runCatching { resolvePreview(api, video, "") }.exceptionOrNull() is IOException)
        assertEquals(List(2) { "${Site.HANIME.base}/watch?v=fixture" }, requests)
    }

    @Test fun ruleFallbackStillSearchesByTitleAndMatchesOnlyTheRequestedId() = runBlocking {
        val api = api {
            """<div class="item thumb"><a href="/video/22/b/" data-preview="/wrong.mp4">B</a></div>
               <div class="item thumb"><a href="/video/11/a/" data-preview="/clip.mp4">A</a></div>"""
        }
        val rule = Video(Site.R34, "11", "A", "/video/11/a/")
        assertEquals("${Site.R34.base}/clip.mp4", resolvePreview(api, rule, ""))
        assertTrue(requests.single().startsWith("${Site.R34.base}/search/"))
    }
}
