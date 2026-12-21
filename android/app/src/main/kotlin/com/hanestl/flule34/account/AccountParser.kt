package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.network.absolute
import com.hanestl.flule34.network.imageUrl
import com.hanestl.flule34.network.resolvePage
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class Profile(val id: String, val name: String, val avatar: String = "",
    val verified: Boolean = false, val subscribers: String = "", val stats: List<String> = emptyList(),
    val subscriberCount: Long? = null)
internal class ProfileEdit(val name: String, val email: String) {
    val valid get() = name.isNotBlank() && name.length <= 100 && email.isNotBlank()
    fun fields() = mapOf("_method" to "patch", "type" to "profile", "name" to name.trim(), "email" to email.trim())
}

internal data class CollectionItem(val id: String, val name: String, val path: String, val image: String = "",
                               val videoCount: Int? = null)
internal data class PlaylistForm(val title: String = "", val description: String = "", val privateList: Boolean = false)
internal data class Comment(
    val id: String, val author: String, val text: String, val date: String, val avatar: String,
    val replies: Int = 0, val type: String = "comment", val likes: Int = 0,
    val liked: Boolean = false, val disliked: Boolean = false, val count: Int = 0, val sum: Int = 0,
)
internal data class FollowTarget(val type: String, val id: String, val name: String, val path: String)
internal data class Actions(
    val favorite: Boolean = false, val liked: Boolean = false, val disliked: Boolean = false,
    val likes: Int = 0, val dislikes: Int = 0, val playlists: Set<String> = emptySet(),
    val targets: List<FollowTarget> = emptyList(), val subscribed: Boolean = false,
    // null means the discussion fragment failed validation, not an empty discussion.
    val comments: List<Comment>? = emptyList(),
    // A public R34 page without a membership button supplies no negative evidence.
    val hasFavoriteControl: Boolean = false,
)

internal fun Element.valueFor(name: String) = selectFirst("[name=$name], input#$name")?.attr("value").orEmpty().trim()
private fun Element.flag(name: String) = valueFor(name).let { it == "1" || it.equals("true", true) }

internal fun Actions.collectionTarget(item: com.hanestl.flule34.network.DiscoveryItem): FollowTarget? {
    if (item.kind != "model" || item.id.toLongOrNull()?.let { it > 0 } != true) return null
    return targets.singleOrNull { it.type == item.kind && it.id == item.id && it.path == item.path }
}

internal suspend fun collectionFollowed(path: String, load: suspend (Int) -> List<CollectionItem>): Boolean? =
    collectionStatuses(setOf(path), load)[path]

internal suspend fun collectionStatuses(
    paths: Set<String>, load: suspend (Int) -> List<CollectionItem>,
): Map<String, Boolean> = SubscriptionLookup(paths).next(load)

// Keep one cursor per open menu or uploader. Only an empty page proves absence.
internal class SubscriptionLookup(private val paths: Set<String>) {
    private val seen = mutableSetOf<String>()
    private val matches = mutableMapOf<String, Boolean>()
    private var page = 1
    var hasMore = false
        private set

    // A write can shift every page boundary. The caller keeps confirmed writes.
    fun restart() {
        seen.clear()
        matches.clear()
        page = 1
        hasMore = false
    }

    suspend fun next(load: suspend (Int) -> List<CollectionItem>): Map<String, Boolean> {
        hasMore = false
        if (matches.size == paths.size) return matches.toMap()
        repeat(20) {
            val rows = load(page)
            if (rows.isEmpty()) {
                for (path in paths) matches.putIfAbsent(path, false)
                return matches.toMap()
            }
            val previous = seen.size
            for (row in rows) {
                if (row.path.isBlank()) continue
                seen.add(row.path)
                if (row.path in paths) matches[row.path] = true
            }
            // Retry the stalled page itself, just as for a failed request.
            if (matches.size == paths.size || seen.size == previous) return matches.toMap()
            page++
        }
        hasMore = true
        return matches.toMap()
    }
}

private fun Element.number(name: String) = valueFor(name).replace(",", "").toIntOrNull() ?: 0
private fun Element.label(selector: String) = selectFirst(selector)?.text().orEmpty().trim()
private fun Element.image(selector: String = "img"): String {
    val image = selectFirst(selector) ?: return ""
    return image.absUrl("data-src").ifEmpty { image.absUrl("src") }
}

