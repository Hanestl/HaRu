package com.hanestl.flule34.account

import androidx.compose.runtime.mutableStateOf
import com.hanestl.flule34.*
import com.hanestl.flule34.network.PageResponse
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
    val end: Boolean = false,
) {
    fun append(next: Page) = Page((items + next.items).distinctBy { it.id }, (videos + next.videos).distinctBy { it.id })
    val empty get() = items.isEmpty() && videos.isEmpty()
}

internal suspend fun hanimeArtistPage(
    artist: CollectionItem, number: Int,
    search: suspend (Site, String, Int, Map<String, String>) -> com.hanestl.flule34.network.FeedPage,
): Page {
    val source = com.hanestl.flule34.network.hanimeArtistLink(artist.path)
    val name = artist.name.trim()
    val query = source?.queryParameter("query") ?: name
    // The official artist link defaults to release order, not upload order.
    val filters = source?.queryParameterNames.orEmpty().filterNot { it == "query" }
        .associateWith { source?.queryParameter(it).orEmpty() }
    val result = search(Site.HANIME, query, number, filters)
    val videos = result.videos
    // Some result pages omit authors entirely. Decide the fallback before merging pages.
    if (videos.none { it.author.isNotBlank() }) return Page(videos = videos, end = result.end)
    val matches = videos.filter { video ->
        val author = video.author.trim()
        author.isNotEmpty() && (author.equals(name, true) || author.equals(query, true))
    }
    return Page(videos = matches, filteredOut = matches.isEmpty(), end = result.end)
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
            path.startsWith("/my/playlists/") -> "$path?from_my_fav_videos=$page"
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

// Home timelines outlive the screen that changed the subscription. Only a successful
// write replaces the token; no videos or account identifiers are shared here.
internal object FollowingUpdates {
    private val tokens = Site.entries.associateWith { mutableStateOf(Any()) }
    fun token(site: Site) = tokens.getValue(site).value
    fun invalidate(site: Site) { tokens.getValue(site).value = Any() }
}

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
internal const val INTERACTION_FRESH_MS = 3 * 60_000L

internal fun clearInteractionSnapshots() {
    r34Favorites.clear()
    hanimeInteractions.clear()
}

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
    // Explicit sign-out can cancel both the session probe and a sign-in in progress.
    val login = request.method == "POST" && request.url.encodedPath.trimEnd('/') == "/login"
    return if (request.method == "GET" || login) call.readPage() else call.execute().use(::PageResponse)
}

internal class AccountApi(private val app: HaruApp, val site: Site, private val background: Boolean = false) {
    private val origin = site.base.toHttpUrl()
    private val client = (if (background) app.preloadClient else app.client).accountClient()
    private val accountKey = "account_${site.name}_id"
    private val hanime get() = site == Site.HANIME
    private val sessions = accountSessions.getValue(site)
    private val loginGate = loginGates.getValue(site)
    private val vault by lazy { LoginVault(app, site) }
    private fun owner() = app.prefs.getString(accountKey, null)
    private val user get() = owner() ?: requireLogin()
    private fun capture() = sessions.capture(::owner)
    private fun checkSession(token: AccountSession.Token) = sessions.check(token, ::owner)
    private fun hanimeSession() = hanimeInteractions.session { app.prefs.getString(accountKey, null) }
    val activityCache by lazy {
        SubscriptionActivityCache(app.getSharedPreferences("subscription_activity_${site.name}", android.content.Context.MODE_PRIVATE)) {
            app.prefs.getString(accountKey, null)
        }
    }

    private fun rememberUser(token: AccountSession.Token, id: String?, renew: Boolean = false, web: Boolean = false) {
        if (background) return checkSession(token)
        sessions.publish(token, ::owner, id, renew) {
            if (!hanime && id != null && (web || vault.savedOwner != id)) vault.setAutomatic(false)
            app.prefs.edit(commit = id == null && renew) { putString(accountKey, id) }
            app.profileSnapshots.accountChanged(site, id)
            if (hanime) hanimeInteractions.session(renew = true) { id } else r34Favorites.session(id, renew = true)
            invalidateShelfCache(site)
            activityCache.invalidate()
            app.api.clearCache(site)
        }
    }

