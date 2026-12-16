package com.hanestl.flule34.translate

import com.hanestl.flule34.Site
import com.hanestl.flule34.feed.debouncedSuggestions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalSearchTest {
    private fun catalog(): CatalogIndex {
        val entries = listOf(ZH, "en", "ja", "ko").flatMapIndexed { index, language ->
            val id = (index + 1).toString()
            listOf(
                Entry(Term(RULE, language, "tag", "sky"), user = Layer("Sky $language", "Sky")),
                Entry(Term(RULE, language, "title", id), user = Layer("Sky $language", "Original", slug = "sky")),
            )
        }
        return CatalogIndex().apply { load(entries.associateBy { it.term }) }
    }

    @Test fun suggestionsAndSubmittedTitlesFollowCardLanguage() = runTest {
        val catalog = catalog()
        for ((locale, expected) in mapOf("zh" to ZH, "ja" to "ja", "en" to "en", "ko" to "ko", "fr" to ZH)) {
            val search = LocalSearch(catalog, Options(), locale)
            val result = search.suggestions(Site.R34, "Sky")
            assertEquals("Sky $expected", result.tags.single().translation)
            assertEquals("Sky $expected", result.titles.single().translation)
            assertEquals(result.titles.single().video, search.matchingTitles("Sky").single())
        }
    }

    @Test fun explicitTargetOverridesInterfaceForBothSearchPaths() = runTest {
        val search = LocalSearch(catalog(), Options(target = "ko"), "ja")
        val result = search.suggestions(Site.R34, "Sky")
        assertEquals("Sky ko", result.tags.single().translation)
        assertEquals("Sky ko", result.titles.single().translation)
        assertEquals("4", search.matchingTitles("Sky").single().id)
    }

    @Test fun rapidTypingOnlyScansForTheLastDraft() = runTest {
        val calls = mutableListOf<String>()
        fun request(text: String) = launch {
            debouncedSuggestions(text) { calls.add(it); LocalSuggestions() }
        }
        val first = request("S")
        delay(100)
        first.cancel()
        request("Sky").join()
        assertEquals(listOf("Sky"), calls)
    }

    @Test fun cancelledScansStopBeforeTraversingTheWholeCatalog() {
        fun checkScan(scan: (Collection<Entry>, Job) -> Unit) {
            val job = Job()
            val entries = object : AbstractList<Entry>() {
                override val size = 100
                override fun get(index: Int): Entry {
                    check(index == 0) { "Scan continued after cancellation" }
                    job.cancel()
                    return Entry(Term(RULE, ZH, "tag", "sky"))
                }
            }
            assertThrows(CancellationException::class.java) { scan(entries, job) }
        }
        checkScan { entries, job -> tagSuggestions(entries, Site.R34, ZH, "Sky", job) }
        checkScan { entries, job -> titleSuggestions(entries, Site.R34, ZH, "Sky", job) }
    }
}
