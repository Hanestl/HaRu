package com.hanestl.flule34.translate

import com.hanestl.flule34.R

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import android.widget.Toast
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.*
import kotlinx.coroutines.*

internal class ProviderViewport(val scroll: ScrollState) {
    var top = 0f
}

// Return a signed fraction of the maximum scroll speed within the edge band.
internal fun providerEdgeSpeed(y: Float, height: Int, band: Float): Float {
    val edge = minOf(band, height / 2f)
    if (edge <= 0f) return 0f
    return when {
        y < edge -> ((y - edge) / edge).coerceAtLeast(-1f)
        y > height - edge -> ((y - height + edge) / edge).coerceAtMost(1f)
        else -> 0f
    }
}

@Composable
internal fun ProviderPanel(service: Translations, providers: List<Provider>, viewport: ProviderViewport) {
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.translate_provider_error)
    var error by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Provider?>(null) }
    var deleting by remember { mutableStateOf<Provider?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun update(next: List<Provider>, edited: Provider? = null, key: String = "", copy: Provider? = null) {
        if (saving) return
        saving = true; error = ""
        scope.launch {
            try {
                service.changeProviders(next, edited, key, copy)
                editing = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = failed } finally { saving = false }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.translate_provider), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        FilledTonalButton(onClick = { editing = Provider(); error = "" }, enabled = !saving) {
            Icon(Icons.Default.Add, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.translate_new))
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(stringResource(R.string.translate_fallback), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.translate_privacy), style = MaterialTheme.typography.bodySmall)
    OperationError(error)
    Spacer(Modifier.height(12.dp))
    if (providers.isEmpty()) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
            Text(stringResource(R.string.translate_no_services), Modifier.padding(16.dp))
        }
    }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    ProviderCards(providers, saving, viewport = viewport, missing = { it.protocol != Protocol.myMemory && !service.router.hasKey(it) },
        save = { update(it) }, edit = { editing = it; error = "" }, remove = { deleting = it },
        duplicate = { p ->
            val clone = p.duplicate()
            update(providers.toMutableList().apply { add(indexOf(p) + 1, clone) }, clone, copy = p)
        }, test = { p ->
            if (!saving) {
                saving = true
                error = ""
                scope.launch {
                    try {
                        service.router.translate(p, "Hello", Term(RULE, ZH, "tag", "hello"))
                        Toast.makeText(context, resources.getString(R.string.translate_connected, p.name), Toast.LENGTH_SHORT).show()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = failed } finally { saving = false }
                }
            }
        })
    if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    deleting?.let { p ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.translate_delete)) },
            text = { Text(stringResource(R.string.translate_remove_warning, p.name)) }, confirmButton = {
                TextButton(onClick = { deleting = null; update(providers - p) }) { Text(stringResource(android.R.string.ok)) }
            }, dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
    editing?.let { initial ->
        ProviderEditor(service, initial, providers.any { it.id == initial.id }, saving, error, { editing = null }) { p, key ->
            val i = providers.indexOfFirst { it.id == p.id }
            update(providers.toMutableList().apply { if (i < 0) add(p) else set(i, p) }, p, key)
        }
    }
}

