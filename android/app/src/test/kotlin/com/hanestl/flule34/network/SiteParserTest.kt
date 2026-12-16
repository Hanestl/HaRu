package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SiteParserTest {
    private fun html(site: Site, body: String) = Jsoup.parse(body, site.base)

    @Test fun playlistCardsRetainApprovalAndPublicationWithoutInventingVotes() {
        val rule = ruleVideos(html(Site.R34, """
            <div class="item thumb" data-rating="4.78"><a href="/video/42/test/">Test</a>
            <div class="thumb_info"><span class="added">2 days ago</span></div></div>
        """)).single()
        assertEquals(96, rule.rating)
        assertNull(rule.ratingVotes)
        assertEquals("2 days ago", rule.publishedLabel)
        val hanime = hanimeVideos(html(Site.HANIME, """
            <article><a href="/watch?v=42">Test</a><span class="subtitle">Author · 3 天前</span>
            <div class="stats-container"><span class="stat-item">95%</span></div></article>
        """)).single()
        assertEquals(95, hanime.rating)
        assertEquals("3 天前", hanime.publishedLabel)
        assertNull(hanime.ratingVotes)
    }

    @Test fun hanimePublicationSkipsViewCountsAndKeepsMachineTimestamps() {
        val videos = hanimeVideos(html(Site.HANIME, """
            <article><a href="/watch?v=1">A</a><div class="meta-stats"><span>12K</span><span>3 小時前</span></div></article>
            <article><a href="/watch?v=2">B</a><time datetime="2026-06-01T11:00:00Z">today</time></article>
            <article><a href="/watch?v=3">C</a><div class="meta-stats"><span>142</span></div></article>
        """))
        assertEquals(listOf("3 小時前", "2026-06-01T11:00:00Z", ""), videos.map { it.publishedLabel })
    }

    @Test fun ruleCardsPreferLazyImagesAndFilterLocally() {
        val root = html(Site.R34, """
            <div class="item thumb"><a href="/video/123/one/" data-preview="/clip.mp4">
              <img src="data:image/png;base64,xxx" data-rd-jpg="/real.jpg"></a>
              <div class="thumb_title">One</div><div class="time">1:25</div>
              <div class="thumb_info"><span class="views">1.2K</span><span class="rating">98% (1,234)</span></div>
            </div>
            <div class="item ma-prow"><a class="ma-row__t" href="/video/42/two/">Two</a></div>
        """)
        assertEquals(listOf("One", "Two"), ruleVideos(root).map { it.title })
        val item = ruleVideos(root, mapOf("minRating" to "90", "minRatingVotes" to "1200")).single()
        assertEquals("${Site.R34.base}/real.jpg", item.thumbnail)
        assertEquals(98, item.rating)
        assertEquals(1234, item.ratingVotes)
        assertEquals("${Site.R34.base}/clip.mp4", item.preview)
        assertEquals("1.2K", item.views)
        assertEquals("1:25", item.duration)
    }

    @Test fun commentsAreNeverAViewCountEvenWithoutViews() {
        val cards = ruleVideos(html(Site.R34, """
            <div class="item thumb" data-url="/video/1/" data-views="761"><div class="thumb_info">
              <span class="views video-comments-count">15</span></div></div>
            <div class="item thumb" data-url="/video/2/"><div class="thumb_info">
              <span class="views video-card-meta__comments">22</span></div></div>
        """))
        assertEquals(listOf("761", ""), cards.map { it.views })
    }

    @Test fun backgroundOnlyCardCanAcquireCoverFromDuplicateWithoutTakingAvatar() {
        val cards = hanimeVideos(html(Site.HANIME, """
            <article><a href="/watch?v=1"><img src="/card_doujin_background.jpg?v=1"></a></article>
            <article><a href="/watch?v=1"><img data-src="/cover.jpg"></a><img src="/avatar.jpg"></article>
        """))
        assertEquals("${Site.HANIME.base}/cover.jpg", cards.single().thumbnail)
    }

    @Test fun hanimeHomeKeepsSiblingTitlesAndMergesRepeatedLinks() {
        val root = html(Site.HANIME, """
            <h3>Top<span>查看更多</span>arrow_forward_ios</h3>
            <div><div class="home-rows-videos-wrapper">
              <a href="/watch?v=1"><div class="title">One</div></a>
              <a href="/watch?v=2"><div class="title">Two</div></a>
              <div class="playlist-video-card">
                <a href="/watch?v=3"><img data-src="//img.example/a.jpg"></a>
                <h4 class="video-title"><a href="/watch?v=3">Three</a></h4>
                <div class="subtitle"><a>Someone</a> • now</div>
              </div>
              <div title="Four" class="search-doujin-videos"><a class="overlay" href="/watch?v=4"></a></div>
            </div></div>
        """)
        val section = sections(root).single()
        assertEquals("Top", section.title)
        assertEquals(listOf("One", "Two", "Three", "Four"), section.videos.map { it.title })
        assertEquals("Someone", section.videos[2].author)
        assertEquals("https://img.example/a.jpg", section.videos[2].thumbnail)
    }

    @Test fun directoryAndSuggestionsKeepNumericIdsAndCounts() {
        val root = html(Site.R34, """
            <div class="item"><a title="A" href="/models/a/"><img data-original="/contents/models/34/a.png"></a>
              1,234 videos</div><a href="/models/sort/">Sort</a>
        """)
        val item = discovery(root, "model").single()
        assertEquals("34", item.id)
        assertEquals(1234, item.total)
        assertEquals("/models/a/", item.path)
        val suggestion = parseSuggestions("""{"items":[{}, {"id":3,"title":"New","total":"453"}]}""", "tag").single()
        assertEquals("/tags/3/", suggestion.path)
        assertEquals(453, suggestion.total)
        assertTrue(parseSuggestions("broken", "category").isEmpty())
    }

    @Test fun uploaderUsesMemberIdentityInsteadOfTitleOrArtist() {
        val sample = Video(Site.R34, "7", "Sample", "", author = "Artist")
        fun parse(href: String) = parseDetail(sample, html(Site.R34, """
            <div class="col"><span class="label">Uploaded by</span>
              <a href="$href"><img alt="Sky" data-src="/avatar.png"><i class="verified-status"></i></a>
            </div>
        """))
        val row = parse("/members/765/")
        assertEquals("765", row.uploaderId)
        assertEquals("Sky", row.uploader)
        assertEquals("${Site.R34.base}/avatar.png", row.uploaderAvatar)
        assertTrue(row.uploaderVerified)
        assertEquals("", parse("https://example.org/members/765/").uploaderId)
        assertEquals("", parse("/members/765-other/").uploaderId)
        assertEquals("", parseDetail(sample, html(Site.R34, "<h1>Sample</h1>")).uploader)
    }

    @Test fun detailVotesStayWithTheirOwnCollection() {
        val root = html(Site.R34, """
            <div class="js-video-vote-chip" data-item-type="tag" data-up-score="12" data-down-score="3">
                <a href="/tags/blue/">Blue</a></div>
            <div class="js-video-vote-chip" data-item-type="category" data-up-score="bad" data-down-score="-1">
                <a href="/categories/blue/">Blue</a></div>
        """)
        val detail = parseDetail(Video(Site.R34, "42", "", ""), root)
        val tag = detail.collections.single { it.kind == "tag" }
        val category = detail.collections.single { it.kind == "category" }
        assertEquals(12, tag.upScore)
        assertEquals(3, tag.downScore)
        assertEquals(0, category.upScore)
        assertEquals(0, category.downScore)
        assertEquals(listOf("Blue"), detail.tags)
    }

    @Test fun hanimeCountsExcludeNavigationZeroAndUnmarkedNumbers() {
        val root = html(Site.HANIME, """
            <nav><a href="/search?tags%5B%5D=x">Other <span style="color:#aaa">(77)</span></a></nav>
            <a href="/search?tags%5B%5D=a">#North <span style="color: #aaa">(24)</span></a>
            <a href="/search?tags%5B%5D=b">South <span style="color:#aaa">(0)</span></a>
            <a href="/search?tags%5B%5D=c">Season 2</a>
        """)
        val detail = parseDetail(Video(Site.HANIME, "42", "", ""), root)
        assertEquals(listOf("North", "South", "Season 2"), detail.tags)
        assertEquals(mapOf("North" to 24), detail.tagCounts)
    }

    @Test fun metadataImagesStayWithTheirOwnKindAndLink() {
        val root = html(Site.R34, """
            <div class="js-video-vote-chip" data-item-type="category"><a href="/categories/blue/"><img alt="Blue" data-src="/images/blue.png"></a></div>
            <div class="js-video-vote-chip" data-item-type="tag"><a href="/tags/blue/">Blue</a></div>
            <div class="js-video-vote-chip" data-item-type="model"><a href="/models/nova/"><img alt="Nova" src="https://example.invalid/nova.jpg"></a></div>
        """)
        val items = parseDetail(Video(Site.R34, "42", "", ""), root).collections.associateBy { it.kind }
        assertEquals(Site.R34.base.trimEnd('/') + "/images/blue.png", items.getValue("category").thumbnail)
        assertEquals("", items.getValue("tag").thumbnail)
        assertEquals("https://example.invalid/nova.jpg", items.getValue("model").thumbnail)
    }

    @Test fun detailCollectionsKeepKindsAndDiscardUnrelatedDestinations() {
        val root = html(Site.R34, """
            <div class="js-video-vote-chip" data-item-type="category" data-item-id="7"><a href="/categories/blue?ref=detail">Blue</a></div>
            <div class="js-video-vote-chip" data-item-type="tag"><a href="/tags/blue/">Blue</a></div>
            <div class="js-video-vote-chip" data-item-type="model"><a href="/models/nova/"><img alt="Nova"></a></div>
            <div class="js-video-vote-chip" data-item-type="model"><a href="https://example.org/models/other/">Other</a></div>
            <div class="js-video-vote-chip" data-item-type="tag"><a href="/categories/not-a-tag/">Fallback</a></div>
        """)
        val detail = parseDetail(Video(Site.R34, "42", "", ""), root)
        assertEquals(listOf("Blue", "Fallback"), detail.tags)
        assertEquals(listOf("Nova", "Other"), detail.artists)
        assertEquals(3, detail.collections.size)
        assertEquals("/tags/blue/", detail.collections.single { it.kind == "tag" }.path)
        assertEquals("/models/nova/", detail.collections.single { it.kind == "model" }.path)
        assertEquals(DiscoveryItem("7", "Blue", "/categories/blue/", "category"),
            detail.collections.single { it.kind == "category" })
    }

    @Test fun metadataGroupsPreserveSharedNamesAndSeparateUploader() {
        val rule = html(Site.R34, """
            <script>flashvars = { video_categories: 'Blue, Green', video_tags: 'Blue, Blue', video_models: 'Nova' };</script>
        """)
        val first = parseDetail(Video(Site.R34, "42", "", ""), rule)
        assertEquals(listOf("Blue", "Green"), first.categories)
        assertEquals(listOf("Blue"), first.tags)
        assertEquals(listOf("Nova"), first.artists)
        val han = html(Site.HANIME, """
            <a href="/search?genre=Blue">Blue</a><a href="/tags/1">#Blue (2)</a>
            <a id="video-artist-name" href="/artist/1">Nova</a>
            <div class="video-caption-text"><a href="/user/2">Sky</a></div>
            <div id="video-playlist-wrapper"><h4>Sample series</h4>
                <div id="playlist-scroll"><a href="/watch?v=42">Episode</a></div></div>
        """)
        val second = parseDetail(Video(Site.HANIME, "42", "", ""), han)
        assertEquals(listOf("Blue"), second.categories)
        assertEquals(listOf("Blue"), second.tags)
        assertEquals(listOf("Nova"), second.artists)
        assertEquals("Sky", second.uploader)
        assertEquals("Sample series", second.seriesTitle)
    }

    @Test fun ruleScriptEscapesAndQualityOrdering() {
        val root = html(Site.R34, """
            <script>flashvars = { video_title: '\'Foo \u0026 B\x61r\'',
              video_url: 'https:\/\/cdn.example\/a.mp4', video_url_text: '1280x540',
              video_alt_url: '/b.mp4', video_alt_url_text: '1920×1080',
              video_alt_url4: '/c.mp4', video_alt_url4_text: '4K',
              video_alt_url7: '/c.mp4', video_tags: 'Blue, White' };</script>
        """)
        val detail = parseDetail(Video(Site.R34, "3", "", ""), root)
        assertEquals("'Foo & Bar'", detail.video.title)
        assertEquals(listOf("Blue", "White"), detail.tags)
        assertEquals(listOf("2160p (4K)", "1080p", "540p"), detail.streams.map { it.quality })
        assertEquals("https://cdn.example/a.mp4", detail.streams.last().url)
        assertTrue(detail.streams.none { it.headers.containsKey("Cookie") })
    }

    @Test fun schemaGraphProvidesMissingDetailFields() {
        val root = html(Site.R34, """
            <script type="application/ld+json">{broken}</script>
            <script type="application/ld+json">{"@graph":[{"@type":"VideoObject",
              "name":"Sample","thumbnailUrl":["/image"],"duration":"PT1H2M3S",
              "interactionStatistic":[{"interactionType":{"@type":"WatchAction"},"userInteractionCount":55}]}]}</script>
        """)
        val item = parseDetail(Video(Site.R34, "3", "", ""), root).video
        assertEquals("Sample", item.title)
        assertEquals("1:02:03", item.duration)
        assertEquals("55", item.views)
        assertEquals("${Site.R34.base}/image", item.thumbnail)
    }

    @Test fun hanimeCaptionSeparatesHeadingDateAndUploader() {
        val root = html(Site.HANIME, """
            <div class="video-description-panel">
              <div>观看次数：1234567次 2026-08-18</div>
              <h3>Sample heading</h3>
              <div class="video-caption-text">由 <a href="/user/2">Sky</a> 上传 · Sample body</div>
            </div>
        """)
        val detail = parseDetail(Video(Site.HANIME, "3", "", "", publishedLabel = "Earlier"), root)
        assertEquals("Sample heading", detail.descriptionTitle)
        assertEquals("Sample body", detail.description)
        assertEquals("Sky", detail.uploader)
        assertEquals("1234567", detail.video.views)
        assertEquals("2026-08-18", detail.video.publishedLabel)
    }

    @Test fun hanimeCountWithoutDateIsNotACaptionHeading() {
        val root = html(Site.HANIME, """
            <div class="video-details-wrapper"><div>觀看次數：1.2K</div>
              <div class="video-caption-text">Only body</div></div>
        """)
        val detail = parseDetail(Video(Site.HANIME, "3", "", "", publishedLabel = "Earlier"), root)
        assertEquals("", detail.descriptionTitle)
        assertEquals("Only body", detail.description)
        assertEquals("1.2K", detail.video.views)
        assertEquals("Earlier", detail.video.publishedLabel)
    }

    @Test fun hanimeMetadataExcludesNavigationAndControls() {
        val root = html(Site.HANIME, """
            <h1 id="shareBtn-title">Episode</h1><nav><a href="/search?genre=Other">Other</a></nav>
            <div class="video-details-wrapper">觀看次數：12,345次 2026-08-18
              <div class="video-caption-text">由 <a href="/user/1">Alice</a> 上傳 · Body</div></div>
            <div class="video-tags"><a href="/tags/x">#New (3)</a>
              <a href="/tags/z"><i class="material-icons">add</i></a></div>
            <video id="player" src="blob:unsupported"><source size="1080" src="//cdn.example/a.mp4">
              <source size="480" data-src="/b.mp4"></video>
            <div class="video-item-container"><a data-url="/preview.mp4"></a></div>
            <div id="playlist-scroll"><a href="/watch?v=3">Episode</a><a href="/watch?v=4">Next</a></div>
            <div id="related-tabcontent"><a href="/watch?v=4">Next</a><a href="/watch?v=5">Another</a></div>
        """)
        val detail = parseDetail(Video(Site.HANIME, "3", "", ""), root)
        assertEquals("Alice", detail.video.author)
        assertEquals("Body", detail.description)
        assertEquals("12,345", detail.video.views)
        assertEquals(listOf("New"), detail.tags)
        assertEquals(listOf("1080p", "480p"), detail.streams.map { it.quality })
        assertEquals(listOf("3", "4"), detail.series.map { it.id })
        assertEquals(listOf("5"), detail.related.map { it.id })
    }

    @Test fun artistDoesNotPreventCleaningTheUploaderCaption() {
        val root = html(Site.HANIME, """
            <a id="video-artist-name" href="/search?query=Artist">Artist</a>
            <div class="video-caption-text">由 <a href="/user/1">Uploader</a> 上傳 · Body</div>
        """)
        val detail = parseDetail(Video(Site.HANIME, "3", "", ""), root)
        assertEquals("Artist", detail.video.author)
        assertEquals("Body", detail.description)
    }

    @Test(expected = IOException::class) fun rejectsWrongVideo() {
        val root = html(Site.HANIME, """<link rel="canonical" href="/watch?v=5">""")
        parseDetail(Video(Site.HANIME, "3", "", ""), root)
    }
}
