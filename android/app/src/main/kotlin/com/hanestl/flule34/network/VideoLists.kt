package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.nodes.Element
import kotlin.math.roundToInt

internal fun Element.textOf(css: String) = selectFirst(css)?.text().orEmpty().trim()
internal fun Element.attrOf(css: String, key: String) = selectFirst(css)?.attr(key).orEmpty().trim()
internal fun firstValue(vararg values: String?) = values.firstOrNull { !it.isNullOrBlank() }.orEmpty().trim()

private val archive = Regex("""^(?:https?://web\.archive\.org)?/web/\d+\w*/(?=https?://)""")
internal fun Element.absolute(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val value = raw.trim().replaceFirst(archive, "")
    val url = baseUri().toHttpUrlOrNull()?.resolve(value) ?: return ""
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return ""
    return url.toString()
}

private val imageKeys = listOf("data-rd-src", "data-rd-jpg", "data-rd-webp", "data-webp", "data-original", "data-src", "src")
internal fun Element?.imageUrl(): String {
    if (this == null) return ""
    for (key in imageKeys) absolute(attr(key)).takeIf { it.isNotEmpty() }?.let { return it }
    return ""
}

private val count = Regex("""([\d,.]+)\s*([KMB萬万亿億]?)""", RegexOption.IGNORE_CASE)
internal fun countText(value: String): String {
    val match = count.find(value) ?: return ""
    return match.groupValues[1] + match.groupValues[2]
}

private fun numericCount(value: String): Int {
    val match = count.find(value) ?: return 0
    val times = when (match.groupValues[2].uppercase()) {
        "K" -> 1000
        "M" -> 1000000
        "B" -> 1000000000
        else -> 1
    }
    return ((match.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0) * times).roundToInt()
}

private val rating = Regex("""(\d{1,3})\s*%""")
private val votes = Regex("""\(([\d,.]+\s*[KMB]?)\)""", RegexOption.IGNORE_CASE)

// Only locally filtered pages need a second set of identities for pagination.
internal data class FeedPage(
    val videos: List<Video>, val rawIds: Set<String>? = null,
    // Supplementary translated matches can render while the main page still needs a retry.
    val directFailure: java.io.IOException? = null,
    val end: Boolean = false,
)

internal fun hanimeFeedPage(root: Element): FeedPage {
    val search = root.selectFirst(".search-rows-wrapper") ?: return FeedPage(hanimeVideos(root))
    val pagination = search.select(".search-pagination")
    val last = pagination.isNotEmpty() && pagination.all { pager ->
        pager.selectFirst("a[rel=next]") == null && (
            pager.selectFirst("[aria-disabled=true][aria-label=pagination.next]") != null ||
                pager.childrenSize() == 0 && pager.text().isBlank())
    }
    return FeedPage(hanimeVideos(search), end = last)
}

// Empty searches can have sponsored cards and a page selector, but no empty message.
// Reject a changed result layout rather than treating arbitrary unparsed cards as ads.
private fun Element.onlyHanimeSponsors(): Boolean {
    val search = selectFirst(".search-rows-wrapper") ?: return false
    if (search.selectFirst(".search-pagination") == null || search.selectFirst("#skip-page-form") == null ||
        search.selectFirst("a[href*=watch], [data-video-card-id], a[rel=next]") != null) return false
    val row = search.select(".horizontal-row").singleOrNull() ?: return false
    return row.children().isNotEmpty() && row.children().all { child ->
        child.textOf(".video-item-container .stats-container .stat-item") == "贊助商"
    }
}

// Validate whole feeds only. Account fragments, details and recommendations can lack a list shell.
private val emptyMessage = Regex(
    """\b(?:no (?:matching )?(?:videos?|results?|items?)|nothing (?:was )?found|0 (?:videos?|results?))\b""" +
        """|(?:沒有|没有|暫無|暂无|查無|查无|找不到|未找到|搜尋不到|搜索不到).{0,24}(?:結果|结果|影片|视频|視頻|動畫|动画|作品)""",
    RegexOption.IGNORE_CASE,
)

internal fun isEmptyFeed(site: Site, root: Element): Boolean {
    if (site == Site.HANIME && root.onlyHanimeSponsors()) return true
    val containers = when (site) {
        Site.R34 -> ".thumbs, [id*=list_videos][id$=_items]"
        Site.HANIME -> ".home-rows-videos-wrapper, .search-rows-wrapper, #home-rows-wrapper"
    }
    // Nonempty shells with unknown cards must not replace a working timeline on refresh.
    val lists = root.select(containers)
    val scope = if (lists.isEmpty()) listOf(root) else lists
    if (scope.any { it.selectFirst("a[href*=/video/], a[href*=watch], [data-video-card-id], .video-item-container") != null }) {
        return false
    }
    if (lists.isNotEmpty() && lists.all { it.childrenSize() == 0 && it.text().isBlank() }) return true
    if (root.selectFirst(".no-results, .no-videos, .empty-results, .no_results, .no_videos, .fs-list[data-total=0]") != null) {
        return true
    }
    return emptyMessage.containsMatchIn(root.text())
}

