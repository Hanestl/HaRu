package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.network.isChallenge
import android.webkit.CookieManager
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import kotlin.coroutines.coroutineContext

internal enum class Shelf(val label: Int) {
    FAVORITES(R.string.account_favorites), LIKES(R.string.account_likes), SAVED(R.string.account_saved),
    HISTORY(R.string.account_history), PLAYLISTS(R.string.account_lists), FOLLOWING(R.string.account_following),
    UPDATES(R.string.account_updates),
}

internal data class Page(val items: List<CollectionItem> = emptyList(), val videos: List<Video> = emptyList()) {
    fun append(next: Page) = Page((items + next.items).distinctBy { it.id }, (videos + next.videos).distinctBy { it.id })
    val empty get() = items.isEmpty() && videos.isEmpty()
}

internal suspend fun hanimeArtistPage(
    artist: String, number: Int,
    search: suspend (Site, String, Int, Map<String, String>) -> List<Video>,
): Page {
    val videos = search(Site.HANIME, artist, number, mapOf("sort" to "最新上傳"))
    // Some result pages omit authors entirely. Decide the fallback before merging pages.
    if (videos.none { it.author.isNotBlank() }) return Page(videos = videos)
    val name = artist.trim().lowercase()
    return Page(videos = videos.filter { it.author.isNotBlank() && it.author.trim().lowercase() == name })
}

internal fun pagePath(site: Site, user: String, shelf: Shelf, page: Int, item: CollectionItem?, sort: String): String {
    require(page >= 1)
    if (site == Site.HANIME) {
        val path = when {
            item != null -> "/playlist?list=${item.id}&"
            shelf == Shelf.FOLLOWING || shelf == Shelf.UPDATES -> "/subscriptions?"
            shelf == Shelf.HISTORY -> "/user/$user/histories?sort=$sort&"
            shelf == Shelf.PLAYLISTS -> "/user/$user/playlists?"
            shelf == Shelf.LIKES -> "/user/$user/likes?"
            else -> "/user/$user/saves?"
        }
        return "${path}page=$page"
    }
    fun block(path: String, id: String, params: String) = "$path?mode=async&function=get_block&block_id=$id&$params$page"
    if (item != null) {
        val path = item.path
        if (path.startsWith("/members/")) {
            val videos = path.trimEnd('/').removeSuffix("/videos") + "/videos/"
            return if (page == 1) videos else block(videos, "list_videos_uploaded_videos", "sort_by=&from_videos=")
        }
        if (page == 1) return path
        return when {
            path.startsWith("/channels/") -> "$path$page/"
            path.startsWith("/my/") -> block(path, "list_videos_my_favourite_videos", "sort_by=added2fav_date&from=")
            path.startsWith("/playlists/") -> block(path, "playlist_view_playlist_view", "sort_by=added2fav_date&from=")
            else -> block(path, "custom_list_videos_common_videos", "sort_by=post_date&from=")
        }
    }
    return when (shelf) {
        Shelf.HISTORY -> if (page == 1) "/my/history/" else block("/my/history/",
            "list_videos_my_watch_history", "from_my_history_videos=")
        Shelf.PLAYLISTS -> if (page == 1) "/my/playlists/" else block("/my/playlists/",
            "list_playlists_my_created_playlists", "sort_by=last_content_date&from_my_playlists=")
        Shelf.FOLLOWING -> if (page == 1) "/my/subscriptions/?view=members" else block("/my/subscriptions/",
            "list_members_subscriptions_my_subscriptions", "view=members&sort_by=added_date&from_my_subscriptions=")
        Shelf.UPDATES -> block("/my/subscriptions/", "list_videos_videos_from_my_subscriptions", "sort_by=&from=")
        else -> if (page == 1) "/my/favourites/videos/" else "/my/favourites/videos/$page/"
    }
}

internal class AccountError(val label: Int) : IOException()
internal fun rejected(): Nothing = throw AccountError(R.string.account_failure)
internal fun requireLogin(): Nothing = throw AccountError(R.string.account_required)

suspend fun followingVideos(app: HaruApp, site: Site, page: Int): List<Video> =
    AccountApi(app, site).page(Shelf.UPDATES, page).videos

internal const val MAX_AVATAR_BYTES = 10 * 1024 * 1024