    private suspend fun request(
        path: String, fields: Map<String, String>? = null, ajax: Boolean = false,
        playlistToken: String? = null, deleteToken: String? = null, shelfPage: Int? = null,
        referrer: String = site.base + "/", photo: MultipartBody? = null,
        clearUserOnExpiry: Boolean = true, token: AccountSession.Token = capture(),
        transport: OkHttpClient = client,
        verifyMutation: (suspend () -> Boolean)? = null,
    ): String = withContext(Dispatchers.IO) {
        fun expired(): Nothing {
            // A stale background read must not sign out a newer session.
            if (clearUserOnExpiry) {
                rememberUser(token, null)
                if (!background && !hanime && token.owner != null) loginGate.expired.tryEmit(Unit)
            }
            requireLogin()
        }
        var url = origin.resolve(path) ?: rejected()
        var data = fields
        repeat(6) {
            ensureActive()
            checkSession(token)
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
            transport.accountPage(builder.build()).let { response ->
                val body = response.body
                ensureActive()
                checkSession(token)
                accountResponseGuard(response.code, response.headers["cf-mitigated"], body)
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
                    // A CSRF error on the probe alone is not evidence of an expired login.
                    if (response.code == 419 && path == "/") rejected()
                    if (response.code == 401 || response.code == 419) expired()
                    if (shelfPage != null) return@withContext shelfBody(shelfPage, response.code, body)
                    if (!response.isSuccessful) rejected()
                    if (fields != null) {
                        val action = fields["action"]
                        val kind = when {
                            playlistToken != null -> WriteKind.PLAYLIST_JSON
                            !hanime && action == "login" -> WriteKind.LOGIN
                            !hanime && action == "add_comment" -> WriteKind.MODERATION
                            hanime && path == "/createComment" -> WriteKind.COMMENT
                            hanime && path == "/replyComment" -> WriteKind.REPLY
                            else -> WriteKind.STANDARD
                        }
                        // A 204 from a redirected GET does not confirm the original write.
                        val result = if (data == null && response.code == 204) WriteResult.UNKNOWN
                            else writeResult(kind, response.code, body)
                        confirmWrite(result) {
                            verifyMutation?.invoke() ?: (kind == WriteKind.STANDARD &&
                                verifyWrite(token, path, fields, referrer))
                        }
                        checkSession(token)
                    }
                    return@withContext body
                }
            }
        }
        rejected()
    }

    private suspend fun verifyWrite(token: AccountSession.Token, path: String, fields: Map<String, String>,
                                    referrer: String): Boolean {
        if (!hanime) return matchesR34Edit(path, fields) { document(path, token) }
        if (path in setOf("/save", "/like", "/subscribe")) {
            return document(referrer, token).matchesHanimeWrite(path, fields)
        }
        if (fields["type"] == "profile" && path == "/user/${token.owner}") {
            val profile = AccountParser.profileEdit(document(referrer, token), token.owner ?: return false)
            return profile != null && profile.name == fields["name"] && profile.email == fields["email"]
        }
        return false
    }

    private suspend fun document(path: String, token: AccountSession.Token = capture()): Document = withContext(Dispatchers.IO) {
        Jsoup.parse(request(path, token = token), site.base)
    }

    private suspend fun authenticateRule34(token: AccountSession.Token, transport: OkHttpClient, secret: LoginSecret): Profile {
        check(site == Site.R34)
        return try {
            val fields = mapOf("username" to secret.email.trim(), "pass" to secret.password,
                "action" to "login", "email_link" to site.base + "/email/")
            val body = request("/login/", fields, token = token, clearUserOnExpiry = false, transport = transport)
            AccountParser.profile(site, Jsoup.parse(body, site.base))
        } catch (error: AccountError) {
            if (error.label != R.string.account_failure && error.label != R.string.account_required) throw error
            throw AccountError(R.string.signin_form_failed)
        } ?: throw AccountError(R.string.signin_form_failed)
    }

    // A save failure must not turn a successful login into a prompt to submit the password again.
    suspend fun login(email: String, password: String, remember: Boolean = false, automatic: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            check(!background && site == Site.R34)
            if (email.isBlank() || password.isEmpty()) throw AccountError(R.string.signin_form_failed)
            loginGate.manual {
                sessions.transition(::owner) { token ->
                    val secret = LoginSecret(email.trim(), password)
                    val account = authenticateRule34(token, client, secret)
                    ensureActive()
                    checkSession(token)
                    val saved = try {
                        vault.save(account.id, if (remember) secret else LoginSecret(secret.email, ""),
                            automatic = remember && automatic)
                        true
                    } catch (_: Exception) {
                        // Even if disk storage is unavailable, do not ask for a second sign-in.
                        runCatching { vault.setAutomatic(false) }
                        if (!remember) runCatching { vault.forgetPassword(account.id) }
                        false
                    }
                    rememberUser(token, account.id, renew = true)
                    app.profileSnapshots.signedIn(site, account)
                    saved
                }
            }
        }

    // Not an interceptor: credentials are never used to retry the operation that saw expiry.
    // The caller owns foreground lifetime and serializes checks with explicit user decisions.
    internal suspend fun checkSavedLogin(): Int? {
        if (background || hanime || !vault.automatic) return null
        val expected = vault.savedOwner ?: return null
        val token = capture()
        if (token.owner != null && token.owner != expected) {
            loginGate.publish { checkSession(token); vault.setAutomatic(false) }
            return null
        }
        val cookies = RecoveryCookies(client.cookieJar)
        val isolated = client.newBuilder().cookieJar(cookies).build()
        val profile = try {
            val body = request("/", clearUserOnExpiry = false, token = token, transport = isolated)
            AccountParser.checkedProfile(site, Jsoup.parse(body, site.base))
        } catch (error: AccountError) {
            if (error.label == R.string.account_verify) {
                loginGate.publish { checkSession(token); vault.setAutomatic(false) }
                return R.string.login_privacy_verify
            }
            if (error.label != R.string.account_required) throw error
            null
        }
        if (profile != null) {
            loginGate.publish {
                checkSession(token)
                if (profile.id == expected) cookies.publish()
                rememberUser(token, profile.id)
            }
            return null
        }
        return sessions.transition(::owner, expected = token) { active ->
            fun expire(disable: Boolean) = loginGate.publish {
                checkSession(active)
                if (disable) vault.setAutomatic(false)
                rememberUser(active, null)
            }
            val now = System.currentTimeMillis()
            if (!mayRecover(vault.lastAttempt, now)) {
                expire(disable = false)
                return@transition null
            }
            val secret = try { vault.read(expected).also { check(it.password.isNotEmpty()) } } catch (_: Exception) {
                expire(disable = true)
                return@transition R.string.login_privacy_manual
            }
            loginGate.publish { vault.recordAttempt(now) }
            val account = try {
                authenticateRule34(active, isolated, secret)
            } catch (failure: AccountError) {
                expire(disable = true)
                return@transition if (failure.label == R.string.account_verify) R.string.login_privacy_verify
                    else R.string.login_privacy_manual
            }
            if (account.id != expected) {
                expire(disable = true)
                return@transition R.string.login_privacy_manual
            }
            loginGate.publish {
                checkSession(active)
                cookies.publish()
                rememberUser(active, account.id, renew = true)
                app.profileSnapshots.signedIn(site, account)
            }
            null
        }
    }

    suspend fun profile(webLogin: Boolean = false): Profile? {
        val token = capture()
        // An old screen starting a read after logout must not turn cookies into a new login.
        if (!webLogin && token.owner == null) return null
        return withContext(Dispatchers.IO) {
            val doc = document("/", token)
            val profile = AccountParser.checkedProfile(site, doc)
            if (background && (profile == null || profile.id != token.owner)) requireLogin()
            val result = if (profile == null || hanime || webLogin) profile else try {
                AccountParser.memberProfile(document("/members/${profile.id}/", token), profile.id)
            } catch (failure: IOException) {
                if (background) throw failure
                profile
            }
            ensureActive()
            rememberUser(token, profile?.id, renew = webLogin && profile != null, web = webLogin)
            if (webLogin && result != null) app.profileSnapshots.signedIn(site, result)
            if (!background && !hanime && !webLogin && profile == null) loginGate.expired.tryEmit(Unit)
            result
        }
    }

    suspend fun logout(expectedOwner: String) = withContext(Dispatchers.IO) {
        check(!background)
        loginGate.logout(sessions, ::owner, expectedOwner, disableRecovery = { vault.setAutomatic(false) }) { token ->
            clearSiteCookies(origin)
            rememberUser(token, null, renew = true)
        }
    }

    suspend fun page(shelf: Shelf, number: Int, item: CollectionItem? = null, sort: String = "latest"): Page =
        withContext(Dispatchers.IO) {
            val token = capture()
            val uid = token.owner ?: requireLogin()
            if (hanime && item != null && shelf == Shelf.FOLLOWING) {
                val result = hanimeArtistPage(item, number, app.api::feedPage)
                checkSession(token)
                return@withContext result
            }
            val path = pagePath(site, uid, shelf, number, item, sort)
            val favorites = !hanime && shelf == Shelf.FAVORITES && item == null
            val revision = if (favorites) r34Favorites.beginShelf(uid) else null
            val html = request(path, shelfPage = number, token = token)
            checkSession(token)
            val result = parseShelfPage(site, shelf, item, path, html)
            val confirmedEmpty = favorites && result.empty && confirmsEmptyFavorites(uid, number, html)
            ensureActive()
            checkSession(token)
            if (revision != null) r34Favorites.listed(uid, revision, result.videos, confirmedEmpty)
            result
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
                AccountParser.ruleDetail(doc)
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
                     token: String? = null, source: String = "/", videoInteraction: Boolean = false,
                     session: AccountSession.Token = capture()) {
        if (session.owner == null) requireLogin()
        request(path, data, ajax, token, referrer = origin.resolve(source)?.toString() ?: rejected(), token = session)
        if (hanime && videoInteraction) app.api.markDetailStale(site) else app.api.clearCache(site)
    }

    private suspend fun rPlaylist(path: String, data: Map<String, String>, owner: String = user) {
        val session = capture()
        if (session.owner != owner) requireLogin()
        ruleMutation(path, data, session)
        app.api.clearCache(site)
    }

    // Subscriptions and playlists share the same official protected JSON flow.
    // A new request carries the original session through preparation, write and reconciliation.
    private suspend fun ruleMutation(path: String, data: Map<String, String>, session: AccountSession.Token,
                                     verify: (suspend () -> Boolean)? = null) {
        check(site == Site.R34)
        if (session.owner == null) requireLogin()
        val json = request("/playlist_security.php?_=${System.currentTimeMillis()}", token = session)
        val token = JSONObject(json).optString("csrf_token")
        if (!token.matches(Regex("[a-f0-9]{64}"))) rejected()
        checkSession(session)
        request(path, data + mapOf("mode" to "async", "format" to "json"), ajax = true,
            playlistToken = token, referrer = origin.resolve(path)?.toString() ?: rejected(),
            token = session, verifyMutation = verify)
        checkSession(session)
    }

    private fun csrf(doc: Document, error: Int = R.string.account_failure) =
        doc.selectFirst("meta[name=csrf-token]")?.attr("content").orEmpty().trim()
            .ifBlank { doc.valueFor("_token").trim() }.ifBlank { throw AccountError(error) }

    private suspend fun hanimePost(source: String, path: String, data: Map<String, String>,
                                   videoInteraction: Boolean = false,
                                   onSuccess: (HanimeInteractionCache.Session) -> Unit = {}) {
        val token = capture()
        val session = hanimeSession()
        val doc = document(source, token)
        hanimeInteractions.checkSession(session)
        post(path, data + ("_token" to csrf(doc)), source = source, videoInteraction = videoInteraction, session = token)
        onSuccess(session)
    }

    private suspend fun profileEditPage(id: String, token: AccountSession.Token = capture()): Pair<Document, ProfileEdit> {
        if (!hanime || user != id || !id.matches(Regex("[0-9]+"))) requireLogin()
        val doc = document("/user/$id/edit", token)
        if (user != id) requireLogin()
        return doc to (AccountParser.profileEdit(doc, id) ?: rejected())
    }

    suspend fun loadProfileEdit(id: String): ProfileEdit = profileEditPage(id).second

    suspend fun updateAvatar(id: String, uri: android.net.Uri) = withContext(Dispatchers.IO) {
        val token = capture()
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
        val (doc, _) = profileEditPage(id, token)
        val fields = mapOf("_method" to "patch", "type" to "photo", "_token" to csrf(doc))
        if (user != id) requireLogin()
        request("/user/$id", fields, referrer = "${site.base}/user/$id/edit", photo = avatarForm(fields, image, mime), token = token)
        ensureActive()
        if (user != id) requireLogin()
        app.api.clearCache(site)
    }

    suspend fun changeHanimePassword(id: String, current: String, replacement: String) {
        if (current.isEmpty() || replacement.length < 8) rejected()
        val token = capture()
        val (doc, _) = profileEditPage(id, token)
        if (user != id) requireLogin()
        post("/user/$id", mapOf("_token" to csrf(doc), "_method" to "patch", "type" to "password",
            "password_old" to current, "password_new" to replacement, "password_new_confirm" to replacement),
            source = "/user/$id/edit", session = token)
    }

    suspend fun saveProfileEdit(id: String, edit: ProfileEdit) {
        if (!edit.valid) rejected()
        val token = capture()
        val (doc, _) = profileEditPage(id, token)
        val fields = edit.fields() + ("_token" to csrf(doc))
        if (user != id) requireLogin()
        post("/user/$id", fields, source = "/user/$id/edit", session = token)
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
        val token = capture()
        val session = hanimeSession()
        val doc = document(video.url, token)
        hanimeInteractions.checkSession(session)
        val state = AccountParser.actions(site, doc)
        if (!doc.needsHanimeRatingChange(positive, enable)) {
            hanimeInteractions.ratingChanged(session, video.id, state, positive, enable)
            invalidateShelfCache(site, Shelf.LIKES)
            return
        }
        val fields = mutableMapOf("like-foreign-id" to video.id, "like-user-id" to user,
            "like-is-positive" to if (positive) "1" else "0", "_token" to csrf(doc),
            "like-status" to if (state.liked) "1" else "")
        if (!positive) fields += mapOf("unlike-status" to if (state.disliked) "1" else "",
            "likes-count" to state.likes.toString(), "unlikes-count" to state.dislikes.toString())
        post("/like", fields, source = video.url, videoInteraction = true, session = token)
        hanimeInteractions.ratingChanged(session, video.id, state, positive, enable)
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
            followRule(target, enable, capture())
            return
        }
        invalidateSubscriptions()
    }

    private fun invalidateSubscriptions() {
        invalidateShelfCache(site, Shelf.FOLLOWING)
        FollowingUpdates.invalidate(site)
        activityCache.invalidate()
    }

    private suspend fun followRule(target: FollowTarget, enable: Boolean, token: AccountSession.Token) {
        val data = target.ruleFields(enable)
        checkSession(token)
        ruleMutation(target.path, data, token) {
            // Unclear success: never resubmit. Only a fresh, complete membership read counts.
            val state = collectionFollowed(target.path) { number ->
                checkSession(token)
                page(Shelf.FOLLOWING, number).items.also { checkSession(token) }
            }
            state == enable
        }
        checkSession(token)
        invalidateSubscriptions()
    }

    internal companion object {
        // Search hits can be fuzzy and old directory snapshots used the display name as id.
        // Never use the search result, a numeric name, or an empty path as the write target.
        fun subscribedArtistId(item: CollectionItem, doc: Document, owner: String): String? {
            fun values(key: String) = doc.select("input[name=$key], input#$key").map { it.attr("value").trim() }.distinct()
            val artist = values("subscribe-artist-id").singleOrNull() ?: return null
            if (!artist.matches(Regex("[1-9][0-9]*"))) return null
            if (item.id.startsWith("artist:") && item.id != "artist:$artist") return null
            val names = doc.select("#video-artist-name")
            val name = names.map { it.text().trim() }.distinct().singleOrNull() ?: return null
            val query = com.hanestl.flule34.network.hanimeArtistLink(item.path)?.queryParameter("query")
            if (name.isBlank() || (name != item.name.trim() && name != query)) return null
            if (query != null && names.any { link ->
                    val actual = com.hanestl.flule34.network.hanimeArtistLink(link.attr("href"))?.queryParameter("query")
                    actual != null && actual != query
                }) return null
            if (values("subscribe-user-id").any { it != owner }) return null
            val status = values("subscribe-status").singleOrNull() ?: return null
            if (status != "1" && !status.equals("true", true)) return null
            return artist
        }
    }

    suspend fun unfollow(item: CollectionItem) {
        if (hanime) {
            val token = capture()
            val owner = token.owner ?: requireLogin()
            val session = hanimeSession()
            // Only after confirmation. Use the same fresh, account-bound document for
            // identity, current subscription state and CSRF; do not cache or replay it.
            for (video in page(Shelf.FOLLOWING, 1, item).videos.take(3)) {
                if (video.site != site) continue
                val doc = document(video.url, token)
                val artist = subscribedArtistId(item, doc, owner) ?: continue
                hanimeInteractions.checkSession(session)
                post("/subscribe", mapOf("subscribe-user-id" to owner, "subscribe-artist-id" to artist,
                    "subscribe-status" to "1", "_token" to csrf(doc)), source = video.url,
                    videoInteraction = true, session = token)
                hanimeInteractions.follow(session, artist, false)
                invalidateSubscriptions()
                return
            }
            throw AccountError(R.string.subscription_identity_unavailable)
        }
        val token = capture()
        if (token.owner == null) requireLogin()
        val doc = if (isRuleModelPath(item.path)) document(item.path, token) else null
        checkSession(token)
        followRule(item.ruleUnfollowTarget(doc), false, token)
    }

    suspend fun editData(item: CollectionItem): PlaylistForm {
        val doc = document(if (hanime) item.path else "/edit-playlist/${item.id}/")
        return PlaylistEditParser.parse(site, item.id, doc) ?: rejected()
    }

    private suspend fun createR34Playlist(data: Map<String, String>) {
        val token = capture()
        val owner = token.owner ?: requireLogin()
        withContext(Dispatchers.IO) {
            suspend fun directory() = r34PlaylistIds(request("/my/playlists/", token = token), owner)
            val before = directory()
            val path = "/create-playlist/"
            request(path, data, referrer = site.base + path, token = token, verifyMutation = {
                matchesR34Creation(before, directory(), data) { id ->
                    PlaylistEditParser.parse(site, id, document("/edit-playlist/$id/", token))
                }
            })
            checkSession(token)
            app.api.clearCache(site)
        }
    }

    suspend fun savePlaylist(item: CollectionItem?, form: PlaylistForm, video: Video? = null) {
        val data = PlaylistEditParser.fields(site, form, creating = item == null)
        if (hanime) {
            if (item == null) {
                val first = video ?: rejected()
                hanimePost(first.url, "/createPlaylist", data + ("create-playlist-video-id" to first.id)) { session ->
                    hanimeInteractions.playlistCreated(session, first.id)
                }
            } else hanimePost(item.path, "/playlist/${item.id}", data + ("_method" to "PUT"))
        } else if (item == null) {
            createR34Playlist(data)
        } else {
            val path = "/edit-playlist/${item.id}/"
            post(path, data, source = path)
        }
        invalidateShelfCache(site, Shelf.PLAYLISTS)
    }

    suspend fun deletePlaylist(item: CollectionItem) {
        if (hanime) {
            hanimePost(item.path, "/playlist/${item.id}", mapOf("_method" to "PUT", "playlist-delete" to "on")) { session ->
                hanimeInteractions.deletePlaylist(session, item.id)
            }
        } else {
            val uid = user
            r34Favorites.deletePlaylist(uid, item.id) {
                rPlaylist("/my/playlists/", mapOf("action" to "delete_playlists", "delete[]" to item.id), uid)
            }
        }
        invalidateShelfCache(site, Shelf.PLAYLISTS)
    }

    suspend fun remove(shelf: Shelf, item: CollectionItem?, video: Video) {
        when {
            shelf == Shelf.HISTORY && hanime -> {
                val token = capture()
                if (token.owner == null) requireLogin()
                request("/user/tab-item/${video.id}", mapOf("tab" to "histories"),
                    deleteToken = csrf(document(video.url, token)), token = token)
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
            hanimeInteractions.voted(session, video.id, comment)
        }
}
