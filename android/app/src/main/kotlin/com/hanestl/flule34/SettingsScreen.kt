package com.hanestl.flule34

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.os.Build
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import com.hanestl.flule34.account.accountApi
import com.hanestl.flule34.account.rememberTasks
import com.hanestl.flule34.downloads.NotificationSettingsRow
import com.hanestl.flule34.downloads.permissionGate
import com.hanestl.flule34.feed.ContentOrientation
import com.hanestl.flule34.feed.label

@Composable
private fun SettingsField(title: Int, hint: Int? = null, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            if (hint != null) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(hint), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun interfaceLanguages() = mapOf("system" to stringResource(R.string.haru_system),
    "zh" to "简体中文", "en" to "English", "ja" to "日本語", "ko" to "한국어")

@Composable
internal fun AppSettingsScreen(
    values: Map<String, *>, selectChannel: (String) -> Unit, diagnostics: () -> Unit,
) {
    val languages = interfaceLanguages()
    val language = languages[values["language"] as? String] ?: languages.getValue("system")
    val channels = mapOf("stable" to stringResource(R.string.haru_stable),
        "prerelease" to stringResource(R.string.haru_preview_channel))
    val selected = values["updateChannel"] as? String ?: "stable"
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    val rows = ListItemDefaults.colors(containerColor = Color.Transparent)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(Modifier.fillMaxWidth(), colors = colors, shape = RoundedCornerShape(16.dp)) {
            ListItem(colors = rows, leadingContent = { Icon(Icons.Outlined.Language, null) },
                headlineContent = { Text(stringResource(R.string.haru_language)) },
                supportingContent = { Text(language) })
        }
        Card(Modifier.fillMaxWidth(), colors = colors, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.haru_channel), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                SettingsSegments(channels, selected, selectChannel)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.haru_update_source, updateSource), style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(onClick = diagnostics, modifier = Modifier.fillMaxWidth(), colors = colors, shape = RoundedCornerShape(16.dp)) {
            ListItem(colors = rows, leadingContent = { Icon(Icons.Outlined.MonitorHeart, null) },
                headlineContent = { Text(stringResource(R.string.diag_title)) },
                supportingContent = { Text(stringResource(R.string.support_diagnostics_hint)) },
                trailingContent = { Icon(Icons.Default.ChevronRight, null) })
        }
    }
}

@Composable
internal fun DisplaySegments(title: Int, options: Map<String, String>, value: String, select: (String) -> Unit) {
    SettingsField(title) { SettingsSegments(options, value, select) }
}

@Composable
private fun SettingsSegments(options: Map<String, String>, value: String, select: (String) -> Unit) {
    val selectedId = value.takeIf { it in options } ?: options.keys.first()
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.entries.forEachIndexed { i, (id, label) ->
            SegmentedButton(selected = id == selectedId, onClick = { if (id != selectedId) select(id) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                contentPadding = PaddingValues(horizontal = 4.dp)) { Text(label) }
        }
    }
}

@Composable
internal fun OutlinedChoice(title: Int, options: Map<String, String>, value: String, select: (String) -> Unit) {
    val selectedId = value.takeIf { it in options } ?: options.keys.first()
    var expanded by remember(title, value) { mutableStateOf(false) }
    var anchorWidth by remember { mutableIntStateOf(0) }
    val menuWidth = with(LocalDensity.current) { anchorWidth.toDp() }
    val label = stringResource(title)
    Box(Modifier.fillMaxWidth().onSizeChanged { anchorWidth = it.width }) {
        Surface(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            shape = RoundedCornerShape(4.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            color = Color.Transparent) {
            Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(options.getValue(selectedId), Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, null)
            }
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.width(menuWidth)) {
            options.forEach { (id, text) ->
                val active = id == selectedId
                DropdownMenuItem(text = { Text(text) },
                    modifier = Modifier.fillMaxWidth().semantics { selected = active },
                    trailingIcon = if (active) { { Icon(Icons.Default.Check, null) } } else null,
                    onClick = {
                        expanded = false
                        if (!active) select(id)
                    })
            }
        }
    }
}

@Composable
internal fun SettingsDropdown(
    title: Int, options: Map<String, String>, value: String, hint: Int? = null, select: (String) -> Unit,
) {
    SettingsField(title, hint) { OutlinedChoice(title, options, value, select) }
}

@Composable
internal fun SettingsSwitch(
    title: Int, checked: Boolean, hint: Int? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    val label = stringResource(title)
    SettingsField(title, hint) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (checked) R.string.haru_enabled else R.string.haru_disabled), Modifier.weight(1f))
            Switch(checked, onCheckedChange = onChange, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = label })
        }
    }
}

