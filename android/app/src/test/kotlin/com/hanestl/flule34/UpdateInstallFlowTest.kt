package com.hanestl.flule34

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class UpdateInstallFlowTest {
    private val item = Release("9.0.0", "$releaseRepository/tag/v9.0.0",
        "$releaseRepository/download/v9.0.0/HaRu-9.0.0.apk", "a".repeat(64), 1200L)

    @Test fun permissionDenialAllowsRetryAndGrantContinuesExactlyOnce() = runBlocking {
        var granted = false
        var settings = 0
        var installs = 0
        val result = CompletableDeferred<Unit>()
        val flow = UpdateInstallFlow(this, { granted }) {
            assertEquals(item, it)
            installs++
            result.await()
        }
        flow.prompt = item
        repeat(2) { flow.start(item) { settings++ } }
        assertTrue(flow.busy)
        assertEquals(1, settings)
        flow.permissionReturned()
        yield()
        assertFalse(flow.busy)
        assertEquals(item, flow.failed)
        assertEquals(item, flow.prompt)
        assertEquals(0, installs)
        flow.start(item) { settings++ }
        assertEquals(2, settings)
        assertNull(flow.failed)
        granted = true
        repeat(2) { flow.permissionReturned() }
        yield()
        assertTrue(flow.busy)
        flow.start(item) { settings++ }
        yield()
        assertEquals(1, installs)
        result.complete(Unit)
        yield()
        assertFalse(flow.busy)
        assertNull(flow.prompt)
        assertNull(flow.failed)
    }

    @Test fun hidingDuringDownloadKeepsSingleInstallRunningUntilCompletion() = runBlocking {
        val download = CompletableDeferred<Unit>()
        var attempts = 0
        val flow = UpdateInstallFlow(this, { true }) {
            attempts++
            download.await()
        }
        flow.prompt = item
        flow.start(item) { fail("Already allowed") }
        yield()
        flow.dismissPrompt()
        assertNull(flow.prompt)
        assertTrue(flow.busy)
        flow.start(item) { fail("Already allowed") }
        download.complete(Unit)
        yield()
        assertEquals(1, attempts)
        assertFalse(flow.busy)
        assertNull(flow.failed)
        assertNull(flow.prompt)
    }

    @Test fun hiddenDownloadTimeoutAllowsRetryWithoutReopeningPrompt() = runBlocking {
        val download = CompletableDeferred<Unit>()
        var attempts = 0
        val flow = UpdateInstallFlow(this, { true }) {
            if (++attempts == 1) download.await()
        }
        flow.prompt = item
        flow.start(item) { fail("Already allowed") }
        yield()
        flow.dismissPrompt()
        download.completeExceptionally(java.io.InterruptedIOException("timeout"))
        yield()
        assertFalse(flow.busy)
        assertNull(flow.prompt)
        assertEquals(item, flow.failed)
        flow.start(item) { fail("Already allowed") }
        assertNull(flow.failed)
        yield()
        assertEquals(2, attempts)
        assertFalse(flow.busy)
        assertNull(flow.prompt)
    }

    @Test fun failedInstallKeepsPromptAndRetriesDirectly() = runBlocking {
        var attempts = 0
        val flow = UpdateInstallFlow(this, { true }) {
            if (++attempts == 1) error("Rejected by installer")
        }
        flow.prompt = item
        repeat(2) { flow.start(item) { fail("Already allowed") } }
        yield()
        assertEquals(1, attempts)
        assertFalse(flow.busy)
        assertEquals(item, flow.prompt)
        assertEquals(item, flow.failed)
        flow.start(item) { fail("Already allowed") }
        yield()
        assertEquals(2, attempts)
        assertNull(flow.failed)
        assertNull(flow.prompt)
    }

    @Test fun unavailableSettingsDoNotLeavePendingPermission() = runBlocking {
        val flow = UpdateInstallFlow(this, { false }) { fail("Not granted") }
        flow.start(item) { error("Settings unavailable") }
        assertFalse(flow.busy)
        assertEquals(item, flow.failed)
        var requests = 0
        flow.start(item) { requests++ }
        assertEquals(1, requests)
        assertTrue(flow.busy)
        flow.permissionReturned()
        yield()
        assertFalse(flow.busy)
    }

    @Test fun unverifiableReleaseDoesNotRequestPermissionOrInstall() = runBlocking {
        val flow = UpdateInstallFlow(this, { fail("Permission check"); false }) { fail("Install") }
        for (bad in listOf(item.copy(apk = ""), item.copy(hash = ""), item.copy(invalidDigest = true), item.copy(size = 0))) {
            flow.start(bad) { fail("Settings") }
            assertFalse(flow.busy)
        }
    }
}
