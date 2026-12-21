package com.hanestl.flule34

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.account.*
import kotlinx.coroutines.flow.update
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain

// Live account read only. Never turn off private mode or change the user’s preloading setting.
class SmartPreloadDeviceTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app = runner.targetContext.applicationContext as HaruApp
    private var holding = false
    private fun release() {
        if (holding) app.foregroundLoads.state.update { it.copy(count = it.count - 1) }
        holding = false
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("haruSmartPreload") == "true")
            check(app.packageName.endsWith(".regression.nativedebug"))
            check(!app.prefs.getBoolean(PRIVATE_MODE, false) && app.prefs.getBoolean("idlePreload", true))
            // Hold a busy slot so the home screen cannot warm the target before the experiment.
            app.foregroundLoads.state.update { it.copy(count = it.count + 1) }
            holding = true
        }
        override fun after() = release()
    }).around(ui)
    private fun report(message: String) = runner.sendStatus(2, Bundle().apply {
        putString("stream", "SmartPreload: $message\n")
    })
    private fun text(id: Int) = hasText(ui.activity.getString(id))
    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil(12_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(matcher: SemanticsMatcher, scroll: Boolean = false) {
        val target = matcher and hasClickAction()
        waitFor(target)
        val node = ui.onAllNodes(target).onFirst()
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    @Test fun scrollPrivacyAndOpenSubscriptions() {
        var stage = "profile"
        try {
            click(text(R.string.haru_profile))
            stage = "privacy"
            click(text(SettingsGroup.Privacy.title), true)
            stage = "document"
            click(text(R.string.support_privacy), true)
            stage = "document-visible"
            waitFor(text(R.string.support_privacy) and hasAnyAncestor(hasTestTag("section-header")))
            val document = hasScrollAction() and !hasScrollToIndexAction()
            waitFor(document)
            ui.waitForIdle()
            check(!app.prefs.getString("account_R34_id", null).isNullOrBlank())
            fun stamp() = libraryCache.firstPageStamp(Site.R34, Shelf.FOLLOWING)
            // A previous process may already have populated a still-fresh disk snapshot.
            // In that case verify that both navigation and the idle pass reuse it.
            val initial = stamp()
            report("initial-page-ready=${initial != null}")
            stage = "scroll"
            val start = SystemClock.elapsedRealtime()
            release()
            var gestures = 0
            var moved = false
            while (SystemClock.elapsedRealtime() - start < 32_000 && (gestures < 4 || stamp() == null)) {
                val list = ui.onNode(document)
                list.performTouchInput { if (gestures % 4 < 2) swipeUp(durationMillis = 420) else swipeDown(durationMillis = 420) }
                val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                if (range.value() > 0f) moved = true
                gestures++
            }
            report("gestures=$gestures moved=$moved elapsed=${SystemClock.elapsedRealtime() - start}ms")
            check(moved)
            val published = checkNotNull(stamp())
            if (initial != null) check(published == initial)
            report("first-page-ready=true")
            stage = "back"
            repeat(2) {
                click(hasContentDescription(ui.activity.getString(R.string.haru_go_back)))
                ui.waitForIdle()
            }
            stage = "library"
            click(text(R.string.haru_library))
            click(hasText(Site.R34.label))
            stage = "subscriptions"
            click(text(R.string.libscope_following))
            waitFor(text(R.string.libscope_rule_no_subscriptions) or text(R.string.subscription_search))
            ui.waitForIdle()
            // Pagination may append but must preserve the original publication time.
            check(published == stamp())
            report("subscriptions-visible=true first-page-reused=true")
        } catch (failure: Throwable) {
            // UI assertion messages may include personal subscriptions. Keep the summary structural.
            throw AssertionError("SmartPreload: stage=$stage type=${failure.javaClass.simpleName}")
        } finally { release() }
    }
}
