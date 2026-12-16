package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import org.jsoup.nodes.Document

private fun Document.requiresWebVerification() = selectFirst(
    ".h-captcha, [name=h-captcha-response], .cf-turnstile, [name=cf-turnstile-response], " +
        ".g-recaptcha, [name=g-recaptcha-response]",
) != null

private fun Document.loginToken(): String? {
    val form = selectFirst("form:has(input[name=email]):has(input[name=password])") ?: return null
    return form.valueFor("_token").ifBlank {
        selectFirst("meta[name=csrf-token]")?.attr("content").orEmpty().trim()
    }.ifBlank { null }
}

internal suspend fun canUseHanimeForm(load: suspend () -> Document): Boolean = try {
    val page = load()
    !page.requiresWebVerification() && page.loginToken() != null
} catch (_: AccountError) {
    // Official sign-in can display site challenges and errors the native client cannot handle.
    false
}

internal suspend fun hanimeLogin(
    document: suspend (String) -> Document,
    submit: suspend (String) -> Document,
): Profile {
    try {
        val page = document("/login")
        AccountParser.profile(Site.HANIME, page)?.let { return it }
        // The browser adds the challenge response only after interactive verification.
        if (page.requiresWebVerification()) throw AccountError(R.string.account_verify)
        val token = page.loginToken() ?: throw AccountError(R.string.signin_form_token_error)

        val landing = submit(token)
        if (landing.requiresWebVerification()) throw AccountError(R.string.account_verify)
        // Neither a redirect nor a session cookie proves that the user signed in.
        return AccountParser.profile(Site.HANIME, landing)
            ?: AccountParser.profile(Site.HANIME, document("/"))
            ?: throw AccountError(R.string.account_failure)
    } catch (error: AccountError) {
        // The account client signals a redirect back to /login or an expired session this way.
        if (error.label == R.string.account_required) throw AccountError(R.string.account_verify)
        throw error
    }
}
