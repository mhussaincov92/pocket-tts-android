package dev.pockettts.android.data

import kotlinx.serialization.Serializable

@Serializable
enum class ReferenceAudioProfile { ORIGINAL, CLEAN, ENHANCED, CUSTOM }

@Serializable
enum class ReferenceNormalisationMode { PEAK, AVERAGE }

@Serializable
data class ReferenceAudioOptions(
    val profile: ReferenceAudioProfile = ReferenceAudioProfile.CLEAN,
    val maxReferenceSeconds: Double = 20.0,
    val trimSilence: Boolean = true,
    val silenceThresholdDb: Float = -48f,
    val minimumSilenceMs: Int = 200,
    val retainedPaddingMs: Int = 120,
    val normalise: Boolean = true,
    val normalisationMode: ReferenceNormalisationMode = ReferenceNormalisationMode.PEAK,
    val noiseReductionEnabled: Boolean = false,
    val noiseReductionStrength: Float = 0.5f,
    val enhancementEnabled: Boolean = false,
    val enhancementStrength: Float = 0.25f,
) {
    init {
        require(maxReferenceSeconds.isFinite() && maxReferenceSeconds in 1.0..20.0)
        require(silenceThresholdDb.isFinite() && silenceThresholdDb in -80f..-10f)
        require(minimumSilenceMs in 0..2000)
        require(retainedPaddingMs in 0..1000)
        require(noiseReductionStrength.isFinite() && noiseReductionStrength in 0f..1f)
        require(enhancementStrength.isFinite() && enhancementStrength in 0f..1f)
    }

    fun withProfile(value: ReferenceAudioProfile): ReferenceAudioOptions = when (value) {
        ReferenceAudioProfile.ORIGINAL -> copy(
            profile = value, trimSilence = false, normalise = false,
            noiseReductionEnabled = false, enhancementEnabled = false,
        )
        ReferenceAudioProfile.CLEAN -> copy(
            profile = value, trimSilence = true, normalise = true,
            normalisationMode = ReferenceNormalisationMode.PEAK,
            noiseReductionEnabled = false, enhancementEnabled = false,
        )
        ReferenceAudioProfile.ENHANCED -> copy(
            profile = value, trimSilence = true, normalise = true,
            normalisationMode = ReferenceNormalisationMode.AVERAGE,
            noiseReductionEnabled = true, enhancementEnabled = true,
        )
        ReferenceAudioProfile.CUSTOM -> copy(profile = value)
    }
}