internal fun ruleVideos(root: Element, filters: Map<String, String> = emptyMap()): List<Video> =
    ruleFeedPage(root, filters).videos

internal fun ruleFeedPage(root: Element, filters: Map<String, String>): FeedPage {
    val minRating = filters["minRating"]?.toIntOrNull() ?: 0
    val minVotes = filters["minRatingVotes"]?.toIntOrNull() ?: 0
    val rawIds = if (minRating > 0 || minVotes > 0) hashSetOf<String>() else null
    val items = linkedMapOf<String, Video>()
    for (card in root.select(".item.thumb, .item.ma-v, .item.ma-prow, .item.ma-row")) {
        val link = card.selectFirst("a[href*=/video/]")
        val url = card.absolute(firstValue(link?.attr("href"), card.attr("data-url"))).toHttpUrlOrNull() ?: continue
        val id = url.pathSegments.getOrNull(1) ?: continue
        if (url.pathSegments.first() != "video" || id.isEmpty() || !id.all(Char::isDigit)) continue
        rawIds?.add(id)
        val meta = card.select(".ma-v__m span, .ma-row__m span").map { it.text() }
        val score = firstValue(card.textOf(".thumb_info .rating"), meta.firstOrNull { it.contains('%') })
        val percent = rating.find(score)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 0..100 }
            ?: card.attr("data-rating").toDoubleOrNull()?.takeIf { it in 0.0..5.0 }?.times(20)?.roundToInt()
        val voteCount = votes.find(score)?.value?.let(::numericCount)
        if ((percent ?: 0) < minRating || (voteCount ?: 0) < minVotes) continue
        val image = card.selectFirst("img.thumb") ?: card.selectFirst("img")
        // New cards give both comments and views the legacy .views class.
        val views = firstValue(card.textOf(".video-views-count, .video-card-meta__views"), card.attr("data-views"),
            card.textOf(".thumb_info .views:not(.video-comments-count):not(.video-card-meta__comments)"),
            meta.firstOrNull { it.contains("views", ignoreCase = true) })
        items[id] = Video(
            Site.R34, id, firstValue(card.attr("data-title"), card.textOf(".thumb_title, .ma-v__t, .ma-row__t"),
                link?.attr("title"), image?.attr("alt"), id),
            Site.R34.resolvePage(url.encodedPath).toString(), image.imageUrl(), card.textOf(".ma-dur, .time"),
            card.textOf(".author, .uploader"), countText(views),
            card.absolute(firstValue(card.attr("data-preview"), card.attrOf("[data-preview]", "data-preview"))),
            rating = percent, ratingVotes = voteCount,
            publishedLabel = firstValue(card.textOf(".thumb_info .added"), meta.firstOrNull { it.endsWith("ago", true) }),
        )
    }
    return FeedPage(items.values.toList(), rawIds)
}

private fun cardRoot(link: Element): Element {
    var fallback: Element? = null
    var current: Element? = link
    while (current != null && !current.hasClass("home-rows-videos-wrapper")) {
        if (current.normalName() == "article" || current.hasClass("video-item-container") ||
            current.hasClass("playlist-video-card") || current.hasClass("related-watch-wrap") ||
            current.hasClass("search-doujin-videos")) return current
        if (current.id() == "playlist-scroll" || current.hasClass("hover-video-playlist")) break
        if (fallback == null && current.classNames().any { "video" in it || "card" in it }) fallback = current
        current = current.parent()
    }
    return fallback ?: link
}

// Overlay links can be empty. A shared background may precede the actual lazy cover.
private fun Element.cardCover(): Element? = select("img").firstOrNull { image ->
    val url = image.imageUrl()
    url.isNotBlank() && !url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        .startsWith("card_doujin_background.", ignoreCase = true)
}

// Search cards reuse the same class for duration, approval and views in different orders.
private val mobileTime = Regex("""(?:[0-9]+:)?[0-9]+:[0-5][0-9]""")
private val mobileViews = Regex("""[0-9][0-9.,]*\s*[KMB萬万亿億]?\s*(?:次(?:觀看|观看)?|views?)""", RegexOption.IGNORE_CASE)

