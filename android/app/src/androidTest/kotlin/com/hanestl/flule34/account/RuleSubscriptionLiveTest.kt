package com.hanestl.flule34.account

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.*
import com.hanestl.flule34.network.resolvePage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assume.assumeTrue
import org.junit.Test

// Manual, opt-in only. No login inputs, session exports, watch pages or playlist changes.
class RuleSubscriptionLiveTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app = runner.targetContext.applicationContext as HaruApp
    private val site = Site.R34
    private fun note(s: String) = runner.sendStatus(2, Bundle().apply { putString("stream", "Creator check: $s\n") })
    private fun failure(t: Throwable): String = if (t is AccountError) app.resources.getResourceEntryName(t.label)
        else t.javaClass.simpleName

    @Test fun creatorRoundTrip() {
        val mode = InstrumentationRegistry.getArguments().getString("checkCreators")
        assumeTrue(mode in listOf("read", "user", "model"))
        check(app.packageName == "com.hanestl.flule34.perf.regression.nativedebug")
        runBlocking(Dispatchers.IO) {
            withTimeout(15000) { app.ready.first { it } }
            check(!app.prefs.getBoolean(PRIVATE_MODE, false))
            fun owner() = app.prefs.getString("account_R34_id", null)
            val account = owner() ?: error("Sign in to the isolated app first")
            val api = AccountApi(app, site)
            check(api.profile()?.id == account)
            val sessions = accountSessions.getValue(site)
            val token = sessions.capture(::owner)
            fun active() = sessions.check(token, ::owner)
            note("session valid")
            suspend fun directory(): Set<String> {
                val paths = mutableSetOf<String>()
                for (n in 1..12) {
                    active()
                    val rows = api.page(Shelf.FOLLOWING, n).items
                    active()
                    if (rows.isEmpty()) return paths
                    check(paths.addAll(rows.map { it.path })) { "No definitive end of directory" }
                }
                error("Directory exceeds test limit")
            }
            suspend fun page(path: String): Document {
                active()
                val url = site.resolvePage(path)
                val r = app.client.accountClient().accountPage(Request.Builder().url(url).header("Cache-Control", "no-cache").build())
                active()
                accountResponseGuard(r.code, r.headers["cf-mitigated"], r.body)
                check(r.isSuccessful)
                return Jsoup.parse(r.body, url.toString())
            }
            val before = directory()
            note("directory readable to end")
            for ((kind, paths) in listOf("user" to listOf("/members/98965/", "/members/250072/", "/members/335916/"),
                    "model" to listOf("/models/jackerman/", "/models/derpixon/", "/models/japs8005/"))) {
                if (mode != "read" && mode != kind) continue
                val path = paths.first { it !in before && it != "/members/$account/" }
                val doc = page(path)
                val yes = ".subscribe_holder [data-subscribe-to=$kind][data-id]"
                val no = ".subscribe_holder [data-unsubscribe-to=$kind][data-id]"
                fun Document.visibleId(selector: String) = select(selector).filter {
                    it.closest(".hidden, [hidden], [aria-hidden=true]") == null &&
                        !it.attr("style").replace(" ", "").contains("display:none")
                }.singleOrNull()?.attr("data-id")
                val id = checkNotNull(doc.visibleId(yes))
                val target = FollowTarget(kind, id, "test", path)
                target.ruleFields(true)
                check(doc.visibleId(no) == null && doc.select(no).single().attr("data-id") == id)
                note("$kind baseline verified as unsubscribed")
                if (mode == "read") continue
                active()
                val result = runCatching { api.follow(null, target, true) }
                note("$kind subscribe: ${result.exceptionOrNull()?.let(::failure) ?: "accepted"}")
                var changed = false
                var restored = false
                try {
                    val after = directory()
                    changed = path in after
                    check(changed) { "No addition in directory" }
                    note("$kind addition verified")
                    val check = page(path)
                    check(check.visibleId(no) == id && check.visibleId(yes) == null)
                    check(after == before + path)
                } finally {
                    active()
                    if (!changed) changed = page(path).visibleId(no) == id
                    if (changed) {
                        val item = CollectionItem(path, "test", path)
                        val byDirectory = runCatching { item.ruleUnfollowTarget(if (kind == "model") page(path) else null).id == target.id }.getOrDefault(false)
                        active()
                        val undo = runCatching { if (byDirectory) api.unfollow(item) else api.follow(null, target, false) }
                        note("$kind cleanup viaDirectory=$byDirectory: ${undo.exceptionOrNull()?.let(::failure) ?: "accepted"}")
                        restored = directory() == before && page(path).visibleId(yes) == id
                        note("$kind restored=$restored")
                        check(restored && byDirectory && undo.isSuccess)
                    }
                }
                check(result.isSuccess && restored)
            }
        }
    }
}
