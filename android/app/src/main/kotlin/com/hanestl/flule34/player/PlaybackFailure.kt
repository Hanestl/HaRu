package com.hanestl.flule34.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.hanestl.flule34.R
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.isChallenge
import com.hanestl.flule34.network.loadIssue

internal fun LoadIssue.playbackMessage(fallback: Int) = when (this) {
    LoadIssue.GENERIC -> fallback
    LoadIssue.VERIFY -> R.string.play_verification_required
    else -> messageId
}

internal fun LoadIssue.playbackAction(fallback: Int) = if (this == LoadIssue.VERIFY) R.string.feed_verify else fallback

// A signed URL can expire with a plain 403. Only an actual challenge prompts for verification.
@androidx.annotation.OptIn(UnstableApi::class)
internal fun Exception.playbackIssue(): LoadIssue {
    var fallback = LoadIssue.GENERIC
    for (cause in generateSequence<Throwable>(this) { it.cause }.take(12)) {
        if (cause is HttpDataSource.InvalidResponseCodeException) {
            if (cause.responseCode == 429) return LoadIssue.RATE_LIMIT
            val headers = cause.headerFields
            if (headers.any { (key, values) -> key.equals("cf-mitigated", true) &&
                    values.any { it.equals("challenge", true) } }) return LoadIssue.VERIFY
            if (cause.responseCode == 503 &&
                headers.keys.any { it.equals("Retry-After", true) }) return LoadIssue.RATE_LIMIT
            val body = cause.responseBody
            if (body.isNotEmpty() && isChallenge(String(body, 0, minOf(body.size, 16_384), Charsets.UTF_8))) {
                return LoadIssue.VERIFY
            }
        }
        if (cause is PlaybackException) fallback = when (cause.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> LoadIssue.TIMEOUT
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> LoadIssue.UNREACHABLE
            else -> fallback
        }
        if (cause is Exception) {
            val issue = cause.loadIssue()
            if (issue != LoadIssue.GENERIC) return issue
        }
    }
    return fallback
}
