package com.hanestl.flule34

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal const val updateSource = "https://api.github.com/repos/Hanestl/HaRu/releases"

private fun OkHttpClient.metadata(url: String, accept: String, limit: Long = 2_000_000): String {
    val request = Request.Builder().url(url).header("Accept", accept).build()
    return newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("Release metadata HTTP ${response.code}")
        val body = response.peekBody(limit + 1)
        if (body.contentLength() > limit) throw IOException("Release metadata too large")
        body.string()
    }
}

// GitHub Atom entries lack the API prerelease flag; also recognize numbered and localized titles.
private val previewTitle = Regex(
    """\b(?:alpha|beta|preview|rc|pre[ -]?release)[0-9]*\b|预发布|预览版|测试版|候选版""",
    RegexOption.IGNORE_CASE,
)

private fun OkHttpClient.feedEntries(): JSONArray {
    val xml = metadata("$releaseRepository.atom", "application/atom+xml, application/xml")
    val feed = Jsoup.parse(xml, "", Parser.xmlParser())
    val entries = JSONArray()
    for (entry in feed.select("feed > entry")) {
        val link = entry.children().firstOrNull { it.tagName() == "link" &&
            it.attr("rel") == "alternate" && it.attr("href").startsWith("$releaseRepository/tag/") } ?: continue
        val page = link.attr("href")
        val tag = page.removePrefix("$releaseRepository/tag/")
        if (!isNewer(tag, "0.0.0")) continue
        val content = entry.children().firstOrNull { it.tagName() == "content" }
        val notes = Jsoup.parseBodyFragment(content?.text().orEmpty()).text()
        val title = entry.children().firstOrNull { it.tagName() == "title" }?.text().orEmpty()
        entries.put(JSONObject().put("tag_name", tag).put("html_url", page).put("body", notes)
            .put("prerelease", previewTitle.containsMatchIn(title)))
    }
    if (entries.length() == 0) throw IOException("No release entries in feed")
    return entries
}

private val sumLine = Regex("""^([a-fA-F0-9]{64})[ \t]+\*?(?:\./)?([^/\\]+)$""")

internal fun sumForAsset(sums: String, fileName: String): String? = sums.lineSequence()
    .mapNotNull { sumLine.matchEntire(it.trim()) }
    .filter { it.groupValues[2] == fileName }
    .map { it.groupValues[1].lowercase() }
    .singleOrNull()

internal fun lookupRelease(
    client: OkHttpClient, preview: Boolean, current: String, allowLegacyArm64: Boolean = false,
): Release? {
    val entries = try {
        JSONArray(client.metadata(updateSource, "application/vnd.github+json"))
    } catch (_: IOException) {
        client.feedEntries()
    } catch (_: JSONException) {
        client.feedEntries()
    }
    val item = selectRelease(entries, preview, current, allowLegacyArm64) ?: return null
    // A supplied but invalid digest must not be silently replaced by another source.
    if (item.invalidDigest || item.hash.isNotEmpty()) return item
    val tag = item.page.removePrefix("$releaseRepository/tag/")
    val base = "$releaseRepository/download/$tag"
    return try {
        val sums = client.metadata("$base/SHA256SUMS.txt", "text/plain, application/octet-stream", 64_000)
        // Never use another file’s checksum when the API already selected an APK.
        val names = if (item.apk.isNotEmpty()) listOf(item.apk.substringAfterLast('/'))
            else apkNames(item.version, allowLegacyArm64)
        val (apk, hash) = names.firstNotNullOfOrNull { name ->
            sumForAsset(sums, name)?.let { "$base/$name" to it }
        } ?: return item
        val size = if (item.apk == apk && item.size > 0) item.size else {
            val request = Request.Builder().url(apk).head().build()
            client.newCall(request).execute().use { response ->
                if (response.code != 200) return item
                response.header("Content-Length")?.toLongOrNull() ?: return item
            }
        }
        if (size !in 1..500_000_000L) return item
        item.copy(apk = apk, hash = hash, size = size)
    } catch (_: IOException) {
        item
    }
}
