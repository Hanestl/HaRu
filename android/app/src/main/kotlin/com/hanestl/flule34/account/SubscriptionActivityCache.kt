package com.hanestl.flule34.account

import android.content.SharedPreferences
import androidx.core.content.edit
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SubscriptionStamp(val checked: Long, val published: Long?) {
    fun fresh(now: Long) = checked in (now - 299)..now
}

// A dedicated preference file per site. Never persist names, URLs or video metadata.
internal class SubscriptionActivityCache(
    private val storage: SharedPreferences,
    private val owner: () -> String?,
) {
    private fun key(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    fun invalidate() = synchronized(storage) {
        storage.edit { clear(); putLong("revision", storage.getLong("revision", 0L) + 1) }
    }

    suspend fun open() = withContext(Dispatchers.IO) {
        synchronized(storage) {
            owner()?.let { Session(it, storage.getLong("revision", 0L)) }
        }
    }

    internal inner class Session(private val user: String, private val revision: Long) {
        fun sameGeneration(previous: Session?): Boolean =
            previous != null && previous.user == user && previous.revision == revision

        private fun current() = owner() == user && storage.getLong("revision", 0L) == revision
        private fun itemKey(id: String) = key("$user:$id")

        suspend fun read(ids: List<String>, now: Long) = withContext(Dispatchers.IO) {
            val snapshot = synchronized(storage) { if (current()) storage.all else emptyMap<String, Any>() }
            buildMap {
                for (id in ids) {
                    val raw = snapshot[itemKey(id)] as? String ?: continue
                    val checked = raw.substringBefore(':').toLongOrNull() ?: continue
                    val value = raw.substringAfter(':', "")
                    val published = if (value == "?") null else value.toLongOrNull() ?: continue
                    val stamp = SubscriptionStamp(checked, published)
                    if (stamp.fresh(now)) put(id, stamp)
                }
            }
        }

        suspend fun write(results: Map<String, SubscriptionStamp>, now: Long = System.currentTimeMillis() / 1000) = withContext(Dispatchers.IO) {
            if (results.isEmpty()) return@withContext
            val entries = results.mapKeys { itemKey(it.key) }
            synchronized(storage) {
                if (!current()) return@synchronized
                val snapshot = storage.all
                fun validCheck(id: String) = (snapshot[id] as? String)?.substringBefore(':')?.toLongOrNull()
                    ?.takeIf { SubscriptionStamp(it, null).fresh(now) }
                storage.edit {
                    for (id in snapshot.keys) {
                        if (id != "revision" && validCheck(id) == null) remove(id)
                    }
                    for ((id, stamp) in entries) {
                        if (!stamp.fresh(now) || (validCheck(id) ?: Long.MIN_VALUE) > stamp.checked) continue
                        putString(id, "${stamp.checked}:${stamp.published ?: "?"}")
                    }
                }
            }
        }
    }
}
