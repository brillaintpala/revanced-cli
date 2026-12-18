package app.revanced.eduplayer.ai

import app.revanced.eduplayer.net.jsonBody

import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.net.RequestManager
import app.revanced.eduplayer.youtube.VideoItem
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pre-playback content gate: when the user presses PLAY, the AI Decider's
 * selected fast/small model classifies whether the video is educational.
 *
 * Modes (SettingsRepository.contentGateMode):
 *  - "gate"   → non-educational videos are blocked with a reason,
 *  - "inform" → verdict shown but playback proceeds,
 *  - "off"    → no request is made (RPM preserved).
 *
 * Verdicts are cached per video so a rewatch never re-sends the request.
 */
class ContentGate(
    private val settings: SettingsRepository,
    private val requestManager: RequestManager,
    private val decider: AiDecider,
) {

    enum class Verdict { EDUCATIONAL, NON_EDUCATIONAL, UNKNOWN }

    data class GateResult(
        val verdict: Verdict,
        val reason: String,
        val fromCache: Boolean,
        val model: String,
    )

    private val cache = LinkedHashMap<String, GateResult>()

    suspend fun evaluate(video: VideoItem): GateResult {
        if (settings.contentGateMode == SettingsRepository.MODE_OFF) {
            return GateResult(Verdict.UNKNOWN, "Gate disabled", fromCache = true, model = "-")
        }
        cache[video.id]?.let { return it.copy(fromCache = true) }

        val model = decider.modelFor(AiDecider.Task.GATE)
        val prompt = """
            Classify this YouTube video for a student-focused educational app.
            Answer EDUCATIONAL for lectures, JEE/NEET/exam prep, tutorials, academic
            explanations, documentaries with learning value, skill courses.
            Answer NON_EDUCATIONAL for vlogs, entertainment, gaming, music videos,
            pranks, sports highlights, product reviews with no teaching content.
            Reply with exactly one word: EDUCATIONAL or NON_EDUCATIONAL.
            Then one short line: why.

            Title: ${video.title}
            Channel: ${video.channelName}
            Description: ${video.description.take(400)}
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user"); put("content", prompt)
            }))
            put("temperature", 0)
            put("max_tokens", 60)
        }

        val request = Request.Builder()
            .url("${settings.apiBaseUrl}/chat/completions")
            .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
            .header("Content-Type", "application/json")
            .post(payload.toString().jsonBody())
            .build()

        val result = try {
            val body = requestManager.http(
                key = "gate:${video.id}",
                priority = RequestManager.Priority.HIGH, // user pressed play — interactive
                timeoutMs = 15_000,
                request = request,
            ).use { it.body?.string().orEmpty() }

            val content = JSONObject(body)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "")

            val verdict = when {
                content.contains("NON_EDUCATIONAL", ignoreCase = true) -> Verdict.NON_EDUCATIONAL
                content.contains("EDUCATIONAL", ignoreCase = true) -> Verdict.EDUCATIONAL
                else -> Verdict.UNKNOWN
            }
            val reason = content.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.contains("EDUCATIONAL", ignoreCase = true) }
                ?: "No reason given"
            GateResult(verdict, reason, fromCache = false, model = model)
        } catch (t: Throwable) {
            // Fail open: a network error must not lock the user out of playback.
            GateResult(Verdict.UNKNOWN, "Check unavailable: ${t.message}", fromCache = false, model = model)
        }

        cache[video.id] = result
        if (cache.size > 200) cache.remove(cache.keys.first())
        return result
    }

    /** True when playback should be blocked for this verdict in the current mode. */
    fun shouldBlock(result: GateResult): Boolean =
        settings.contentGateMode == SettingsRepository.MODE_GATE &&
            result.verdict == Verdict.NON_EDUCATIONAL

}
