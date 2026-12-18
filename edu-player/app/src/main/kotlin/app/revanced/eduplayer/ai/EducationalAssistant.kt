package app.revanced.eduplayer.ai

import app.revanced.eduplayer.net.jsonBody

import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.net.RequestManager
import app.revanced.eduplayer.youtube.CaptionCue
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Educational AI assistant operating strictly on video transcripts.
 *
 * Never invents content: every response is grounded in the cue text passed in,
 * and every caller can tell whether a transcript existed at all.
 */
class EducationalAssistant(
    private val settings: SettingsRepository,
    private val requestManager: RequestManager,
    private val decider: AiDecider,
) {

    enum class Action(
        val label: String,
        val systemHint: String,
    ) {
        SUMMARIZE("Summarize lecture", "Write a concise summary of this lecture transcript."),
        NOTES("Revision notes", "Produce structured revision notes as bullet points."),
        FORMULAS("Extract formulas", "Extract every formula, equation and key relation. Use plain text notation."),
        FLASHCARDS("Flashcards", "Create 8 Q&A flashcards from this transcript. Format: Q: ... / A: ..."),
        QUESTIONS("Practice questions", "Create 6 practice questions with increasing difficulty. Answer key at the end."),
        CHAPTERS("Chapter notes", "Split the transcript into chapters with a title and 1-2 line notes each."),
        EXPLAIN("Explain segment", "Explain the selected transcript segment in simpler language, step by step."),
    }

    data class AssistantResult(
        val ok: Boolean,
        val text: String,
        val hadTranscript: Boolean,
        val model: String,
    )

    /**
     * Runs [action] over the transcript.
     *
     * @param cues full transcript, or the selected range for [Action.EXPLAIN].
     * @param selectionStartMs for segment-scoped explanations.
     */
    suspend fun run(
        action: Action,
        videoTitle: String,
        cues: List<CaptionCue>,
        selectionStartMs: Long? = null,
    ): AssistantResult {
        if (cues.isEmpty()) {
            return AssistantResult(
                ok = false,
                text = "No transcript is available for this video, so the assistant " +
                    "cannot answer from real content. Try enabling captions or " +
                    "choosing a video with subtitles.",
                hadTranscript = false,
                model = "-",
            )
        }

        val scopeCues = if (action == Action.EXPLAIN && selectionStartMs != null) {
            cues.filter { it.startMs in (selectionStartMs - 30_000)..(selectionStartMs + 30_000) }
                .ifEmpty { cues.take(20) }
        } else {
            cues
        }

        // Bound transcript size: ~6k chars is plenty for a strong small model.
        val transcript = scopeCues.joinToString(" ") { it.text }.take(6_000)
        val model = decider.modelFor(AiDecider.Task.TEXT)

        val prompt = buildString {
            append("You are the in-player study assistant for an educational video app.\n")
            append("Use ONLY the transcript below. If the answer is not in it, say so.\n")
            append("Video: ").append(videoTitle).append('\n')
            append("Task: ").append(action.systemHint).append('\n')
            if (action == Action.EXPLAIN && selectionStartMs != null) {
                append("Focus on the segment around ")
                append(formatTime(selectionStartMs)).append(".\n")
            }
            append("\nTranscript:\n").append(transcript)
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user"); put("content", prompt)
            }))
            put("temperature", 0.3)
            put("max_tokens", 1200)
        }

        val request = Request.Builder()
            .url("${settings.apiBaseUrl}/chat/completions")
            .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
            .header("Content-Type", "application/json")
            .post(payload.toString().jsonBody())
            .build()

        return try {
            val body = requestManager.http(
                key = "assistant:${action.name}:${videoTitle.hashCode()}",
                priority = RequestManager.Priority.NORMAL,
                timeoutMs = 60_000,
                request = request,
            ).use { it.body?.string().orEmpty() }

            val content = JSONObject(body)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "")

            if (content.isBlank()) {
                AssistantResult(false, "The model returned an empty response.", true, model)
            } else {
                AssistantResult(true, content, true, model)
            }
        } catch (t: Throwable) {
            AssistantResult(
                ok = false,
                text = "Assistant request failed: ${t.message}. " +
                    "Check the AI Settings screen and your RPM usage.",
                hadTranscript = true,
                model = model,
            )
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = ms / 1000
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

}
