package app.revanced.eduplayer.youtube

import app.revanced.eduplayer.net.jsonBody

import app.revanced.eduplayer.net.RequestManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * YouTube data access — search, suggestions, playback metadata and captions.
 *
 * Uses YouTube's public InnerTube endpoints (the same surface the official web
 * client uses) with the standard WEB client context. This keeps the app
 * YouTube-only, needs no API key for search, and respects platform rate limits
 * by routing everything through [RequestManager].
 */
class YouTubeClient(private val requestManager: RequestManager) {

    companion object {
        private const val INNERTUBE_BASE = "https://www.youtube.com/youtubei/v1"
        private const val CLIENT_NAME = "WEB"
        private const val CLIENT_VERSION = "2.20241001.00.00"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
    }

    private fun contextJson(): String = JSONObject().apply {
        put("context", JSONObject().apply {
            put("client", JSONObject().apply {
                put("clientName", CLIENT_NAME)
                put("clientVersion", CLIENT_VERSION)
                put("hl", "en")
                put("gl", "US")
            })
        })
    }.toString()

    // region Search

    /** Runs a YouTube search and returns the first page of video results. */
    /** Visitor identity captured from search responses, replayed on /player. */
    private var visitorData: String = ""

    suspend fun search(query: String, continuation: String? = null): SearchPage =
        withContext(Dispatchers.IO) {
            val payload = buildString {
                append(contextJson().dropLast(1)) // strip closing }
                append(",")
                append("\"query\":").append(JSONObject.quote(query))
                if (continuation != null) {
                    append(",\"continuation\":").append(JSONObject.quote(continuation))
                }
                append("}")
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE/search?prettyPrint=false")
                .header("User-Agent", USER_AGENT)
                .header("Content-Type", "application/json")
                .post(payload.jsonBody())
                .build()

            val body = requestManager.http(
                key = "yt:search:${query.hashCode()}:${continuation?.hashCode() ?: 0}",
                request = request,
            ).use { it.body?.string().orEmpty() }

            // Carry the visitor identity from search into the player endpoint;
            // without it the player call is much more likely to trip YouTube's
            // bot check on non-residential IPs.
            runCatching {
                JSONObject(body).optJSONObject("responseContext")
                    ?.optString("visitorData")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { visitorData = it }
            }

            parseSearchPage(body)
        }

    /** YouTube suggest endpoint (official completion API used by the web search box). */
    suspend fun suggestions(prefix: String): List<SearchSuggestion> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(prefix, "UTF-8")
            val request = Request.Builder()
                .url("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val body = requestManager.http(
                key = "yt:suggest:$prefix",
                request = request,
                timeoutMs = 8_000,
            ).use { it.body?.string().orEmpty() }

            runCatching {
                val arr = JSONArray(body)
                val list = arr.getJSONArray(1)
                (0 until list.length()).map { SearchSuggestion(list.getString(it)) }
            }.getOrDefault(emptyList())
        }

    internal fun parseSearchPage(json: String): SearchPage {
        val root = JSONObject(json)
        val videos = mutableListOf<VideoItem>()
        var continuation: String? = null

        collectRenderers(root) { obj, rendererKey ->
            when (rendererKey) {
                "videoRenderer" -> parseVideoRenderer(obj)?.let { videos += it }
                "compactVideoRenderer" -> parseVideoRenderer(obj)?.let { videos += it }
                "lockupViewModel" -> parseLockupViewModel(obj)?.let { videos += it }
            }
            // Continuations for infinite scroll.
            if (obj.has("continuationCommand")) {
                continuation = obj.optString("token").takeIf { it.isNotEmpty() } ?: continuation
            }
            if (obj.has("token") && obj.has("command")) {
                continuation = obj.optString("token").takeIf { it.isNotEmpty() } ?: continuation
            }
        }

        // Continuation lives on a separate "appendContinuationItemsAction" in newer payloads.
        if (continuation == null) {
            findContinuationToken(root)?.let { continuation = it }
        }

        return SearchPage(videos = videos, continuationToken = continuation)
    }

    private fun parseVideoRenderer(o: JSONObject): VideoItem? {
        val id = o.optString("videoId").takeIf { it.isNotEmpty() } ?: return null
        val title = o.optJSONObject("title")
            ?.let { t -> t.optJSONArray("runs")?.joinRuns() ?: t.optString("simpleText") }
            ?.takeIf { it.isNotEmpty() } ?: return null
        val channel = o.optJSONObject("ownerText")?.optJSONArray("runs")?.joinRuns()
            ?: o.optJSONObject("longBylineText")?.optJSONArray("runs")?.joinRuns()
            ?: o.optJSONObject("shortBylineText")?.optJSONArray("runs")?.joinRuns()
            ?: ""
        val channelId = o.optJSONObject("ownerText")?.optJSONArray("runs")
            ?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")?.optString("browseId") ?: ""
        val lengthText = o.optJSONObject("lengthText")?.optString("simpleText") ?: ""
        val views = o.optJSONObject("viewCountText")?.optString("simpleText") ?: ""
        val published = o.optJSONObject("publishedTimeText")?.optString("simpleText") ?: ""
        val thumb = o.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?.let { arr -> arr.optJSONObject(arr.length() - 1)?.optString("url") }
            ?: thumbnailFor(id)

        return VideoItem(
            id = id,
            title = title,
            channelName = channel,
            channelId = channelId,
            durationSeconds = parseDuration(lengthText),
            viewCountText = views,
            publishedText = published,
            thumbnailUrl = thumb,
        )
    }

