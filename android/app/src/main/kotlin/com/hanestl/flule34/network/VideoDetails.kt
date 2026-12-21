package com.hanestl.flule34.network

import com.hanestl.flule34.Detail
import com.hanestl.flule34.HanimeTag
import com.hanestl.flule34.HanimeArtistSearch
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document
import java.io.IOException

private fun videoSchema(value: Any?, depth: Int = 0): JSONObject? {
    if (depth > 10) return null
    when (value) {
        is JSONObject -> {
            if (value.optString("@type") == "VideoObject") return value
            return videoSchema(value.opt("@graph"), depth + 1)
        }
        is JSONArray -> for (index in 0 until value.length()) {
            videoSchema(value.opt(index), depth + 1)?.let { return it }
        }
    }
    return null
}

private fun JSONObject?.field(name: String): String = when (val raw = this?.opt(name)) {
    is String, is Number -> raw.toString()
    is JSONArray -> raw.optString(0)
    else -> ""
}

private fun JSONObject?.views(): String {
    val stats = this?.optJSONArray("interactionStatistic") ?: return ""
    for (index in 0 until stats.length()) {
        val row = stats.optJSONObject(index) ?: continue
        if (row.optJSONObject("interactionType").field("@type") == "WatchAction") return row.field("userInteractionCount")
    }
    return ""
}

private fun duration(value: String): String {
    val match = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").matchEntire(value) ?: return ""
    val (h, m, s) = match.destructured
    val prefix = if (h.isEmpty()) m.ifEmpty { "0" } else "$h:${m.padStart(2, '0')}"
    return "$prefix:${s.padStart(2, '0')}"
}

internal fun parseDetail(video: Video, root: Document): Detail {
    val canonical = root.absolute(firstValue(root.attrOf("link[rel=canonical]", "href"),
        root.attrOf("meta[property=og:url]", "content"))).toHttpUrlOrNull()
    val expected = when (video.site) {
        Site.R34 -> canonical?.pathSegments?.takeIf { it.first() == "video" }?.getOrNull(1)
        Site.HANIME -> canonical?.queryParameter("v")
    }
    if (!expected.isNullOrEmpty() && expected != video.id) throw IOException("Unexpected video")
    return when (video.site) {
        Site.R34 -> ruleDetail(video, root)
        Site.HANIME -> hanimeDetail(video, root)
    }
}

private fun ruleDetail(video: Video, root: Document): Detail {
    val fields = scriptFields(root)
    val schema = root.select("script[type=application/ld+json]").firstNotNullOfOrNull { script ->
        try { videoSchema(JSONTokener(script.data()).nextValue()) } catch (_: JSONException) { null }
    }
    val uploader = root.select(".col").firstOrNull { it.textOf(".label").equals("Uploaded by", true) }
        ?.selectFirst("a[href*=/members/]")
    val memberPath = root.absolute(uploader?.attr("href")).toHttpUrlOrNull()
        ?.takeIf { it.host == video.site.base.toHttpUrlOrNull()?.host }?.encodedPath.orEmpty()
    val memberId = Regex("/members/([0-9]+)/?").matchEntire(memberPath)?.groupValues?.get(1).orEmpty()
    val updated = video.copy(
        title = firstValue(fields["video_title"], schema.field("name"), root.textOf("h1"), video.title),
        author = firstValue(uploader?.attrOf("img", "alt"), uploader?.text(), video.author),
        thumbnail = firstValue(root.absolute(fields["preview_url"]), root.absolute(schema.field("thumbnailUrl")),
            root.absolute(root.attrOf("meta[property=og:image]", "content")), video.thumbnail),
        duration = firstValue(fields["video_duration"], duration(schema.field("duration")), video.duration),
        views = firstValue(schema.views(), video.views),
    )
    val collections = mutableListOf<DiscoveryItem>()
    fun metadata(kind: String): List<String> {
        val names = linkedSetOf<String>()
        for (chip in root.select(".js-video-vote-chip[data-item-type=$kind]")) {
            val link = chip.selectFirst("a[href]") ?: continue
            val title = firstValue(link.textOf("span"), link.attrOf("img", "alt"), link.text())
            if (title.isBlank()) continue
            names.add(title)
            val url = runCatching { Site.R34.resolvePage(link.attr("href")) }.getOrNull() ?: continue
            if (url.pathSegments.firstOrNull() != segment(kind) || url.pathSegments.getOrNull(1).isNullOrBlank()) continue
            val path = url.encodedPath.trimEnd('/') + "/"
            val id = chip.attr("data-item-id").ifBlank { url.pathSegments[1] }
            fun score(attr: String) = chip.attr(attr).trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
            collections.add(DiscoveryItem(id, title, path, kind,
                thumbnail = link.selectFirst("img").imageUrl(),
                upScore = score("data-up-score"), downScore = score("data-down-score")))
        }
        val key = if (kind == "category") "video_categories" else "video_${kind}s"
        return names.toList().ifEmpty { fields[key].orEmpty().split(',').map(String::trim).filter(String::isNotBlank).distinct() }
    }
    val tags = metadata("tag")
    val categories = metadata("category")
    val artists = metadata("model")
    return Detail(updated, mediaStreams(root, video.site, fields),
        firstValue(schema.field("description"), root.attrOf("meta[name=description]", "content")),
        tags = tags, related = ruleVideos(root).filterNot { it.id == video.id }.take(12),
        categories = categories, artists = artists, collections = collections.distinctBy { it.kind to it.path },
        uploader = firstValue(uploader?.attrOf("img", "alt"), uploader?.text()), uploaderId = memberId,
        uploaderAvatar = uploader?.selectFirst("img").imageUrl(),
        uploaderVerified = uploader?.selectFirst(".verified-status") != null)
}

