package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.hanimeVideos
import com.hanestl.flule34.network.isEmptyFeed
import com.hanestl.flule34.network.ruleVideos
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

// Only an explicit pagination 404 is allowed to return an empty body to the shelf reader.
internal fun shelfBody(page: Int, code: Int, body: String): String = when {
    code == 404 && page > 1 -> ""
    code !in 200..299 || body.isBlank() -> rejected()
    else -> body
}

private fun shelfSelector(site: Site, shelf: Shelf, child: CollectionItem?): String? = when {
    site == Site.HANIME -> when {
        child != null -> null
        shelf == Shelf.FOLLOWING -> ".subscriptions-nav"
        shelf == Shelf.UPDATES -> ".content-padding-new"
        else -> null
    }
    shelf == Shelf.PLAYLISTS && child?.path?.startsWith("/my/playlists/") == true ->
        "#list_videos_my_favourite_videos_items"
    child != null -> null
    else -> when (shelf) {
        Shelf.FAVORITES -> "#list_videos_my_favourite_videos_items"
        Shelf.HISTORY -> "#list_videos_my_watch_history_items"
        Shelf.UPDATES -> "#list_videos_videos_from_my_subscriptions_items"
        Shelf.PLAYLISTS -> "#list_playlists_my_created_playlists_items"
        Shelf.FOLLOWING -> "#list_members_subscriptions_my_subscriptions_items"
        else -> null
    }
}

private fun Element.explicitlyEmpty(site: Site, directory: Boolean): Boolean {
    if (childrenSize() == 0 && text().isBlank()) return true
    if (!directory) return isEmptyFeed(site, this)
    if (selectFirst(".item, .user-tab-item-wrapper, .subscriptions-artist-card") != null) return false
    return selectFirst(".no-results, .no-data, .empty-results, .no_results, .no_data, [data-total=0]") != null
}

// Account tabs and playlists can be embedded alongside unrelated grids. In particular,
// watch pages have their own playlist scroll and search pages reuse content-padding-new.
private fun hanimeShelfVideos(body: Element, playlist: Boolean): Page {
    if (body.selectFirst("#shareBtn-title, video#player, .search-rows-wrapper, .subscriptions-nav") != null) rejected()
    val unrelated = "header, footer, nav, aside, #related-tabcontent, .related-video-width, .recommendations"
    val primary = if (playlist) ".playlist-videos-wrapper" else ".horizontal-row"
    val fallback = if (playlist) "#playlist-scroll, .hover-video-playlist" else ".content-padding-new"
    val row = if (playlist) ".playlist-video-card" else ".user-tab-item-wrapper"
    fun panes(css: String) = body.select(css).filter { it.closest(unrelated) == null }
    val sections = panes(primary).ifEmpty { panes(fallback) }
    val root = when {
        sections.isEmpty() -> body // Only explicitly marked rows can stand alone.
        sections.size == 1 -> sections.single()
        else -> rejected()
    }
    val blank = root.childrenSize() == 0 && root.text().isBlank()
    root.select(unrelated).remove()
    val cards = root.select(row)
    if (cards.isNotEmpty()) {
        // Merge split thumbnail/title links across rows, without including adjacent grids.
        val list = body.appendElement("div")
        for (card in cards) {
            if (card === body) rejected()
            list.appendChild(card)
        }
        val videos = hanimeVideos(list)
        if (videos.isEmpty()) rejected()
        return Page(videos = videos)
    }
    if (root === body) rejected()
    val videos = hanimeVideos(root)
    // Removing an unrelated pane alone is not evidence that the shelf is empty.
    if (videos.isEmpty() && !blank && !isEmptyFeed(Site.HANIME, root)) rejected()
    return Page(videos = videos)
}

internal fun parseShelfPage(site: Site, shelf: Shelf, child: CollectionItem?, path: String, html: String): Page {
    if (html.isEmpty()) return Page() // Reserved by shelfBody for the pagination terminator.
    val doc = Jsoup.parse(html, site.base + path)
    if (site == Site.HANIME && (shelf == Shelf.LIKES || shelf == Shelf.SAVED || shelf == Shelf.HISTORY ||
            shelf == Shelf.PLAYLISTS && child != null)) {
        return hanimeShelfVideos(doc.body(), shelf == Shelf.PLAYLISTS)
    }
    val directory = child == null && (shelf == Shelf.FOLLOWING || shelf == Shelf.PLAYLISTS)
    val selector = shelfSelector(site, shelf, child)
    val section = selector?.let { doc.selectFirst(it) }
    // An empty owned playlist omits its items container entirely. Only trust the
    // explicit empty panel inside the playlist, never unrelated page content.
    if (site == Site.R34 && shelf == Shelf.PLAYLISTS && child?.path?.startsWith("/my/playlists/") == true && section == null) {
        val panel = doc.select("[id=list_videos_my_favourite_videos]").singleOrNull() ?: rejected()
        if (panel.selectFirst(".fs-empty.ma-empty") != null &&
            panel.selectFirst(".item, .fs-pager, [rel=next], a[href*=/video/]") == null) return Page()
        rejected()
    }
    // Only async blocks can arrive as bare cards. A full page or a different block
    // must never replace the requested shelf, even when it contains valid cards.
    if (selector != null && section == null && ("mode=async" !in path || doc.head().childrenSize() != 0 ||
            doc.selectFirst("header, footer, nav, [id$=_items]") != null)) rejected()
    // Hanime returns a full account page with one empty row when there are no lists.
    // The surrounding navigation is not list content, and other tabs also reuse this class.
    if (site == Site.HANIME && directory && shelf == Shelf.PLAYLISTS) {
        val body = doc.body()
        if (body.selectFirst("#shareBtn-title, video#player, .search-rows-wrapper, .subscriptions-nav, form[action*=login] input[type=password]") != null) rejected()
        val rows = body.select(".horizontal-row").filter {
            it.closest("header, footer, nav, aside, .recommendations, #related-tabcontent") == null
        }
        if (rows.size > 1) rejected()
        val row = rows.singleOrNull()
        if (row != null && row.childrenSize() == 0 && row.text().isBlank()) {
            if (body.selectFirst(".user-tab-item-wrapper, a[href*=list=], .pagination, [rel=next]") != null) rejected()
            return Page()
        }
    }
    val root = section ?: doc
    val page = when {
        directory && shelf == Shelf.PLAYLISTS -> Page(AccountParser.playlists(site, root))
        directory -> Page(AccountParser.subscriptions(site, root))
        site == Site.R34 -> Page(videos = ruleVideos(root))
        else -> Page(videos = hanimeVideos(root))
    }
    if (page.empty && !root.explicitlyEmpty(site, directory)) rejected()
    return page
}
