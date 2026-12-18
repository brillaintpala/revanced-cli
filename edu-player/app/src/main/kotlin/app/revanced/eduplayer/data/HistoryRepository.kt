package app.revanced.eduplayer.data

import app.revanced.eduplayer.youtube.VideoItem

/**
 * Search + watch history backed by the settings store.
 * History is capped to stay memory- and storage-friendly on low-end devices.
 */
class HistoryRepository(private val settings: SettingsRepository) {

    companion object {
        private const val MAX_SEARCH = 50
        private const val MAX_WATCH = 100
    }

    fun addSearch(query: String): Set<String> {
        val q = query.trim()
        if (q.isEmpty()) return settings.searchHistory
        val next = (listOf(q) + settings.searchHistory.filterNot { it.equals(q, true) })
            .take(MAX_SEARCH)
        settings.searchHistory = next.toSet()
        return settings.searchHistory
    }

    fun searchHistory(): List<String> = settings.searchHistory.toList()

    fun clearSearchHistory() {
        settings.searchHistory = emptySet()
    }

    /** Records a watch. The stored value is "id|title|channel|duration|thumb". */
    fun addWatch(video: VideoItem) {
        val encoded = listOf(
            video.id, video.title, video.channelName,
            video.durationSeconds.toString(), video.thumbnailUrl,
        ).joinToString("|") { it.replace("|", "/") }

        val next = (listOf(encoded) + settings.watchHistory.filterNot {
            it.startsWith("${video.id}|")
        }).take(MAX_WATCH)
        settings.watchHistory = next.toSet()
    }

    fun watchHistory(): List<VideoItem> = settings.watchHistory.mapNotNull { entry ->
        val parts = entry.split("|")
        if (parts.size < 5) return@mapNotNull null
        VideoItem(
            id = parts[0],
            title = parts[1],
            channelName = parts[2],
            durationSeconds = parts[3].toLongOrNull() ?: 0L,
            thumbnailUrl = parts[4],
        )
    }

    fun clearWatchHistory() {
        settings.watchHistory = emptySet()
    }
}
