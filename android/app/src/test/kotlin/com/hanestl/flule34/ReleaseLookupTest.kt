package com.hanestl.flule34

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ReleaseLookupTest {
    private val tag = "v2.8.0"
    private val name = "HaRu-2.8.0.apk"
    private val legacy = "HaRu-2.8.0-arm64-v8a.apk"
    private val hash = "ab".repeat(32)
    private val base = "$releaseRepository/download/$tag"
    private val requests = mutableListOf<Request>()
    private val feed = """
        <feed xmlns="http://www.w3.org/2005/Atom">
          <entry><title>HaRu beta</title><link rel="alternate" href="$releaseRepository/tag/v3.0.0"/></entry>
          <entry><link rel="alternate" href="https://example.invalid/tag/v9.0.0"/></entry>
          <entry><link rel="alternate" href="$releaseRepository/tag/v4.0.0-rc.1"/></entry>
          <entry><link href="$releaseRepository/tag/$tag" rel="alternate"/>
            <content type="html">&lt;p&gt;Fixes&lt;/p&gt;</content></entry>
        </feed>
    """.trimIndent()

    private fun client(status: Int = 429, api: String = "", xml: String = feed,
                       sums: String = "$hash  ./$name", length: String? = "5321") =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test").code(200)
            val text = when {
                request.url.host == "api.github.com" -> { response.code(status); api }
                request.url.toString() == "$releaseRepository.atom" -> xml
                request.url.toString() == "$base/SHA256SUMS.txt" -> sums
                request.method == "HEAD" && request.url.toString() in listOf("$base/$name", "$base/$legacy") -> {
                    if (length != null) response.header("Content-Length", length)
                    ""
                }
                else -> { response.code(404); "" }
            }
            response.body(text.toResponseBody()).build()
        }.build()

    @Test fun throttledApiFallsBackToStableAtomAndExactAsset() {
        val result = requireNotNull(lookupRelease(client(), false, "2.7.1"))
        assertEquals("2.8.0", result.version)
        assertEquals("Fixes", result.notes)
        assertEquals("$base/$name", result.apk)
        assertEquals(hash, result.hash)
        assertEquals(5321L, result.size)
        assertTrue(result.installable)
        assertEquals(listOf("GET", "GET", "GET", "HEAD"), requests.map { it.method })
    }

    @Test fun atomChecksumsPreferUniversalAndOnlyOfferLegacyToArm64() {
        val oldSum = "$hash  ./$legacy"
        fun candidate(sums: String, arm64: Boolean) =
            requireNotNull(lookupRelease(client(sums = sums), false, "2.7.1", arm64))
        assertFalse(candidate(oldSum, false).installable)
        assertFalse(requests.any { it.method == "HEAD" })
        assertEquals("$base/$legacy", candidate(oldSum, true).apk)
        val result = candidate("$oldSum\n${"a".repeat(64)}  ./$name", true)
        assertEquals("$base/$name", result.apk)
        assertEquals("a".repeat(64), result.hash)
    }

    @Test fun apiAssetCannotUseAnotherApksChecksum() {
        val api = client(200, releaseJson(null), sums = "$hash  ./$legacy")
        val item = requireNotNull(lookupRelease(api, false, "2.7.1", allowLegacyArm64 = true))
        assertFalse(item.installable)
        assertEquals("$base/$name", item.apk)
    }

    @Test fun channelAndCurrentVersionStillApply() {
        assertNull(lookupRelease(client(403), false, "2.8.0"))
        assertEquals(2, requests.size)
        val preview = requireNotNull(lookupRelease(client(403), true, "2.8.0"))
        assertEquals("4.0.0-rc.1", preview.version)
        assertFalse(preview.installable)
    }

    @Test fun atomRecognizesPreviewTitlesAndPromotesAnInstalledRcOnEitherChannel() {
        val xml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><title>HaRu RC1</title><link rel="alternate" href="$releaseRepository/tag/v3.0.0"/></entry>
              <entry><title>HaRu 预发布版</title><link rel="alternate" href="$releaseRepository/tag/v2.9.0"/></entry>
              <entry><title>HaRu 2.8.0</title><link rel="alternate" href="$releaseRepository/tag/$tag"/></entry>
            </feed>
        """.trimIndent()
        assertEquals("2.8.0", lookupRelease(client(xml = xml), false, "2.8.0-rc.1")?.version)
        assertEquals("3.0.0", lookupRelease(client(xml = xml), true, "2.8.0-rc.1")?.version)
        val finalOnly = xml.lineSequence().filterNot { "RC1" in it || "预发布版" in it }.joinToString("\n")
        assertEquals("2.8.0", lookupRelease(client(xml = finalOnly), true, "2.8.0-rc.1")?.version)
    }

    @Test fun validApiWithoutNewerVersionSkipsFeed() {
        assertNull(lookupRelease(client(200, "[]"), false, "2.7.1"))
        assertEquals(1, requests.size)
    }

    @Test fun invalidApiDigestNeverFallsBackToChecksums() {
        for (digest in listOf("", "sha256:", "sha256:invalid", "other:$hash")) {
            requests.clear()
            val result = requireNotNull(lookupRelease(client(200, releaseJson(digest)), false, "2.7.1"))
            assertFalse(result.installable)
            assertEquals(1, requests.size)
        }
    }

    @Test fun absentOrNullDigestStillUsesLegacyChecksums() {
        for (digest in listOf(null, org.json.JSONObject.NULL)) {
            requests.clear()
            val result = requireNotNull(lookupRelease(client(200, releaseJson(digest)), false, "2.7.1"))
            assertTrue(result.installable)
            assertEquals(hash, result.hash)
            assertEquals(listOf("GET", "GET"), requests.map { it.method })
        }
    }

    private fun releaseJson(digest: Any?): String {
        val asset = org.json.JSONObject().put("name", name).put("browser_download_url", "$base/$name")
            .put("size", 5321L).put("digest", digest)
        val entry = org.json.JSONObject().put("tag_name", tag).put("html_url", "$releaseRepository/tag/$tag")
            .put("assets", org.json.JSONArray().put(asset))
        return org.json.JSONArray().put(entry).toString()
    }

    @Test fun onlyUniqueExactChecksumIsAccepted() {
        assertEquals(hash, sumForAsset("${hash.uppercase()} *$name", name))
        assertNull(sumForAsset("$hash  ../$name", name))
        assertNull(sumForAsset("$hash  ./$name\n$hash  $name", name))
        assertNull(sumForAsset("$hash  HaRu-2.8.0-x86.apk", name))
        assertNull(sumForAsset("not-a-hash  $name", name))
    }

    @Test fun missingOrUnreasonableMetadataLeavesOnlyThePage() {
        for (length in listOf(null, "0", "500000001", "invalid")) {
            val result = requireNotNull(lookupRelease(client(length = length), false, "2.7.1"))
            assertEquals("$releaseRepository/tag/$tag", result.page)
            assertFalse(result.installable)
        }
        assertFalse(requireNotNull(lookupRelease(client(sums = "x".repeat(64001)), false, "2.7.1")).installable)
    }

    @Test(expected = IOException::class)
    fun unreadableFeedIsNotReportedAsUpToDate() {
        lookupRelease(client(xml = "<html>error</html>"), false, "2.7.1")
    }
}
