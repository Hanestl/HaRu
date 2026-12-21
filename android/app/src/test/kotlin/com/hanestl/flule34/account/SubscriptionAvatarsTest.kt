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

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val avatar = "$base/contents/models/87/art.png"
    private val changed = "$base/contents/models/87/updated.webp"

    @Test fun reopeningIndexSkipsNetworkAndOldResultRemainsUsableOnRefreshFailure() = runTest {
        val file = temp.newFile()
        var time = 1_000L
        val first = SubscriptionAvatars({ time }, file) { avatar }
        assertEquals(avatar, first.resolve(model))
        assertTrue(first.diskBytes() > 0L)
        assertFalse(file.readBytes().decodeToString().contains(model.path))
        var requests = 0
        val second = SubscriptionAvatars({ time }, file) {
            if (++requests == 1) throw java.io.IOException("offline")
            changed
        }
        second.restore()
        assertEquals(avatar, second.cached(model.path))
        assertEquals(avatar, second.resolve(model))
        assertEquals(0, requests)
        time += 7L * 24 * 60 * 60 * 1000
        assertEquals(avatar, second.cached(model.path))
        repeat(2) { assertEquals(avatar, second.resolve(model)) }
        assertEquals(1, requests)
        time += 61_000L
        assertEquals(avatar, second.resolve(model) { false }) // New URL, broken bitmap.
        val restarted = SubscriptionAvatars({ time }, file) { changed }
        restarted.restore()
        assertEquals(avatar, restarted.cached(model.path))
        assertEquals(changed, restarted.resolve(model) { it == changed })
        val latest = SubscriptionAvatars({ time }, file) { error("Updated entry should survive restart") }
        latest.restore()
        assertEquals(changed, latest.resolve(model))
    }

    @Test fun brokenUrlIsReparsedOnceAndSharedAcrossConsumers() = runTest {
        var calls = 0
        val avatars = SubscriptionAvatars { calls++; delay(10); changed }
        assertEquals(avatar, avatars.resolve(model.copy(image = avatar)))
        assertEquals(0, calls)
        val result = List(10) { async { avatars.resolve(model, broken = avatar) } }.awaitAll()
        assertTrue(result.all { it == changed })
        assertEquals(1, calls)
    }

    @Test fun privateAndUntrustedImageAddressesAreNotPersisted() = runTest {
        val file = temp.newFile()
        val urls = listOf("$avatar?token=abc", "$avatar#private", avatar.replace("https://", "http://"),
            avatar.replace("https://", "https://user@"), avatar.replace(".com", ".com.invalid"),
            "$base/private/file.png", "$base/contents/avatars/34%2Fprivate.jpg", "$base/contents/avatars/a.html")
        val avatars = SubscriptionAvatars(file = file) { error("Profile not needed") }
        for ((i, url) in urls.withIndex()) {
            assertFalse(persistentAvatar(url))
            avatars.resolve(member.copy(path = "/members/$i/", image = url))
        }
        assertEquals(0L, avatars.diskBytes())
        assertTrue(persistentAvatar("https://images.rule34video.com/contents/avatars/3/3_4.jpg"))
    }

    @Test fun clearingTheIndexInvalidatesOlderRequestsAndUiCallbacks() = runTest {
        val file = temp.newFile()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val avatars = SubscriptionAvatars(file = file) {
            started.complete(Unit)
            finish.await()
            changed
        }
        avatars.resolve(model.copy(image = avatar))
        assertTrue(file.length() > 0L)
        val oldScreen = avatars.generation
        val result = async { avatars.resolve(member) }
        started.await()
        avatars.clear()
        finish.complete(Unit)
        assertEquals("", result.await())
        assertEquals("", avatars.resolve(model.copy(image = avatar), token = oldScreen))
        assertNull(avatars.cached(model.path))
        assertNull(avatars.cached(member.path))
        assertEquals(0L, avatars.diskBytes())
        val restarted = SubscriptionAvatars(file = file) { avatar }
        restarted.restore()
        assertNull(restarted.cached(model.path))
    }

    @Test fun damagedIndexCannotPreventSubscriptionLoading() = runTest {
        val file = temp.newFile().also { it.writeBytes(byteArrayOf(0, 0, 0, 1, 0, 99)) }
        val avatars = SubscriptionAvatars(file = file) { avatar }
        avatars.restore()
        assertNull(avatars.cached(model.path))
        assertEquals(avatar, avatars.resolve(model))
        val restarted = SubscriptionAvatars(file = file) { error("Corrupt entry was replaced") }
        restarted.restore()
        assertEquals(avatar, restarted.resolve(model))
    }

    @Test fun warmsOnlyFourRowsWithoutFillingFromFurtherDownTheList() = runTest {
        for (columns in 1..2) {
            val avatars = SubscriptionAvatars { error("Never call the foreground loader") }
            val entries = (1..80).map { member.copy(path = "/members/$it/") }.toMutableList()
            entries[0] = entries[1]
            entries[2] = entries[2].copy(path = "/categories/test/")
            val loaded = mutableListOf<String>()
            val images = mutableListOf<String>()
            avatars.preloadFirstScreen(entries, columns, { true }, { path ->
                loaded += path
                "$base/contents/avatars/${path.split('/')[2]}.png"
            }) { images += it; true }
            assertEquals(entries.take(4 * columns).map { it.path }.distinct().filter { it.startsWith("/members/") }, loaded)
            assertEquals(loaded.size, images.size)
            for (path in loaded) assertNotNull(avatars.cached(path))
        }
    }

    @Test fun preloadingUsesRestoredUrlsAndPublishesOnlyDecodedPublicImages() = runTest {
        val file = temp.newFile()
        var time = 100L
        val initial = SubscriptionAvatars({ time }, file) { error("Foreground") }
        initial.preloadFirstScreen(listOf(model), 1, { true }, { avatar }) { true }
        val restored = SubscriptionAvatars({ time }, file) { error("Foreground") }
        restored.restore()
        val decoded = mutableListOf<String>()
        restored.preloadFirstScreen(listOf(model, member.copy(image = "$avatar?private=1")), 1,
            { true }, { error("Should not read a profile") }) { decoded += it; true }
        assertEquals(listOf(avatar), decoded)
        assertNull(restored.cached(member.path))
        time += 7L * 24 * 60 * 60 * 1000
        restored.preloadFirstScreen(listOf(model, member), 1, { true }, { changed }) { false }
        assertEquals(avatar, restored.cached(model.path))
        assertNull(restored.cached(member.path))
        restored.preloadFirstScreen(listOf(model), 1, { true }, { changed }) { true }
        assertEquals(changed, restored.cached(model.path))
    }

    @Test fun foregroundIsNeverBlockedByAnOlderPreloadAndItsMappingWins() = runTest {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val avatars = SubscriptionAvatars { changed }
        val warm = async {
            avatars.preloadFirstScreen(listOf(model), 1, { true }, { avatar }) {
                started.complete(Unit)
                release.await()
                true
            }
        }
        started.await()
        avatars.preloadFirstScreen(listOf(model), 1, { true }, { error("duplicate") }) { false }
        assertEquals(changed, avatars.resolve(model))
        release.complete(Unit)
        warm.await()
        assertEquals(changed, avatars.cached(model.path))
    }

    @Test fun sessionChangeAndClearPreventLateWarmWrites() = runTest {
        val file = temp.newFile()
        val avatars = SubscriptionAvatars(file = file) { error("Foreground") }
        var active = true
        avatars.preloadFirstScreen(listOf(model, member), 1, { active }, { avatar }) { active = false; true }
        assertNull(avatars.cached(model.path))
        assertNull(avatars.cached(member.path))
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val warm = async {
            avatars.preloadFirstScreen(listOf(model), 1, { true }, { avatar }) {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        started.await()
        avatars.clear()
        warm.await()
        assertNull(avatars.cached(model.path))
        assertEquals(0L, avatars.diskBytes())
    }

    @Test fun verificationAndRateLimitsAreReportedToTheIdleScheduler() = runTest {
        val avatars = SubscriptionAvatars { error("Foreground") }
        val failures = listOf(HttpFailure(429, 90_000L), com.hanestl.flule34.network.VerificationRequired(base))
        for (failure in failures) {
            try {
                avatars.preloadFirstScreen(listOf(model, member), 1, { true }, { throw failure }) { false }
                fail("Should stop the batch")
            } catch (e: Exception) { assertSame(failure, e) }
            assertNull(avatars.cached(model.path))
        }
    }
}
