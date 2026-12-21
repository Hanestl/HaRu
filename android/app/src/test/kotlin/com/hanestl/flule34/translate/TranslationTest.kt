package com.hanestl.flule34.translate

import android.content.SharedPreferences
import com.hanestl.flule34.Site
import com.hanestl.flule34.feed.resolveLocalTag
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.detailUrl
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy

class TranslationTest {
    private val key = Term(RULE, ZH, "tag", "test tag")
    private val api = Layer("在线", "Test_Tag", updated = 1699999999L, created = 1600000000L,
        provider = "Example", providerId = "provider-1")
    private val user = Layer("用户", "Test_Tag", updated = 1700000000L)

    @Test fun alternateTagsPreferExactThenSourceAndKeepCurrentDisplay() {
        val entries = listOf(
            Entry(key, learned = api.copy(value = "北"), user = user.copy(value = "北方")),
            Entry(key.copy(canonical = "sky"), builtIn = "北"),
            Entry(key.copy(canonical = "wind"), user = Layer("北", "Wind")),
            Entry(key.copy(canonical = "far"), builtIn = "远北"),
            Entry(key.copy(canonical = "north"), builtIn = "北方"),
            Entry(key.copy(site = HANIME), user = user.copy(value = "北")),
            Entry(key.copy(target = "ja"), builtIn = "北"),
            Entry(key.copy(kind = "category"), builtIn = "北"),
        )
        val tags = tagSuggestions(entries, Site.R34, ZH, " 北 ")
        assertEquals(listOf("Wind", "sky", "Test_Tag", "north", "far"), tags.map { it.original })
        assertEquals(TagSuggestion("Test_Tag", "北方", "北"), tags[2])
        assertTrue(tagSuggestions(entries, Site.R34, ZH, " ").isEmpty())
        val many = (10..20).map { Entry(key.copy(canonical = "$it"), builtIn = "North  ${it}x") }
        assertEquals(8, tagSuggestions(many, Site.R34, ZH, "NORTH  1").size)
    }

    @Test fun onlyExactRuleTagsOpenCollectionsAndCancellationNeverSubmits() = kotlinx.coroutines.runBlocking {
        val hit = DiscoveryItem("1", "North   Star", "/tags/1/", "tag")
        val original = "north_star"
        assertEquals(hit, resolveLocalTag(Site.R34, original) {
            listOf(hit.copy(kind = "model"), hit.copy(title = "North Star Two"), hit)
        })
        assertNull(resolveLocalTag(Site.R34, original) { listOf(hit.copy(title = "North")) })
        assertNull(resolveLocalTag(Site.R34, original) { error("offline") })
        assertNull(resolveLocalTag(Site.HANIME, original) { throw AssertionError("Unexpected cross-site lookup") })
        try {
            resolveLocalTag(Site.R34, original) { throw kotlinx.coroutines.CancellationException() }
            fail("Cancelled lookup fell back to search")
        } catch (_: kotlinx.coroutines.CancellationException) {
            // Expected when the search has been replaced.
        }
    }

    @Test fun titleMatchesRankByAliasThenSourceAndPreserveWinningRoute() {
        fun entry(id: String, api: String, user: String? = null) = Entry(Term(RULE, ZH, "title", id),
            learned = Layer(api, "Original $id", slug = "source-$id"),
            user = user?.let { Layer(it, "Edited $id", slug = "edited-$id") })
        val entries = listOf(entry("1", "The North"), entry("2", "North star"),
            entry("3", "NORTH", "North wind"), entry("4", "North", " North "), entry("5", "Sky", "North shore"))
        val results = titleSuggestions(entries, Site.R34, ZH, " north ")
        assertEquals(listOf("4", "3", "5", "2", "1"), results.map { it.video.id })
        assertEquals("Edited 4", results.first().video.title)
        assertEquals("NORTH", results[1].translation)
        assertEquals("/video/3/source-3/", detailUrl(results[1].video).encodedPath)
        assertEquals("/video/4/edited-4/", detailUrl(results.first().video).encodedPath)
        assertTrue(titleSuggestions(entries, Site.R34, ZH, "  ").isEmpty())
    }

