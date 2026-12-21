package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.network.isChallenge
import org.jsoup.nodes.Document

// A Follow heart on a category tunes For You. Only these two resource types
// participate in creator subscriptions. Never derive a numeric ID from a model slug.
private val modelPath = Regex("/models/[a-zA-Z0-9_-]+/")
private val userPath = Regex("/members/([1-9][0-9]*)/")
private val targetId = Regex("[1-9][0-9]*")
internal fun isRuleModelPath(path: String) = modelPath.matches(path)

internal fun FollowTarget.ruleFields(enable: Boolean): Map<String, String> {
    val valid = targetId.matches(id) && when (type) {
        "user" -> path == "/members/$id/"
        "model" -> isRuleModelPath(path)
        else -> false
    }
    if (!valid) throw AccountError(R.string.subscription_identity_unavailable)
    val action = if (enable) "subscribe" else "unsubscribe"
    return mapOf("action" to action, "${action}_${type}_id" to id)
}

internal fun CollectionItem.ruleUnfollowTarget(doc: Document?): FollowTarget {
    userPath.matchEntire(path)?.let { return FollowTarget("user", it.groupValues[1], name, path) }
    if (isRuleModelPath(path) && doc != null) {
        // The website renders both actions, including an inactive hidden inverse.
        val control = doc.select(".subscribe_holder [data-unsubscribe-to=model][data-id]")
            .filter { it.closest(".item, .thumb, .related, .comments, .hidden, [hidden], [aria-hidden=true]") == null &&
                !it.attr("style").replace(" ", "").contains("display:none", ignoreCase = true) }
            .singleOrNull()
        val selected = control?.attr("data-id")?.takeIf { targetId.matches(it) }
        if (selected != null) return FollowTarget("model", selected, name, path)
    }
    throw AccountError(R.string.subscription_identity_unavailable)
}

// A generic 403 (e.g. a rejected write) is not evidence of a browser challenge.
internal fun accountResponseGuard(code: Int, mitigation: String?, body: String) {
    when {
        code == 429 -> throw AccountError(R.string.site_rate_limited)
        mitigation.equals("challenge", true) || isChallenge(body) -> throw AccountError(R.string.account_verify)
        code == 403 -> throw AccountError(R.string.site_request_denied)
    }
}
