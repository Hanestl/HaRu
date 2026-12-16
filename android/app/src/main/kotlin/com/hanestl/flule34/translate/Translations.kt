package com.hanestl.flule34.translate

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.JsonReader
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.database.sqlite.transaction
import com.hanestl.flule34.*
import com.hanestl.flule34.network.resolvePage
import com.hanestl.flule34.network.watchUrl
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.TimeUnit

private const val USER = "translation_overrides"
private const val API = "learned_translations"
private const val STATE = "built_in_translation_states"
private const val WHERE = "site_id=? AND target_language=? AND kind=? AND canonical_name=?"
private const val TARGET = "flule34.settings.translation_target_language"
private const val MODES = "flule34.settings.translation_display_modes"
private const val AUTOMATIC = "flule34.settings.automatic_translation_targets"
private val targets = mapOf("simplifiedChinese" to ZH, "english" to "en", "japanese" to "ja", "korean" to "ko")

internal data class Options(
    val target: String = "", val modes: Map<String, String> = emptyMap(),
    val automatic: Set<String> = emptySet(), val providers: List<Provider> = emptyList(),
) {
    fun language(locale: String) = target.ifEmpty { locale.takeIf { it in languages } ?: ZH }
    fun mode(kind: String) = modes[kind] ?: "bilingual"
}

// Keep identity equality for the published snapshot: comparing two full maps would scan the catalog.
internal class CatalogSnapshot(val rows: Map<Term, Entry>)

internal class CatalogIndex {
    private val rows = mutableStateMapOf<Term, Entry>()
    private val published = MutableStateFlow<CatalogSnapshot?>(null)
    val snapshots = published.asStateFlow()

    // Writers are serialized by Translations.lock. Only publish after the SQLite commit succeeds.
    fun load(initial: Map<Term, Entry>) {
        rows.clear()
        rows.putAll(initial)
        published.value = CatalogSnapshot(rows.toMap())
    }

    fun commit(changes: Map<Term, Entry>) {
        if (changes.isEmpty()) return
        for ((term, item) in changes) {
            if (item.builtIn == null && item.user == null && item.learned == null) rows.remove(term)
            else rows[term] = item
        }
        // SnapshotStateMap.toMap() returns the immutable backing map in O(1).
        published.value = CatalogSnapshot(rows.toMap())
    }

    // null means loading; a missing row is an editable, untranslated entry.
    private fun CatalogSnapshot.entry(term: Term) = rows[term] ?: Entry(term)
    fun current(term: Term) = snapshots.value?.entry(term)
    fun observe(term: Term) = snapshots.map { it?.entry(term) }.distinctUntilChanged()
}

// Ordered by failure time. Reads never extend a cooldown, and retries move to the back.
internal class TranslationCooldown(
    private val capacity: Int = 512,
    private val clockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) {
    private val failures = linkedMapOf<Term, Long>()
    init { require(capacity > 0) }

    private fun expire(now: Long) {
        val iterator = failures.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value < 60_000L) break
            iterator.remove()
        }
    }

    @Synchronized fun blocked(term: Term): Boolean {
        expire(clockMs())
        return term in failures
    }

    @Synchronized fun failed(term: Term) {
        val now = clockMs()
        expire(now)
        failures.remove(term)
        failures[term] = now
        if (failures.size > capacity) failures.remove(failures.keys.first())
    }

    @Synchronized fun succeeded(term: Term) { failures.remove(term) }
    @Synchronized fun clear() { failures.clear() }
}

internal class TranslationRequests(private val scope: CoroutineScope) {
    private class Request(val result: Deferred<String>, var waiters: Int = 0)
    private val active = mutableMapOf<Term, Request>()

    suspend fun share(term: Term, translate: suspend () -> String): String {
        val request = synchronized(active) {
            val pending = active[term]?.takeUnless { it.result.isCompleted }
                ?: Request(scope.async(start = CoroutineStart.LAZY) { translate() }).also { active[term] = it }
            pending.waiters++
            pending
        }
        try {
            return request.result.await()
        } finally {
            val last = synchronized(active) {
                request.waiters--
                if (request.waiters == 0 && active[term] === request) active.remove(term)
                request.waiters == 0
            }
            if (last) request.result.cancel()
        }
    }
}

