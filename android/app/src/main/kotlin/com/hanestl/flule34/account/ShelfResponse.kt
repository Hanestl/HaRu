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

internal fun parseShelfPage(site: Site, shelf: Shelf, child: CollectionItem?, path: String, html: String): Page {
    if (html.isEmpty()) return Page() // Reserved by shelfBody for the pagination terminator.
    val doc = Jsoup.parse(html, site.base + path)
    val directory = child == null && (shelf == Shelf.FOLLOWING || shelf == Shelf.PLAYLISTS)
    val selector = shelfSelector(site, shelf, child)
    val section = selector?.let { doc.selectFirst(it) }
    // An async response may be just the cards. Never fall back to recommendations from a
    // full favorites/history page, or to a different block in a fragment.
    val scoped = site == Site.R34 && shelf in setOf(Shelf.FAVORITES, Shelf.HISTORY) ||
        site == Site.HANIME && shelf == Shelf.UPDATES
    if (section == null && scoped && ("mode=async" !in path || doc.head().childrenSize() != 0 ||
            doc.selectFirst("header, footer, nav, [id$=_items]") != null)) rejected()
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
