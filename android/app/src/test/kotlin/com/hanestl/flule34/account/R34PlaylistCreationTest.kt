package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class R34PlaylistCreationTest {
    private val saved = PlaylistForm("Same", "Details", true)
    private val fields = PlaylistEditParser.fields(Site.R34, PlaylistForm(" Same ", " Details ", true), true)
    private val old = "<div class=item><a href=/my/playlists/42/>Same</a></div>"
    private fun directory(html: String, owner: String = "7", attrs: String = "") =
        "<script>var account={userId:$owner}</script><div id=list_playlists_my_created_playlists_items $attrs>$html</div>"

    @Test fun unknownResponseVerifiesOnlyTheNewIdEvenWithAnIdenticalOldPlaylist() = runTest {
        val before = r34PlaylistIds(directory(old), "7")
        val after = r34PlaylistIds(directory(old.replace("42", "93") + old), "7")
        val reads = mutableListOf<String>()
        confirmWrite(writeResult(WriteKind.STANDARD, 200, "<html></html>")) {
            matchesR34Creation(before, after, fields) { reads.add(it); saved }
        }
        assertEquals(listOf("93"), reads)
    }

    @Test fun firstPlaylistCanBeVerifiedButExplicitFailureNeverUsesReadback() = runTest {
        val before = r34PlaylistIds(directory("", attrs = "data-total=0"), "7")
        val after = r34PlaylistIds(directory(old), "7")
        assertTrue(matchesR34Creation(before, after, fields) { saved })
        val failure = runCatching {
            confirmWrite(writeResult(WriteKind.STANDARD, 200, "<error>Denied</error>")) {
                error("A rejected write must not be verified")
            }
        }.exceptionOrNull()
        assertTrue(failure is AccountError)
    }

    @Test fun requiresOneAdditionalIdAndTheCompleteSubmittedForm() = runTest {
        for (ids in listOf(setOf("42"), setOf("93"), setOf("93", "94"), setOf("42", "93", "94"))) {
            assertFalse(matchesR34Creation(setOf("42"), ids, fields) { error("No candidate") })
        }
        for (form in listOf(null, saved.copy(privateList = false), saved.copy(description = ""), saved.copy(title = "Other"))) {
            assertFalse(matchesR34Creation(setOf("42"), setOf("42", "93"), fields) { form })
        }
    }

    @Test fun missingPartialOrOtherUsersDirectoryCannotProveAnIdWasAbsent() {
        for (body in listOf("", directory(""), directory(old, "8"), directory(old) + directory(old),
            directory(old, attrs = "data-total=2"), directory(old + "<div class=item>broken</div>"))) {
            assertTrue(runCatching { r34PlaylistIds(body, "7") }.exceptionOrNull() is AccountError)
        }
        assertTrue(r34PlaylistIds(directory("<div class=no-data>Empty</div>"), "7").isEmpty())
    }
}