internal object AccountParser {
    private val rUser = Regex("""\buserId['"]?\s*:\s*['"]?(\d+)""", RegexOption.IGNORE_CASE)
    private val member = Regex("/members/([0-9]+)")
    private val listPath = Regex("^/(?:my/)?playlists/([0-9]+)(?:/[^/]+)?/?$")
    private val subscriptionPath = Regex("^/(categories|models|members|playlists|channels)/.+")

    fun profileEdit(doc: Document, id: String): ProfileEdit? {
        if (!id.matches(Regex("[0-9]+"))) return null
        val form = doc.select("form").singleOrNull {
            it.selectFirst("input[name=name]") != null && it.selectFirst("input[name=email]") != null &&
                it.valueFor("type") in setOf("", "profile")
        } ?: return null
        val action = form.attr("action").trim()
        if (action.isNotEmpty() && action.trimEnd('/') !in setOf("/user/$id", "${Site.HANIME.base}/user/$id")) return null
        val account = doc.selectFirst("#user-modal-trigger")?.attr("href")
        if (account != null && account.trimEnd('/').substringAfterLast('/') != id) return null
        return ProfileEdit(form.valueFor("name"), form.valueFor("email"))
    }

    // A maintenance page or a partially parsed profile is not evidence of sign-out.
    fun checkedProfile(site: Site, doc: Document): Profile? {
        profile(site, doc)?.let { return it }
        if (site == Site.HANIME && doc.selectFirst("#user-modal-trigger[href*=/user/]") != null) rejected()
        if (site == Site.R34 && rUser.find(doc.data())?.groupValues?.get(1) == "0") return null
        val origin = site.base.toHttpUrl()
        if (doc.select("a[href], form[action]").none { item ->
            val url = origin.resolve(item.attr(if (item.tagName() == "form") "action" else "href"))
            url != null && url.host == origin.host && url.encodedPath.trimEnd('/') == "/login"
        }) rejected()
        return null
    }

    fun profile(site: Site, doc: Document): Profile? {
        if (site == Site.HANIME) {
            val href = doc.selectFirst("#user-modal-trigger")?.attr("href") ?: return null
            val id = Regex("/user/([0-9]+)").find(href)?.groupValues?.get(1) ?: return null
            val name = doc.label("#user-modal-name").ifEmpty { return null }
            return Profile(id, name, doc.image("#user-modal-dp-wrapper img"))
        }
        val id = rUser.find(doc.data())?.groupValues?.get(1)?.takeUnless { it == "0" } ?: return null
        return Profile(id, id)
    }

    private val subscriberLabel = Regex("""(?<![0-9,.-])([0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\s*位(?:订阅者|訂閱者)""")

    fun hanimeSubscribers(doc: Document): Long? {
        val match = subscriberLabel.find(doc.body().text()) ?: return null
        return match.groupValues[1].replace(",", "").toLongOrNull()
    }

    fun memberProfile(doc: Document, id: String) = Profile(
        id, doc.label("#rdp-name, .ma-hero__id h1, .channel_logo h2.title").ifEmpty { id },
        doc.image(".ma-av img, .channel_logo .avatar img"),
        verified = doc.selectFirst(".ma-hero .ma-verified, .channel_logo .verified-status") != null,
        subscribers = doc.label("[data-rdp-subs-count], .channel_logo .subscribers_count"),
        stats = doc.select(".ma-stats .ma-stat, .box_information li").mapNotNull { row ->
            val label = row.label("span")
            val value = row.label("b").ifBlank { row.text().removePrefix(label).trim() }
            if (label.isBlank() || value.isBlank()) null else "$label：$value"
        }.take(6),
    )

    private val emptyDiscussion = Regex(
        """(?:no (?:comments|replies)(?: found| yet)?|(?:尚無|暫無|還沒有|目前沒有|暂无|尚无|还没有)(?:任何)?(?:留言|評論|评论|回覆|回复))[.!。！]?""",
        RegexOption.IGNORE_CASE,
    )

    private fun emptyComments(root: Element): List<Comment> {
        if (root.selectFirst("[data-comment-id], .item.row, .comment-info, .comment-index-text, [data-reportable-id], .load-replies-btn") != null) rejected()
        if (root.childrenSize() == 0 && root.text().isBlank()) return emptyList()
        if (root.selectFirst(".no-comments, .no_comments, .no-data, .no_data, .no-results, .no_results, [data-total=0]") != null ||
            emptyDiscussion.matches(root.text())) return emptyList()
        rejected()
    }

