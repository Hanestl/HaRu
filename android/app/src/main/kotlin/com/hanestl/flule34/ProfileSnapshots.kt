package com.hanestl.flule34

import android.util.AtomicFile
import androidx.compose.runtime.mutableIntStateOf
import com.hanestl.flule34.account.Profile
import com.hanestl.flule34.account.persistentAvatar
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val PROFILE_SUMMARY_MS = 24L * 60 * 60 * 1_000

// Public, unsigned images only. A profile may include private and signed URLs.
private val hanimeAvatar = Regex(
    """/(?:[a-z0-9_-]+/)*(?:avatars?|users?|photos?|profile|profile_photos?|user_photos?|pictures?)(?:/[a-z0-9_-]+)*/[a-z0-9_.-]+[.](?:png|jpg|jpeg|webp|gif|avif)""",
    RegexOption.IGNORE_CASE,
)

// Accept only a single numeric cache-buster on a known public image. Match the raw
// query to reject encoded delimiters, duplicate parameters and arbitrary signatures.
private val avatarVersion = Regex("(?:v=|ver=|version=|t=|ts=|time=|updated_at=)?[0-9]{1,16}")

internal fun publicProfileAvatar(site: Site, address: String): Boolean {
    if (site == Site.R34) return persistentAvatar(address)
    if (address.length !in 1..1024) return false
    val url = address.toHttpUrlOrNull() ?: return false
    val base = site.base.removePrefix("https://")
    return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        url.fragment == null && url.toString() == address &&
        url.encodedQuery?.let { avatarVersion.matches(it) } != false &&
        (url.host == base || url.host.endsWith(".$base") || url.host == "vdownload.hembed.com") &&
        (hanimeAvatar.matches(url.encodedPath) || url.encodedPath == "/avatar.png") &&
        url.pathSegments.none { it.equals("private", true) }
}

internal fun profileName(value: String, owner: String): String? = value.trim().takeIf {
    it.length in 1..160 && it != owner && !it.contains('@') && !it.contains("://") && it.none(Char::isISOControl)
}

// The disk representation intentionally cannot contain account credentials, stats or full pages.
internal class ProfileSummary(val name: String, val avatar: String, val checked: Long, val photoVersion: Long)

internal class ProfileSnapshots(
    private val directory: File,
    private val scope: CoroutineScope,
    private val owner: (Site) -> String?,
    private val privateMode: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    client: () -> okhttp3.OkHttpClient = { error("No image client") },
) {
    constructor(app: HaruApp, scope: CoroutineScope) : this(app.cacheDir, scope,
        { app.prefs.getString("account_${it.name}_id", null) }, { app.prefs.getBoolean(PRIVATE_MODE, false) },
        client = { app.client })

    val avatars = ProfileAvatarCache(directory, scope, { owner(Site.HANIME) }, privateMode, now, client)

    private class Record(val id: String, val summary: ProfileSummary)
    private val records = mutableMapOf<Site, Record>()
    private val revisions = Site.entries.associateWith { mutableIntStateOf(0) }
    private val disk = Mutex()
    private fun file(site: Site) = File(directory, "profile-${site.name}-v1")
    private fun fileSet(site: Site) = listOf(file(site), File("${file(site)}.bak"), File("${file(site)}.new"))
    private fun digest(site: Site, id: String) = MessageDigest.getInstance("SHA-256").digest("${site.name}:$id".toByteArray())
    fun revision(site: Site) = revisions.getValue(site).intValue

    @Synchronized fun summary(site: Site, id: String): ProfileSummary? =
        records[site]?.takeIf { !privateMode() && it.id == id && owner(site) == id }?.summary

    // Bind all writes from a slot to the account generation in which the read started.
    @Synchronized fun publish(site: Site, generation: Int, profile: Profile, photoVersion: Long = 0L) {
        if (generation != revision(site) || privateMode() || owner(site) != profile.id) return
        val name = profileName(profile.name, profile.id) ?: return
        val old = summary(site, profile.id)
        val avatar = profile.avatar.ifBlank { old?.avatar.orEmpty() }
            .takeIf { publicProfileAvatar(site, it) }.orEmpty()
        val version = if (avatar == old?.avatar) maxOf(photoVersion, old.photoVersion) else photoVersion
        records[site] = Record(profile.id, ProfileSummary(name, avatar, now(), version))
        schedule(site)
    }

    @Synchronized fun accountChanged(site: Site, id: String?) {
        val record = records[site]
        if (site == Site.HANIME && (id == null || record?.id != id)) avatars.accountChanged()
        if (record?.id != id || id == null) records.remove(site)
        revisions.getValue(site).intValue++
        schedule(site)
    }

    @Synchronized fun signedIn(site: Site, profile: Profile) {
        if (privateMode() || owner(site) != profile.id || profileName(profile.name, profile.id) == null) return
        publish(site, revision(site), profile)
        revisions.getValue(site).intValue++
    }

    private fun schedule(site: Site) { scope.launch(Dispatchers.IO) { persist(site) } }

    // AtomicFile requires external synchronization. A queued writer always takes the latest value
    // under the disk lock, so a late write cannot undo logout or explicit cache clearing.
    private suspend fun persist(site: Site) = disk.withLock {
        val record = synchronized(this) { records[site]?.takeIf { owner(site) == it.id } }
        val dest = AtomicFile(file(site))
        if (record == null) {
            dest.delete()
            return@withLock
        }
        try {
            val stream = dest.startWrite()
            try {
                val out = DataOutputStream(stream)
                out.write(digest(site, record.id))
                out.writeLong(record.summary.checked)
                out.writeUTF(record.summary.name)
                out.writeUTF(record.summary.avatar)
                out.writeLong(record.summary.photoVersion)
                out.flush()
                dest.finishWrite(stream)
            } catch (failure: Throwable) {
                dest.failWrite(stream)
                throw failure
            }
        } catch (_: IOException) { /* Optional cache. Keep the in-memory identity. */ }
    }

    suspend fun restore() = withContext(Dispatchers.IO) {
        avatars.restore()
        disk.withLock {
            for (site in Site.entries) {
                val id = owner(site)
                val generation = revision(site)
                val src = AtomicFile(file(site))
                if (id.isNullOrBlank()) {
                    src.delete()
                    continue
                }
                if (privateMode()) continue
                val saved = try {
                    DataInputStream(src.openRead()).use { input ->
                        require(file(site).length() <= 4096)
                        val key = ByteArray(32).also(input::readFully)
                        require(key.contentEquals(digest(site, id)))
                        val checked = input.readLong()
                        val name = requireNotNull(profileName(input.readUTF(), id))
                        val avatar = input.readUTF()
                        val version = input.readLong()
                        require(avatar.isEmpty() || publicProfileAvatar(site, avatar))
                        require(checked > 0 && version >= 0 && input.read() == -1)
                        ProfileSummary(name, avatar, checked, version)
                    }
                } catch (_: Exception) {
                    src.delete()
                    continue
                }
                synchronized(this@ProfileSnapshots) {
                    if (!privateMode() && generation == revision(site) && id == owner(site) && site !in records) {
                        records[site] = Record(id, saved)
                    }
                }
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        disk.withLock {
            synchronized(this@ProfileSnapshots) {
                records.clear()
                revisions.values.forEach { it.intValue++ }
            }
            Site.entries.forEach { AtomicFile(file(it)).delete() }
        }
    }

    suspend fun diskBytes(): Long = withContext(Dispatchers.IO) {
        disk.withLock { Site.entries.sumOf { site -> fileSet(site).sumOf { it.length() } } }
    }
}
