package com.hanestl.flule34

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import com.hanestl.flule34.account.AccountScreen
import com.hanestl.flule34.account.LibraryScopes
import com.hanestl.flule34.account.LoginRecoveryObserver
import com.hanestl.flule34.downloads.DownloadSettings
import com.hanestl.flule34.feed.FeedScreen
import com.hanestl.flule34.feed.LocalHomeFeeds
import com.hanestl.flule34.feed.FeedState
import com.hanestl.flule34.feed.HomeNavigation
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hanestl.flule34.network.DiscoveryItem
import androidx.compose.material.icons.outlined.*
import com.hanestl.flule34.translate.TranslationScreen
import android.net.Uri

internal val LocalHideBottomBar = staticCompositionLocalOf<(Boolean) -> Unit> { {} }
// Navigation preferences use "hanime"; the database and API use Site.HANIME.id ("hanime1").
private val homeRoutes = mapOf("rule34video" to Site.R34, "hanime" to Site.HANIME)
internal val tabs = homeRoutes.keys.toList() + listOf("library", "profile")
internal val scopes = listOf("local", "rule34video", "hanime")

internal const val videoDetailRoute = "detail/{data}"

// The route survives process death. Artwork, previews and display metadata live only in memory.
internal class DetailRoutes(private val capacity: Int = 32) {
    private val snapshots = LinkedHashMap<String, Video>(capacity, .75f, true)

    fun add(video: Video): String {
        val token = java.util.UUID.randomUUID().toString()
        snapshots[token] = video
        if (snapshots.size > capacity) snapshots.remove(snapshots.keys.first())
        val slug = if (video.site == Site.R34) video.url.substringBefore('?').substringBefore('#')
            .trimEnd('/').substringAfterLast('/').take(256) else ""
        return org.json.JSONArray(listOf(video.site.name, video.id, slug, token)).toString()
    }

    fun resolve(data: String): Video {
        val args = org.json.JSONArray(data)
        if (args.length() != 4) return decodeVideo(data) // Back stack saved by earlier builds.
        val site = Site.valueOf(args.getString(0))
        val id = args.getString(1)
        snapshots[args.getString(3)]?.let { return it }
        val slug = args.getString(2)
        val path = if (site == Site.HANIME) "/watch?v=$id"
            else "/video/$id/" + if (slug.isEmpty()) "" else "$slug/"
        return Video(site, id, id, site.base + path)
    }
}

private val detailRoutes = DetailRoutes()

internal fun androidx.navigation.NavBackStackEntry.detailVideo(): Video =
    detailRoutes.resolve(requireNotNull(arguments?.getString("data")))

internal fun androidx.navigation.NavController.openVideoDetail(video: Video) {
    // Keep distinct episodes on the stack, but ignore a second tap on the same episode.
    val entry = currentBackStackEntry
    if (entry?.destination?.route == videoDetailRoute && video.id.isNotBlank()) {
        val active = entry.detailVideo()
        if (active.site == video.site && active.id == video.id) return
    }
    navigate("detail/" + Uri.encode(detailRoutes.add(video)))
}

internal const val collectionRoute = "collection/{kind}/{id}/{name}/{path}"
private const val collectionThumbnail = "collectionThumbnail"

internal fun androidx.navigation.NavController.openCollection(item: DiscoveryItem) {
    navigate("collection/${item.kind}/${Uri.encode(item.id)}/${Uri.encode(item.title)}/${Uri.encode(item.path)}")
    // Keep image URLs out of the route and scoped to this destination.
    if (item.thumbnail.isNotBlank()) {
        currentBackStackEntry?.savedStateHandle?.set(collectionThumbnail, item.thumbnail)
    }
}

internal fun androidx.navigation.NavBackStackEntry.collectionItem(): DiscoveryItem {
    val args = requireNotNull(arguments)
    return DiscoveryItem(args.getString("id").orEmpty(), args.getString("name").orEmpty(),
        args.getString("path").orEmpty(), args.getString("kind").orEmpty(),
        thumbnail = savedStateHandle.get<String>(collectionThumbnail).orEmpty())
}