    fun ruleDetail(doc: Document): Actions {
        val buttons = actions(Site.R34, doc)
        val discussion = try { comments(Site.R34, doc) } catch (_: AccountError) { null }
        return buttons.copy(comments = discussion)
    }

    fun comments(site: Site, doc: Document): List<Comment> {
        if (site == Site.R34) {
            val block = doc.getElementById("video_comments_video_comments_items") ?: rejected()
            val rows = block.select(".item.row")
            if (rows.isEmpty()) return emptyComments(block)
            return rows.map { row ->
                val id = row.attr("data-comment-id").trim().ifBlank { rejected() }
                val info = row.selectFirst(".comment-info") ?: rejected()
                val text = info.label(".coment-text, .comment-text").ifBlank { rejected() }
                Comment(id, info.label(".inner a"), text,
                    info.label(".date span"), row.image(".user-logo img"))
            }
        }
        val messages = doc.select(".report-btn-wrapper")
        if (messages.isEmpty()) {
            // The JSON field can contain an empty fragment or an empty thread wrapper.
            val body = doc.body()
            if (doc.head().childrenSize() != 0) rejected()
            val thread = body.children().singleOrNull()?.takeIf { it.id().startsWith("reply-start-") && body.ownText().isBlank() }
            return emptyComments(thread ?: body)
        }
        // Repeated IDs are normal here. Only bind an action form to its own preceding message.
        return messages.map { info ->
            val texts = info.select(".comment-index-text")
            val text = texts.getOrNull(1)?.text()?.trim()?.takeIf { it.isNotBlank() } ?: rejected()
            val date = texts[0].label("span")
            val name = texts[0].text().removeSuffix(date).trim()
            val report = info.selectFirst("[data-reportable-id]")
            val reply = info.parent()?.id()?.startsWith("reply-start-") == true
            val form = info.nextElementSibling()?.takeUnless { it.hasClass("report-btn-wrapper") } ?: info
            val expand = form.selectFirst(".load-replies-btn")
            val id = form.valueFor("foreign_id").ifEmpty { expand?.attr("data-commentid").orEmpty() }
                .ifEmpty { report?.attr("data-reportable-id").orEmpty() }
            val replies = Regex("[0-9]+").find(expand?.text().orEmpty())?.value?.toIntOrNull() ?: 0
            val sum = form.number("comment-likes-sum")
            val likes = form.select("span").firstNotNullOfOrNull { it.text().replace(",", "").toIntOrNull() } ?: sum
            Comment(id, name, text, date, info.image().ifEmpty { info.previousElementSibling()?.image().orEmpty() },
                replies, if (reply || report?.attr("data-reportable-type") == "reply") "reply" else "comment",
                likes, form.flag("like-comment-status"), form.flag("unlike-comment-status"),
                form.number("comment-likes-count"), sum)
        }
    }

    private val videoTotal = Regex("""([0-9][0-9,]*)\s*videos?\b""", RegexOption.IGNORE_CASE)
    private val compactTotal = Regex("""([0-9][0-9,]*(?:[.][0-9]+)?)\s*([km]?)""", RegexOption.IGNORE_CASE)

    private fun playlistCount(card: Element): Int? {
        // Inline titles may end with digits directly adjacent to the count.
        val metadata = card.clone()
        metadata.select(".thumb_title, .playlist-title, .title, .headline, .ma-v__t").remove()
        videoTotal.find(metadata.text())?.let { return it.groupValues[1].replace(",", "").toIntOrNull() }
        val match = compactTotal.matchEntire(card.label(".added")) ?: return null
        val value = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val scale = when (match.groupValues[2].lowercase()) {
            "k" -> 1_000
            "m" -> 1_000_000
            else -> 1
        }
        return (value * scale).takeIf { it <= Int.MAX_VALUE }?.toInt()
    }

