package com.hanestl.flule34

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.account.AccountApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test

class ProfileAvatarDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app = runner.targetContext.applicationContext as HaruApp
    private fun report(text: String) = runner.sendStatus(2, Bundle().apply {
        putString("stream", "ProfileAvatar: $text\n")
    })

    // Explicit, read-only device diagnostic. Never emit a host, path, query value, or identity.
    @Test fun publicAvatarKind() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("haruAvatarProbe") == "true")
        check(app.packageName.endsWith(".regression.nativedebug"))
        runBlocking { withTimeout(15_000) { app.ready.first { it } } }
        check(!app.prefs.getBoolean(PRIVATE_MODE, false))
        val site = Site.HANIME
        val api = AccountApi(app, site, background = true)
        val owner = checkNotNull(app.prefs.getString("account_${site.name}_id", null))
        val profile = try {
            runBlocking { api.profile() }
        } catch (failure: Exception) {
            throw AssertionError("ProfileAvatar: ${failure.javaClass.simpleName}")
        }
        val raw = profile?.avatar.orEmpty()
        val url = raw.toHttpUrlOrNull()
        val summary = app.profileSnapshots.summary(site, owner)
        val origin = when (url?.host) {
            "hanime1.me" -> "primary"
            "vdownload.hembed.com" -> "media"
            "i.hanime1.me", "static.hanime1.me" -> "static"
            "lh3.googleusercontent.com" -> "provider"
            else -> "other"
        }
        val version = when {
            url?.encodedQuery == null -> "none"
            url.encodedQuery.orEmpty().matches(Regex("[0-9]{1,19}")) -> "timestamp"
            url.encodedQuery.orEmpty().matches(Regex("(v|ver|version|t|ts|time|updated_at)=[0-9]{1,19}")) -> "counter"
            else -> "other"
        }
        val types = setOf("avatars", "avatar", "users", "user", "photos", "photo", "user-avatar",
            "user-avatars", "profile", "profile-photos", "user_images", "storage", "pictures",
            "images", "uploads", "profile_pictures", "dp", "user-dp", "user_dps", "assets", "img")
        val shape = url?.pathSegments?.take(5)?.joinToString("/") { part ->
            when {
                part in types -> part
                part.matches(Regex("[0-9]+")) -> "number"
                part.matches(Regex("[a-zA-Z0-9_-]+[.](?:jpg|png|webp|gif|jpeg|avif)")) -> "image"
                else -> "other"
            }
        }
        report("present=${raw.isNotBlank()} restored=${summary?.avatar?.isNotBlank() == true} " +
            "origin=$origin version=$version shape=$shape allowed=${publicProfileAvatar(site, raw)}")
        check(raw.isNotBlank())
    }

    private val sample = Site.HANIME
    private val address = "https://vdownload.hembed.com/user/avatar/picture.png?temporary=fixture"
    private val testDir get() = java.io.File(app.cacheDir, "fixture-profile-image")
    private fun snapshotHttp(noStore: Boolean, calls: java.util.concurrent.atomic.AtomicInteger): okhttp3.OkHttpClient {
        val source = android.graphics.Bitmap.createBitmap(240, 240, android.graphics.Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.BLUE)
        val png = java.io.ByteArrayOutputStream().apply {
            check(source.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, this))
        }.toByteArray()
        return okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            check(chain.request().header("Cookie") == null)
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .header("Cache-Control", if (noStore) "no-store" else "public, max-age=1200")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
    }

    @Test fun scopedPixelsClearAndDoNotCachePrivateResponses() = runBlocking {
        check(app.packageName.endsWith(".regression.nativedebug"))
        val calls = java.util.concurrent.atomic.AtomicInteger()
        var hidden = false
        var user = "42"
        fun cache(block: Boolean = false) = ProfileAvatarCache(testDir, this, { user }, { hidden },
            System::currentTimeMillis) { snapshotHttp(block, calls) }
        val store = cache()
        store.clear()
        try {
            val original = checkNotNull(store.refresh(user, address, 0L))
            check(original.width == 192 && original.height == 192)
            check(store.diskBytes() in 1..270_000 && calls.get() == 1)
            check(store.refresh(user, address + "2", 0L) === original && calls.get() == 1)
            check(store.refresh(user, address, 1L) !== original && calls.get() == 2)
            val serialized = java.io.File(testDir, "profile-image-hanime-v1").readBytes().decodeToString()
            check("fixture" !in serialized && "hembed" !in serialized && "temporary" !in serialized)
            hidden = true
            check(store.current(user) == null && store.refresh(user, address, 2L) == null && calls.get() == 2)
            val privateStore = cache()
            privateStore.restore()
            hidden = false
            check(privateStore.current(user) == null)
            user = "73"
            check(store.current(user) == null && store.current("42") == null)
            val switched = cache()
            switched.restore()
            check(switched.current(user) == null && switched.diskBytes() == 0L)
            val blocked = cache(true)
            check(blocked.refresh(user, address, 0L) != null && blocked.diskBytes() == 0L)
            check(blocked.current(user) == null)
        } finally { store.clear() }
    }

    @Test fun coldStartWithSyntheticPixels() {
        val stage = InstrumentationRegistry.getArguments().getString("haruAvatarStage")
        assumeTrue(stage == "seed" || stage == "restore")
        check(app.packageName.endsWith(".regression.nativedebug"))
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val owner = "42"
        val marker = java.io.File(testDir, "process")
        runBlocking {
            val cache = ProfileAvatarCache(testDir, this, { owner }, { false }, System::currentTimeMillis) {
                snapshotHttp(false, calls)
            }
            if (stage == "seed") {
                cache.clear()
                check(cache.refresh(owner, address, 0L) != null && calls.get() == 1)
                check(cache.diskBytes() > 0)
                marker.writeText(android.os.Process.myPid().toString())
                report("synthetic seed cached=true")
            } else {
                try {
                    check(marker.readText().toInt() != android.os.Process.myPid())
                    cache.restore()
                    val image = checkNotNull(cache.current(owner))
                    check(image.getPixel(0, 0) == android.graphics.Color.BLUE && calls.get() == 0)
                    check(cache.refresh(owner, address + "rotated", 0L) === image && calls.get() == 0)
                    report("synthetic restored=true requests=0")
                } finally { cache.clear(); marker.delete() }
            }
        }
    }

    @Test fun liveColdStart() {
        val stage = InstrumentationRegistry.getArguments().getString("haruLiveAvatarStage")
        assumeTrue(stage == "seed" || stage == "restore")
        check(app.packageName.endsWith(".regression.nativedebug"))
        runBlocking { withTimeout(15_000) { app.ready.first { it } } }
        check(!app.prefs.getBoolean(PRIVATE_MODE, false))
        val owner = checkNotNull(app.prefs.getString("account_${sample.name}_id", null))
        val marker = java.io.File(app.cacheDir, "fixture-live-profile-avatar-process")
        val cache = app.profileSnapshots.avatars
        if (stage == "restore") {
            try {
                check(marker.readText().toInt() != android.os.Process.myPid())
                val restored = cache.current(owner)
                report("live coldStart=${restored != null} networkRequested=false")
                check(restored != null)
            } finally { marker.delete() }
            return
        }
        val profile = try { runBlocking { AccountApi(app, sample, background = true).profile() } }
            catch (failure: Exception) { throw AssertionError("ProfileAvatar: ${failure.javaClass.simpleName}") }
        check(profile?.id == owner)
        val bitmap = runBlocking { cache.refresh(owner, profile?.avatar.orEmpty(),
            app.profileSnapshots.summary(sample, owner)?.photoVersion ?: 0L, force = true) }
        val ready = bitmap != null && cache.current(owner) === bitmap && runBlocking { cache.diskBytes() > 0 }
        report("live downloaded=${bitmap != null} persisted=$ready")
        check(ready)
        marker.writeText(android.os.Process.myPid().toString())
    }
}
