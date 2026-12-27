package dev.pockettts.android.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Settings shared by the companion app and the system TTS service (same process). */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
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