    fun playlists(site: Site, doc: Element): List<CollectionItem> {
        val result = linkedMapOf<String, CollectionItem>()
        if (site == Site.HANIME) {
            for (card in doc.select(".user-tab-item-wrapper")) {
                val href = card.selectFirst("a[href*=list=]")?.attr("href") ?: continue
                val id = site.base.toHttpUrl().resolve(href)?.queryParameter("list") ?: continue
                if (!id.matches(Regex("[a-zA-Z0-9_-]+"))) continue
                val name = card.label(".title").takeIf { it.isNotBlank() } ?: continue
                val count = card.label(".stat-item").filter { it.isDigit() }.toIntOrNull()?.takeIf { it > 0 }
                result[id] = CollectionItem(id, name, "/playlist?list=$id", card.image(), count)
            }
        } else {
            for (link in doc.select("a[href*=/playlists/]")) {
                val path = site.base.toHttpUrl().resolve(link.attr("href"))?.encodedPath ?: continue
                val id = listPath.matchEntire(path)?.groupValues?.get(1) ?: continue
                if (path.trimEnd('/') == "/my/playlists/$id" && id in result) continue
                val card = link.closest("div.item") ?: link.parent() ?: link
                val name = card.attr("data-title").ifEmpty { card.label(".thumb_title, .playlist-title, .title, .headline, .ma-v__t") }
                    .ifEmpty { link.attr("title") }.ifEmpty { link.text() }.ifEmpty { "#$id" }
                result[id] = CollectionItem(id, name, path.trimEnd('/') + "/", card.image(), playlistCount(card))
            }
        }
        return result.values.toList()
    }

    private val backgroundUrl = Regex("""url\(\s*['"]?([^'")]+)""", RegexOption.IGNORE_CASE)
    private val placeholder = Regex("""/(?:placeholder|spacer|blank|transparent|no[-_]?image|default[-_]?avatar)(?:[._-]|$)""",
        RegexOption.IGNORE_CASE)

    private fun Element.subscriptionImage(): String? {
        val srcset = attr("data-srcset").ifBlank { attr("srcset") }.trim().substringBefore(' ').trimEnd(',')
        val background = backgroundUrl.find(attr("style"))?.groupValues?.get(1)
        val lazy = attr("data-lazy").takeUnless { it in setOf("true", "false", "1", "0") }
        return sequenceOf(attr("data-lazy-src"), lazy, attr("data-bg"), srcset, background)
            .map { absolute(it) }.plus(imageUrl()).firstOrNull {
                it.isNotBlank() && it.substringBefore('#') != baseUri().substringBefore('#') &&
                    !placeholder.containsMatchIn(it.substringBefore('?'))
            }
    }

    private fun Element.subscriptionAvatar(hanime: Boolean = false): String {
        val candidates = select("img, source, [data-bg], [style*=url]")
        // Prefer explicit avatars to banners. Older artist cards place the photo after the cover.
        val preferred = candidates.filter { it.closest("[class*=avatar], .ma-av, .user-logo, .img-circle, .rounded-circle") != null }
        val images = if (hanime) candidates.filter { it.normalName() == "img" } else emptyList()
        val photos = when {
            preferred.isNotEmpty() -> preferred
            images.size > 1 -> images.drop(1)
            else -> candidates
        }
        return photos.firstNotNullOfOrNull { it.subscriptionImage() }.orEmpty()
    }

    // The member area can include other users (navigation, comments and recommendations).
    // Only read a profile header, even when the author has no image of their own.
    fun memberAvatar(doc: Document): String =
        doc.select(".ma-hero .ma-av, .channel_logo .avatar")
            .firstNotNullOfOrNull { it.subscriptionAvatar().ifBlank { null } }.orEmpty()

    fun modelAvatar(doc: Document): String =
        doc.select(".brand_image_wrapper, .brand_image, .model-avatar")
            .firstNotNullOfOrNull { it.subscriptionAvatar().ifBlank { null } }.orEmpty()

