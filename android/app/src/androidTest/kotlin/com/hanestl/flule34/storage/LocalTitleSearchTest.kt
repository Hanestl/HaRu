package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.account.PlaylistOrder
import com.hanestl.flule34.translate.Entry
import com.hanestl.flule34.translate.Layer
import com.hanestl.flule34.translate.Term
import com.hanestl.flule34.translate.TranslationQuery
import com.hanestl.flule34.translate.ZH
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalTitleSearchTest {
    private fun withStore(block: suspend LocalStore.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("title-search-", ".sqlite", context.cacheDir)
        try {
            LocalStore(context, file.absolutePath).use { runBlocking { it.block() } }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun clip(id: Int, site: Site = Site.R34, title: String = "Clip $id") =
        Video(site, id.toString(), title, "${site.base}/video/$id/sample/", rating = 80)

    private fun Video.entry(text: String, lang: String = ZH) =
        Entry(Term(site.id, lang, "title", id), user = Layer(text, title))

    @Test fun folderPagesAndPlayAllUseCurrentLanguageAndSnapshot() = withStore {
        val folder = createLibrary("Title search")
        val clips = (1..64).map { clip(it) }
        val original = clip(100, title = "蓝色 original")
        val other = clip(1, Site.HANIME)
        val low = clip(200, title = "蓝色").copy(rating = 20)
        addToFolders(setOf(folder), clips + original + other + low)
        val rows = (clips + original).map { it.entry("蓝色译名") } + other.entry("蓝色", "ja")
        val zh = TranslationQuery.from(rows, ZH, "蓝色")
        val filter = PlaylistFilter(query = "蓝色", order = PlaylistOrder.TITLE, minRating = 70)
        val source = LocalVideoSource(this, folder)
        val ids = (clips + original).sortedBy { it.title }.map { it.storageId }
        val pages = source.page(filter, 48, 0, zh) + source.page(filter, 48, 48, zh)
        check(pages.map { it.storageId } == ids)
        check(source.all(filter, zh) == pages)
        val ja = TranslationQuery.from(rows, "ja", "蓝色")
        check(source.all(filter, ja).map { it.storageId } == listOf(other.storageId, original.storageId))
        val changed = TranslationQuery.from(emptyList(), ZH, "蓝色")
        check(source.all(filter, changed).single().storageId == original.storageId)
        check(LocalVideoSource(this, folder, site = Site.HANIME).all(filter, zh).isEmpty())
    }

    @Test fun laterUnionsAuthorIdAndTitlesBeforePagingWithoutSqlVariableLimit() = withStore {
        val originals = (1..56).map { clip(it) }
        val author = clip(2000).copy(author = "sky author")
        val duplicate = clip(2001, title = "sky")
        val other = clip(1, Site.HANIME)
        val videos = originals + author + duplicate + other
        videos.forEach { setLocal(LocalShelf.LATER, it, true) }
        val entries = (1..1100).map { clip(it).entry("Sky $it") } + duplicate.entry("Sky")
        val q = TranslationQuery.from(entries, ZH, "sKy")
        suspend fun page(skip: Int, count: Int, site: Site? = null, query: TranslationQuery = q) =
            searchLocalVideos(LocalShelf.LATER, query, site, count, skip, WatchFilter.ALL).map { it.video.storageId }
        val expected = localVideos(LocalShelf.LATER, limit = 100).filter { it.video.site == Site.R34 }
            .map { it.video.storageId }
        check(expected.size == 58)
        check(page(0, 48) + page(48, 48) == expected)
        check(page(0, Int.MAX_VALUE) == expected)
        check(page(0, 48, Site.HANIME).isEmpty())
        check(page(0, 48, query = TranslationQuery.from(entries, ZH, "2000")).single() == author.storageId)
    }

    @Test fun historyIncludesProgressOnlyAndSeparatesSitesAndWatchStatus() = withStore {
        val progress = clip(12)
        val visited = clip(12, Site.HANIME)
        val both = clip(13)
        record(progress, 9_000L, 60_000L)
        recordVisit(visited) { true }
        recordVisit(both) { true }
        markCompleted(listOf(both), true)
        val rows = listOf(progress.entry("海边"), both.entry("海边"), visited.entry("海边", "ja"))
        suspend fun result(watch: WatchFilter, lang: String = ZH) =
            searchLocalVideos(LocalShelf.BROWSE, TranslationQuery.from(rows, lang, "海边"), null, 50, 0, watch)
                .map { it.video.storageId }
        check(result(WatchFilter.ALL).size == 2)
        check(result(WatchFilter.IN_PROGRESS).single() == progress.storageId)
        check(result(WatchFilter.COMPLETED).single() == both.storageId)
        check(result(WatchFilter.BROWSED).isEmpty())
        check(result(WatchFilter.BROWSED, "ja").single() == visited.storageId)
    }
}