@Composable
internal fun ProviderCards(
    providers: List<Provider>, busy: Boolean, missing: (Provider) -> Boolean, save: (List<Provider>) -> Unit,
    edit: (Provider) -> Unit, remove: (Provider) -> Unit, duplicate: (Provider) -> Unit, test: (Provider) -> Unit,
    viewport: ProviderViewport? = null,
) {
    val sizes = remember { mutableStateMapOf<String, Int>() }
    val heights by remember(providers) {
        derivedStateOf { IntArray(providers.size) { sizes[providers[it].id] ?: 0 } }
    }
    var source by remember(providers, busy) { mutableIntStateOf(-1) }
    var delta by remember(providers, busy) { mutableFloatStateOf(0f) }
    var pointerY by remember(providers, busy) { mutableFloatStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val edge = with(density) { 56.dp.toPx() }
    val speed = with(density) { 560.dp.toPx() }
    fun shift(index: Int, distance: Float) {
        val min = -(0 until index).sumOf { heights[it] }
        val max = (index + 1 until heights.size).sumOf { heights[it] }
        delta = (delta + distance).coerceIn(min.toFloat(), max.toFloat())
    }
    LaunchedEffect(viewport, source, providers, busy, density) {
        val scroll = viewport?.scroll ?: return@LaunchedEffect
        val index = source
        if (index !in providers.indices || busy) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (source == index) {
            val now = withFrameNanos { it }
            if (source != index) break
            val elapsed = (now - previous).coerceIn(0L, 50_000_000L) / 1_000_000_000f
            previous = now
            val fraction = providerEdgeSpeed(pointerY, scroll.viewportSize, edge)
            if (fraction == 0f) continue
            val consumed = scroll.scrollBy(fraction * speed * elapsed)
            if (source == index && consumed != 0f) shift(index, consumed)
        }
    }
    val commit by rememberUpdatedState(save)
    val up = stringResource(R.string.translate_up)
    val down = stringResource(R.string.translate_down)
    fun move(from: Int, to: Int): Boolean {
        if (busy || from == to || to !in providers.indices) return false
        commit(providers.toMutableList().apply { add(to, removeAt(from)) })
        return true
    }
    fun finish() { source = -1; delta = 0f }
    val target = providerDestination(heights, source, delta)
    providers.forEachIndexed { i, p -> key(p.id) {
        var menu by remember { mutableStateOf(false) }
        val offset = when {
            source < 0 -> 0
            i == source -> delta.roundToInt()
            i > source && i <= target -> -heights[source]
            i < source && i >= target -> heights[source]
            else -> 0
        }
        val rowTop = remember { mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxWidth().zIndex(if (i == source) 1f else 0f)
            .onSizeChanged { sizes[p.id] = it.height }
            .onGloballyPositioned { rowTop.floatValue = it.positionInRoot().y }
            .pointerInput(providers, busy, viewport) {
                if (busy || providers.size < 2) return@pointerInput
                detectDragGesturesAfterLongPress(
                    onDragStart = { start ->
                        pointerY = rowTop.floatValue + start.y - (viewport?.top ?: 0f)
                        source = i
                        delta = 0f
                    },
                    onDragCancel = { finish() },
                    onDragEnd = {
                        val destination = providerDestination(heights, i, delta)
                        finish()
                        move(i, destination)
                    },
                ) { change, amount ->
                    change.consume()
                    pointerY += amount.y
                    shift(i, amount.y)
                }
            }) {
            Card(onClick = { edit(p) }, enabled = !busy, shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.offset { IntOffset(0, offset) }.fillMaxWidth().padding(bottom = 8.dp)
                    .testTag("provider-${p.id}").semantics {
                        customActions = buildList {
                            if (!busy && i > 0) add(CustomAccessibilityAction(up) { move(i, i - 1) })
                            if (!busy && i < providers.lastIndex) add(CustomAccessibilityAction(down) { move(i, i + 1) })
                        }
                    }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Switch(p.enabled, enabled = !busy, onCheckedChange = { enabled ->
                        save(providers.map { if (it.id == p.id) it.copy(enabled = enabled) else it })
                    })
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(p.protocol.title, style = MaterialTheme.typography.bodyMedium)
                        if (missing(p)) Text(stringResource(R.string.translate_missing_key),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Box {
                        IconButton(onClick = { menu = true }, enabled = !busy) {
                            Icon(Icons.Default.MoreVert, stringResource(R.string.libscope_more_actions))
                        }
                        DropdownMenu(menu && !busy, { menu = false }) {
                            @Composable fun action(title: Int, invoke: (Provider) -> Unit) {
                                DropdownMenuItem(text = { Text(stringResource(title)) }, onClick = { menu = false; invoke(p) })
                            }
                            action(R.string.translate_test, test)
                            action(R.string.translate_provider_edit, edit)
                            action(R.string.translate_copy, duplicate)
                            action(R.string.translate_delete, remove)
                        }
                    }
                }
            }
        }
    } }
}

// Cross the midpoint of each neighboring row, including its bottom spacing.
internal fun providerDestination(heights: IntArray, from: Int, delta: Float): Int {
    if (from !in heights.indices || delta == 0f) return from
    val step = if (delta > 0f) 1 else -1
    var remaining = kotlin.math.abs(delta)
    var to = from
    while (to + step in heights.indices) {
        val height = heights[to + step]
        if (height <= 0 || remaining < height / 2f) break
        remaining -= height
        to += step
    }
    return to
}

@Composable
private fun ProviderEditor(
    service: Translations, initial: Provider, existing: Boolean, saving: Boolean, error: String,
    close: () -> Unit, save: (Provider, String) -> Unit,
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var secret by remember { mutableStateOf("") }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var testing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var response by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val failureText = stringResource(R.string.translate_provider_error)
    val p = draft.copy(name = draft.name.trim(), baseUrl = draft.baseUrl.trim(), model = draft.model.trim(), email = draft.email.trim())
    val sameScope = existing && p.scope == initial.scope && service.router.hasKey(p)
    val ready = !saving && !testing && runCatching { p.url() }.isSuccess &&
        (p.protocol == Protocol.myMemory || secret.isNotBlank() || sameScope)
    val tooLong = p.name.length > MAX_PROVIDER_NAME && (!existing || p.name != initial.name)
    val valid = ready && !tooLong && p.name.isNotBlank() && (!p.protocol.ai || p.model.isNotBlank())
    fun checkProvider(list: Boolean) {
        testing = true; failure = ""; response = ""
        scope.launch {
            try {
                if (list) models = service.router.models(p, secret)
                else response = service.router.translate(p, "Hello", Term(RULE, ZH, "tag", "hello"), secret)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = failureText } finally { testing = false }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(if (existing) R.string.translate_provider else R.string.translate_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(draft.protocol.name, Protocol.entries.associate { it.name to it.title }) {
                    if (!testing && !saving && it != draft.protocol.name) {
                        draft = Provider(id = draft.id, protocol = Protocol.valueOf(it), enabled = draft.enabled)
                        models = emptyList(); secret = ""; response = ""; failure = ""
                    }
                }
                OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, singleLine = true, enabled = !testing && !saving,
                    isError = tooLong, label = { Text(stringResource(R.string.translate_name)) })
                if (tooLong) OperationError(stringResource(R.string.translate_name_limit, MAX_PROVIDER_NAME))
                if (p.protocol.ai) OutlinedTextField(draft.baseUrl, {
                    draft = draft.copy(baseUrl = it); models = emptyList(); secret = ""; response = ""
                }, singleLine = true, enabled = !testing && !saving, label = { Text(stringResource(R.string.translate_endpoint)) })
                if (p.protocol != Protocol.myMemory) {
                    OutlinedTextField(secret, { secret = it; response = "" }, singleLine = true, enabled = !testing && !saving,
                        visualTransformation = PasswordVisualTransformation(), label = { Text("API Key") })
                    if (sameScope) Text(stringResource(R.string.translate_keep_key), style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(draft.email, { draft = draft.copy(email = it) }, singleLine = true, enabled = !testing && !saving,
                        label = { Text(stringResource(R.string.translate_email)) })
                }
                if (p.protocol.ai) {
                    OutlinedTextField(draft.model, { draft = draft.copy(model = it); response = "" }, singleLine = true,
                        enabled = !testing && !saving, label = { Text(stringResource(R.string.translate_model)) })
                    TextButton(onClick = { checkProvider(true) }, enabled = ready) { Text(stringResource(R.string.translate_models)) }
                    if (models.isNotEmpty()) Choice(p.model.ifEmpty { stringResource(R.string.translate_model) },
                        models.associateWith { it }) { draft = draft.copy(model = it); response = "" }
                }
                TextButton(enabled = valid, onClick = { checkProvider(false) }) { Text(stringResource(R.string.translate_test)) }
                if (testing || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                OperationError(failure.ifBlank { error })
                if (response.isNotBlank()) Text("Hello → $response")
            }
        }, confirmButton = { TextButton(onClick = { save(p, secret) }, enabled = valid) { Text(stringResource(R.string.translate_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } })
}
