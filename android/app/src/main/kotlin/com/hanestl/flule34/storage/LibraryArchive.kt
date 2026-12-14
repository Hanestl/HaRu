package com.hanestl.flule34.storage

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val textFields = mapOf(
    "thumbnailUrl" to "thumbnail_url", "previewUrl" to "preview_url",
    "duration" to "duration_label", "publishedLabel" to "published_label",
)
private val numberFields = mapOf(
    "views" to "views", "rating" to "rating", "ratingVotes" to "rating_votes", "addedAt" to "added_at",
)

private fun JSONObject.required(name: String) = (get(name) as String).trim().also {
    require(it.isNotBlank())
}

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

private fun JSONObject.entry(): ContentValues {
    val id = required("id")
    val slug = required("slug")
    require(id.matches(Regex("(?:hanime1:)?[0-9]+")) && slug.none { it in "/?#" })
    val title = required("title")
    val fields = ContentValues().apply {
        put("video_id", id)
        put("title", title)
        put("slug", slug)
    }
    for ((field, column) in textFields) {
        if (isNull(field)) continue
        val value = get(field) as String
        if (field.endsWith("Url") && value.isNotBlank()) {
            require(value.startsWith("https://") || value.startsWith("http://"))
        }
        fields.put(column, value)
    }
    for ((field, column) in numberFields) {
        if (isNull(field)) continue
        val number = get(field)
        require(number is Long || number is Int)
        fields.put(column, getLong(field))
    }
    return fields
}

private fun SQLiteDatabase.availableName(base: String, bundled: Boolean): String {
    var candidate = base
    var n = 1
    while (rows("SELECT 1 FROM local_libraries WHERE normalized_name=?", candidate.lowercase()) { true }.isNotEmpty()) {
        candidate = when {
            !bundled -> "$base (${n + 1})"
            n == 1 -> "$base（精选）"
            else -> "$base（精选 $n）"
        }
        n++
    }
    return candidate
}

// Match literal prefixes rather than LIKE, including library names containing % or _.
private fun SQLiteDatabase.existingIds(key: String, name: String): Set<String> {
    val base = name.lowercase()
    return rows("""
        SELECT v.video_id FROM local_libraries l JOIN local_library_videos v ON l.id=v.library_id
        WHERE l.seed_key=? OR l.normalized_name=? OR instr(l.normalized_name,?)=1
    """, key, base, "$base（内置新增") { it.getString(0) }.toSet()
}

// Bundled manifests own seed state. User imports cannot mark a bundled seed as applied.
internal suspend fun LocalStore.importLibraries(json: String, bundled: Boolean = false): Int =
    withContext(Dispatchers.IO) {
        val root = JSONObject(json)
        val version = root.get("version")
        require(version is Int && version > 0)
        val keys = mutableSetOf<String>()
        val libraries = root.getJSONArray("libraries").objects()
        transaction { db ->
            var imported = 0
            for (library in libraries) {
                val key = library.required("key")
                require(keys.add(key))
                val name = library.required("name")
                val prior = if (bundled) db.rows("""
                    SELECT pack_version,dismissed FROM curated_library_seeds WHERE seed_key=?
                """, key) { it.getInt(0) to it.getInt(1) }.firstOrNull() else null
                if (prior != null && (prior.first >= version || prior.second != 0)) continue
                val seen = mutableSetOf<String>()
                val known = if (bundled) db.existingIds(key, name) else emptySet()
                val videos = library.getJSONArray("videos").objects().map { it.entry() }.filter {
                    val id = it.getAsString("video_id")
                    require(seen.add(id))
                    id !in known
                }
                if (!bundled || videos.isNotEmpty()) {
                    val base = if (prior == null) name else "$name（内置新增 v$version）"
                    val id = db.newLibrary(db.availableName(base, bundled), key.takeIf { bundled && prior == null })
                    for (video in videos.asReversed()) {
                        video.put("library_id", id)
                        db.insertOrThrow("local_library_videos", null, video)
                    }
                    imported++
                }
                if (bundled) db.execSQL("""
                    INSERT OR REPLACE INTO curated_library_seeds(seed_key,pack_version) VALUES (?,?)
                """, arrayOf<Any>(key, version))
            }
            imported
        }
    }

internal suspend fun LocalStore.exportLibraries(): String = transaction { db ->
    val libraries = JSONArray()
    val names = db.rows("SELECT id,name FROM local_libraries ORDER BY id") { it.getLong(0) to it.getString(1) }
    for ((id, name) in names) {
        val videos = JSONArray()
        db.rawQuery("SELECT * FROM local_library_videos WHERE library_id=? ORDER BY added_at DESC,rowid DESC",
            arrayOf(id.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val item = JSONObject()
                for ((field, column) in textFields + mapOf("id" to "video_id", "title" to "title", "slug" to "slug")) {
                    cursor.getString(cursor.getColumnIndexOrThrow(column))?.let { item.put(field, it) }
                }
                for ((field, column) in numberFields) {
                    val index = cursor.getColumnIndexOrThrow(column)
                    if (!cursor.isNull(index)) item.put(field, cursor.getLong(index))
                }
                videos.put(item)
            }
        }
        libraries.put(JSONObject().put("key", "local_$id").put("name", name).put("videos", videos))
    }
    JSONObject().put("version", 1).put("libraries", libraries).toString()
}