    @Test fun titlesStayWithinSiteLanguageAndLimitAndUseNumericHanimeRoutes() {
        val term = Term(HANIME, ZH, "title", "55")
        val layer = Layer("北方", "", slug = "watch?v=55")
        val entries = listOf(Entry(term, user = layer), Entry(term.copy(target = "ja"), user = layer),
            Entry(term.copy(kind = "tag"), learned = layer), Entry(term.copy(canonical = "56"), user = layer.copy(slug = null)))
        val hits = titleSuggestions(entries, Site.HANIME, ZH, "北")
        assertEquals(listOf("55", "56"), hits.map { it.video.id })
        assertEquals("${Site.HANIME.base}/watch?v=56", hits.last().video.url)
        val hit = hits.first()
        assertEquals("55", hit.video.title)
        assertEquals("${Site.HANIME.base}/watch?v=55", hit.video.url)
        assertTrue(titleSuggestions(entries, Site.R34, ZH, "北").isEmpty())
        assertTrue(titleSuggestions(entries, Site.HANIME, "en", "北").isEmpty())
        val rows = (10..20).reversed().map { Entry(term.copy(site = RULE, canonical = "$it"), user = layer.copy(slug = "item")) }
        assertEquals((10..17).map { "$it" }, titleSuggestions(rows, Site.R34, ZH, "北").map { it.video.id })
        assertTrue(titleSuggestions(listOf(Entry(term.copy(site = RULE), user = layer.copy(slug = "%2E."))),
            Site.R34, ZH, "北").isEmpty())
    }

    @Test fun providerAutoScrollUsesOnlyEdgesAndCapsSpeedOutsideViewport() {
        assertEquals(0f, providerEdgeSpeed(50f, 100, 20f), 0f)
        assertEquals(0f, providerEdgeSpeed(80f, 100, 20f), 0f)
        assertEquals(-.5f, providerEdgeSpeed(10f, 100, 20f), .001f)
        assertEquals(.5f, providerEdgeSpeed(90f, 100, 20f), .001f)
        assertEquals(-1f, providerEdgeSpeed(-40f, 100, 20f), 0f)
        assertEquals(1f, providerEdgeSpeed(130f, 100, 20f), 0f)
        assertEquals(0f, providerEdgeSpeed(10f, 20, 56f), 0f)
        assertEquals(0f, providerEdgeSpeed(0f, 0, 56f), 0f)
    }

    @Test fun providerDragCrossesEachNeighborAtItsOwnMidpoint() {
        val heights = intArrayOf(80, 120, 60)
        assertEquals(0, providerDestination(heights, 0, 59f))
        assertEquals(1, providerDestination(heights, 0, 60f))
        assertEquals(1, providerDestination(heights, 0, 149f))
        assertEquals(2, providerDestination(heights, 0, 150f))
        assertEquals(1, providerDestination(heights, 2, -159f))
        assertEquals(0, providerDestination(heights, 2, -160f))
    }

    @Test fun providerDragStaysWithinMeasuredRows() {
        val heights = intArrayOf(72, 84, 0, 80)
        assertEquals(-1, providerDestination(heights, -1, 20f))
        assertEquals(1, providerDestination(heights, 1, 0f))
        assertEquals(1, providerDestination(heights, 0, 1000f))
        assertEquals(0, providerDestination(heights, 1, -1000f))
        assertEquals(3, providerDestination(heights, 3, 1000f))
    }

    @Test fun normalizeAndRenderWithoutLosingIdenticalResults() {
        assertEquals(key.canonical, normalize("  Test__  TAG "))
        assertEquals("原文 | 原文", display("原文", "原文", "bilingual"))
        assertEquals("Test", display("Test", "测试", "originalOnly"))
        assertEquals("测试", display("Test", "测试", "chineseOnly"))
        assertEquals("Test", display("Test", null, "chineseOnly"))
        assertEquals("ja", inferLanguage("日本語です"))
        assertEquals("ko", inferLanguage("한글"))
        assertEquals(ZH, inferLanguage("中文"))
    }

    @Test fun preserveLayerPrecedenceAndLanguageBoundaries() {
        val item = Entry(key, "内置", api, user)
        assertEquals("用户", item.effective())
        assertEquals("内置", item.copy(user = null).effective())
        assertEquals("在线", item.copy(user = null, learned = api.copy(protected = true)).effective())
        assertEquals("在线", item.copy(user = null, builtIn = null).effective())
        assertNotEquals(key, key.copy(target = "ja"))
        assertNotEquals(key, key.copy(site = HANIME))
        assertNotEquals(key, key.copy(kind = "category"))
    }

