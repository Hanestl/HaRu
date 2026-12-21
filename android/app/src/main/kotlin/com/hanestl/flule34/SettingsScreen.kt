package com.hanestl.flule34

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
import com.hanestl.flule34.downloads.NotificationSettingsRow
import com.hanestl.flule34.downloads.permissionGate
import com.hanestl.flule34.feed.ContentOrientation
import com.hanestl.flule34.feed.label

@Composable
private fun interfaceLanguages() = mapOf("system" to stringResource(R.string.haru_system),
    "zh" to "简体中文", "en" to "English", "ja" to "日本語", "ko" to "한국어")

@Composable
internal fun DisplaySegments(title: Int, options: Map<String, String>, value: String, select: (String) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
        SettingsSegments(options, value, select)
    }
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
    ChoiceMenu(title, options, value, select) { selection, label, open ->
        Surface(onClick = open, modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            shape = RoundedCornerShape(4.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            color = Color.Transparent) {
            Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(selection, Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, null)
            }
        }
    }
}

@Composable
private fun ChoiceMenu(
    title: Int, options: Map<String, String>, value: String, select: (String) -> Unit,
    anchor: @Composable (String, String, () -> Unit) -> Unit,
) {
    val selectedId = value.takeIf { it in options } ?: options.keys.first()
    var expanded by remember(title, value) { mutableStateOf(false) }
    var anchorWidth by remember { mutableIntStateOf(0) }
    val menuWidth = with(LocalDensity.current) { anchorWidth.toDp() }
    val label = stringResource(title)
    Box(Modifier.fillMaxWidth().onSizeChanged { anchorWidth = it.width }) {
        anchor(options.getValue(selectedId), label) { expanded = true }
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
    ChoiceMenu(title, options, value, select) { selection, label, open ->
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = open)
            .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BoxWithConstraints(Modifier.weight(1f)) {
                if (maxWidth < 224.dp * LocalDensity.current.fontScale || selection.length > 13) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        PreferenceText(label, hint?.let { stringResource(it) })
                        Text(selection, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PreferenceText(label, hint?.let { stringResource(it) }, Modifier.weight(1f))
                        Text(selection, Modifier.widthIn(max = this@BoxWithConstraints.maxWidth * 0.43f),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SettingsSwitch(
    title: Int, checked: Boolean, hint: Int? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    val label = stringResource(title)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .semantics { contentDescription = label }
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PreferenceText(label, hint?.let { stringResource(it) }, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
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
            .padding(start = 16.dp, end = 4.dp)
            .semantics(mergeDescendants = true) {
                customActions = buildList {
                    if (index > 0) add(CustomAccessibilityAction(up) { move(index, index - 1) })
                    if (index < order.lastIndex) add(CustomAccessibilityAction(down) { move(index, index + 1) })
                }
            }, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null)
            Spacer(Modifier.width(12.dp))
            Text(labels.getValue(id), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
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
internal fun SettingsScreen(
    group: SettingsGroup, values: Map<String, *>,
    selectChannel: ((String) -> Unit)? = null, navigate: (String) -> Unit,
) {
    val application = app()
    val prefs = application.prefs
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        when (group) {
            SettingsGroup.Display -> {
                PreferenceGroup(R.string.prefs_appearance) {
                    SettingsDropdown(R.string.haru_language, interfaceLanguages(), text("language", "system")) { id ->
                        prefs.edit { putString("language", id) }
                        activity?.recreate()
                    }
                    PreferenceDivider()
                    choice("theme", R.string.haru_theme, mapOf("system" to stringResource(R.string.haru_system),
                        "light" to stringResource(R.string.haru_light), "dark" to stringResource(R.string.haru_dark)))
                    if (Build.VERSION.SDK_INT >= 31) {
                        PreferenceDivider()
                        toggle("dynamic", R.string.haru_dynamic)
                    }
                }
                PreferenceGroup(R.string.prefs_layout) {
                    val layouts = mapOf("1" to stringResource(R.string.haru_one), "2" to stringResource(R.string.haru_two))
                    val columns = LayoutColumns.VIDEO.resolve(values[LayoutColumns.VIDEO.key])
                    SettingsDropdown(R.string.haru_columns, layouts, columns.toString()) {
                        prefs.edit { putInt(LayoutColumns.VIDEO.key, it.toInt()) }
                    }
                    PreferenceDivider()
                    SettingsDropdown(R.string.haru_subscription_columns, layouts, LayoutColumns.SUBSCRIPTIONS.resolve(values[LayoutColumns.SUBSCRIPTIONS.key]).toString()) {
                        prefs.edit { putInt(LayoutColumns.SUBSCRIPTIONS.key, it.toInt()) }
                    }
                }
                PreferenceGroup(R.string.haru_nav_order) {
                    SettingsOrderEditor("navigationOrder", ordered(tabs, text("navigationOrder", ""))) { next ->
                        prefs.edit { putString("navigationOrder", next.joinToString(",")) }
                    }
                }
                PreferenceGroup(R.string.haru_scope_order) {
                    SettingsOrderEditor("libraryOrder", ordered(scopes, text("libraryOrder", ""))) { next ->
                        prefs.edit { putString("libraryOrder", next.joinToString(",")) }
                    }
                }
            }
            SettingsGroup.Playback -> {
                PreferenceGroup(R.string.prefs_network) {
                    choice("quality", R.string.haru_quality, qualityOptions(), default = "1080p")
                    PreferenceDivider()
                    val policyHint = when (values["networkPlaybackPolicy"]) {
                        "alwaysDefault" -> R.string.haru_always_hint
                        "dataSaver" -> R.string.haru_saver_hint
                        else -> R.string.haru_auto_hint
                    }
                    choice("networkPlaybackPolicy", R.string.haru_policy, mapOf("automatic" to stringResource(R.string.haru_auto),
                        "alwaysDefault" to stringResource(R.string.haru_always), "dataSaver" to stringResource(R.string.haru_saver)),
                        hint = policyHint)
                    PreferenceDivider()
                    choice("videoCacheMiB", R.string.prefs_cache_limit, mapOf(
                        "0" to stringResource(R.string.prefs_off), "512" to "512 MB", "1024" to "1 GB",
                        "2048" to "2 GB", "5120" to "5 GB", "10240" to "10 GB"),
                        default = "2048", hint = R.string.prefs_limit_hint)
                }
                PreferenceGroup(R.string.prefs_behavior) {
                    toggle("autoplay", R.string.haru_autoplay)
                    PreferenceDivider()
                    toggle("loop", R.string.haru_loop, true)
                    PreferenceDivider()
                    toggle("preview", R.string.haru_preview, true, R.string.haru_preview_hint)
                    PreferenceDivider()
                    val requestNotifications = permissionGate(application, download = false)
                    toggle("background", R.string.haru_background, true, R.string.haru_background_hint) { requestNotifications {} }
                    PreferenceDivider()
                    NotificationSettingsRow()
                }
                PreferenceGroup(R.string.prefs_display) {
                    choice("fullscreenOrientation", R.string.haru_orientation, mapOf("landscape" to stringResource(R.string.haru_landscape),
                        "device" to stringResource(R.string.haru_device)))
                    PreferenceDivider()
                    toggle("keepScreenAwake", R.string.haru_awake, true, R.string.haru_awake_hint)
                }
            }
            SettingsGroup.Content -> {
                PreferenceGroup(R.string.prefs_content) {
                    val orientation = ContentOrientation.from(values["defaultOrientation"] as? String)
                    SettingsDropdown(R.string.haru_default_orientation, ContentOrientation.entries.associate { it.key to it.label() },
                        orientation.key) { prefs.edit { putString("defaultOrientation", it) } }
                    PreferenceDivider()
                    toggle("blurThumbnails", R.string.haru_blur, hint = R.string.haru_blur_hint)
                }
                PreferenceGroup(R.string.prefs_loading) {
                    toggle("idlePreload", R.string.haru_idle_preload, true, R.string.haru_idle_preload_hint)
                    PreferenceDivider()
                    toggle("prefetch", R.string.haru_prefetch, true, R.string.privacy_prefetch_hint)
                }
            }
            SettingsGroup.Privacy -> {
                PreferenceGroup {
                    toggle(PRIVATE_MODE, R.string.device_private_mode, hint = R.string.device_private_hint)
                }
                PreferenceGroup {
                    PreferenceAction(stringResource(R.string.privacy_preferences), Icons.Outlined.History) {
                        navigate(PrivacyPage.HISTORY.route)
                    }
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.privacy_credentials), Icons.Outlined.Lock) {
                        navigate(PrivacyPage.LOGIN.route)
                    }
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.privacy_cleanup), Icons.Outlined.DeleteSweep) {
                        navigate(PrivacyPage.CLEANUP.route)
                    }
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.support_privacy), Icons.Outlined.PrivacyTip) { navigate("privacy") }
                }
            }
            SettingsGroup.About -> {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.PlayCircle, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(12.dp))
                    Text("HaRu", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.haru_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                }
                PreferenceGroup {
                    PreferenceAction(stringResource(R.string.haru_check), Icons.Outlined.SystemUpdate,
                        stringResource(R.string.haru_updates_hint)) { navigate("updates") }
                    PreferenceDivider()
                    SettingsDropdown(R.string.haru_channel, mapOf("stable" to stringResource(R.string.haru_stable),
                        "prerelease" to stringResource(R.string.haru_preview_channel)), text("updateChannel", "stable"),
                        hint = R.string.haru_channel_hint) { channel ->
                            if (selectChannel != null) selectChannel(channel)
                            else prefs.edit { putString("updateChannel", channel) }
                        }
                    Text(stringResource(R.string.haru_update_source, updateSource),
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                PreferenceGroup(R.string.prefs_support) {
                    PreferenceAction(stringResource(R.string.support_licenses), Icons.Outlined.Description,
                        stringResource(R.string.haru_licenses_hint)) { navigate("licenses") }
                    val repository = releaseRepository.removeSuffix("/releases")
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.haru_source_title), Icons.Outlined.Source, repository,
                        trailing = Icons.AutoMirrored.Outlined.OpenInNew) {
                        try {
                            activity?.startActivity(Intent(Intent.ACTION_VIEW, repository.toUri()))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(application, R.string.haru_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.support_help), Icons.AutoMirrored.Outlined.HelpOutline) { navigate("help") }
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.diag_title), Icons.Outlined.MonitorHeart,
                        stringResource(R.string.support_diagnostics_hint)) { navigate("diagnostics") }
                }
            }
        }
    }
}
