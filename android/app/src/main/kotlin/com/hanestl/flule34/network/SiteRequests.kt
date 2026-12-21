package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

data class DiscoveryItem(
    val id: String, val title: String, val path: String, val kind: String,
    val thumbnail: String = "", val total: Int = 0,
    val upScore: Int = 0, val downScore: Int = 0,
)

data class HomeSection(val title: String, val videos: List<Video>)

internal fun segment(kind: String): String = when (kind) {
    "tag" -> "tags"
    "model" -> "models"
    "category" -> "categories"
    "channel" -> "channels"
    else -> throw IllegalArgumentException("Unknown directory")
}

internal fun Site.resolvePage(path: String): HttpUrl {
    val baseUrl = base.toHttpUrl()
    val url = requireNotNull(baseUrl.resolve(path))
    require(url.scheme == baseUrl.scheme && url.host == baseUrl.host && url.port == baseUrl.port)
    require(url.username.isEmpty() && url.password.isEmpty())
    return url
}

internal fun watchUrl(site: Site, id: String): HttpUrl = site.resolvePage("/watch")
    .newBuilder().addQueryParameter("v", id).build()

// Persist only the artist search inputs, never an arbitrary link, page cursor or fragment.
internal fun hanimeArtistLink(href: String): HttpUrl? {
    if (href.isBlank()) return null
    val source = runCatching { Site.HANIME.resolvePage(href) }.getOrNull() ?: return null
    if (source.encodedPath.trimEnd('/') != "/search") return null
    val query = source.queryParameterValues("query").singleOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val url = Site.HANIME.resolvePage("/search").newBuilder().addQueryParameter("query", query)
    for (key in listOf("genre", "sort")) {
        val value = source.queryParameterValues(key).singleOrNull()?.trim().orEmpty()
        if (value.isNotEmpty()) url.addQueryParameter(key, value)
    }
    return url.build()
}

internal fun detailUrl(video: Video): HttpUrl = when (video.site) {
    Site.HANIME -> watchUrl(video.site, video.id)
    Site.R34 -> video.site.resolvePage(video.url.ifBlank { "/video/${video.id}/" }).also {
        require(it.pathSegments.take(2) == listOf("video", video.id))
    }
}

private fun pageBuilder(path: String, page: Int): HttpUrl.Builder {
    val url = Site.R34.resolvePage(path)
    val suffix = if (page > 1) "$page/" else ""
    return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/" + suffix)
}

internal fun directoryUrl(kind: String, page: Int, path: String): HttpUrl {
    val root = path.ifBlank { "/${segment(kind)}/" }
    if (kind != "tag" || page == 1) return pageBuilder(root, page).build()
    return pageBuilder(root, 1).addQueryParameter("mode", "async")
        .addQueryParameter("function", "get_block").addQueryParameter("block_id", "list_tags_tags_list")
        .addQueryParameter("section", "All").addQueryParameter("sort_by", "tag")
        .addQueryParameter("from", page.toString()).build()
}

private val ruleFilters = setOf(
    "sort_by", "flag1", "flag2", "post_date_from", "post_date_to", "duration_from", "duration_to",
    "tag_ids", "category_ids", "model_ids", "temp_skip_items",
)

internal fun feedUrl(site: Site, query: String, page: Int, filters: Map<String, String>): HttpUrl {
    require(page > 0)
    val search = query.trim()
    val path = filters["path"].orEmpty()
    val options = filters.filterValues { it.isNotBlank() } - setOf("path", "minRating", "minRatingVotes")
    if (site == Site.HANIME) {
        if (search.isEmpty() && options.isEmpty() && path != "/search") {
            val home = site.resolvePage("/").newBuilder()
            if (page > 1) home.addQueryParameter("page", page.toString())
            return home.build()
        }
        val request = site.resolvePage("/search").newBuilder()
            .addQueryParameter("query", search).addQueryParameter("page", page.toString())
        for ((name, value) in options) {
            when (name) {
                "tags", "brands", "tags[]", "brands[]" -> value.split('|').filter(String::isNotBlank).forEach {
                    request.addQueryParameter(name.removeSuffix("[]") + "[]", it.trim())
                }
                "genre", "sort", "duration", "date", "broad" -> request.addQueryParameter(name, value)
            }
        }
        return request.build()
    }
    val isSearch = search.isNotEmpty() || (path.isEmpty() && options.isNotEmpty()) || path.trim('/') == "search"
    val request = if (isSearch) {
        site.resolvePage("/search/").newBuilder().apply {
            if (page > 1) {
                addQueryParameter("mode", "async")
                addQueryParameter("function", "get_block")
                addQueryParameter("block_id", "custom_list_videos_videos_list_search")
                addQueryParameter("q", search)
                addQueryParameter("from_videos", page.toString())
            } else if (search.isNotEmpty()) addPathSegment(search).addPathSegment("")
        }
    } else pageBuilder(path.ifBlank { "/latest-updates/" }, page)
    for ((key, value) in options) if (key in ruleFilters) request.setQueryParameter(key, value)
    return request.build()
}