    @Test fun titleChangesInvalidateOnlyRuleTitles() {
        val title = Entry(key.copy(kind = "title", canonical = "123"), learned = api)
        assertNull(title.effective("Changed"))
        assertEquals("在线", title.effective("TEST TAG"))
        assertEquals("在线", title.copy(term = title.term.copy(site = HANIME)).effective("Changed"))
    }

    @Test fun mergeIgnoresExternalBuiltInsAndOnlyReplacesPresentLayers() {
        val local = Entry(key, "内置", user = user)
        val incoming = Entry(key, "外部", api, user.copy(value = "另一条"))
        assertEquals(local.copy(learned = api), local.merge(incoming, replace = false))
        assertEquals(incoming.copy(builtIn = "内置"), local.merge(incoming, replace = true))
        assertEquals(user, local.merge(incoming.copy(user = null), true).user)
        assertNull(Entry(key).merge(incoming, true).builtIn)
    }

    @Test fun archiveRoundTripPreservesMetadataAndLegacyFormat() {
        val row = Entry(key, "内置", api.copy(protected = true), user)
        val bytes = ByteArrayOutputStream()
        CatalogArchive.write(listOf(row), bytes, "1.0")
        val root = JSONObject(bytes.toString("UTF-8"))
        assertEquals(2, root.getInt("schemaVersion"))
        assertEquals(listOf(row), CatalogArchive.parse(bytes.toByteArray().inputStream()))
        val legacy = root.put("schemaVersion", 1)
        val item = legacy.getJSONArray("entries").getJSONObject(0)
        item.remove("siteId"); item.remove("targetLanguage"); item.remove("sourceLanguage")
        val decoded = CatalogArchive.parse(legacy.toString().byteInputStream()).single()
        assertEquals(key, decoded.term)
        assertEquals("en", decoded.user?.language)
    }

    @Test fun archiveRoundTripKeepsEachTitleLayerAndItsMissingRoute() {
        val title = Term(RULE, ZH, "title", "123")
        val learned = api.copy(original = "Original", language = "en", slug = "original-123")
        val edited = user.copy(original = "編集済み", language = "ja", slug = "edited-123")
        val rows = listOf(
            Entry(title, learned = learned, user = edited),
            Entry(title.copy(canonical = "124"), learned = learned.copy(slug = null), user = edited),
            Entry(title.copy(canonical = "125"), learned = learned, user = edited.copy(original = "", slug = null)),
        )
        val bytes = ByteArrayOutputStream()
        CatalogArchive.write(rows, bytes, "1.0")
        val decoded = CatalogArchive.parse(bytes.toByteArray().inputStream())
        assertEquals(rows, decoded)
        assertEquals(learned.value, decoded.first().effective("Original"))
        assertEquals(edited.value, decoded.first().effective("編集済み"))
    }

    @Test fun archiveReadsSharedMetadataFromOlderRows() {
        val row = JSONObject().put("kind", "title").put("canonicalName", "123").put("targetLanguage", ZH)
            .put("sourceText", "Shared").put("sourceLanguage", "ko").put("videoSlug", "shared-123")
            .put("learned", JSONObject().put("translation", api.value))
            .put("userOverride", JSONObject().put("translation", user.value))
        val root = JSONObject().put("format", "flule34-translation-catalog").put("entries", JSONArray().put(row))
        for (version in 1..2) {
            root.put("schemaVersion", version)
            val decoded = CatalogArchive.parse(root.toString().byteInputStream()).single()
            for (layer in listOf(checkNotNull(decoded.learned), checkNotNull(decoded.user))) {
                assertEquals("Shared", layer.original)
                assertEquals(if (version == 1) "en" else "ko", layer.language)
                assertEquals("shared-123", layer.slug)
            }
        }
    }

    @Test fun invalidArchivesAreRejectedBeforeImport() {
        val item = JSONObject().put("kind", "tag").put("canonicalName", "tag").put("sourceText", "Tag")
            .put("targetLanguage", "fr")
        val root = JSONObject().put("format", "flule34-translation-catalog").put("schemaVersion", 2)
            .put("entries", JSONArray().put(item))
        fun invalid() { assertThrows(Exception::class.java) { CatalogArchive.parse(root.toString().byteInputStream()) } }
        invalid()
        item.put("targetLanguage", ZH).put("siteId", "invalid\u0000key")
        invalid()
        item.put("siteId", RULE).put("canonicalName", "x".repeat(1001))
        invalid()
        item.put("canonicalName", "tag"); root.put("schemaVersion", 3)
        invalid()
        assertThrows(IllegalArgumentException::class.java) { CatalogArchive.parse(ByteArray(10 * 1024 * 1024 + 1).inputStream()) }
    }

