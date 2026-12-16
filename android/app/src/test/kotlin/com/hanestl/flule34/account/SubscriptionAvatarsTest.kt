package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.HttpFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class SubscriptionAvatarsTest {
    private val base = Site.R34.base
    private val model = CollectionItem("1", "Artist", "/models/example-artist/")
    private val member = CollectionItem("2", "Uploader", "/members/34/")

    @Test fun initialsOnlyRowsUseTheMatchingPublicHeader() = runTest {
        val rows = AccountParser.subscriptions(Site.R34, Jsoup.parse("""
            <div class="item ma-row ma-subrow" data-title="Artist"><span class="ma-av">AR</span>
                <a class="ma-row__t" href="/models/example-artist/">Artist</a></div>
            <div class="item ma-row ma-subrow"><span class="ma-av">UP</span>
                <a class="ma-row__t" href="/members/34/">Uploader</a></div>
            <div class="item"><a href="https://example.org/models/fake/">External</a></div>
        """, "$base/my/subscriptions/"))
        assertEquals(listOf(model.path, member.path), rows.map { it.path })
        val calls = mutableListOf<String>()
        val avatars = SubscriptionAvatars { path ->
            calls += path
            when (path) {
                model.path -> AccountParser.modelAvatar(Jsoup.parse("""
                    <img src="/cover.jpg"><div class="brand_image"><div class="brand_image_wrapper">
                        <img data-rd-jpg="/contents/models/87/art.png" src="/blank.gif"></div></div>
                """, base + path))
                member.path -> AccountParser.memberAvatar(Jsoup.parse("""
                    <span class="ma-av"><img src="/other.jpg"></span><div class="ma-hero">
                        <span class="ma-av ma-av--xl"><img data-original="/contents/avatars/34.png"></span></div>
                """, base + path))
                else -> error("Unexpected profile")
            }
        }
        repeat(2) {
            assertEquals(listOf("$base/contents/models/87/art.png", "$base/contents/avatars/34.png"),
                rows.map { avatars.resolve(it) })
        }
        assertEquals(listOf(model.path, member.path), calls)
    }

    @Test fun oldHeadersAndUnsafeOrAbsentImages() {
        fun doc(body: String) = Jsoup.parse(body, base + member.path)
        assertEquals("$base/av.jpg", AccountParser.memberAvatar(doc(
            """<div class="channel_logo"><div class="avatar"><img src="/av.jpg"></div></div>""")))
        assertEquals("$base/p.jpg", AccountParser.modelAvatar(doc(
            """<div class="model-avatar" style="background-image:url(/p.jpg)"></div>""")))
        val missing = doc("""<span class="ma-av"><img src="/other.jpg"></span>
            <div class="ma-hero"><span class="ma-av"><img src="file:///tmp/bad"></span></div>
            <div class="brand_image_wrapper"><img src="/default-avatar.jpg"></div>
            <div class="item"><img src="/video.jpg"></div>""")
        assertEquals("", AccountParser.modelAvatar(missing))
        assertEquals("", AccountParser.memberAvatar(missing))
    }

    @Test fun skipsPopulatedOrNonProfileRowsAndLimitsConcurrentMisses() = runTest {
        var active = 0
        var peak = 0
        var requests = 0
        val avatars = SubscriptionAvatars { path ->
            requests++
            active++
            peak = maxOf(peak, active)
            delay(30)
            active--
            "$base${path}image.png"
        }
        assertEquals("existing", avatars.resolve(model.copy(image = "existing")))
        for (path in listOf("/categories/a/", "/members/34/videos/", "/models/../", "/models/a%2Fb/",
            "//example.org/models/a/", "/members/34/?x=1")) {
            assertEquals("", avatars.resolve(model.copy(path = path)))
        }
        assertEquals(0, requests)
        val results = List(30) { async { avatars.resolve(member.copy(path = "/members/${it % 10 + 1}/")) } }.awaitAll()
        assertEquals(10, requests)
        assertEquals(10, results.distinct().size)
        assertTrue(peak in 1..3)
    }

    @Test fun cancellationIsNotCachedAndRateLimitPausesOtherRows() = runTest {
        var time = 0L
        var count = 0
        val avatars = SubscriptionAvatars(now = { time }) {
            when (++count) {
                1 -> throw CancellationException()
                2 -> throw HttpFailure(429, 90_000L)
                3 -> ""
                else -> "$base/image.jpg"
            }
        }
        try {
            avatars.resolve(model)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals("", avatars.resolve(model))
        time += 61_000L
        assertEquals("", avatars.resolve(member))
        assertEquals(2, count)
        time += 30_000L
        repeat(2) { assertEquals("", avatars.resolve(member)) }
        assertEquals(3, count)
        time += 61_000L
        assertEquals("$base/image.jpg", avatars.resolve(member))
    }
}
