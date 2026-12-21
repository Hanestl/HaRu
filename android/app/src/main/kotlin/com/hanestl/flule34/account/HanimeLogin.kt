package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import kotlinx.coroutines.ensureActive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import kotlin.coroutines.coroutineContext

private val loginUrl = (Site.HANIME.base + "/login").toHttpUrl()
private val homeUrl = Site.HANIME.base.toHttpUrl()

internal fun HttpUrl.isHanimeLogin(): Boolean = isHttps && host == loginUrl.host && port == loginUrl.port &&
    username.isEmpty() && password.isEmpty() && encodedPath in setOf("/login", "/login/")

private fun Element.loginAction(): HttpUrl? = if (attr("action").isBlank()) loginUrl
    else absUrl("action").toHttpUrlOrNull()?.takeIf { it.isHanimeLogin() }

private fun Document.loginForm() = select("form[method=post]:has(input[name=email]):has(input[name=password])")
    .singleOrNull { form ->
        form.loginAction() != null && form.selectFirst("input[name=password_confirmation], " +
            "input[name=email][disabled], input[name=password][disabled]") == null
    }

private fun Element.hasChallenge() = selectFirst(
    ".h-captcha, .g-recaptcha, .cf-turnstile, [name=h-captcha-response]:not([disabled]), " +
        "[name=g-recaptcha-response]:not([disabled]), [name=cf-turnstile-response]:not([disabled])",
) != null

private fun Document.verifyPage(form: Element?) {
    // Widgets on registration dialogs, footers and other forms do not protect this POST.
    if (form?.hasChallenge() == true || selectFirst("#challenge-form, #cf-challenge-running") != null ||
        form == null && (title().contains("Just a moment", true) ||
            title().contains("Attention Required", true) || body().text().contains("verify you are human", true))
    ) throw AccountError(R.string.account_verify)
}

private val verificationError = Regex("captcha|turnstile|驗證碼|验证码|人機驗證|人机验证|verify you are human", RegexOption.IGNORE_CASE)

private fun Document.checkErrors(status: Int, json: JSONObject?) {
    val errors = select(".alert-danger, .invalid-feedback, .generic-error, .field-error, .has-error .help-block, [role=alert].error")
        .text()
    val fields = json?.optJSONObject("errors")
    val message = json?.optString("message").orEmpty()
    when {
        status == 419 -> throw AccountError(R.string.signin_form_token_error)
        verificationError.containsMatchIn(errors) || verificationError.containsMatchIn(message) ||
            fields?.keys()?.asSequence()?.any { verificationError.containsMatchIn(it) } == true ->
            throw AccountError(R.string.account_verify)
        status == 401 || status == 422 || errors.isNotBlank() || (fields?.length() ?: 0) > 0 ||
            json?.optBoolean("success", true) == false || json?.optString("status") in setOf("error", "fail", "failed") ->
            throw AccountError(R.string.signin_form_failed)
    }
    if (json?.optJSONArray("errors")?.length()?.let { it > 0 } == true) rejected()
}

private fun Element.loginBody(email: String, password: String): FormBody {
    val token = valueFor("_token").ifBlank {
        ownerDocument()?.selectFirst("meta[name=csrf-token]")?.attr("content").orEmpty().trim()
    }.ifBlank { throw AccountError(R.string.signin_form_token_error) }
    val body = FormBody.Builder().add("_token", token).add("email", email.trim()).add("password", password)
    for (input in select("input[type=hidden][name], input[type=checkbox][checked][name]")) {
        val name = input.attr("name")
        if (input.hasAttr("disabled") || input.hasAttr("form") || name.isBlank() ||
            name in setOf("email", "password", "_token", "_method")) continue
        val checkbox = input.attr("type").equals("checkbox", true)
        body.add(name, if (checkbox && !input.hasAttr("value")) "on" else input.attr("value"))
    }
    return body.build()
}

// The shared account client discards validation details by mapping /login redirects, 401 and 419
// to an expired session. Inspect login responses here, using the same cookies and site headers.
private suspend fun OkHttpClient.loginPage(start: HttpUrl, post: FormBody? = null): Document {
    var url = start
    repeat(3) { index ->
        coroutineContext.ensureActive()
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache")
            .header("Referer", if (post == null) Site.HANIME.base + "/" else loginUrl.toString())
        if (index == 0 && post != null) {
            request.header("X-CSRF-TOKEN", post.value(0)).header("Origin", Site.HANIME.base).post(post)
        }
        accountPage(request.build()).let { response ->
            coroutineContext.ensureActive()
            if (response.headers["cf-mitigated"] == "challenge") throw AccountError(R.string.account_verify)
            if (response.isRedirect) {
                // Follow a validation redirect with GET to read its errors; otherwise check home.
                val target = response.headers["Location"]?.let(url::resolve) ?: rejected()
                if (response.code !in 301..303 || !target.isHttps || target.host != homeUrl.host ||
                    target.port != homeUrl.port || target.username.isNotEmpty() || target.password.isNotEmpty()) rejected()
                url = if (target.isHanimeLogin()) target else homeUrl
                return@let
            }
            val text = response.body
            val doc = Jsoup.parse(text, url.toString())
            if (response.isSuccessful && AccountParser.profile(Site.HANIME, doc) != null) return doc
            if (post != null || !response.isSuccessful) {
                val json = if (text.trimStart().startsWith("{")) JSONObject(text) else null
                doc.checkErrors(response.code, json)
            }
            doc.verifyPage(doc.loginForm())
            if (!response.isSuccessful) rejected()
            return doc
        }
    }
    rejected()
}

internal suspend fun hanimeLogin(client: OkHttpClient, email: String, password: String,
                                 submitted: () -> Unit = {}): Profile {
    check(!client.followRedirects)
    val page = client.loginPage(loginUrl)
    AccountParser.profile(Site.HANIME, page)?.let { return it }
    val form = page.loginForm() ?: throw AccountError(R.string.signin_form_token_error)
    val action = form.loginAction() ?: rejected()
    val landing = client.loginPage(action, form.loginBody(email, password))
    submitted()
    AccountParser.profile(Site.HANIME, landing)?.let { return it }
    if (landing.loginForm() != null) throw AccountError(R.string.signin_form_failed)
    if (landing.location() == homeUrl.toString()) rejected()
    return AccountParser.profile(Site.HANIME, client.loginPage(homeUrl)) ?: rejected()
}
