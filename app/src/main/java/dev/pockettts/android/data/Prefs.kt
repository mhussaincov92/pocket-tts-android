package dev.pockettts.android.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.ceil

/** Settings shared by the companion app and the system TTS service (same process). */
class Prefs(context: Context) : VoiceSettingsRepository {
    private val sp = context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _changes = MutableStateFlow(0)
    /** Bumps whenever a setting changes, so UI can recompute derived state. */
    val changes: StateFlow<Int> = _changes

    private fun bump() { _changes.value++ }

    /**
     * Reads the widened LSD preference without breaking installs that stored the earlier Int
     * representation. The first read migrates that value to a Long in place.
     */
    private fun getLongPreference(key: String, default: Long): Long = try {
        sp.getLong(key, default)
    } catch (_: ClassCastException) {
        sp.getInt(key, default.toInt()).toLong().also { migrated ->
            sp.edit { putLong(key, migrated) }
        }
    }

    /** Model used for a language (ISO 639 code, e.g. "en") by the system engine. */
    fun bundleForLanguage(lang: String): String? = sp.getString("bundle_$lang", null)
    fun setBundleForLanguage(lang: String, bundle: String) { sp.edit { putString("bundle_$lang", bundle) }; bump() }

    /** Whether built-in preset voices appear in the app and Android's advertised voice list. */
    var showBuiltinVoices: Boolean
        get() = sp.getBoolean("show_builtin_voices", true)
        set(v) { sp.edit { putBoolean("show_builtin_voices", v) }; bump() }

    /** Voice the system engine uses for a model unless an app asks for a specific voice. */
    fun defaultVoice(bundle: String): String? = sp.getString("voice_$bundle", null)
    fun setDefaultVoice(bundle: String, voiceId: String) { sp.edit { putString("voice_$bundle", voiceId) }; bump() }

    var playgroundBundle: String?
        get() = sp.getString("pg_bundle", null)
        set(v) { sp.edit { putString("pg_bundle", v) }; bump() }

    var playgroundVoice: String?
        get() = sp.getString("pg_voice", null)
        set(v) { sp.edit { putString("pg_voice", v) }; bump() }

    /** Multiplies the rate requested by TalkBack & co. */
    var systemRateScale: Float
        get() = sp.getFloat("sys_rate", 1f)
        set(v) { sp.edit { putFloat("sys_rate", v) }; bump() }

    var systemTemperature: Float
        get() = sp.getFloat("sys_temp", 0.3f)
        set(v) { sp.edit { putFloat("sys_temp", v) }; bump() }

    /** Whether the user explicitly overrides the selected model's LSD sampler default. */
    var systemLsdStepsEnabled: Boolean
        get() = sp.getBoolean("sys_lsd_enabled", false)
        set(v) { sp.edit { putBoolean("sys_lsd_enabled", v) }; bump() }

    /** Positive sampler-step count. No app-imposed ceiling; limited by the Long representation. */
    var systemLsdSteps: Long
        get() = getLongPreference("sys_lsd_steps", 1L)
        set(v) {
            require(v > 0L) { "LSD steps must be a positive integer" }
            sp.edit { putLong("sys_lsd_steps", v) }
            bump()
        }

    /** Fixed seed makes the system voice say the same text the same way every time. */
    var systemDeterministic: Boolean
        get() = sp.getBoolean("sys_det", true)
        set(v) { sp.edit { putBoolean("sys_det", v) }; bump() }

    /** Optional system-TTS overrides. Disabled options leave the engine's own default intact. */
    var systemEosThresholdEnabled: Boolean
        get() = sp.getBoolean("sys_eos_threshold_enabled", false)
        set(v) { sp.edit { putBoolean("sys_eos_threshold_enabled", v) }; bump() }
    var systemEosThreshold: Float
        get() = sp.getFloat("sys_eos_threshold", -4f)
        set(v) { require(v.isFinite()); sp.edit { putFloat("sys_eos_threshold", v) }; bump() }

    var systemFramesAfterEosEnabled: Boolean
        get() = sp.getBoolean("sys_frames_after_eos_enabled", false)
        set(v) { sp.edit { putBoolean("sys_frames_after_eos_enabled", v) }; bump() }
    var systemFramesAfterEos: Int
        get() = sp.getInt("sys_frames_after_eos", 2)
        set(v) { require(v >= 0); sp.edit { putInt("sys_frames_after_eos", v) }; bump() }