internal fun readAvatarBytes(input: java.io.InputStream, limit: Int = MAX_AVATAR_BYTES): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(count > 0 && count <= limit - output.size())
        output.write(buffer, 0, count)
    }
    require(output.size() > 0)
    return output.toByteArray()
}

internal fun avatarForm(fields: Map<String, String>, bytes: ByteArray, mime: String): MultipartBody {
    require(bytes.isNotEmpty() && bytes.size <= MAX_AVATAR_BYTES)
    val extension = when (mime) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        else -> throw IllegalArgumentException("Unsupported image format")
    }
    return MultipartBody.Builder().setType(MultipartBody.FORM).apply {
        fields.forEach { (key, value) -> addFormDataPart(key, value) }
        addFormDataPart("photo", "avatar.$extension", bytes.toRequestBody(mime.toMediaType()))
    }.build()
}

internal fun passwordChangeError(length: Int, matching: Boolean): Int = when {
    length < 8 -> R.string.hub_password_short
    !matching -> R.string.hub_password_mismatch
    else -> 0
}

// A public video page may omit the membership control. Keep account evidence out of
// the shared Detail model, across the separate AccountApi instances used by each screen.
internal class R34Favorites {
    private var owner: String? = null
    private val known = mutableMapOf<String, Boolean>()
    private var revision = 0L
    private var sessionStart = 0L

    @Synchronized fun session(user: String?): Long {
        if (user != owner) {
            known.clear()
            owner = user
            sessionStart = ++revision
        }
        return revision
    }

    @Synchronized fun listed(user: String, before: Long, videos: List<Video>) {
        if (owner != user) requireLogin()
        // Never restore a removal from a page request started before the write.
        if (before != revision) rejected()
        for (video in videos) known[video.id] = true
    }

    @Synchronized fun resolve(user: String?, id: String, parsed: Actions): Actions {
        if (user == null || user != owner) return parsed
        val favorite = known[id] ?: return parsed
        return parsed.copy(favorite = favorite)
    }

    suspend fun change(user: String, id: String, add: Boolean, playlist: String?,
                       write: suspend (Map<String, String>) -> Unit) {
        val fields = mutableMapOf("action" to if (add) "add_to_favourites" else "delete_from_favourites",
            "video_id" to id, "fav_type" to if (playlist == null) "0" else "10",
            "playlist_id" to (playlist ?: "0"))
        if (playlist != null) fields["album_id"] = ""
        val before = session(user)
        write(fields)
        if (playlist != null) return
        synchronized(this) {
            if (user != owner || before < sessionStart) requireLogin()
            known[id] = add
            revision++
        }
    }
}

private val r34Favorites = R34Favorites()

internal class AccountApi(private val app: HaruApp, val site: Site) {
    private val origin = site.base.toHttpUrl()
    private val client = app.client.newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
    private val accountKey = "account_${site.name}_id"
    private val hanime get() = site == Site.HANIME
    private val user get() = app.prefs.getString(accountKey, null) ?: requireLogin()
    val activityCache by lazy {
        SubscriptionActivityCache(app.getSharedPreferences("subscription_activity_${site.name}", android.content.Context.MODE_PRIVATE)) {
            app.prefs.getString(accountKey, null)
        }
    }

    private fun rememberUser(id: String?) {
        if (app.prefs.getString(accountKey, null) != id) {
            app.prefs.edit { putString(accountKey, id) }
            if (!hanime) r34Favorites.session(id)
            invalidateShelfCache(site)
            activityCache.invalidate()
            app.api.clearCache(site)
        }
    }

