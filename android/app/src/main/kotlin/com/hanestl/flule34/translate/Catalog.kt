package com.hanestl.flule34.translate

import okio.ByteString.Companion.encodeUtf8
import okio.buffer
import okio.source
import org.json.JSONObject
import java.security.DigestInputStream
import java.security.MessageDigest
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal const val RULE = "rule34video"
internal const val HANIME = "hanime1"
internal const val ZH = "zh-Hans"
internal const val MAX_PROVIDER_NAME = 500
internal fun String.providerPrefix(limit: Int = MAX_PROVIDER_NAME): String {
    if (length <= limit) return this
    return take(if (this[limit - 1].isHighSurrogate()) limit - 1 else limit)
}

internal val languages = linkedMapOf(ZH to "简体中文", "en" to "English", "ja" to "日本語", "ko" to "한국어")
internal val kinds = listOf("title", "category", "tag")
private val spaces = Regex("\\s+")
internal fun normalize(text: String) = text.trim().lowercase().replace('_', ' ').replace(spaces, " ")
internal fun inferLanguage(text: String) = when {
    text.any { it in 'ぁ'..'ヿ' } -> "ja"
    text.any { it in '가'..'힣' } -> "ko"
    text.any { it in '㐀'..'鿿' } -> ZH
    else -> "en"
}

internal data class Term(val site: String, val target: String, val kind: String, val canonical: String) {
    init {
        require(target in languages && kind in kinds && site.isNotBlank() && canonical.isNotBlank())
        require(site.length <= 200 && canonical.length <= 1000 && '\u0000' !in site && '\u0000' !in canonical)
    }
}

internal data class Layer(
    val value: String, val original: String, val language: String = inferLanguage(original),
    val slug: String? = null, val updated: Long = System.currentTimeMillis() / 1000,
    val created: Long = updated, val provider: String? = null, val providerId: String? = null,
    val protected: Boolean = false,
) {
    init {
        require(value.isNotBlank() && value.length <= 8000 && original.length <= 4000)
        require(language.length <= 50 && '\u0000' !in language && (slug?.length ?: 0) <= 2000)
    }
}

internal data class Entry(
    val term: Term, val builtIn: String? = null, val learned: Layer? = null, val user: Layer? = null,
) {
    val original get() = user?.original?.ifBlank { null } ?: learned?.original ?: term.canonical
    val updated get() = maxOf(learned?.updated ?: 0, user?.updated ?: 0)
    val source get() = when {
        user != null -> "user"
        builtIn != null && learned?.protected != true -> "builtin"
        else -> "api"
    }
    fun effective(text: String = original): String? {
        fun Layer.matches() = term.kind != "title" || term.site == HANIME || original.isBlank() ||
            normalize(original) == normalize(text)
        return user?.takeIf { it.matches() }?.value
            ?: learned?.takeIf { it.protected && it.matches() }?.value
            ?: builtIn ?: learned?.takeIf { it.matches() }?.value
    }
    fun merge(incoming: Entry, replace: Boolean): Entry {
        require(incoming.term == term)
        return copy(
            learned = if (replace) incoming.learned ?: learned else learned ?: incoming.learned,
            user = if (replace) incoming.user ?: user else user ?: incoming.user,
        )
    }
}

internal fun display(original: String, translation: String?, mode: String) = when {
    translation.isNullOrBlank() || mode == "originalOnly" -> original
    mode == "chineseOnly" -> translation
    else -> "$original | $translation"
}

internal object CatalogArchive {
    private const val FORMAT = "flule34-translation-catalog"
    private const val LIMIT = 10 * 1024 * 1024
    private const val MAX_ROWS = 100_000
    private fun timestamp(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
        isLenient = false
    }
    private fun JSONObject.field(name: String, limit: Int): String? = (opt(name) as? String)?.trim()
        ?.also { require(it.length <= limit) }?.ifEmpty { null }

