package com.hanestl.flule34.feed

import android.app.DatePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.R
import java.util.Locale

internal val quickFilterKeys = setOf("flag1", "duration_from", "duration_to", "post_date_from", "post_date_to")

@Composable
internal fun HomeRanges(filters: Filters, update: (Filters) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        .padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        val current = ContentOrientation.from(filters.fields["flag1"])
        var menu by remember { mutableStateOf(false) }
        Box {
            AssistChip(onClick = { menu = true }, label = {
                Text(if (current == ContentOrientation.ALL) stringResource(R.string.feed_orientation) else current.label())
            }, leadingIcon = { Icon(Icons.Default.Tune, null, Modifier.size(16.dp)) })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                ContentOrientation.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.label()) }, leadingIcon = {
                        if (option == current) Icon(Icons.Default.Check, null)
                    }, onClick = { menu = false; update(filters.set("flag1", option.flag)) })
                }
            }
        }
        RangeMenu(false, filters, update)
        RangeMenu(true, filters, update)
    }
}

@Composable
internal fun RangeMenu(date: Boolean, filters: Filters, update: (Filters) -> Unit, fullWidth: Boolean = false) {
    val title = stringResource(if (date) R.string.feed_home_date else R.string.feed_home_duration)
    val field = if (date) "post_date" else "duration"
    val from = filters.fields["${field}_from"].orEmpty()
    val to = filters.fields["${field}_to"].orEmpty()
    fun apply(start: String, end: String) = update(filters.set("${field}_from", start).set("${field}_to", end))
    val locale = language()
    val presets = if (date) {
        listOf(1, 2, 7, 30, 90, 365).zip(HanimeOptions.date.drop(1)) { day, option ->
            Triple(daysAgo(day), "", option.label(locale))
        }
    } else listOf(
        Triple("0", "300", stringResource(R.string.feed_home_short)),
        Triple("300", "1200", stringResource(R.string.feed_home_medium)),
        Triple("1200", "3600", stringResource(R.string.feed_home_long)),
        Triple("3600", "36000", stringResource(R.string.feed_home_extra_long))
    )
    val label = presets.firstOrNull { it.first == from && it.second == to }?.third ?: when {
        from.isEmpty() && to.isEmpty() -> title
        date -> "${from.ifBlank { "…" }} – ${to.ifBlank { "…" }}"
        else -> "${from.ifBlank { "0" }} – ${to.ifBlank { "∞" }} ${stringResource(R.string.feed_home_seconds)}"
    }
    var menu by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    Box {
        if (fullWidth) {
            Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                Surface(onClick = { menu = true }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraSmall,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    color = androidx.compose.ui.graphics.Color.Transparent) {
                    Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(if (from.isEmpty() && to.isEmpty()) stringResource(R.string.feed_any) else label, Modifier.weight(1f))
                        Icon(Icons.Default.ArrowDropDown, null)
                    }
                }
            }
        } else AssistChip(onClick = { menu = true }, label = { Text(label) }, leadingIcon = {
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
        })
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.feed_all)) }, onClick = { menu = false; apply("", "") })
            presets.forEach { (start, end, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { menu = false; apply(start, end) })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text(stringResource(R.string.feed_home_custom)) }, onClick = { menu = false; custom = true })
        }
    }
    if (custom) {
        var start by remember { mutableStateOf(from) }
        var end by remember { mutableStateOf(to) }
        val valid = when {
            start.isEmpty() || end.isEmpty() -> true
            date -> start <= end
            else -> (start.toIntOrNull() ?: Int.MAX_VALUE) <= (end.toIntOrNull() ?: -1)
        }
        AlertDialog(onDismissRequest = { custom = false }, title = { Text(title) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RangeField(date, stringResource(R.string.feed_from), start) { start = it }
                RangeField(date, stringResource(R.string.feed_to), end) { end = it }
                if (!valid) Text(stringResource(R.string.feed_invalid), color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton(enabled = valid, onClick = { custom = false; apply(start, end) }) { Text(stringResource(R.string.feed_apply)) }
        }, dismissButton = {
            Row {
                TextButton(onClick = { custom = false; apply("", "") }) { Text(stringResource(R.string.feed_clear)) }
                TextButton(onClick = { custom = false }) { Text(stringResource(R.string.feed_cancel)) }
            }
        })
    }
}

@Composable
private fun RangeField(date: Boolean, title: String, value: String, change: (String) -> Unit) {
    if (!date) {
        OutlinedTextField(value, { raw ->
            if (raw.isEmpty() || (raw.toIntOrNull() ?: -1) in 0..36000) change(raw)
        }, label = { Text("$title (${stringResource(R.string.feed_home_seconds)})") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        return
    }
    val context = LocalContext.current
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(value.ifEmpty { "…" }) },
        leadingContent = { Icon(Icons.Default.DateRange, null) }, trailingContent = {
            if (value.isNotEmpty()) IconButton(onClick = { change("") }) { Icon(Icons.Default.Clear, stringResource(R.string.feed_clear)) }
        }, modifier = Modifier.clickable {
            val initial = value.ifEmpty { daysAgo(0) }.split("-").map { it.toInt() }
            DatePickerDialog(context, { _, y, m, d ->
                change(String.format(Locale.ROOT, "%04d-%02d-%02d", y, m + 1, d))
            }, initial[0], initial[1] - 1, initial[2]).show()
        })
}
