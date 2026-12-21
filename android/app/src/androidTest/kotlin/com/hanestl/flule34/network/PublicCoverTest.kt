package com.hanestl.flule34.network

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.feed.cardThumbnail
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assume.assumeTrue
import org.junit.Test

// Explicit opt-in diagnostic. The fixture is bundled, never taken from a device database.
class PublicCoverTest {
    @Test fun inspectBundledEntry() {
        val id = InstrumentationRegistry.getArguments().getString("haruPublicCoverId").orEmpty()
        assumeTrue(id.matches(Regex("[1-9][0-9]{0,12}")))
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        check(context.packageName.endsWith(".regression.nativedebug"))
        val folders = context.assets.open("curated_libraries/v1.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray("libraries")
        }
        val entry = (0 until folders.length()).asSequence().flatMap { i ->
            val rows = folders.getJSONObject(i).getJSONArray("videos")
            (0 until rows.length()).asSequence().map { rows.getJSONObject(it) }
        }.first { it.getString("id") == id }
        val item = Video(Site.R34, id, "", "/video/$id/${entry.getString("slug")}/", entry.getString("thumbnailUrl"))
        val client = OkHttpClient.Builder().withSiteHeaders().addNetworkInterceptor { chain ->
            check(chain.request().header("Cookie") == null && chain.request().header("Authorization") == null)
            chain.proceed(chain.request())
        }.build().publicChecks()
        val target = detailUrl(item)
        check(item.matchesDetail(target))
        val images = listOf(cardThumbnail(item.site, item.thumbnail), item.thumbnail).distinct().map { url ->
            check(url.startsWith(Site.R34.base + "/contents/videos_screenshots/"))
            try {
                client.newCall(Request.Builder().url(url).build()).execute().use { image ->
                    "${image.code}:${image.body.contentType()?.type}"
                }
            } catch (e: java.io.IOException) { e.javaClass.simpleName }
        }
        val status = try {
            val page = runBlocking { client.fetchPage(target, probe = true) }
            val doc = Jsoup.parse(page.body, target.toString())
            "images=$images public=${page.code} trusted=${item.trustedDetail(target, page, doc)} " +
                "missingEvidence=${item.confirmedMissing(page, doc)}"
        } catch (e: Exception) {
            throw AssertionError("Public check incomplete: images=$images detail=${e.javaClass.simpleName}")
        }
        runner.sendStatus(2, Bundle().apply { putString("stream", "CoverCheck: $status\n") })
    }
}
