package com.hanestl.flule34.translate

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

import com.hanestl.flule34.R

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.onEach
import java.util.UUID

@Composable
private fun label(kind: String) = stringResource(when (kind) {
    "title" -> R.string.translate_title
    "category" -> R.string.translate_category
    "tag" -> R.string.translate_tag
    "builtin" -> R.string.translate_builtin
    "user" -> R.string.translate_user
    "api" -> R.string.translate_api
    else -> R.string.translate_all
})

@Composable
internal fun OperationError(message: String) {
    if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun Choice(value: String, labels: Map<String, String>, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(labels[value] ?: value, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            labels.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; select(id) })
            }
        }
    }
}

@Composable
fun TranslatedText(
    text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, video: Video? = null,
    site: Site = video?.site ?: Site.R34, kind: String = "title", suffix: String = "", onClick: (() -> Unit)? = null,
) {
    TranslatedContent(text, site, kind, video) { label, edit ->
        val clickable = when {
            edit == null -> if (onClick == null) modifier else modifier.clickable(onClick = onClick)
            onClick != null -> modifier.combinedClickable(onLongClick = edit, onClick = onClick)
            else -> {
                val action = stringResource(R.string.translate_edit)
                modifier.semantics { onLongClick(action) { edit(); true } }.pointerInput(site, kind, text, edit) {
                    // Leave ordinary taps for the parent card. Only consume a completed long press.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (awaitLongPressOrCancellation(down.id) != null) {
                            edit()
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                }
            }
        }
        Text(label + suffix, clickable, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun TranslatedContent(
    text: String, site: Site, kind: String, video: Video? = null,
    content: @Composable (String, (() -> Unit)?) -> Unit,
) {
    val service = Translations.get(LocalContext.current)
    val options by service.options.collectAsState()
    val lang = options.language(LocalConfiguration.current.locales[0].language)
    val term = remember(site, lang, kind, video?.id, text) {
        val canonical = if (kind == "title" && !video?.id.isNullOrBlank()) video.id else normalize(text)
        runCatching { Term(site.id, lang, kind, canonical) }.getOrNull()
    }
    if (term == null || text.isBlank() || text.length > 4000) {
        content(text, null)
        return
    }
    val slug = video?.url?.trimEnd('/')?.substringAfterLast('/')
    val requests = remember(service, term, text, slug) {
        TranslationDisplay(service.catalog, term) { automatic -> service.online(term, text, slug, automatic) }
    }
    val entry by key(requests) { requests.entries.collectAsState(initial = requests.initial) }
    val translation = entry?.effective(text)
    var editing by remember(term, text) { mutableStateOf(false) }
    val failed by service.failed.collectAsState()
    if (!failed && entry != null && translation == null && kind in options.automatic && options.providers.any { it.enabled }) {
        LaunchedEffect(requests, options.providers) {
            try { requests.automatic() }
            catch (e: CancellationException) { throw e } catch (_: Exception) { /* Keep the original. */ }
        }
    }
    content(display(text, translation, options.mode(kind))) { editing = true }
    if (editing) entry?.let { EditEntry(service, it, text, slug, requests::manual) { editing = false } }
}

// Each visible copy observes the committed removal, including deletes from another copy or the catalog.
internal class TranslationDisplay(catalog: CatalogIndex, term: Term, private val online: suspend (Boolean) -> String) {
    val initial = catalog.current(term)
    private var hadApi = initial?.learned != null
    private var apiDeleted = false
    val entries = catalog.observe(term).onEach { entry ->
        if (entry != null) {
            if (hadApi && entry.learned == null) apiDeleted = true
            hadApi = entry.learned != null
        }
    }

    suspend fun automatic() {
        if (apiDeleted) return
        delay(350)
        if (!apiDeleted) online(true)
    }

    suspend fun manual() = online(false)
}

@Composable
private fun EditEntry(
    service: Translations, entry: Entry, original: String, slug: String?,
    online: suspend () -> String = { service.online(entry.term, original, slug) }, close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val term = entry.term
    val config by service.options.collectAsState()
    var text by rememberSaveable(term.toString()) { mutableStateOf(entry.effective(original).orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val failure = stringResource(R.string.translate_failure)
    fun runOp(op: suspend () -> Unit) {
        busy = true; error = ""
        scope.launch {
            try { op() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = failure } finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.translate_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${term.site} · ${label(term.kind)} · ${languages[term.target]}", style = MaterialTheme.typography.labelMedium)
                Text(original)
                entry.builtIn?.let { Text("${label("builtin")}: $it") }
                entry.learned?.let { Text("${it.provider ?: label("api")}: ${it.value}") }
                OutlinedTextField(text, { if (it.length <= 8000) text = it }, enabled = !busy,
                    label = { Text(stringResource(R.string.translate_translation)) }, maxLines = 6)
                if (config.providers.any { it.enabled }) TextButton(enabled = !busy, onClick = {
                    runOp { text = online() }
                }) { Text(stringResource(R.string.translate_online)) }
                if (entry.user != null) TextButton(enabled = !busy, onClick = {
                    runOp { service.edit(term, null); close() }
                }) { Text(stringResource(R.string.translate_reset)) }
                if (entry.learned != null) TextButton(enabled = !busy, onClick = {
                    runOp { service.clear(listOf(term)); close() }
                }) { Text(stringResource(R.string.translate_delete_api)) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                OperationError(error)
            }
        }, confirmButton = {
            TextButton(enabled = !busy && text.isNotBlank(), onClick = {
                runOp { service.edit(term, Layer(text.trim(), original, slug = slug)); close() }
            }) { Text(stringResource(R.string.translate_save)) }
        }, dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } })
}

@Composable
fun TranslationScreen(openCatalog: () -> Unit) {
    val service = Translations.get(LocalContext.current)
    val options by service.options.collectAsState()
    val scroll = rememberScrollState()
    val viewport = remember(scroll) { ProviderViewport(scroll) }
    Column(Modifier.fillMaxSize().onGloballyPositioned { viewport.top = it.positionInRoot().y }
        .verticalScroll(scroll).padding(16.dp)) {
        TranslationPreferences(options, service::settings)
        PreferenceGroup { CatalogLink(service, openCatalog) }
        ProviderPanel(service, options.providers, viewport)
    }
}

@Composable
internal fun TranslationPreferences(options: Options, save: (Options) -> Unit) {
    PreferenceGroup {
        SettingsDropdown(R.string.translate_target_title, mapOf("" to stringResource(R.string.translate_follow)) + languages,
            options.target, R.string.translate_target_hint) { save(options.copy(target = it)) }
    }
    PreferenceGroup(R.string.translate_display) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.translate_display_hint), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.translate_press_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val modes = mapOf("originalOnly" to stringResource(R.string.translate_original),
            "chineseOnly" to stringResource(R.string.translate_translation), "bilingual" to stringResource(R.string.translate_bilingual))
        for ((kind, title) in listOf("title" to R.string.translate_title, "category" to R.string.translate_category,
            "tag" to R.string.translate_tag)) {
            PreferenceDivider()
            Box(Modifier.testTag("mode-$kind")) {
                DisplaySegments(title, modes, options.mode(kind)) { next ->
                    save(options.copy(modes = options.modes + (kind to next)))
                }
            }
        }
    }
    PreferenceGroup(R.string.translate_auto) {
        Text(stringResource(R.string.translate_auto_hint), Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (kind in kinds) {
            PreferenceDivider()
            val checked = kind in options.automatic
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("automatic-$kind")
                .toggleable(checked, role = Role.Switch) { enabled ->
                    val next = if (enabled) options.automatic + kind else options.automatic - kind
                    save(options.copy(automatic = next))
                }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label(kind), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(checked, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun CatalogLink(service: Translations, open: () -> Unit) {
    val data by service.catalog.snapshots.collectAsState()
    val failed by service.failed.collectAsState()
    val counts by produceState<List<Int>?>(null, data) {
        value = null
        val rows = data?.rows?.values ?: return@produceState
        value = withContext(Dispatchers.Default) {
            listOf(rows.size, rows.count { it.builtIn != null }, rows.count { it.learned != null }, rows.count { it.user != null })
        }
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(Icons.Outlined.AutoStories, null)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.translate_catalog), style = MaterialTheme.typography.bodyLarge)
            val totals = counts
            when {
                failed -> Text(stringResource(R.string.translate_failure), color = MaterialTheme.colorScheme.error)
                totals == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> Text(stringResource(R.string.translate_counts, totals[0], totals[1], totals[2], totals[3]),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.Default.ChevronRight, null)
    }
}

@Composable
internal fun TranslationCatalogScreen() {
    val service = Translations.get(LocalContext.current)
    val resourcesForImport = androidx.compose.ui.platform.LocalResources.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries by service.catalog.snapshots.collectAsState()
    val failed by service.failed.collectAsState()
    if (failed) {
        TextButton(onClick = { service.load() }) { Text(stringResource(R.string.translate_retry)) }
        return
    }
    val data = entries ?: run { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var language by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf("") }
    var site by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("updated") }
    var editing by remember { mutableStateOf<Term?>(null) }
    var incoming by remember { mutableStateOf<Translations.Import?>(null) }
    var deleting by remember { mutableStateOf<List<Term>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val results by produceState<List<Entry>?>(null, data, query, kind, language, source, site, sort) {
        value = null
        value = withContext(Dispatchers.Default) {
            val q = query.trim()
            val order = when (sort) {
                "original" -> compareBy<Entry> { it.original }
                "translation" -> compareBy { it.effective() }
                "source" -> compareBy { it.source }
                else -> compareByDescending { it.updated }
            }
            data.rows.values.filter { item ->
                (kind.isEmpty() || kind == item.term.kind) && (site.isEmpty() || site == item.term.site) &&
                    (language.isEmpty() || language == item.term.target) && when (source) {
                        "api" -> item.learned != null
                        "user" -> item.user != null
                        "builtin" -> item.builtIn != null
                        else -> true
                    } && (q.isBlank() || listOfNotNull(item.original, item.builtIn, item.user?.value, item.learned?.value)
                        .any { it.contains(q, true) })
            }.sortedWith(order.thenBy { it.original })
        }
    }
    fun task(op: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { op() } catch (e: CancellationException) { throw e } catch (_: Exception) {
                Toast.makeText(context, R.string.translate_failure, Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task { incoming = service.parse(uri) }
    }
    val writer = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) task {
            service.export(uri, data.rows.values)
            Toast.makeText(context, R.string.translate_exported, Toast.LENGTH_SHORT).show()
        }
    }
    val rows = results.orEmpty()
    Column(Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, label = { Text(stringResource(R.string.translate_search)) })
        val all = label("")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Choice(kind, mapOf("" to stringResource(R.string.translate_kind), "title" to label("title"),
                "category" to label("category"), "tag" to label("tag"))) { kind = it }
            Choice(source, mapOf("" to stringResource(R.string.translate_source), "api" to label("api"),
                "user" to label("user"), "builtin" to label("builtin"))) { source = it }
            Choice(language, mapOf("" to stringResource(R.string.translate_target)) + languages) { language = it }
            Choice(site, mapOf("" to all, RULE to "R34V", HANIME to "Hanime")) { site = it }
            Choice(sort, mapOf("updated" to stringResource(R.string.translate_recent),
                "original" to stringResource(R.string.translate_original), "translation" to stringResource(R.string.translate_translation),
                "source" to stringResource(R.string.translate_source))) { sort = it }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(rows.size.toString(), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            IconButton(enabled = !busy, onClick = { picker.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) {
                Icon(Icons.Default.FileOpen, stringResource(R.string.translate_import))
            }
            IconButton(enabled = !busy, onClick = { writer.launch("HaRu-translations.json") }) {
                Icon(Icons.Default.SaveAlt, stringResource(R.string.translate_export))
            }
            IconButton(enabled = !busy && rows.any { it.learned != null }, onClick = {
                deleting = rows.filter { it.learned != null }.map { it.term }
            }) { Icon(Icons.Default.DeleteSweep, stringResource(R.string.translate_delete_api)) }
        }
        if (busy || results == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (results != null && rows.isEmpty()) Text(stringResource(R.string.translate_empty))
        TopLazyColumn {
            items(rows, key = { it.term.toString() }) { row ->
                ListItem(modifier = Modifier.clickable { editing = row.term },
                    headlineContent = { Text(row.effective().orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(row.original, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    overlineContent = { Text("${row.term.site} · ${row.term.target} · ${label(row.term.kind)} · ${label(row.source)}") })
                HorizontalDivider()
            }
        }
    }
    editing?.let { data.rows[it] }?.let { item ->
        EditEntry(service, item, item.original, item.user?.slug ?: item.learned?.slug) { editing = null }
    }
    incoming?.let { rowsToImport ->
        fun merge(replace: Boolean) {
            incoming = null
            task {
                val count = service.mergeArchive(rowsToImport, replace)
                Toast.makeText(context, resourcesForImport.getString(R.string.translate_imported, count), Toast.LENGTH_LONG).show()
            }
        }
        AlertDialog(onDismissRequest = { incoming = null }, title = { Text(stringResource(R.string.translate_import)) },
            text = {
                Column {
                    val preview = rowsToImport.preview
                    Text(stringResource(R.string.translate_preview, preview.users, preview.learned, preview.builtIns))
                    TextButton(onClick = { merge(true) }) { Text(stringResource(R.string.translate_replace)) }
                }
            }, confirmButton = { TextButton(onClick = { merge(false) }) { Text(stringResource(R.string.translate_merge)) } },
            dismissButton = { TextButton(onClick = { incoming = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
    deleting?.let { targets ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.translate_delete_api)) },
            text = { Text(pluralStringResource(R.plurals.translate_confirm, targets.size, targets.size)) },
            confirmButton = { TextButton(onClick = { deleting = null; task { service.clear(targets) } }) {
                Text(stringResource(android.R.string.ok))
            } }, dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}
