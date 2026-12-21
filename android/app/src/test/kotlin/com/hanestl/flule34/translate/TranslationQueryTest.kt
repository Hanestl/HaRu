package com.hanestl.flule34.translate

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TranslationQueryTest {
    private val tag = Term(RULE, ZH, "tag", "red sky")
    private val title = Term(RULE, ZH, "title", "42")
    private val video = Video(Site.R34, "42", "Original Clip", "")

    private fun index(vararg rows: Entry) = CatalogIndex().apply { load(rows.associateBy { it.term }) }

    @Test fun originalTitlesAndUnlinkedAliasesRemainSearchableWithinTheirSiteAndLanguage() {
        val entries = listOf(Entry(title, user = Layer("秋日", video.title)),
            Entry(title.copy(site = HANIME), learned = Layer("冬日", video.title)),
            Entry(title.copy(target = "en"), user = Layer("Autumn", video.title)))
        fun query(text: String) = TranslationQuery.from(entries, ZH, text)
        assertTrue(query(" origINAL ").matches(video))
        assertTrue(query("秋").matches(video))
        assertFalse(query("秋").matches(video.copy(site = Site.HANIME)))
        assertFalse(query("冬").matches(video))
        assertFalse(query("Autumn").matches(video))
        assertTrue(query("冬").matches(video.copy(site = Site.HANIME)))
        assertTrue(query("  ").matches(video))
        assertTrue(query("  ").titleIds(Site.R34).isEmpty())
    }

    @Test fun oneCharacterFilterNeedsAnExactIdeographAndNeverExpandsLatinPrefixes() {
        val rows = listOf(Entry(tag, user = Layer("North", "Red Sky")),
            Entry(tag.copy(canonical = "snow"), user = Layer("雪", "Snow")),
            Entry(tag.copy(canonical = "storm"), user = Layer("雪暴", "Storm")))
        fun terms(text: String) = TranslationQuery.from(rows, ZH, text).filterTerms("tag")
        assertTrue(terms("N").isEmpty())
        assertEquals(listOf("Snow"), terms("雪"))
        assertEquals(listOf("Red Sky"), terms("No"))
    }

    @Test fun reverseLookupIncludesEachLayerAndKeepsOriginalSpelling() {
        val row = Entry(tag, builtIn = "红天", learned = Layer("赤天", "Red Sky"), user = Layer("黄昏", "Red_Sky"))
        for (text in listOf("红天", "赤", "昏")) {
            val query = TranslationQuery.from(listOf(row), ZH, text)
            assertTrue(query.matchesTranslation(Site.R34, "tag", " Red   SKY "))
            assertFalse(query.matchesTranslation(Site.R34, "category", "Red_Sky"))
            assertFalse(query.matchesTranslation(Site.HANIME, "tag", "Red_Sky"))
            assertEquals(setOf("Red_Sky"), query.aliases(Site.R34, "tag"))
        }
    }

    @Test fun multipleOriginsWithTheSameTranslationStayDistinctAndExactMatchesSortFirst() = runTest {
        val search = LocalSearch(index(
            Entry(tag, builtIn = "蓝色"),
            Entry(tag.copy(canonical = "blue"), user = Layer("蓝", "Blue")),
            Entry(tag.copy(kind = "category", canonical = "azure"), user = Layer("蓝", "Azure")),
            Entry(tag.copy(kind = "category", canonical = "blue"), user = Layer("蓝", "BLUE")),
            Entry(tag.copy(site = HANIME), builtIn = "蓝"),
        ), Options(), "zh")
        val suggestions = search.suggestions(Site.R34, "蓝")
        assertEquals(listOf("Azure", "BLUE"), suggestions.categories.map { it.original })
        assertEquals(listOf("Blue", "red sky"), suggestions.tags.map { it.original })
        assertEquals(listOf("azure", "blue", "red sky"), search.directAliases(Site.R34, "蓝").map(::normalize))
        assertTrue(search.directAliases(Site.R34, "Blue").isEmpty())
        assertTrue(search.suggestions(Site.HANIME, "蓝").categories.isEmpty())
    }

    @Test fun unlinkedRuleTitleUsesTextButHanimeCanOpenByIdAndMalformedSlugsNeverOpen() = runTest {
        val search = LocalSearch(index(
            Entry(title, learned = Layer("夜晚", "Evening")),
            Entry(title.copy(canonical = "19"), user = Layer("夜晚", "")),
            Entry(title.copy(canonical = "17"), learned = Layer("夜晚", "Late", slug = "bad%2Fpath")),
            Entry(title.copy(canonical = "21"), user = Layer("夜晚", "Night", slug = "night")),
            Entry(title.copy(site = HANIME), learned = Layer("夜晚", "Evening")),
        ), Options(), "zh")
        assertEquals(setOf("Evening", "Late"), search.directAliases(Site.R34, "夜晚").toSet())
        assertEquals(listOf("21"), search.matchingTitles(Site.R34, "夜晚").map { it.id })
        assertEquals("${Site.HANIME.base}/watch?v=42", search.matchingTitles(Site.HANIME, "夜晚").single().url)
        assertTrue(search.directAliases(Site.HANIME, "夜晚").isEmpty())
    }

    @Test fun idSearchIsNotLimitedToEightSuggestionsOrFirstPage() {
        val entries = (1..1200).map { Entry(title.copy(canonical = "$it"), learned = Layer("湖", "Lake $it")) }
        val search = TranslationQuery.from(entries, ZH, "湖")
        assertEquals(1200, search.titleIds(Site.R34).size)
        assertTrue(search.matches(video.copy(id = "1200")))
        assertTrue(search.titleIds(Site.HANIME).isEmpty())
    }

    @Test fun sameDraftSeesCommitRemovalAndReplacementAndOlderSnapshotsDoNotChange() = runTest {
        val row = Entry(tag, builtIn = "日落")
        val catalog = index(row)
        val search = LocalSearch(catalog, Options(), "zh")
        val before = requireNotNull(search.snapshots.value)
        assertEquals(listOf("red sky"), search.directAliases(Site.R34, "日"))
        catalog.commit(mapOf(tag to row.copy(builtIn = "星星")))
        assertTrue(search.directAliases(Site.R34, "日").isEmpty())
        assertFalse(search.suggestions(Site.R34, "星").isEmpty)
        catalog.commit(mapOf(tag to Entry(tag)))
        assertTrue(search.suggestions(Site.R34, "星").isEmpty)
        assertTrue(TranslationQuery("日", ZH, before.searchRows).matches(Site.R34, "tag", "Red Sky"))
        catalog.load(mapOf(tag to row))
        assertEquals(listOf("red sky"), search.directAliases(Site.R34, "日"))
    }
}
