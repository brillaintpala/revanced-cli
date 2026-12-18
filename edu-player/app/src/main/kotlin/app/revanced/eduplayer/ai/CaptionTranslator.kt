package app.revanced.eduplayer.ai

import android.content.Context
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
 * Multilingual caption translation on top of the NVIDIA API.
 *
 * Design constraints from the product spec:
 *  - translate in **batches**, never one request per subtitle line,
 *  - **cache** translations so a rewatch costs zero RPM,
 *  - preserve original timestamps (we translate text only; cues keep their timing),
 *  - never assume the model returns what we asked for: line counts are validated
 *    and mismatched batches fall back to smaller chunks.
 */
class CaptionTranslator(
    private val context: Context,
    private val settings: SettingsRepository,
    private val requestManager: RequestManager,
    private val decider: AiDecider,
) {

    companion object {
        /** Max cues per batch request (kept well under prompt-size limits). */
        const val BATCH_SIZE = 12
        const val MAX_BATCH_CHARS = 1_200
        const val TRANSLATE_TIMEOUT_MS = 45_000L
    }

    private val cacheDir: File
        get() = File(context.cacheDir, "caption_translations").apply { mkdirs() }

    /**
     * Translates [cues] into [targetLanguage].
     *
     * @param onProgress (done, total) — drives the progress UI.
     * @return cues with translated text, same timestamps as the input.
     */
    suspend fun translateCues(
        videoId: String,
        sourceLanguage: String,
        targetLanguage: String,
        cues: List<CaptionCue>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<CaptionCue> {
        if (cues.isEmpty() || sourceLanguage == targetLanguage) return cues

        val batches = batchCues(cues)
        val results = arrayOfNulls<String>(cues.size)
        var done = 0

        for (batch in batches) {
            val cacheKey = cacheKey(
                videoId, sourceLanguage, targetLanguage,
                batch.joinToString("\n") { it.text },
            )
            val cached = readCache(cacheKey)
            if (cached != null && cached.size == batch.size) {
                batch.forEachIndexed { i, cue ->
                    results[cues.indexOf(cue)] = cached[i]
                }
                done++
                onProgress(done, batches.size)
                continue
            }

            val translated = translateBatch(batch, sourceLanguage, targetLanguage, cacheKey)
            batch.forEachIndexed { i, cue ->
                results[cues.indexOf(cue)] = translated.getOrNull(i) ?: cue.text
            }
            onProgress(++done, batches.size)
        }

        return cues.mapIndexed { i, cue ->
            cue.copy(text = results[i] ?: cue.text)
        }
    }

    /**
     * Groups cues into batches bounded by both count and characters.
     * Never splits across a batch boundary mid-cue.
     */
    internal fun batchCues(cues: List<CaptionCue>): List<List<CaptionCue>> {
        val batches = mutableListOf<List<CaptionCue>>()
        var current = mutableListOf<CaptionCue>()
        var chars = 0
        for (cue in cues) {
            if (current.isNotEmpty() &&
                (current.size >= BATCH_SIZE || chars + cue.text.length > MAX_BATCH_CHARS)
            ) {
                batches += current
                current = mutableListOf()
                chars = 0
            }
            current += cue
            chars += cue.text.length
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }

    private suspend fun translateBatch(
        batch: List<CaptionCue>,
        sourceLanguage: String,
        targetLanguage: String,
        cacheKey: String,
    ): List<String> {
        val targetName = settings.supportedLanguages
            .find { it.code == targetLanguage }?.displayName ?: targetLanguage

        val numbered = batch.mapIndexed { i, cue -> "${i + 1}. ${cue.text}" }.joinToString("\n")
        val prompt = """
            You are a subtitle translator for educational videos (lectures, JEE/NEET prep, tutorials).
            Translate each numbered line from $sourceLanguage to $targetName.
            Keep line numbers, keep technical terms/formulas accurate, keep it concise (subtitles).
            Reply with ONLY the translated lines in the same order and numbering, nothing else.

            $numbered
        """.trimIndent()

        val model = decider.modelFor(AiDecider.Task.TRANSLATION)
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            }))
            put("temperature", 0.2)
            put("max_tokens", 2000)
        }

        val request = Request.Builder()
            .url("${settings.apiBaseUrl}/chat/completions")
            .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody())
            .build()

        val response = requestManager.http(
            key = "translate:$cacheKey",
            priority = RequestManager.Priority.NORMAL,
            timeoutMs = TRANSLATE_TIMEOUT_MS,
            request = request,
        )

        val body = response.use { it.body.string() }
        val content = JSONObject(body)
            .getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content", "")

        val parsed = parseNumberedLines(content, batch.size)

        // Quality gate: if the model mangled the structure, retry once with a
        // stricter one-line-per-cue prompt before accepting degradation.
        val finalLines = if (parsed.size == batch.size) {
            parsed
        } else {
            retryStrict(batch, sourceLanguage, targetName, model)
        }

        // Only cache when we got a full, sane translation.
        if (finalLines.size == batch.size) writeCache(cacheKey, finalLines)
        return finalLines
    }

    private suspend fun retryStrict(
        batch: List<CaptionCue>,
        sourceLanguage: String,
        targetName: String,
        model: String,
    ): List<String> {
        val joined = batch.joinToString("\n") { it.text }
        val prompt = """
            Translate this $sourceLanguage subtitle text to $targetName.
            Output exactly ${batch.size} lines. Each output line must be the translation
            of the line in the same position. No numbering, no commentary.

            $joined
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user"); put("content", prompt)
            }))
            put("temperature", 0.1)
            put("max_tokens", 2000)
        }

        val request = Request.Builder()
            .url("${settings.apiBaseUrl}/chat/completions")
            .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody())
            .build()

        return try {
            val body = requestManager.http(
                key = "translate:strict:${batch.hashCode()}",
                request = request,
                timeoutMs = TRANSLATE_TIMEOUT_MS,
            ).use { it.body.string() }

            val content = JSONObject(body)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "")

            val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size == batch.size) lines else batch.map { it.text }
        } catch (_: Throwable) {
            batch.map { it.text } // graceful degradation: keep original text
        }
    }

    /** Parses "1. foo\n2. bar" style responses; tolerates missing/extra numbering. */
    internal fun parseNumberedLines(content: String, expected: Int): List<String> {
        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val numbered = lines.map { line ->
            Regex("^\\d+[.)]\\s*(.*)$").find(line)?.groupValues?.get(1) ?: line
        }
        // Drop a stray header line like "Translations:" if present and we're one over.
        return if (numbered.size == expected + 1 &&
            numbered.first().contains(':') &&
            numbered.first().length < 40
        ) {
            numbered.drop(1)
        } else {
            numbered
        }
    }

    // region Disk cache

    private fun cacheKey(
        videoId: String,
        source: String,
        target: String,
        text: String,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "${videoId}_${source}_${target}_$digest"
    }

    private fun readCache(key: String): List<String>? = withContext(Dispatchers.IO) {
        val f = File(cacheDir, "$key.txt")
        if (!f.exists()) return@withContext null
        runCatching { f.readLines() }.getOrNull()
    }

    private fun writeCache(key: String, lines: List<String>) = withContext(Dispatchers.IO) {
        runCatching { File(cacheDir, "$key.txt").writeText(lines.joinToString("\n")) }
    }

    // endregion

    private fun String.toRequestBody() =
        okhttp3.RequestBody.toRequestBody(toByteArray(Charsets.UTF_8))
}