    var systemMinFramesBeforeEosEnabled: Boolean
        get() = sp.getBoolean("sys_min_frames_before_eos_enabled", false)
        set(v) { sp.edit { putBoolean("sys_min_frames_before_eos_enabled", v) }; bump() }
    var systemMinFramesBeforeEos: Int
        get() = sp.getInt("sys_min_frames_before_eos", 6)
        set(v) { require(v >= 0); sp.edit { putInt("sys_min_frames_before_eos", v) }; bump() }

    var systemNoiseClampEnabled: Boolean
        get() = sp.getBoolean("sys_noise_clamp_enabled", false)
        set(v) { sp.edit { putBoolean("sys_noise_clamp_enabled", v) }; bump() }
    var systemNoiseClamp: Float
        get() = sp.getFloat("sys_noise_clamp", 3f)
        set(v) { require(v.isFinite() && v >= 0f); sp.edit { putFloat("sys_noise_clamp", v) }; bump() }

    var systemMaxTokensPerChunkEnabled: Boolean
        get() = sp.getBoolean("sys_max_tokens_enabled", false)
        set(v) { sp.edit { putBoolean("sys_max_tokens_enabled", v) }; bump() }
    var systemMaxTokensPerChunk: Int
        get() = sp.getInt("sys_max_tokens", 50)
        set(v) { require(v > 0); sp.edit { putInt("sys_max_tokens", v) }; bump() }

    var systemFirstChunkFrames: Int
        get() = sp.getInt("sys_first_chunk_frames", 2)
        set(v) {
            require(v > 0 && v <= systemMaxChunkFrames) {
                "The first audio packet cannot exceed the maximum decoder batch."
            }
            sp.edit { putInt("sys_first_chunk_frames", v) }
            bump()
        }
    var systemMaxChunkFrames: Int
        get() = sp.getInt("sys_max_chunk_frames", 16)
        set(v) {
            require(v > 0 && v >= systemFirstChunkFrames) {
                "The maximum decoder batch cannot be smaller than the first audio packet."
            }
            sp.edit { putInt("sys_max_chunk_frames", v) }
            bump()
        }

    /**
     * Reference preparation is shared by every model because each saved voice has one prepared
     * reference WAV. Keep one global recipe so changing it cannot silently leave another model
     * using a different, supposedly per-model recipe for the same file.
     */
    override fun referenceProcessingOptions(): ReferenceAudioOptions {
        val stored = sp.getString("reference_processing", null)
        return runCatching {
            stored?.let { json.decodeFromString<ReferenceAudioOptions>(it) }
        }.getOrNull() ?: ReferenceAudioOptions()
    }

    override fun setReferenceProcessingOptions(options: ReferenceAudioOptions) {
        sp.edit { putString("reference_processing", json.encodeToString(options)) }
        bump()
    }

    /** Model-specific duration cap; frames are calculated from that bundle's frame rate. */
    override fun conditioningMaxSeconds(bundle: String): Double =
        sp.getFloat("conditioning_seconds_$bundle", 16f).toDouble().coerceIn(1.0, 60.0)

    override fun setConditioningMaxSeconds(bundle: String, seconds: Double) {
        require(seconds.isFinite() && seconds in 1.0..60.0)
        sp.edit { putFloat("conditioning_seconds_$bundle", seconds.toFloat()) }
        bump()
    }

    override fun conditioningMaxFrames(bundle: String, frameRate: Double): Int {
        require(frameRate.isFinite() && frameRate > 0.0)
        return ceil(conditioningMaxSeconds(bundle) * frameRate).toInt().coerceAtLeast(1)
    }

    override fun conditioningCacheEnabled(bundle: String): Boolean =
        sp.getBoolean("conditioning_cache_enabled_$bundle", true)

    override fun setConditioningCacheEnabled(bundle: String, enabled: Boolean) {
        sp.edit { putBoolean("conditioning_cache_enabled_$bundle", enabled) }
        bump()
    }

    var lmThreads: Int
        get() = sp.getInt("lm_threads", 4)
        set(v) { sp.edit { putInt("lm_threads", v) }; bump() }

    var int8Decoder: Boolean
        get() = sp.getBoolean("int8_decoder", false)
        set(v) { sp.edit { putBoolean("int8_decoder", v) }; bump() }

    var cloningConsentAccepted: Boolean
        get() = sp.getBoolean("consent", false)
        set(v) { sp.edit { putBoolean("consent", v) }; bump() }
}
