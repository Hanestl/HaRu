package com.hanestl.flule34

import com.hanestl.flule34.feed.ContentOrientation
import org.junit.Assert.*
import org.junit.Test

class NativeMigrationTest {
    @Test fun orderDragKeepsOvershootUntilPointerReturnsInsideTheList() {
        val height = 56f
        for (distance in listOf(280f, 224f, 168f)) {
            assertEquals(168f, orderDragOffset(0, 4, distance, height), 0f)
            assertEquals(3, orderDragTarget(0, 4, distance, height))
            assertEquals(-168f, orderDragOffset(3, 4, -distance, height), 0f)
            assertEquals(0, orderDragTarget(3, 4, -distance, height))
        }
        assertEquals(2, orderDragTarget(0, 4, 130f, height))
        assertEquals(1, orderDragTarget(3, 4, -130f, height))
    }

    @Test fun orderDragUsesSymmetricThresholdsAndIgnoresMissingRows() {
        assertEquals(0, orderDragTarget(1, 3, -28f, 56f))
        assertEquals(2, orderDragTarget(1, 3, 28f, 56f))
        assertEquals(1, orderDragTarget(1, 3, -27f, 56f))
        assertEquals(1, orderDragTarget(1, 3, 27f, 56f))
        assertEquals(-1, orderDragTarget(-1, 0, 100f, 56f))
        assertEquals(0, orderDragTarget(0, 1, 100f, 56f))
    }

    @Test fun invalidLayoutsUseIndependentFlutterDefaults() {
        for (value in listOf(null, -1, 0, 3, Int.MAX_VALUE, "2", 1L, true)) {
            assertEquals(1, LayoutColumns.VIDEO.resolve(value))
            assertEquals(2, LayoutColumns.SUBSCRIPTIONS.resolve(value))
        }
    }

    @Test fun displayAndListsAgreeOnBothMigratedLayouts() {
        for (video in 1..2) for (subscriptions in 1..2) {
            val settings = importedSettings(mapOf(
                "video_layout" to if (video == 1) "singleColumn" else "doubleColumn",
                "subscription_layout" to if (subscriptions == 1) "singleColumn" else "doubleColumn",
            ))
            assertEquals(video, LayoutColumns.VIDEO.resolve(settings[LayoutColumns.VIDEO.key]))
            assertEquals(subscriptions, LayoutColumns.SUBSCRIPTIONS.resolve(settings[LayoutColumns.SUBSCRIPTIONS.key]))
        }
    }

    @Test fun legacyPlaybackAndLayout() {
        val settings = importedSettings(mapOf("loop_playback" to false, "playback_quality" to "p720",
            "language" to "simplifiedChinese", "video_layout" to "doubleColumn", "save_search_history" to false))
        assertEquals("720p", settings["quality"])
        assertEquals(2, settings["columns"])
        assertEquals("zh", settings["language"])
        assertEquals(false, settings["loop"])
        assertEquals(false, settings["saveSearchHistory"])
    }

    @Test fun legacyAmoledAndAutomaticKeepTheirOriginalMeaning() {
        val migrated = importedSettings(mapOf("theme" to "amoled", "playback_quality" to "automatic",
            "download_quality" to "automatic"))
        assertEquals("dark", migrated["theme"])
        assertEquals("1080p", migrated["quality"])
        assertEquals("1080p", migrated["downloadQuality"])
        assertEquals("auto", importedSettings(mapOf("download_quality" to "highest"))["downloadQuality"])
        for (theme in listOf("light", "dark", "system")) {
            assertEquals(theme, importedSettings(mapOf("theme" to theme))["theme"])
        }
        assertFalse(importedSettings(mapOf("theme" to "unknown")).containsKey("theme"))
    }