    fun subscriptions(site: Site, doc: Element): List<CollectionItem> {
        if (site == Site.HANIME) return doc.select(".subscriptions-nav .subscriptions-artist-card").mapNotNull { card ->
            val name = card.label(".card-mobile-title").ifEmpty { return@mapNotNull null }
            val link = (card.select("a[href]").asSequence() + listOfNotNull(card.closest("a[href]")))
                .mapNotNull { com.hanestl.flule34.network.hanimeArtistLink(it.attr("href")) }.firstOrNull()
            val path = link?.let { "/search?${it.encodedQuery}" }.orEmpty()
            // Numeric display names and generic data-id attributes are not write targets.
            val artistId = card.select("input[name=subscribe-artist-id], input#subscribe-artist-id")
                .singleOrNull()?.attr("value")?.trim()?.takeIf { it.matches(Regex("[1-9][0-9]*")) }
            val id = when {
                artistId != null -> "artist:$artistId"
                path.isNotEmpty() -> "url:$path"
                else -> "name:$name"
            }
            CollectionItem(id, name, path, card.subscriptionAvatar(hanime = true))
        }.distinctBy { it.id }
        return doc.select("div.item").mapNotNull { card ->
            val category = card.label(".name")
            if (category.isNotEmpty() && card.selectFirst("a[href=#]") != null &&
                card.select("input").any { it.attr("name") == "delete[]" }) {
                val slug = category.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                if (slug.isNotBlank()) return@mapNotNull CollectionItem(slug, category, "/categories/$slug/", card.subscriptionAvatar())
            }
            for (a in card.select("a[href]")) {
                val path = runCatching { site.resolvePage(a.attr("href")) }.getOrNull()?.encodedPath ?: continue
                if (!subscriptionPath.matches(path)) continue
                val name = card.attr("data-title").ifBlank { a.attr("title") }
                    .ifBlank { card.selectFirst("img")?.attr("alt").orEmpty() }
                    .ifBlank { card.label(".title, .ma-row__t, .name") }.ifBlank { a.text() }
                if (name.isNotBlank()) {
                    val normalized = path.trimEnd('/') + "/"
                    return@mapNotNull CollectionItem(normalized, name, normalized, card.subscriptionAvatar())
                }
            }
            null
        }.distinctBy { it.path }
    }

    fun actions(site: Site, doc: Document): Actions {
        if (site == Site.HANIME) {
            val artist = doc.valueFor("subscribe-artist-id")
            return Actions(
                doc.selectFirst("#playlist-save-checkbox input[checked], input#save[checked]") != null,
                doc.flag("like-status"), doc.flag("unlike-status"), doc.number("likes-count"), doc.number("unlikes-count"),
                doc.select(".playlist-checkbox-wrapper input[checked]").map { it.id().ifEmpty { it.attr("value") } }.toSet(),
                if (artist.isEmpty()) emptyList() else listOf(FollowTarget("artist", artist, "", "")),
                doc.flag("subscribe-status"),
            )
        }
        val fav = doc.select("#tab_video_info .button_fav, .video-info .button_fav, .video-holder .button_fav")
            .firstOrNull { it.attr("data-fav-type") in setOf("", "0") && it.closest(".hidden, [hidden], .item") == null }
        val lists = doc.select("li.hidden a[data-fav-type=10][data-playlist-id][href=#add_to_playlist]:not(.delete)")
            .map { it.attr("data-playlist-id") }.filter { it.toLongOrNull() != null }.toSet()
        val targets = mutableListOf<FollowTarget>()
        for (col in doc.select(".col")) {
            if (!col.label(".label").equals("uploaded by", true)) continue
            val link = col.selectFirst("a[href*=/members/]") ?: continue
            val id = member.find(link.attr("href"))?.groupValues?.get(1) ?: continue
            val name = link.selectFirst("img")?.attr("alt").orEmpty().ifEmpty { link.text() }
            targets += FollowTarget("user", id, name, "/members/$id/")
        }
        for (chip in doc.select(".js-video-vote-chip[data-item-id]")) {
            val type = chip.attr("data-item-type")
            if (type != "model") continue
            val a = chip.selectFirst("a[href]") ?: continue
            val path = runCatching { site.resolvePage(a.attr("href")).encodedPath }.getOrNull() ?: continue
            if (!isRuleModelPath(path.trimEnd('/') + "/")) continue
            val name = a.label("span").ifEmpty { a.selectFirst("img")?.attr("alt").orEmpty() }.ifEmpty { a.text() }
            targets += FollowTarget(type, chip.attr("data-item-id"), name, path.trimEnd('/') + "/")
        }
        val selected = fav != null && (fav.hasClass("delete") ||
            listOf(fav.text(), fav.attr("title"), fav.attr("aria-label")).any {
                it.contains("from favorites", true) || it.contains("from favourites", true)
            })
        return Actions(favorite = selected, playlists = lists, targets = targets.groupBy { it.path }.values.mapNotNull { rows ->
            rows.first().takeIf { first -> rows.all { it.id == first.id } }
        },
            hasFavoriteControl = fav != null)
    }
}