internal fun ordered(defaults: List<String>, order: String?): List<String> =
    (order.orEmpty().split(",").map { it.trim() }.filter { it in defaults } + defaults).distinct()

internal fun initialTab(order: String?) = ordered(tabs, order).first()

@Composable
internal fun app() = LocalContext.current.applicationContext as HaruApp

@Composable
internal fun HaruBottomBar(current: String?, order: List<String>, select: (String) -> Unit) {
    val labels = tabNames()
    val surface = MaterialTheme.colorScheme.surface
    NavigationBar(
        modifier = Modifier.background(surface).windowInsetsPadding(NavigationBarDefaults.windowInsets)
            .height(68.dp).testTag("main-navigation"),
        windowInsets = WindowInsets(0, 0, 0, 0), containerColor = surface, tonalElevation = 0.dp,
    ) {
        for (tab in order) {
            val selected = current == tab
            NavigationBarItem(selected = selected, onClick = { if (!selected) select(tab) }, icon = {
                when (tab) {
                    "rule34video" -> BrandMark(Site.R34, selected, 22)
                    "hanime" -> BrandMark(Site.HANIME, selected, 22)
                    "library" -> Icon(if (selected) Icons.Default.VideoLibrary else Icons.Outlined.VideoLibrary, null)
                    else -> Icon(if (selected) Icons.Default.Person else Icons.Outlined.PersonOutline, null)
                }
            }, label = { Text(labels.getValue(tab)) })
        }
    }
}

// Flutter ColorScheme.fromSeed(0xFF4F6F91), Tonal Spot, contrast 0; custom surfaces from AppTheme.
internal fun haruFixedColorScheme(dark: Boolean): ColorScheme = if (dark) darkColorScheme(
    primary = Color(0xFF9ECAFC), onPrimary = Color(0xFF003256),
    primaryContainer = Color(0xFF144974), onPrimaryContainer = Color(0xFFD0E4FF),
    secondary = Color(0xFFBAC8DB), onSecondary = Color(0xFF243140),
    secondaryContainer = Color(0xFF3B4857), onSecondaryContainer = Color(0xFFD6E4F7),
    tertiary = Color(0xFFD5BEE5), onTertiary = Color(0xFF3A2A48),
    tertiaryContainer = Color(0xFF514060), onTertiaryContainer = Color(0xFFF1DBFF),
    onSurface = Color(0xFFE0E2E8), onSurfaceVariant = Color(0xFFC2C7CF),
    outline = Color(0xFF8C9199), outlineVariant = Color(0xFF42474E),
    inverseSurface = Color(0xFFE0E2E8), inverseOnSurface = Color(0xFF2D3135),
    inversePrimary = Color(0xFF33618D), surfaceTint = Color(0xFF9ECAFC),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    onBackground = Color(0xFFE0E2E8),
    background = Color(0xFF1B1C1F), surface = Color(0xFF232427), surfaceContainer = Color(0xFF292A2E),
    surfaceContainerLowest = Color(0xFF1B1C1F), surfaceContainerLow = Color(0xFF242529),
    surfaceContainerHigh = Color(0xFF303135), surfaceContainerHighest = Color(0xFF38393E),
) else lightColorScheme(
    primary = Color(0xFF33618D), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD0E4FF), onPrimaryContainer = Color(0xFF144974),
    secondary = Color(0xFF526070), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD6E4F7), onSecondaryContainer = Color(0xFF3B4857),
    tertiary = Color(0xFF695779), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF1DBFF), onTertiaryContainer = Color(0xFF514060),
    onSurface = Color(0xFF191C20), onSurfaceVariant = Color(0xFF42474E),
    outline = Color(0xFF73777F), outlineVariant = Color(0xFFC2C7CF),
    inverseSurface = Color(0xFF2D3135), inverseOnSurface = Color(0xFFEFF1F6),
    inversePrimary = Color(0xFF9ECAFC), surfaceTint = Color(0xFF33618D),
    error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF93000A),
    onBackground = Color(0xFF191C20),
    background = Color(0xFFF7F7F8), surface = Color.White, surfaceContainer = Color(0xFFEBECEF),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F2F4),
    surfaceContainerHigh = Color(0xFFE5E6E9), surfaceContainerHighest = Color(0xFFDFE1E5),
)

