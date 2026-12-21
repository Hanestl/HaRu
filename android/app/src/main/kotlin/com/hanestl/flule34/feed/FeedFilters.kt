@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.hanestl.flule34.feed

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.translate.rememberTranslationQuery
import java.util.Calendar
import kotlinx.coroutines.*

@Composable
internal fun language() = LocalConfiguration.current.locales[0].language

@Composable
internal fun kindLabel(kind: String) = when (kind) {
    "category" -> stringResource(R.string.feed_category)
    "model" -> stringResource(R.string.feed_model)
    "channel" -> stringResource(R.string.feed_channel)
    else -> stringResource(R.string.feed_tag)
}

@Composable
internal fun Label(title: String) {
    Text(title, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)
}

private data class EntityTarget(val kind: String, val excluded: Boolean)

@Composable
internal fun FilterSheet(
    site: Site, initial: Filters, dismiss: () -> Unit,
    suggestions: (suspend (String, String) -> List<DiscoveryItem>)? = null,
    apply: (Filters) -> Unit,
) {
    val app = LocalContext.current.applicationContext as HaruApp
    var target by remember(site, initial) { mutableStateOf<EntityTarget?>(null) }
    var draft by remember(site, initial) { mutableStateOf(initial) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.94f).imePadding()) {
            Row(Modifier.padding(start = 20.dp, end = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (site == Site.HANIME) R.string.feed_han_filter else R.string.feed_filter),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { draft = Filters() }) { Text(stringResource(R.string.feed_clear_all)) }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
                if (site == Site.HANIME) HanFilters(draft) { draft = it }
                else RuleFilters(draft, { target = it }) { draft = it }
            }
            if (!draft.valid) Text(stringResource(R.string.feed_invalid), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
            Button(onClick = { apply(draft) }, enabled = draft.valid,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 16.dp)) {
                Text(if (draft.count == 0) stringResource(R.string.feed_apply_all)
                    else stringResource(R.string.feed_apply_count, draft.count))
            }
        }
    }
    target?.let { selection ->
        EntitySearch(selection.kind, suggestions ?: app.api::suggestions, { target = null }) { item ->
            val candidate = Entity(selection.kind, item.id, item.title, selection.excluded)
            if (draft.entities.none { it.kind == candidate.kind && it.id == candidate.id && it.excluded == candidate.excluded }) {
                draft = draft.toggle(candidate)
            }
            target = null
        }
    }
}

@Composable
private fun FilterDropdown(title: Int, options: Map<String, String>, value: String, select: (String) -> Unit) {
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(10.dp))
    OutlinedChoice(title, options, value, select)
    Spacer(Modifier.height(18.dp))
}

@Composable
private fun HanFilters(draft: Filters, update: (Filters) -> Unit) {
    val all = stringResource(R.string.feed_all)
    // The original displays Simplified Chinese options but sends the site’s exact search keys.
    fun options(items: List<FeedOption>, default: String = all) = mapOf("" to default) +
        items.filter { it.value.isNotBlank() && it.value != "全部" }.associate { it.value to it.zh }
    val fields = draft.fields
    FilterDropdown(R.string.feed_category, options(HanimeOptions.genre), fields["genre"].orEmpty()) {
        update(draft.set("genre", it))
    }
    FilterDropdown(R.string.feed_sort, options(HanimeOptions.sort, stringResource(R.string.feed_default_sort)),
        fields["sort"].orEmpty()) { update(draft.set("sort", it)) }
    Text(stringResource(R.string.storage_duration), style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.padding(top = 10.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options(HanimeOptions.duration).forEach { (key, label) ->
            val selected = fields["duration"].orEmpty() == key
            FilterChip(selected, { update(draft.set("duration", if (selected) "" else key)) },
                label = { Text(label) }, leadingIcon = if (selected) {
                    { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }
                } else null)
        }
    }
    val date = fields["date"].orEmpty()
    val custom = " 年 " in date
    val now = remember { Calendar.getInstance() }
    var year by remember { mutableStateOf(if (custom) date.substringBefore(" 年 ") else now[Calendar.YEAR].toString()) }
    var month by remember { mutableStateOf(if (custom) date.substringAfter(" 年 ").substringBefore(" 月") else (now[Calendar.MONTH] + 1).toString()) }
    fun applyMonth() = update(draft.set("date", "$year 年 $month 月"))
    FilterDropdown(R.string.feed_date, options(HanimeOptions.date) + ("month" to stringResource(R.string.feed_month) + "…"),
        if (custom) "month" else date) { if (it == "month") applyMonth() else update(draft.set("date", it)) }
    if (custom) {
        val yearFormat = stringResource(R.string.feed_year_format)
        val monthFormat = stringResource(R.string.feed_month_format)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                FilterDropdown(R.string.feed_year_label, (now[Calendar.YEAR] downTo 1990).associate {
                    it.toString() to yearFormat.format(it)
                }, year) { year = it; applyMonth() }
            }
            Column(Modifier.weight(1f)) {
                FilterDropdown(R.string.feed_month_label, (1..12).associate { it.toString() to monthFormat.format(it) },
                    month) { month = it; applyMonth() }
            }
        }
    }
    SettingsSwitch(R.string.feed_broad, fields["broad"] != null, R.string.feed_broad_hint) {
        update(draft.set("broad", if (it) "on" else ""))
    }
    HanMultiSelect(false, draft.values("tags[]")) { update(draft.toggle("tags[]", it)) }
    Spacer(Modifier.height(18.dp))
    HanMultiSelect(true, draft.values("brands[]")) { update(draft.toggle("brands[]", it)) }
}

