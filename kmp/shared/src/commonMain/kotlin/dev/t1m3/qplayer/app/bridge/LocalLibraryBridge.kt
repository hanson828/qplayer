package dev.t1m3.qplayer.app.bridge

import kotlinx.coroutines.flow.StateFlow

data class TopArtistItem(
    val name: String,
    val playCount: Int,
    val trackCount: Int,
)

data class SourceStatItem(
    val providerId: String,
    val label: String,
    val playCount: Int,
    val trackCount: Int,
)

data class TopPlayedItem(
    val song: SongItem,
    val playCount: Int,
    val totalListenedMs: Long,
)

data class ListeningStatsSummary(
    val totalPlays: Int = 0,
    val uniqueTracks: Int = 0,
    val totalDurationMs: Long = 0L,
    val topArtists: List<TopArtistItem> = emptyList(),
    val sourceStats: List<SourceStatItem> = emptyList(),
    val topPlayed: List<TopPlayedItem> = emptyList(),
)

/**
 * Device library, downloaded (cached) songs and playback history.
 *
 * @property tracks the scanned library in scan order (`tracks`, Track).
 * @property libraryCount `libraryCount`.
 * @property cachedSongs `cachedSongs` (Track); [LocalLibraryBridge.playCachedSong] indexes it.
 * @property historyTracks `playbackHistoryTracks` (Track).
 * @property listeningStats asynchronously computed listening statistics and top played summary.
 * @property listeningStatsLoading true while stats aggregation is running off the UI thread.
 */
data class LocalLibraryState(
    val tracks: List<SongItem> = emptyList(),
    val libraryCount: Int = 0,
    val cachedSongs: List<SongItem> = emptyList(),
    val historyTracks: List<SongItem> = emptyList(),
    val listeningStats: ListeningStatsSummary = ListeningStatsSummary(),
    val listeningStatsLoading: Boolean = false,
)

interface LocalLibraryBridge {
    val state: StateFlow<LocalLibraryState>

    /** Starts at [index] in the displayed selection and queues that selection in its shown order. */
    fun playSelection(tracks: List<SongItem>, index: Int)
    fun refreshCachedSongs()
    fun playCachedSong(index: Int)
    fun loadPlaybackHistory()
    fun loadListeningStats()

    /** @param canonicalId the history or top-played row's [SongItem.mediaId] */
    fun playHistoryTrack(canonicalId: String)
}