    @Test fun legacyDownloadQualityIsSeparateFromPlayback() {
        val old = mapOf("playback_quality" to "p1080", "download_quality" to "p480", "ask_download_quality" to false)
        val result = importedSettings(old)
        assertEquals("480p", result["downloadQuality"])
        assertEquals(false, result["askDownloadQuality"])
        assertEquals("1080p", result["quality"])
        assertEquals("auto", importedSettings(emptyMap())["downloadQuality"])
        assertEquals(true, importedSettings(emptyMap())["askDownloadQuality"])
    }

    @Test fun unsupportedLegacyOptionsUseFlutterDefaults() {
        val settings = importedSettings(mapOf("network_playback_policy" to "unsupported",
            "fullscreen_orientation" to "portrait", "update_channel" to "beta"))
        assertEquals("automatic", settings["networkPlaybackPolicy"])
        assertEquals("landscape", settings["fullscreenOrientation"])
        assertEquals("stable", settings["updateChannel"])
        for (policy in listOf("automatic", "alwaysDefault", "dataSaver")) {
            val valid = importedSettings(mapOf("network_playback_policy" to policy,
                "fullscreen_orientation" to "device", "update_channel" to "prerelease"))
            assertEquals(policy, valid["networkPlaybackPolicy"])
            assertEquals("device", valid["fullscreenOrientation"])
            assertEquals("prerelease", valid["updateChannel"])
        }
    }

    @Test fun legacyDownloadLimitsAreNormalizedBeforeStorage() {
        for ((raw, expected) in mapOf("0" to "1", " 3 " to "3", "8" to "4", "unknown" to "2")) {
            val settings = importedSettings(mapOf("download_concurrent_tasks" to raw))
            assertEquals(expected, settings["flule34.settings.download_concurrent_tasks"])
        }
    }

    @Test fun wrongLegacyTypesAreNotCopiedIntoTypedPreferences() {
        val settings = importedSettings(mapOf("theme" to true, "autoplay" to "true",
            "loop_playback" to 1, "background_playback" to "false", "save_search_history" to 0))
        assertEquals(false, settings["autoplay"])
        assertEquals(true, settings["loop"])
        assertFalse(settings.containsKey("theme"))
        assertFalse(settings.containsKey("background"))
        assertFalse(settings.containsKey("saveSearchHistory"))
    }

    @Test fun subscriptionLayoutIsIndependentOfVideoLayout() {
        val settings = importedSettings(mapOf("subscription_layout" to "singleColumn", "video_layout" to "doubleColumn"))
        assertEquals(1, settings["subscriptionColumns"])
        assertEquals(2, settings["columns"])
        for (value in listOf("doubleColumn", "unknown", false)) {
            assertEquals(2, importedSettings(mapOf("subscription_layout" to value))["subscriptionColumns"])
        }
    }

    @Test fun legacyOrientationKeysAndNumericFlagsSelectTheSameFilter() {
        for ((key, flag) in mapOf("all" to "", "straight" to "2109", "gay" to "192",
            "futa" to "15", "music" to "4747", "iwara" to "1821")) {
            val settings = importedSettings(mapOf("default_content_orientation" to key))
            assertEquals(flag, ContentOrientation.from(settings["defaultOrientation"] as? String).flag)
            assertEquals(key, ContentOrientation.from(flag).key)
        }
        assertEquals(ContentOrientation.ALL, ContentOrientation.from("unknown"))
        assertEquals(ContentOrientation.ALL, ContentOrientation.from(null))
    }

    @Test fun oldDisplaySwitchAndGlobalModesApplyToEveryKind() {
        fun display(vararg pairs: Pair<String, Any>) = importedSettings(mapOf(*pairs))["flule34.settings.translation_display_modes"]
        val original = "title:originalOnly,category:originalOnly,tag:originalOnly"
        assertEquals(original, display("translation_enabled" to false, "translation_display_mode" to "chineseOnly"))
        assertEquals(original, display("translation_display_mode" to "englishOnly"))
        assertEquals("title:chineseOnly,category:chineseOnly,tag:chineseOnly",
            display("translation_display_mode" to "chineseOnly", "translation_display_modes" to "  "))
        assertEquals("title:originalOnly,category:bilingual,tag:bilingual",
            display("translation_enabled" to false, "translation_display_modes" to " title : originalOnly,tag:bad,category:x:y"))
    }

