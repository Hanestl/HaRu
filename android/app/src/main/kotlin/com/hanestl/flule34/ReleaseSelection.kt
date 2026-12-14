package com.hanestl.flule34

import org.json.JSONArray

internal const val releaseRepository = "https://github.com/Hanestl/HaRu/releases"
internal const val notifiedVersion = "flule34.update.notified_version"
private val tagPattern = Regex("""[vV]?([0-9]+[.][0-9]+[.][0-9]+)(?:-([0-9A-Za-z-]+(?:[.][0-9A-Za-z-]+)*))?(?:[+][0-9A-Za-z.-]+)?""")
private val sha256 = Regex("[0-9a-fA-F]{64}")

internal data class Release(
    val version: String, val page: String, val apk: String, val hash: String, val size: Long,
    val notes: String = "",
    val invalidDigest: Boolean = false,
) {
    val installable get() = !invalidDigest && apk.isNotEmpty() && sha256.matches(hash) && size in 1..500_000_000L

    fun acceptsArchive(name: String?, code: Long, installedCode: Long) =
        installable && name == version && code > installedCode
}

private fun comparePart(a: String, b: String): Int {
    val x = a.toLongOrNull()
    val y = b.toLongOrNull()
    return when {
        x != null && y != null -> x.compareTo(y)
        x != null -> -1
        y != null -> 1
        else -> a.compareTo(b)
    }
}

internal fun isNewer(version: String, current: String): Boolean {
    val next = tagPattern.matchEntire(version)?.groupValues ?: return false
    val installed = tagPattern.matchEntire(current)?.groupValues ?: return false
    for ((x, y) in next[1].split('.').zip(installed[1].split('.'))) {
        val difference = comparePart(x, y)
        if (difference != 0) return difference > 0
    }
    if (next[2].isEmpty() || installed[2].isEmpty()) return installed[2].isNotEmpty()
    val a = next[2].split('.')
    val b = installed[2].split('.')
    for ((x, y) in a.zip(b)) {
        val difference = comparePart(x, y)
        if (difference != 0) return difference > 0
    }
    return a.size > b.size
}

internal fun apkNames(version: String, allowLegacyArm64: Boolean) = buildList {
    add("HaRu-$version.apk")
    if (allowLegacyArm64) add("HaRu-$version-arm64-v8a.apk")
}

internal fun selectRelease(
    entries: JSONArray, preview: Boolean, current: String, allowLegacyArm64: Boolean = false,
): Release? {
    var best: Release? = null
    for (i in 0 until entries.length()) {
        val entry = entries.optJSONObject(i) ?: continue
        val tag = entry.optString("tag_name")
        val parsed = tagPattern.matchEntire(tag) ?: continue
        if (entry.optBoolean("draft")) continue
        if (!preview && (entry.optBoolean("prerelease") || parsed.groupValues[2].isNotEmpty())) continue
        val page = entry.optString("html_url")
        if (page != "$releaseRepository/tag/$tag" || !isNewer(tag, best?.version ?: current)) continue
        val version = tag.removePrefix("v").removePrefix("V")
        val assets = entry.optJSONArray("assets") ?: JSONArray()
        val asset = apkNames(version, allowLegacyArm64).firstNotNullOfOrNull { name ->
            val url = "$releaseRepository/download/$tag/$name"
            (0 until assets.length()).firstNotNullOfOrNull { index ->
                assets.optJSONObject(index)?.takeIf { it.optString("name") == name &&
                    it.optString("browser_download_url") == url }
            }
        }
        val digest = asset?.takeUnless { it.isNull("digest") }?.optString("digest")
        val hash = if (digest?.startsWith("sha256:") == true) digest.substringAfter(':').lowercase() else ""
        val notes = if (entry.isNull("body")) "" else entry.optString("body").trim().take(4000)
        best = Release(version, page, asset?.optString("browser_download_url").orEmpty(), hash,
            asset?.optLong("size") ?: 0, notes,
            invalidDigest = digest != null && !sha256.matches(hash))
    }
    return best
}