@Composable
internal fun qualityOptions() = mapOf("auto" to stringResource(R.string.haru_highest), "2160p" to "2160p / 4K") +
    listOf("1080p", "720p", "480p", "360p").associateWith { it }

internal fun orderDragOffset(source: Int, size: Int, distance: Float, rowHeight: Float): Float {
    if (source !in 0 until size) return 0f
    return distance.coerceIn(-source * rowHeight, (size - 1 - source) * rowHeight)
}

internal fun orderDragTarget(source: Int, size: Int, distance: Float, rowHeight: Float): Int {
    if (source !in 0 until size) return -1
    val offset = orderDragOffset(source, size, distance, rowHeight)
    val steps = (kotlin.math.abs(offset) / rowHeight).roundToInt()
    return if (offset < 0f) source - steps else source + steps
}

@Composable
internal fun SettingsOrderEditor(orderKey: String, order: List<String>, save: (List<String>) -> Unit) {
    val labels = tabNames()
    val up = stringResource(R.string.haru_move_up)
    val down = stringResource(R.string.haru_move_down)
    var dragging by remember(order) { mutableStateOf<String?>(null) }
    var delta by remember(order) { mutableFloatStateOf(0f) }
    val rowHeight = 56.dp
    val heightPx = with(LocalDensity.current) { rowHeight.toPx() }
    val source = order.indexOf(dragging)
    val target = orderDragTarget(source, order.size, delta, heightPx)
    val commit by rememberUpdatedState(save)
    fun move(from: Int, to: Int): Boolean {
        if (from !in order.indices || to !in order.indices || from == to) return false
        commit(order.toMutableList().apply { add(to, removeAt(from)) })
        return true
    }
    order.forEachIndexed { index, id -> key(id) {
        val moving = dragging == id
        val offset = when {
            moving -> orderDragOffset(index, order.size, delta, heightPx)
            source < 0 -> 0f
            index > source && index <= target -> -heightPx
            index < source && index >= target -> heightPx
            else -> 0f
        }
        val icon = when (id) {
            "rule34video" -> Icons.Outlined.PlayCircle
            "hanime" -> Icons.Outlined.Movie
            "library" -> Icons.Outlined.VideoLibrary
            "profile" -> Icons.Outlined.PersonOutline
            else -> Icons.Outlined.Smartphone
        }
        Row(Modifier.fillMaxWidth().height(rowHeight).zIndex(if (moving) 1f else 0f)
            .offset { IntOffset(0, offset.roundToInt()) }
            .background(if (moving) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .semantics(mergeDescendants = true) {
                customActions = buildList {
                    if (index > 0) add(CustomAccessibilityAction(up) { move(index, index - 1) })
                    if (index < order.lastIndex) add(CustomAccessibilityAction(down) { move(index, index + 1) })
                }
            }, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null)
            Spacer(Modifier.width(16.dp))
            Text(labels.getValue(id), Modifier.weight(1f))
            Box(Modifier.size(48.dp).testTag("order-$orderKey-$id").pointerInput(order, heightPx) {
                detectDragGestures(
                    onDragStart = { delta = 0f; dragging = id },
                    onDragCancel = { dragging = null; delta = 0f },
                    onDragEnd = {
                        val destination = orderDragTarget(index, order.size, delta, heightPx)
                        dragging = null
                        delta = 0f
                        move(index, destination)
                    },
                ) { change, amount ->
                    change.consume()
                    // Clamp only the displayed row, not the distance travelled by the pointer.
                    delta += amount.y
                }
            }, contentAlignment = Alignment.Center) { Icon(Icons.Default.DragHandle, null) }
        }
    } }
}

@Composable
internal fun PrivacyLogout(owner: String?, enabled: Boolean, confirm: (String) -> Unit) {
    if (owner.isNullOrBlank()) return
    var prompting by remember(owner) { mutableStateOf(false) }
    val currentOwner by rememberUpdatedState(owner)
    Spacer(Modifier.height(12.dp))
    OutlinedButton(onClick = { prompting = true }, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
        Icon(Icons.AutoMirrored.Outlined.Logout, null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.hub_privacy_logout, Site.R34.label))
    }
    if (prompting && enabled) ProfileLogoutDialog(Site.R34, { prompting = false }) {
        if (prompting && currentOwner == owner) {
            prompting = false
            confirm(owner)
        }
    }
}

