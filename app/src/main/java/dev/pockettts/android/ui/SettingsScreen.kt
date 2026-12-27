package dev.pockettts.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.pockettts.android.PocketApp
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(app: PocketApp) {
    val ctx = LocalContext.current
    val prefsRev by app.prefs.changes.collectAsState()
    val status by app.models.status.collectAsState()
    var isDefault by remember { mutableStateOf(false) }
    var testTts by remember { mutableStateOf<TextToSpeech?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                isDefault = runCatching { Settings.Secure.getString(ctx.contentResolver, "tts_default_synth") == ctx.packageName }.getOrDefault(false)
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); testTts?.shutdown() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("System voice")
        SectionCard {
            Text(
                if (isDefault) "Pocket TTS is your preferred engine. TalkBack and other apps speak with it."
                else "To use Pocket TTS with TalkBack and other apps, pick it as the preferred engine in Android's text-to-speech settings.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (_: ActivityNotFoundException) { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }) { Text("Open TTS settings") }
                OutlinedButton(onClick = {
                    testTts?.shutdown()
                    var tts: TextToSpeech? = null
                    tts = TextToSpeech(ctx, { s ->
                        if (s == TextToSpeech.SUCCESS) tts?.speak("This is the system voice, served by Pocket TTS.", TextToSpeech.QUEUE_FLUSH, null, "test")
                    }, ctx.packageName)
                    testTts = tts
                }, enabled = status.values.any { it == dev.pockettts.android.data.BundleStatus.Installed }) { Text("Test") }
            }
            Text("The default voice of each model is the starred one on the Voices tab.", style = MaterialTheme.typography.bodySmall)
        }

        SectionTitle("Voice library")
        SectionCard {
            val showBuiltins = remember(prefsRev) { app.prefs.showBuiltinVoices }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Show built-in voices")
                    Text(
                        "When off, preset voices are hidden from the app and Android's advertised voice list. Pocket TTS keeps an internal fallback so speech can still work before you create a voice.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = showBuiltins,
                    onCheckedChange = { app.prefs.showBuiltinVoices = it },
                    modifier = Modifier.semantics {
                        contentDescription = "Show built-in voices. When off, preset voices are hidden from the app and Android's voice list, but Pocket TTS keeps an internal fallback."
                    },
                )
            }
        }

        SectionTitle("Speech generation")
        SectionCard {
            var temperatureText by remember { mutableStateOf(app.prefs.systemTemperature.toString()) }
            val parsedTemperature = temperatureText.toFloatOrNull()
            OutlinedTextField(
                value = temperatureText,
                onValueChange = { raw ->
                    if (raw.isEmpty() || raw.matches(Regex("""\d*\.?\d*"""))) {
                        temperatureText = raw
                        raw.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let { app.prefs.systemTemperature = it }
                    }
                },
                label = { Text("Temperature") },
                supportingText = { Text("0.3 is the current default. Higher values increase sampling variation and may make speech less stable. Any finite non-negative value can be entered.") },
                isError = parsedTemperature?.let { it.isFinite() && it >= 0f } != true,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("system-temperature"),
            )
            val customLsdEnabled = remember(prefsRev) { app.prefs.systemLsdStepsEnabled }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Override model sampler steps (LSD)")
                    Text("Off uses the selected model's own default. On lets you enter a custom step count.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = customLsdEnabled,
                    onCheckedChange = { app.prefs.systemLsdStepsEnabled = it },
                    modifier = Modifier.testTag("system-lsd-override").semantics {
                        contentDescription = "Use a custom LSD sampler step count for system speech. Off uses the selected model's default. Very high counts take much longer and may not improve speech."
                    },
                )
            }
            if (customLsdEnabled) {
                var lsdText by remember { mutableStateOf(app.prefs.systemLsdSteps.toString()) }
                val parsedSteps = lsdText.toLongOrNull()
                OutlinedTextField(
                    value = lsdText,
                    onValueChange = { raw ->
                        if (raw.all { it in '0'..'9' }) {
                            lsdText = raw
                            raw.toLongOrNull()?.takeIf { it > 0L }?.let { app.prefs.systemLsdSteps = it }
                        }
                    },
                    label = { Text("Sampler steps (LSD)") },
                    supportingText = { Text("Any positive signed 64-bit whole number. There is no smaller app-imposed ceiling. Every step adds another flow-model pass, so high values can take a very long time without improving quality. Extremely high counts can also exceed the useful resolution of the engine's 32-bit floating-point sampler time values. Stop speech to cancel between steps.") },
                    isError = parsedSteps == null || parsedSteps <= 0L,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("system-lsd-steps"),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Consistent delivery")
                    Text("Same text always sounds the same (seeded by the text).", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.systemDeterministic },
                    onCheckedChange = { app.prefs.systemDeterministic = it },
                    modifier = Modifier.semantics {
                        contentDescription = "Consistent delivery. Same text uses the same random seed so it can sound repeatable."
                    },
                )
            }

            Text("More speech controls", style = MaterialTheme.typography.titleSmall)
            Text(
                "These settings change how Pocket TTS decides when to stop, divides long text and prepares audio. Leave an override off to keep the engine's normal behaviour.",
                style = MaterialTheme.typography.bodySmall,
            )

            var eosText by remember { mutableStateOf(app.prefs.systemEosThreshold.toString()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Custom end-of-speech threshold")
                    Text("Changes how easily the model decides a sentence has finished. A lower value can make it speak longer; unusual values can cut words off or add silence.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.systemEosThresholdEnabled },
                    onCheckedChange = { app.prefs.systemEosThresholdEnabled = it },
                    modifier = Modifier.semantics { contentDescription = "Use a custom end-of-speech threshold for system speech. This changes how readily the model decides a sentence has finished; unusual values can cut words off or leave silence." },
                )
            }
            if (app.prefs.systemEosThresholdEnabled) {
                OutlinedTextField(
                    value = eosText,
                    onValueChange = { raw ->
                        if (raw.matches(Regex("""-?\d*(\.\d*)?"""))) {
                            eosText = raw
                            raw.toFloatOrNull()?.takeIf { it.isFinite() }?.let { app.prefs.systemEosThreshold = it }
                        }
                    },
                    label = { Text("End-of-speech threshold") },
                    supportingText = { Text("A model-tuning number, not a percentage. Turn the override off to use the model's default.") },
                    isError = eosText.toFloatOrNull()?.isFinite() != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("system-eos-threshold"),
                )
            }

            var framesAfterText by remember { mutableStateOf(app.prefs.systemFramesAfterEos.toString()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Custom frames after speech ends")
                    Text("Adds a little more audio after the model thinks the sentence is finished. More frames can preserve trailing sounds but may add silence.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.systemFramesAfterEosEnabled },
                    onCheckedChange = { app.prefs.systemFramesAfterEosEnabled = it },
                    modifier = Modifier.semantics { contentDescription = "Use a custom number of audio frames after end of speech. More frames can preserve trailing sounds but may add silence." },
                )
            }
            if (app.prefs.systemFramesAfterEosEnabled) {
                OutlinedTextField(
                    value = framesAfterText,
                    onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { framesAfterText = raw; raw.toIntOrNull()?.let { app.prefs.systemFramesAfterEos = it } } },
                    label = { Text("Extra frames after end of speech") },
                    supportingText = { Text("Each frame represents about 80 milliseconds of audio.") },
                    isError = framesAfterText.toIntOrNull()?.let { it >= 0 } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("system-frames-after-eos"),
                )
            }

            var minimumFramesText by remember { mutableStateOf(app.prefs.systemMinFramesBeforeEos.toString()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Custom minimum frames before ending")
                    Text("Makes the model wait before it is allowed to call an utterance finished. This can protect short words, but too high a value can make short messages drag on.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.systemMinFramesBeforeEosEnabled },
                    onCheckedChange = { app.prefs.systemMinFramesBeforeEosEnabled = it },
                    modifier = Modifier.semantics { contentDescription = "Use a custom minimum number of frames before end of speech. This makes the model wait longer before it can finish a short utterance." },
                )
            }
            if (app.prefs.systemMinFramesBeforeEosEnabled) {
                OutlinedTextField(
                    value = minimumFramesText,
                    onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { minimumFramesText = raw; raw.toIntOrNull()?.let { app.prefs.systemMinFramesBeforeEos = it } } },
                    label = { Text("Minimum frames before ending") },
                    isError = minimumFramesText.toIntOrNull()?.let { it >= 0 } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("system-min-frames-eos"),
                )
            }

            var noiseClampText by remember { mutableStateOf(app.prefs.systemNoiseClamp.toString()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Limit generation noise")
                    Text("Keeps random noise values inside a chosen range. This can make output more restrained, but a very low limit can make voices sound flat.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.systemNoiseClampEnabled },
                    onCheckedChange = { app.prefs.systemNoiseClampEnabled = it },
                    modifier = Modifier.semantics { contentDescription = "Limit random generation noise for system speech. A lower limit can make speech more restrained but may flatten the voice." },
                )
            }
            if (app.prefs.systemNoiseClampEnabled) {
                OutlinedTextField(
                    value = noiseClampText,
                    onValueChange = { raw ->
                        if (raw.matches(Regex("""\d*(\.\d*)?"""))) {
                            noiseClampText = raw
                            raw.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let { app.prefs.systemNoiseClamp = it }
                        }
                    },
                    label = { Text("Noise clamp") },
                    supportingText = { Text("Enter zero or a positive number. Zero removes the random starting noise entirely.") },
                    isError = noiseClampText.toFloatOrNull()?.let { it.isFinite() && it >= 0f } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("system-noise-clamp"),
                )
            }

            var chunkTokensText by remember { mutableStateOf(app.prefs.systemMaxTokensPerChunk.toString()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Custom text chunk size")
                    Text("Splits long text into smaller pieces before speaking. Smaller chunks can start sooner; very small chunks may sound less natural across sentence boundaries.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.systemMaxTokensPerChunkEnabled },
                    onCheckedChange = { app.prefs.systemMaxTokensPerChunkEnabled = it },
                    modifier = Modifier.semantics { contentDescription = "Use a custom text chunk token limit for system speech. Smaller chunks may start sooner but can sound less natural across sentence boundaries." },
                )
            }
            if (app.prefs.systemMaxTokensPerChunkEnabled) {
                OutlinedTextField(
                    value = chunkTokensText,
                    onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { chunkTokensText = raw; raw.toIntOrNull()?.takeIf { it > 0 }?.let { app.prefs.systemMaxTokensPerChunk = it } } },
                    label = { Text("Maximum text tokens per chunk") },
                    supportingText = { Text("Must be a positive whole number. Off uses the selected model's own chunk size.") },
                    isError = chunkTokensText.toIntOrNull()?.let { it > 0 } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("system-max-tokens"),
                )
            }

            var firstPacketText by remember { mutableStateOf(app.prefs.systemFirstChunkFrames.toString()) }
            OutlinedTextField(
                value = firstPacketText,
                onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { firstPacketText = raw; raw.toIntOrNull()?.takeIf { it > 0 && it <= app.prefs.systemMaxChunkFrames }?.let { app.prefs.systemFirstChunkFrames = it } } },
                label = { Text("First audio packet frames") },
                supportingText = { Text("Smaller values can make TalkBack start speaking sooner. Larger values wait longer but may reduce interruptions on slower phones. This number cannot exceed the maximum decoder batch.") },
                isError = firstPacketText.toIntOrNull()?.let { it <= 0 || it > app.prefs.systemMaxChunkFrames } != false,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("system-first-packet"),
            )

            var maxBatchText by remember { mutableStateOf(app.prefs.systemMaxChunkFrames.toString()) }
            OutlinedTextField(
                value = maxBatchText,
                onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { maxBatchText = raw; raw.toIntOrNull()?.takeIf { it > 0 && it >= app.prefs.systemFirstChunkFrames }?.let { app.prefs.systemMaxChunkFrames = it } } },
                label = { Text("Maximum decoder batch frames") },
                supportingText = { Text("Larger batches can improve throughput but use more memory and may delay the next audio packet. This number must be at least as large as the first audio packet.") },
                isError = maxBatchText.toIntOrNull()?.let { it <= 0 || it < app.prefs.systemFirstChunkFrames } != false,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("system-max-batch-frames"),
            )
        }

        SectionTitle("Screen reader tuning")
        SectionCard {
            val rate = remember(prefsRev) { app.prefs.systemRateScale }
            LabeledSlider("Extra speed", rate, 0.5f..2.5f, { "%.2f×".format(it) }, { app.prefs.systemRateScale = (it * 20).roundToInt() / 20f },
                help = "Multiplies the speech rate set in Android or TalkBack. Pitch-preserving.")
        }

        SectionTitle("Performance")
        SectionCard {
            val threads = remember(prefsRev) { app.prefs.lmThreads }
            LabeledSlider("Transformer threads", threads.toFloat(), 1f..8f, { it.roundToInt().toString() }, { app.prefs.lmThreads = it.roundToInt() }, steps = 6,
                help = "CPU threads for the language model. 4 suits most phones. Applies on next model load.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Int8 audio decoder")
                    Text("Smaller and maybe faster, slightly lower fidelity.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remember(prefsRev) { app.prefs.int8Decoder },
                    onCheckedChange = { app.prefs.int8Decoder = it; app.engines.release() },
                    modifier = Modifier.semantics {
                        contentDescription = "Use the smaller Int8 audio decoder. It may run faster and use less space, with a small possible loss in audio fidelity."
                    },
                )
            }
            OutlinedButton(onClick = { app.engines.release() }) { Text("Reload model") }
        }

        SectionTitle("About")
        SectionCard {
            Text("Pocket TTS for Android — an unofficial on-device port.", style = MaterialTheme.typography.titleSmall)
            Text(
                "Model: Kyutai Pocket TTS (code MIT, weights CC BY 4.0). ONNX export: KevinAHM/pocket-tts-onnx. " +
                    "Built-in voices: kyutai/tts-voices (see their licences). Inference: ONNX Runtime.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Prohibited use: voice impersonation or cloning without explicit and lawful consent; misinformation or deception, " +
                    "including presenting generated audio as genuine recordings of real people; and any unlawful, harmful, harassing or " +
                    "privacy-invasive content.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