private fun hanimeDetail(video: Video, root: Document): Detail {
    val panel = root.selectFirst(".video-description-panel:has(.video-caption-text)")
        ?: root.selectFirst(".video-details-wrapper:has(.video-caption-text)")
        ?: root.selectFirst(".video-description-panel")
    val body = panel?.selectFirst(".video-caption-text") ?: root.selectFirst(".video-caption-text")
    val uploader = firstValue(body?.textOf("a[href*=/user/]"), panel?.textOf("a[href*=/user/]"))
    val author = firstValue(root.textOf("#video-artist-name"), uploader)
    val countLabel = Regex("觀看次數|观看次数")
    val stats = Regex("""(?:觀看次數|观看次数)\s*[:：]\s*([\d,.]+(?:\s*[KMB萬万亿億])?)(?:\s*次?\s*(\d{4}-\d{2}-\d{2}))?""", RegexOption.IGNORE_CASE)
        .find(root.select(".video-details-wrapper, .video-description-panel").text())
    val views = stats?.groupValues?.get(1)
    val published = stats?.groupValues?.get(2)
    val heading = sequenceOf(body?.previousElementSibling()).plus(panel?.children().orEmpty().asSequence())
        .filterNotNull().filter { it !== body && it.selectFirst(".video-caption-text") == null }
        .map { it.text().trim() }.firstOrNull { it.isNotEmpty() && !countLabel.containsMatchIn(it) }.orEmpty()
    val updated = video.copy(
        title = firstValue(root.textOf("#shareBtn-title"), root.textOf("h1"),
            root.attrOf("meta[property=og:title]", "content"), video.title),
        thumbnail = firstValue(root.absolute(root.attrOf("meta[property=og:image]", "content")),
            root.absolute(root.attrOf("video#player", "poster")), video.thumbnail),
        views = firstValue(views, video.views), author = firstValue(author, video.author),
        publishedLabel = firstValue(published, video.publishedLabel),
    )
    val rawCaption = body?.text().orEmpty().trim()
    val caption = if (uploader.isBlank()) rawCaption else rawCaption.replaceFirst(
        Regex("""^由\s*${Regex.escape(uploader)}\s*上[傳传]\s*(?:[·•・]\s*)?"""), "")
    val description = firstValue(caption, root.textOf(".description"), root.attrOf("meta[name=description]", "content"))
    val categories = linkedSetOf<String>()
    val artists = linkedSetOf<String>()
    val tags = linkedSetOf<String>()
    val tagCounts = mutableMapOf<String, Int>()
    val hanimeTags = mutableMapOf<String, HanimeTag>()
    val artistSearches = mutableMapOf<String, HanimeArtistSearch>()
    val countPattern = Regex("[0-9]+")
    val links = root.select("a[href*=/tags/], .video-tags a, [class*=tag] a, a[href*=tags%5B], " +
        "a[href*=genre=], .video-info .category, .video-info .genre, a[href*=/artist], a[href*=/brand], #video-artist-name")
    for (link in links) {
        if (link.closest("nav, [class*=main-nav]") != null ||
            link.selectFirst(".material-icons, .material-icons-outlined") != null) continue
        val name = link.text().replace(Regex("""\(\s*\d+\s*\)\s*$"""), "").removePrefix("#").trim()
        if (name.length !in 1..120) continue
        val href = link.attr("href")
        val url = root.absolute(href).toHttpUrlOrNull()
        val tag = url?.queryParameter("tags[]")?.trim().orEmpty()
        val genre = url?.queryParameter("genre")?.trim().orEmpty()
        when {
            link.id() == "video-artist-name" || "/artist" in href || "/brand" in href -> {
                artists.add(name)
                val source = link.closest("a[href]") ?: link.selectFirst("a[href]")
                val artistHref = source?.attr("href").orEmpty()
                hanimeArtistLink(root.absolute(artistHref).ifBlank { artistHref })?.let { artist ->
                    artistSearches[name] = HanimeArtistSearch(artist.queryParameter("query").orEmpty(),
                        artist.queryParameter("genre").orEmpty(), artist.queryParameter("sort").orEmpty())
                }
            }
            // A tag link can constrain the genre too. The chip text is only a display label.
            tag.isNotEmpty() -> {
                tags.add(name)
                hanimeTags[name] = HanimeTag(tag, genre)
                val label = link.textOf("span[style*=color: #aaa], span[style*=color:#aaa]")
                val count = countPattern.find(label)?.value?.toIntOrNull()
                if (count != null && count > 0) tagCounts[name] = count
            }
            genre.isNotEmpty() || link.hasClass("category") || link.hasClass("genre") -> categories.add(name)
            href.isNotBlank() -> tags.add(name)
        }
    }
    val wrapper = root.selectFirst("#video-playlist-wrapper")
    val series = root.selectFirst("#playlist-scroll, .hover-video-playlist") ?: wrapper
    val episodes = series?.let(::hanimeVideos).orEmpty().distinctBy { it.id }
    val excluded = episodes.mapTo(mutableSetOf(video.id)) { it.id }
    val related = hanimeVideos(root.selectFirst("#related-tabcontent") ?: root)
        .filterNot { it.id in excluded }.distinctBy { it.id }
    return Detail(updated, mediaStreams(root, video.site, emptyMap()), description, tags.toList(), related, episodes,
        categories = categories.toList(), artists = artists.toList(), uploader = uploader,
        seriesTitle = (wrapper ?: series)?.textOf("h4").orEmpty(), descriptionTitle = heading,
        tagCounts = tagCounts, hanimeTags = hanimeTags, hanimeArtistSearches = artistSearches)
}