    @Test fun explicitTranslationTargetsOverrideLegacyAutomationIncludingEmptySet() {
        fun targets(vararg pairs: Pair<String, Any>) = importedSettings(mapOf(*pairs))["flule34.settings.automatic_translation_targets"]
        val all = "automatic_translation_mode" to "allMissing"
        assertEquals("title,category,tag", targets(all))
        assertEquals("title", targets("automatic_translation_mode" to "titlesOnly"))
        assertEquals("", targets(all, "automatic_translation_targets" to ""))
        assertEquals("category,tag", targets(all, "automatic_translation_targets" to "tag, category, tag, unknown"))
        assertEquals("", targets())
    }

    @Test fun defaultsArePreserved() {
        assertEquals(2, importedSettings(emptyMap())["subscriptionColumns"])
        val defaults = importedSettings(emptyMap())
        assertEquals(1, defaults["columns"])
        assertEquals(false, defaults["autoplay"])
        assertEquals(true, defaults["loop"])
        assertEquals("1080p", defaults["quality"])
    }

    @Test fun firstValidNavigationEntryDeterminesStartTab() {
        assertEquals("rule34video", initialTab(null))
        assertEquals("rule34video", initialTab("unknown"))
        assertEquals("library", initialTab("unknown,library,library,hanime"))
        assertEquals("profile", initialTab("profile,library"))
        assertEquals("hanime", initialTab("hanime,rule34video"))
    }

    @Test fun firstValidLibraryScopeWinsAfterImport() {
        val old = mapOf("library_scope_order" to " unknown, hanime ,hanime, local ",
            "navigation_order" to " library , profile ")
        val settings = importedSettings(old)
        assertEquals("library", initialTab(settings["navigationOrder"] as String))
        assertEquals(listOf("hanime", "local", "rule34video"), ordered(scopes, settings["libraryOrder"] as String))
        assertEquals("local", ordered(scopes, "missing").first())
    }

    @Test fun invalidOrRepeatedTabsDoNotHideDestinations() {
        assertEquals(listOf("library", "hanime", "rule34video", "profile"),
            ordered(tabs, "library,hanime,unknown,library"))
    }

    @Test fun detailRoutesRecoverAfterEvictionAndProcessDeathWithoutSavingImages() {
        val routes = DetailRoutes(capacity = 1)
        val video = Video(Site.R34, "42", "old title", "https://rule34video.com/video/42/a-b/",
            thumbnail = "x".repeat(12_000), preview = "p".repeat(4_000))
        val first = routes.add(video)
        assertTrue(first.length < 128)
        assertEquals(video, routes.resolve(first))
        val han = Video(Site.HANIME, "42", "same number", "https://hanime1.me/watch?v=42")
        val second = routes.add(han)
        assertEquals(video.url, routes.resolve(first).url)
        assertEquals(han.url, DetailRoutes().resolve(second).url)
        assertEquals(video, routes.resolve(video.encode()))
    }

    @Test fun detailArgumentsRoundTrip() {
        val video = Video(Site.HANIME, "100", "わたし #?& 中文", "https://hanime1.me/watch?v=100")
        assertEquals(video, decodeVideo(video.encode()))
        val rated = video.copy(rating = 93, ratingVotes = 42, publishedLabel = "yesterday")
        assertEquals(rated, decodeVideo(rated.encode()))
        val old = org.json.JSONArray(listOf("HANIME", video.id, video.title, video.url, "", "", "", "", ""))
        assertEquals(video, decodeVideo(old.toString()))
    }

    @Test fun updateVersionIsNumeric() {
        assertTrue(isNewer("v2.10.0", "2.9.1"))
        assertFalse(isNewer("v2.7.0-rc1", "2.7.0"))
        assertFalse(isNewer("v2.6.2", "2.7.0"))
    }
}
