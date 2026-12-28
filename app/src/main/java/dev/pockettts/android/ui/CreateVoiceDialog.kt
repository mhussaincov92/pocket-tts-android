package dev.pockettts.android.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.AudioDecoder
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.audio.VoiceRecorder
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.core.Audio
import dev.pockettts.core.PocketTtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val RECORD_SCRIPT =
    "Read this aloud in your normal speaking voice, at a comfortable pace. Keep going until the recording stops: \"On a quiet Saturday morning, I opened the window and listened to the birds outside. The air was fresh, the sky was bright, and the street was beginning to wake up. I made a cup of tea, checked the time, and wrote a short list of things to do. First, I needed to call my family and ask how everyone was doing. Then I planned to visit the local shop, buy some fruit, and take a walk beside the river. The path was dry, although a little wind moved the leaves along the pavement. A cyclist passed, someone laughed nearby, and a dog barked twice. It was an ordinary day, but there was no need to hurry. I could speak clearly, pause naturally, and enjoy the moment.\""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateVoiceDialog(app: PocketApp, bundle: String, mode: CreateMode, onDismiss: () -> Unit) {
    val lab = remember { VoiceLab(app) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var draft by remember { mutableStateOf<VoiceDraft?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var consent by remember { mutableStateOf(false) }
    var cloneSeconds by remember(bundle) {
        mutableFloatStateOf(app.prefs.referenceProcessingOptions().maxReferenceSeconds.toFloat())
    }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    val needsConsent = mode == CreateMode.RECORD || mode == CreateMode.IMPORT

    DisposableEffect(Unit) { onDispose { token?.cancel() } }

    fun run(label: String, block: (PocketTtsEngine.CancelToken) -> VoiceDraft) {
        val t = app.engines.newJob(); token = t
        working = label; error = null
        scope.launch {
            try {
                draft = withContext(Dispatchers.Default) { block(t) }
            } catch (e: Throwable) {
                if (!t.isCancelled) error = e.message ?: e.toString()
            } finally {
                working = null
            }
        }
    }

    Dialog(onDismissRequest = { token?.cancel(); onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                TopAppBar(
                    title = { Text(mode.title) },
                    navigationIcon = { IconButton(onClick = { token?.cancel(); onDismiss() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close") } },
                )
            }) { pad ->
                Column(
                    Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(mode.blurb, style = MaterialTheme.typography.bodyLarge)
                    if (mode == CreateMode.RECORD || mode == CreateMode.IMPORT) {
                        SectionCard {
                            Text("Maximum reference length", style = MaterialTheme.typography.titleMedium)
                            Text("${cloneSeconds.roundToInt()} seconds")
                            Slider(
                                value = cloneSeconds,
                                onValueChange = { cloneSeconds = it.roundToInt().toFloat() },
                                valueRange = 1f..60f,
                                steps = 58,
                                enabled = working == null,
                                modifier = Modifier.semantics {
                                    contentDescription = "Maximum reference duration in seconds"
                                    stateDescription = "${cloneSeconds.roundToInt()} seconds"
                                },
                            )
                            Text(
                                "Choose between 1 and 60 seconds. Recording stops at this limit; imported audio is decoded only up to the same maximum. Longer is not automatically better: clean, steady speech matters most.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            val conditioningSeconds = app.voiceSettings.conditioningMaxSeconds(bundle)
                            val frameRate = app.models.config(bundle)?.frameRate ?: 12.5
                            val conditioningFrames = app.voiceSettings.conditioningMaxFrames(bundle, frameRate)
                            if (conditioningSeconds + 0.0001 < cloneSeconds.toDouble()) {
                                Text(
                                    "This model currently sends up to ${"%.1f".format(conditioningSeconds)} seconds ($conditioningFrames frames) into the voice encoder, but you have selected ${cloneSeconds.roundToInt()} seconds. The rest would be kept as your original recording but would not be used to build the speaker voice. Longer conditioning can take longer and use more memory.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Button(
                                    onClick = {
                                        val targetSeconds = cloneSeconds.toDouble()
                                        working = "Updating this model's voice-conditioning limit…"
                                        error = null
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    app.engines.withBundleMaintenance(bundle) {
                                                        app.voiceSettings.setConditioningMaxSeconds(bundle, targetSeconds)
                                                        app.conditioning.clearModelCache(bundle)
                                                        app.engines.release(bundle)
                                                    }
                                                }
                                            } catch (e: Throwable) {
                                                error = "Could not update the conditioning limit: ${e.message}"
                                            } finally {
                                                working = null
                                            }
                                        }
                                    },
                                    enabled = working == null,
                                ) { Text("Use all ${cloneSeconds.roundToInt()} seconds for cloning") }
                                Text(
                                    "Updating this limit stops any speech using this model and rebuilds its cached voice data next time. Your saved original recordings are not changed.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else {
                                Text(
                                    "This model's current encoder limit covers the selected ${cloneSeconds.roundToInt()} seconds. Up to ${"%.1f".format(conditioningSeconds)} seconds ($conditioningFrames frames) can be used to build the speaker voice.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    if (needsConsent) {
                        SectionCard {
                            Text(
                                "Only clone a voice with the explicit consent of its owner. Using cloned voices to impersonate or deceive " +
                                    "is prohibited by the model's terms. Recordings stay on this phone.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = consent, onCheckedChange = { consent = it })
                                Text("This is my voice, or I have the speaker's permission.")
                            }
                        }
                    }
                    val d = draft
                    if (d == null) {
                        when (mode) {
                            CreateMode.RECORD -> RecordPane(
                                enabled = consent && working == null,
                                maxSeconds = cloneSeconds.roundToInt(),
                            ) { audio ->
                                run("Cloning voice…") { t ->
                                    lab.clone(
                                        bundle, audio, VoiceOrigin.RECORDED,
                                        maxReferenceSeconds = cloneSeconds.roundToInt().toDouble(),
                                        token = t,
                                    )
                                }
                            }
                            CreateMode.IMPORT -> {
                                val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                                    if (uri != null) run("Decoding and cloning…") { t ->
                                        val maxSeconds = cloneSeconds.roundToInt().toDouble()
                                        val audio = AudioDecoder.decode(ctx, uri, maxSeconds) { t.isCancelled }
                                        lab.clone(
                                            bundle,
                                            audio,
                                            VoiceOrigin.IMPORTED,
                                            uri.lastPathSegment?.substringAfterLast('/') ?: "",
                                            maxReferenceSeconds = maxSeconds,
                                            token = t,
                                        )
                                    }
                                }
                                Text("Choose a clean recording of one person. Only the selected first 1–60 seconds are used; noise and room echo are cloned too.")
                                Button(onClick = { picker.launch("audio/*") }, enabled = consent && working == null) { Text("Choose audio file") }
                            }
                            CreateMode.LIBRARY -> {
                                Text("These are the public recordings Kyutai's built-in voices were made from. Cloning one gives an editable copy you can remix, blend, and use with any language model.")
                                Catalog.kyutaiVoices.filter { it.origin != null }.forEach { v ->
                                    ListItem(
                                        headlineContent = { Text(v.label) },
                                        supportingContent = { Text(v.origin!!) },
                                        trailingContent = {
                                            TextButton(onClick = { run("Downloading ${v.label}…") { t -> lab.cloneFromLibrary(bundle, v.key, t) } }, enabled = working == null) { Text("Clone") }
                                        },
                                    )
                                }
                            }
                            CreateMode.REMIX -> RemixPane(app, bundle, enabled = working == null) { base, st, variation, seed ->
                                run("Rendering and re-cloning…") { t -> lab.remix(bundle, base, st, variation, seed, t) }
                            }
                            CreateMode.BLEND -> BlendPane(app, bundle, enabled = working == null) { a, b, w, seed ->
                                run("Blending voices…") { t -> lab.blend(bundle, a, b, w, seed, t) }
                            }
                        }
                    } else {
                        ReviewPane(app, lab, d, consent, onRetry = { draft = null }, onSaved = onDismiss)
                    }
                    working?.let {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            CircularProgressIndicator(Modifier.size(24.dp)); Text(it)
                            TextButton(onClick = { token?.cancel(); working = "Cancelling…" }) { Text("Cancel") }
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun RecordPane(enabled: Boolean, maxSeconds: Int, onDone: (Audio) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder() }
    var recording by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var seconds by remember { mutableFloatStateOf(0f) }
    var take by remember { mutableStateOf<Audio?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (!ok) err = "Microphone permission is needed to record." }
    DisposableEffect(Unit) { onDispose { recorder.stop() } }

    fun start() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            perm.launch(Manifest.permission.RECORD_AUDIO); return
        }
        recording = true; take = null; err = null
        scope.launch {
            try {
                take = withContext(Dispatchers.IO) { recorder.record(maxSeconds) { l, s -> level = l; seconds = s } }
            } catch (e: Throwable) {
                err = e.message
            } finally {
                recording = false
            }
        }
    }

    Text(RECORD_SCRIPT, style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(progress = { (level * 6).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    Text(
        if (recording) "Recording… %.1f s (maximum %d s)".format(seconds, maxSeconds)
        else take?.let { "Recorded %.1f s".format(it.durationSec) }
            ?: "Quiet room, phone ~20 cm from your mouth."
    )
    take?.takeIf { it.durationSec < 1.0 }?.let {
        Text("At least 1 second of usable speech is needed. Record again for longer.", color = MaterialTheme.colorScheme.error)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!recording) Button(onClick = { start() }, enabled = enabled) { Text(if (take == null) "Start recording" else "Record again") }
        else Button(onClick = { recorder.stop() }) { Text("Stop") }
        take?.let { a ->
            OutlinedButton(onClick = { scope.launch(Dispatchers.Default) { PcmPlayer.playBlocking(a) } }, enabled = !recording) { Text("Play back") }
            FilledTonalButton(onClick = { onDone(a) }, enabled = enabled && !recording && a.durationSec >= 1.0) { Text("Clone it") }
        }
    }
    err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun RemixPane(app: PocketApp, bundle: String, enabled: Boolean, onGo: (String, Float, Float, Long) -> Unit) {
    val voices = remember { app.voices.voicesFor(bundle, includeBuiltins = app.prefs.showBuiltinVoices) }
    var base by remember { mutableStateOf(voices.firstOrNull()?.id) }
    var semis by remember { mutableFloatStateOf(-3f) }
    var variation by remember { mutableFloatStateOf(0.7f) }
    var seed by remember { mutableStateOf((0L..99999L).random()) }
    if (voices.isEmpty()) Text("No voices are available. Create a custom voice first or enable built-in voices in Settings.")
    Picker("Start from", voices, voices.firstOrNull { it.id == base }, { it.name }, { base = it.id })
    LabeledSlider("Pitch & size", semis, -8f..8f, { "%+.1f semitones".format(it) }, { semis = (it * 2).roundToInt() / 2f },
        help = "Negative: deeper, larger-sounding speaker. Positive: higher, smaller.")
    LabeledSlider("Variation", variation, 0.2f..1.3f, { "%.2f".format(it) }, { variation = it },
        help = "Sampling temperature used while rendering the voice; higher drifts further from the original.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { base?.let { onGo(it, semis, variation, seed) } }, enabled = enabled && base != null) { Text("Create remix") }
        OutlinedButton(onClick = { seed = (0L..99999L).random() }) { Text("New seed ($seed)") }
    }
}

@Composable
private fun BlendPane(app: PocketApp, bundle: String, enabled: Boolean, onGo: (String, String, Float, Long) -> Unit) {
    val voices = remember { app.voices.voicesFor(bundle, includeBuiltins = app.prefs.showBuiltinVoices) }
    var a by remember { mutableStateOf(voices.getOrNull(0)?.id) }
    var b by remember { mutableStateOf(voices.getOrNull(1)?.id) }
    var w by remember { mutableFloatStateOf(0.5f) }
    Text("Experimental: both voices read the same text, then their speaker embeddings are interpolated frame by frame.")
    if (voices.size < 2) Text(
        if (voices.isEmpty()) "No voices are available. Create a custom voice first or enable built-in voices in Settings."
        else "You need at least two voices. Add another custom voice or enable built-in voices in Settings.",
        color = MaterialTheme.colorScheme.error,
    )
    Picker("Voice A", voices, voices.firstOrNull { it.id == a }, { it.name }, { a = it.id })
    Picker("Voice B", voices, voices.firstOrNull { it.id == b }, { it.name }, { b = it.id })
    LabeledSlider("Mix", w, 0f..1f, { "${(100 - it * 100).roundToInt()}% A · ${(it * 100).roundToInt()}% B" }, { w = it })
    Button(onClick = { onGo(a!!, b!!, w, 1234L) }, enabled = enabled && a != null && b != null && a != b) { Text("Blend") }
}

@Composable
private fun ReviewPane(app: PocketApp, lab: VoiceLab, draft: VoiceDraft, consent: Boolean, onRetry: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(draft.note.substringBefore(',').removePrefix("from ").ifBlank { "My voice" }.let { if (draft.origin == VoiceOrigin.REMIX) "$it remix" else it }) }
    var text by remember { mutableStateOf(Catalog.sampleText(draft.bundle)) }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    var speaking by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { token?.cancel() } }

    SectionCard {
        Text("New voice ready", style = MaterialTheme.typography.titleMedium)
        draft.processingNotice?.let { notice ->
            Text(
                notice,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (draft.origin == VoiceOrigin.BLEND) {
            Text(
                "Blended speaker representation for model %s: %d frames at %.2f frames per second. The generated source clip is %.1f seconds and the prepared reference is %.1f seconds. Conditioning limit: %d frames. %s"
                    .format(
                        draft.conditioningInfo.bundle,
                        draft.conditioningInfo.embeddingFrames,
                        draft.conditioningInfo.frameRate,
                        draft.originalRecording.durationSec,
                        draft.reference.durationSec,
                        draft.conditioningInfo.conditioningLimitFrames,
                        draft.note,
                    ),
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(
                "Model %s: %d embedding frames from %.1f seconds actually sent to the encoder. The source recording is %.1f seconds and the prepared reference is %.1f seconds. Conditioning limit: %d frames. %s"
                    .format(
                        draft.conditioningInfo.bundle,
                        draft.conditioningInfo.embeddingFrames,
                        draft.conditioningInfo.inputDurationSeconds,
                        draft.originalRecording.durationSec,
                        draft.reference.durationSec,
                        draft.conditioningInfo.conditioningLimitFrames,
                        draft.note,
                    ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            "The original recording is kept unchanged after Android decodes it. The prepared reference is the cleaned copy used by the voice model. The encoder may use less than the full prepared reference when its conditioning limit is lower.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    OutlinedTextField(text, { text = it }, label = { Text("Preview text") }, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            if (speaking) { token?.cancel(); return@Button }
            val t = app.engines.newJob(); token = t; speaking = true
            scope.launch {
                runCatching { withContext(Dispatchers.Default) { lab.preview(draft, text, t) } }
                speaking = false
            }
        }) { Text(if (speaking) "Stop" else "Preview") }
    }
    Text("Listen to the original decoded recording before Pocket TTS cleanup.", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(
        onClick = { scope.launch(Dispatchers.Default) { PcmPlayer.playBlocking(draft.originalRecording) } },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Play original recording") }
    Text("Listen to the prepared copy that is used when the model learns this voice.", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(
        onClick = { scope.launch(Dispatchers.Default) { PcmPlayer.playBlocking(draft.reference) } },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Play processed reference") }
    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { token?.cancel(); lab.save(draft, name, consent); onSaved() }, enabled = name.isNotBlank()) { Text("Save voice") }
        TextButton(onClick = { token?.cancel(); onRetry() }) { Text("Start over") }
    }
}