    private fun preferences(values: MutableMap<String, String>): SharedPreferences {
        val types = arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
        return Proxy.newProxyInstance(javaClass.classLoader, types) { proxy, method, args ->
            when (method.name) {
                "getString" -> values[args[0] as String] ?: args[1]
                "contains" -> values.containsKey(args[0] as String)
                "edit" -> proxy
                "putString" -> proxy.also { values[args[0] as String] = args[1] as String }
                "remove" -> proxy.also { values.remove(args[0] as String) }
                "apply" -> null
                "commit" -> true
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    @Test fun rejectedCachedOptionFallsBackOnceAndRemembersPlainRequest() = runBlocking {
        val values = mutableMapOf<String, String>()
        val p = Provider(protocol = Protocol.openAiResponses, model = "sample")
        val attempts = mutableListOf<String>()
        var outage = false
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            val effort = JSONObject(buffer.readUtf8()).optJSONObject("reasoning")?.getString("effort").orEmpty()
            attempts.add(effort)
            val code = when {
                outage -> 503
                attempts.size == 1 || effort.isEmpty() -> 200
                effort == "none" -> 400
                else -> 422
            }
            val body = if (code == 200) """{"output_text":"译文"}""" else "unsupported reasoning option"
            Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code).message("test").body(body.toResponseBody()).build()
        }.build()
        val router = Providers(preferences(values), client)
        suspend fun translate() = router.translate(p, "test", key, "test")
        assertEquals("译文", translate())
        assertEquals("none", values[p.profile])
        outage = true
        assertTrue(runCatching { translate() }.exceptionOrNull() is IllegalStateException)
        assertEquals("none", values[p.profile])
        outage = false
        assertEquals("译文", translate())
        assertEquals("", values[p.profile])
        assertEquals("译文", translate())
        assertEquals(listOf("none", "none", "none", "low", "", ""), attempts)
    }

    @Test fun newNamesAreBoundedAndLegacyNamesSurviveLearningAndArchiveRoundTrip() {
        val valid = Provider(protocol = Protocol.myMemory, name = "名".repeat(500))
        val values = mutableMapOf<String, String>()
        val router = Providers(preferences(values))
        router.save(listOf(valid), valid, "", null)
        val legacy = valid.copy(name = "名".repeat(499) + "🌐")
        assertThrows(IllegalArgumentException::class.java) { router.save(listOf(legacy), legacy, "", null) }
        assertEquals(valid, router.load().single())
        values["flule34.translation.providers.v1"] = JSONArray().put(legacy.json()).toString()
        val original = router.load().single()
        val duplicate = original.duplicate()
        assertTrue(duplicate.name.length <= 500 && duplicate.name.endsWith(" (2)"))
        router.save(listOf(original, duplicate), duplicate, "", original)
        assertEquals(legacy, router.load().first())
        val rows = listOf(Entry(key, learned = api.copy(provider = original.name), user = user),
            Entry(key.copy(canonical = "other"), learned = api.copy(provider = valid.name)))
        val bytes = ByteArrayOutputStream().apply { CatalogArchive.write(rows, this, "1.0") }.toByteArray()
        val learned = JSONObject(bytes.decodeToString()).getJSONArray("entries").getJSONObject(0).getJSONObject("learned")
        assertEquals("名".repeat(499), learned.getString("providerName"))
        assertEquals(rows, CatalogArchive.parse(bytes.inputStream()))
    }

    @Test fun multipartArchiveRoundTripsMergedUtf8LayersAndChecksPreview() {
        val entry = Entry(key, "内置", learned = api.copy(value = "字".repeat(8000), protected = true), user = user)
        val rows = List(450) { entry.copy(term = key.copy(canonical = "tag $it")) }
        val output = ByteArrayOutputStream()
        CatalogArchive.write(rows, output, "1.0")
        val bytes = output.toByteArray()
        assertTrue(bytes.size > 10 * 1024 * 1024)
        val preview = CatalogArchive.scan(bytes.inputStream())
        assertEquals(rows.size, preview.users)
        assertEquals(rows.size, preview.learned)
        assertEquals(rows.size, preview.builtIns)
        var index = 0
        val restored = CatalogArchive.scan(bytes.inputStream()) { assertEquals(rows[index++], it) }
        assertEquals(rows.size, index)
        assertEquals(preview, restored)
        assertThrows(Exception::class.java) { CatalogArchive.scan(bytes.inputStream(0, bytes.size - 1)) }
    }

    @Test fun multipartArchivePreservesEveryRowOverLegacyLimit() {
        val rows = object : AbstractList<Entry>() {
            override val size = 100_001
            override fun get(index: Int) = Entry(key.copy(canonical = "tag $index"), builtIn = "标签")
        }
        val output = Buffer()
        CatalogArchive.write(rows, output.outputStream(), "1.0")
        var index = 0
        val preview = CatalogArchive.scan(output.inputStream()) { assertEquals(rows[index++], it) }
        assertEquals(rows.size, index)
        assertEquals(rows.size, preview.builtIns)
    }

    @Test fun archiveValidatesLateRowsBeforeWritingAnythingAndKeepsSmallFilesV2() {
        val output = ByteArrayOutputStream()
        val entry = Entry(key, learned = api.copy(value = "字".repeat(8000)))
        val invalid = Entry(key, learned = api.copy(providerId = "x".repeat(501)))
        assertThrows(IllegalArgumentException::class.java) {
            CatalogArchive.write(List(450) { entry } + invalid, output, "1.0")
        }
        assertEquals(0, output.size())
        CatalogArchive.write(listOf(entry), output, "1.0")
        assertEquals(2, JSONObject(output.toString("UTF-8")).getInt("schemaVersion"))
        assertEquals(entry, CatalogArchive.parse(output.toByteArray().inputStream()).single())
    }

    @Test fun catalogCommitsPreserveSnapshotsAndOnlyEmitChangedTerms() = runBlocking {
        val index = CatalogIndex()
        val other = key.copy(canonical = "other")
        val saved = Entry(key, user = user)
        val observed = mutableListOf<Entry?>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            index.observe(key).collect { observed.add(it) }
        }
        index.load(mapOf(key to saved))
        yield()
        val old = checkNotNull(index.snapshots.value)
        val unrelated = Entry(other, learned = api)
        index.commit(mapOf(other to unrelated))
        yield()
        index.commit(mapOf(key to Entry(key)))
        yield()
        watcher.cancelAndJoin()
        assertEquals(listOf(null, saved, Entry(key)), observed)
        assertEquals(mapOf(key to saved), old.rows)
        assertEquals(mapOf(other to unrelated), index.snapshots.value?.rows)
    }

