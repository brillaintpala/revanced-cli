package app.revanced.eduplayer.ai

import app.revanced.eduplayer.net.jsonBody

import android.content.Context
import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.net.RequestManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * AI DECIDER — the model manager required by the product spec.
 *
 * Responsibilities:
 *  1. Fetch the available NVIDIA models dynamically (`GET {base}/models`).
 *  2. Classify models per task (translation / captioning / text / speech).
 *  3. Select the fastest suitable model, preferring the smallest one that still
 *     meets quality expectations — never the smallest blindly.
 *  4. Monitor availability; detect deprecated/discontinued models (404 on the
 *     model endpoint, or missing from a refreshed listing) and switch automatically.
 *  5. Refresh every 24 h automatically, or on demand via the Refresh Models button.
 *  6. Cache the last known working configuration so a failed refresh never
 *     bricks the app.
 *
 * Selection priority (product requirement order):
 *   API availability → lowest latency → smallest suitable model → output quality → free-tier fit.
 */
class AiDecider(
    private val context: Context,
    private val settings: SettingsRepository,
    private val requestManager: RequestManager,
) {

    enum class Task { TRANSLATION, CAPTIONING, TEXT, SPEECH, GATE }

    enum class Availability { UNKNOWN, AVAILABLE, UNAVAILABLE }

    data class ModelInfo(
        val id: String,
        val ownedBy: String = "",
        /** Inferred capability tags, e.g. "translation", "speech", "text". */
        val capabilities: Set<String> = emptySet(),
        /** Parameter count estimate parsed from the id (e.g. "8b" → 8). Null when unknown. */
        val sizeB: Double? = null,
        /** EWMA of observed latency in ms; null until first sample. */
        val latencyMs: Double? = null,
        val availability: Availability = Availability.UNKNOWN,
        /** Set when a probe failed permanently (404/410/unsupported). */
        val lastError: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("ownedBy", ownedBy)
            put("capabilities", JSONArray(capabilities.toList()))
            put("sizeB", sizeB ?: JSONObject.NULL)
            put("latencyMs", latencyMs ?: JSONObject.NULL)
            put("availability", availability.name)
            put("lastError", lastError ?: JSONObject.NULL)
        }

        companion object {
            fun fromJson(o: JSONObject): ModelInfo = ModelInfo(
                id = o.getString("id"),
                ownedBy = o.optString("ownedBy", ""),
                capabilities = o.optJSONArray("capabilities")?.let { arr ->
                    (0 until arr.length()).map { arr.getString(it) }.toSet()
                } ?: emptySet(),
                sizeB = if (o.isNull("sizeB")) null else o.optDouble("sizeB"),
                latencyMs = if (o.isNull("latencyMs")) null else o.optDouble("latencyMs"),
                availability = runCatching {
                    Availability.valueOf(o.optString("availability", "UNKNOWN"))
                }.getOrDefault(Availability.UNKNOWN),
                lastError = if (o.isNull("lastError")) null else o.optString("lastError"),
            )
        }
    }

    data class DeciderState(
        val models: List<ModelInfo> = emptyList(),
        /** task → chosen model id. */
        val selection: Map<Task, String> = emptyMap(),
        val lastRefreshMs: Long = 0L,
        val refreshing: Boolean = false,
        val refreshProgress: String? = null,
        val lastRefreshError: String? = null,
        /** True when the model list came from cache rather than the network. */
        val fromCache: Boolean = false,
    ) {
        val modelsForTask: (Task) -> List<ModelInfo> get() = { task ->
            models.filter { taskCapability(task) in it.capabilities }
        }
    }

    private val _state = MutableStateFlow(loadFromCache())
    val state: StateFlow<DeciderState> = _state

    companion object {
        const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000
        private const val PROBE_TIMEOUT_MS = 8_000L
        private const val LATENCY_ALPHA = 0.3

        /** Last-resort model when nothing is selectable (never assumed working). */
        const val FALLBACK_MODEL = "meta/llama-3.1-8b-instruct"

        /**
         * Picks the best single model for [task] from [models] using the mandated
         * priority: availability → latency → size (with a quality floor) → id.
         * Static so the ranking contract is unit-testable without Android.
         */
        fun selectModelsStatic(models: List<ModelInfo>, task: Task): String {
            val capability = taskCapability(task)
            val candidates = models.filter {
                capability in it.capabilities && it.availability != Availability.UNAVAILABLE
            }
            val best = candidates.minWithOrNull(
                compareBy<ModelInfo>(
                    // 1. Availability first: known-available beats unknown.
                    { if (it.availability == Availability.AVAILABLE) 0 else 1 },
                    // 2. Lowest observed latency.
                    { it.latencyMs ?: Double.MAX_VALUE },
                    // 3. Smallest *suitable* model: only after latency, and never
                    //    below a quality floor for text work (a 1b toy model loses
                    //    to an 8b one with equal latency).
                    { qualityFloorPenalty(task, it) },
                    { it.sizeB ?: Double.MAX_VALUE },
                    // 4. Stable tiebreak.
                    { it.id },
                ),
            )
            return best?.id ?: FALLBACK_MODEL
        }

        /**
         * Penalty added to the sort key so tiny models are not chosen blindly:
         * text/translation tasks below ~1B parameters sort after larger peers.
         */
        private fun qualityFloorPenalty(task: Task, model: ModelInfo): Int {
            val floor = when (task) {
                Task.TEXT, Task.GATE, Task.TRANSLATION, Task.CAPTIONING -> 1.0
                Task.SPEECH -> 0.0 // TTS models are typically small by design.
            }
            val size = model.sizeB ?: return 0 // unknown size: no penalty, ranked by latency
            return if (size < floor) 1 else 0
        }

        /**
         * Heuristic capability inference from model ids.
         * NVIDIA's catalogue does not expose a machine-readable capability matrix on
         * `GET /models`, so id semantics are the honest available signal — combined
         * with runtime probing which is the real source of truth (a model that
         * 404s or errors on its task endpoint is marked UNAVAILABLE and replaced).
         */
        fun inferCapabilities(modelId: String): Set<String> {
            val id = modelId.lowercase()
            val caps = mutableSetOf<String>()
            // Text/translation-capable generative models.
            if (LISTEN_KEYWORDS.any { id.contains(it) }) caps += "text"
            if (TRANSLATION_KEYWORDS.any { id.contains(it) }) caps += "translation"
            // Captioning: ASR/whisper-family or multimodal models.
            if (CAPTION_KEYWORDS.any { id.contains(it) }) caps += "captioning"
            // Speech: TTS family.
            if (SPEECH_KEYWORDS.any { id.contains(it) }) caps += "speech"
            // Content gate rides on any text model.
            if ("text" in caps) caps += "gate"
            return caps
        }

        private val LISTEN_KEYWORDS = listOf(
            "llama", "mistral", "mixtral", "nemotron", "phi", "gemma", "qwen",
            "chatglm", "glm", "falcon", "starcoder", "codellama", "nv-instruct",
            "nvidia/llama", "meta/", "microsoft/", "google/", "openai/",
        )
        private val TRANSLATION_KEYWORDS = listOf(
            "translate", "translation", "nllb", "mbart", "m2m100", "marian", "opus",
        )
        private val CAPTION_KEYWORDS = listOf(
            "whisper", "parakeet", "canary", "asr", "caption", "speech2text", "audio-instruct",
        )
        private val SPEECH_KEYWORDS = listOf(
            "tts", "text-to-speech", "fastpitch", "hifigan", "radtts", "riva", "speech2speech",
            "audio2audio", "vocoder", "magpie-tts", "lmdita",
        )

        /** Parses a parameter count hint like "llama-3.1-8b-instruct" → 8.0. */
        fun parseSize(modelId: String): Double? {
            val m = Regex("(\\d+(?:\\.\\d+)?)\\s*b\\b", RegexOption.IGNORE_CASE).find(modelId)
                ?: return null
            return m.groupValues[1].toDoubleOrNull()
        }

        fun taskCapability(task: Task): String = when (task) {
            Task.TRANSLATION -> "translation"
            Task.CAPTIONING -> "captioning"
            Task.TEXT -> "text"
            Task.SPEECH -> "speech"
            Task.GATE -> "gate"
        }
    }

    // region Refresh

    /**
     * Refreshes the model listing. Called automatically when the cache is older
     * than 24 h and manually from the Refresh Models button.
     *
     * @return human-readable summary for the settings screen.
     */
    suspend fun refresh(reason: String = "manual"): String {
        if (_state.value.refreshing) return "Refresh already in progress"

        _state.value = _state.value.copy(
            refreshing = true,
            refreshProgress = "Fetching model list…",
            lastRefreshError = null,
        )

        return try {
            val base = settings.apiBaseUrl
            val request = Request.Builder()
                .url("$base/models")
                .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
                .get()
                .build()

            val response = requestManager.http(
                key = "decider:models:$reason",
                priority = RequestManager.Priority.HIGH,
                timeoutMs = 20_000,
                request = request,
            )

            val body = response.use { it.body?.string().orEmpty() }
            val arr = JSONObject(body).getJSONArray("data")
            val fetched = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val id = o.getString("id")
                val previous = _state.value.models.find { it.id == id }
                ModelInfo(
                    id = id,
                    ownedBy = o.optString("owned_by", ""),
                    capabilities = previous?.capabilities ?: inferCapabilities(id),
                    sizeB = previous?.sizeB ?: parseSize(id),
                    latencyMs = previous?.latencyMs,
                    // Fresh listing = known-good presence; probes refine this.
                    availability = Availability.AVAILABLE,
                    lastError = null,
                )
            }

            if (fetched.isEmpty()) throw IllegalStateException("Model list was empty")

            // Models that vanished from the listing are discontinued — that is the
            // "end of service" detection: never assume a previously working model lives.
            val known = _state.value.models.map { it.id }.toSet()
            val gone = known - fetched.map { it.id }.toSet()

            val selection = selectModels(fetched)

            val newState = DeciderState(
                models = fetched,
                selection = selection,
                lastRefreshMs = System.currentTimeMillis(),
                refreshing = false,
                refreshProgress = null,
                lastRefreshError = null,
                fromCache = false,
            )
            _state.value = newState
            persist(newState)
            settings.modelLastRefreshMs = newState.lastRefreshMs

            val chosen = selection.entries.joinToString(", ") { "${it.key}→${it.value}" }
            buildString {
                append("Refreshed ${fetched.size} models ($reason) in listing.")
                if (gone.isNotEmpty()) append(" Discontinued: ${gone.joinToString()}.")
                append(" Selected: $chosen.")
            }
        } catch (t: Throwable) {
            // Keep the last known working configuration on failure.
            val fallback = _state.value
            _state.value = fallback.copy(
                refreshing = false,
                refreshProgress = null,
                lastRefreshError = t.message ?: t.javaClass.simpleName,
                fromCache = fallback.models.isNotEmpty(),
            )
            "Refresh failed: ${t.message}. ${fallback.models.size} cached model(s) retained."
        }
    }

    /** True when the automatic 24 h refresh is due. */
    fun isAutoRefreshDue(): Boolean {
        val last = settings.modelLastRefreshMs
        return last == 0L || System.currentTimeMillis() - last > REFRESH_INTERVAL_MS
    }

    /** Kicks the automatic refresh when due (called from app start / settings screen). */
    suspend fun autoRefreshIfDue() {
        if (isAutoRefreshDue() && settings.apiKey != null) refresh("auto-24h")
    }

    // endregion

    // region Selection

    /**
     * Picks the best model per task using the mandated priority:
     * availability → latency → size → quality-proxy → free-tier fit.
     * Delegates to the static, unit-tested implementation.
     */
    fun selectModels(models: List<ModelInfo>): Map<Task, String> =
        Task.entries.associateWith { task -> selectModelsStatic(models, task) }

    /** Current model for [task], falling back to the auto-selected one. */
    fun modelFor(task: Task): String {
        _state.value.selection[task]?.let { return it }
        return selectModels(_state.value.models).getOrElse(task) { FALLBACK_MODEL }
    }

    /** Human-readable status block for the AI Settings screen. */
    fun describeSelection(): String {
        val s = _state.value
        if (s.models.isEmpty()) return "No models fetched yet."
        return Task.entries.joinToString("\n") { task ->
            val id = modelFor(task)
            val m = s.models.find { it.id == id }
            val lat = m?.latencyMs?.let { " · ${it.toInt()}ms" } ?: ""
            val size = m?.sizeB?.let { " · ${it}B" } ?: ""
            "${task.name.lowercase()}: $id$lat$size [${m?.availability ?: Availability.UNKNOWN}]"
        }
    }

    // endregion

    // region Probing + latency

    /**
     * Probes a single model with a 1-token request to confirm end-of-service.
     * Marks the model UNAVAILABLE on 404/410/"model not found" style failures and
     * re-runs selection so the Decider switches to a working alternative.
     */
    suspend fun probe(modelId: String, task: Task = Task.TEXT): String {
        val base = settings.apiBaseUrl
        val payload = JSONObject().apply {
            put("model", modelId)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user"); put("content", "ping")
            }))
            put("max_tokens", 1)
            put("temperature", 0)
        }

        val request = Request.Builder()
            .url("$base/chat/completions")
            .header("Authorization", "Bearer ${settings.apiKey ?: ""}")
            .header("Content-Type", "application/json")
            .post(payload.toString().jsonBody())
            .build()

        val started = System.currentTimeMillis()
        return try {
            val response = requestManager.http(
                key = "decider:probe:$modelId",
                priority = RequestManager.Priority.HIGH,
                timeoutMs = PROBE_TIMEOUT_MS,
                request = request,
                expectSuccess = false,
            )
            val elapsed = System.currentTimeMillis() - started
            val code = response.code
            val body = response.use { it.body?.string().orEmpty().take(500) }

            when {
                code == 404 || code == 410 ||
                    body.contains("model", ignoreCase = true) && body.contains("not found", ignoreCase = true) ||
                    body.contains("does not exist", ignoreCase = true) ||
                    body.contains("deprecated", ignoreCase = true) -> {
                    markUnavailable(modelId, "HTTP $code")
                    "UNAVAILABLE (HTTP $code) — switched to ${modelFor(task)}"
                }
                code == 401 || code == 403 -> {
                    markUnavailable(modelId, "HTTP $code auth/free-tier")
                    "NOT FREE-TIER or unauthorized (HTTP $code)"
                }
                code in 400..499 -> {
                    // Unsupported parameters etc. — not proof of deprecation, but
                    // the model cannot serve this task through this endpoint.
                    markUnavailable(modelId, "HTTP $code")
                    "UNSUPPORTED for task (HTTP $code) — switched to ${modelFor(task)}"
                }
                code == 429 -> "Rate limited — probe deferred"
                else -> {
                    recordLatency(modelId, elapsed)
                    "AVAILABLE (${elapsed}ms)"
                }
            }
        } catch (t: Throwable) {
            "Probe error: ${t.message}"
        }
    }

    /**
     * Probes the currently selected models for every task (bounded, RPM-aware)
     * and replaces any that died. Returns a result summary.
     */
    suspend fun probeSelection(): String {
        val results = mutableListOf<String>()
        for (task in Task.entries) {
            val id = modelFor(task)
            results += "${task.name}: $id → ${probe(id, task)}"
        }
        // If anything died, re-select from survivors.
        if (_state.value.models.any { it.availability == Availability.UNAVAILABLE }) {
            val selection = selectModels(_state.value.models)
            _state.value = _state.value.copy(selection = selection)
            persist(_state.value)
        }
        return results.joinToString("\n")
    }

    private fun markUnavailable(modelId: String, error: String) {
        updateModel(modelId) {
            it.copy(availability = Availability.UNAVAILABLE, lastError = error)
        }
    }

    private fun recordLatency(modelId: String, elapsedMs: Long) {
        updateModel(modelId) { m ->
            val prev = m.latencyMs
            val next = if (prev == null) elapsedMs.toDouble()
            else prev + LATENCY_ALPHA * (elapsedMs - prev)
            m.copy(availability = Availability.AVAILABLE, latencyMs = next, lastError = null)
        }
    }

    private fun updateModel(modelId: String, transform: (ModelInfo) -> ModelInfo) {
        val s = _state.value
        val models = s.models.map { if (it.id == modelId) transform(it) else it }
        val selection = if (models.find { it.id == modelId }?.availability == Availability.UNAVAILABLE) {
            selectModels(models)
        } else s.selection
        _state.value = s.copy(models = models, selection = selection)
        persist(_state.value)
    }

    // endregion

    // region Cache

    private fun loadFromCache(): DeciderState {
        val json = settings.modelCacheJson ?: return DeciderState()
        return try {
            val o = JSONObject(json)
            val models = o.optJSONArray("models")?.let { arr ->
                (0 until arr.length()).map { ModelInfo.fromJson(arr.getJSONObject(it)) }
            } ?: emptyList()
            val selectionJson = o.optJSONObject("selection") ?: JSONObject()
            val selection = Task.entries.mapNotNull { task ->
                selectionJson.optString(task.name, "").takeIf { it.isNotEmpty() }?.let { task to it }
            }.toMap()
            DeciderState(
                models = models,
                selection = selection,
                lastRefreshMs = settings.modelLastRefreshMs,
                fromCache = true,
            )
        } catch (_: Throwable) {
            DeciderState()
        }
    }

    private fun persist(state: DeciderState) {
        val o = JSONObject().apply {
            put("models", JSONArray(state.models.map { it.toJson() }))
            put("selection", JSONObject().apply {
                state.selection.forEach { (task, id) -> put(task.name, id) }
            })
        }
        settings.modelCacheJson = o.toString()
        settings.modelSelectionJson = JSONObject(state.selection.mapKeys { it.key.name }
            .mapValues { it.value }).toString()
    }

    // endregion
}
