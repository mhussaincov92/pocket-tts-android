package dev.pockettts.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Catalog
import kotlin.math.roundToInt

private val SAMPLES = listOf(
    "Hello! I'm Pocket TTS, running entirely on your phone. No internet needed.",
    "The quick brown fox jumps over the lazy dog. Then it takes a well-deserved nap.",
    "Notification from Messages: Are we still on for dinner at 7:30? Double tap to reply.",
    "Once upon a time, in a village at the edge of a great forest, there lived a clockmaker who could hear time itself.",
    "Breaking news: scientists confirm that cats do, in fact, understand every word you say. They simply choose not to respond.",
)

@Composable
fun SpeakScreen(app: PocketApp, openModels: () -> Unit) {
    val vm: SpeakViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    val ctx = LocalContext.current
    val statusMap by app.models.status.collectAsState()
    val voicesRev by app.voices.revision.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    val showBuiltins = remember(prefsRev) { app.prefs.showBuiltinVoices }
    val installed = remember(statusMap) { app.models.installed() }
    var bundle by rememberSaveable { mutableStateOf(app.prefs.playgroundBundle) }
    if (bundle == null || installed.none { it.id == bundle }) bundle = installed.firstOrNull()?.id
    val voices = remember(bundle, voicesRev, showBuiltins) { bundle?.let { app.voices.voicesFor(it, includeBuiltins = showBuiltins) } ?: emptyList() }
    var voiceId by rememberSaveable { mutableStateOf(app.prefs.playgroundVoice) }
    if (voices.none { it.id == voiceId }) voiceId = bundle?.let { voices.firstOrNull()?.id ?: app.engines.resolveVoice(it, null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var temperatureText by rememberSaveable { mutableStateOf(ui.temperature.toString()) }
    var lsdText by rememberSaveable { mutableStateOf(ui.lsdSteps.toString()) }
    var eosThresholdText by rememberSaveable { mutableStateOf(ui.eosThreshold.toString()) }
    var noiseClampText by rememberSaveable { mutableStateOf(ui.noiseClamp.toString()) }
    var maxTokensText by rememberSaveable { mutableStateOf(ui.maxTokensPerChunk.toString()) }
    var maxBatchText by rememberSaveable { mutableStateOf(ui.maxChunkFrames.toString()) }
    var minFramesText by rememberSaveable { mutableStateOf(ui.minFramesBeforeEos.toString()) }

    LaunchedEffect(bundle, voiceId) {
        app.prefs.playgroundBundle = bundle; app.prefs.playgroundVoice = voiceId
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (installed.isEmpty()) {
            SectionCard {
                Text("Welcome to Pocket TTS", style = MaterialTheme.typography.titleLarge)
                Text("Kyutai's Pocket TTS runs fully on your phone. Download a language model (about 185 MB) to start.")
                Button(onClick = openModels) { Text("Get a model") }
            }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Picker("Model", installed, installed.firstOrNull { it.id == bundle }, { it.title }, { bundle = it.id }, Modifier.weight(1f))
            if (voices.isNotEmpty()) {
                Picker("Voice", voices, voices.firstOrNull { it.id == voiceId }, { it.name }, { voiceId = it.id }, Modifier.weight(1f))
            }
        }
        if (voices.isEmpty() && !showBuiltins) {
            Text(
                "Built-in voices are hidden. Pocket TTS is using its internal fallback until you create or import a custom voice.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedTextField(
            value = ui.text, onValueChange = { t -> vm.update { it.copy(text = t) } },
            label = { Text("Text to speak") },
            placeholder = { Text(Catalog.sampleText(bundle ?: "")) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            SAMPLES.take(3).forEachIndexed { i, s ->
                AssistChip(onClick = { vm.update { it.copy(text = s) } }, label = { Text(listOf("Greeting", "Pangram", "Notification")[i]) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!ui.busy) {
                Button(onClick = { if (bundle != null && voiceId != null) vm.speak(bundle!!, voiceId!!) }, enabled = voiceId != null) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, null); Spacer(Modifier.width(8.dp)); Text("Speak")
                }
            } else {
                Button(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, null); Spacer(Modifier.width(8.dp)); Text("Stop") }
            }
            FilledTonalButton(onClick = { vm.shareIntent()?.let { ctx.startActivity(android.content.Intent.createChooser(it, "Share audio")) } }, enabled = ui.hasAudio && !ui.busy) {
                Icon(Icons.Default.Share, null); Spacer(Modifier.width(8.dp)); Text("Share WAV")
            }
            if (ui.busy) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(ui.phase, style = MaterialTheme.typography.bodySmall)
            }
        }
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        ui.stats?.let { s ->
            SectionCard {
                Text("Last run", style = MaterialTheme.typography.titleSmall)
                Text(
                    "First audio after ${s.firstAudioMs} ms · ${"%.1f".format(s.audioSeconds)} s of speech in ${"%.1f".format(s.totalMs / 1000.0)} s " +
                        "(${"%.1f".format(s.speedFactor)}× real time) · ${s.chunks} chunk(s), ${s.frames} frames",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (ui.chunks.size > 1) Text("Chunks: " + ui.chunks.joinToString(" | "), style = MaterialTheme.typography.bodySmall)
            }
        }

        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide generation settings" else "Generation settings") }
        if (advanced) SectionCard {
            OutlinedTextField(
                value = temperatureText,
                onValueChange = { raw ->
                    if (raw.isEmpty() || raw.matches(Regex("""\d*\.?\d*"""))) {
                        temperatureText = raw
                        raw.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let { value ->
                            vm.update { it.copy(temperature = value) }
                        }
                    }
                },
                label = { Text("Temperature") },
                supportingText = { Text("0.3 is the tuned default. Higher values increase sampling variation and can make speech less stable. Any finite non-negative value can be entered.") },
                isError = temperatureText.toFloatOrNull()?.let { it.isFinite() && it >= 0f } != true,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("speak-temperature"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Override model sampler steps (LSD)")
                    Text("Off uses the selected model's default. Higher custom values make each generated frame slower; they are not guaranteed to improve quality.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = ui.customLsdSteps,
                    onCheckedChange = { enabled -> vm.update { it.copy(customLsdSteps = enabled) } },
                    modifier = Modifier.semantics {
                        contentDescription = "Use a custom LSD sampler step count for Speak. Off uses the model default; a high count makes each generated audio frame take longer."
                    },
                )
            }
            if (ui.customLsdSteps) {
                val parsedSteps = lsdText.toLongOrNull()
                OutlinedTextField(
                    value = lsdText,
                    onValueChange = { raw ->
                        if (raw.all { it in '0'..'9' }) {
                            lsdText = raw
                            raw.toLongOrNull()?.takeIf { it > 0L }?.let { value ->
                                vm.update { it.copy(lsdSteps = value) }
                            }
                        }
                    },
                    label = { Text("Sampler steps (LSD)") },
                    supportingText = { Text("Any positive signed 64-bit whole number, with no smaller app-set ceiling. Every step adds another flow-model pass, so high values can take a very long time without improving quality. Extremely high counts can exceed the useful resolution of the 32-bit floating-point sampler time values. Stop cancels between steps.") },
                    isError = parsedSteps == null || parsedSteps <= 0L,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("speak-lsd-steps"),
                )
            }
            LabeledSlider("Speed", ui.speed, 0.5f..3f, { "%.2f×".format(it) }, { v -> vm.update { it.copy(speed = v) } },
                help = "Applied after generation with a pitch-preserving time stretch.")
            LabeledSlider("Pitch", ui.pitch, 0.5f..2f, { "%.2f×".format(it) }, { v -> vm.update { it.copy(pitch = v) } })
            LabeledSlider("Frames after end-of-speech", ui.framesAfterEos.toFloat(), -1f..10f, { if (it < 0) "auto" else it.roundToInt().toString() },
                { v -> vm.update { it.copy(framesAfterEos = v.roundToInt()) } }, steps = 10,
                help = "Extra 80 ms frames generated after the model signals the end of a sentence.")
            if (ui.maxChunkFrames <= 1) {
                Text(
                    "First audio packet: 1 frame. The maximum decoder batch is also 1 frame, so this setting cannot be increased.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LabeledSlider("First packet (frames)", ui.firstChunkFrames.toFloat(), 1f..minOf(8, ui.maxChunkFrames).toFloat(), { "${it.roundToInt()} (${it.roundToInt() * 80} ms)" },
                    { v -> vm.update { it.copy(firstChunkFrames = v.roundToInt()) } }, steps = (minOf(8, ui.maxChunkFrames) - 1).coerceAtLeast(0),
                    help = "Smaller starts playback sooner; larger is more robust on slow phones. It cannot exceed the maximum decoder batch.")
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Custom end-of-speech threshold")
                    Text("Controls how readily the model decides it has finished a sentence. Unusual values can cut off words or leave extra silence. Off keeps the model default.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = ui.eosThresholdEnabled,
                    onCheckedChange = { checked -> vm.update { state -> state.copy(eosThresholdEnabled = checked) } },
                    modifier = Modifier.semantics { contentDescription = "Use a custom end-of-speech threshold in Speak. Unusual values can cut off words or leave extra silence." },
                )
            }
            if (ui.eosThresholdEnabled) {
                OutlinedTextField(
                    value = eosThresholdText,
                    onValueChange = { raw ->
                        if (raw.matches(Regex("""-?\d*(\.\d*)?"""))) {
                            eosThresholdText = raw
                            raw.toFloatOrNull()?.takeIf { it.isFinite() }?.let { value ->
                                vm.update { it.copy(eosThreshold = value) }
                            }
                        }
                    },
                    label = { Text("End-of-speech threshold") },
                    supportingText = { Text("A model-tuning number, not a percentage. Turn the switch off to return to the model default.") },
                    isError = eosThresholdText.toFloatOrNull()?.isFinite() != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("speak-eos-threshold"),
                )
            }
            OutlinedTextField(
                value = minFramesText,
                onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { minFramesText = raw; raw.toIntOrNull()?.let { vm.update { s -> s.copy(minFramesBeforeEos = it) } } } },
                label = { Text("Minimum frames before ending") },
                supportingText = { Text("Makes the model wait before it can finish an utterance. This can protect short words, but too high a value can make short messages drag on. Default: 6.") },
                isError = minFramesText.toIntOrNull()?.let { it >= 0 } != true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("speak-min-frames-eos"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Limit generation noise")
                    Text("Restricts random starting noise. It may make speech more restrained, but very low values can flatten the voice.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = ui.noiseClampEnabled,
                    onCheckedChange = { checked -> vm.update { state -> state.copy(noiseClampEnabled = checked) } },
                    modifier = Modifier.semantics { contentDescription = "Limit random generation noise in Speak. A low limit can make speech more restrained but may flatten the voice." },
                )
            }
            if (ui.noiseClampEnabled) {
                OutlinedTextField(
                    value = noiseClampText,
                    onValueChange = { raw ->
                        if (raw.matches(Regex("""\d*(\.\d*)?"""))) {
                            noiseClampText = raw
                            raw.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let { value ->
                                vm.update { it.copy(noiseClamp = value) }
                            }
                        }
                    },
                    label = { Text("Noise clamp") },
                    supportingText = { Text("Zero removes the random starting noise entirely. Enter zero or a positive number.") },
                    isError = noiseClampText.toFloatOrNull()?.let { it.isFinite() && it >= 0f } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("speak-noise-clamp"),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Custom text chunk size")
                    Text("Splits long text into smaller sections. Smaller sections can start sooner but may sound less natural across sentence boundaries. Off uses the model default.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = ui.maxTokensPerChunkEnabled,
                    onCheckedChange = { checked -> vm.update { state -> state.copy(maxTokensPerChunkEnabled = checked) } },
                    modifier = Modifier.semantics { contentDescription = "Use a custom text chunk size in Speak. Smaller chunks may start sooner but can sound less natural at sentence boundaries." },
                )
            }
            if (ui.maxTokensPerChunkEnabled) {
                OutlinedTextField(
                    value = maxTokensText,
                    onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { maxTokensText = raw; raw.toIntOrNull()?.takeIf { it > 0 }?.let { vm.update { s -> s.copy(maxTokensPerChunk = it) } } } },
                    label = { Text("Maximum text tokens per chunk") },
                    supportingText = { Text("Must be a positive whole number. The model's default is used when the override is off.") },
                    isError = maxTokensText.toIntOrNull()?.let { it > 0 } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("speak-max-tokens"),
                )
            }
            OutlinedTextField(
                value = maxBatchText,
                onValueChange = { raw -> if (raw.all { it in '0'..'9' }) { maxBatchText = raw; raw.toIntOrNull()?.takeIf { it > 0 }?.let { vm.update { s -> s.copy(maxChunkFrames = it, firstChunkFrames = minOf(s.firstChunkFrames, it)) } } } },
                label = { Text("Maximum decoder batch frames") },
                supportingText = { Text("Larger batches can improve throughput but use more memory and may delay audio delivery. Reducing this value also lowers the first packet if necessary, because the first packet cannot be larger than a batch.") },
                isError = maxBatchText.toIntOrNull()?.let { it <= 0 } != false,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("speak-max-batch-frames"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Fixed seed (${ui.seed})")
                    Text("Keeps the random starting point the same so the same text and settings can produce repeatable speech. Turn it off for more variation.", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { vm.update { it.copy(seed = (0L..99999L).random()) } }, enabled = ui.fixedSeed) { Text("Reroll") }
                Switch(
                    checked = ui.fixedSeed,
                    onCheckedChange = { enabled -> vm.update { it.copy(fixedSeed = enabled) } },
                    modifier = Modifier.semantics {
                        contentDescription = "Use a fixed random seed for repeatable speech. The same text and settings can reuse the same random starting point."
                    },
                )
            }
            TextButton(onClick = {
                vm.update { SpeakUi(text = it.text) }
                temperatureText = "0.3"
                lsdText = "1"
                eosThresholdText = "-4"
                noiseClampText = "3"
                maxTokensText = "50"
                maxBatchText = "16"
                minFramesText = "6"
            }) { Text("Reset to defaults") }
        }
        SectionTitle("More samples")
        SAMPLES.drop(3).forEach { s -> TextButton(onClick = { vm.update { it.copy(text = s) } }) { Text(s, maxLines = 2) } }
    }
}