    @Test fun deletingOnlyApiTranslationSuppressesAutomaticUntilRedisplayButAllowsManual() = runTest {
        val index = CatalogIndex()
        val saved = Entry(key, learned = api)
        index.load(mapOf(key to saved))
        val calls = mutableListOf<Boolean>()
        fun display() = TranslationDisplay(index, key) { automatic ->
            calls.add(automatic)
            index.commit(mapOf(key to saved))
            api.value
        }
        val current = display()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            current.entries.collect { entry ->
                if (entry != null && entry.effective(api.original) == null) current.automatic()
            }
        }
        index.commit(mapOf(key to Entry(key)))
        delay(1_000) // Virtual time, past the automatic translation debounce.
        assertTrue(calls.isEmpty())
        assertEquals(Entry(key), index.current(key))
        assertEquals(api.value, current.manual())
        assertEquals(listOf(false), calls)
        assertEquals(saved, index.current(key))
        watcher.cancelAndJoin()

        index.commit(mapOf(key to Entry(key)))
        val next = display()
        val request = launch { next.automatic() }
        delay(349)
        assertEquals(listOf(false), calls)
        request.join()
        assertEquals(listOf(false, true), calls)
        assertEquals(saved, index.current(key))
    }

    @Test fun deletingNewlyLearnedTranslationStopsPendingAutomaticRequest() = runTest {
        val index = CatalogIndex()
        index.load(emptyMap())
        val current = TranslationDisplay(index, key) { fail("Deleted translation was requested again"); api.value }
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { current.entries.collect { } }
        val request = launch { current.automatic() }
        delay(100)
        index.commit(mapOf(key to Entry(key, learned = api)))
        delay(100)
        index.commit(mapOf(key to Entry(key)))
        request.join()
        watcher.cancelAndJoin()
        assertEquals(Entry(key), index.current(key))
    }

    @Test fun cooldownExpiresFromLastFailureAndEvictsOldestWithoutExtendingOnRead() {
        var now = 0L
        val cooldown = TranslationCooldown(2) { now }
        val b = key.copy(target = "ja")
        val c = key.copy(site = HANIME)
        cooldown.failed(key)
        now = 100L
        cooldown.failed(b)
        assertTrue(cooldown.blocked(key))
        cooldown.failed(c)
        assertFalse(cooldown.blocked(key))
        now += 5_000L
        cooldown.failed(b)
        now = 60_099L
        assertTrue(cooldown.blocked(c))
        now++
        assertFalse(cooldown.blocked(c))
        assertTrue(cooldown.blocked(b))
        now += 5_000L
        assertFalse(cooldown.blocked(b))
    }

    @Test fun manualSuccessClearsOnlyItsOwnFailureAndConfigChangeClearsAll() {
        val cooldown = TranslationCooldown()
        val other = key.copy(target = "ja")
        cooldown.failed(key)
        cooldown.failed(other)
        cooldown.succeeded(key)
        assertFalse(cooldown.blocked(key))
        assertTrue(cooldown.blocked(other))
        cooldown.clear()
        assertFalse(cooldown.blocked(other))
    }

    @Test fun simultaneousRequestsShareTheAnswerAndSurviveOneCancellation() = runBlocking {
        val requests = TranslationRequests(this)
        val answer = CompletableDeferred<String>()
        var calls = 0
        fun request() = async(start = CoroutineStart.UNDISPATCHED) {
            requests.share(key) { calls++; answer.await() }
        }
        val first = request()
        val second = request()
        val third = request()
        first.cancelAndJoin()
        assertEquals("別", requests.share(key.copy(target = "ja")) { "別" })
        answer.complete("译文")
        assertEquals("译文", second.await())
        assertEquals("译文", third.await())
        assertEquals(1, calls)
        assertEquals("刷新", requests.share(key) { "刷新" })
    }

    @Test fun sharedFailureReachesEveryWaiterAndAllowsRetry() = runBlocking {
        supervisorScope {
            val requests = TranslationRequests(this)
            var calls = 0
            fun request() = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { requests.share(key) { calls++; error("offline") } }.exceptionOrNull()
            }
            val first = request()
            val second = request()
            assertEquals("offline", first.await()?.message)
            assertEquals("offline", second.await()?.message)
            assertEquals(1, calls)
            assertEquals("重试", requests.share(key) { "重试" })
        }
    }

    @Test fun cancellingTheLastWaiterCancelsTheProvider() = runBlocking {
        val requests = TranslationRequests(this)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val waiter = launch {
            requests.share(key) {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        started.await()
        waiter.cancelAndJoin()
        withTimeout(5000) { stopped.await() }
        assertEquals("重试", requests.share(key) { "重试" })
    }

    @Test fun providerUrlsAndCredentialScope() {
        val p = Provider(model = "sample")
        assertEquals("https://api.deepseek.com/chat/completions", p.url())
        assertEquals("https://api.deepseek.com/models", Provider(protocol = Protocol.anthropicMessages).url(true))
        assertEquals("https://api.deepseek.com/anthropic/v1/messages", Provider(protocol = Protocol.anthropicMessages).url())
        assertEquals("https://api-free.deepl.com/v2/translate", Provider(protocol = Protocol.deepL).url())
        assertEquals("https://api.mymemory.translated.net/get", Provider(protocol = Protocol.myMemory).url())
        assertNotEquals(p.scope, p.copy(protocol = Protocol.openAiResponses).scope)
        assertNotEquals(p.scope, p.copy(baseUrl = "https://example.com").scope)
        assertEquals(p.scope, p.copy(baseUrl = p.baseUrl + "/").scope)
        assertThrows(IllegalArgumentException::class.java) { p.copy(baseUrl = "http://example.com").url() }
        assertFalse(p.json().has("apiKey"))
    }

    @Test fun removeFormattingAndAvoidPersistingCommentary() {
        assertEquals("测试", cleanAnswer("```text\n测试\n```", "Test"))
        assertEquals("测试", cleanAnswer(JSONObject().put("translation", "测试").toString(), "Test"))
        assertEquals("Test", cleanAnswer("Already in English.\n\nTest", "Test"))
        assertThrows(IllegalArgumentException::class.java) { cleanAnswer("The translation is Test", "测试") }
    }
}
