package com.appletvmedia.tv

data class EpisodeItem(
    val title: String,
    val url: String
)

data class MediaItem(
    val id: String,
    var title: String,
    var rawName: String = "",
    var year: String = "",
    val isSeries: Boolean = false,
    val streamUrl: String = "",
    val episodes: List<EpisodeItem> = emptyList(),
    var posterUrl: String = "",
    var backdropUrl: String = "",
    var genre: String = "",
    var overview: String = "",
    var runtime: String = "",
    var positionMs: Long = 0L,
    var durationMs: Long = 0L,
    var lastPlayedAt: Long = 0L,
    var isWatched: Boolean = false,
    var progressPct: Int = 0,
    var lastEpisodeLabel: String = ""
)

object SelectedMediaHolder {
    var item: MediaItem? = null
}

object PlaybackQueue {
    var episodes: List<EpisodeItem> = emptyList()
    var index: Int = -1
}
