package dev.pockettts.android.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Blender
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedAssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.ReferenceAudioProfile
import dev.pockettts.core.BundleConfig
import dev.pockettts.android.data.ReferenceNormalisationMode
import dev.pockettts.core.PocketTtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil

enum class CreateMode(val title: String, val icon: ImageVector, val blurb: String) {
    RECORD("Record", Icons.Default.Mic, "Clone from 1–60 seconds of your microphone"),
    IMPORT("Import file", Icons.Default.FileOpen, "Clone from an audio file"),
    LIBRARY("Kyutai library", Icons.Default.LibraryMusic, "Editable copy of a built-in voice"),
    REMIX("Remix", Icons.Default.Tune, "Shift pitch & character of a voice"),
    BLEND("Blend", Icons.Default.Blender, "Mix two voices together"),
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun VoicesScreen(app: PocketApp, openModels: () -> Unit) {
    val statusMap by app.models.status.collectAsState()
    val rev by app.voices.revision.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    val installed = remember(statusMap) { app.models.installed() }
    var bundle by rememberSaveable { mutableStateOf(app.prefs.playgroundBundle) }
    if (bundle == null || installed.none { it.id == bundle }) bundle = installed.firstOrNull()?.id
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var creating by remember { mutableStateOf<CreateMode?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Pair<String, String>?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var exportingVoiceId by remember { mutableStateOf<String?>(null) }
    var showVoiceSettings by rememberSaveable { mutableStateOf(false) }
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = exportingVoiceId
        exportingVoiceId = null
        if (uri != null && id != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = ctx.contentResolver.openOutputStream(uri) ?: error("Android could not open the destination file.")
                    stream.use { app.voices.exportCustom(id, it) }
                }
                message = "Voice backup exported."
            } catch (e: Throwable) {
                message = "Export failed: ${e.message}"
            }
        }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busyKey = "voice-import"
            try {
                val importedId = withContext(Dispatchers.IO) {
                    val stream = ctx.contentResolver.openInputStream(uri) ?: error("Android could not open that file.")
                    stream.use { app.voices.importCustom(it) }
                }
                message = "Imported voice: ${app.voices.displayName("c:$importedId")}"
            } catch (e: Throwable) {
                message = "Import failed: ${e.message}"
            } finally {
                busyKey = null
            }
        }
    }

    if (installed.isEmpty() || bundle == null) {
        Column(Modifier.padding(16.dp)) {
            SectionCard {
                Text("No model installed yet.")
                TextButton(onClick = openModels) { Text("Download a model") }
            }
        }
        return
    }
    val b = bundle!!
    val spec = Catalog.bundle(b)!!
    val processingOptions = remember(prefsRev, b) { app.voiceSettings.referenceProcessingOptions() }
    val modelFrameRate = remember(b) {
        runCatching { BundleConfig.load(File(app.models.dir(b), "bundle.json")).frameRate }.getOrDefault(12.5)
    }
    val conditioningFrames = app.voiceSettings.conditioningMaxFrames(b, modelFrameRate)
    val conditioningCacheEnabled = remember(prefsRev, b) { app.voiceSettings.conditioningCacheEnabled(b) }
    val custom = remember(rev) { app.voices.customMetas() }
    val defaultVoice = remember(b, rev, prefsRev) { app.engines.resolveVoice(b, null) }
    val showBuiltins = remember(prefsRev) { app.prefs.showBuiltinVoices }

    fun play(voiceId: String) {
        token?.cancel()
        if (playing == voiceId) { playing = null; return }
        val t = app.engines.newJob()
        token = t; playing = voiceId
        scope.launch {
            try {
                withContext(Dispatchers.Default) { VoiceLab(app).previewSaved(b, voiceId, Catalog.sampleText(b), t) }
            } catch (e: Throwable) {
                message = e.message
            } finally {
                if (token === t) playing = null
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        item {
            Picker("Model", installed, installed.first { it.id == b }, { it.title }, { bundle = it.id })
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            OutlinedButton(
                onClick = { importBackup.launch(arrayOf("application/zip", "application/octet-stream")) },
                enabled = busyKey == null,
            ) { Text("Import voice backup") }

            TextButton(onClick = { showVoiceSettings = !showVoiceSettings }) {
                Text(if (showVoiceSettings) "Hide voice preparation and conditioning settings" else "Voice preparation and conditioning settings")
            }
            if (showVoiceSettings) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Voice preparation", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "These choices are shared by all models because a saved voice has one prepared reference recording. They are used for new voices. Changing them does not alter a voice already saved: choose Reprocess from preserved original recording on that voice to make a new prepared copy. Your original recording is kept separately. The app always converts audio to the mono 24 kHz format required by the model.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(ReferenceAudioProfile.ORIGINAL, ReferenceAudioProfile.CLEAN, ReferenceAudioProfile.ENHANCED).forEach { profile ->
                            TextButton(onClick = {
                                app.voiceSettings.setReferenceProcessingOptions(processingOptions.withProfile(profile))
                            }) { Text(if (processingOptions.profile == profile) "Selected: ${profile.name.lowercase()}" else profile.name.lowercase().replaceFirstChar { it.uppercase() }) }
                        }
                    }
                    if (processingOptions.profile == ReferenceAudioProfile.CUSTOM) {
                        Text("Custom settings: one or more options have been changed since the last profile was selected.", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "Original skips optional cleanup. Clean trims long silence and normalises level. Enhanced also applies a simple noise gate and gentle filtering/compression. Profiles are starting points; every option below remains editable.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LabeledSlider(
                        "Maximum reference duration",
                        processingOptions.maxReferenceSeconds.toFloat(), 1f..60f,
                        { "%.1f seconds".format(it) },
                        { value -> app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, maxReferenceSeconds = value.toDouble())) },
                        help = "The app keeps no more than this much reference audio before voice conditioning.",
                    )
                    VoiceSettingsToggle(
                        "Trim silence at the beginning and end",
                        "Removes long quiet lead-in and tail sections. It does not cut short pauses inside speech.",
                        processingOptions.trimSilence,
                        "Trim quiet sections from voice reference audio",
                    ) { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, trimSilence = it)) }
                    if (processingOptions.trimSilence) {
                        LabeledSlider(
                            "Silence detection threshold", processingOptions.silenceThresholdDb, -65f..-25f,
                            { "%.0f dBFS".format(it) },
                            { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, silenceThresholdDb = it)) },
                            help = "A higher threshold treats more quiet sound as silence. If the beginning of a quiet voice disappears, lower the threshold.",
                        )
                        LabeledSlider(
                            "Minimum silence before trimming", processingOptions.minimumSilenceMs.toFloat(), 0f..1000f,
                            { "${it.toInt()} milliseconds" },
                            { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, minimumSilenceMs = it.toInt())) },
                            help = "A quiet section must last at least this long before it can be removed from an edge.",
                        )
                        LabeledSlider(
                            "Keep padding around speech", processingOptions.retainedPaddingMs.toFloat(), 0f..500f,
                            { "${it.toInt()} milliseconds" },
                            { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, retainedPaddingMs = it.toInt())) },
                            help = "Keeps a little quiet audio before and after the voice so word beginnings and endings are not clipped.",
                        )
                    }
                    VoiceSettingsToggle(
                        "Normalise recording level",
                        "Makes the recording louder or quieter so the model receives a more consistent level. Turn it off to keep the source level.",
                        processingOptions.normalise,
                        "Normalise voice reference recording level",
                    ) { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, normalise = it)) }
                    if (processingOptions.normalise) {
                        TextButton(onClick = {
                            val next = if (processingOptions.normalisationMode.name == "PEAK")
                                ReferenceNormalisationMode.AVERAGE
                            else ReferenceNormalisationMode.PEAK
                            app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, normalisationMode = next))
                        }) {
                            Text("Level matching: ${processingOptions.normalisationMode.name.lowercase().replaceFirstChar { it.uppercase() }}")
                        }
                        Text(
                            if (processingOptions.normalisationMode.name == "PEAK")
                                "Peak mode sets the loudest point to a safe level. It is simple and predictable."
                            else "Average mode tries to bring the overall level closer to a target while avoiding clipping. It is not a broadcast loudness standard.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    VoiceSettingsToggle(
                        "Reduce quiet background noise",
                        "Uses a lightweight noise gate to turn down very quiet sections. It is not studio-quality noise removal and can soften quiet syllables if set too strongly.",
                        processingOptions.noiseReductionEnabled,
                        "Reduce quiet background noise in the voice reference",
                    ) { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, noiseReductionEnabled = it)) }
                    if (processingOptions.noiseReductionEnabled) {
                        LabeledSlider(
                            "Noise reduction strength", processingOptions.noiseReductionStrength, 0f..1f,
                            { "%.2f".format(it) },
                            { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, noiseReductionStrength = it)) },
                            help = "Start gently. Stronger settings can remove quiet parts of a person's voice as well as background noise.",
                        )
                    }
                    VoiceSettingsToggle(
                        "Light voice enhancement",
                        "Reduces some low rumble and gently evens out loud peaks. It can change the tone of the recording; turn it off for the most natural result.",
                        processingOptions.enhancementEnabled,
                        "Apply light filtering and compression to the voice reference",
                    ) { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, enhancementEnabled = it)) }
                    if (processingOptions.enhancementEnabled) {
                        LabeledSlider(
                            "Enhancement strength", processingOptions.enhancementStrength, 0f..1f,
                            { "%.2f".format(it) },
                            { app.voiceSettings.setReferenceProcessingOptions(processingOptions.copy(profile = ReferenceAudioProfile.CUSTOM, enhancementStrength = it)) },
                            help = "Higher values apply stronger rumble filtering and peak compression.",
                        )
                    }

                    HorizontalDivider()
                    if (spec.canClone) {
                    Text("Voice conditioning", style = MaterialTheme.typography.titleSmall)
                    var conditioningSecondsText by remember(b) {
                        mutableStateOf(app.voiceSettings.conditioningMaxSeconds(b).toString())
                    }
                    val pendingConditioningSeconds = conditioningSecondsText.toDoubleOrNull()
                        ?.takeIf { it in 1.0..60.0 }
                    val displayedConditioningFrames =
                        ceil((pendingConditioningSeconds ?: app.voiceSettings.conditioningMaxSeconds(b)) * modelFrameRate).toInt()
                    OutlinedTextField(
                        value = conditioningSecondsText,
                        onValueChange = { raw ->
                            if (raw.matches(Regex("""\d*(\.\d*)?"""))) conditioningSecondsText = raw
                        },
                        label = { Text("Maximum conditioning duration in seconds") },
                        supportingText = {
                            Text("The speaker encoder uses at most this much audio, up to 60 seconds. This model runs at ${"%.2f".format(modelFrameRate)} frames per second. The entered limit is about $displayedConditioningFrames frames. Longer references do not automatically mean better voice matching; clean, steady speech matters more.")
                        },
                        isError = pendingConditioningSeconds == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("conditioning-max-seconds"),
                    )
                    Button(
                        onClick = {
                            val seconds = pendingConditioningSeconds ?: return@Button
                            busyKey = "conditioning-limit-$b"
                            message = "Updating this model's conditioning limit. Speech using this model will stop before its cache is replaced."
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        app.engines.withBundleMaintenance(b) {
                                            app.voiceSettings.setConditioningMaxSeconds(b, seconds)
                                            app.conditioning.clearModelCache(b)
                                            app.engines.release(b)
                                        }
                                    }
                                    message = "Conditioning limit saved. The model will use the new limit the next time it loads."
                                } catch (e: Throwable) {
                                    message = "Could not update the conditioning limit: ${e.message}"
                                } finally {
                                    busyKey = null
                                }
                            }
                        },
                        enabled = pendingConditioningSeconds != null &&
                            pendingConditioningSeconds != app.voiceSettings.conditioningMaxSeconds(b) &&
                            busyKey == null,
                    ) { Text("Apply conditioning limit") }
                    VoiceSettingsToggle(
                        "Save and reuse speaker embeddings",
                        "When on, the app saves the model-specific voice representation on this phone so it can load faster next time. When off, it rebuilds the representation when needed and does not keep the reusable tensor file.",
                        conditioningCacheEnabled,
                        "Save and reuse speaker embedding cache for this model",
                    ) { enabled ->
                        busyKey = "conditioning-cache-$b"
                        message = "Updating the model's speaker-embedding cache setting."
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    app.engines.withBundleMaintenance(b) {
                                        app.voiceSettings.setConditioningCacheEnabled(b, enabled)
                                        if (!enabled) app.conditioning.clearModelCache(b, preserveMetadata = true)
                                        app.engines.release(b)
                                    }
                                }
                                message = if (enabled) {
                                    "Speaker-embedding caching is enabled for this model."
                                } else {
                                    "Speaker-embedding caching is disabled for this model. Saved tensor files for this model were removed."
                                }
                            } catch (e: Throwable) {
                                message = "Could not update speaker-embedding caching: ${e.message}"
                            } finally {
                                busyKey = null
                            }
                        }
                    }
                    Text(
                        "A speaker embedding belongs to one model. Changing the source recording, processing recipe, model export or conditioning limit makes the old embedding stale and it must be rebuilt. The original voice recording is kept once; reprocessing it changes the prepared reference for every model and removes the old cached embeddings for all models.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    } else {
                        Text(
                            "This model does not include a voice encoder, so it cannot create or condition cloned voices. Reference preparation preferences above are shared and will be ready when you switch to a model that supports voice cloning.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (spec.canClone) {
                SectionTitle("Create a voice")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CreateMode.entries.forEach { m ->
                        ElevatedAssistChip(onClick = { creating = m }, label = { Text(m.title) }, leadingIcon = { Icon(m.icon, null, Modifier.size(18.dp)) })
                    }
                }
                Text(
                    "Custom voices work with every language model that supports cloning. The star marks the voice Android uses for this model.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SectionTitle("Your voices")
                if (custom.isEmpty()) Text("None yet — record, import, remix or blend one above.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    if (showBuiltins) "This model has no voice encoder, so it can only use its preset voices. The star marks the voice Android uses."
                    else "This model has no voice encoder. Preset voices are hidden and custom voice creation is not supported by this model.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
                )
                SectionTitle("Saved custom voices")
                Text(
                    "You can still import, export, rename or remove saved voices here. Switch to a model with cloning support to use them.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (custom.isEmpty()) Text("No saved custom voices yet.")
            }
        }
        items(custom, key = { "c:" + it.id }) { m ->
            val id = "c:" + m.id
            var menu by remember { mutableStateOf(false) }
            ListItem(
                headlineContent = { Text(m.name) },
                supportingContent = {
                    Column {
                        Text(
                            if (spec.canClone) app.voices.voicesFor(b).firstOrNull { it.id == id }?.subtitle ?: ""
                            else "Saved voice · cloning unavailable for this model",
                        )
                        if (!app.voices.originalRecordingFile(m.id).isFile) {
                            Text(
                                "This older saved voice has no preserved original recording. Its reference cannot be reprocessed, but it can still be used and its speaker embedding can be rebuilt.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (spec.canClone) {
                            val savedModels = app.conditioning.cachedModelIds(m.id)
                                .map { modelId -> Catalog.bundle(modelId)?.title ?: modelId }
                            if (savedModels.isNotEmpty()) {
                                Text(
                                    "Saved model-specific embeddings: ${savedModels.joinToString(", ")}.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            val info = app.conditioning.info(m.id, b)
                            if (info != null) {
                                Text(
                                    "Last conditioning for ${spec.title}: ${info.embeddingFrames} frames, %.1f seconds used".format(info.inputDurationSeconds) +
                                        if (b in app.conditioning.cachedModelIds(m.id)) " · saved on this phone" else " · not saved to disk",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else {
                                Text(
                                    if (b in app.conditioning.cachedModelIds(m.id)) "Saved embedding for ${spec.title} will be checked and rebuilt if its source or model has changed."
                                    else "No reusable embedding for ${spec.title} yet; it will be built when this voice is first used.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        } else {
                            Text(
                                "Speaker embeddings are not available in ${spec.title}. Switch to a model with voice cloning to build a model-specific embedding.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                },
                leadingContent = {
                    if (spec.canClone) StarButton(defaultVoice == id) { app.prefs.setDefaultVoice(b, id) }
                },
                trailingContent = {
                    Row {
                        PlayButton(playing == id, enabled = spec.canClone) { play(id) }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options for ${m.name}") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = false; renaming = m.id to m.name })
                            DropdownMenuItem(text = { Text("Export voice backup") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = {
                                menu = false
                                exportingVoiceId = m.id
                                val safeName = m.name.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "PocketVoice" }
                                exportBackup.launch("$safeName.pocketvoice")
                            })
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("Play original recording")
                                        Text("Hear the decoded source before Pocket TTS reference processing.", style = MaterialTheme.typography.bodySmall)
                                    }
                                },
                                enabled = app.voices.originalRecordingFile(m.id).isFile,
                                onClick = {
                                    menu = false
                                    scope.launch(Dispatchers.Default) {
                                        runCatching { app.voices.originalRecordingAudio(m.id)?.let { PcmPlayer.playBlocking(it) } }
                                            .onFailure { message = "Original preview failed: ${it.message}" }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("Play processed reference")
                                        Text("Hear the prepared copy used to build this model's speaker embedding.", style = MaterialTheme.typography.bodySmall)
                                    }
                                },
                                onClick = {
                                    menu = false
                                    scope.launch(Dispatchers.Default) {
                                        runCatching { PcmPlayer.playBlocking(app.voices.referenceAudio(m.id)) }
                                            .onFailure { message = "Reference preview failed: ${it.message}" }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("Rebuild speaker embedding")
                                        Text("Recreates the speaker representation for ${spec.title} and refreshes the in-memory copy used during speech.", style = MaterialTheme.typography.bodySmall)
                                    }
                                },
                                enabled = spec.canClone,
                                onClick = {
                                    menu = false
                                    busyKey = id
                                    message = "Rebuilding the speaker representation for ${spec.title}. If this voice is speaking, that utterance will stop before its cache is refreshed."
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { app.engines.recondition(b, id) }
                                            val info = app.conditioning.info(m.id, b)
                                            message = if (info != null)
                                                "Rebuilt for ${spec.title}: ${info.embeddingFrames} frames from %.1f seconds of audio.".format(info.inputDurationSeconds)
                                            else "Speaker embedding rebuilt for ${b}."
                                        } catch (e: Throwable) {
                                            message = "Rebuild failed: ${e.message}"
                                        } finally { busyKey = null }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("Reprocess from preserved original recording")
                                        Text("Applies the current cleanup settings to a new copy, keeps the original unchanged, and removes stale model embeddings.", style = MaterialTheme.typography.bodySmall)
                                    }
                                },
                                enabled = app.voices.originalRecordingFile(m.id).isFile,
                                onClick = {
                                    menu = false
                                    busyKey = "reprocess-$id"
                                    message = "Reprocessing the preserved original recording for ${m.name}. If this voice is speaking, that utterance will stop before its reference is replaced."
                                    scope.launch {
                                        try {
                                            val result = withContext(Dispatchers.IO) {
                                                app.engines.withVoiceMaintenance(id) {
                                                    app.conditioning.reprocessFromOriginal(m.id, processingOptions)
                                                }
                                            }
                                            message = "Reference reprocessed. ${"%.1f".format(result.retainedDurationSeconds)} seconds retained. Old embeddings for every model were removed and will be rebuilt when each model next needs this voice."
                                        } catch (e: Throwable) {
                                            message = "Reprocessing failed: ${e.message}"
                                        } finally { busyKey = null }
                                    }
                                },
                            )
                            DropdownMenuItem(text = { Text("Share reference clip") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = {
                                menu = false
                                val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
                                val f = File(dir, "${m.name.replace(Regex("[^A-Za-z0-9_-]"), "_")}.wav")
                                app.voices.referenceFile(m.id).copyTo(f, overwrite = true)
                                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
                            })
                            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; deleting = m.id })
                        }
                    }
                },
            )
            HorizontalDivider()
        }
        if (showBuiltins) {
            item { SectionTitle("Built-in voices (${spec.title})") }
            items(spec.voices, key = { "b:" + it.key }) { v ->
                val id = "b:" + v.key
                val have = remember(rev, b) { app.voices.hasBuiltin(b, v.key) }
                ListItem(
                    headlineContent = { Text(v.label) },
                    supportingContent = { Text(v.gender + if (have) "" else " · not downloaded") },
                    leadingContent = { if (have) StarButton(defaultVoice == id) { app.prefs.setDefaultVoice(b, id) } else Icon(Icons.Default.CloudDownload, null) },
                    trailingContent = {
                        when {
                            busyKey == id -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            have -> Row {
                                PlayButton(playing == id) { play(id) }
                                IconButton(onClick = { app.engines.forgetVoice(id); app.voices.deleteBuiltin(b, v.key) }) { Icon(Icons.Default.Delete, "Remove ${v.label}") }
                            }
                            else -> TextButton(onClick = {
                                busyKey = id
                                scope.launch {
                                    try { withContext(Dispatchers.IO) { app.voices.downloadBuiltin(b, v.key) } } catch (e: Throwable) { message = "Download failed: ${e.message}" }
                                    busyKey = null
                                }
                            }) { Text("Get") }
                        }
                    },
                )
            }
        } else {
            item {
                Text(
                    "Built-in voices are hidden. Pocket TTS can still use an internal fallback until you add a custom voice.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }

    creating?.let { mode -> CreateVoiceDialog(app, b, mode) { creating = null } }

    renaming?.let { (id, name) ->
        var text by remember { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename voice") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { app.voices.rename(id, text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { id ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${app.voices.displayName("c:$id")}?") },
            text = { Text("The reference recording and its embeddings are removed from this phone. This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        busyKey = "delete-$id"
                        message = "Deleting ${app.voices.displayName("c:$id")} after any active speech using that voice has stopped."
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    app.engines.withVoiceMaintenance("c:$id") {
                                        app.voices.deleteCustom(id)
                                    }
                                }
                                message = "Voice deleted."
                            } catch (e: Throwable) {
                                message = "Could not safely delete this voice: ${e.message}"
                            } finally {
                                busyKey = null
                            }
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}


@Composable
private fun VoiceSettingsToggle(
    title: String,
    explanation: String,
    checked: Boolean,
    accessibleName: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(explanation, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = "${accessibleName}. ${explanation}" },
        )
    }
}

@Composable
private fun PlayButton(playing: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        if (playing) Icon(Icons.Default.Stop, "Stop preview") else Icon(Icons.Default.PlayArrow, "Play preview")
    }
}

@Composable
private fun StarButton(isDefault: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (isDefault) Icon(Icons.Default.Star, "Default voice", tint = MaterialTheme.colorScheme.primary)
        else Icon(Icons.Default.StarBorder, "Make default voice")
    }
}

@Suppress("unused")
@Composable
private fun Spacer8() = androidx.compose.foundation.layout.Spacer(Modifier.fillMaxWidth().padding(4.dp))
