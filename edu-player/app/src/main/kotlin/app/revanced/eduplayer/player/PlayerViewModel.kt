package app.revanced.eduplayer.player

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import app.revanced.eduplayer.EduPlayerApp
import app.revanced.eduplayer.ai.CaptionTranslator
import app.revanced.eduplayer.ai.ContentGate
import app.revanced.eduplayer.ai.DubbingPipeline
import app.revanced.eduplayer.ai.EducationalAssistant
import app.revanced.eduplayer.captions.SrtExporter
import app.revanced.eduplayer.data.HistoryRepository
import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.youtube.CaptionCue
import app.revanced.eduplayer.youtube.CaptionTrack
import app.revanced.eduplayer.youtube.YouTubeClient
import app.revanced.eduplayer.youtube.VideoDetails
import app.revanced.eduplayer.youtube.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class GateUiState { CHECKING, PASSED, BLOCKED, DISABLED, ERROR }

/**
 * Owns the single playback engine plus all AI-side player state.
 *
 * The play flow mandated by the product spec:
 *   user presses PLAY → fetch details → run the AI Decider content gate →
 *   play or block (with reason).
 *
 * The [ExoPlayer] instance lives here (application-scoped) so audio keeps
 * playing while the user moves between screens; it is released when the
 * player destination leaves the back stack.
 */
