package com.hanestl.flule34.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import com.hanestl.flule34.account.storedPublication
import java.io.File
import java.io.FilterReader
import java.io.Reader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// The original importer counted decoded characters, not UTF-8 bytes. Keep old backups readable.
internal const val LIBRARY_ARCHIVE_CHARS = 8 * 1024 * 1024

internal fun Reader.readLibraryArchive(): String {
    val buffer = CharArray(8192)
    return buildString {
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(length + count <= LIBRARY_ARCHIVE_CHARS)
            append(buffer, 0, count)
        }
    }
}

// V2 is one JSON document. A name record starts a library, followed by its videos in
// insertion order. The fixed prefix distinguishes this stream from arbitrary legacy manifests.
private const val STREAM_HEADER = """{"version":2,"records":["""

internal suspend fun LocalStore.readBackup(resolver: ContentResolver, uri: Uri): Int = withContext(Dispatchers.IO) {
    requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { input ->
        input.mark(STREAM_HEADER.length + 1)
        val streaming = STREAM_HEADER.all { input.read() == it.code }
        input.reset()
        if (!streaming) importLibraries(input.readLibraryArchive())
        else libraryTransaction<Int>(changed = { it > 0 }) { db -> db.restoreRecords(input) }
    }
}

// Limit individual records, including whitespace, even while JsonReader is scanning a string.
private class RecordReader(input: Reader) : FilterReader(input) {
    private var remaining = LIBRARY_ARCHIVE_CHARS + 8192 // allow parser read-ahead
    fun nextRecord() { remaining = LIBRARY_ARCHIVE_CHARS + 8192 }
    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        require(remaining > 0)
        return super.read(buffer, offset, minOf(length, remaining)).also { if (it > 0) remaining -= it }
    }
}

private fun SQLiteDatabase.restoreRecords(input: Reader): Int {
    val source = RecordReader(input)
    val reader = JsonReader(source)
    reader.beginObject()
    require(reader.nextName() == "version" && reader.nextInt() == 2 && reader.nextName() == "records")
    reader.beginArray()
    val names = ImportNames(this, bundled = false)
    var libraryId: Long? = null
    var imported = 0
    while (reader.hasNext()) {
        val row = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            require(!row.has(field))
            when (field) {
                in numberFields -> {
                    require(reader.peek() == JsonToken.NUMBER)
                    row.put(field, reader.nextString().toLong())
                }
                "name", in archiveTextFields -> {
                    require(reader.peek() == JsonToken.STRING)
                    row.put(field, reader.nextString())
                }
                else -> throw IllegalArgumentException()
            }
        }
        reader.endObject()
        if (row.has("name")) {
            require(row.length() == 1)
            libraryId = newLibrary(names.reserve(row.required("name")))
            imported++
        } else {
            val values = row.entry()
            values.put("library_id", requireNotNull(libraryId))
            // The composite primary key rejects duplicate video IDs within each library.
            insertOrThrow("local_library_videos", null, values)
        }
        source.nextRecord()
    }
    reader.endArray()
    reader.endObject()
    require(reader.peek() == JsonToken.END_DOCUMENT)
    return imported
}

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
    fields.getAsString("published_label")?.let { label ->
        fields.put("published_label", storedPublication(label, fields.getAsLong("added_at")))
    }
    return fields
}

private class ImportNames(db: SQLiteDatabase, private val bundled: Boolean) {
    private val used = db.rows("SELECT normalized_name FROM local_libraries") { it.getString(0) }.toHashSet()
    private val next = mutableMapOf<String, Int>()

