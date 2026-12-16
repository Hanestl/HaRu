package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign

@Composable
internal fun ConfirmRulePlaylistDelete(name: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.rule_directory_delete_title, name)) },
        text = { Text(stringResource(R.string.rule_directory_delete_message)) },
        confirmButton = { Button(confirm) { Text(stringResource(R.string.libscope_han_directory_delete)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.feed_cancel)) } })
}

@Composable
internal fun ConfirmRuleUnsubscribe(name: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.account_unfollow)) },
        text = { Text(stringResource(R.string.libscope_rule_unsubscribe_prompt, name)) },
        confirmButton = { Button(confirm) { Text(stringResource(R.string.libscope_rule_confirm)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.feed_cancel)) } })
}

@Composable
internal fun Confirm(label: Int, name: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(label)) }, text = { Text(name) },
        confirmButton = { TextButton(confirm) { Text(stringResource(label)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(android.R.string.cancel)) } })
}

private const val PLAYLIST_TITLE_LIMIT = 100
private const val PLAYLIST_DESCRIPTION_LIMIT = 500

@Composable
internal fun PlaylistFormDialog(site: Site, creating: Boolean, form: PlaylistForm, dismiss: () -> Unit,
                                save: suspend (PlaylistForm) -> Unit) {
    val rule = site == Site.R34
    val tasks = rememberTasks()
    var title by rememberSaveable { mutableStateOf(form.title) }
    var description by rememberSaveable { mutableStateOf(form.description) }
    var privacy by rememberSaveable { mutableStateOf(form.privateList) }
    val characters = remember { android.icu.text.BreakIterator.getCharacterInstance() }
    fun count(value: String): Int {
        characters.setText(value)
        var length = 0
        while (characters.next() != android.icu.text.BreakIterator.DONE) length++
        return length
    }
    val titleCount = remember(title) { count(title) }
    val descriptionCount = remember(description) { count(description) }
    fun limit(input: String, previous: String, previousCount: Int, max: Int): String {
        characters.setText(input)
        val boundary = characters.next(max)
        if (boundary == android.icu.text.BreakIterator.DONE || boundary == input.length) return input
        // Never silently truncate an existing over-limit value when the user starts correcting it.
        if (previousCount > max) return if (count(input) < previousCount) input else previous
        return input.substring(0, boundary)
    }
    val valid = title.isNotBlank() && titleCount <= PLAYLIST_TITLE_LIMIT && descriptionCount <= PLAYLIST_DESCRIPTION_LIMIT
    AlertDialog(onDismissRequest = { if (!tasks.busy) dismiss() },
        title = { Text(stringResource(if (creating) R.string.account_new else R.string.account_edit)) },
        text = {
            val focus = remember { FocusRequester() }
            val colors = if (rule) TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent, errorContainerColor = Color.Transparent,
            ) else TextFieldDefaults.colors()
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TextField(title, { title = limit(it, title, titleCount, PLAYLIST_TITLE_LIMIT) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus), enabled = !tasks.busy, singleLine = true,
                    colors = colors, isError = titleCount > PLAYLIST_TITLE_LIMIT,
                    label = { Text(stringResource(if (rule) R.string.rule_list_name else R.string.account_title)) },
                    supportingText = { Text("$titleCount/$PLAYLIST_TITLE_LIMIT", Modifier.fillMaxWidth(), textAlign = TextAlign.End) })
                TextField(description, { description = limit(it, description, descriptionCount, PLAYLIST_DESCRIPTION_LIMIT) },
                    modifier = Modifier.fillMaxWidth(), enabled = !tasks.busy, colors = colors,
                    minLines = if (rule) 2 else 3, maxLines = if (rule) 4 else 3,
                    label = { Text(stringResource(if (rule) R.string.rule_list_description else R.string.libscope_han_directory_description)) },
                    isError = descriptionCount > PLAYLIST_DESCRIPTION_LIMIT,
                    supportingText = { Text("$descriptionCount/$PLAYLIST_DESCRIPTION_LIMIT", Modifier.fillMaxWidth(), textAlign = TextAlign.End) })
                if (rule) {
                    SettingsSwitch(R.string.rule_list_private, privacy, enabled = !tasks.busy) { privacy = it }
                    LaunchedEffect(focus) { focus.requestFocus() }
                }
                tasks.Status(site) { tasks.error = 0 }
            }
        },
        confirmButton = {
            Button(enabled = valid && !tasks.busy, onClick = {
                val value = form.copy(title = title.trim(),
                    description = if (creating) description.trim() else description, privateList = privacy)
                tasks.launchTask { save(value) }
            }) { Text(stringResource(R.string.account_save)) }
        },
        dismissButton = { TextButton(dismiss, enabled = !tasks.busy) { Text(stringResource(R.string.feed_cancel)) } })
}

@Composable
internal fun PlaylistEditor(api: AccountApi, item: CollectionItem?, form: PlaylistForm, video: Video?,
                            dismiss: () -> Unit, saved: () -> Unit) {
    if (api.site == Site.R34 || item != null) {
        PlaylistFormDialog(api.site, item == null, form, dismiss) { value ->
            api.savePlaylist(item, value, video)
            saved()
        }
        return
    }
    val tasks = rememberTasks()
    var title by rememberSaveable { mutableStateOf(form.title) }
    var description by rememberSaveable { mutableStateOf(form.description) }
    AlertDialog(onDismissRequest = { if (!tasks.busy) dismiss() },
        title = { Text(stringResource(R.string.account_new)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it }, singleLine = true, label = { Text(stringResource(R.string.account_title)) })
                OutlinedTextField(description, { description = it }, maxLines = 5, label = { Text(stringResource(R.string.account_description)) })
                tasks.Status(api.site) { tasks.error = 0 }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && !tasks.busy, onClick = {
                tasks.launchTask { api.savePlaylist(item, PlaylistForm(title, description), video); saved() }
            }) { Text(stringResource(R.string.account_save)) }
        },
        dismissButton = { TextButton(dismiss, enabled = !tasks.busy) { Text(stringResource(android.R.string.cancel)) } })
}
