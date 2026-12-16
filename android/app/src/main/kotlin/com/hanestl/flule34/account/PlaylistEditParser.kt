package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object PlaylistEditParser {
    fun parse(site: Site, id: String, doc: Document): PlaylistForm? {
        val rule = site == Site.R34
        val path = if (rule) "/edit-playlist/$id" else "/playlist/$id"
        val prefix = if (rule) "" else "playlist-"
        val forms = doc.select("form")
        val candidates = forms.filter { form ->
            form.selectFirst("[name=${prefix}title], [name=${prefix}description]") != null
        }
        val targeted = candidates.filter {
            val action = it.attr("action").trim().trimEnd('/')
            action == path || action == site.base + path
        }
        // The dedicated R34 edit page can also return a fragment without a form wrapper.
        val form = when {
            targeted.isNotEmpty() -> targeted.singleOrNull()
            rule && forms.isEmpty() -> doc.body()
            else -> candidates.singleOrNull()?.takeIf { it.attr("action").isBlank() }
        } ?: return null

        val title = form.textField("${prefix}title")?.takeIf { it.isNotBlank() } ?: return null
        if (!form.matchesIfPresent("playlist_id", id)) return null
        val description = form.textField("${prefix}description") ?: return null
        if (rule) {
            if (!form.matchesIfPresent("action", "change_complete")) return null
            return PlaylistForm(title, description, privacy(form) ?: return null)
        }
        if (!form.matchesIfPresent("_method", "PUT") ||
            form.selectFirst("[name=playlist-delete], [name=create-playlist-video-id], [name=is_private]") != null) return null
        return PlaylistForm(title, description)
    }

    fun fields(site: Site, form: PlaylistForm, creating: Boolean): Map<String, String> {
        val description = if (creating) form.description.trim() else form.description
        return if (site == Site.HANIME) {
            mapOf("playlist-title" to form.title.trim(), "playlist-description" to description)
        } else {
            mapOf("action" to if (creating) "add_new_complete" else "change_complete",
                "title" to form.title.trim(), "description" to description,
                "is_private" to if (form.privateList) "1" else "0")
        }
    }

    private fun Element.matchesIfPresent(name: String, value: String) =
        select("[name=$name]").all { it.attr("value") == value }

    private fun Element.textField(name: String): String? {
        val field = select("[name=$name]").singleOrNull() ?: return null
        if (field.hasAttr("disabled")) return null
        return when (field.tagName()) {
            "textarea" -> field.wholeText()
            "input" -> field.takeIf { it.hasAttr("value") && it.attr("type").lowercase() in setOf("", "text", "hidden") }
                ?.attr("value")
            else -> null
        }
    }

    private fun privacy(form: Element): Boolean? {
        var fallback: Boolean? = null
        var selected: Boolean? = null
        var radio = false
        var checkbox = false
        for (field in form.select("[name=is_private]")) {
            if (field.hasAttr("disabled")) return null
            val value = when (field.tagName()) {
                "select" -> {
                    val option = field.select("option[selected]").singleOrNull() ?: return null
                    if (option.hasAttr("disabled")) return null
                    option.binaryValue() ?: return null
                }
                "input" -> {
                    val flag = field.binaryValue() ?: return null
                    when (field.attr("type").lowercase()) {
                        "hidden" -> {
                            if (fallback != null && fallback != flag) return null
                            fallback = flag
                            continue
                        }
                        "radio" -> radio = true
                        "checkbox" -> checkbox = true
                        else -> return null
                    }
                    if (!field.hasAttr("checked")) continue
                    flag
                }
                else -> return null
            }
            if (selected != null && selected != value) return null
            selected = value
        }
        // A hidden zero commonly precedes the private checkbox. It is only a fallback.
        return selected ?: when {
            radio -> null
            checkbox && fallback != false -> null
            else -> fallback
        }
    }

    private fun Element.binaryValue(): Boolean? = when (attr("value")) {
        "0" -> false
        "1" -> true
        else -> null
    }
}
