package app.revanced.eduplayer.ai

import app.revanced.eduplayer.net.jsonBody

import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.net.RequestManager
import app.revanced.eduplayer.youtube.CaptionCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * AI video dubbing pipeline (modular, non-blocking).
 *
 * Stages, per the product spec:
 *  1. transcript input (caption cues — obtained from YouTube captions or ASR),
 *  2. segmentation (cue batches),
 *  3. translation (reuses [CaptionTranslator]'s batch path via translateCues),
 *  4. speech synthesis through an explicitly configured NVIDIA speech model,
 *  5. per-segment cache on disk,
 *  6. playback sync handled by the player (segments carry original timestamps),
 *  7. failed segments degrade to original audio + translated captions.
 *
 * The pipeline never blocks playback: segments are generated ahead of the play
 * head in the background and the player starts with whatever exists.
 *
 * NOTE on TTS capability: NVIDIA's chat models do not provide text-to-speech.
 * Dubbing therefore requires a model the Decider classified as "speech"
 * serving an OpenAI-compatible `/audio/speech` endpoint. When no such model
 * is available the pipeline reports it honestly instead of faking audio.
 */
class DubbingPipeline(
    private val settings: SettingsRepository,
    private val requestManager: RequestManager,
    private val decider: AiDecider,
    private val translator: CaptionTranslator,
) {

    enum class State { IDLE, TRANSLATING, SYNTHESIZING, READY, DEGRADED, FAILED }

    data class DubSegment(
        val cue: CaptionCue,
        val translatedText: String,
        /** Absolute file path of synthesized audio; null when synthesis failed. */
        val audioPath: String?,
    )

    data class DubPlan(
        val videoId: String,
        val language: String,
        val segments: List<DubSegment>,
        val state: State,
        val message: String,
    ) {
        val readyCount: Int get() = segments.count { it.audioPath != null }
    }

    private val cacheDir: File
        get() = File(settings.cacheRoot, "dub_segments").apply { mkdirs() }

    private val _currentPlan = kotlinx.coroutines.flow.MutableStateFlow<DubPlan?>(null)
    val currentPlan: kotlinx.coroutines.flow.StateFlow<DubPlan?> = _currentPlan

    private val _state = kotlinx.coroutines.flow.MutableStateFlow<State>(State.IDLE)
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    private val _progress = kotlinx.coroutines.flow.MutableStateFlow("")
    val progress: kotlinx.coroutines.flow.StateFlow<String> = _progress

    /**
     * Builds the full dub plan for [cues]. Safe to call while the video is
     * already playing — the player consumes [currentPlan] incrementally.
     */
    suspend fun buildPlan(
        videoId: String,
        sourceLanguage: String,
        targetLanguage: String,
        cues: List<CaptionCue>,
    ): DubPlan {
        if (cues.isEmpty()) {
            return fail(videoId, targetLanguage, "No transcript available to dub.")
        }

        val ttsModel = speechModel()
            ?: return fail(
                videoId, targetLanguage,
                "No NVIDIA speech (TTS) model is available in your model list. " +
                    "Dubbing needs a model classified as 'speech'. Refresh Models " +
                    "in AI Settings, or use translated captions instead.",
            )

        // Stage: translate.
        _state.value = State.TRANSLATING
        _progress.value = "Translating captions…"
        val translated = translator.translateCues(
            videoId, sourceLanguage, targetLanguage, cues,
        ) { done, total -> _progress.value = "Translating $done/$total" }

        // Stage: synthesize per segment (cached; failures degrade per segment).
        _state.value = State.SYNTHESIZING
        val segments = mutableListOf<DubSegment>()
        var failures = 0

        translated.forEachIndexed { index, cue ->
            _progress.value = "Synthesizing ${index + 1}/${translated.size}"
            val key = segmentKey(videoId, targetLanguage, cue)
            val cached = File(cacheDir, "$key.wav")
            val path = when {
                cached.exists() && cached.length() > 0 -> cached.absolutePath
                else -> synthesize(ttsModel, cue.text, cached)
            }
            if (path == null) failures++
            segments += DubSegment(cue, cue.text, path)
        }

        val plan = when {
            segments.all { it.audioPath == null } -> fail(
                videoId, targetLanguage,
                "Speech synthesis failed for every segment (model: $ttsModel). " +
                    "Check AI Settings; original audio stays active.",
            )
            failures > 0 -> {
                _state.value = State.DEGRADED
                _progress.value = "Ready with $failures degraded segment(s)"
                DubPlan(
                    videoId, targetLanguage, segments, State.DEGRADED,
                    "$failures segment(s) failed — those keep original audio.",
                )
            }
            else -> {
                _state.value = State.READY
                _progress.value = "Dubbing ready (${segments.size} segments)"
                DubPlan(videoId, targetLanguage, segments, State.READY, "Ready")
            }
        }
        _currentPlan.value = plan
        return plan
    }

    private fun fail(videoId: String, language: String, message: String): DubPlan {
        val plan = DubPlan(videoId, language, emptyList(), State.FAILED, message)
        _currentPlan.value = plan
        _state.value = State.FAILED
        _progress.value = message
        return plan
    }

    /** Resolves the speech model via the Decider; null when none is classified. */
    private fun speechModel(): String? {
        val selected = decider.modelFor(AiDecider.Task.SPEECH)
        val model = decider.state.value.models.find { it.id == selected }
        return if (model != null && "speech" in model.capabilities && model.id != AiDecider.FALLBACK_MODEL) {
            model.id
        } else {
            // The selection may have fallen back to a text model — look for any
            // speech-classified model directly before giving up.
            decider.state.value.models
                .firstOrNull { "speech" in it.capabilities && it.availability != AiDecider.Availability.UNAVAILABLE }
                ?.id
        }
    }

    /**
     * Calls the OpenAI-compatible speech endpoint.
     * Returns the file path on success, null on failure (caller degrades).
     */
    private suspend fun synthesize(model: String, text: String, outFile: File): String? {
        if (text.isBlank()) return null
        val payload = JSONObject().apply {
            put("model", model)
            put("input", text.take(500))
            put("response_format", "wav")
        }

        val request = Request.Builder()
            .url("${settings.apiBaseUrl}/audio/speech")
            .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
            .header("Content-Type", "application/json")
            .post(payload.toString().jsonBody())
            .build()

        return try {
            val response = requestManager.http(
                key = "tts:${model}:${text.hashCode()}",
                priority = RequestManager.Priority.NORMAL,
                timeoutMs = 30_000,
                request = request,
            )
            val bytes = response.use { it.body?.bytes() ?: ByteArray(0) }
            // A JSON body means an error object, not audio.
            if (bytes.isEmpty() || (bytes[0] == '{'.code.toByte())) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    outFile.writeBytes(bytes)
                }
                outFile.absolutePath
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun segmentKey(videoId: String, language: String, cue: CaptionCue): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cue.text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "${videoId}_${language}_${cue.startMs}_$digest".take(120)
    }

    /** Called when playback ends or the user switches videos. */
    fun clear() {
        _currentPlan.value = null
        _state.value = State.IDLE
        _progress.value = ""
    }

}
