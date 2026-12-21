package com.hanestl.flule34

import android.content.Context
import androidx.core.content.edit
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.VerificationRequired
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Unknown responses never replace a previous observation. Persist only confirmed missing IDs.
internal class AvailabilityIndex {
    private val missing = MutableStateFlow(emptySet<String>())
    val invalid = missing.asStateFlow()
    private var persisted = emptySet<String>()
    private var save: (Set<String>) -> Unit = {}
    private var privateMode: () -> Boolean = { false }
    @Volatile var hasAccount: (Site) -> Boolean = { false }
    fun privateBrowsing(): Boolean = privateMode()

    @Synchronized fun restore(ids: Set<String>, privateMode: () -> Boolean, save: (Set<String>) -> Unit) {
        persisted = ids.toSet()
        missing.value = persisted
        this.save = save
        this.privateMode = privateMode
    }

    // A manual recheck must not persist other videos observed in private browsing.
    @Synchronized fun report(id: String, gone: Boolean, explicit: Boolean) {
        if ((explicit || !privateMode()) && (id in persisted) != gone) {
            val updated = if (gone) persisted + id else persisted - id
            save(updated)
            persisted = updated
        }
        if ((id in missing.value) != gone) missing.value = if (gone) missing.value + id else missing.value - id
    }
}

internal object VideoAvailability {
    internal val index = AvailabilityIndex()
    val invalid: StateFlow<Set<String>> = index.invalid
    @Volatile private var checks: FolderChecks? = null

    // Called on IO before the application reports ready. No startup scan.
    fun initialize(app: HaruApp) {
        val prefs = app.getSharedPreferences("video_availability", Context.MODE_PRIVATE)
        index.restore(prefs.getStringSet("missing", emptySet()).orEmpty(),
            privateMode = { app.prefs.getBoolean(PRIVATE_MODE, false) },
            save = { ids -> prefs.edit { putStringSet("missing", ids) } })
        index.hasAccount = { site -> !app.prefs.getString("account_${site.name}_id", null).isNullOrBlank() }
        checks = FolderChecks(index, { item, explicit -> app.api.inspectPublic(item, explicit) },
            { original, fresh -> app.store.repairFolderCover(original, fresh, index::privateBrowsing) })
    }

    // true = this request confirmed either state; inspect invalid for the current result.
    suspend fun check(video: Video): Boolean = checks?.run(video, explicit = true) ?: false
    suspend fun brokenCover(video: Video) { checks?.run(video, explicit = false) }
}

// Serialize probes separately from normal viewing. Recheck every condition after waiting;
// cancellation when a row leaves the screen removes the pending request from the queue.
internal class FolderChecks(
    private val index: AvailabilityIndex,
    private val inspect: suspend (Video, Boolean) -> Video?,
    private val repair: suspend (Video, Video) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val gate = Mutex()
    private val nextCheck = LinkedHashMap<String, Long>()
    private val pauseUntil = mutableMapOf<Site, Long>()
    private var nextAutomatic = Long.MIN_VALUE

    suspend fun run(video: Video, explicit: Boolean): Boolean = gate.withLock {
        val id = video.storageId
        val site = video.site
        val now = clock()
        if (now < (pauseUntil[site] ?: Long.MIN_VALUE)) return@withLock false
        if (!explicit) {
            if (index.privateBrowsing() || id in index.invalid.value || now < (nextCheck[id] ?: Long.MIN_VALUE)) {
                return@withLock false
            }
            if (nextAutomatic > now) delay(nextAutomatic - now)
            if (index.privateBrowsing() || id in index.invalid.value) return@withLock false
        }
        nextAutomatic = clock() + 1_500L
        nextCheck[id] = clock() + 60_000L
        if (nextCheck.size > 512) nextCheck.remove(nextCheck.keys.first())
        val fresh = try {
            inspect(video, explicit)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (e is VerificationRequired || e is HttpFailure && e.status in setOf(301, 302, 303, 307, 308, 401, 403, 429, 503)) {
                pauseUntil[site] = clock() + maxOf(60_000L, (e as? HttpFailure)?.retryAfterMs ?: 0L)
            }
            return@withLock false
        }
        nextCheck[id] = clock() + 3_600_000L
        if (fresh != null && !index.privateBrowsing() && fresh.thumbnail != video.thumbnail) {
            try { repair(video, fresh) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { currentCoroutineContext().ensureActive() }
        }
        true
    }
}
