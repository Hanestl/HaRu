package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistEditParserTest {
    private val ruleText = "<input name=title value=Original><textarea name=description>Details</textarea>"
    private val hidden = "<input type=hidden name=is_private value=0>"
    private val checkbox = "<input type=checkbox name=is_private value=1 checked>"
    private val hanimeText = "<input name=playlist-title value=Original><input name=playlist-description value=Details>"

    private fun rule(html: String) = PlaylistEditParser.parse(Site.R34, "42", Jsoup.parse(html))
    private fun hanime(html: String) = PlaylistEditParser.parse(Site.HANIME, "Ab_7", Jsoup.parse(html))

    @Test fun renamingPrivatePlaylistPreservesCheckedValueAndDescriptionVerbatim() {
        for (controls in listOf(hidden + checkbox, checkbox + hidden)) {
            val form = requireNotNull(rule("""
                <form action="/edit-playlist/42/">
                    <input name=title value="A &amp; B">
                    <textarea name=description>  One &amp; two
three  </textarea>
                    $controls
                </form>
            """))
            assertEquals(PlaylistForm("A & B", "  One & two\nthree  ", true), form)
            val data = PlaylistEditParser.fields(Site.R34, form.copy(title = "New"), creating = false)
            assertEquals(mapOf("action" to "change_complete", "title" to "New",
                "description" to "  One & two\nthree  ", "is_private" to "1"), data)
        }
    }

    @Test fun supportsR34FragmentsExplicitChoicesAndEmptyDescriptions() {
        val radio = "<input type=radio name=is_private value=1 checked>"
        assertEquals(PlaylistForm("Original", "Details", true), rule(ruleText + radio))
        val select = "<select name=is_private><option value=0>Public<option selected value=1>Private</select>"
        assertEquals(true, rule(ruleText + hidden + select)?.privateList)
        assertEquals(false, rule(ruleText + hidden + checkbox.replace(" checked", ""))?.privateList)
        assertEquals(false, rule(ruleText + "<input type=radio name=is_private value=0 checked>")?.privateList)
        assertEquals("", rule(ruleText.replace("Details", "") + hidden)?.description)
    }

    @Test fun missingOrConflictingPrivacyDoesNotBecomePublic() {
        for (controls in listOf("", "<input type=hidden name=is_private value=2>",
            hidden + "<input type=radio name=is_private value=1>",
            hidden + "<select name=is_private><option value=1>Private</select>",
            hidden + "<input type=hidden name=is_private value=1>",
            checkbox + "<input type=radio name=is_private value=0 checked>",
            "<select name=is_private><option selected value=0><option selected value=1></select>")) {
            assertNull(controls, rule("<form>$ruleText$controls</form>"))
        }
    }

    @Test fun cannotBorrowDescriptionOrVisibilityFromAnotherPlaylist() {
        val other = "<form action=/edit-playlist/9/>$ruleText$hidden</form>"
        val target = "<form action=/edit-playlist/42/>$ruleText$checkbox</form>"
        assertEquals(true, rule(other + target)?.privateList)
        assertNull(rule(other))
        assertNull(rule(other + target.replace(checkbox, "")))
        assertNull(rule(other + target.replace("name=description", "name=unrelated")))
        assertNull(rule(target + target.replace(checkbox, hidden)))
        assertNull(rule(target.replace("Original", "")))
        assertNull(rule(target.replace(checkbox, "$checkbox<input name=description value=conflict>")))
        assertNull(rule(target.replace(checkbox, "$checkbox<input name=playlist_id value=9>")))
    }

    @Test fun hanimeOnlyUsesTargetEditFormAndDoesNotSendRulePrivacy() {
        val create = "<form action=/createPlaylist>$hanimeText</form>"
        val delete = "<form action=/playlist/Ab_7><input name=playlist-delete value=on></form>"
        val edit = """<form action="${Site.HANIME.base}/playlist/Ab_7">
            <input name=_method value=PUT><input name=playlist-title value=Mine>
            <textarea name=playlist-description>First  &amp;  last</textarea></form>"""
        val form = requireNotNull(hanime(create + delete + edit))
        assertEquals(PlaylistForm("Mine", "First  &  last"), form)
        val fields = PlaylistEditParser.fields(Site.HANIME, form.copy(title = "New"), creating = false)
        assertEquals(mapOf("playlist-title" to "New", "playlist-description" to "First  &  last"), fields)
        assertNull(hanime(create + edit.replace("name=playlist-description", "name=other")))
        assertNull(hanime(edit.replace("Ab_7", "Ab_8")))
        assertNull(hanime(edit.replace("PUT", "DELETE")))
        assertNull(hanime(edit.replace("</form>", "<input name=playlist-title value=Other></form>")))
        assertNull(hanime(edit.replace("</form>", "$hidden</form>")))
    }

    @Test fun explicitEmptyHanimeInputIsDifferentFromMissingValue() {
        val form = "<form action=/playlist/Ab_7>$hanimeText</form>"
        assertEquals("", hanime(form.replace("value=Details", "value=''"))?.description)
        assertNull(hanime(form.replace("value=Details", "")))
    }

    @Test fun creationRetainsExistingPayloads() {
        val form = PlaylistForm(" Name ", " New ", true)
        assertEquals(mapOf("title" to "Name", "description" to "New", "is_private" to "1",
            "action" to "add_new_complete"), PlaylistEditParser.fields(Site.R34, form, creating = true))
        assertEquals(mapOf("playlist-title" to "Name", "playlist-description" to "New"),
            PlaylistEditParser.fields(Site.HANIME, form, creating = true))
    }
}