@Composable
internal fun SettingsScreen(
    group: SettingsGroup, values: Map<String, *>, onSignedOut: () -> Unit = {}, navigate: (String) -> Unit,
) {
    val application = app()
    val prefs = application.prefs
    var pending by remember { mutableStateOf<PrivacyAction?>(null) }
    var busy by remember { mutableStateOf(false) }
    pending?.let { action ->
        if (!busy && action is PrivacyAction.Search && !action.matchesAccount(values)) {
            LaunchedEffect(action) { if (pending == action) pending = null }
        } else {
            PrivacyConfirmation(action, busy, { pending = null }, { busy = it })
        }
    }
    val activity = LocalActivity.current
    fun text(key: String, default: String) = values[key] as? String ?: default
    @Composable fun toggle(key: String, name: Int, default: Boolean = false, hint: Int? = null, onEnable: () -> Unit = {}) {
        SettingsSwitch(name, values[key] as? Boolean ?: default, hint) { enabled ->
            prefs.edit { putBoolean(key, enabled) }
            if (enabled) onEnable()
        }
    }
    @Composable fun choice(key: String, title: Int, options: Map<String, String>, default: String = options.keys.first(), hint: Int? = null) {
        val selected = text(key, default).takeIf { it in options } ?: default
        SettingsDropdown(title, options, selected, hint) { prefs.edit { putString(key, it) } }
    }
    @Composable fun action(
        title: String, icon: ImageVector, hint: String? = null, enabled: Boolean = true,
        trailing: ImageVector? = Icons.Default.ChevronRight, click: () -> Unit,
    ) {
        Card(onClick = click, enabled = enabled, shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(icon, null)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium,
                        color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current)
                }
                if (trailing != null) Icon(trailing, null)
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        when (group) {
            SettingsGroup.Display -> {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    val languages = interfaceLanguages()
                    Text(stringResource(R.string.haru_language))
                    Spacer(Modifier.height(10.dp))
                    OutlinedChoice(R.string.haru_language, languages, text("language", "system")) { id ->
                        prefs.edit { putString("language", id) }
                        activity?.recreate()
                    }
                    Spacer(Modifier.height(8.dp))
                    DisplaySegments(R.string.haru_theme, mapOf("system" to stringResource(R.string.haru_system),
                        "light" to stringResource(R.string.haru_light), "dark" to stringResource(R.string.haru_dark)),
                        text("theme", "system")) { prefs.edit { putString("theme", it) } }
                    if (Build.VERSION.SDK_INT >= 31) toggle("dynamic", R.string.haru_dynamic)
                    val layouts = mapOf("1" to stringResource(R.string.haru_one), "2" to stringResource(R.string.haru_two))
                    val columns = LayoutColumns.VIDEO.resolve(values[LayoutColumns.VIDEO.key])
                    DisplaySegments(R.string.haru_columns, layouts, columns.toString()) {
                        prefs.edit { putInt(LayoutColumns.VIDEO.key, it.toInt()) }
                    }
                    DisplaySegments(R.string.haru_subscription_columns, layouts, LayoutColumns.SUBSCRIPTIONS.resolve(values[LayoutColumns.SUBSCRIPTIONS.key]).toString()) {
                        prefs.edit { putInt(LayoutColumns.SUBSCRIPTIONS.key, it.toInt()) }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.haru_nav_order), style = MaterialTheme.typography.titleMedium)
                    SettingsOrderEditor("navigationOrder", ordered(tabs, text("navigationOrder", ""))) { next ->
                        prefs.edit { putString("navigationOrder", next.joinToString(",")) }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.haru_scope_order), style = MaterialTheme.typography.titleMedium)
                    SettingsOrderEditor("libraryOrder", ordered(scopes, text("libraryOrder", ""))) { next ->
                        prefs.edit { putString("libraryOrder", next.joinToString(",")) }
                    }
                }
            }
            SettingsGroup.Playback -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                choice("quality", R.string.haru_quality, qualityOptions(), default = "1080p")
                val policyHint = when (values["networkPlaybackPolicy"]) {
                    "alwaysDefault" -> R.string.haru_always_hint
                    "dataSaver" -> R.string.haru_saver_hint
                    else -> R.string.haru_auto_hint
                }
                choice("networkPlaybackPolicy", R.string.haru_policy, mapOf("automatic" to stringResource(R.string.haru_auto),
                    "alwaysDefault" to stringResource(R.string.haru_always), "dataSaver" to stringResource(R.string.haru_saver)),
                    hint = policyHint)
                toggle("loop", R.string.haru_loop, true)
                toggle("preview", R.string.haru_preview, true, R.string.haru_preview_hint)
                toggle("keepScreenAwake", R.string.haru_awake, true, R.string.haru_awake_hint)
                val requestNotifications = permissionGate(application, download = false)
                toggle("background", R.string.haru_background, true, R.string.haru_background_hint) { requestNotifications {} }
                NotificationSettingsRow()
                choice("fullscreenOrientation", R.string.haru_orientation, mapOf("landscape" to stringResource(R.string.haru_landscape),
                    "device" to stringResource(R.string.haru_device)))
                SettingsSwitch(R.string.haru_remember, values["rememberPlaybackProgress"] != false,
                    R.string.haru_remember_hint, enabled = !busy) { enabled ->
                    if (enabled) prefs.edit { putBoolean("rememberPlaybackProgress", true) }
                    else pending = PrivacyAction.DisableProgress
                }
                toggle("autoplay", R.string.haru_autoplay)
            }
            SettingsGroup.Content -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                val orientation = ContentOrientation.from(values["defaultOrientation"] as? String)
                SettingsDropdown(R.string.haru_default_orientation, ContentOrientation.entries.associate { it.key to it.label() },
                    orientation.key) { prefs.edit { putString("defaultOrientation", it) } }
                toggle("blurThumbnails", R.string.haru_blur, hint = R.string.haru_blur_hint)
                toggle("prefetch", R.string.haru_prefetch, true)
            }
            SettingsGroup.Privacy -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                toggle("saveSearchHistory", R.string.haru_history, true, R.string.haru_history_hint)
                for (site in Site.entries) {
                    val owner = site.searchOwner(values["account_${site.name}_id"] as? String)
                    action(stringResource(R.string.privacy_search, site.label), Icons.AutoMirrored.Outlined.ManageSearch,
                        enabled = owner != null && !busy, trailing = null) {
                        if (owner != null) pending = PrivacyAction.Search(site, owner)
                    }
                }
                action(stringResource(R.string.privacy_images), Icons.Outlined.Image,
                    stringResource(R.string.privacy_images_hint), enabled = !busy, trailing = null) {
                    pending = PrivacyAction.Images
                }
                Spacer(Modifier.height(12.dp))
                DiagnosticLogPanel()
                val logoutApi = accountApi(Site.R34)
                val logoutTasks = rememberTasks()
                val ownerKey = "account_${Site.R34.name}_id"
                PrivacyLogout(values[ownerKey] as? String, !busy && pending == null && !logoutTasks.busy) { owner ->
                    logoutTasks.launchTask {
                        if (prefs.getString(ownerKey, null) != owner) return@launchTask
                        logoutApi.logout()
                        if (prefs.getString(ownerKey, null).isNullOrBlank()) onSignedOut()
                    }
                }
                if (logoutTasks.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (logoutTasks.error != 0) Text(stringResource(logoutTasks.error), color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                toggle("incognito", R.string.haru_incognito)
                action(stringResource(R.string.diag_title), Icons.Outlined.MonitorHeart,
                    stringResource(R.string.support_diagnostics_hint)) { navigate("diagnostics") }
            }
            SettingsGroup.About -> Column(Modifier.fillMaxWidth().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(12.dp))
                Icon(Icons.Default.PlayCircle, null, Modifier.size(72.dp))
                Spacer(Modifier.height(12.dp))
                Text("HaRu", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.haru_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                Spacer(Modifier.height(24.dp))
                action(stringResource(R.string.haru_check), Icons.Outlined.SystemUpdate,
                    stringResource(R.string.haru_updates_hint)) { navigate("updates") }
                action(stringResource(R.string.support_licenses), Icons.Outlined.Description,
                    stringResource(R.string.haru_licenses_hint)) { navigate("licenses") }
                val repository = releaseRepository.removeSuffix("/releases")
                action(stringResource(R.string.haru_source_title), Icons.Outlined.Source, repository,
                    trailing = Icons.AutoMirrored.Outlined.OpenInNew) {
                    try {
                        activity?.startActivity(Intent(Intent.ACTION_VIEW, repository.toUri()))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(application, R.string.haru_failed, Toast.LENGTH_SHORT).show()
                    }
                }
                action(stringResource(R.string.support_help), Icons.AutoMirrored.Outlined.HelpOutline) { navigate("help") }
                action(stringResource(R.string.support_privacy), Icons.Outlined.PrivacyTip) { navigate("privacy") }
                action(stringResource(R.string.haru_app_settings), Icons.Outlined.Settings,
                    stringResource(R.string.haru_channel)) { navigate("app-settings") }
            }
        }
    }
}
