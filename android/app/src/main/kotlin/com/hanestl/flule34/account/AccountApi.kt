package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.network.PageResponse
import com.hanestl.flule34.network.isChallenge
import com.hanestl.flule34.network.readPage
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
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

internal data class Page(
    val items: List<CollectionItem> = emptyList(), val videos: List<Video> = emptyList(),
    // Hint for a single response only: append() deliberately drops it from the displayed range.
    val filteredOut: Boolean = false,
) {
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
    val matches = videos.filter { it.author.isNotBlank() && it.author.trim().lowercase() == name }
    return Page(videos = matches, filteredOut = matches.isEmpty())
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

private val r34Favorites = R34Favorites()
private val hanimeInteractions = HanimeInteractionCache()

// A write must not be replayed, even on a 503 with Retry-After: 0. Redirects are handled by the caller.
internal fun OkHttpClient.accountClient(): OkHttpClient = newBuilder()
    .followRedirects(false).retryOnConnectionFailure(false)
    .addInterceptor { chain ->
        val request = chain.request()
        val body = request.body ?: return@addInterceptor chain.proceed(request)
        val singleUse = object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
            override fun isOneShot() = true
        }
        chain.proceed(request.newBuilder().method(request.method, singleUse).build())
    }.build()

internal suspend fun OkHttpClient.accountPage(request: Request): PageResponse {
    coroutineContext.ensureActive()
    val call = newCall(request)
    // Logout is a mutation despite using GET. Keep writes synchronous on the caller’s IO dispatcher.
    return if (request.method == "GET" && request.url.encodedPath.trimEnd('/') != "/logout") call.readPage()
    else call.execute().use(::PageResponse)
}

internal class AccountApi(private val app: HaruApp, val site: Site, private val background: Boolean = false) {
    private val origin = site.base.toHttpUrl()
    private val client = (if (background) app.preloadClient else app.client).accountClient()
    private val accountKey = "account_${site.name}_id"
    private val hanime get() = site == Site.HANIME
    private val user get() = app.prefs.getString(accountKey, null) ?: requireLogin()
    private fun hanimeSession() = hanimeInteractions.session { app.prefs.getString(accountKey, null) }
    val activityCache by lazy {
        SubscriptionActivityCache(app.getSharedPreferences("subscription_activity_${site.name}", android.content.Context.MODE_PRIVATE)) {
            app.prefs.getString(accountKey, null)
        }
    }

    private fun rememberUser(id: String?) {
        if (background) return
        if (app.prefs.getString(accountKey, null) != id) {
            app.prefs.edit { putString(accountKey, id) }
            if (hanime) hanimeSession() else r34Favorites.session(id)
            invalidateShelfCache(site)
            activityCache.invalidate()
            app.api.clearCache(site)
        }
    }

