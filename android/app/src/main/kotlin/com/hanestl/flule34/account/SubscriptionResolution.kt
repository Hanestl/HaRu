package com.hanestl.flule34.account

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

// Only an explicit action continues beyond the passive 20-page lookup. A stalled
// cursor, failed request or safety limit leaves missing statuses unknown and retryable.
internal suspend fun SubscriptionLookup.resolve(
    active: () -> Boolean, load: suspend (Int) -> List<CollectionItem>,
): Map<String, Boolean> {
    var result = emptyMap<String, Boolean>()
    repeat(5) { batch ->
        if (batch > 0) delay(400)
        currentCoroutineContext().ensureActive()
        if (!active()) return result
        result = next { page ->
            currentCoroutineContext().ensureActive()
            if (!active()) throw java.io.IOException("Subscription view left foreground")
            load(page)
        }
        if (!hasMore) return result
    }
    return result
}
