package com.hanestl.flule34

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hanestl.flule34.network.publicChecks
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

private const val MAX_THUMBNAIL = 256 * 1024
private const val MAX_SOURCE = 4L * 1024 * 1024
private const val EDGE = 192
private val mediaAvatar = Regex("""/[a-z0-9_-]+/avatar/[a-z0-9_-]+[.](?:png|jpg|jpeg|gif|webp|avif)""", RegexOption.IGNORE_CASE)

// The media server adds a transient query. Never give that URL to a disk-backed
// image loader. Only pixels from the dedicated public avatar route may persist.
internal fun hanimeMediaAvatar(address: String): Boolean {
    if (address.length !in 1..4096) return false
    val url = address.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.port == 443 && url.host == "vdownload.hembed.com" &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
        url.toString() == address && mediaAvatar.matches(url.encodedPath) &&
        !url.pathSegments.first().equals("private", true)
}

internal class ProfileAvatarCache(
    directory: File, private val scope: CoroutineScope, private val owner: () -> String?,
    private val privateMode: () -> Boolean, private val now: () -> Long,
    client: () -> OkHttpClient,
) {
    private val target = File(directory, "profile-image-hanime-v1")
    private val file = AtomicFile(target)
    private val disk = Mutex()
    private val load = Mutex()
    private val http by lazy { client().publicChecks() }
    private var generation by mutableIntStateOf(0)
    val revision get() = generation
    private class Photo(val id: String, val key: String, val savedAt: Long, val image: Bitmap)
    private var photo by mutableStateOf<Photo?>(null)
    private fun valid(id: String, ticket: Int) = generation == ticket && owner() == id && !privateMode()
    fun current(id: String) = photo?.takeIf { it.id == id && owner() == id && !privateMode() }?.image
    fun fresh(id: String) = photo?.let {
        current(id) != null && now() - it.savedAt in 0L until PROFILE_SUMMARY_MS
    } == true

    fun accountChanged() {
        val ticket = ++generation
        photo = null
        scope.launch(Dispatchers.IO) { disk.withLock { if (generation == ticket && photo == null) file.delete() } }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        disk.withLock {
            generation++
            photo = null
            file.delete()
        }
    }

    suspend fun diskBytes() = withContext(Dispatchers.IO) {
        disk.withLock { target.length() + File("$target.bak").length() + File("$target.new").length() }
    }

    private fun hash(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())

    suspend fun restore() = withContext(Dispatchers.IO) {
        disk.withLock {
            val ticket = generation
            val id = owner()?.takeIf { it.isNotBlank() }
            if (id == null) file.delete()
            if (id == null || privateMode()) return@withLock
            val saved = try {
                DataInputStream(file.openRead()).use { input ->
                    require(input.readInt() == 1 && ByteArray(32).also(input::readFully).contentEquals(hash(id)))
                    val key = ByteArray(32).also(input::readFully).toHexString()
                    val stamp = input.readLong()
                    val size = input.readInt().also { require(it in 1..MAX_THUMBNAIL) }
                    val bytes = ByteArray(size).also(input::readFully)
                    require(input.read() == -1 && now() - stamp in 0L until 7 * PROFILE_SUMMARY_MS)
                    Photo(id, key, stamp, requireNotNull(thumbnail(bytes)))
                }
            } catch (_: Exception) {
                file.delete()
                null
            }
            if (valid(id, ticket) && photo == null) photo = saved
        }
    }

    // Calls from the profile hub and details share a single load. A rotated query
    // alone is not evidence of a new image. Explicit uploads increment version.
    suspend fun refresh(id: String, address: String, version: Long, force: Boolean = false): Bitmap? {
        if (!hanimeMediaAvatar(address)) return null
        val url = address.toHttpUrlOrNull() ?: return null
        val path = if (publicProfileAvatar(Site.HANIME, address)) address else url.encodedPath
        val key = hash("$version:$path")
        val ticket = generation
        return withContext(Dispatchers.IO) {
            load.withLock {
                if (!valid(id, ticket)) return@withLock null
                val old = photo?.takeIf { it.id == id }
                if (!force && old?.key == key.toHexString() && now() - old.savedAt in 0L until PROFILE_SUMMARY_MS)
                    return@withLock old.image
                val request = Request.Builder().url(url).header("Referer", Site.HANIME.base + "/").build()
                val pair = try {
                    http.newCall(request).execute().use { response ->
                        val body = response.body
                        if (response.code != 200 || body.contentType()?.type != "image" ||
                            body.contentLength() > MAX_SOURCE || body.source().request(MAX_SOURCE + 1)) return@withLock null
                        val image = thumbnail(body.source().readByteArray()) ?: return@withLock null
                        image to (!response.cacheControl.noStore && !response.cacheControl.noCache)
                    }
                } catch (_: IOException) { return@withLock null }
                ensureActive()
                val image = pair.first
                disk.withLock {
                    if (valid(id, ticket)) {
                        if (pair.second) {
                            val stamp = now()
                            photo = Photo(id, key.toHexString(), stamp, image)
                            save(id, key, stamp, image)
                        } else {
                            photo = null
                            file.delete()
                        }
                    }
                }
                image.takeIf { valid(id, ticket) }
            }
        }
    }

    private fun save(id: String, key: ByteArray, stamp: Long, image: Bitmap) {
        val bytes = ByteArrayOutputStream()
        if (!image.compress(Bitmap.CompressFormat.PNG, 100, bytes) || bytes.size() > MAX_THUMBNAIL) return
        try {
            val stream = file.startWrite()
            try {
                val out = DataOutputStream(stream)
                out.writeInt(1)
                out.write(hash(id))
                out.write(key)
                out.writeLong(stamp)
                out.writeInt(bytes.size())
                bytes.writeTo(out)
                out.flush()
                file.finishWrite(stream)
            } catch (failure: Throwable) {
                file.failWrite(stream)
                throw failure
            }
        } catch (_: IOException) { /* Optional image cache. */ }
    }

    private fun thumbnail(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
        val max = maxOf(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (max / inSampleSize > 2 * EDGE) inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val edge = maxOf(bitmap.width, bitmap.height)
        if (edge <= EDGE) return bitmap
        return bitmap.scale((bitmap.width * EDGE / edge).coerceAtLeast(1),
            (bitmap.height * EDGE / edge).coerceAtLeast(1), true)
    }
}