    /**
     * Newer search payloads use `lockupViewModel` instead of `videoRenderer`.
     * Parsed defensively so search keeps working across YouTube A/B layouts.
     */
    private fun parseLockupViewModel(o: JSONObject): VideoItem? {
        if (o.optString("contentType") != "VIDEO") return null
        val id = o.optString("contentId").takeIf { it.isNotEmpty() } ?: return null
        val title = findFirstString(o.optJSONObject("metadata"), "title") ?: return null
        val channel = findFirstString(o.optJSONObject("metadata"), "metadata")?.let {
            // metadata content often is "Channel · 1.2M views"; take the first segment.
            it.split(" · ").firstOrNull()
        } ?: ""
        val durationText = findFirstString(o, "lengthText")
            ?: findFirstString(o.optJSONObject("contentImage"), "durationText")
            ?: ""
        val thumb = findThumbnailUrl(o.optJSONObject("contentImage")) ?: thumbnailFor(id)

        return VideoItem(
            id = id,
            title = title,
            channelName = channel,
            durationSeconds = parseDuration(durationText),
            thumbnailUrl = thumb,
        )
    }

    // endregion

    // region Playback

    /**
     * InnerTube client configs for the player endpoint.
     *
     * The WEB client returns `signatureCipher`-gated stream URLs (undecipherable
     * without a JS engine), which left the player with zero playable streams —
     * the "cannot play video" bug. Mobile/embedded clients return **direct**
     * URLs, so they are tried first with graceful fallback:
     *   ANDROID → IOS → TV embed → WEB (last resort, ciphered formats skipped).
     */
    private data class PlayerClient(
        val name: String,
        val version: String,
        val userAgent: String,
        val extra: String = "",
    )

    private val playerClients = listOf(
        PlayerClient(
            name = "ANDROID",
            version = "19.09.37",
            userAgent = "com.google.android.youtube/19.09.37 (Linux; U; Android 11) gzip",
            extra = "\"androidSdkVersion\":30,\"osName\":\"Android\",\"osVersion\":\"11\"",
        ),
        PlayerClient(
            name = "IOS",
            version = "19.09.3",
            userAgent = "com.google.ios.youtube/19.09.3 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)",
            extra = "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\"",
        ),
        PlayerClient(
            name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            version = "2.0",
            userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
            extra = "\"clientFormFactor\":\"UNIFORM_BOXED_WIDTH\"",
        ),
        PlayerClient(name = "WEB", version = CLIENT_VERSION, userAgent = USER_AGENT),
    )

