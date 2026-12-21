package com.hanestl.flule34

import kotlinx.coroutines.*

import com.hanestl.flule34.account.Profile
import com.hanestl.flule34.account.ACCOUNT_CACHE_MS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProfileSnapshotsTest {
    @Test fun coldSummaryIsImmediateButNeverPretendsToHaveCurrentStatistics() = runTest {
        var now = 1_000L
        val cached = ProfileSummary("Alice", "photo", now, 14L)
        val slot = ProfileSlot("42", cached, wall = { now }, clock = { now })
        assertTrue(slot.hasCachedDetails())
        assertTrue(slot.freshSummary())
        assertFalse(slot.freshDetails())
        assertFalse(slot.freshCount())
        assertEquals(14L, slot.photoVersion)
        slot.readProfile(summaryOnly = true) { error("Unexpected network request") }
        now += PROFILE_SUMMARY_MS
        assertFalse(slot.freshSummary())
        slot.update(null)
        slot.update(Profile("42", "42"))
        slot.update(Profile("73", "Wrong"))
        assertEquals(Profile("42", "Alice", "photo"), slot.member)
        slot.update(Profile("42", "42", subscribers = "17"))
        assertEquals("Alice", slot.member?.name)
        assertEquals("17", slot.member?.subscribers)
        assertFalse(slot.freshSummary())
        slot.preload({ true }) { Profile("42", "New", subscriberCount = 3L) }
        assertEquals("New", slot.member?.name)
        assertTrue(slot.freshSummary() && slot.freshDetails() && slot.freshCount())
        now += ACCOUNT_CACHE_MS
        assertTrue(slot.freshSummary())
        assertFalse(slot.freshDetails() || slot.freshCount())
    }

    @Test fun renameAndAvatarChangePublishImmediatelyAndBlockOlderReads() {
        val updates = mutableListOf<Pair<String, Long>>()
        val slot = ProfileSlot("42", ProfileSummary("Old", "photo", 10, 0),
            publish = { p, version -> updates += p.name to version }, wall = { 50L })
        val oldRead = slot.beginRead()
        slot.renamed(" New ")
        slot.update(Profile("42", "Wrong"), oldRead)
        slot.photoChanged()
        slot.update(Profile("42", "Other"), oldRead)
        assertEquals("New", slot.member?.name)
        assertEquals("photo", slot.member?.avatar)
        assertEquals(listOf("New" to 0L, "New" to 50L), updates)
        assertFalse(slot.freshSummary())
    }

    @Test fun avatarAndNameFiltersRejectSignedAndPrivateInputs() {
        val url = "https://vdownload.hembed.com/avatars/abc.png"
        assertTrue(publicProfileAvatar(Site.HANIME, url))
        assertTrue(publicProfileAvatar(Site.R34, "https://images.rule34video.com/contents/avatars/1/abc.png"))
        for (unsafe in listOf("$url?x=1", "$url#frag", "https://user@vdownload.hembed.com/avatars/abc.png",
            "https://hanime1.me/private/avatars/x.png", "https://example.org/avatars/17.png",
            "https://hanime1.me/user/42/edit", "https://hanime1.me/avatars/image.png/other",
            "https://hanime1.me/avatars/%2Fprivate.png", "http://hanime1.me/avatars/3.jpg",
            "https://hanime1.me.attacker.invalid/avatars/17.png")) {
            assertFalse(publicProfileAvatar(Site.HANIME, unsafe))
        }
        assertFalse(publicProfileAvatar(Site.R34, url))
        assertEquals("芝士", profileName(" 芝士 ", "42"))
        for (unsafe in listOf("42", "  ", "member@example.invalid", "ab\ncd", "abc://invalid", "x".repeat(161))) {
            assertNull(profileName(unsafe, "42"))
        }
    }

    @Test fun versionedPublicAvatarAcceptsOnlyAnExplicitNumericRevision() {
        val image = "https://vdownload.hembed.com/avatars/a-23.webp"
        for (v in listOf("v=43", "1700000000123", "version=4", "t=1")) {
            assertTrue(publicProfileAvatar(Site.HANIME, "$image?$v"))
        }
        for (v in listOf("x=1", "signature=2", "v=1&v=2", "v=4&token=5", "v=4#token",
            "v=", "v=1%26sig%3Da", "v=12345678901234567", "v=1@2", "v=abc", "")) {
            assertFalse(publicProfileAvatar(Site.HANIME, "$image?$v"))
        }
        assertFalse(publicProfileAvatar(Site.HANIME, "https://evil.example/avatars/1.png?v=1"))
        assertFalse(publicProfileAvatar(Site.HANIME, "https://hanime1.me/private/avatars/1.png?v=1"))
        val key = profileImageKey(Site.HANIME, "42", image, 0L)
        assertNotEquals(key, profileImageKey(Site.HANIME, "43", image, 0L))
        assertNotEquals(key, profileImageKey(Site.HANIME, "42", image, 1L))
        assertNotEquals(key, profileImageKey(Site.HANIME, "42", "$image?v=1", 0L))
        assertNotEquals(key, profileImageKey(Site.R34, "42", image, 0L))
    }

    @Test fun signedMediaAddressIsNeverStoredAndOnlyExactPublicRouteCanYieldPixels() {
        val media = "https://vdownload.hembed.com/user/avatar/123.jpg?signature=abc"
        assertFalse(publicProfileAvatar(Site.HANIME, media))
        assertTrue(hanimeMediaAvatar(media))
        for (other in listOf(media.replace("/user/", "/private/"), media.replace("/avatar/", "/videos/"),
            media.replace(".com/", ".com.example/"), media.replace(".com/", ".com:8443/"),
            media.replace("https:", "http:"), media.replace("://", "://name@"), media + "#crop")) {
            assertFalse(hanimeMediaAvatar(other))
        }
    }

    @Test fun missingPixelsRefreshWithoutDroppingTheCachedName() = runTest {
        val cached = ProfileSummary("Known", "", 10L, 0L)
        val slot = ProfileSlot("42", cached, refreshAvatar = true, wall = { 15L })
        assertEquals("Known", slot.member?.name)
        var attempts = 0
        repeat(2) {
            slot.readProfile(summaryOnly = true) {
                attempts++
                Profile("42", "Known", avatar = "https://hanime1.me/avatar.png")
            }
        }
        assertEquals(1, attempts)
        assertTrue(slot.freshSummary())
    }

    @Test fun clockRollbackAllowsRefreshWithoutHidingLastKnownName() {
        val slot = ProfileSlot("42", ProfileSummary("Old", "", 1000, 0), wall = { 999L })
        assertFalse(slot.freshSummary())
        assertEquals("Old", slot.member?.name)
    }

    @Test fun freshNicknameDoesNotBlockDetailsOrIndependentCount() = runTest {
        var now = 10L
        val slot = ProfileSlot("42", ProfileSummary("Name", "", now, 0), wall = { now }, clock = { now })
        var details = 0
        var counts = 0
        suspend fun warm() = slot.preload({ true }, { counts++; 7L }) {
            details++
            Profile("42", "Name")
        }
        warm()
        assertTrue(slot.ready(Site.HANIME))
        assertEquals(7L, slot.member?.subscriberCount)
        assertEquals(ACCOUNT_CACHE_MS, slot.refreshIn(Site.HANIME))
        now += 500L
        slot.update(Profile("42", "Name"))
        now += ACCOUNT_CACHE_MS - 500L
        assertTrue(slot.ready(Site.R34))
        assertFalse(slot.ready(Site.HANIME))
        assertEquals(0L, slot.refreshIn(Site.HANIME))
        warm()
        assertEquals(1, details)
        assertEquals(2, counts)
        now += 500L
        assertTrue(slot.freshSummary())
        warm()
        assertEquals(2, details)
        assertEquals(2, counts)
    }

    @Test fun waitingForBackgroundReadReusesBothResultsAndRetriesMissingCountOnly() = runTest {
        val slot = ProfileSlot("42")
        val release = CompletableDeferred<Unit>()
        val idle = launch(start = CoroutineStart.UNDISPATCHED) {
            slot.preload({ true }, { release.await(); 0L }) { Profile("42", "Known") }
        }
        val visible = launch(start = CoroutineStart.UNDISPATCHED) {
            slot.readProfile(false, subscribers = { error("Duplicate count") }) { error("Duplicate details") }
        }
        assertFalse(visible.isCompleted)
        release.complete(Unit)
        idle.join()
        visible.join()
        assertEquals(0L, slot.member?.subscriberCount)
        slot.invalidate()
        slot.preload({ true }, { null }) { Profile("42", "Known") }
        slot.readProfile(false, subscribers = { 5L }) { error("Duplicate details") }
        assertEquals(5L, slot.member?.subscriberCount)
    }

    @Test fun cancelledPreloadWakesVisibleReaderAndInvalidationRejectsLateReply() = runTest {
        val slot = ProfileSlot("42")
        val idle = launch(start = CoroutineStart.UNDISPATCHED) {
            slot.preload({ true }) { awaitCancellation() }
        }
        val visible = launch(start = CoroutineStart.UNDISPATCHED) {
            slot.readProfile(false) { Profile("42", "Confirmed") }
        }
        idle.cancelAndJoin()
        visible.join()
        assertEquals("Confirmed", slot.member?.name)
        slot.invalidate()
        slot.preload({ true }) { slot.renamed("Edited"); Profile("42", "Old") }
        assertEquals("Edited", slot.member?.name)
        slot.invalidate()
        var current = true
        slot.preload({ current }) { current = false; Profile("42", "Other account") }
        assertEquals("Edited", slot.member?.name)
    }
}
