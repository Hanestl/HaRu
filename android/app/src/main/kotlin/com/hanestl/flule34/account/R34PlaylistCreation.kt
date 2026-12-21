package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

// An empty shell, another account or a partial directory cannot establish that an ID is new.
internal fun r34PlaylistIds(html: String, owner: String): Set<String> {
    val doc = Jsoup.parse(html, Site.R34.base)
    if (AccountParser.profile(Site.R34, doc)?.id != owner) rejected()
    val list = doc.select("[id=list_playlists_my_created_playlists_items]").singleOrNull() ?: rejected()
    val items = AccountParser.playlists(Site.R34, list)
    val ids = items.mapTo(mutableSetOf()) { it.id }
    if (list.hasAttr("data-total") && list.attr("data-total").toIntOrNull() != ids.size) rejected()
    if (list.select(".item").size > ids.size) rejected()
    if (ids.isEmpty() && list.attr("data-total") != "0" &&
        list.selectFirst(".no-results, .no-data, .empty-results, .no_results, .no_data, .empty-content") == null) rejected()
    return ids
}

internal suspend fun matchesR34Creation(
    before: Set<String>, after: Set<String>, fields: Map<String, String>,
    edit: suspend (String) -> PlaylistForm?,
): Boolean {
    // A reordered page (including an old playlist moving up from page two) is not a creation.
    if (after.size != before.size + 1 || !after.containsAll(before)) return false
    val id = (after - before).single()
    return edit(id)?.matchesSubmittedFields(fields) == true
}

private val editPath = Regex("/edit-playlist/([0-9]+)/")

// Only an ambiguous edit may read back its original target, never the redirect destination.
internal suspend fun matchesR34Edit(
    path: String, fields: Map<String, String>, read: suspend () -> Document,
): Boolean {
    if (fields["action"] != "change_complete") return false
    val id = editPath.matchEntire(path)?.groupValues?.get(1) ?: return false
    return PlaylistEditParser.parse(Site.R34, id, read())?.matchesSubmittedFields(fields) == true
}

private fun PlaylistForm.matchesSubmittedFields(fields: Map<String, String>) =
    title == fields["title"] && description == fields["description"] &&
        fields["is_private"] == (if (privateList) "1" else "0")
