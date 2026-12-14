package com.hanestl.flule34

import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.hanestl.flule34.player.disablePlaybackHistory
import kotlinx.coroutines.*

// Flutter stored R34V searches under the numeric user ID. Hanime IDs can overlap.
internal fun Site.searchOwner(id: String?): String? {
    if (id.isNullOrBlank() || !id.all { it in '0'..'9' }) return null
    return if (this == Site.HANIME) "hanime1:$id" else id
}

internal suspend fun clearImageCache(loader: ImageLoader) = withContext(Dispatchers.IO) {
    loader.memoryCache?.clear()
    loader.diskCache?.clear()
}

internal sealed class PrivacyAction(val title: Int, val hint: Int) {
    data object DisableProgress : PrivacyAction(R.string.haru_remember, R.string.privacy_disable_hint)
    data object Images : PrivacyAction(R.string.privacy_images, R.string.privacy_images_hint)
    data class Search(val site: Site, val owner: String) : PrivacyAction(R.string.privacy_search, R.string.privacy_search_hint) {
        fun matchesAccount(values: Map<String, *>): Boolean =
            site.searchOwner(values["account_${site.name}_id"] as? String) == owner
    }
}

@Composable
internal fun PrivacyConfirmation(
    action: PrivacyAction, busy: Boolean, dismiss: () -> Unit, setBusy: (Boolean) -> Unit,
) {
    val app = app()
    val scope = rememberCoroutineScope()
    val label = (action as? PrivacyAction.Search)?.site?.label.orEmpty()
    AlertDialog(onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(action.title, label)) },
        text = { Text(stringResource(action.hint, label)) },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                setBusy(true)
                scope.launch {
                    val result = try {
                        when (action) {
                            PrivacyAction.DisableProgress -> disablePlaybackHistory(app.prefs, app.store)
                            PrivacyAction.Images -> clearImageCache(SingletonImageLoader.get(app))
                            is PrivacyAction.Search -> {
                                val site = action.site
                                check(site.searchOwner(app.prefs.getString("account_${site.name}_id", null)) == action.owner)
                                app.store.clearSearchHistory(action.owner)
                            }
                        }
                        R.string.privacy_done
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        R.string.privacy_failed
                    } finally {
                        setBusy(false)
                    }
                    Toast.makeText(app, result, Toast.LENGTH_SHORT).show()
                    dismiss()
                }
            }) {
                if (busy) CircularProgressIndicator()
                else Text(stringResource(if (action == PrivacyAction.DisableProgress) R.string.privacy_disable else R.string.feed_clear))
            }
        })
}
