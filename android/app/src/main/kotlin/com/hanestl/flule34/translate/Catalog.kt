package com.hanestl.flule34.translate

import org.json.JSONObject
import java.io.ByteArrayOutputStream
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

    fun parse(input: InputStream): List<Entry> {
        var bytes = ByteArray(8192)
        var size = 0
        while (true) {
            if (size == bytes.size) bytes = bytes.copyOf(minOf(bytes.size * 2, LIMIT + 1))
            val n = input.read(bytes, size, bytes.size - size)
            if (n < 0) break
            require(n > 0 && size + n <= LIMIT)
            size += n
        }
        val root = JSONObject(bytes.decodeToString(0, size, throwOnInvalidSequence = true).removePrefix("\uFEFF"))
        require(root.getString("format") == FORMAT)
        val legacy = when (root.get("schemaVersion")) { 1 -> true; 2 -> false; else -> error("schema") }
        val items = root.getJSONArray("entries")
        require(items.length() <= MAX_ROWS)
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
        }
    }

    fun write(entries: Collection<Entry>, output: OutputStream, version: String) {
        prepare(entries, version).writeTo(output)
    }

    // Validate UTF-8 bytes before opening (and potentially truncating) the destination.
    fun prepare(entries: Collection<Entry>, version: String): ByteArrayOutputStream {
        require(entries.size <= MAX_ROWS)
        val bytes = object : ByteArrayOutputStream(8192) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                require(len <= LIMIT - size())
                super.write(b, off, len)
            }
        }
        val date = timestamp("yyyy-MM-dd'T'HH:mm:ss'Z'")
        val meta = JSONObject().put("format", FORMAT).put("schemaVersion", 2).put("appVersion", version)
            .put("exportedAt", date.format(Date()))
        val writer = bytes.bufferedWriter(Charsets.UTF_8)
        writer.write(meta.toString().dropLast(1) + ",\"entries\":[")
        entries.forEachIndexed { index, item ->
            if (index > 0) writer.write(",")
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
            writer.write(row.toString())
        }
        writer.write("]}")
        writer.close()
        return bytes
    }
}
