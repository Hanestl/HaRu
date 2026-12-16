package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

private val field = Regex("""\b(video_(?:alt_url\d*|url)(?:_text)?|video_(?:title|duration|tags|models|categories|id)|preview_url)["']?\s*:\s*(["'])""")

// Scan quoted values without evaluating any of the page script.
internal fun scriptFields(root: Element): Map<String, String> {
    val values = mutableMapOf<String, String>()
    for (script in root.select("script:not([src])")) {
        val source = script.data()
        var offset = 0
        while (offset < source.length) {
            val match = field.find(source, offset) ?: break
            val key = match.groupValues[1]
            val quote = match.groupValues[2].single()
            offset = match.range.last + 1
            val text = StringBuilder()
            while (offset < source.length) {
                val ch = source[offset++]
                if (ch == quote) {
                    val value = Parser.unescapeEntities(text.toString(), false).trim()
                    if (value.isNotEmpty()) values.putIfAbsent(key, value)
                    break
                }
                if (ch != '\\' || offset >= source.length) {
                    text.append(ch)
                    continue
                }
                when (val escaped = source[offset++]) {
                    'u', 'x' -> {
                        val end = offset + if (escaped == 'u') 4 else 2
                        if (end > source.length) break
                        val code = source.substring(offset, end).toIntOrNull(16) ?: break
                        text.append(code.toChar())
                        offset = end
                    }
                    'r', 'n', 't', 'b', 'f', 'v' -> text.append(' ')
                    '\r', '\n' -> Unit
                    else -> text.append(escaped)
                }
            }
        }
    }
    return values
}

private val dimension = Regex("""\d{3,5}\s*[x×]\s*(\d{3,5})""", RegexOption.IGNORE_CASE)
private val progressive = Regex("""(\d{3,4})\s*p\b""", RegexOption.IGNORE_CASE)
private val fileHeight = Regex("""(?:^|[-_/])(\d{3,4})p?\.(?:mp4|m3u8)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
private val videoExt = Regex("""\.(?:mp4|m3u8|webm)(?:[?#]|$)""", RegexOption.IGNORE_CASE)

private fun quality(label: String, url: String): String {
    if (label.contains("8k", true)) return "4320p (8K)"
    if (label.contains("4k", true)) return "2160p (4K)"
    val height = dimension.find(label)?.groupValues?.get(1)
        ?: progressive.find(label)?.groupValues?.get(1)
        ?: label.takeIf { it.length in 3..4 && it.all(Char::isDigit) }
        ?: fileHeight.find(url)?.groupValues?.get(1)
    return when {
        height != null -> "${height}p"
        url.contains(".m3u8", true) -> "HLS"
        else -> "MP4"
    }
}

internal fun mediaHeaders(site: Site) = mapOf(
    "User-Agent" to USER_AGENT, "Referer" to site.base.trimEnd('/') + "/", "Accept" to "*/*",
)

internal fun Element.hanimePreview(): String {
    val clip = absolute(attrOf("[data-preview]", "data-preview"))
    if (clip.isNotEmpty()) return clip
    for (node in select("video[src], video[data-src], video source, [data-url]")) {
        if (node.closest("video#player") != null) continue
        if (node.normalName() == "video" || node.normalName() == "source") {
            val url = node.absolute(node.attr("src")).ifEmpty { node.absolute(node.attr("data-src")) }
            if (url.isNotEmpty()) return url
        }
        // A generic data-url can also point to the watch page rather than a clip.
        val url = node.absolute(node.attr("data-url"))
        if (videoExt.containsMatchIn(url.substringBefore('?').substringBefore('#'))) return url
    }
    return ""
}

internal fun mediaStreams(root: Element, site: Site, fields: Map<String, String>): List<Stream> {
    val headers = mediaHeaders(site)
    val streams = linkedMapOf<String, Stream>()
    fun source(raw: String, label: String, requireExtension: Boolean = false) {
        val url = root.absolute(raw)
        if (url.isBlank() || (requireExtension && !videoExt.containsMatchIn(url))) return
        val stream = Stream(url, quality(label, url), headers)
        val existing = streams[url]
        if (existing == null || existing.quality == "MP4" || existing.quality == "HLS") streams[url] = stream
    }
    for ((key, value) in fields) {
        if (key == "video_url" || (key.startsWith("video_alt_url") && !key.endsWith("_text"))) {
            source(value, fields["${key}_text"].orEmpty())
        }
    }
    val player = root.selectFirst("video#player")
    val elements = when {
        player != null -> player.select("source, video[src], video[data-src]")
        site == Site.R34 && streams.isNotEmpty() -> emptyList()
        else -> root.select("video source, video[src], video[data-src]")
    }
    for (node in elements) {
        if (node.closest(".video-item-container, .playlist-video-card, .item.thumb") != null) continue
        source(firstValue(node.attr("src"), node.attr("data-src")),
            firstValue(node.attr("size"), node.attr("data-quality"), node.attr("height"), node.attr("label")))
    }
    if (site == Site.HANIME) {
        for (node in root.select("[data-url], a[href*=.mp4], a[href*=.m3u8]")) {
            if (node.closest(".video-item-container, .playlist-video-card") != null) continue
            source(firstValue(node.attr("data-url"), node.attr("href")),
                firstValue(node.attr("data-quality"), node.text()), requireExtension = true)
        }
    }
    return streams.values.sortedByDescending { it.quality.substringBefore('p').toIntOrNull() ?: 0 }
}