    private fun playerContextJson(client: PlayerClient): String = JSONObject().apply {
        put("context", JSONObject().apply {
            if (visitorData.isNotEmpty()) put("visitorData", visitorData)
            put("client", JSONObject().apply {
                put("clientName", client.name)
                put("clientVersion", client.version)
                put("hl", "en")
                put("gl", "US")
                if (client.extra.isNotEmpty()) {
                    // Merge extra scalar fields into the client object.
                    val extras = JSONObject("{${client.extra}}")
                    val keys = extras.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        put(k, extras.get(k))
                    }
                }
            })
        })
    }.toString()

    /**
     * Fetches playback metadata: details, stream formats and caption tracks.
     * Tries each InnerTube client until one yields a directly playable stream
     * (or a DASH manifest), so playback works regardless of cipher gating.
     */
    suspend fun videoDetails(videoId: String): VideoDetails =
        withContext(Dispatchers.IO) {
            var lastFailure: Throwable? = null
            var lastDetails: VideoDetails? = null

            for (client in playerClients) {
                try {
                    val payload = buildString {
                        append(playerContextJson(client).dropLast(1))
                        append(",")
                        append("\"videoId\":").append(JSONObject.quote(videoId))
                        append(",\"contentCheckOk\":true,\"racyCheckOk\":true")
                        append("}")
                    }

                    val request = Request.Builder()
                        .url("$INNERTUBE_BASE/player?prettyPrint=false")
                        .header("User-Agent", client.userAgent)
                        .header("Content-Type", "application/json")
                        .header("Cookie", "CONSENT=YES+1")
                        .header("X-Youtube-Client-Name", clientNumericName(client.name))
                        .header("X-Youtube-Client-Version", client.version)
                        .apply {
                            if (visitorData.isNotEmpty()) header("X-Goog-Visitor-Id", visitorData)
                        }
                        .post(payload.jsonBody())
                        .build()

                    val body = requestManager.http(
                        key = "yt:player:${client.name}:$videoId",
                        request = request,
                        timeoutMs = 20_000,
                    ).use { it.body?.string().orEmpty() }

                    val details = parsePlayerResponse(videoId, body)
                    val playable = details.streams.any { it.url.isNotBlank() } ||
                        details.dashUrl.isNotBlank()
                    if (playable) return@withContext details
                    // Keep the richest metadata seen (captions/details) for fallback.
                    if (lastDetails == null || details.captionTracks.size > lastDetails.captionTracks.size) {
                        lastDetails = details
                    }
                    lastFailure = YouTubeException(
                        "${client.name}: response had no directly playable stream",
                    )
                } catch (t: Throwable) {
                    lastFailure = t
                }
            }

            // Some clients fail playability but still return details+captions;
            // surface those so captions/assistant keep working even if video
            // playback is genuinely restricted for this video.
            lastDetails?.let { if (it.streams.isNotEmpty() || it.captionTracks.isNotEmpty()) return@withContext it }
            throw lastFailure ?: YouTubeException("All player clients failed for $videoId")
        }

    private fun clientNumericName(name: String): String = when (name) {
        "WEB" -> "1"
        "ANDROID" -> "3"
        "IOS" -> "5"
        "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> "7"
        else -> "1"
    }

    internal fun parsePlayerResponse(videoId: String, json: String): VideoDetails {
        val root = JSONObject(json)
        if (root.has("playabilityStatus")) {
            val status = root.getJSONObject("playabilityStatus").optString("status")
            if (status != "OK") {
                val reason = root.getJSONObject("playabilityStatus").optString("reason", status)
                throw YouTubeException("Video unavailable ($status): $reason")
            }
        }

        val details = root.optJSONObject("videoDetails")
            ?: throw YouTubeException("Malformed player response: no videoDetails")

        val streaming = root.optJSONObject("streamingData")
        val streams = mutableListOf<StreamFormat>()

        // "formats" are muxed (audio+video together); "adaptiveFormats" are
        // single-track — classify per source so video-only tracks are never
        // mistaken for playable muxed streams (silent playback bug).
        streaming?.optJSONArray("formats")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { o -> parseFormat(o, fromAdaptive = false)?.let { streams += it } }
            }
        }
        streaming?.optJSONArray("adaptiveFormats")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { o -> parseFormat(o, fromAdaptive = true)?.let { streams += it } }
            }
        }

        val captionTracks = root.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks")
            ?.let { arr ->
                (0 until arr.length()).map { i ->
                    val t = arr.getJSONObject(i)
                    CaptionTrack(
                        baseUrl = t.getString("baseUrl"),
                        languageCode = t.optString("languageCode", "en"),
                        name = t.optJSONObject("name")?.let { n ->
                            n.optJSONArray("runs")?.joinRuns() ?: n.optString("simpleText")
                        } ?: t.optString("languageCode", "en"),
                        isAutoGenerated = t.optString("kind") == "asr",
                    )
                }
            } ?: emptyList()

        return VideoDetails(
            id = videoId,
            title = details.optString("title", videoId),
            channelName = details.optString("author", ""),
            channelId = details.optString("channelId", ""),
            description = details.optString("shortDescription", ""),
            lengthSeconds = details.optLong("lengthSeconds", 0L),
            captionTracks = captionTracks,
            streams = streams,
            dashUrl = streaming?.optString("dashManifestUrl", "")
                ?: streaming?.optString("hlsManifestUrl", "") ?: "",
        )
    }

    private fun parseFormat(o: JSONObject, fromAdaptive: Boolean): StreamFormat? {
        // signatureCipher-gated formats carry no direct url — unusable without a
        // JS decipher engine, so they are skipped (mobile clients avoid them).
        val url = o.optString("url").takeIf { it.isNotBlank() } ?: return null
        val mime = o.optString("mimeType", "")
        val explicitAudio = o.has("hasAudio") && o.optBoolean("hasAudio", false)
        val explicitVideo = o.has("hasVideo") && o.optBoolean("hasVideo", false)
        val hasAudio = if (fromAdaptive) {
            mime.startsWith("audio") || explicitAudio
        } else {
            true // progressive "formats" entries are always muxed
        }
        val hasVideo = if (fromAdaptive) {
            mime.startsWith("video") || explicitVideo
        } else {
            true
        }
        if (!hasAudio && !hasVideo) return null
        return StreamFormat(
            itag = o.optInt("itag", 0),
            url = url,
            mimeType = mime,
            width = o.optInt("width", 0),
            height = o.optInt("height", 0),
            bitrate = o.optInt("bitrate", 0),
            hasAudio = hasAudio,
            hasVideo = hasVideo,
            contentLength = o.optLong("contentLength", 0L),
        )
    }

    // endregion

    // region Captions

    /**
     * Downloads a caption track as plain cues.
     * The track baseUrl accepts `&fmt=json3` for structured timestamps.
     */
    suspend fun captionCues(track: CaptionTrack): List<CaptionCue> =
        withContext(Dispatchers.IO) {
            val separator = if (track.baseUrl.contains("?")) "&" else "?"
            val url = "${track.baseUrl}${separator}fmt=json3"

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val body = requestManager.http(
                key = "yt:captions:${track.languageCode}:${track.baseUrl.hashCode()}",
                request = request,
                timeoutMs = 20_000,
            ).use { it.body?.string().orEmpty() }

            parseJson3Captions(body)
        }

    internal fun parseJson3Captions(json: String): List<CaptionCue> {
        val root = JSONObject(json)
        val events = root.optJSONArray("events") ?: return emptyList()
        val cues = mutableListOf<CaptionCue>()
        for (i in 0 until events.length()) {
            val e = events.optJSONObject(i) ?: continue
            val start = e.optLong("tStartMs", -1)
            val duration = e.optLong("dDurationMs", -1)
            if (start < 0 || duration < 0) continue
            val segs = e.optJSONArray("segs") ?: continue
            val text = (0 until segs.length())
                .mapNotNull { segs.optJSONObject(it)?.optString("utf8") }
                .joinToString("")
                .replace(' ', ' ')
                .trim()
            if (text.isEmpty()) continue
            cues += CaptionCue(startMs = start, endMs = start + duration, text = text)
        }
        return cues
    }

    // endregion

    // region Parsing helpers

    private fun JSONArray.joinRuns(): String =
        (0 until length()).mapNotNull { optJSONObject(it)?.optString("text") }.joinToString("")

    private fun parseDuration(text: String): Long {
        if (text.isBlank()) return 0L
        val parts = text.split(":").mapNotNull { it.trim().toIntOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            2 -> parts[0] * 60L + parts[1]
            1 -> parts[0].toLong()
            else -> 0L
        }
    }

    private fun thumbnailFor(videoId: String): String =
        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    /** Depth-first walk collecting every renderer object of interest. */
    private fun collectRenderers(
        node: JSONObject,
        visitor: (JSONObject, String) -> Unit,
    ) {
        val keys = node.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = node.opt(key)) {
                is JSONObject -> {
                    visitor(value, key)
                    collectRenderers(value, visitor)
                }
                is JSONArray -> {
                    for (i in 0 until value.length()) {
                        value.optJSONObject(i)?.let { child ->
                            visitor(child, key)
                            collectRenderers(child, visitor)
                        }
                    }
                }
            }
        }
    }

    private fun findContinuationToken(node: JSONObject): String? {
        var found: String? = null
        collectRenderers(node) { obj, _ ->
            if (found == null && obj.has("continuationCommand")) {
                found = obj.optString("token").takeIf { it.isNotEmpty() }
            }
            if (found == null && obj.has("serializedContinuationCommand")) {
                found = obj.optString("token").takeIf { it.isNotEmpty() }
            }
        }
        return found
    }

    private fun findFirstString(node: JSONObject?, field: String): String? {
        if (node == null) return null
        node.optJSONObject(field)?.let { o ->
            o.optJSONArray("runs")?.joinRuns()?.takeIf { it.isNotEmpty() }?.let { return it }
            o.optString("content").takeIf { it.isNotEmpty() }?.let { return it }
            o.optString("simpleText").takeIf { it.isNotEmpty() }?.let { return it }
        }
        node.optString(field).takeIf { it.isNotEmpty() && !it.startsWith("{") }?.let { return it }
        // One level deeper for nested view models.
        val keys = node.keys()
        while (keys.hasNext()) {
            val child = node.optJSONObject(keys.next()) ?: continue
            findFirstString(child, field)?.let { return it }
        }
        return null
    }

    private fun findThumbnailUrl(node: JSONObject?): String? {
        if (node == null) return null
        node.optJSONObject("thumbnailViewModel")?.let { tvm ->
            findThumbnailUrl(tvm)?.let { return it }
        }
        node.optJSONArray("thumbnails")?.let { arr ->
            if (arr.length() > 0) {
                arr.optJSONObject(arr.length() - 1)?.optString("url")
                    ?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        val keys = node.keys()
        while (keys.hasNext()) {
            findThumbnailUrl(node.optJSONObject(keys.next()))?.let { return it }
        }
        return null
    }


    // endregion

    class YouTubeException(message: String) : Exception(message)
}
