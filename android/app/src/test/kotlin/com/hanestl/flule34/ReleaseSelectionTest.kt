package com.hanestl.flule34

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseSelectionTest {
    private fun entry(tag: String, name: String = "HaRu-${tag.removePrefix("v")}.apk"): JSONObject {
        val apk = JSONObject().put("name", name).put("size", 1200L)
            .put("digest", "sha256:" + "a".repeat(64))
            .put("browser_download_url", "$releaseRepository/download/$tag/$name")
        return JSONObject().put("tag_name", tag).put("html_url", "$releaseRepository/tag/$tag")
            .put("assets", JSONArray().put(apk)).put("body", "Release notes")
    }

    @Test fun channelFiltersDraftsAndSortsUnorderedVersions() {
        val entries = JSONArray().put(entry("v2.8.0")).put(entry("v3.0.0-rc.2"))
            .put(entry("v2.10.0")).put(entry("v3.0.0-rc.10"))
            .put(entry("v4.0.0").put("draft", true)).put(entry("not-a-version"))
        assertEquals("2.10.0", selectRelease(entries, false, "2.7.1")?.version)
        assertEquals("3.0.0-rc.10", selectRelease(entries, true, "2.7.1")?.version)
        assertNull(selectRelease(entries, false, "2.10.0"))
        assertNull(selectRelease(entries, true, "3.0.0"))
    }

    @Test fun bothChannelsPromoteRcToFinalWithoutDowngradingNewerPreviews() {
        val rc = entry("v2.8.0-rc.10").put("prerelease", true)
        val finalRelease = entry("v2.8.0")
        for (preview in listOf(false, true)) {
            for (entries in listOf(JSONArray().put(rc).put(finalRelease), JSONArray().put(finalRelease).put(rc))) {
                val item = requireNotNull(selectRelease(entries, preview, "2.8.0-rc.2"))
                assertEquals("2.8.0", item.version)
                assertTrue(item.acceptsArchive("2.8.0", 20058, 20057))
                assertNull(selectRelease(entries, preview, "2.9.0-beta.1"))
            }
        }
    }

    @Test fun malformedTagsCannotHideAValidUpdateAndNumericIdentifiersDoNotOverflow() {
        val entries = JSONArray().put(entry("v2.8.0")).put(entry("v03.0.0"))
            .put(entry("v3.0.0-rc.02")).put(entry("v3.0.0+build..1"))
        assertEquals("2.8.0", selectRelease(entries, true, "2.7.1")?.version)
        assertTrue(isNewer("2.8.0-rc.10000000000000000000", "2.8.0-rc.9999999999999999999"))
        assertFalse(isNewer("2.8.0-rc.-1", "2.8.0-rc.alpha"))
        assertTrue(isNewer("2.8.0-01beta+001", "2.8.0-1"))
    }

    @Test fun stableIgnoresExplicitPrereleaseAndForeignPage() {
        val entries = JSONArray().put(entry("v2.9.0").put("prerelease", true))
            .put(entry("v3.0.0").put("html_url", "https://example.invalid/"))
        assertNull(selectRelease(entries, false, "2.7.1"))
        assertEquals("2.9.0", selectRelease(entries, true, "2.7.1")?.version)
    }

    @Test fun legacyApkIsArm64OnlyAndUniversalWinsRegardlessOfAssetOrder() {
        val item = entry("v2.8.0", "HaRu-2.8.0-arm64-v8a.apk")
        val entries = JSONArray().put(item)
        fun candidate(arm64: Boolean) = requireNotNull(selectRelease(entries, false, "2.7.1", arm64))
        val base = "$releaseRepository/download/v2.8.0"
        assertEquals("$base/HaRu-2.8.0-arm64-v8a.apk", candidate(true).apk)
        assertFalse(candidate(false).installable)
        val universal = entry("v2.8.0").getJSONArray("assets").getJSONObject(0)
        item.getJSONArray("assets").put(universal)
        assertEquals("$base/HaRu-2.8.0.apk", candidate(true).apk)
        assertEquals("$base/HaRu-2.8.0.apk", candidate(false).apk)
        universal.put("digest", "sha256:bad")
        assertFalse(candidate(true).installable)
    }

    @Test fun onlyExactAssetAndDigestEnableInstallation() {
        val item = entry("v2.8.0")
        fun candidate() = requireNotNull(selectRelease(JSONArray().put(item), false, "2.7.1"))
        assertTrue(candidate().installable)
        assertEquals("Release notes", candidate().notes)
        val asset = item.getJSONArray("assets").getJSONObject(0)
        asset.put("digest", "sha256:" + "z".repeat(64))
        assertFalse(candidate().installable)
        asset.put("digest", "sha256:" + "b".repeat(64))
        asset.put("browser_download_url", "$releaseRepository/download/v2.7.0/other.apk")
        assertFalse(candidate().installable)
    }

    @Test fun archiveMustMatchPromptAndAdvanceTheFullVersionCode() {
        val item = requireNotNull(selectRelease(JSONArray().put(entry("v2.8.0")), false, "2.7.1"))
        assertTrue(item.acceptsArchive("2.8.0", 1L shl 32, 20053))
        assertFalse(item.acceptsArchive("2.8.0", 20054, 1L shl 32))
        assertFalse(item.acceptsArchive("2.8.0", 20053, 20053))
        assertFalse(item.acceptsArchive("2.8.0-rc.1", 20054, 20053))
        assertFalse(item.acceptsArchive(null, 20054, 20053))
    }

    @Test fun previousPromptRecordIsMigrated() {
        assertEquals("2.8.0", importedSettings(mapOf(notifiedVersion to "2.8.0"))[notifiedVersion])
    }

    @Test fun stableOutranksCandidateAndMetadataDoesNotTriggerUpdates() {
        assertTrue(isNewer("v2.8.0", "2.8.0-rc.1"))
        assertFalse(isNewer("2.8.0+52", "2.8.0+51"))
        assertFalse(isNewer("v3.x.0", "2.8.0"))
    }
}