@Composable
private fun HanMultiSelect(brands: Boolean, selected: List<String>, toggle: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val query = text.trim()
    Text(stringResource(if (brands) R.string.feed_brands else R.string.feed_tag), style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
        singleLine = true, placeholder = { Text(stringResource(if (brands) R.string.feed_find_brand else R.string.feed_find_tag)) },
        leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(20.dp)) })
    if (brands || query.isNotEmpty()) {
        val translated = rememberTranslationQuery(if (brands) "" else query)
        val matches = remember(brands, query, translated) {
            (if (brands) HanimeOptions.brands else HanimeOptions.tags).filter { option ->
                option.matches(query) || !brands && listOf(option.value, option.zh, option.en, option.ja, option.ko)
                    .any { translated.matchesTranslation(Site.HANIME, "tag", it) }
            }
        }
        if (matches.isEmpty()) Text(stringResource(if (brands) R.string.feed_brand_empty else R.string.feed_tag_empty),
            style = MaterialTheme.typography.bodySmall)
        else HanChips(matches, selected, toggle)
        return
    }
    val groups = listOf(R.string.feed_attributes, R.string.feed_relations, R.string.feed_characters,
        R.string.feed_appearance, R.string.feed_location, R.string.feed_plot, R.string.feed_positions)
    groups.zip(HanimeOptions.tagGroups).forEach { (name, values) ->
        var expanded by remember(name) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(name))
                Text(stringResource(R.string.feed_selected_count, values.count { it.value in selected }),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
        if (expanded) HanChips(values, selected, toggle)
    }
}

@Composable
private fun HanChips(items: List<FeedOption>, selected: List<String>, toggle: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { item ->
            val checked = item.value in selected
            FilterChip(checked, { toggle(item.value) }, label = { Text(item.zh, style = MaterialTheme.typography.labelMedium) },
                leadingIcon = if (checked) { { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) } } else null)
        }
    }
}

@Composable
internal fun ContentOrientation.label(): String = when (this) {
    ContentOrientation.ALL -> stringResource(R.string.feed_all)
    ContentOrientation.STRAIGHT -> stringResource(R.string.feed_straight)
    ContentOrientation.GAY -> stringResource(R.string.feed_gay)
    ContentOrientation.FUTA -> stringResource(R.string.feed_futa)
    ContentOrientation.MUSIC -> stringResource(R.string.feed_music)
    ContentOrientation.IWARA -> "Iwara"
}

