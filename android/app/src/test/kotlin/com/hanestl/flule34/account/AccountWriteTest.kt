package com.hanestl.flule34.account

import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AccountWriteTest {
    @Test fun knownRepliesAndErrorsTakePrecedenceOverSuccessMarkers() {
        val kind = WriteKind.STANDARD
        for (body in listOf("""{"success":true}""", """{"status":"success","errors":[]}""",
            "<response status='success'/>", "<div class=alert-success>Saved</div>", "ok")) {
            assertEquals(body, WriteResult.CONFIRMED, writeResult(kind, 200, body))
        }
        for (body in listOf("""{"status":"success","errors":{"title":["invalid"]}}""",
            """{"success":true,"error":"rejected"}""", """{"success":false}""",
            "<div class=generic-error></div><p class=field-error>Invalid</p><success/>", "<error code=12/>")) {
            assertEquals(body, WriteResult.REJECTED, writeResult(kind, 200, body))
        }
        assertEquals(WriteResult.REJECTED, writeResult(kind, 500, "success"))
        assertEquals(WriteResult.UNKNOWN, writeResult(kind, 202, ""))
        assertEquals(WriteResult.CONFIRMED, writeResult(kind, 204, ""))
    }

    @Test fun playlistProtocolRequiresExplicitJsonStatusEvenForEmptySuccessResponses() {
        val kind = WriteKind.PLAYLIST_JSON
        assertEquals(WriteResult.CONFIRMED, writeResult(kind, 200, """{"status":"success"}"""))
        for (body in listOf("<success/>", """{"success":true}""", """{"status":"success"}junk""", "")) {
            assertEquals(WriteResult.UNKNOWN, writeResult(kind, 200, body))
        }
        assertEquals(WriteResult.UNKNOWN, writeResult(kind, 204, ""))
    }

    @Test fun moderationEvidenceIsOnlyValidForRuleComments() {
        val message = "<p>Your comment is awaiting moderation.</p>"
        assertEquals(WriteResult.CONFIRMED, writeResult(WriteKind.MODERATION, 200, message))
        assertEquals(WriteResult.UNKNOWN, writeResult(WriteKind.COMMENT, 200, message))
        assertEquals(WriteResult.UNKNOWN, writeResult(WriteKind.MODERATION, 200, "Comment failed moderation"))
        assertEquals(WriteResult.CONFIRMED, writeResult(WriteKind.LOGIN, 200, "<script>var a={userId:7}</script>"))
    }

    @Test fun ambiguousOrRejectedCommentKeepsDraftAndNeverReplaysTheMutation() = runTest {
        for (body in listOf("", "{}", "<p>Unknown page</p>", "{broken", "<error>Unavailable</error>")) {
            val tasks = Tasks(this)
            var calls = 0
            var draft = "draft"
            tasks.launchTask {
                calls++
                confirmWrite(writeResult(WriteKind.COMMENT, 200, body)) { false }
                draft = ""
            }
            testScheduler.advanceUntilIdle()
            assertEquals("draft", draft)
            assertNotEquals(0, tasks.error)
            assertFalse(tasks.canRetryRead)
            tasks.retryOr { }
            testScheduler.advanceUntilIdle()
            assertEquals(1, calls)
        }
    }

    @Test fun ambiguousWriteCanOnlyBeConfirmedByAnIndependentRead() = runTest {
        var reads = 0
        confirmWrite(WriteResult.UNKNOWN) { reads++; true }
        confirmWrite(WriteResult.CONFIRMED) { reads++; false }
        assertTrue(runCatching { confirmWrite(WriteResult.REJECTED) { reads++; true } }.isFailure)
        assertEquals(1, reads)
    }

    @Test fun ratingPreflightAndVerificationRequireTheRequestedStatus() {
        for (positive in listOf(true, false)) {
            val key = if (positive) "like-status" else "unlike-status"
            val other = if (positive) "unlike-status" else "like-status"
            for (enable in listOf(true, false)) {
                val fields = mapOf("like-is-positive" to (if (positive) "1" else "0"),
                    key to (if (enable) "" else "1"))
                for (html in listOf("", "<input name=$other value=0>", "<input name=$key>",
                    "<input name=$key value=unknown>", "<div id=$key value=0></div>")) {
                    val doc = Jsoup.parse(html)
                    val failure = runCatching { doc.needsHanimeRatingChange(positive, enable) }.exceptionOrNull()
                    assertTrue(html, failure is AccountError)
                    assertFalse(html, doc.matchesHanimeWrite("/like", fields))
                }
                for (value in listOf("", "0", "false", "1", "true")) {
                    val current = value == "1" || value == "true"
                    val doc = Jsoup.parse("<input id=$key value='$value'>")
                    assertEquals(current != enable, doc.needsHanimeRatingChange(positive, enable))
                    assertEquals(current == enable, doc.matchesHanimeWrite("/like", fields))
                }
            }
        }
    }

    @Test fun removalsRequireTheTargetedControlNotJustAnUncheckedDefault() {
        val empty = Jsoup.parse("<p>unavailable</p>")
        val save = mapOf("input_id" to "7", "is_checked" to "false")
        assertFalse(empty.matchesHanimeWrite("/save", save))
        assertTrue(Jsoup.parse("<div class=playlist-checkbox-wrapper><input id=7></div>").matchesHanimeWrite("/save", save))
        val like = mapOf("like-status" to "1", "like-is-positive" to "1")
        assertFalse(empty.matchesHanimeWrite("/like", like))
        assertTrue(Jsoup.parse("<input name=like-status value=0>").matchesHanimeWrite("/like", like))
        val follow = mapOf("subscribe-artist-id" to "4", "subscribe-status" to "1")
        val html = "<input name=subscribe-artist-id value=4><input name=subscribe-status value=0>"
        assertTrue(Jsoup.parse(html).matchesHanimeWrite("/subscribe", follow))
        assertFalse(Jsoup.parse(html.replace("value=4", "value=5")).matchesHanimeWrite("/subscribe", follow))
    }
}