class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as EduPlayerApp
    val settings = app.settings
    private val requestManager = app.requestManager
    private val decider = app.aiDecider

    val yt = YouTubeClient(requestManager)
    val translator = CaptionTranslator(application, settings, requestManager, decider)
    val gate = ContentGate(settings, requestManager, decider)
    val assistant = EducationalAssistant(settings, requestManager, decider)
    val dubbing = DubbingPipeline(settings, requestManager, decider, translator)
    private val history = HistoryRepository(settings)

    // region Playback engine

    val player: ExoPlayer = ExoPlayer.Builder(application)
        .setHandleAudioBecomingNoisy(true)
        .build()

    // endregion

    // region UI state

    var videoId: String by mutableStateOf("")
        private set
    var details: VideoDetails? by mutableStateOf(null)
        private set
    var gateState: GateUiState by mutableStateOf(GateUiState.CHECKING)
        private set
    var gateReason: String by mutableStateOf("")
        private set
    var gateVerdictText: String by mutableStateOf("")
        private set
    var loading: Boolean by mutableStateOf(true)
        private set
    var errorMessage: String? by mutableStateOf(null)
        private set

    var sourceCues: List<CaptionCue> by mutableStateOf(emptyList())
        private set
    var translatedCues: List<CaptionCue>? by mutableStateOf(null)
        private set
    var captionTrack: CaptionTrack? by mutableStateOf(null)
        private set
    var availableTracks: List<CaptionTrack> by mutableStateOf(emptyList())
        private set
    var translationProgress: String? by mutableStateOf(null)
        private set
    var translationError: String? by mutableStateOf(null)
        private set

    var relatedVideos: List<VideoItem> by mutableStateOf(emptyList())
        private set

    var playbackError: String? by mutableStateOf(null)
        private set
    var availableHeights: List<Int> by mutableStateOf(emptyList())
        private set
    var selectedHeight: Int by mutableStateOf(0)
        private set
    var playbackSpeed: Float by mutableStateOf(1.0f)
        private set

    private var preparedVideo: VideoDetails? = null
    private var captionJob: Job? = null
    private var loadedForId: String? = null

    // endregion

    // region Load + gate

    /** Entry point: called once per video (idempotent across recompositions). */
    fun load(id: String) {
        if (loadedForId == id) return
        loadedForId = id
        videoId = id
        loading = true
        errorMessage = null
        gateState = if (settings.contentGateMode == SettingsRepository.MODE_OFF) {
            GateUiState.DISABLED
        } else {
            GateUiState.CHECKING
        }

        viewModelScope.launch {
            try {
                val vid = withContext(Dispatchers.IO) { yt.videoDetails(id) }
                details = vid
                preparedVideo = vid
                history.addWatch(
                    VideoItem(
                        id = vid.id,
                        title = vid.title,
                        channelName = vid.channelName,
                        channelId = vid.channelId,
                        durationSeconds = vid.lengthSeconds,
                        thumbnailUrl = "https://i.ytimg.com/vi/${vid.id}/hqdefault.jpg",
                        description = vid.description,
                    ),
                )

                // ── AI DECIDER CONTENT GATE (product requirement) ──
                if (gateState != GateUiState.DISABLED) {
                    val result = gate.evaluate(
                        VideoItem(
                            id = vid.id,
                            title = vid.title,
                            channelName = vid.channelName,
                            thumbnailUrl = "",
                            description = vid.description,
                        ),
                    )
                    gateVerdictText = when (result.verdict) {
                        ContentGate.Verdict.EDUCATIONAL -> "Educational"
                        ContentGate.Verdict.NON_EDUCATIONAL -> "Not educational"
                        ContentGate.Verdict.UNKNOWN -> "Undecided"
                    }
                    gateReason = result.reason
                    gateState = if (gate.shouldBlock(result)) {
                        GateUiState.BLOCKED
                    } else {
                        GateUiState.PASSED
                    }
                }

                if (gateState != GateUiState.BLOCKED) {
                    startPlayback(vid)
                }

                // Captions + related run alongside; failures never block playback.
                fetchCaptions(vid)
                fetchRelated(vid)
            } catch (t: Throwable) {
                errorMessage = "Could not load video: ${t.message ?: t.javaClass.simpleName}"
                gateState = GateUiState.ERROR
            } finally {
                loading = false
            }
        }
    }

    /** "Play anyway" from the block dialog / retry after error. */
    fun overrideGateAndPlay() {
        val vid = preparedVideo ?: return
        gateState = GateUiState.PASSED
        startPlayback(vid)
    }

    private fun startPlayback(vid: VideoDetails) {
        val progressive = vid.streams
            .filter { it.hasAudio && it.hasVideo && it.url.isNotBlank() }
            .sortedBy { it.height }

        availableHeights = progressive.map { it.height }.distinct()
        selectedHeight = availableHeights.maxOrNull() ?: 0

        val mediaItem = when {
            progressive.isNotEmpty() -> {
                val best = progressive.last()
                MediaItem.fromUri(best.url)
            }
            vid.dashUrl.isNotBlank() -> {
                MediaItem.Builder()
                    .setUri(vid.dashUrl)
                    .setMimeType(MimeTypes.APPLICATION_MPD)
                    .build()
            }
            else -> {
                playbackError = "No compatible stream was returned for this video."
                return
            }
        }

        playbackError = null
        player.setMediaItem(mediaItem)
        player.playWhenReady = true
        player.playbackParameters = PlaybackParameters(playbackSpeed)
        player.prepare()
    }

    fun selectResolution(height: Int) {
        val vid = preparedVideo ?: return
        val match = vid.streams
            .filter { it.hasAudio && it.hasVideo && it.height == height }
            .maxByOrNull { it.bitrate } ?: return
        val position = player.currentPosition
        selectedHeight = height
        player.setMediaItem(MediaItem.fromUri(match.url))
        player.seekTo(position)
        player.prepare()
    }

    fun setSpeed(speed: Float) {
        playbackSpeed = speed
        player.playbackParameters = PlaybackParameters(speed)
    }

    fun retryPlayback() {
        val vid = preparedVideo ?: return
        startPlayback(vid)
    }

    // endregion

    // region Captions + translation

    private suspend fun fetchCaptions(vid: VideoDetails) {
        availableTracks = vid.captionTracks
        if (vid.captionTracks.isEmpty()) return

        val deviceLang = java.util.Locale.getDefault().language
        val track = vid.captionTracks.firstOrNull { it.languageCode == deviceLang && !it.isAutoGenerated }
            ?: vid.captionTracks.firstOrNull { it.languageCode == "en" && !it.isAutoGenerated }
            ?: vid.captionTracks.firstOrNull { !it.isAutoGenerated }
            ?: vid.captionTracks.first()

        captionTrack = track
        runCatching {
            withContext(Dispatchers.IO) { yt.captionCues(track) }
        }.onSuccess { cues ->
            sourceCues = cues
            // Auto-translate when the target differs and captions are on.
            val target = settings.effectiveTargetLanguage()
            if (settings.captionsEnabled && target != track.languageCode && settings.apiKey != null) {
                translateTo(target)
            }
        }.onFailure {
            // Captions unavailable — surfaced via empty sourceCues.
        }
    }

    fun switchCaptionTrack(track: CaptionTrack) {
        captionJob?.cancel()
        captionJob = viewModelScope.launch {
            captionTrack = track
            translatedCues = null
            runCatching {
                withContext(Dispatchers.IO) { yt.captionCues(track) }
            }.onSuccess { sourceCues = it }
                .onFailure { translationError = "Caption fetch failed: ${it.message}" }
        }
    }

    fun translateTo(language: String) {
        val track = captionTrack ?: run {
            translationError = "No captions available to translate."
            return
        }
        if (sourceCues.isEmpty()) {
            translationError = "Transcript not loaded yet — try again in a moment."
            return
        }
        captionJob?.cancel()
        captionJob = viewModelScope.launch {
            translationError = null
            translationProgress = "Starting…"
            runCatching {
                translator.translateCues(
                    videoId = videoId,
                    sourceLanguage = track.languageCode,
                    targetLanguage = language,
                    cues = sourceCues,
                ) { done, total -> translationProgress = "Translating $done/$total" }
            }.onSuccess {
                translatedCues = it
                translationProgress = null
            }.onFailure { t ->
                translationProgress = null
                translationError = "Translation failed: ${t.message}"
            }
        }
    }

    fun clearTranslation() {
        translatedCues = null
        translationProgress = null
        translationError = null
    }

    // endregion

    // region Related (educational discovery)

    private suspend fun fetchRelated(vid: VideoDetails) {
        runCatching {
            val topic = vid.title.split(Regex("[^A-Za-z0-9+ ]")).joinToString(" ")
                .split(" ").filter { it.length > 3 }.take(6).joinToString(" ")
                .ifBlank { vid.channelName }
            withContext(Dispatchers.IO) { yt.search(topic) }
        }.onSuccess { page ->
            relatedVideos = page.videos.filter { it.id != vid.id }.take(10)
        }
    }

    // endregion

    // region Subtitle export

    /**
     * Saves the current captions (translated when available, else original)
     * as an .srt file in the app's downloads dir. Returns the file path or an
     * error message. No runtime permission needed (app-specific storage).
     */
    fun saveSubtitleFile(): String {
        val cues = translatedCues ?: sourceCues
        if (cues.isEmpty()) return "No captions to save."
        val track = captionTrack
        val lang = settings.effectiveTargetLanguage()
        val suffix = if (translatedCues != null) "translated" else track?.languageCode ?: "orig"
        return try {
            val dir = java.io.File(
                getApplication<Application>().getExternalFilesDir(null),
                "downloads",
            )
            val file = SrtExporter.save(
                dir,
                "${videoId}_$suffix",
                cues,
            )
            "Saved: ${file.name}"
        } catch (t: Throwable) {
            "Save failed: ${t.message}"
        }
    }

    // endregion

    // region Assistant

    suspend fun runAssistant(action: EducationalAssistant.Action): EducationalAssistant.AssistantResult {
        val vid = details ?: return EducationalAssistant.AssistantResult(
            false, "Video details not loaded.", false, "-",
        )
        val cues = translatedCues ?: sourceCues
        return assistant.run(
            action = action,
            videoTitle = vid.title,
            cues = cues,
            selectionStartMs = player.currentPosition,
        )
    }

    // endregion

    override fun onCleared() {
        player.release()
        super.onCleared()
    }
}