    private suspend fun request(
        path: String, fields: Map<String, String>? = null, ajax: Boolean = false,
        playlistToken: String? = null, deleteToken: String? = null, allowEnd: Boolean = false,
        referrer: String = site.base + "/", photo: MultipartBody? = null,
        clearUserOnExpiry: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val requestSession = if (hanime && clearUserOnExpiry) hanimeSession() else null
        fun expired(): Nothing {
            // A stale background read must not sign out a newer session.
            if (clearUserOnExpiry && (!hanime || requestSession === hanimeSession())) rememberUser(null)
            requireLogin()
        }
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
            client.accountPage(builder.build()).let { response ->
                val body = response.body
                ensureActive()
                if (response.code == 403 || isChallenge(body)) throw AccountError(R.string.account_verify)
                if (response.isRedirect) {
                    url = url.resolve(response.headers["Location"] ?: rejected()) ?: rejected()
                    if (url.encodedPath.trimEnd('/') == "/login") {
                        // Only the selected origin can confirm that its session expired.
                        if (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port) rejected()
                        expired()
                    }
                    if (data != null && response.code in listOf(307, 308)) rejected()
                    data = null
                } else {
                    if (response.code == 401 || response.code == 419) expired()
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

    suspend fun login(email: String, password: String) = withContext(Dispatchers.IO) {
        if (email.isBlank() || password.isEmpty()) throw AccountError(R.string.signin_form_failed)
        val account = if (hanime) {
            hanimeLogin(client, email, password)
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
        val owner = app.prefs.getString(accountKey, null)
        logoutSite(site, { path -> request(path, clearUserOnExpiry = false) }) {
            if (owner != app.prefs.getString(accountKey, null)) rejected()
            // Forgetting the user disposes the profile screen and cancels its task. Do it last.
            clearSiteCookies(origin)
            rememberUser(null)
            if (owner == null) app.api.clearCache(site)
        }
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
            val base = if (item == null && shelf == Shelf.FOLLOWING) site.base + path else site.base
            val doc = Jsoup.parse(html, base)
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

    fun cachedButtons(video: Video, owner: String?): R34Buttons {
        if (video.site != site || app.prefs.getString(accountKey, null) != owner) return R34Buttons()
        if (hanime) return R34Buttons(hanimeInteractions.buttons(owner, video.id))
        return r34Favorites.cached(owner, video.id)
    }

    fun cachedComments(video: Video, owner: String?): List<Comment>? {
        if (!hanime || video.site != site || app.prefs.getString(accountKey, null) != owner) return null
        return hanimeInteractions.comments(owner, video.id)
    }

    suspend fun actions(video: Video): Actions {
        if (video.site != site) rejected()
        if (hanime) return hanimeInteractions.loadButtons(hanimeSession(), video.id) {
            withContext(Dispatchers.IO) { AccountParser.actions(site, document(video.url)) }
        }
        return r34Favorites.load(video.id, { app.prefs.getString(accountKey, null) }) {
            withContext(Dispatchers.IO) {
                val doc = document(video.url)
                AccountParser.actions(site, doc).copy(comments = AccountParser.comments(site, doc))
            }
        }
    }

    suspend fun comments(video: Video, parent: String? = null): List<Comment> {
        if (video.site != site) rejected()
        if (!hanime) return withContext(Dispatchers.IO) { AccountParser.comments(site, document(video.url)) }
        val session = hanimeSession()
        suspend fun fetch() = withContext(Dispatchers.IO) {
            val path = if (parent == null) "/loadComment?type=video&id=${video.id}" else "/loadReplies?id=$parent"
            val json = JSONObject(request(path))
            val html = json.opt(if (parent == null) "comments" else "replies") as? String ?: rejected()
            AccountParser.comments(site, Jsoup.parse(html, site.base))
        }
        if (parent == null) return hanimeInteractions.loadComments(session, video.id) { fetch() }
        return fetch().also { hanimeInteractions.checkSession(session) }
    }

    private suspend fun post(path: String, data: Map<String, String>, ajax: Boolean = false,
                     token: String? = null, source: String = "/", videoInteraction: Boolean = false) {
        user
        request(path, data, ajax, token, referrer = origin.resolve(source)?.toString() ?: rejected())
        if (hanime && videoInteraction) app.api.markDetailStale(site) else app.api.clearCache(site)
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

    private suspend fun hanimePost(source: String, path: String, data: Map<String, String>,
                                   videoInteraction: Boolean = false,
                                   onSuccess: (HanimeInteractionCache.Session) -> Unit = {}) {
        val session = hanimeSession()
        val doc = document(source)
        hanimeInteractions.checkSession(session)
        post(path, data + ("_token" to csrf(doc)), source = source, videoInteraction = videoInteraction)
        onSuccess(session)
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
                "is_checked" to add.toString(), "user_id" to ""), videoInteraction = true) { session ->
                hanimeInteractions.update(session, video.id) { it.withMembership(add, playlist) }
            }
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
        if (!hanime || video.site != site) rejected()
        val session = hanimeSession()
        val doc = document(video.url)
        hanimeInteractions.checkSession(session)
        val state = AccountParser.actions(site, doc)
        if ((if (positive) state.liked else state.disliked) == enable) {
            hanimeInteractions.update(session, video.id) { it.withRating(positive, enable) }
            invalidateShelfCache(site, Shelf.LIKES)
            return
        }
        val fields = mutableMapOf("like-foreign-id" to video.id, "like-user-id" to user,
            "like-is-positive" to if (positive) "1" else "0", "_token" to csrf(doc),
            "like-status" to if (state.liked) "1" else "")
        if (!positive) fields += mapOf("unlike-status" to if (state.disliked) "1" else "",
            "likes-count" to state.likes.toString(), "unlikes-count" to state.dislikes.toString())
        post("/like", fields, source = video.url, videoInteraction = true)
        hanimeInteractions.update(session, video.id) { it.withRating(positive, enable) }
        invalidateShelfCache(site, Shelf.LIKES)
    }

    suspend fun follow(video: Video?, target: FollowTarget, enable: Boolean) {
        if (hanime) {
            hanimePost(video?.url ?: rejected(), "/subscribe", mapOf("subscribe-user-id" to user,
                "subscribe-artist-id" to target.id, "subscribe-status" to if (enable) "" else "1"),
                videoInteraction = true) { session ->
                hanimeInteractions.follow(session, target.id, enable)
            }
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
        if (hanime) {
            hanimePost(item.path, "/playlist/${item.id}", mapOf("_method" to "PUT", "playlist-delete" to "on")) { session ->
                hanimeInteractions.deletePlaylist(session, item.id)
            }
        } else rPlaylist("/my/playlists/", mapOf("action" to "delete_playlists", "delete[]" to item.id))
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
                    mapOf("playlist_id" to playlist.id, "video_id" to video.id, "count" to "1")) { session ->
                    hanimeInteractions.update(session, video.id) { it.withMembership(false, playlist.id) }
                }
                invalidateShelfCache(site, Shelf.PLAYLISTS)
            }
            else -> membership(video, false, item?.id)
        }
    }

    suspend fun comment(video: Video, text: String, reply: Comment? = null, rootId: String? = reply?.id) {
        require(text.isNotBlank())
        when {
            !hanime -> post("${video.url}?mode=async", mapOf("action" to "add_comment",
                "video_id" to video.id, "comment" to text.trim()), ajax = true, source = video.url)
            reply == null -> hanimePost(video.url, "/createComment", mapOf("comment-user-id" to user,
                "comment-type" to "video", "comment-foreign-id" to video.id, "comment-text" to text.trim(),
                "comment-count" to "1", "comment-is-political" to "0"), videoInteraction = true) { session ->
                hanimeInteractions.discussionChanged(session, video.id)
            }
            else -> hanimePost(video.url, "/replyComment", mapOf("reply-comment-id" to reply.id,
                "reply-comment-text" to text.trim()), videoInteraction = true) { session ->
                hanimeInteractions.discussionChanged(session, video.id, rootId)
            }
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
            "unlike-comment-status" to if (comment.disliked) "1" else "0"), videoInteraction = true) { session ->
            hanimeInteractions.discussionChanged(session, video.id)
        }
}