// Keep observing each site while its library destination is off the back stack.
@Composable
internal fun rememberLibrarySession(site: Site, values: Map<String, *>): String {
    val owner = (values["account_${site.name}_id"] as? String)?.takeIf { it.isNotBlank() }
    return rememberSaveable(site, owner) { java.util.UUID.randomUUID().toString() }
}

@Composable
internal fun HaruSystemBars(dark: Boolean, target: android.view.Window? = null) {
    val window = target ?: LocalActivity.current?.window ?: return
    DisposableEffect(window, dark) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val previousStatus = controller.isAppearanceLightStatusBars
        val previousNavigation = controller.isAppearanceLightNavigationBars
        val previousContrast = if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced else false
        controller.isAppearanceLightStatusBars = !dark
        // Android 7 needs the dark navigation scrim supplied by enableEdgeToEdge.
        if (Build.VERSION.SDK_INT >= 26) controller.isAppearanceLightNavigationBars = !dark
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        onDispose {
            controller.isAppearanceLightStatusBars = previousStatus
            if (Build.VERSION.SDK_INT >= 26) controller.isAppearanceLightNavigationBars = previousNavigation
            if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = previousContrast
        }
    }
}

// An outgoing page can still receive taps while the next destination animates in.
internal fun androidx.navigation.NavController.openSettingsChild(
    source: androidx.navigation.NavBackStackEntry, route: String,
) {
    if (currentBackStackEntry === source) navigate(route) { launchSingleTop = true }
}

internal fun androidx.navigation.NavController.closeSettingsPage(source: androidx.navigation.NavBackStackEntry) {
    if (currentBackStackEntry === source) popBackStack()
}

// A route owns an opaque, stationary background. Only its content moves. Animating
// the alpha of the whole destination lets text from the previous screen bleed through.
internal fun androidx.navigation.NavGraphBuilder.haruPage(
    route: String, content: @Composable (androidx.navigation.NavBackStackEntry) -> Unit,
) {
    composable(route) { entry ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (route in tabs || route == videoDetailRoute) {
                content(entry)
            } else {
                val progress = remember(entry) { Animatable(0f) }
                LaunchedEffect(progress) { progress.animateTo(1f, tween(165)) }
                Box(Modifier.fillMaxSize().graphicsLayer {
                    translationX = 14.dp.toPx() * (1f - progress.value)
                    alpha = .68f + .32f * progress.value
                }) { content(entry) }
            }
        }
    }
}

@Composable
internal fun PageHost(
    nav: androidx.navigation.NavHostController, start: String, modifier: Modifier = Modifier,
    graph: androidx.navigation.NavGraphBuilder.() -> Unit,
) {
    NavHost(nav, start, modifier,
        enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
        predictivePopEnterTransition = { EnterTransition.None },
        predictivePopExitTransition = {
            if (initialState.destination.route == videoDetailRoute) ExitTransition.None
            else slideOutHorizontally { it }
        }, builder = graph)
}

