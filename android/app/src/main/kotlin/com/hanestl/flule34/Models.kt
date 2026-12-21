package com.hanestl.flule34

import com.hanestl.flule34.network.DiscoveryItem

enum class Site(val base: String, val id: String, val label: String) {
    R34("https://rule34video.com", "rule34video", "R34V"),
    HANIME("https://hanime1.me", "hanime1", "Hanime")
}

data class Video(
    val site: Site,
    val id: String,
    val title: String,
    val url: String,
    val thumbnail: String = "",
    val duration: String = "",
    val author: String = "",
    val views: String = "",
    val preview: String = "",
    val rating: Int? = null,
    val ratingVotes: Int? = null,
    val publishedLabel: String = "",
)

data class Stream(val url: String, val quality: String, val headers: Map<String, String> = emptyMap())

data class HanimeTag(val value: String, val genre: String)
data class HanimeArtistSearch(val query: String, val genre: String, val sort: String = "")

data class Detail(
    val video: Video,
    val streams: List<Stream>,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val related: List<Video> = emptyList(),
    val series: List<Video> = emptyList(),
    val categories: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
    val uploader: String = "",
    val seriesTitle: String = "",
    val uploaderId: String = "",
    val uploaderAvatar: String = "",
    val uploaderVerified: Boolean = false,
    val descriptionTitle: String = "",
    val collections: List<DiscoveryItem> = emptyList(),
    val tagCounts: Map<String, Int> = emptyMap(),
    val hanimeTags: Map<String, HanimeTag> = emptyMap(),
    val hanimeArtistSearches: Map<String, HanimeArtistSearch> = emptyMap(),
)
