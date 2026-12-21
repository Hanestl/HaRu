package com.hanestl.flule34.account

import com.hanestl.flule34.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AccountParserTest {
    private val r = Site.R34
    private val h = Site.HANIME
    private fun parse(html: String) = Jsoup.parse(html, h.base)

    @Test fun parallelThreadsCanCollapseAndReopenWithoutRepeatingReads() = kotlinx.coroutines.test.runTest {
        val threads = ReplyThreads()
        val calls = mutableListOf<String?>()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val fetch: suspend (String?) -> List<Comment> = { id ->
            calls.add(id)
            if (id == "1") gate.await()
            listOf(Comment("child-$id", "Guest", "Reply", "", ""))
        }
        threads.toggle("1", this, fetch)
        threads.toggle("2", this, fetch)
        testScheduler.runCurrent()
        assertTrue(threads.request("1")!!.busy)
        assertEquals("child-2", threads.visible("2")!!.single().id)
        threads.toggle("1", this, fetch)
        assertNull(threads.request("1"))
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertNull(threads.visible("1"))
        threads.toggle("1", this, fetch)
        assertEquals("child-1", threads.visible("1")!!.single().id)
        assertEquals(listOf("1", "2"), calls)
    }

    @Test fun retiredReplyReadCannotOverwriteReloadedThread() = kotlinx.coroutines.test.runTest {
        val threads = ReplyThreads()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        threads.toggle("1", this) { gate.await(); emptyList() }
        testScheduler.runCurrent()
        threads.retain(emptyList())
        val latest = listOf(Comment("new", "Guest", "Reply", "", ""))
        threads.toggle("1", this) { latest }
        testScheduler.runCurrent()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertSame(latest, threads.visible("1"))
    }

    @Test fun failedReplyRetryDoesNotRefetchOtherThreads() = kotlinx.coroutines.test.runTest {
        val threads = ReplyThreads()
        val calls = mutableListOf<String?>()
        val fetch: suspend (String?) -> List<Comment> = { id ->
            calls.add(id)
            if (calls.size == 1) throw java.io.IOException("Offline")
            emptyList()
        }
        threads.toggle("1", this, fetch)
        threads.toggle("2", this, fetch)
        testScheduler.advanceUntilIdle()
        val failed = requireNotNull(threads.request("1"))
        assertTrue(failed.error != 0)
        assertNotNull(threads.visible("2"))
        failed.retryOr { error("Missing thread retry") }
        testScheduler.advanceUntilIdle()
        assertNull(threads.request("1"))
        assertNotNull(threads.visible("1"))
        assertEquals(listOf("1", "2", "1"), calls)
    }

    @Test fun failedPostWriteReadKeepsCachedRepliesAndRetriesOnlyTheRoot() = kotlinx.coroutines.test.runTest {
        val threads = ReplyThreads()
        val root = Comment("root", "A", "Root", "", "", replies = 1)
        val child = root.copy(id = "child", replies = 0)
        val updated = listOf(child, child.copy(id = "new"))
        threads.refresh(root.id) { listOf(child) }
        threads.toggleCached(root.id)
        val requests = mutableListOf<String?>()
        val reply = CommentReply(child, root.id)
        val rows = reply.afterSend(listOf(root))
        threads.reload(reply.rootId, this) { id ->
            requests.add(id)
            if (requests.size == 1) throw java.io.IOException("Offline")
            updated
        }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(child), threads.visible(root.id))
        val failed = requireNotNull(threads.request(root.id))
        assertTrue(failed.canRetryRead)
        threads.toggleCached(root.id)
        threads.toggleCached(root.id)
        requireNotNull(threads.request(root.id)).retryOr { error("Unexpected parent refresh") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(root.id, root.id), requests)
        assertSame(updated, threads.visible(root.id))
        assertNull(threads.request(root.id))
        assertEquals(2, rows.single().replies)
    }

    @Test fun collapsingReusesCachedRepliesAndPrunesRemovedThreads() = kotlinx.coroutines.test.runTest {
        val root = Comment("1", "First", "Root", "", "")
        val threads = ReplyThreads()
        val children = listOf(root.copy(id = "2"))
        assertFalse(threads.toggleCached(root.id))
        threads.refresh(root.id) { children }
        threads.refresh("3") { emptyList() }
        assertTrue(threads.toggleCached(root.id))
        assertNull(threads.visible(root.id))
        threads.retain(listOf(root))
        assertNull(threads.visible(root.id))
        assertFalse(threads.toggleCached("3"))
        assertTrue(threads.toggleCached(root.id))
        assertSame(children, threads.visible(root.id))
        threads.retain(emptyList())
        assertFalse(threads.toggleCached(root.id))
    }

    @Test fun emptyReplyCacheAndForcedRefreshHaveDistinctVisibility() = kotlinx.coroutines.test.runTest {
        val threads = ReplyThreads()
        threads.refresh("1") { emptyList() }
        assertTrue(threads.toggleCached("1"))
        assertNull(threads.visible("1"))
        assertTrue(threads.toggleCached("1"))
        assertEquals(emptyList<Comment>(), threads.visible("1"))
        threads.toggleCached("1")
        val updated = listOf(Comment("2", "Guest", "Reply", "", ""))
        threads.refresh("1") { updated }
        assertSame(updated, threads.visible("1"))
    }

    private fun saveDraft(draft: DiscussionDraft): Any = with(discussionDraftSaver) {
        val scope = object : androidx.compose.runtime.saveable.SaverScope {
            override fun canBeSaved(value: Any) = value is String
        }
        requireNotNull(scope.save(draft))
    }

    @Test fun restoredNestedReplyKeepsIdsWithoutCopyingCommentContent() {
        val root = Comment("7", "Guest", "Parent", "", "")
        val child = Comment("8", root.author, "Original body", "Today", "avatar.png", type = "reply")
        val draft = DiscussionDraft("Offline draft", CommentReply(child, root.id))
        val saved = saveDraft(draft)
        assertEquals(listOf(draft.text, root.id, child.id, child.author), saved)
        val restored = requireNotNull(discussionDraftSaver.restore(saved))
        val reply = requireNotNull(restored.reply)
        assertEquals(draft.text, restored.text)
        assertEquals(child.id, reply.target.id)
        assertEquals(child.author, reply.target.author)
        assertEquals(root.id, reply.rootId)
        assertEquals(listOf(1, 0), reply.afterSend(listOf(root, child)).map { it.replies })
    }

    @Test fun cancelledReplyRestoresOnlyTextAndIncompleteTargetsAreRejected() {
        val target = Comment("7", "Guest", "Root", "", "")
        val draft = DiscussionDraft("Draft", CommentReply(target))
        val restored = requireNotNull(discussionDraftSaver.restore(saveDraft(draft)))
        assertEquals(target.id, restored.reply?.rootId)
        val cancelled = saveDraft(restored.copy(reply = null))
        assertEquals(listOf(draft.text), cancelled)
        assertEquals(DiscussionDraft(draft.text), discussionDraftSaver.restore(cancelled))
        assertNull(discussionDraftSaver.restore(listOf(draft.text, target.id)))
        assertNull(discussionDraftSaver.restore(listOf(draft.text, target.id, target.id)))
    }

    @Test fun nestedReplyTargetsChildAndRefreshesOnlyItsRoot() = kotlinx.coroutines.test.runTest {
        val root = Comment("1", "First", "Root", "", "")
        val child = Comment("2", "Second", "Child", "", "", type = "reply")
        val other = listOf(child.copy(id = "4"))
        val threads = ReplyThreads()
        threads.refresh(root.id) { listOf(child) }
        threads.refresh("3") { other }
        val reply = CommentReply(child, root.id)
        assertSame(child, reply.target)
        assertEquals("Second", reply.target.author)
        val calls = mutableListOf<String?>()
        reply.refresh(threads) { id ->
            calls.add(id)
            listOf(child, child.copy(id = "5"))
        }
        assertEquals(listOf("1"), calls)
        assertEquals(listOf("2", "5"), threads.visible("1")?.map { it.id })
        assertFalse(threads.toggleCached(child.id))
        assertSame(other, threads.visible("3"))
    }

    @Test fun successfulReplyKeepsFirstThreadReopenableEvenWhenRefreshFails() = kotlinx.coroutines.test.runTest {
        val root = Comment("1", "First", "Root", "", "")
        val other = root.copy(id = "3", replies = 4)
        val reply = CommentReply(root)
        val updated = reply.afterSend(listOf(root, other))
        val threads = ReplyThreads()
        val failed = runCatching { reply.refresh(threads) { throw java.io.IOException("Offline") } }
        assertTrue(failed.isFailure)
        assertFalse(threads.toggleCached(root.id))
        assertEquals(1, updated.first().replies)
        assertSame(other, updated.last())
        val child = root.copy(id = "2", type = "reply")
        val nested = CommentReply(child, root.id).afterSend(updated)
        assertEquals(2, nested.first().replies)
        assertSame(other, nested.last())
    }

    @Test fun firstReplyUsesRootAndFailedRefreshPreservesExistingThread() = kotlinx.coroutines.test.runTest {
        val root = Comment("1", "First", "Root", "", "")
        val reply = CommentReply(root)
        val threads = ReplyThreads()
        val first = listOf(root.copy(id = "2"))
        reply.refresh(threads) { id -> assertEquals(root.id, id); first }
        assertSame(root, reply.target)
        val failure = runCatching { reply.refresh(threads) { throw java.io.IOException("Offline") } }
        assertTrue(failure.exceptionOrNull() is java.io.IOException)
        assertSame(first, threads.visible(root.id))
    }

    @Test fun hanimeLoginChecksOfficialLandingPagesButNotTheFormOrVerification() {
        assertTrue(shouldCheckWebLogin(h, true, h.base + "/"))
        assertTrue(shouldCheckWebLogin(h, true, h.base + "/user/42?tab=profile"))
        assertFalse(shouldCheckWebLogin(h, false, h.base + "/user/42"))
        for (path in listOf("/login?next=/", "/login/", "/register", "/logout", "/password/reset")) {
            assertFalse(shouldCheckWebLogin(h, true, h.base + path))
        }
        assertTrue(shouldCheckWebLogin(r, true, r.base + "/"))
        assertFalse(shouldCheckWebLogin(r, true, r.base + "/members/42/"))
    }

    @Test fun webLoginChecksOnlyTheSameSecureOrigin() {
        val host = java.net.URI(h.base).host
        for (url in listOf("https://accounts.google.com/", "https://$host.example.org/",
            "http://$host/", "https://$host:8443/", r.base + "/", "about:blank", "invalid")) {
            assertFalse(shouldCheckWebLogin(h, true, url))
        }
    }

    @Test fun onlyHanimeOfficialLoginFormCanStartMarkerChecks() {
        val checks = WebLoginChecks()
        val url = h.base + "/login/?next=/"
        checks.offer(h, true, url)
        assertEquals(url, checks.form?.url)
        assertNull(checks.takeIfIdle(false))
        checks.offer(h, false, url)
        assertNull(checks.form)
        checks.offer(r, true, r.base + "/login/")
        assertNull(checks.form)
        val host = java.net.URI(h.base).host
        for (other in listOf("https://$host.example.org/login", "http://$host/login",
            "https://$host:8443/login", "https://accounts.google.com/login", h.base + "/password/reset",
            h.base + "/register", h.base + "/logout", "about:blank")) {
            checks.offer(h, true, other)
            assertNull(checks.form)
            assertNull(checks.takeIfIdle(false))
        }
    }

    @Test fun sameDocumentLoginMarkerQueuesOneProfileCheckOnly() {
        val checks = WebLoginChecks()
        val url = h.base + "/login"
        checks.offer(h, true, url)
        val form = requireNotNull(checks.form)
        for (value in listOf(null, "null", "false", "1", "\"true\"")) {
            checks.onMarker(form, url, value)
            assertNull(checks.takeIfIdle(false))
        }
        checks.onMarker(form, url, "true")
        assertNull(checks.form)
        assertNull(checks.takeIfIdle(true))
        assertSame(form, checks.takeIfIdle(false))
        assertTrue(checks.isCurrent(form, url))
        checks.offer(h, true, url)
        checks.onMarker(form, url, "true")
        assertNull(checks.takeIfIdle(false))
        assertNull(checks.form)
    }

    @Test fun formUrlChangeRestartsMarkerCheckWithoutAcceptingTheOldResult() {
        val checks = WebLoginChecks()
        val original = h.base + "/login"
        checks.offer(h, true, original)
        val before = requireNotNull(checks.form)
        assertFalse(checks.canInspectForm(before, null))
        assertTrue(checks.canInspectForm(before, original))
        val changed = original + "?next=/user#step2"
        assertFalse(checks.canInspectForm(before, changed))
        val after = requireNotNull(checks.form)
        assertNotSame(before, after)
        checks.onMarker(before, original, "true")
        assertNull(checks.takeIfIdle(false))
        assertTrue(checks.canInspectForm(after, changed))
        checks.onMarker(after, changed, "true")
        assertSame(after, checks.takeIfIdle(false))
    }

    @Test fun sameDocumentLandingQueuesOneCheckEvenWhenUrlChangesDuringScript() {
        val checks = WebLoginChecks()
        val landing = h.base + "/user/42"
        checks.offer(h, true, h.base + "/login")
        val before = requireNotNull(checks.form)
        checks.onMarker(before, landing, "false")
        assertNull(checks.form)
        assertNull(checks.takeIfIdle(true))
        val pending = requireNotNull(checks.takeIfIdle(false))
        assertTrue(checks.isCurrent(pending, landing))
        checks.offer(h, true, landing)
        assertNull(checks.takeIfIdle(false))
    }

    @Test fun externalOrExcludedHistoryChangesStopPollingAndCannotReviveOldForm() {
        val checks = WebLoginChecks()
        val login = h.base + "/login"
        for (url in listOf("https://accounts.google.com/", r.base + "/", h.base + "/logout",
            h.base + "/password/reset", "about:blank")) {
            checks.offer(h, true, login)
            val form = requireNotNull(checks.form)
            assertFalse(checks.canInspectForm(form, url))
            assertNull(checks.form)
            assertFalse(checks.canInspectForm(form, login))
            assertNull(checks.takeIfIdle(false))
        }
        checks.offer(h, true, login)
        val closed = requireNotNull(checks.form)
        checks.reset()
        assertFalse(checks.canInspectForm(closed, h.base + "/"))
        assertNull(checks.takeIfIdle(false))
    }

    @Test fun markerCannotSurviveCloseReloadOrRedirect() {
        val checks = WebLoginChecks()
        val url = h.base + "/login"
        checks.offer(h, true, url)
        val old = requireNotNull(checks.form)
        checks.reset()
        checks.onMarker(old, url, "true")
        assertNull(checks.takeIfIdle(false))
        checks.offer(h, true, url)
        val fresh = requireNotNull(checks.form)
        checks.onMarker(old, url, "true")
        checks.onMarker(fresh, "https://accounts.google.com/", "true")
        assertNull(checks.takeIfIdle(false))
        checks.offer(h, true, h.base + "/")
        checks.onMarker(fresh, url, "true")
        assertEquals(h.base + "/", checks.takeIfIdle(false)?.url)
    }

    @Test fun webLoginChecksOnlyTheLastRedirectAfterAnInFlightCheck() {
        val checks = WebLoginChecks()
        val initial = h.base + "/"
        val last = h.base + "/user/42"
        checks.offer(h, true, initial)
        val first = requireNotNull(checks.takeIfIdle(false))
        checks.reset()
        checks.offer(h, true, h.base + "/browse")
        assertNull(checks.takeIfIdle(true))
        checks.reset()
        checks.offer(h, true, last)
        assertNull(checks.takeIfIdle(true))
        assertFalse(checks.isCurrent(first, initial))
        val next = requireNotNull(checks.takeIfIdle(false))
        assertTrue(checks.isCurrent(next, last))
        assertFalse(checks.isCurrent(next, initial))
        checks.offer(h, true, last)
        assertNull(checks.takeIfIdle(false))
    }

    @Test fun webLoginReloadingSameAddressInvalidatesTheOldResult() {
        val checks = WebLoginChecks()
        val url = h.base + "/"
        checks.offer(h, true, url)
        val first = requireNotNull(checks.takeIfIdle(false))
        checks.reset()
        checks.offer(h, true, url)
        val second = requireNotNull(checks.takeIfIdle(false))
        assertFalse(checks.isCurrent(first, url))
        assertTrue(checks.isCurrent(second, url))
        checks.reset()
        assertFalse(checks.isCurrent(second, url))
    }

    @Test fun webLoginDiscardPendingOnCloseOrLeavingOfficialSite() {
        val checks = WebLoginChecks()
        checks.offer(h, true, h.base + "/")
        checks.reset()
        assertNull(checks.takeIfIdle(false))
        checks.offer(h, true, h.base + "/")
        checks.offer(h, true, "https://accounts.google.com/")
        assertNull(checks.takeIfIdle(false))
        checks.offer(h, false, h.base + "/")
        assertNull(checks.takeIfIdle(false))
    }

    @Test fun olderProfileCannotReplaceNewerDetailsOrSubscriberCount() {
        val slot = ProfileSlot("42")
        val card = slot.beginRead()
        val details = slot.beginRead()
        val latest = Profile("42", "New", avatar = "new.png", subscriberCount = 8L)
        slot.update(latest, details)
        slot.update(Profile("42", "Old", avatar = "old.png"), card)
        slot.updateSubscriberCount("42", 2L, card)
        assertEquals(latest, slot.member)
        slot.updateSubscriberCount("42", 0L, details)
        assertEquals(latest.copy(subscriberCount = 0L), slot.member)
    }

    @Test fun newerPublicCountSurvivesLateDetailsAndOlderStatistics() {
        val slot = ProfileSlot("42")
        val older = slot.beginRead()
        val newer = slot.beginRead()
        slot.update(Profile("42", "42"), newer)
        slot.updateSubscriberCount("42", 0L, newer)
        val detailed = Profile("42", "Demo", avatar = "avatar.png", subscriberCount = 7L)
        slot.update(detailed, older)
        slot.updateSubscriberCount("42", 8L, older)
        assertEquals(detailed.copy(subscriberCount = 0L), slot.member)
        slot.updateSubscriberCount("42", 10L, newer)
        assertEquals(detailed.copy(subscriberCount = 10L), slot.member)
    }

    @Test fun unsuccessfulNewerReadDoesNotInvalidateUsefulInFlightProfile() {
        val slot = ProfileSlot("42")
        val card = slot.beginRead()
        slot.update(null, slot.beginRead())
        slot.update(Profile("73", "Other"), slot.beginRead())
        slot.update(Profile("42", "42"), slot.beginRead())
        val complete = Profile("42", "Offline", avatar = "avatar.png")
        slot.update(complete, card)
        assertEquals(complete, slot.member)
    }

    @Test fun profilePlaceholderDoesNotSuppressFirstLoadFeedback() {
        val slot = ProfileSlot("42")
        assertFalse(slot.hasCachedDetails())
        slot.update(Profile("42", "42"))
        assertFalse(slot.hasCachedDetails())
        slot.update(Profile("99", "Other"))
        assertFalse(slot.hasCachedDetails())
        slot.update(Profile("42", "Demo"))
        assertTrue(slot.hasCachedDetails())
        slot.update(Profile("42", "42"))
        assertEquals("Demo", slot.member?.name)
    }

    @Test fun countOnlyRefreshDoesNotReplaceDetailsOrSuppressFirstLoad() {
        val slot = ProfileSlot("42")
        val first = slot.beginRead()
        val counter = slot.beginRead()
        slot.update(Profile("42", "42", subscriberCount = 0L), counter)
        assertFalse(slot.hasCachedDetails())
        val full = Profile("42", "Sample", avatar = "avatar.png", verified = true)
        slot.update(full.copy(subscriberCount = 15L), first)
        assertEquals(full.copy(subscriberCount = 0L), slot.member)
        assertTrue(slot.hasCachedDetails())
        slot.update(Profile("42", "42", subscriberCount = 3L))
        slot.update(Profile("42", "42", subscriberCount = 8L), counter)
        assertEquals(full.copy(subscriberCount = 3L), slot.member)
    }

    @Test fun subscriberCountPreservesCachedProfileAfterIdOnlyRefresh() {
        val slot = ProfileSlot("73")
        val known = Profile("73", "Sample", avatar = "avatar.png", verified = true, subscriberCount = 12L)
        slot.update(known)
        slot.update(Profile("73", "73"))
        slot.updateSubscriberCount("73", 0L)
        assertEquals(known.copy(subscriberCount = 0L), slot.member)
    }

    @Test fun lateSubscriberCountUpdatesOnlyTheCurrentIdentity() {
        val slot = ProfileSlot("73")
        slot.updateSubscriberCount("73", 1L)
        assertNull(slot.member)
        slot.update(Profile("73", "Earlier"))
        val latest = Profile("73", "Updated", avatar = "new.png")
        slot.update(latest)
        slot.updateSubscriberCount("99", 20L)
        assertEquals(latest, slot.member)
        slot.updateSubscriberCount("73", 21L)
        assertEquals(latest.copy(subscriberCount = 21L), slot.member)
    }

    @Test fun passwordChangeChecksLengthBeforeConfirmation() {
        assertEquals(R.string.hub_password_short, passwordChangeError(0, true))
        assertEquals(R.string.hub_password_short, passwordChangeError(7, false))
        assertEquals(R.string.hub_password_mismatch, passwordChangeError(8, false))
        assertEquals(0, passwordChangeError(8, true))
        assertEquals(0, passwordChangeError(64, true))
    }

    @Test fun avatarReadRejectsEmptyAndOversizedStreamsWithoutTruncation() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(bytes, readAvatarBytes(bytes.inputStream(), 4))
        assertThrows(IllegalArgumentException::class.java) { readAvatarBytes(bytes.inputStream(), 3) }
        assertThrows(IllegalArgumentException::class.java) { readAvatarBytes(byteArrayOf().inputStream(), 4) }
    }

    @Test fun avatarMultipartUsesOnlySupportedFormatsAndGenericNames() {
        val fields = mapOf("_method" to "patch", "type" to "photo")
        val bytes = byteArrayOf(1, 2, 3)
        for ((mime, extension) in mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp")) {
            val body = avatarForm(fields, bytes, mime)
            assertEquals(3, body.parts.size)
            val image = body.parts.last()
            assertEquals(mime, image.body.contentType().toString())
            assertEquals(3L, image.body.contentLength())
            assertTrue(image.headers?.get("Content-Disposition")?.contains("avatar.$extension") == true)
        }
        assertThrows(IllegalArgumentException::class.java) { avatarForm(fields, bytes, "image/gif") }
    }

    @Test fun profileEditorRequiresOneMatchingFormAndSubmitsOnlyProfileFields() {
        fun form(id: String) = """<form action="/user/$id"><input name="name" value=" Alex ">
            <input name="email" value="demo@example.invalid"><input name="type" value="profile"></form>"""
        val edit = requireNotNull(AccountParser.profileEdit(parse(form("7")), "7"))
        assertEquals("Alex", edit.name)
        assertEquals("demo@example.invalid", edit.email)
        assertEquals(setOf("_method", "type", "name", "email"), edit.fields().keys)
        assertEquals("profile", edit.fields()["type"])
        assertNull(AccountParser.profileEdit(parse(form("8")), "7"))
        assertNull(AccountParser.profileEdit(parse(form("7") + form("7")), "7"))
        assertNull(AccountParser.profileEdit(parse("<form><input name=name></form>"), "7"))
        assertNull(AccountParser.profileEdit(parse("<a id=user-modal-trigger href=/user/8></a>" + form("7")), "7"))
    }

    @Test fun profileEditsRejectBlankFieldsAndLimitTheDisplayName() {
        assertFalse(ProfileEdit("  ", "demo@example.invalid").valid)
        assertFalse(ProfileEdit("Alex", "  ").valid)
        assertFalse(ProfileEdit("x".repeat(101), "demo@example.invalid").valid)
        assertTrue(ProfileEdit("x".repeat(100), "demo@example.invalid").valid)
        val fields = ProfileEdit(" Alex ", " demo@example.invalid ").fields()
        assertEquals("Alex", fields["name"])
        assertEquals("demo@example.invalid", fields["email"])
    }

    @Test fun hanimeSubscriberCountDistinguishesZeroFromMissingOrMalformedStats() {
        fun count(text: String) = AccountParser.hanimeSubscribers(parse("<p>$text</p>"))
        assertEquals(74192L, count("74,192 位订阅者 • 160 个视频"))
        assertEquals(0L, count("0 位訂閱者"))
        assertEquals(1234L, count("<b>1234</b> 位订阅者"))
        assertNull(count("160 个视频"))
        assertNull(count("3,21 位订阅者"))
        assertNull(count("9999999999999999999999 位订阅者"))
    }

    @Test fun signedInProfilesRequireAnActualIdentity() {
        val account = parse("""<a id="user-modal-trigger" href="/user/7"></a>
            <div id="user-modal-name">Alex</div><div id="user-modal-dp-wrapper"><img src="/avatar.png"></div>""")
        assertEquals(Profile("7", "Alex", "${h.base}/avatar.png"), AccountParser.profile(h, account))
        assertNull(AccountParser.profile(h, parse("<a href=/user/7>Other user</a>")))
        assertNull(AccountParser.profile(r, parse("<script>var config={userId:0}</script>")))
        assertEquals("19", AccountParser.profile(r, parse("""<script>config={"userId":"19"}</script>"""))?.id)
    }

    @Test fun repeatedCommentIdsBindOnlyToTheirOwnMessage() {
        fun row(id: Int) = """<a><img src="/$id.png"></a><div class="report-btn-wrapper">
            <div class="comment-index-text">Author $id&nbsp;<span>2d</span></div>
            <div class="comment-index-text">Message $id</div></div>
            <div id="comment-like-form-wrapper"><input name="foreign_id" value="$id">
            <input name="like-comment-status" value="1"><span>131</span>
            <div class="load-replies-btn" data-commentid="$id">8 則回覆</div></div>"""
        val rows = AccountParser.comments(h, parse(row(10) + row(11)))
        assertEquals(listOf("Author 10", "Author 11"), rows.map { it.author })
        assertEquals(listOf("10", "11"), rows.map { it.id })
        assertEquals("Message 11", rows.last().text)
        assertTrue(rows.last().liked)
        assertEquals(131, rows.last().likes)
        assertEquals(8, rows.first().replies)
    }

    @Test fun replyPairsKeepTheirOwnIdentifiers() {
        fun pair(id: Int) = """<div class="report-btn-wrapper"><div class="comment-index-text">User</div>
            <div class="comment-index-text">Reply</div><span data-reportable-id="$id"></span></div><div></div>"""
        val result = AccountParser.comments(h, parse("<div id=reply-start-1>${pair(2)}${pair(3)}</div>"))
        assertEquals(listOf("2", "3"), result.map { it.id })
        assertTrue(result.all { it.type == "reply" })
    }

    @Test fun r34CommentsAreScopedToVideoBlock() {
        val row = """<div class="item row" data-comment-id="5"><div class="comment-info">
            <div class="inner"><a>A</a></div><div class="coment-text">Text</div></div></div>"""
        val result = AccountParser.comments(r, parse("$row<div id=video_comments_video_comments_items>$row</div>"))
        assertEquals("Text", result.single().text)
        assertEquals("A", result.single().author)
    }

    @Test fun r34PlaylistContentPathWinsOverEditPath() {
        val doc = parse("""<div class="item" data-title="List"><a href="/playlists/45/example/"></a>
            <a href="/my/playlists/45/"></a></div>""")
        val item = AccountParser.playlists(r, doc).single()
        assertEquals("/playlists/45/example/", item.path)
        assertTrue(pagePath(r, "1", Shelf.PLAYLISTS, 2, item, "latest").contains("block_id=playlist_view_playlist_view"))
    }

    @Test fun hanimePlaylistReadsCodeAndSkipsCardsWithoutList() {
        val doc = parse("""<div class="user-tab-item-wrapper"><a href="/playlist?list=123"></a>
            <div class="title">List</div></div><div class="user-tab-item-wrapper"><a href="/search"></a></div>""")
        assertEquals("123", AccountParser.playlists(h, doc).single().id)
    }

    @Test fun onlyHiddenAddLinksAreSelectedOnR34() {
        val doc = parse("""<div class="video-info"><a class="button_fav delete"></a></div>
            <ul><li class="hidden"><a href="#add_to_playlist" data-fav-type="10" data-playlist-id="88"></a></li>
            <li><a href="#add_to_playlist" data-fav-type="10" data-playlist-id="77"></a></li></ul>""")
        val actions = AccountParser.actions(r, doc)
        assertTrue(actions.favorite)
        assertEquals(setOf("88"), actions.playlists)
    }

    @Test fun hanimeRatingAndSaveUseSeparateFields() {
        val doc = parse("""<div id="playlist-save-checkbox"><input checked></div>
            <input name="like-status" value="1"><input name="likes-count" value="1,240">
            <input name="subscribe-artist-id" value="7"><input name="subscribe-status" value="1">""")
        val actions = AccountParser.actions(h, doc)
        assertTrue(actions.favorite && actions.liked && actions.subscribed)
        assertFalse(actions.disliked)
        assertEquals(1240, actions.likes)
        assertEquals("7", actions.targets.single().id)
    }

    @Test fun eachShelfUsesItsOwnPaginationProtocol() {
        assertEquals("/my/history/", pagePath(r, "7", Shelf.HISTORY, 1, null, "latest"))
        assertTrue(pagePath(r, "7", Shelf.HISTORY, 2, null, "latest").endsWith("from_my_history_videos=2"))
        assertTrue(pagePath(r, "7", Shelf.UPDATES, 1, null, "latest").contains("list_videos_videos_from_my_subscriptions"))
        assertEquals("/user/7/histories?sort=oldest&page=3", pagePath(h, "7", Shelf.HISTORY, 3, null, "oldest"))
        assertEquals("/subscriptions?page=2", pagePath(h, "7", Shelf.UPDATES, 2, null, "latest"))
    }

    @Test fun detailMarksFindLaterPagesAndStopAfterTheLastTarget() = kotlinx.coroutines.runBlocking {
        val marks = CollectionMarks()
        val firstArtist = CollectionItem("1", "One", "/models/one/")
        val artist = CollectionItem("2", "Two", "/models/two/")
        val unrelated = CollectionItem("3", "Three", "/members/3/")
        val paths = setOf(firstArtist.path, artist.path)
        val calls = mutableListOf<Int>()
        marks.loadMissing(paths) { page ->
            calls.add(page)
            when (page) {
                1 -> listOf(firstArtist, unrelated)
                2 -> {
                    assertTrue(marks.subscribed(firstArtist.path))
                    listOf(artist)
                }
                else -> error("Unexpected page")
            }
        }
        assertEquals(listOf(1, 2), calls)
        assertTrue(marks.subscribed(artist.path))
        assertFalse(marks.subscribed(unrelated.path))
        marks.loadMissing(paths) { error("Already resolved") }
    }

    @Test fun detailMarksKeepPartialResultsAndRespectNewerDecisions() = kotlinx.coroutines.runBlocking {
        val marks = CollectionMarks()
        val first = CollectionItem("1", "One", "/models/one/")
        val second = CollectionItem("2", "Two", "/models/two/")
        val paths = setOf(first.path, second.path)
        val failure = runCatching {
            marks.loadMissing(paths) { page ->
                if (page == 1) listOf(first) else throw java.io.IOException("Offline")
            }
        }
        assertTrue(failure.exceptionOrNull() is java.io.IOException)
        assertTrue(marks.subscribed(first.path))
        marks.loadMissing(paths) {
            marks.confirm(second.path, false)
            listOf(second)
        }
        assertFalse(marks.subscribed(second.path))
    }

    @Test fun collectionMarksIgnoreLateSeedsAndFailedWrites() = kotlinx.coroutines.runBlocking {
        val marks = CollectionMarks()
        val row = CollectionItem("7", "Sample", "/models/sample/")
        marks.loadMissing(setOf(row.path)) { listOf(row) }
        assertTrue(marks.subscribed(row.path))
        marks.update(row.path, false) { assertEquals(row.path, marks.updating) }
        marks.loadMissing(setOf(row.path)) { error("Already confirmed") }
        assertFalse(marks.subscribed(row.path))
        val result = runCatching { marks.update(row.path, true) { throw java.io.IOException("Offline") } }
        assertTrue(result.isFailure)
        assertFalse(marks.subscribed(row.path))
        assertNull(marks.updating)
        marks.update(row.path, true) {}
        assertTrue(marks.subscribed(row.path))
        assertFalse(CollectionMarks().subscribed(row.path))
    }

    @Test fun collectionTargetRequiresMatchingIdentityAndPath() {
        val target = FollowTarget("model", "7", "Sample", "/models/sample/")
        val state = Actions(targets = listOf(target))
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Sample", target.path, "model")
        assertEquals(target, state.collectionTarget(item))
        val oldCategory = target.copy(type = "category", path = "/categories/sample/")
        assertNull(Actions(targets = listOf(oldCategory)).collectionTarget(item.copy(kind = "category", path = oldCategory.path)))
        assertNull(state.collectionTarget(item.copy(kind = "tag")))
        assertNull(state.collectionTarget(item.copy(id = "9")))
        assertNull(state.collectionTarget(item.copy(path = "/models/other/")))
    }

    @Test fun pickerChecksAllTargetsOnceAndStopsWhenAllAreKnown() = kotlinx.coroutines.runBlocking {
        val first = CollectionItem("1", "One", "/models/one/")
        val second = CollectionItem("2", "Two", "/models/two/")
        val paths = setOf(first.path, second.path)
        val calls = mutableListOf<Int>()
        val result = collectionStatuses(paths) { page ->
            calls.add(page)
            if (page == 1) listOf(first) else listOf(second)
        }
        assertEquals(listOf(1, 2), calls)
        assertEquals(paths.associateWith { true }, result)
    }

    @Test fun pickerDistinguishesRepeatedPagesFromAnEmptyFinalPage() = kotlinx.coroutines.runBlocking {
        val first = CollectionItem("1", "One", "/models/one/")
        val other = "/models/two/"
        val paths = setOf(first.path, other)
        val partial = collectionStatuses(paths) { listOf(first) }
        assertEquals(mapOf(first.path to true), partial)
        val complete = collectionStatuses(paths) { if (it == 1) listOf(first) else emptyList() }
        assertEquals(mapOf(first.path to true, other to false), complete)
    }

    @Test fun collectionLookupDoesNotTreatIncompleteListsAsUnfollowed() = kotlinx.coroutines.runBlocking {
        val first = CollectionItem("1", "One", "/models/one/")
        val second = CollectionItem("2", "Two", "/models/two/")
        assertEquals(true, collectionFollowed(second.path) { listOf(if (it == 1) first else second) })
        assertEquals(false, collectionFollowed(second.path) { if (it == 1) listOf(first) else emptyList() })
        assertNull(collectionFollowed(second.path) { listOf(first) })
        assertNull(collectionFollowed(second.path) { listOf(first.copy(path = "/models/$it/")) })
    }

    @Test fun uploaderLookupFindsLaterMembersAndRetriesWithoutSkippingAFailedPage() = kotlinx.coroutines.runBlocking {
        val target = CollectionItem("9", "Nine", "/members/9/")
        val lookup = SubscriptionLookup(setOf(target.path))
        val calls = mutableListOf<Int>()
        val fetch: suspend (Int) -> List<CollectionItem> = { page ->
            calls.add(page)
            if (calls.size == 2) throw java.io.IOException("Offline")
            if (page == 1) listOf(target.copy(path = "/members/1/")) else listOf(target)
        }
        assertTrue(runCatching { lookup.next(fetch) }.exceptionOrNull() is java.io.IOException)
        assertEquals(true, lookup.next(fetch)[target.path])
        assertEquals(listOf(1, 2, 2), calls)
    }

    @Test fun lookupKeepsEarlierMatchesAndContinuesPastTwentyUntilExplicitEnd() = kotlinx.coroutines.runBlocking {
        val paths = setOf("/models/1/", "/models/21/", "/members/9/")
        val lookup = SubscriptionLookup(paths)
        val calls = mutableListOf<Int>()
        val fetch: suspend (Int) -> List<CollectionItem> = { page ->
            calls.add(page)
            if (page == 22) emptyList() else listOf(CollectionItem("$page", "Item", "/models/$page/"))
        }
        assertEquals(mapOf("/models/1/" to true), lookup.next(fetch))
        assertTrue(lookup.hasMore)
        assertEquals(paths.associateWith { it.startsWith("/models/") }, lookup.next(fetch))
        assertEquals((1..22).toList(), calls)
        assertFalse(lookup.hasMore)
        lookup.restart()
        assertEquals(paths.associateWith { false }, lookup.next { page -> assertEquals(1, page); emptyList() })
    }

    @Test fun repeatedPageStaysUnknownAndCanBeRetriedInPlace() = kotlinx.coroutines.runBlocking {
        val lookup = SubscriptionLookup(setOf("/members/9/"))
        assertTrue(lookup.next { listOf(CollectionItem("1", "One", "/members/1/")) }.isEmpty())
        assertFalse(lookup.hasMore)
        val result = lookup.next { page -> assertEquals(2, page); emptyList() }
        assertEquals(false, result["/members/9/"])
    }

    @Test fun hanimeSubscriptionsPreferArtistPhotosOverCoversAndPlaceholders() {
        val doc = parse("""<div class="subscriptions-nav">
            <div class="subscriptions-artist-card"><div><img src="/banner.jpg"></div>
                <div><img src="/blank.gif" data-original="//img.example.invalid/a.jpg"></div>
                <div class="card-mobile-title">A</div></div>
            <div class="subscriptions-artist-card"><img class="avatar" data-lazy-src="/b.png">
                <img src="/banner.jpg"><div class="card-mobile-title">B</div></div>
            <div class="subscriptions-artist-card"><img src="/cover.jpg"><img class="avatar" src="data:image/png;base64,AAA">
                <div class="card-mobile-title">C</div></div></div>""")
        val artists = AccountParser.subscriptions(h, doc)
        assertEquals(listOf("https://img.example.invalid/a.jpg", "${h.base}/b.png", ""), artists.map { it.image })
    }

    @Test fun ruleSubscriptionImagesUseCardLocalLazySourcesAndResolveAgainstThePage() {
        val doc = Jsoup.parse("""<div class="item"><a href="/members/3/" title="Member">
                <img src="/badge.png"><span class="avatar"><img data-rd-src="../member.jpg" src="/blank.gif"></span></a></div>
            <div class="item"><a href="/models/a" title="Model"><img data-lazy="true" data-rd-jpg="/model.jpg"></a></div>
            <div class="item"><a href="#"></a><input name="delete[]"><div class="name">Group One</div>
                <span style="background-image: url('/group.jpg')"></span></div>
            <div class="item"><a href="/channels/c/" title="Channel"><img data-srcset="/c.jpg 1x, /c2.jpg 2x"></a></div>
            <div class="item"><a href="/playlists/5/" title="List"><img src="/placeholder.png"></a></div>
            <div class="item"><a href="/members/6/" title="Other"><img src="file:///local.png"></a></div>""",
            "${r.base}/my/subscriptions/")
        val rows = AccountParser.subscriptions(r, doc)
        assertEquals("/models/a/", rows[1].id)
        assertEquals(listOf("${r.base}/my/member.jpg", "${r.base}/model.jpg", "${r.base}/group.jpg",
            "${r.base}/c.jpg", "", ""), rows.map { it.image })
    }

    @Test fun subscriptionsHandleMemberAndLinklessCategory() {
        val doc = parse("""<div class="item"><a href="/members/3/" title="Uploader"></a></div>
            <div class="item"><a href="#"></a><input name="delete[]"><div class="name">Group One</div></div>""")
        val items = AccountParser.subscriptions(r, doc)
        assertEquals(listOf("/members/3/", "/categories/group-one/"), items.map { it.path })
        assertEquals("/members/3/videos/", pagePath(r, "7", Shelf.FOLLOWING, 1, items.first(), "latest"))
    }
}
