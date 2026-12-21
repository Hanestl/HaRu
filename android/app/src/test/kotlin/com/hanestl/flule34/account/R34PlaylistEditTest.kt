package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class R34PlaylistEditTest {
    private val path = "/edit-playlist/42/"
    private val original = PlaylistForm("Original", "Details", false)
    private fun fields(form: PlaylistForm) = PlaylistEditParser.fields(Site.R34, form, creating = false)
    private fun page(form: PlaylistForm, id: String = "42") = Jsoup.parse("""
        <form action="/edit-playlist/$id/">
            <input name=playlist_id value="$id">
            <input name=title value="${form.title}">
            <textarea name=description>${form.description}</textarea>
            <input type=hidden name=is_private value="${if (form.privateList) 1 else 0}">
        </form>
    """)

    @Test fun ambiguousEditConfirmsEachChangeWithOneRead() = runTest {
        val saved = listOf(original.copy(title = "Renamed"), original.copy(description = "  Changed  "),
            original.copy(description = ""), original.copy(privateList = true), original.copy(privateList = false))
        for (form in saved) {
            var reads = 0
            confirmWrite(writeResult(WriteKind.STANDARD, 200, "<html>Playlists</html>")) {
                matchesR34Edit(path, fields(form)) { reads++; page(form) }
            }
            assertEquals(1, reads)
        }
    }

    @Test fun wrongPlaylistIncompleteFormOrAnyDifferentFieldFailsConfirmation() = runTest {
        for (doc in listOf(page(original, "93"), Jsoup.parse("<html></html>"),
            page(original.copy(title = "Other")), page(original.copy(description = "")),
            page(original.copy(privateList = true)))) {
            val failure = runCatching {
                confirmWrite(WriteResult.UNKNOWN) { matchesR34Edit(path, fields(original)) { doc } }
            }.exceptionOrNull()
            assertTrue(failure is AccountError)
        }
    }

    @Test fun onlyAnAmbiguousEditOfAnExactPlaylistPathCanReadBack() = runTest {
        val data = fields(original)
        for (other in listOf("/my/playlists/42/", "/edit-playlist/abc/", "${path}other/")) {
            assertFalse(matchesR34Edit(other, data) { error("Not an edit path") })
        }
        assertFalse(matchesR34Edit(path, data + ("action" to "add_new_complete")) { error("Not an edit") })
        var reads = 0
        suspend fun confirm(body: String) = confirmWrite(writeResult(WriteKind.STANDARD, 200, body)) {
            matchesR34Edit(path, data) { reads++; page(original) }
        }
        confirm("<success/>")
        assertTrue(runCatching { confirm("<error>Denied</error>") }.exceptionOrNull() is AccountError)
        assertEquals(0, reads)
    }

    @Test fun readFailureOrCancellationPropagatesWithoutRetry() = runTest {
        for (failure in listOf(IOException("Read failed"), CancellationException("Cancelled"))) {
            var reads = 0
            val error = runCatching {
                confirmWrite(WriteResult.UNKNOWN) {
                    matchesR34Edit(path, fields(original)) { reads++; throw failure }
                }
            }.exceptionOrNull()
            assertSame(failure, error)
            assertEquals(1, reads)
        }
    }
}