internal fun hanimeVideos(root: Element): List<Video> {
    val items = linkedMapOf<String, Video>()
    for (link in root.select("a[href*=watch]")) {
        val url = link.absolute(link.attr("href")).toHttpUrlOrNull() ?: continue
        if (url.encodedPath.trimEnd('/') != "/watch") continue
        val id = url.queryParameter("v")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val card = cardRoot(link)
        val image = link.cardCover() ?: card.cardCover()
        fun field(css: String) = link.textOf(css).ifBlank { card.textOf(css) }
        val stats = link.select(".stats-container .stat-item").ifEmpty { card.select(".stats-container .stat-item") }
        val badges = card.getElementsByClass("card-mobile-duration").map { it.text().trim() }
        val views = firstValue(stats.getOrNull(1)?.text(), field(".video-views"),
            card.selectFirst(".meta-stats")?.takeIf { it.childrenSize() == 0 }?.text(),
            badges.firstOrNull(mobileViews::matches))
        val author = field(".meta-author a, a.card-mobile-user, .subtitle a, .video-meta-data a").ifBlank {
            field(".subtitle, .video-meta-data").substringBefore('•').substringBefore('·').trim()
        }
        val score = stats.firstOrNull()?.text().orEmpty().trim()
        val approval = (score.toIntOrNull() ?: rating.find(score)?.groupValues?.get(1)?.toIntOrNull()
            ?: rating.find(card.text())?.groupValues?.get(1)?.toIntOrNull())?.takeIf { it in 0..100 }
        val published = firstValue(card.attrOf("time[datetime]", "datetime"),
            field(".meta-published, .video-date, .subtitle-time, time"),
            card.select(".meta-stats span").firstOrNull { span ->
                val text = span.text()
                text.endsWith("ago", true) || text.endsWith("前") || text in listOf("今天", "昨天") ||
                    text.equals("today", true) || text.equals("yesterday", true) || text.getOrNull(4) == '-'
            }?.text(),
            field(".subtitle, .video-meta-data").split('•', '·').getOrNull(1))
        // A thumbnail and title can be separate anchors for the same video.
        val previous = items[id]
        val titles = ".home-rows-videos-title, .title, .video-title, .card-mobile-title"
        items[id] = Video(
            Site.HANIME, id, firstValue(previous?.title?.takeUnless { it == id }, link.textOf(titles),
                card.attr("title"), card.textOf(titles), link.attr("title"), image?.attr("alt"), link.text(), id),
            watchUrl(Site.HANIME, id).toString(), firstValue(previous?.thumbnail, image.imageUrl()),
            firstValue(previous?.duration, field(".duration"), badges.firstOrNull(mobileTime::matches)),
            firstValue(previous?.author, author),
            firstValue(previous?.views, countText(views)),
            previous?.preview.orEmpty().ifBlank { card.hanimePreview() },
            rating = previous?.rating ?: approval, publishedLabel = firstValue(previous?.publishedLabel, published),
        )
    }
    return items.values.toList()
}

private fun heading(wrapper: Element): String {
    var scope: Element? = wrapper
    while (scope != null) {
        var sibling = scope.previousElementSibling()
        for (i in 1..4) {
            val node = sibling ?: break
            val title = node.textOf("h3")
            if (title.isNotEmpty()) return title.replace(Regex("""查看\s*更多|arrow_forward_ios"""), "").trim()
            sibling = node.previousElementSibling()
        }
        scope = scope.parent()
    }
    return ""
}

internal fun sections(root: Element): List<HomeSection> = root.select(".home-rows-videos-wrapper").mapNotNull { row ->
    val title = heading(row)
    val videos = hanimeVideos(row)
    if (title.isEmpty() || videos.isEmpty()) null else HomeSection(title, videos)
}

internal fun discovery(root: Element, kind: String): List<DiscoveryItem> {
    val folder = segment(kind)
    val ids = Regex("""/contents/$folder/(\d+)/""")
    val videos = Regex("""([\d,]+)\s*videos?""", RegexOption.IGNORE_CASE)
    val items = linkedMapOf<String, DiscoveryItem>()
    for (link in root.select("a[href*=/$folder/]")) {
        val url = link.absolute(link.attr("href")).toHttpUrlOrNull() ?: continue
        val slug = url.pathSegments.getOrNull(1) ?: continue
        if (url.pathSegments.first() != folder || slug.isEmpty() || slug == "sort") continue
        val holder = link.closest(".item") ?: link.parent() ?: link
        val image = link.selectFirst("img") ?: holder.selectFirst("img")
        val title = firstValue(link.attr("title"), image?.attr("alt"), holder.textOf(".title"), link.text())
        if (title.isBlank()) continue
        val thumbnail = image.imageUrl()
        val id = ids.find(thumbnail)?.groupValues?.get(1) ?: slug
        val path = url.encodedPath.trimEnd('/') + "/"
        val total = numericCount(videos.find(holder.text())?.value.orEmpty())
        items[path] = DiscoveryItem(id, title, path, kind, thumbnail, total)
    }
    return items.values.toList()
}

internal fun parseSuggestions(body: String, kind: String): List<DiscoveryItem> {
    val items = try { JSONObject(body).optJSONArray("items") } catch (_: JSONException) { null } ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        if (item.isNull("id") || item.isNull("title")) return@mapNotNull null
        val id = item.optString("id").trim()
        val title = item.optString("title").trim()
        if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
        DiscoveryItem(id, title, "/${segment(kind)}/$id/", kind, total = numericCount(item.optString("total")))
    }
}