@Composable
private fun RuleFilters(draft: Filters, search: (EntityTarget) -> Unit, update: (Filters) -> Unit) {
    val fields = draft.fields
    val order = mapOf("" to stringResource(R.string.feed_relevance), "post_date" to stringResource(R.string.feed_latest),
        "video_viewed" to stringResource(R.string.feed_views), "rating" to stringResource(R.string.feed_rated),
        "duration" to stringResource(R.string.feed_long), "pseudo_rand" to stringResource(R.string.feed_random))
    FilterDropdown(R.string.feed_sort, order, fields["sort_by"].orEmpty()) { update(draft.set("sort_by", it)) }
    Text(stringResource(R.string.feed_include), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.feed_limit), Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
    EntityGroups(draft, false, search, update)
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.feed_exclude))
            Text(stringResource(R.string.feed_exclude_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
    }
    if (expanded) EntityGroups(draft, true, search, update)
    Text(stringResource(R.string.feed_basic), Modifier.padding(top = 18.dp, bottom = 10.dp), style = MaterialTheme.typography.titleMedium)
    FilterDropdown(R.string.feed_orientation, ContentOrientation.entries.associate { it.flag to it.label() },
        fields["flag1"].orEmpty()) { update(draft.set("flag1", it)) }
    RangeMenu(true, draft, update, fullWidth = true)
    RangeMenu(false, draft, update, fullWidth = true)
    SettingsSwitch(R.string.feed_verified, fields["flag2"] != null) { update(draft.set("flag2", if (it) "1" else "")) }
    Text(stringResource(R.string.feed_quality), Modifier.padding(top = 18.dp, bottom = 10.dp), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.feed_quality_hint), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
    val any = mapOf("" to stringResource(R.string.feed_any))
    FilterDropdown(R.string.feed_rating, any + listOf(70, 80, 85, 90, 95).associate { "$it" to "$it%" },
        fields["minRating"].orEmpty()) { update(draft.set("minRating", it)) }
    FilterDropdown(R.string.feed_votes, any + listOf(5, 10, 25, 50, 100).associate { "$it" to stringResource(R.string.storage_votes, it) },
        fields["minRatingVotes"].orEmpty()) { update(draft.set("minRatingVotes", it)) }
}

@Composable
private fun EntityGroups(draft: Filters, excluded: Boolean, search: (EntityTarget) -> Unit, update: (Filters) -> Unit) {
    for (kind in listOf("tag", "model", "category")) {
        val label = kindLabel(kind)
        val entries = draft.entities.filter { it.kind == kind && it.excluded == excluded }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            TextButton(onClick = { search(EntityTarget(kind, excluded)) }, enabled = entries.size < 5) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (excluded) R.string.feed_skip_kind else R.string.feed_add_kind, label))
            }
        }
        if (entries.isEmpty()) {
            Text(stringResource(if (excluded) R.string.feed_none_skipped else R.string.feed_none_selected, label),
                style = MaterialTheme.typography.bodySmall)
        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            entries.forEach { entry ->
                InputChip(false, { update(draft.toggle(entry)) }, label = { Text(entry.name) },
                    leadingIcon = { Icon(when (kind) {
                        "tag" -> Icons.Default.Tag
                        "model" -> Icons.Default.Brush
                        else -> Icons.Default.Category
                    }, null, Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.feed_remove)) })
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun EntitySearch(
    kind: String, fetch: suspend (String, String) -> List<DiscoveryItem>, dismiss: () -> Unit, choose: (DiscoveryItem) -> Unit,
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        val requester = remember { FocusRequester() }
        var query by remember { mutableStateOf("") }
        val text = query.trim()
        val label = kindLabel(kind)
        val translated = rememberTranslationQuery(if (kind == "tag" || kind == "category") text else "")
        val aliases = translated.rememberDirectoryAliases(kind, filter = true)
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = dismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back)) }
                    TextField(query, { query = it }, Modifier.weight(1f).focusRequester(requester), singleLine = true,
                        placeholder = { Text(stringResource(R.string.feed_find_kind, label)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = ""; requester.requestFocus() }) {
                                Icon(Icons.Default.Clear, stringResource(R.string.feed_clear))
                            }
                        })
                }
                LaunchedEffect(Unit) { requester.requestFocus() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (aliases == null) SearchResultSkeleton()
                    else if (text.length < 2 && aliases.isEmpty()) Text(stringResource(R.string.feed_minchars))
                    else key(text, kind, aliases) {
                        var results by remember { mutableStateOf<List<DiscoveryItem>?>(null) }
                        var failed by remember { mutableStateOf(false) }
                        var attempt by remember { mutableIntStateOf(0) }
                        LaunchedEffect(attempt) {
                            failed = false
                            if (attempt == 0) delay(300)
                            try {
                                val found = translatedSuggestions(text, kind, aliases, fetch)
                                ensureActive()
                                results = found.filter { it.id.toLongOrNull() != null && it.kind == kind }
                            } catch (e: Exception) {
                                ensureActive()
                                failed = true
                            }
                        }
                        val rows = results
                        when {
                            failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.feed_failed))
                                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.feed_retry)) }
                            }
                            rows == null -> SearchResultSkeleton()
                            rows.isEmpty() -> Text(stringResource(R.string.feed_no_kind, label))
                            else -> LazyColumn(Modifier.fillMaxSize()) {
                                items(rows, key = { it.id }, contentType = { "filter" }) { item ->
                                    ListItem(headlineContent = { Text(item.title) },
                                        supportingContent = { Text(stringResource(R.string.feed_result_total, item.total)) },
                                        modifier = Modifier.clickable { choose(item) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
