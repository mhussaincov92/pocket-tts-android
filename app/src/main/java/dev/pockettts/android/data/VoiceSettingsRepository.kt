package dev.pockettts.android.data

/**
 * Typed settings contract for reference preparation and model-specific speaker conditioning.
 * Android preferences are one implementation; UI and engine code depend on this contract rather
 * than reading individual SharedPreferences keys.
 */
interface VoiceSettingsRepository {
    fun referenceProcessingOptions(): ReferenceAudioOptions
    fun setReferenceProcessingOptions(options: ReferenceAudioOptions)

    fun conditioningMaxSeconds(bundle: String): Double
    fun setConditioningMaxSeconds(bundle: String, seconds: Double)
    fun conditioningMaxFrames(bundle: String, frameRate: Double): Int

    fun conditioningCacheEnabled(bundle: String): Boolean
    fun setConditioningCacheEnabled(bundle: String, enabled: Boolean)
}
