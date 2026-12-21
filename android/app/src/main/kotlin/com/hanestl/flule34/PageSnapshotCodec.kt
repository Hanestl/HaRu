package com.hanestl.flule34

import com.hanestl.flule34.account.CollectionItem
import com.hanestl.flule34.account.Page
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.matchesDetail
import com.hanestl.flule34.network.resolvePage
import com.hanestl.flule34.storage.replacementCover
import org.json.JSONArray

// A snapshot cannot contain a playable URL. Rebuild the allowlisted projection even
// when loading a local file. Reject an unsafe row as a unit to preserve page offsets.
private val numeric = Regex("[1-9][0-9]{0,18}")
private val route = Regex("/(?:my/playlists|playlists|models|tags|members|categories|channels)/[^/?#]+(?:/[^/?#]+)?/?")
private fun String.checkedText(): String {
    require(length <= 1024 && !contains("://") && none { it.isISOControl() })
    return this
}

private fun String.checkedRoute(): String {
    require(route.matches(checkedText()))
    val url = Site.R34.resolvePage(this)
    require(url.encodedPath == this && url.pathSegments.none { segment ->
        segment.any { it in "/?#%" || it.code == 92 || it.isISOControl() }
    })
    return this
}

private fun Site.image(url: String): String {
    if (url.isEmpty()) return ""
    val base = Video(this, "", "", "")
    return base.replacementCover(base.copy(thumbnail = url)).orEmpty()
}

internal fun sanitizedHead(site: Site, key: String, head: PageHead): PageHead {
    val (items, videos) = head.content
    require(head.number in 1..500 && items.size + videos.size + head.directory.size <= 512)
    val kind = key.substringAfter('-').substringAfter('-')
    when (kind) {
        "shelf-PLAYLISTS", "shelf-FOLLOWING" -> require(videos.isEmpty() && head.directory.isEmpty())
        "shelf-FAVORITES", "shelf-SAVED", "shelf-LIKES" -> require(items.isEmpty() && head.directory.isEmpty())
        "dir-category", "dir-tag", "dir-model", "dir-channel", "dir-rank" -> require(site == Site.R34 && head.content.empty)
        else -> require(kind.startsWith("home-") && items.isEmpty() && head.directory.isEmpty())
    }
    val collections = items.map { row ->
        val id = row.id.checkedText()
        require(id.isNotBlank() && row.name.checkedText().isNotBlank())
        if (site == Site.HANIME) {
            if (kind == "shelf-FOLLOWING") require(row.path.isEmpty() && id == row.name)
            else require(numeric.matches(id) && row.path == "/playlist?list=$id")
        } else {
            val path = row.path.checkedRoute()
            if (kind == "shelf-PLAYLISTS") {
                require(numeric.matches(id) && path.removePrefix("/my").startsWith("/playlists/$id/"))
            } else require(id == path || path == "/categories/$id/")
        }
        row.copy(image = site.image(row.image))
    }
    val cards = videos.map { row ->
        require(row.site == site && numeric.matches(row.id))
        val url = site.resolvePage(row.url)
        require(row.matchesDetail(url) && url.fragment == null)
        Video(site, row.id, row.title.checkedText(), url.toString(), site.image(row.thumbnail),
            row.duration.checkedText(), row.author.checkedText(), row.views.checkedText(),
            rating = row.rating, ratingVotes = row.ratingVotes, publishedLabel = row.publishedLabel.checkedText())
    }
    val categories = head.directory.map { row ->
        val type = kind.removePrefix("dir-").let { if (it == "rank") "model" else it }
        require(row.kind == type && row.id.checkedText().isNotBlank() && row.title.checkedText().isNotBlank())
        row.path.checkedRoute()
        row.copy(thumbnail = site.image(row.thumbnail))
    }
    return head.copy(content = Page(collections, cards), directory = categories)
}

private fun <T> List<T>.array(encode: (T) -> List<Any?>) = JSONArray().also { json ->
    forEach { json.put(JSONArray(encode(it))) }
}

internal fun encodeHead(head: PageHead): String = JSONArray().put(head.saved).put(head.number).put(head.end)
    .put(head.content.items.array { listOf(it.id, it.name, it.path, it.image, it.videoCount) })
    .put(head.content.videos.array {
        listOf(it.id, it.title, it.url, it.thumbnail, it.duration, it.author, it.views, it.rating, it.ratingVotes, it.publishedLabel)
    }).put(head.directory.array {
        listOf(it.id, it.title, it.path, it.kind, it.thumbnail, it.total, it.upScore, it.downScore)
    }).toString()

private fun JSONArray.intAt(index: Int) = if (isNull(index)) null else getInt(index)
private fun <T> JSONArray.rows(index: Int, decode: (JSONArray) -> T): List<T> {
    val array = getJSONArray(index)
    require(array.length() <= 512)
    return List(array.length()) { decode(array.getJSONArray(it)) }
}

internal fun decodeHead(site: Site, key: String, data: String): PageHead {
    val json = JSONArray(data)
    val items = json.rows(3) {
        CollectionItem(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.intAt(4))
    }
    val videos = json.rows(4) {
        Video(site, it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4),
            it.getString(5), it.getString(6), rating = it.intAt(7), ratingVotes = it.intAt(8), publishedLabel = it.getString(9))
    }
    val directory = json.rows(5) {
        DiscoveryItem(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4),
            it.getInt(5), it.getInt(6), it.getInt(7))
    }
    return sanitizedHead(site, key, PageHead(Page(items, videos), directory, json.getInt(1), json.getBoolean(2), json.getLong(0)))
}