    // A v3 file frames complete v2 documents, one per line, so the JSON tree stays bounded.
    private val header = "{\"format\":\"$FORMAT\",\"schemaVersion\":3,\"parts\":[\n".encodeUtf8()
    private const val PART_SIZE = 512 * 1024

    data class Preview(val users: Int, val learned: Int, val builtIns: Int, val digest: List<Byte>)

    fun parse(input: InputStream): List<Entry> = buildList { CatalogArchive.scan(input) { add(it) } }

    fun scan(input: InputStream, accept: (Entry) -> Unit = {}): Preview {
        var users = 0
        var learned = 0
        var builtIns = 0
        val digest = MessageDigest.getInstance("SHA-256")
        val source = DigestInputStream(input, digest).source().buffer()
        fun consume(bytes: ByteArray, part: Boolean) {
            for (item in decode(bytes, part)) {
                if (item.user != null) users++
                if (item.learned != null) learned++
                if (item.builtIn != null) builtIns++
                accept(item)
            }
        }
        if (!source.rangeEquals(0, header)) {
            require(!source.request(LIMIT + 1L))
            consume(source.readByteArray(), false)
        } else {
            source.skip(header.size.toLong())
            while (true) {
                val end = source.indexOf('\n'.code.toByte(), 0L, LIMIT + 2L)
                require(end > 0)
                val more = source.buffer[end - 1] == ','.code.toByte()
                val length = if (more) end - 1 else end
                require(length <= LIMIT)
                consume(source.readByteArray(length), true)
                source.skip(if (more) 2L else 1L)
                if (!more) break
            }
            require(source.readUtf8(2) == "]}" && source.exhausted())
        }
        return Preview(users, learned, builtIns, digest.digest().toList())
    }

    private fun decode(bytes: ByteArray, part: Boolean): List<Entry> {
        val root = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
        require(root.getString("format") == FORMAT)
        val legacy = when (root.get("schemaVersion")) { 1 -> true; 2 -> false; else -> error("schema") }
        val items = root.getJSONArray("entries")
        require(items.length() <= MAX_ROWS)
        if (part) require(!legacy && items.length() > 0)
        val parser = timestamp("yyyy-MM-dd'T'HH:mm:ssXXX")
        val fraction = Regex("\\.\\d+(?=Z|[+-])")
        fun seconds(value: String?) = value?.let {
            runCatching { parser.parse(it.replace(fraction, ""))?.time?.div(1000) }.getOrNull()
        }
        return buildList {
            for (i in 0 until items.length()) {
                val row = items.optJSONObject(i) ?: continue
                val kind = row.optString("kind").takeIf { it in kinds } ?: continue
                val canonical = row.field("canonicalName", 1000) ?: continue
                val text = row.field("sourceText", 4000) ?: continue
                val site = if (legacy) RULE else row.field("siteId", 200) ?: RULE
                val source = if (legacy) "en" else row.field("sourceLanguage", 50) ?: "und"
                require('\u0000' !in source)
                val target = if (legacy) ZH else languages.keys.first { it.equals(row.field("targetLanguage", 50), true) }
                val slug = row.field("videoSlug", 2000)
                fun layer(key: String): Layer? {
                    val item = row.optJSONObject(key) ?: return null
                    val value = item.field("translation", 8000) ?: return null
                    val updated = seconds(item.field("updatedAt", 100)) ?: System.currentTimeMillis() / 1000
                    // Older backups only have row metadata. An explicit null slug belongs to this layer.
                    val original = item.opt("sourceText") as? String ?: text
                    val language = item.opt("sourceLanguage") as? String ?: source
                    val layerSlug = if (item.has("videoSlug")) item.field("videoSlug", 2000) else slug
                    val prefix = item.field("providerName", MAX_PROVIDER_NAME)
                    val suffix = item.opt("providerNameSuffix") as? String
                    val provider = if (suffix == null) prefix else {
                        val raw = item.getString("providerName")
                        require(raw.length in (MAX_PROVIDER_NAME - 1)..MAX_PROVIDER_NAME)
                        raw + suffix
                    }
                    return Layer(value, original, language, layerSlug, updated, seconds(item.field("createdAt", 100)) ?: updated,
                        provider, item.field("providerId", 500), item.optBoolean("preferOverBuiltIn"))
                }
                add(Entry(Term(site, target, kind, canonical), layer("builtIn")?.value, layer("learned"), layer("userOverride")))
            }
            if (part) require(size == items.length())
        }
    }