internal class Translations private constructor(private val app: HaruApp) {
    companion object {
        @Volatile private var instance: Translations? = null
        fun get(context: Context): Translations = instance ?: synchronized(this) {
            instance ?: Translations(context.applicationContext as HaruApp).also { instance = it }
        }
    }
    private val prefs = app.prefs
    val router = Providers(prefs)
    val options = MutableStateFlow(Options(
        targets[prefs.getString(TARGET, "").orEmpty()].orEmpty(),
        prefs.getString(MODES, "").orEmpty().split(',').associate { it.substringBefore(':') to it.substringAfter(':') },
        prefs.getString(AUTOMATIC, "").orEmpty().split(',').filter { it in kinds }.toSet(), router.load(),
    ))
    val catalog = CatalogIndex()
    val failed = MutableStateFlow(false)
    private val lock = Mutex()
    private val cooldown = TranslationCooldown()
    private val slots = Semaphore(3)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = TranslationRequests(scope)
    init { load() }

    fun settings(value: Options) {
        prefs.edit().putString(TARGET, targets.entries.firstOrNull { it.value == value.target }?.key ?: "followInterface")
            .putString(MODES, kinds.joinToString(",") { "$it:${value.mode(it)}" })
            .putString(AUTOMATIC, value.automatic.joinToString(",")).apply()
        options.value = value
    }
    suspend fun changeProviders(list: List<Provider>, edited: Provider? = null, key: String = "", copy: Provider? = null) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                router.save(list, edited, key, copy)
                options.value = options.value.copy(providers = list)
                cooldown.clear()
            }
        }
    }

    fun load() {
        scope.launch {
            lock.withLock {
                failed.value = false
                try {
                    val map = mutableMapOf<Term, Entry>()
                    for ((kind, suffix) in listOf("tag" to "tags", "category" to "categories")) {
                        val path = "translations/rule34video_${suffix}_zh.json"
                        JsonReader(app.assets.open(path).bufferedReader()).use { rows ->
                            rows.beginObject()
                            while (rows.hasNext()) {
                                val key = normalize(rows.nextName())
                                val value = rows.nextString().trim()
                                if (value.isBlank() || key.isBlank() || normalize(value) == key) continue
                                val term = Term(RULE, ZH, kind, key)
                                map[term] = Entry(term, builtIn = value)
                            }
                            rows.endObject()
                        }
                    }
                    val db = app.store.readableDatabase
                    for (table in listOf(API, USER)) {
                        val source = if (table == API) {
                            ",t.created_at,t.provider_name,t.provider_id,s.protect_existing_learned FROM $API t " +
                                "LEFT JOIN $STATE s USING(site_id,target_language,kind,canonical_name)"
                        } else " FROM $USER t"
                        db.rawQuery("SELECT t.site_id,t.target_language,t.kind,t.canonical_name,t.translation,t.source_text," +
                            "t.source_language,t.video_slug,t.updated_at$source", null).use { c ->
                            while (c.moveToNext()) {
                                val term = runCatching { Term(c.getString(0), c.getString(1), c.getString(2), c.getString(3)) }
                                    .getOrNull() ?: continue
                                val item = map[term] ?: Entry(term)
                                val layer = runCatching {
                                    Layer(c.getString(4), c.getString(5).orEmpty(), c.getString(6), c.getString(7), c.getLong(8),
                                        if (table == API) c.getLong(9) else c.getLong(8),
                                        if (table == API) c.getString(10) else null, if (table == API) c.getString(11) else null,
                                        // A pre-existing learned translation wins when first added to a built-in pack.
                                        protected = table == API && (if (c.isNull(12)) item.builtIn != null else c.getInt(12) == 1))
                                }.getOrNull() ?: continue
                                map[term] = if (table == USER) item.copy(user = layer) else item.copy(learned = layer)
                            }
                        }
                    }
                    catalog.load(map)
                } catch (_: Exception) {
                    failed.value = true
                    catalog.load(emptyMap())
                }
            }
        }
    }

    private fun persist(db: SQLiteDatabase, term: Term, table: String, layer: Layer?) {
        val args = arrayOf(term.site, term.target, term.kind, term.canonical)
        if (layer == null) {
            db.delete(table, WHERE, args)
            if (table == API) db.delete(STATE, WHERE, args)
            return
        }
        val values = ContentValues().apply {
            put("site_id", term.site); put("target_language", term.target); put("source_language", layer.language)
            put("kind", term.kind); put("canonical_name", term.canonical); put("updated_at", layer.updated)
        }
        if (table == API) {
            val state = ContentValues(values).apply {
                put("introduced_pack_version", 1); put("protect_existing_learned", layer.protected)
            }
            db.replaceOrThrow(STATE, null, state)
            values.put("provider_name", layer.provider); values.put("provider_id", layer.providerId)
            values.put("created_at", layer.created)
        }
        values.put("source_text", layer.original); values.put("translation", layer.value); values.put("video_slug", layer.slug)
        db.replaceOrThrow(table, null, values)
    }

    private suspend fun modify(terms: List<Term>, change: (Entry, Int) -> Entry) = updateCatalog { update ->
        terms.forEachIndexed { index, term -> update(term) { change(it, index) } }
    }

    private suspend fun updateCatalog(block: ((Term, (Entry) -> Entry) -> Unit) -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(!failed.value)
            val current = checkNotNull(catalog.snapshots.value).rows
            val changes = mutableMapOf<Term, Entry>()
            val db = app.store.writableDatabase
            db.transaction {
                block { term, change ->
                    val before = changes[term] ?: current[term] ?: Entry(term)
                    val after = change(before)
                    if (before.learned != after.learned) persist(db, term, API, after.learned)
                    if (before.user != after.user) persist(db, term, USER, after.user)
                    if (after != before) changes[term] = after
                }
            }
            catalog.commit(changes)
        }
    }
    suspend fun edit(term: Term, layer: Layer?) = modify(listOf(term)) { item, _ -> item.copy(user = layer) }
    suspend fun clear(terms: List<Term>) = modify(terms) { item, _ -> item.copy(learned = null) }

    data class Import(val uri: Uri, val preview: CatalogArchive.Preview)

    suspend fun parse(uri: Uri) = withContext(Dispatchers.IO) {
        val preview = requireNotNull(app.contentResolver.openInputStream(uri)).use { CatalogArchive.scan(it) }
        Import(uri, preview)
    }

    suspend fun mergeArchive(archive: Import, replace: Boolean): Int {
        var count = 0
        updateCatalog { update ->
            val actual = requireNotNull(app.contentResolver.openInputStream(archive.uri)).use { stream ->
                CatalogArchive.scan(stream) { incoming ->
                    update(incoming.term) { item ->
                        if (incoming.user != null && (replace || item.user == null)) count++
                        if (incoming.learned != null && (replace || item.learned == null)) count++
                        item.merge(incoming, replace)
                    }
                }
            }
            // A changed document must roll back the entire merge, including earlier parts.
            require(actual == archive.preview)
        }
        return count
    }

    suspend fun export(uri: Uri, rows: Collection<Entry>) = withContext(Dispatchers.IO) {
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        val archive = CatalogArchive.prepare(rows, version)
        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).buffered().use { archive.writeTo(it) }
    }

    suspend fun online(term: Term, text: String, slug: String?, automatic: Boolean = false): String {
        if (automatic && (term.kind !in options.value.automatic || cooldown.blocked(term))) return text
        return requests.share(term) {
            slots.withPermit {
                if (automatic) {
                    if (term.kind !in options.value.automatic) return@withPermit text
                    catalog.current(term)?.effective(text)?.let { return@withPermit it }
                }
                if (term.target == "en" && (text.none { it.isLetter() } || text.all { it.code < 128 })) return@withPermit text
                for (p in options.value.providers.filter { it.enabled }) {
                    val answer = try { router.translate(p, text, term) } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { continue }
                    cooldown.succeeded(term)
                    if (term.target == "en" && answer == text) return@withPermit text
                    modify(listOf(term)) { item, _ ->
                        item.copy(learned = Layer(answer, text, slug = slug, provider = p.name, providerId = p.id,
                            protected = item.learned?.protected == true))
                    }
                    return@withPermit answer
                }
                currentCoroutineContext().ensureActive()
                cooldown.failed(term)
                error("Translation unavailable")
            }
        }
    }
}

