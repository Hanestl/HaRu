package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal enum class WriteKind { LOGIN, PLAYLIST_JSON, COMMENT, REPLY, MODERATION, STANDARD }
internal enum class WriteResult { CONFIRMED, REJECTED, UNKNOWN }

private val moderation = Regex(
    """(?:your )?comment (?:has been |was |is )?(?:submitted for (?:review|moderation)|(?:pending|awaiting) (?:review|moderation|approval)|will (?:appear|be (?:shown|published)) after (?:review|moderation|approval))[.!]?""",
    RegexOption.IGNORE_CASE,
)

private fun hasError(value: Any?): Boolean = when (value) {
    null, JSONObject.NULL, false, 0 -> false
    is JSONArray -> value.length() > 0
    is JSONObject -> value.length() > 0
    is String -> value.isNotBlank() && value != "0" && !value.equals("false", true)
    else -> true
}

private fun jsonResult(kind: WriteKind, body: String): WriteResult {
    val json = try {
        val input = JSONTokener(body)
        val data = input.nextValue() as? JSONObject ?: return WriteResult.UNKNOWN
        if (input.nextClean() != 0.toChar()) return WriteResult.UNKNOWN
        data
    } catch (_: JSONException) { return WriteResult.UNKNOWN }
    val status = json.optString("status").trim().lowercase()
    val success = json.opt("success")?.toString()?.trim()?.lowercase()
    if (hasError(json.opt("error")) || hasError(json.opt("errors")) ||
        status in setOf("error", "failure", "failed", "fail", "false", "0", "denied") ||
        success in setOf("false", "0", "no")) return WriteResult.REJECTED
    if (success != null && success !in setOf("true", "1")) return WriteResult.UNKNOWN
    if (kind == WriteKind.PLAYLIST_JSON) {
        return if (status == "success") WriteResult.CONFIRMED else WriteResult.UNKNOWN
    }
    if (status in setOf("success", "ok") || status.isBlank() && success != null) return WriteResult.CONFIRMED
    if (status.isNotBlank()) return WriteResult.UNKNOWN
    val fragment = when (kind) {
        WriteKind.COMMENT -> json.opt("comments")
        WriteKind.REPLY -> json.opt("replies")
        else -> null
    }
    return if (fragment is String && fragment.isNotBlank()) htmlResult(kind, fragment) else WriteResult.UNKNOWN
}

private fun htmlResult(kind: WriteKind, body: String): WriteResult {
    val doc = Jsoup.parse(body)
    if (doc.selectFirst("error, .is-invalid") != null ||
        doc.select(".alert-danger, .invalid-feedback, .generic-error, .field-error, .alert-error").any { it.text().isNotBlank() }) {
        return WriteResult.REJECTED
    }
    if (kind == WriteKind.LOGIN) {
        return if (AccountParser.profile(Site.R34, doc) != null) WriteResult.CONFIRMED else WriteResult.UNKNOWN
    }
    if (kind == WriteKind.PLAYLIST_JSON) return WriteResult.UNKNOWN
    if (doc.selectFirst("success, [data-status=success], [status=success]") != null ||
        doc.select(".alert-success, .success, .success-message").any { it.text().isNotBlank() } ||
        doc.text().trim().lowercase() in setOf("ok", "success")) return WriteResult.CONFIRMED
    if (kind == WriteKind.MODERATION && moderation.matches(doc.text().trim())) return WriteResult.CONFIRMED
    return WriteResult.UNKNOWN
}

internal fun writeResult(kind: WriteKind, code: Int, body: String): WriteResult {
    if (code !in 200..299) return WriteResult.REJECTED
    val text = body.trim()
    if (code == 204 && kind != WriteKind.LOGIN && kind != WriteKind.PLAYLIST_JSON) return WriteResult.CONFIRMED
    if (text.isEmpty() || code == 202) return WriteResult.UNKNOWN
    return if (text.startsWith("{") || text.startsWith("[")) jsonResult(kind, text) else htmlResult(kind, text)
}

// No retries of the mutation. Only a positive, independent read can resolve an ambiguous response.
internal suspend fun confirmWrite(result: WriteResult, verify: suspend () -> Boolean) {
    when (result) {
        WriteResult.CONFIRMED -> Unit
        WriteResult.REJECTED -> rejected()
        WriteResult.UNKNOWN -> if (!verify()) rejected()
    }
}

// Missing controls and malformed values cannot confirm either a no-op or a removal.
private fun Document.hanimeFlag(name: String): Boolean? {
    val input = selectFirst("input[name=$name], input#$name") ?: return null
    if (!input.hasAttr("value")) return null
    return when (input.attr("value").trim().lowercase()) {
        "1", "true" -> true
        "", "0", "false" -> false
        else -> null
    }
}

private fun ratingKey(positive: Boolean) = if (positive) "like-status" else "unlike-status"

internal fun Document.needsHanimeRatingChange(positive: Boolean, enable: Boolean): Boolean =
    (hanimeFlag(ratingKey(positive)) ?: rejected()) != enable

internal fun Document.matchesHanimeWrite(path: String, fields: Map<String, String>): Boolean {
    return when (path) {
        "/save" -> {
            val id = fields["input_id"] ?: return false
            val input = if (id == "save") selectFirst("#playlist-save-checkbox input, input#save")
                else select(".playlist-checkbox-wrapper input").firstOrNull { it.id().ifEmpty { it.attr("value") } == id }
            input != null && input.hasAttr("checked").toString() == fields["is_checked"]
        }
        "/like" -> {
            val key = ratingKey(fields["like-is-positive"] == "1")
            hanimeFlag(key) == (fields[key] != "1")
        }
        "/subscribe" -> valueFor("subscribe-artist-id") == fields["subscribe-artist-id"] &&
            hanimeFlag("subscribe-status") == (fields["subscribe-status"] != "1")
        else -> false
    }
}