    fun write(entries: Collection<Entry>, output: OutputStream, version: String) {
        prepare(entries, version).writeTo(output)
    }

    fun interface Prepared { fun writeTo(output: OutputStream) }

    // The caller holds an immutable catalog snapshot. Validate all rows before opening the
    // destination, then replay the snapshot without keeping a second copy of the archive.
    fun prepare(entries: Collection<Entry>, version: String): Prepared {
        val date = timestamp("yyyy-MM-dd'T'HH:mm:ss'Z'")
        val meta = JSONObject().put("format", FORMAT).put("schemaVersion", 2).put("appVersion", version)
            .put("exportedAt", date.format(Date()))
        val prefix = (meta.toString().dropLast(1) + ",\"entries\":[").encodeToByteArray()
        val suffix = "]}".encodeToByteArray()
        val overhead = prefix.size + suffix.size
        var size = overhead.toLong() + (entries.size - 1).coerceAtLeast(0)
        for (item in entries) {
            val length = encode(item, date).size
            require(length <= LIMIT - overhead)
            size += length
        }
        val multipart = size > LIMIT || entries.size > MAX_ROWS
        return Prepared { output ->
            if (multipart) output.write(header.toByteArray())
            output.write(prefix)
            var bytes = overhead
            var rows = 0
            for (item in entries) {
                val row = encode(item, date)
                if (multipart && rows > 0 && (rows == MAX_ROWS || bytes + 1 + row.size > PART_SIZE)) {
                    output.write(suffix)
                    output.write(",\n".encodeToByteArray())
                    output.write(prefix)
                    bytes = overhead
                    rows = 0
                }
                if (rows > 0) {
                    output.write(','.code)
                    bytes++
                }
                output.write(row)
                bytes += row.size
                rows++
            }
            output.write(suffix)
            if (multipart) output.write("\n]}".encodeToByteArray())
        }
    }

    private fun encode(item: Entry, date: SimpleDateFormat): ByteArray {
        val term = item.term
        require((item.builtIn?.length ?: 0) <= 8000)
        require((item.learned?.providerId?.length ?: 0) <= 500)
        val row = JSONObject().put("siteId", term.site).put("targetLanguage", term.target)
            .put("kind", term.kind).put("canonicalName", term.canonical).put("sourceText", item.original.ifBlank { term.canonical })
            .put("sourceLanguage", item.user?.language ?: item.learned?.language ?: "en")
            .put("videoSlug", item.user?.slug ?: item.learned?.slug)
        item.builtIn?.let { row.put("builtIn", JSONObject().put("translation", it)) }
        fun Layer.json() = JSONObject().put("translation", value).put("updatedAt", date.format(Date(updated * 1000)))
            .put("sourceText", original).put("sourceLanguage", language).put("videoSlug", slug ?: JSONObject.NULL)
        item.user?.let { row.put("userOverride", it.json()) }
        item.learned?.let {
            // Older readers accept only 500 UTF-16 units. Keep any legacy overflow losslessly.
            val prefix = it.provider?.providerPrefix()
            val suffix = it.provider?.takeIf { name -> name.length > MAX_PROVIDER_NAME }?.drop(prefix.orEmpty().length)
            row.put("learned", it.json().put("providerName", prefix).put("providerNameSuffix", suffix)
                .put("providerId", it.providerId)
                .put("createdAt", date.format(Date(it.created * 1000))).put("preferOverBuiltIn", it.protected))
        }
        return row.toString().encodeToByteArray()
    }
}
