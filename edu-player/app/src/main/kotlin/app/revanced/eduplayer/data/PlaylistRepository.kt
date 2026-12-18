package app.revanced.eduplayer.data

import app.revanced.eduplayer.youtube.VideoItem
import org.json.JSONObject

/**
 * Local playlists (created by the user, stored as JSON in settings).
 * Entries carry enough metadata to render without a network round-trip.
 */
class PlaylistRepository(private val settings: SettingsRepository) {

    fun names(): List<String> = read().keys().asSequence().toList().sorted()

    fun videos(name: String): List<VideoItem> {
        val arr = read().optJSONArray(name) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val parts = arr.optString(i).split("|")
            if (parts.size < 5) return@mapNotNull null
            VideoItem(
                id = parts[0],
                title = parts[1],
                channelName = parts[2],
                durationSeconds = parts[3].toLongOrNull() ?: 0L,
                thumbnailUrl = parts[4],
            )
        }
    }

    fun create(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty()) return false
        val root = read()
        if (root.has(n)) return false
        root.put(n, org.json.JSONArray())
        settings.playlistsJson = root.toString()
        return true
    }

    fun delete(name: String) {
        val root = read()
        root.remove(name)
        settings.playlistsJson = root.toString()
    }

    fun add(name: String, video: VideoItem): Boolean {
        val root = read()
        if (!root.has(name)) return false
        val arr = root.getJSONArray(name)
        val encoded = listOf(
            video.id, video.title, video.channelName,
            video.durationSeconds.toString(), video.thumbnailUrl,
        ).joinToString("|") { it.replace("|", "/") }
        for (i in 0 until arr.length()) {
            if (arr.optString(i).startsWith("${video.id}|")) return false // no dupes
        }
        arr.put(encoded)
        settings.playlistsJson = root.toString()
        return true
    }

    fun remove(name: String, videoId: String) {
        val root = read()
        val arr = root.optJSONArray(name) ?: return
        val kept = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            if (!arr.optString(i).startsWith("$videoId|")) kept.put(arr.opt(i))
        }
        root.put(name, kept)
        settings.playlistsJson = root.toString()
    }

    private fun read(): JSONObject = try {
        JSONObject(settings.playlistsJson)
    } catch (_: Throwable) {
        JSONObject()
    }
}