internal data class TagSuggestion(val original: String, val translation: String, val matched: String = translation)
private data class TagMatch(val rank: Int, val source: Int, val tag: TagSuggestion)
private val tagOrder = compareBy<TagMatch>({ it.rank }, { it.source }, { it.tag.matched.length }, { it.tag.original })

private fun matchRank(value: String, query: String): Int? {
    val text = alias(value)
    return when {
        text == query -> 0
        text.startsWith(query) -> 1
        query in text -> 2
        else -> null
    }
}

internal fun tagSuggestions(
    entries: Collection<Entry>, site: Site, lang: String, query: String, job: Job? = null,
): List<TagSuggestion> {
    val q = alias(query)
    if (q.isEmpty()) return emptyList()
    val best = mutableMapOf<String, TagMatch>()
    for (entry in entries) {
        job?.ensureActive()
        val term = entry.term
        if (term.kind != "tag" || term.site != site.id || term.target != lang) continue
        fun consider(value: String?, source: Int) {
            val rank = matchRank(value ?: return, q) ?: return
            val original = entry.original.trim().ifEmpty { term.canonical }
            val tag = TagSuggestion(original, entry.effective() ?: value, value)
            val candidate = TagMatch(rank, source, tag)
            val current = best[term.canonical]
            if (current == null || tagOrder.compare(candidate, current) < 0) best[term.canonical] = candidate
        }
        consider(entry.user?.value, 0)
        consider(entry.builtIn, 1)
        consider(entry.learned?.value, 2)
    }
    job?.ensureActive()
    return best.values.sortedWith(tagOrder).take(8).map { it.tag }
}

