package dev.pockettts.android.tts

import dev.pockettts.android.data.Prefs
import dev.pockettts.core.GenerationSettings

/**
 * Converts the persisted system-TTS preferences into one immutable synthesis request.
 * Kept separate from the Android service so the override/default handoff can be tested directly.
 */
fun systemSynthesisParams(
    prefs: Prefs,
    text: String,
    playbackRate: Float,
): GenerationSettings = GenerationSettings(
    temperature = prefs.systemTemperature,
    lsdSteps = prefs.systemLsdSteps.takeIf { prefs.systemLsdStepsEnabled },
    eosThreshold = prefs.systemEosThreshold.takeIf { prefs.systemEosThresholdEnabled },
    framesAfterEos = prefs.systemFramesAfterEos.takeIf { prefs.systemFramesAfterEosEnabled },
    noiseClamp = prefs.systemNoiseClamp.takeIf { prefs.systemNoiseClampEnabled },
    minFramesBeforeEos = prefs.systemMinFramesBeforeEos.takeIf { prefs.systemMinFramesBeforeEosEnabled } ?: 6,
    maxTokensPerChunk = prefs.systemMaxTokensPerChunk.takeIf { prefs.systemMaxTokensPerChunkEnabled },
    firstChunkFrames = prefs.systemFirstChunkFrames,
    maxChunkFrames = prefs.systemMaxChunkFrames,
    seed = if (prefs.systemDeterministic) text.hashCode().toLong() else null,
    playbackRate = playbackRate,
)