    private suspend fun request(
        path: String, fields: Map<String, String>? = null, ajax: Boolean = false,
        playlistToken: String? = null, deleteToken: String? = null, allowEnd: Boolean = false,
        referrer: String = site.base + "/", photo: MultipartBody? = null,
    ): String = withContext(Dispatchers.IO) {
        var url = origin.resolve(path) ?: rejected()
        var data = fields
        repeat(6) {
            ensureActive()
            if (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port) rejected()
            val builder = Request.Builder().url(url).header("Referer", referrer).header("Cache-Control", "no-cache")
            if (url.encodedPath == "/playlist_security.php") {
                builder.header("Accept", "application/json").header("Origin", site.base)
            }
            data?.let { form ->
                val body = photo ?: FormBody.Builder().apply { form.forEach { (key, value) -> add(key, value) } }.build()
                builder.header("Origin", site.base)
                if (ajax) builder.header("X-Requested-With", "XMLHttpRequest")
                playlistToken?.let { builder.header("X-Playlist-CSRF", it) }
                (deleteToken ?: form["_token"])?.let { builder.header("X-CSRF-TOKEN", it) }
                if (deleteToken != null) builder.delete(body) else builder.post(body)
            }
            client.newCall(builder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                ensureActive()
                if (response.code == 403 || isChallenge(body)) throw AccountError(R.string.account_verify)
                if (response.isRedirect) {
                    url = url.resolve(response.header("Location") ?: rejected()) ?: rejected()
                    if (url.encodedPath.trimEnd('/') == "/login") {
                        rememberUser(null)
                        requireLogin()
                    }
                    if (data != null && response.code in listOf(307, 308)) rejected()
                    data = null
                } else {
                    if (response.code == 401 || response.code == 419) {
                        rememberUser(null)
                        requireLogin()
                    }
                    if (response.code == 404 && allowEnd) return@withContext ""
                    if (!response.isSuccessful) rejected()
                    if (fields != null) {
                        if (body.trimStart().startsWith("{")) {
                            val json = JSONObject(body)
                            if (json.optString("status") in setOf("error", "failure", "failed", "fail") ||
                                json.optJSONArray("errors")?.length()?.let { it > 0 } == true ||
                                json.optBoolean("success", true).not() ||
                                playlistToken != null && json.optString("status") != "success") rejected()
                        } else {
                            if (playlistToken != null) rejected()
                            val doc = Jsoup.parse(body)
                            if (doc.selectFirst(".alert-danger, .invalid-feedback, .generic-error, .field-error, error")?.text()?.isNotBlank() == true) rejected()
                        }
                    }
                    return@withContext body
                }
            }
        }
        rejected()
    }

    private suspend fun document(path: String): Document = withContext(Dispatchers.IO) {
        Jsoup.parse(request(path), site.base)
    }

    suspend fun canUseNativeLogin(): Boolean = !hanime || withContext(Dispatchers.IO) {
        // Only probe the form here; fetch a fresh, session-bound token when actually submitting.
        canUseHanimeForm { document("/login") }
    }

    suspend fun login(email: String, password: String) = withContext(Dispatchers.IO) {
        if (email.isBlank() || password.isEmpty()) throw AccountError(R.string.signin_form_failed)
        val account = if (hanime) {
            hanimeLogin(::document) { token ->
                val fields = mapOf("_token" to token, "email" to email.trim(), "password" to password)
                Jsoup.parse(request("/login", fields, referrer = site.base + "/login"), site.base)
            }
        } else {
            try {
                val fields = mapOf(
                    "username" to email.trim(), "pass" to password,
                    "action" to "login", "email_link" to site.base + "/email/",
                )
                AccountParser.profile(site, Jsoup.parse(request("/login/", fields), site.base))
            } catch (error: AccountError) {
                if (error.label != R.string.account_failure && error.label != R.string.account_required) throw error
                throw AccountError(R.string.signin_form_failed)
            } ?: throw AccountError(R.string.signin_form_failed)
        }
        ensureActive()
        rememberUser(account.id)
    }

    suspend fun profile(): Profile? = withContext(Dispatchers.IO) {
        val profile = AccountParser.profile(site, document("/"))
        coroutineContext.ensureActive()
        rememberUser(profile?.id)
        if (profile == null || hanime) return@withContext profile
        try {
            AccountParser.memberProfile(document("/members/${profile.id}/"), profile.id)
        } catch (_: IOException) { profile }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        try {
            request(if (hanime) "/logout" else "/logout/")
        } catch (e: AccountError) {
            if (e.label != R.string.account_required) throw e
        }
        CookieManager.getInstance().flush()
        if (profile() != null) rejected()
        clearSiteCookies(origin)
        app.api.clearCache(site)
    }

