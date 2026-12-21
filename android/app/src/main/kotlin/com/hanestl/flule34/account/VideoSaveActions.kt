package com.hanestl.flule34.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.BrandMark
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.app
import com.hanestl.flule34.storage.LocalShelf
import com.hanestl.flule34.storage.LocalStore
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class DeviceActions(
    val favorite: Boolean, val later: Boolean?, val failed: Boolean, val busy: Boolean,
    private val favoriteFailed: Boolean, private val retryTarget: Boolean?, val toggleLater: () -> Unit,
) {
    val favoriteLabel get() = when {
        favoriteFailed -> R.string.device_favorite_check
        favorite -> R.string.device_favorited
        else -> R.string.device_favorite
    }
    val favoriteIcon get() = if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder
    val laterLabel get() = when {
        retryTarget == true -> R.string.device_later_save_retry
        retryTarget == false -> R.string.device_later_remove_retry
        failed -> R.string.device_later_retry
        later == true -> R.string.device_later_added
        else -> R.string.device_later
    }
    val laterIcon get() = when {
        failed -> Icons.Default.Refresh
        later == true -> Icons.Default.Bookmark
        else -> Icons.Default.BookmarkBorder
    }
}

// Local identities and writes deliberately never depend on a website account or its pending read.
@Composable
internal fun rememberDeviceActions(
    video: Video, store: LocalStore = app().store, done: () -> Unit = {},
): DeviceActions = key(store, video.storageId) {
    val scope = rememberCoroutineScope()
    val folders by store.libraryRevision.collectAsState()
    val shelves by store.laterMembershipRevision.collectAsState()
    var favorite by remember { mutableStateOf(false) }
    var favoriteFailed by remember { mutableStateOf(false) }
    var retryTarget by remember { mutableStateOf<Boolean?>(null) }
    var later by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    val finish by rememberUpdatedState(done)
    LaunchedEffect(folders) {
        try {
            store.seedIfNeeded()
            favorite = store.libraryIds(video).isNotEmpty()
            favoriteFailed = false
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { favoriteFailed = true }
    }
    LaunchedEffect(shelves, retry) {
        failed = false
        try {
            val saved = store.containsLocal(LocalShelf.LATER, video)
            later = saved
            if (saved == retryTarget) retryTarget = null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { failed = true }
    }
    DeviceActions(favorite, later, failed || retryTarget != null, busy, favoriteFailed, retryTarget) {
        if (failed && retryTarget == null) retry++
        else if (!busy && later != null) {
            val add = retryTarget ?: (later != true)
            busy = true
            retryTarget = null
            scope.launch {
                try {
                    store.setLocal(LocalShelf.LATER, video, add)
                    later = add
                    failed = false
                    finish()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    retryTarget = add
                } finally { busy = false }
            }
        }
    }
}

@Composable
internal fun ActionGroupTitle(site: Site? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp).semantics { heading() },
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (site == null) Icon(Icons.Default.PhoneAndroid, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
        else BrandMark(site, size = 18)
        Text(site?.label ?: stringResource(R.string.haru_local_device), style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
internal fun RowScope.LocalTile(
    tag: String, icon: ImageVector, label: Int, active: Boolean = false, enabled: Boolean = true,
    loading: Boolean = false, action: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Surface(onClick = action, enabled = enabled, shape = RoundedCornerShape(12.dp),
        color = if (active) palette.secondaryContainer else palette.surfaceContainer,
        contentColor = when {
            !enabled -> palette.onSurface.copy(alpha = .38f)
            active -> palette.onSecondaryContainer
            else -> palette.onSurface
        },
        modifier = Modifier.weight(1f).fillMaxHeight().testTag("device-$tag").semantics { selected = active }) {
        Column(Modifier.heightIn(min = 72.dp).padding(horizontal = 2.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
            if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else Icon(icon, null, Modifier.size(22.dp))
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
    }
}