internal data class TitleSuggestion(val video: Video, val translation: String)
internal data class LocalSuggestions(
    val tags: List<TagSuggestion> = emptyList(),
    val titles: List<TitleSuggestion> = emptyList(),
) {
    val isEmpty get() = tags.isEmpty() && titles.isEmpty()
}

private data class TitleMatch(val rank: Int, val source: Int, val id: String, val layer: Layer)
private val titleOrder = compareBy<TitleMatch>({ it.rank }, { it.source }, { it.id })
private val aliasSpaces = Regex("\\s+")
private fun alias(text: String) = text.trim().lowercase().replace(aliasSpaces, " ")

internal fun titleSuggestions(
    entries: Collection<Entry>, site: Site, lang: String, query: String, job: Job? = null,
): List<TitleSuggestion> {
    val q = alias(query)
    if (q.isEmpty()) return emptyList()
    val best = mutableMapOf<String, TitleMatch>()
    for (entry in entries) {
        job?.ensureActive()
        val term = entry.term
        if (term.kind != "title" || term.site != site.id || term.target != lang) continue
        val id = term.canonical
        if (!id.all { it in '0'..'9' }) continue
        fun consider(layer: Layer?, source: Int) {
            if (layer == null || layer.slug.isNullOrBlank()) return
            val slug = layer.slug.trim()
            if (site == Site.R34 && (slug.any { it in "/\\?#" } || slug.replace("%2e", ".", true) in listOf(".", ".."))) return
            val rank = matchRank(layer.value, q) ?: return
            val candidate = TitleMatch(rank, source, id, layer)
            val current = best[id]
            if (current == null || titleOrder.compare(candidate, current) < 0) best[id] = candidate
        }
        consider(entry.user, 0)
        consider(entry.learned, 1)
    }
    job?.ensureActive()
    return best.values.sortedWith(titleOrder).take(8).map { hit ->
        val url = when (site) {
            Site.HANIME -> watchUrl(site, hit.id)
            Site.R34 -> site.resolvePage("/video/${hit.id}/").newBuilder()
                .addEncodedPathSegment(requireNotNull(hit.layer.slug).trim()).addPathSegment("").build()
        }
        val original = hit.layer.original.trim().ifEmpty { hit.id }
        TitleSuggestion(Video(site, hit.id, original, url.toString()), hit.layer.value)
    }
}

internal class LocalSearch(private val catalog: CatalogIndex, options: Options, locale: String) {
    val language = options.language(locale)

    suspend fun matchingTitles(query: String): List<Video> = withContext(Dispatchers.Default) {
        val entries = catalog.snapshots.filterNotNull().first().rows.values
        titleSuggestions(entries, Site.R34, language, query, coroutineContext.job).map { it.video }
    }

    suspend fun suggestions(site: Site, query: String): LocalSuggestions = withContext(Dispatchers.Default) {
        if (query.isBlank()) return@withContext LocalSuggestions()
        val entries = catalog.snapshots.filterNotNull().first().rows.values
        val tags = tagSuggestions(entries, site, language, query, coroutineContext.job)
        LocalSuggestions(tags, titleSuggestions(entries, site, language, query, coroutineContext.job))
    }
}
