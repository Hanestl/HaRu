package com.hanestl.flule34

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.hanestl.flule34.feed.cardThumbnail

// Startup may reuse a thumbnail but must never compete with the first frame for network.
@Composable
internal fun VideoCoverImage(
    video: Video, modifier: Modifier, cacheOnly: Boolean = false,
    hidden: Boolean = app().prefs.getBoolean("blurThumbnails", false),
    contentScale: ContentScale = ContentScale.Crop,
    onMissing: @Composable () -> Unit = {},
) {
    val app = app()
    val privateMode = app.prefs.getBoolean(PRIVATE_MODE, false)
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (hidden && Build.VERSION.SDK_INT < 31 || cacheOnly && privateMode) return@Box
        val original = video.thumbnail
        var source by remember(video.site, original, cacheOnly, privateMode) {
            mutableStateOf(cardThumbnail(video.site, original).takeIf { it.isNotBlank() })
        }
        val url = source
        if (url == null) {
            if (!cacheOnly) {
                onMissing()
                if (original.isBlank()) Icon(Icons.Outlined.Movie, null, Modifier.size(42.dp))
                else Icon(Icons.Outlined.BrokenImage, null, Modifier.size(42.dp).testTag("feed-cover-broken"))
            }
            return@Box
        }
        val request = remember(app, url, cacheOnly, privateMode) {
            ImageRequest.Builder(app).data(url).apply {
                // Coil skips its crossfade on memory hits. Cached startup images should appear immediately too.
                if (cacheOnly) networkCachePolicy(CachePolicy.DISABLED) else crossfade(120)
                if (privateMode) {
                    memoryCachePolicy(CachePolicy.DISABLED)
                    diskCachePolicy(CachePolicy.DISABLED)
                }
            }.build()
        }
        AsyncImage(request, null, Modifier.matchParentSize().then(if (hidden) Modifier.blur(24.dp) else Modifier),
            contentScale = contentScale,
            onError = { source = original.takeUnless { it == url } })
    }
}
