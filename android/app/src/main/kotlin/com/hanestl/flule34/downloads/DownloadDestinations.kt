package com.hanestl.flule34.downloads

import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.commitChanges
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val Download.hasUnverifiedDocument: Boolean
    get() = !complete && task.startsWith(TASK_PREFIX) && path.startsWith("content://") &&
        path.toUri().authority != MediaStore.AUTHORITY

internal fun documentTree(path: String): String? {
    if (!path.startsWith("content://")) return null
    val uri = path.toUri()
    if (!DocumentsContract.isTreeUri(uri)) return null
    return DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority),
        DocumentsContract.getTreeDocumentId(uri)).toString()
}

// Old WorkRequests also contain a destination snapshot, but no database path until publication.
// Defer collection during any active transfer rather than guessing which tree it will need.
internal fun unusedTrees(managed: Set<String>, selected: String?, rows: List<Download>): Set<String> {
    if (rows.any { it.active }) return emptySet()
    val referenced = rows.mapNotNullTo(mutableSetOf()) { documentTree(it.path) }
    return managed.filterTo(mutableSetOf()) { it != selected && it !in referenced }
}

internal object DownloadDestinations {
    private const val MANAGED = "downloads.managedTrees"
    private const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val mutex = Mutex()

    suspend fun select(app: HaruApp, tree: Uri?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            withContext(NonCancellable) {
                val managed = app.prefs.getStringSet(MANAGED, emptySet()).orEmpty().toMutableSet()
                app.downloadTree?.let { managed.add(it) }
                if (tree != null) {
                    require(tree.pathSegments.size == 2 && documentTree(tree.toString()) == tree.toString())
                    app.contentResolver.takePersistableUriPermission(tree, FLAGS)
                    managed.add(tree.toString())
                }
                check(app.prefs.commitChanges {
                    it.putString(TREE, tree?.toString()).putStringSet(MANAGED, managed)
                })
            }
        }
        prune(app)
    }

    // Only release grants acquired by download settings. Keep failed releases for a later retry.
    suspend fun prune(app: HaruApp) {
        try {
            mutex.withLock {
                val managed = app.prefs.getStringSet(MANAGED, emptySet()).orEmpty()
                if (managed.isEmpty() || managed.all { it == app.downloadTree }) return
                val unused = unusedTrees(managed, app.downloadTree, app.downloads())
                if (unused.isEmpty()) return
                val held = app.contentResolver.persistedUriPermissions.associateBy { it.uri.toString() }
                val retained = managed.toMutableSet()
                for (path in unused) {
                    val grant = held[path]
                    if (grant != null) {
                        val flags = (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                            (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                        try {
                            app.contentResolver.releasePersistableUriPermission(grant.uri, flags)
                        } catch (_: SecurityException) { continue }
                    }
                    retained.remove(path)
                }
                if (retained != managed) app.prefs.edit { putStringSet(MANAGED, retained) }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            // Unavailable storage or a database read failure must never revoke a grant by default.
        }
    }
}
