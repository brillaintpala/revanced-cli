package app.revanced.eduplayer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Central settings store.
 *
 * The NVIDIA API key lives in [EncryptedSharedPreferences] — it is supplied by the
 * user at runtime (AI Settings screen) and is never hardcoded in source or CI.
 */
class SettingsRepository(context: Context) {

    private val appContext = context.applicationContext

    private val masterKey = MasterKey.Builder(appContext)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val securePrefs: SharedPreferences = EncryptedSharedPreferences.create(
        appContext,
        "edu_player_secure",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("edu_player_settings", Context.MODE_PRIVATE)

    /**
     * Compose-visible revision counter. Every setter bumps it so composables
     * that read `revision` re-render when a setting changes (chips, switches,
     * radios are plain SharedPreferences values otherwise).
     */
    private val _revision = kotlinx.coroutines.flow.MutableStateFlow(0)
    val revision: kotlinx.coroutines.flow.StateFlow<Int> = _revision
    private fun bump() { _revision.value++ }

    // region NVIDIA API

    var apiKey: String?
        get() = securePrefs.getString(KEY_API_KEY, null)
        set(value) {
            securePrefs.edit().putString(KEY_API_KEY, value?.trim()?.takeIf { it.isNotEmpty() }).apply()
            _apiKeyConfigured.value = apiKey != null
            bump()
        }

    private val _apiKeyConfigured = MutableStateFlow(apiKey != null)
    val apiKeyConfigured: StateFlow<Boolean> = _apiKeyConfigured

    /** Base URL for the NVIDIA OpenAI-compatible API. Overridable for testing/enterprise proxies. */
    var apiBaseUrl: String
        get() = prefs.getString(KEY_API_BASE, null) ?: DEFAULT_API_BASE
        set(value) = prefs.edit().putString(KEY_API_BASE, value.trim().trimEnd('/')).apply()

    // endregion

    // region Model cache

    /** Raw JSON of the last successful model-list fetch (the "last known working configuration"). */
    var modelCacheJson: String?
        get() = prefs.getString(KEY_MODEL_CACHE, null)
        set(value) { prefs.edit().putString(KEY_MODEL_CACHE, value).apply(); bump() }

    /** Epoch millis of the last successful model refresh; drives the 24 h automatic refresh. */
    var modelLastRefreshMs: Long
        get() = prefs.getLong(KEY_MODEL_REFRESH, 0L)
        set(value) { prefs.edit().putLong(KEY_MODEL_REFRESH, value).apply(); bump() }

    /** JSON map of per-task model selections chosen by the Decider. */
    var modelSelectionJson: String?
        get() = prefs.getString(KEY_MODEL_SELECTION, null)
        set(value) { prefs.edit().putString(KEY_MODEL_SELECTION, value).apply(); bump() }

    // endregion

    // region AI Decider / gate

    /**
     * Whether the AI Decider must approve a video before playback ("run decider on play").
     * Value: "gate" (block non-educational), "inform" (show verdict but play), "off".
     */
    var contentGateMode: String
        get() = prefs.getString(KEY_GATE_MODE, MODE_GATE) ?: MODE_GATE
        set(value) { prefs.edit().putString(KEY_GATE_MODE, value).apply(); bump() }

    // endregion

    // region Captions

    var captionsEnabled: Boolean
        get() = prefs.getBoolean(KEY_CAPTIONS_ON, true)
        set(value) { prefs.edit().putBoolean(KEY_CAPTIONS_ON, value).apply(); bump() }

    /** BCP-47 code of the user's primary learning language (translation target). */
    var targetLanguage: String
        get() = prefs.getString(KEY_TARGET_LANG, "en") ?: "en"
        set(value) { prefs.edit().putString(KEY_TARGET_LANG, value).apply(); bump() }

    /** Automatically pick target language from device locale when supported. */
    var autoTargetLanguage: Boolean
        get() = prefs.getBoolean(KEY_AUTO_LANG, false)
        set(value) { prefs.edit().putBoolean(KEY_AUTO_LANG, value).apply(); bump() }

    /** Show the original caption line above the translated line. */
    var showOriginalCaption: Boolean
        get() = prefs.getBoolean(KEY_CAP_ORIGINAL, true)
        set(value) { prefs.edit().putBoolean(KEY_CAP_ORIGINAL, value).apply(); bump() }

    var captionFontScale: Float
        get() = prefs.getFloat(KEY_CAP_FONT_SCALE, 1.0f)
        set(value) { prefs.edit().putFloat(KEY_CAP_FONT_SCALE, value).apply(); bump() }

    var captionPositionBottom: Float
        get() = prefs.getFloat(KEY_CAP_POSITION, 0.18f)
        set(value) { prefs.edit().putFloat(KEY_CAP_POSITION, value).apply(); bump() }

    var captionTextColor: Int
        get() = prefs.getInt(KEY_CAP_TEXT_COLOR, 0xFFFFFFFF.toInt())
        set(value) { prefs.edit().putInt(KEY_CAP_TEXT_COLOR, value).apply(); bump() }

    var captionBackgroundColor: Int
        get() = prefs.getInt(KEY_CAP_BG_COLOR, 0xA0000000.toInt())
        set(value) { prefs.edit().putInt(KEY_CAP_BG_COLOR, value).apply(); bump() }

    // endregion

    // region Dubbing

    var dubbingEnabled: Boolean
        get() = prefs.getBoolean(KEY_DUB_ON, false)
        set(value) { prefs.edit().putBoolean(KEY_DUB_ON, value).apply(); bump() }

    /** "original" | "translated_captions" | "dubbed_audio" | "dubbed_captions". */
    var audioTrackMode: String
        get() = prefs.getString(KEY_AUDIO_MODE, "original") ?: "original"
        set(value) { prefs.edit().putString(KEY_AUDIO_MODE, value).apply(); bump() }

    var dubLanguage: String
        get() = prefs.getString(KEY_DUB_LANG, "en") ?: "en"
        set(value) { prefs.edit().putString(KEY_DUB_LANG, value).apply(); bump() }

    // endregion

    /** App cache root for dubbing audio segments and other large temporaries. */
    val cacheRoot: java.io.File
        get() = java.io.File(appContext.cacheDir, "edu_player").apply { mkdirs() }

    // region History

    var searchHistory: Set<String>
        get() = prefs.getStringSet(KEY_SEARCH_HISTORY, emptySet())?.toSet() ?: emptySet()
        set(value) { prefs.edit().putStringSet(KEY_SEARCH_HISTORY, value).apply(); bump() }

    var watchHistory: Set<String>
        get() = prefs.getStringSet(KEY_WATCH_HISTORY, emptySet())?.toSet() ?: emptySet()
        set(value) { prefs.edit().putStringSet(KEY_WATCH_HISTORY, value).apply(); bump() }

    /** Local playlists as JSON: {"Name": ["id|title|channel|dur|thumb", ...]}. */
    var playlistsJson: String
        get() = prefs.getString(KEY_PLAYLISTS, "{}") ?: "{}"
        set(value) { prefs.edit().putString(KEY_PLAYLISTS, value).apply(); bump() }

    // endregion

    /** Languages offered for caption translation and dubbing (product requirement list). */
    val supportedLanguages: List<Language> = listOf(
        Language("en", "English"),
        Language("ml", "Malayalam"),
        Language("hi", "Hindi"),
        Language("ta", "Tamil"),
        Language("te", "Telugu"),
        Language("kn", "Kannada"),
        Language("bn", "Bengali"),
        Language("ar", "Arabic"),
        Language("fr", "French"),
        Language("de", "German"),
        Language("es", "Spanish"),
        Language("ja", "Japanese"),
        Language("ko", "Korean"),
    )

    data class Language(val code: String, val displayName: String)

    /** Resolves the effective translation target honouring the auto-language setting. */
    fun effectiveTargetLanguage(): String {
        if (autoTargetLanguage) {
            val device = java.util.Locale.getDefault().language
            if (supportedLanguages.any { it.code == device }) return device
        }
        return targetLanguage
    }

    companion object {
        private const val DEFAULT_API_BASE = "https://integrate.api.nvidia.com/v1"
        private const val KEY_API_KEY = "nvidia_api_key"
        private const val KEY_API_BASE = "nvidia_api_base"
        private const val KEY_MODEL_CACHE = "model_cache_json"
        private const val KEY_MODEL_REFRESH = "model_last_refresh_ms"
        private const val KEY_MODEL_SELECTION = "model_selection_json"
        private const val KEY_GATE_MODE = "content_gate_mode"
        private const val KEY_CAPTIONS_ON = "captions_enabled"
        private const val KEY_TARGET_LANG = "target_language"
        private const val KEY_AUTO_LANG = "auto_target_language"
        private const val KEY_CAP_ORIGINAL = "show_original_caption"
        private const val KEY_CAP_FONT_SCALE = "caption_font_scale"
        private const val KEY_CAP_POSITION = "caption_position_bottom"
        private const val KEY_CAP_TEXT_COLOR = "caption_text_color"
        private const val KEY_CAP_BG_COLOR = "caption_bg_color"
        private const val KEY_DUB_ON = "dubbing_enabled"
        private const val KEY_AUDIO_MODE = "audio_track_mode"
        private const val KEY_DUB_LANG = "dub_language"
        private const val KEY_SEARCH_HISTORY = "search_history"
        private const val KEY_WATCH_HISTORY = "watch_history"
        private const val KEY_PLAYLISTS = "playlists_json"

        const val MODE_GATE = "gate"
        const val MODE_INFORM = "inform"
        const val MODE_OFF = "off"
    }
}
