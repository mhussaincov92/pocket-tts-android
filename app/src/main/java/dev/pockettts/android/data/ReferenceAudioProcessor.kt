package dev.pockettts.android.data

import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

data class ReferenceAudioResult(
    val audio: Audio,
    val sourceDurationSeconds: Double,
    val retainedDurationSeconds: Double,
    val options: ReferenceAudioOptions,
)

/**
 * Non-destructive, deterministic reference preparation. The caller stores the source recording
 * separately; this class always returns a new model-ready Audio value.
 */
object ReferenceAudioProcessor {
    const val MODEL_SAMPLE_RATE = 24_000
    /** Bump when the deterministic cleanup recipe changes, to invalidate derived caches. */
    const val RECIPE_VERSION = 1

    fun process(source: Audio, options: ReferenceAudioOptions): ReferenceAudioResult {
        require(source.samples.isNotEmpty()) { "The source recording is empty." }
        var pcm = if (source.sampleRate == MODEL_SAMPLE_RATE) source.samples.copyOf()
        else AudioOps.resample(source.samples, source.sampleRate, MODEL_SAMPLE_RATE)

        if (options.trimSilence) {
            pcm = trimEdgeSilence(
                pcm, MODEL_SAMPLE_RATE, options.silenceThresholdDb,
                options.minimumSilenceMs, options.retainedPaddingMs,
            )
            require(pcm.isNotEmpty()) {
                "No audio rose above the silence threshold. Lower the threshold or turn off silence trimming."
            }
        }
        val maxSamples = (options.maxReferenceSeconds * MODEL_SAMPLE_RATE).toInt()
        if (pcm.size > maxSamples) pcm = pcm.copyOf(maxSamples)

        if (options.noiseReductionEnabled) {
            pcm = reduceLowLevelNoise(pcm, MODEL_SAMPLE_RATE, options.noiseReductionStrength)
        }
        if (options.enhancementEnabled) {
            pcm = enhanceVoice(pcm, MODEL_SAMPLE_RATE, options.enhancementStrength)
        }
        if (options.normalise) {
            pcm = when (options.normalisationMode) {
                ReferenceNormalisationMode.PEAK -> normalisePeak(pcm, 0.9f)
                ReferenceNormalisationMode.AVERAGE -> normaliseAverage(pcm, 0.12f, 0.9f)
            }
        }

        require(pcm.isNotEmpty()) { "No audio remained after reference preparation." }
        return ReferenceAudioResult(
            audio = Audio(pcm, MODEL_SAMPLE_RATE),
            sourceDurationSeconds = source.durationSec,
            retainedDurationSeconds = pcm.size.toDouble() / MODEL_SAMPLE_RATE,
            options = options,
        )
    }

    private fun trimEdgeSilence(
        input: FloatArray,
        sampleRate: Int,
        thresholdDb: Float,
        minimumSilenceMs: Int,
        paddingMs: Int,
    ): FloatArray {
        val frameSamples = max(1, sampleRate / 100) // 10 ms analysis windows
        val threshold = 10.0.pow((thresholdDb / 20f).toDouble()).toFloat()
        val frameCount = (input.size + frameSamples - 1) / frameSamples
        var firstActive = -1
        var lastActive = -1
        for (frame in 0 until frameCount) {
            val start = frame * frameSamples
            val end = min(input.size, start + frameSamples)
            var energy = 0.0
            for (i in start until end) energy += input[i].toDouble() * input[i].toDouble()
            val rms = sqrt(energy / max(1, end - start)).toFloat()
            if (rms >= threshold) {
                if (firstActive < 0) firstActive = frame
                lastActive = frame
            }
        }
        if (firstActive < 0) return FloatArray(0)
        val leadingSamples = firstActive * frameSamples
        val lastActiveEnd = min(input.size, (lastActive + 1) * frameSamples)
        val trailingSamples = input.size - lastActiveEnd
        val minimumSamples = minimumSilenceMs * sampleRate / 1000
        val paddingSamples = paddingMs * sampleRate / 1000
        val start = if (leadingSamples >= minimumSamples) max(0, leadingSamples - paddingSamples) else 0
        val end = if (trailingSamples >= minimumSamples) min(input.size, lastActiveEnd + paddingSamples) else input.size
        return if (end > start) input.copyOfRange(start, end) else input
    }

    private fun reduceLowLevelNoise(input: FloatArray, sampleRate: Int, strength: Float): FloatArray {
        if (strength <= 0f) return input
        // A lightweight noise gate, not studio or neural denoising. It attenuates quiet 20 ms
        // sections while preserving louder speech; aggressive settings can soften quiet syllables.
        val window = max(1, sampleRate / 50)
        val threshold = 10.0.pow(((-55f + 25f * strength) / 20f).toDouble()).toFloat()
        val floorGain = 1f - 0.85f * strength
        val output = input.copyOf()
        var previousGain = 1f
        var start = 0
        while (start < input.size) {
            val end = min(input.size, start + window)
            var energy = 0.0
            for (i in start until end) energy += input[i].toDouble() * input[i].toDouble()
            val rms = sqrt(energy / max(1, end - start)).toFloat()
            val targetGain = if (rms >= threshold || threshold <= 0f) 1f
            else max(floorGain, rms / threshold)
            for (i in start until end) {
                val position = (i - start + 1f) / max(1, end - start)
                val gain = previousGain + (targetGain - previousGain) * position
                output[i] *= gain
            }
            previousGain = targetGain
            start = end
        }
        return output
    }

    private fun enhanceVoice(input: FloatArray, sampleRate: Int, strength: Float): FloatArray {
        if (strength <= 0f) return input
        // Gentle high-pass removes some handling/room rumble; a soft compressor reduces peaks.
        // This is lightweight DSP, not neural enhancement or restoration.
        val cutoffHz = 60.0 + 90.0 * strength
        val alpha = exp(-2.0 * PI * cutoffHz / sampleRate).toFloat()
        val drive = 1f + 2.5f * strength
        val divisor = tanh(drive)
        val output = FloatArray(input.size)
        var previousInput = 0f
        var previousOutput = 0f
        for (i in input.indices) {
            val filtered = alpha * (previousOutput + input[i] - previousInput)
            previousInput = input[i]
            previousOutput = filtered
            output[i] = (tanh(filtered * drive) / divisor).coerceIn(-1f, 1f)
        }
        return output
    }

    private fun normalisePeak(input: FloatArray, targetPeak: Float): FloatArray {
        val peak = input.maxOfOrNull { abs(it) } ?: 0f
        if (peak <= 0f) return input
        val scale = targetPeak / peak
        return FloatArray(input.size) { (input[it] * scale).coerceIn(-1f, 1f) }
    }

    private fun normaliseAverage(input: FloatArray, targetRms: Float, peakCeiling: Float): FloatArray {
        var energy = 0.0
        for (sample in input) energy += sample.toDouble() * sample.toDouble()
        val rms = sqrt(energy / max(1, input.size)).toFloat()
        val peak = input.maxOfOrNull { abs(it) } ?: 0f
        if (rms <= 0f || peak <= 0f) return input
        val scale = min(targetRms / rms, peakCeiling / peak)
        return FloatArray(input.size) { (input[it] * scale).coerceIn(-1f, 1f) }
    }
}
