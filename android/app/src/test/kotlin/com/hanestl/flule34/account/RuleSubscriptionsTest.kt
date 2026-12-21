package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class RuleSubscriptionsTest {
    private val artist = FollowTarget("model", "78", "Test", "/models/test/")
    private val member = FollowTarget("user", "25", "Member", "/members/25/")

    @Test fun bothOperationsAddressOnlyTheMatchingCreator() {
        for (target in listOf(artist, member)) {
            for ((enabled, verb) in listOf(true to "subscribe", false to "unsubscribe")) {
                assertEquals(mapOf("action" to verb, "${verb}_${target.type}_id" to target.id), target.ruleFields(enabled))
            }
        }
        for (target in listOf(artist.copy(type = "category"), artist.copy(id = "0"),
            member.copy(id = "99"), member.copy(path = "/members/25/videos/"), artist.copy(path = "/categories/test/"),
            artist.copy(path = "/models/../"), artist.copy(path = "https://example.org/models/test/"))) {
            assertThrows(AccountError::class.java) { target.ruleFields(true) }
        }
    }

    @Test fun onlyArtistChipsOnTheSiteHaveSubscriptionTargets() {
        fun chip(type: String, id: String, href: String) =
            "<div class=js-video-vote-chip data-item-type=$type data-item-id=$id><a href='$href'>Test</a></div>"
        val html = chip("category", "5", "/categories/test/") + chip("tag", "2", "/tags/sample/") +
            chip("model", "77", "https://example.org/models/other/") + chip("model", "78", artist.path)
        assertEquals(listOf(artist), AccountParser.actions(Site.R34, Jsoup.parse(html)).targets)
        assertTrue(AccountParser.actions(Site.R34, Jsoup.parse(html + chip("model", "79", artist.path))).targets.isEmpty())
    }

    @Test fun removalRequiresAnUnambiguousArtistControlAndNeverOpensAVideo() {
        val row = CollectionItem(artist.path, artist.name, artist.path)
        val button = "<div class=subscribe_holder><a data-unsubscribe-to=model data-id=78></a></div>"
        val other = button.replace("78", "83")
        assertEquals(artist, row.ruleUnfollowTarget(Jsoup.parse(button + "<div class=item>$other</div>")))
        assertEquals(member, CollectionItem(member.path, member.name, member.path).ruleUnfollowTarget(null))
        for (bad in listOf("", button + other, button.replace("unsubscribe", "subscribe"),
            button.replace("<a ", "<a class=hidden "), button.replace("<a ", "<a hidden "),
            button.replace("<a ", "<a style='display: none' "), button.replace("subscribe_holder", "unrelated"))) {
            assertThrows(AccountError::class.java) { row.ruleUnfollowTarget(Jsoup.parse(bad)) }
        }
        assertThrows(AccountError::class.java) { row.copy(path = "/categories/test/").ruleUnfollowTarget(null) }
    }

    @Test fun denialIsNotAChallengeAndRateLimitsTakePriority() {
        fun label(code: Int, mitigation: String?, body: String) = assertThrows(AccountError::class.java) {
            accountResponseGuard(code, mitigation, body)
        }.label
        assertEquals(R.string.site_request_denied, label(403, null, "Forbidden"))
        assertEquals(R.string.site_request_denied, label(403, null, "{\"status\":\"failure\"}"))
        assertEquals(R.string.account_verify, label(403, "challenge", ""))
        assertEquals(R.string.account_verify, label(200, null, "<title>Just a moment</title>"))
        assertEquals(R.string.site_rate_limited, label(429, "challenge", ""))
        accountResponseGuard(200, null, "{\"status\":\"success\"}")
    }
}