@Composable
internal fun HaruRoot(
    feed: @Composable (Site, (Video) -> Unit) -> Unit = { site, open -> FeedScreen(site, open) },
) {
    val app = app()
    val ready by app.ready.collectAsStateWithLifecycle()
    if (!ready) return
    val settings = remember(app.prefs) { SettingsRepository(app.prefs) }
    val values = settings.values(UiSettings.root)
    val dark = when (values["theme"]) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    HaruSystemBars(dark)
    val scheme = if (Build.VERSION.SDK_INT >= 31 && values["dynamic"] == true) {
        if (dark) dynamicDarkColorScheme(app) else dynamicLightColorScheme(app)
    } else haruFixedColorScheme(dark)
    MaterialTheme(colorScheme = scheme) {
        LoginRecoveryObserver()
        val nav = rememberNavController()
        val profiles = rememberProfileSlots(values)
        val ruleSession = rememberLibrarySession(Site.R34, values)
        val hanimeSession = rememberLibrarySession(Site.HANIME, values)
        val sessions = mapOf(Site.R34 to ruleSession, Site.HANIME to hanimeSession)
        val feeds = mutableMapOf<Site, FeedState>()
        for (site in Site.entries) {
            val navigation: HomeNavigation = viewModel(key = "home:$site") { HomeNavigation() }
            feeds[site] = navigation.current(sessions)
        }
        val installer = rememberUpdateInstaller()
        StartupUpdate(installer)
        val entry by nav.currentBackStackEntryAsState()
        val current = entry?.destination?.route
        (LocalActivity.current as? MainActivity)?.let { activity ->
            StartupVerification(activity.idleWindow, values[PRIVATE_MODE] != true, feeds.getValue(Site.HANIME))
            val preload = current != null && current != videoDetailRoute &&
                values["idlePreload"] != false && values[PRIVATE_MODE] != true
            IdlePreload(preload, activity.idleWindow, feeds, profiles, sessions)
        }
        // Reordering tabs should only change the start destination on the next launch.
        val first = rememberSaveable { initialTab(values["navigationOrder"] as? String) }
        val openVideo: (Video) -> Unit = { nav.openVideoDetail(it) }
        val openDownloadSettings: () -> Unit = { nav.navigate("download-settings") { launchSingleTop = true } }
        val hiddenEntries = remember { mutableStateMapOf<String, Boolean>() }
        MediaScaffold(bottomBar = {
            if (current in tabs && hiddenEntries[entry?.id] != true) {
                HaruBottomBar(current, ordered(tabs, values["navigationOrder"] as? String)) { tab ->
                    nav.navigate(tab) {
                        popUpTo(first) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
        }) { padding ->
            PageHost(nav, first, Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                for ((route, site) in homeRoutes) {
                    haruPage(route) { page ->
                        val setHidden: (Boolean) -> Unit = remember(page) {
                            { hidden ->
                                if (hidden) hiddenEntries[page.id] = true else hiddenEntries.remove(page.id)
                            }
                        }
                        CompositionLocalProvider(LocalHideBottomBar provides setHidden, LocalHomeFeeds provides feeds) {
                            feed(site, openVideo)
                        }
                    }
                }
                haruPage("library") {
                    LibraryScopes(settings.values(UiSettings.library), openVideo, openDownloadSettings, account = { site ->
                        AccountScreen(site, openVideo, if (site == Site.R34) ruleSession else hanimeSession)
                    })
                }
                haruPage("profile") { page ->
                    ProfileHub(values, profiles, isCurrent = { nav.currentBackStackEntry === page }) { route ->
                        nav.navigate(route) { launchSingleTop = true }
                    }
                }
                for (group in SettingsGroup.entries) {
                    haruPage(group.route) { page ->
                        Section(group.title, { nav.closeSettingsPage(page) }) {
                            SettingsScreen(group, settings.values(UiSettings.section(group))) { route ->
                                nav.openSettingsChild(page, route)
                            }
                        }
                    }
                }
                for (child in PrivacyPage.entries) {
                    haruPage(child.route) { page ->
                        Section(child.title, { nav.closeSettingsPage(page) }) {
                            PrivacySubpage(child, settings.values(UiSettings.section(SettingsGroup.Privacy)))
                        }
                    }
                }
                for (site in Site.entries) {
                    haruPage("account/${site.name}") { page ->
                        Section(site.accountTitle, { nav.closeSettingsPage(page) }) {
                            ProfileDetails(site, profiles.getValue(site)) {
                                nav.closeSettingsPage(page)
                            }
                        }
                    }
                }
                haruPage("download-settings") { page ->
                    Section(R.string.downloads_settings, { nav.closeSettingsPage(page) }) {
                        DownloadSettings(settings.values(UiSettings.downloads))
                    }
                }
                haruPage("translations") { page ->
                    Section(R.string.hub_translation, { nav.closeSettingsPage(page) }) {
                        TranslationScreen { nav.openSettingsChild(page, "translation-catalog") }
                    }
                }
                haruPage("translation-catalog") { page ->
                    Section(R.string.translate_catalog, { nav.closeSettingsPage(page) }) {
                        com.hanestl.flule34.translate.TranslationCatalogScreen()
                    }
                }
                haruPage("diagnostics") { page ->
                    DiagnosticsScreen(back = { nav.closeSettingsPage(page) })
                }
                haruPage("updates") { page ->
                    Section(R.string.haru_updates, { nav.closeSettingsPage(page) }) { Updates(installer) }
                }
                haruPage("help") { page ->
                    Section(R.string.support_help, { nav.closeSettingsPage(page) }) {
                        HelpScreen { nav.openSettingsChild(page, "diagnostics") }
                    }
                }
                haruPage("privacy") { page ->
                    Section(R.string.support_privacy, { nav.closeSettingsPage(page) }) { SupportDocuments("PRIVACY.md") }
                }
                haruPage("licenses") { page ->
                    Section(R.string.support_licenses, { nav.closeSettingsPage(page) }) {
                        SupportDocuments("LICENSE", "THIRD_PARTY_NOTICES.md")
                    }
                }
                videoDestinations(nav, openVideo)
            }
        }
    }
}

internal fun androidx.navigation.NavGraphBuilder.videoDestinations(
    nav: androidx.navigation.NavHostController,
    openVideo: (Video) -> Unit = { nav.openVideoDetail(it) },
) {
    haruPage(videoDetailRoute) { page ->
        val video = remember(page) { page.detailVideo() }
        VideoDetail(video, openVideo, { nav.popBackStack() }, { uploader ->
            nav.navigate("uploader/" + Uri.encode(uploader.encode())) { launchSingleTop = true }
        }, { item ->
            nav.openCollection(item)
        }) { kind, name ->
            nav.navigate("query/${video.site.name}/$kind/${Uri.encode(name)}")
        }
    }
    haruPage("uploader/{data}") { page ->
        val uploader = remember(page) { Uploader.decode(page.arguments!!.getString("data")!!) }
        UploaderScreen(uploader, openVideo, { nav.popBackStack() })
    }
    haruPage(collectionRoute) { page ->
        val item = remember(page) { page.collectionItem() }
        FeedScreen(Site.R34, openVideo, initialCollection = item) {
            if (nav.currentBackStackEntry == page) nav.popBackStack()
        }
    }
    haruPage("query/{site}/{kind}/{query}") { page ->
        val args = page.arguments!!
        FeedScreen(Site.valueOf(args.getString("site")!!), openVideo,
            initialQuery = args.getString("query").orEmpty(), initialKind = args.getString("kind").orEmpty()) {
            if (nav.currentBackStackEntry == page) nav.popBackStack()
        }
    }
}

@Composable
internal fun tabNames() = mapOf("local" to stringResource(R.string.haru_local_device),
    "rule34video" to "R34V", "hanime" to "Hanime",
    "library" to stringResource(R.string.haru_library), "profile" to stringResource(R.string.haru_profile))



@Composable
internal fun Section(
    title: Int, back: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("section-header"),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.haru_go_back)) }
            }
            Text(stringResource(title), Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            actions()
        }
        Box(Modifier.weight(1f)) { content() }
    }
}
