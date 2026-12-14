package com.hanestl.flule34

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import okhttp3.HttpUrl.Companion.toHttpUrl

internal fun Video.shareText(fallbackUrl: String = ""): String {
    if (id.isEmpty() || !id.all { it in '0'..'9' }) return title
    val origin = site.base.toHttpUrl()
    val link = origin.newBuilder()
    when (site) {
        Site.HANIME -> link.addPathSegment("watch").addQueryParameter("v", id)
        Site.R34 -> {
            link.addPathSegment("video").addPathSegment(id)
            // A stored location may be a local path or a signed stream, not a public page.
            val slug = sequenceOf(url, fallbackUrl).filter { it.isNotBlank() }.firstNotNullOfOrNull { location ->
                val page = origin.resolve(location) ?: return@firstNotNullOfOrNull null
                val parts = page.pathSegments.dropLastWhile { it.isEmpty() }
                if (page.host != origin.host || parts.size != 3 || parts[0] != "video" || parts[1] != id) {
                    return@firstNotNullOfOrNull null
                }
                val slug = parts[2]
                page.encodedPathSegments[2].takeIf {
                    slug.isNotBlank() && slug.none { it.isISOControl() || it in "/\\?#" }
                }
            }
            if (slug != null) link.addEncodedPathSegment(slug)
            link.addPathSegment("")
        }
    }
    val canonical = link.build().toString()
    return if (title.isBlank()) canonical else "$title\n$canonical"
}

internal fun Video.shareChooser(fallbackUrl: String = ""): Intent? {
    val text = shareText(fallbackUrl)
    if (text.isBlank()) return null
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TITLE, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    return Intent.createChooser(send, title)
}

internal fun Context.shareVideo(video: Video, fallbackUrl: String = "") {
    val chooser = video.shareChooser(fallbackUrl) ?: return
    try {
        startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.haru_failed, Toast.LENGTH_SHORT).show()
    }
}