    fun reserve(base: String): String {
        val key = base.lowercase()
        if (used.add(key)) return base
        var n = next[key] ?: 1
        while (true) {
            val candidate = when {
                !bundled -> "$base (${n + 1})"
                n == 1 -> "$base（精选）"
                else -> "$base（精选 $n）"
            }
            n++
            if (used.add(candidate.lowercase())) {
                next[key] = n
                return candidate
            }
        }
    }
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
        require(bundled || json.length <= LIBRARY_ARCHIVE_CHARS)
        val root = JSONObject(json)
        val version = root.get("version")
        require(version is Int && version > 0)
        val keys = mutableSetOf<String>()
        val libraries = root.getJSONArray("libraries").objects()
        libraryTransaction<Int>(changed = { it > 0 }) { db ->
            val names by lazy { ImportNames(db, bundled) }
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
                    val id = db.newLibrary(names.reserve(base), key.takeIf { bundled && prior == null })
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

private val archiveTextFields = textFields + mapOf("id" to "video_id", "title" to "title", "slug" to "slug")

// The string API remains bounded for callers that explicitly request a legacy manifest.
internal suspend fun LocalStore.exportLibraries(): String = transaction { db ->
    buildString {
        db.writeArchive(streaming = false) { part ->
            require(part.length <= LIBRARY_ARCHIVE_CHARS - length)
            append(part)
        }
    }
}

private class NeedsStream : Exception()

// Validate and stage a consistent snapshot before truncating the destination. If the legacy
// representation overflows, restart inside the same transaction with bounded V2 records.
internal suspend fun LocalStore.writeBackup(resolver: ContentResolver, uri: Uri, cacheDir: File) =
    withContext(Dispatchers.IO) {
        val snapshot = File.createTempFile("library-", ".json", cacheDir)
        try {
            transaction { db ->
                try {
                    snapshot.bufferedWriter().use { output ->
                        var remaining = LIBRARY_ARCHIVE_CHARS
                        db.writeArchive(streaming = false) { part ->
                            if (part.length > remaining) throw NeedsStream()
                            remaining -= part.length
                            output.write(part)
                        }
                    }
                } catch (_: NeedsStream) {
                    snapshot.bufferedWriter().use { output ->
                        db.writeArchive(streaming = true) { part ->
                            require(part.length <= LIBRARY_ARCHIVE_CHARS)
                            output.write(part)
                        }
                    }
                }
            }
            snapshot.inputStream().use { input ->
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
            }
            Unit
        } finally {
            snapshot.delete()
        }
    }

private fun SQLiteDatabase.writeArchive(streaming: Boolean, emit: (String) -> Unit) {
    emit(if (streaming) STREAM_HEADER else """{"version":1,"libraries":[""")
    rawQuery("SELECT id,name FROM local_libraries ORDER BY id", null).use { libraries ->
        while (libraries.moveToNext()) {
            val id = libraries.getLong(0)
            val name = libraries.getString(1)
            require(name.isNotBlank())
            if (!libraries.isFirst) emit(",")
            if (streaming) emit(JSONObject().put("name", name).toString())
            else emit("""{"key":"local_$id","name":${JSONObject.quote(name)},"videos":[""")
            // Restore inserts stream rows immediately, so ties must arrive oldest first.
            val order = if (streaming) "added_at,rowid" else "added_at DESC,rowid DESC"
            rawQuery("SELECT * FROM local_library_videos WHERE library_id=? ORDER BY $order",
                arrayOf(id.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val item = JSONObject()
                    for ((field, column) in archiveTextFields) {
                        cursor.getString(cursor.getColumnIndexOrThrow(column))?.let { item.put(field, it) }
                    }
                    for ((field, column) in numberFields) {
                        val index = cursor.getColumnIndexOrThrow(column)
                        if (!cursor.isNull(index)) item.put(field, cursor.getLong(index))
                    }
                    // Reject legacy rows that would fail import or collide after ID normalization.
                    require(item.entry().getAsString("video_id") == item.getString("id"))
                    if (streaming || !cursor.isFirst) emit(",")
                    emit(item.toString())
                }
            }
            if (!streaming) emit("]}")
        }
    }
    emit("]}")
}