    suspend fun page(shelf: Shelf, number: Int, item: CollectionItem? = null, sort: String = "latest"): Page =
        withContext(Dispatchers.IO) {
            val uid = user
            if (hanime && item != null && shelf == Shelf.FOLLOWING) {
                val result = hanimeArtistPage(item.name, number, app.api::feed)
                if (uid != user) requireLogin()
                return@withContext result
            }
            val path = pagePath(site, uid, shelf, number, item, sort)
            val favorites = !hanime && shelf == Shelf.FAVORITES && item == null
            val revision = if (favorites) r34Favorites.session(uid) else null
            val html = request(path, allowEnd = number > 1)
            if (uid != user) requireLogin()
            val doc = Jsoup.parse(html, site.base)
            when {
                item == null && shelf == Shelf.PLAYLISTS -> Page(AccountParser.playlists(site, doc))
                item == null && shelf == Shelf.FOLLOWING -> Page(AccountParser.subscriptions(site, doc))
                else -> {
                    val section = when {
                        favorites -> doc.getElementById("list_videos_my_favourite_videos_items")
                        !hanime && shelf == Shelf.HISTORY -> doc.getElementById("list_videos_my_watch_history_items")
                        hanime && shelf == Shelf.UPDATES -> doc.selectFirst(".content-padding-new")
                        else -> null
                    }
                    val videos = app.api.parseVideos(site, section?.outerHtml() ?: html, site.base + path)
                    if (revision != null) r34Favorites.listed(uid, revision, videos)
                    Page(videos = videos)
                }
            }
        }

    suspend fun actions(video: Video): Actions = withContext(Dispatchers.IO) {
        val uid = app.prefs.getString(accountKey, null)
        if (!hanime) r34Favorites.session(uid)
        val doc = document(video.url)
        val parsed = AccountParser.actions(site, doc)
        if (hanime) return@withContext parsed
        if (app.prefs.getString(accountKey, null) != uid) requireLogin()
        r34Favorites.resolve(uid, video.id, parsed).copy(comments = AccountParser.comments(site, doc))
    }

    suspend fun comments(video: Video, parent: String? = null): List<Comment> = withContext(Dispatchers.IO) {
        val doc = if (hanime) {
            val path = if (parent == null) "/loadComment?type=video&id=${video.id}" else "/loadReplies?id=$parent"
            val json = JSONObject(request(path))
            Jsoup.parse(json.optString(if (parent == null) "comments" else "replies"), site.base)
        } else document(video.url)
        AccountParser.comments(site, doc)
    }

    private suspend fun post(path: String, data: Map<String, String>, ajax: Boolean = false,
                     token: String? = null, source: String = "/") {
        user
        request(path, data, ajax, token, referrer = origin.resolve(source)?.toString() ?: rejected())
        app.api.clearCache(site)
    }

    private suspend fun rPlaylist(path: String, data: Map<String, String>, owner: String = user) {
        val json = request("/playlist_security.php?_=${System.currentTimeMillis()}")
        val token = JSONObject(json).optString("csrf_token")
        if (!token.matches(Regex("[a-f0-9]{64}"))) rejected()
        if (user != owner) requireLogin()
        post(path, data + mapOf("mode" to "async", "format" to "json"), true, token, path)
    }

    private fun csrf(doc: Document, error: Int = R.string.account_failure) =
        doc.selectFirst("meta[name=csrf-token]")?.attr("content").orEmpty().trim()
            .ifBlank { doc.valueFor("_token").trim() }.ifBlank { throw AccountError(error) }

    private suspend fun hanimePost(source: String, path: String, data: Map<String, String>) {
        val doc = document(source)
        post(path, data + ("_token" to csrf(doc)), source = source)
    }

    private suspend fun profileEditPage(id: String): Pair<Document, ProfileEdit> {
        if (!hanime || user != id || !id.matches(Regex("[0-9]+"))) requireLogin()
        val doc = document("/user/$id/edit")
        if (user != id) requireLogin()
        return doc to (AccountParser.profileEdit(doc, id) ?: rejected())
    }

    suspend fun loadProfileEdit(id: String): ProfileEdit = profileEditPage(id).second

