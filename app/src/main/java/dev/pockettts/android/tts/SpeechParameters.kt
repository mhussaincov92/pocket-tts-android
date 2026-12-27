package dev.pockettts.android.tts

import dev.pockettts.android.data.Prefs
import dev.pockettts.core.SynthesisParams

/**
 * Converts the persisted system-TTS preferences into one immutable synthesis request.
 * Kept separate from the Android service so the override/default handoff can be tested directly.
 */
internal fun systemSynthesisParams(
    prefs: Prefs,
    text: String,
    playbackRate: Float,
): SynthesisParams = SynthesisParams(
    temperature = prefs.systemTemperature,
    lsdSteps = prefs.systemLsdSteps.takeIf { prefs.systemLsdStepsEnabled },
    seed = if (prefs.systemDeterministic) text.hashCode().toLong() else null,
    playbackRate = playbackRate,
)