    suspend fun updateAvatar(id: String, uri: android.net.Uri) = withContext(Dispatchers.IO) {
        if (!hanime || user != id) requireLogin()
        if (uri.scheme != "content") throw AccountError(R.string.hub_avatar_invalid)
        val image = try {
            app.contentResolver.openInputStream(uri)?.use { readAvatarBytes(it) }
                ?: throw AccountError(R.string.hub_avatar_invalid)
        } catch (_: IllegalArgumentException) {
            throw AccountError(R.string.hub_avatar_invalid)
        }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        val mime = bounds.outMimeType
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || mime == null ||
            mime !in setOf("image/jpeg", "image/png", "image/webp")) throw AccountError(R.string.hub_avatar_invalid)
        ensureActive()
        val (doc, _) = profileEditPage(id)
        val fields = mapOf("_method" to "patch", "type" to "photo", "_token" to csrf(doc))
        if (user != id) requireLogin()
        request("/user/$id", fields, referrer = "${site.base}/user/$id/edit", photo = avatarForm(fields, image, mime))
        ensureActive()
        if (user != id) requireLogin()
        app.api.clearCache(site)
    }

    suspend fun changeHanimePassword(id: String, current: String, replacement: String) {
        if (current.isEmpty() || replacement.length < 8) rejected()
        val (doc, _) = profileEditPage(id)
        if (user != id) requireLogin()
        post("/user/$id", mapOf("_token" to csrf(doc), "_method" to "patch", "type" to "password",
            "password_old" to current, "password_new" to replacement, "password_new_confirm" to replacement),
            source = "/user/$id/edit")
    }

    suspend fun saveProfileEdit(id: String, edit: ProfileEdit) {
        if (!edit.valid) rejected()
        val (doc, _) = profileEditPage(id)
        val fields = edit.fields() + ("_token" to csrf(doc))
        if (user != id) requireLogin()
        post("/user/$id", fields, source = "/user/$id/edit")
    }

    suspend fun membership(video: Video, add: Boolean, playlist: String? = null) {
        if (hanime) {
            hanimePost(video.url, "/save", mapOf("input_id" to (playlist ?: "save"), "video_id" to video.id,
                "is_checked" to add.toString(), "user_id" to ""))
        } else {
            val uid = user
            r34Favorites.change(uid, video.id, add, playlist) { fields ->
                rPlaylist(video.url, fields, uid)
                if (user != uid) requireLogin()
            }
        }
        invalidateShelfCache(site, when {
            playlist != null -> Shelf.PLAYLISTS
            hanime -> Shelf.SAVED
            else -> Shelf.FAVORITES
        })
    }

    suspend fun rate(video: Video, positive: Boolean, enable: Boolean) {
        val doc = document(video.url)
        val state = AccountParser.actions(site, doc)
        if ((if (positive) state.liked else state.disliked) == enable) return
        val fields = mutableMapOf("like-foreign-id" to video.id, "like-user-id" to user,
            "like-is-positive" to if (positive) "1" else "0", "_token" to csrf(doc),
            "like-status" to if (state.liked) "1" else "")
        if (!positive) fields += mapOf("unlike-status" to if (state.disliked) "1" else "",
            "likes-count" to state.likes.toString(), "unlikes-count" to state.dislikes.toString())
        post("/like", fields, source = video.url)
        invalidateShelfCache(site, Shelf.LIKES)
    }

    suspend fun follow(video: Video?, target: FollowTarget, enable: Boolean) {
        if (hanime) {
            hanimePost(video?.url ?: rejected(), "/subscribe", mapOf("subscribe-user-id" to user,
                "subscribe-artist-id" to target.id, "subscribe-status" to if (enable) "" else "1"))
        } else {
            val path = if (target.type == "user") target.path else video?.url ?: rejected()
            val action = if (enable) "subscribe" else "unsubscribe"
            post("$path?mode=async", mapOf("action" to action, "${action}_${target.type}_id" to target.id),
                ajax = true, source = path)
        }
        invalidateShelfCache(site, Shelf.FOLLOWING)
        activityCache.invalidate()
    }

    suspend fun unfollow(item: CollectionItem) {
        if (item.path.startsWith("/members/")) {
            val id = item.path.removePrefix("/members/").substringBefore('/')
            follow(null, FollowTarget("user", id, item.name, item.path), false)
            return
        }
        for (video in page(Shelf.FOLLOWING, 1, item).videos.take(3)) {
            val target = actions(video).targets.find { it.path == item.path } ?: continue
            follow(video, target, false)
            return
        }
        rejected()
    }

    suspend fun editData(item: CollectionItem): PlaylistForm {
        val doc = document(if (hanime) item.path else "/edit-playlist/${item.id}/")
        val key = if (hanime) "playlist-" else ""
        val title = doc.valueFor("${key}title").ifEmpty { item.name }
        val description = doc.selectFirst("textarea[name=${key}description]")?.`val`() ?: doc.valueFor("${key}description")
        val hidden = doc.selectFirst("[name=is_private][checked], [name=is_private] option[selected], input[type=hidden][name=is_private]")
        return PlaylistForm(title, description, hidden?.attr("value") == "1")
    }

    suspend fun savePlaylist(item: CollectionItem?, form: PlaylistForm, video: Video? = null) {
        if (hanime) {
            val data = mapOf("playlist-title" to form.title.trim(), "playlist-description" to form.description.trim())
            if (item == null) {
                val first = video ?: rejected()
                hanimePost(first.url, "/createPlaylist", data + ("create-playlist-video-id" to first.id))
            } else hanimePost(item.path, "/playlist/${item.id}", data + ("_method" to "PUT"))
        } else {
            val path = if (item == null) "/create-playlist/" else "/edit-playlist/${item.id}/"
            post(path, mapOf("action" to if (item == null) "add_new_complete" else "change_complete",
                "title" to form.title.trim(), "description" to form.description.trim(),
                "is_private" to if (form.privateList) "1" else "0"), source = path)
        }
        invalidateShelfCache(site, Shelf.PLAYLISTS)
    }

    suspend fun deletePlaylist(item: CollectionItem) {
        if (hanime) hanimePost(item.path, "/playlist/${item.id}", mapOf("_method" to "PUT", "playlist-delete" to "on"))
        else rPlaylist("/my/playlists/", mapOf("action" to "delete_playlists", "delete[]" to item.id))
        invalidateShelfCache(site, Shelf.PLAYLISTS)
    }

    suspend fun remove(shelf: Shelf, item: CollectionItem?, video: Video) {
        when {
            shelf == Shelf.HISTORY && hanime -> {
                request("/user/tab-item/${video.id}", mapOf("tab" to "histories"), deleteToken = csrf(document(video.url)))
                app.api.clearCache(site)
                invalidateShelfCache(site, Shelf.HISTORY)
            }
            shelf == Shelf.LIKES -> rate(video, true, false)
            shelf == Shelf.PLAYLISTS && hanime -> {
                val playlist = item ?: rejected()
                hanimePost(playlist.path, "/deletePlayitem",
                    mapOf("playlist_id" to playlist.id, "video_id" to video.id, "count" to "1"))
                invalidateShelfCache(site, Shelf.PLAYLISTS)
            }
            else -> membership(video, false, item?.id)
        }
    }

    suspend fun comment(video: Video, text: String, reply: Comment? = null) {
        require(text.isNotBlank())
        when {
            !hanime -> post("${video.url}?mode=async", mapOf("action" to "add_comment",
                "video_id" to video.id, "comment" to text.trim()), ajax = true, source = video.url)
            reply == null -> hanimePost(video.url, "/createComment", mapOf("comment-user-id" to user,
                "comment-type" to "video", "comment-foreign-id" to video.id, "comment-text" to text.trim(),
                "comment-count" to "1", "comment-is-political" to "0"))
            else -> hanimePost(video.url, "/replyComment", mapOf("reply-comment-id" to reply.id,
                "reply-comment-text" to text.trim()))
        }
    }

    suspend fun report(video: Video, comment: Comment, reason: String) =
        hanimePost(video.url, "/user/$user/report", mapOf("redirect-url" to "/watch?v=${video.id}",
            "reportable-id" to comment.id, "reportable-type" to comment.type, "reason" to reason.trim()))

    suspend fun vote(video: Video, comment: Comment, positive: Boolean) =
        hanimePost(video.url, "/commentLike", mapOf("foreign_type" to comment.type, "foreign_id" to comment.id,
            "is_positive" to if (positive) "1" else "0", "comment-like-user-id" to user,
            "comment-likes-count" to comment.count.toString(), "comment-likes-sum" to comment.sum.toString(),
            "like-comment-status" to if (comment.liked) "1" else "0",
            "unlike-comment-status" to if (comment.disliked) "1" else "0"))
}
