package dev.pockettts.android.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.audio.StreamingWavWriter
import dev.pockettts.android.data.Catalog
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SpeechRateProcessor
import dev.pockettts.core.GenerationSettings
import dev.pockettts.core.SynthesisStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class SpeakUi(
    val text: String = "",
    val temperature: Float = 0.3f,
    val lsdSteps: Long = 1L,
    val customLsdSteps: Boolean = false,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    /** -1 = automatic */
    val framesAfterEos: Int = -1,
    val fixedSeed: Boolean = false,
    val seed: Long = 42,
    val firstChunkFrames: Int = 2,
    val eosThresholdEnabled: Boolean = false,
    val eosThreshold: Float = -4f,
    val minFramesBeforeEos: Int = 6,
    val noiseClampEnabled: Boolean = false,
    val noiseClamp: Float = 3f,
    val maxTokensPerChunkEnabled: Boolean = false,
    val maxTokensPerChunk: Int = 50,
    val maxChunkFrames: Int = 16,
    val busy: Boolean = false,
    val phase: String = "",
    val stats: SynthesisStats? = null,
    val error: String? = null,
    val hasAudio: Boolean = false,
    val chunks: List<String> = emptyList(),
)

class SpeakViewModel(app: Application) : AndroidViewModel(app) {
    private val pocket = app as PocketApp
    val ui = MutableStateFlow(SpeakUi())
    private var token: PocketTtsEngine.CancelToken? = null
    private var player: PcmPlayer? = null
    private var lastAudioFile: File? = null

    fun update(f: (SpeakUi) -> SpeakUi) = ui.update(f)

    fun params(s: SpeakUi = ui.value): GenerationSettings = GenerationSettings(
        temperature = s.temperature,
        lsdSteps = s.lsdSteps.takeIf { s.customLsdSteps },
        eosThreshold = s.eosThreshold.takeIf { s.eosThresholdEnabled },
        framesAfterEos = s.framesAfterEos.takeIf { it >= 0 },
        noiseClamp = s.noiseClamp.takeIf { s.noiseClampEnabled },
        seed = if (s.fixedSeed) s.seed else null,
        minFramesBeforeEos = s.minFramesBeforeEos,
        maxTokensPerChunk = s.maxTokensPerChunk.takeIf { s.maxTokensPerChunkEnabled },
        firstChunkFrames = s.firstChunkFrames,
        maxChunkFrames = s.maxChunkFrames,
        playbackRate = s.speed,
    )

    fun speak(bundle: String, voiceId: String) {
        stop()
        lastAudioFile?.delete()
        lastAudioFile = null
        val s = ui.value
        val text = s.text.ifBlank { Catalog.sampleText(bundle) }
        val t = pocket.engines.newJob()
        token = t
        ui.update { it.copy(busy = true, phase = "Loading model…", error = null, stats = null, hasAudio = false) }
        viewModelScope.launch(Dispatchers.Default) {
            var p: PcmPlayer? = null
            var writer: StreamingWavWriter? = null
            try {
                val exportDir = File(pocket.cacheDir, "exports").apply { mkdirs() }
                val export = File.createTempFile("pocket-tts-", ".wav", exportDir)
                val wavWriter = StreamingWavWriter(export, 24000)
                writer = wavWriter
                val audioPlayer = PcmPlayer().also { player = it; p = it }
                val proc = SpeechRateProcessor(24000).apply { speed = s.speed; pitch = s.pitch }
                val stats = pocket.engines.withBundleUse(bundle, t) {
                    val eng = pocket.engines.engine(bundle)
                    ui.update { it.copy(phase = "Preparing voice…", chunks = eng.planChunks(text, params(s)).map { c -> c.text }) }
                    check(!t.isCancelled) { "Speech cancelled." }
                    ui.update { it.copy(phase = "Preparing voice and starting speech…") }
                    val synthesis = pocket.engines.synthesize(bundle, voiceId, text, params(s), t) { pcm ->
                        val processed = proc.process(pcm)
                        wavWriter.write(processed)
                        audioPlayer.write(processed)
                    }
                    val tail = proc.flush()
                    wavWriter.write(tail)
                    audioPlayer.write(tail)
                    if (!t.isCancelled && !synthesis.cancelled) {
                        lastAudioFile = wavWriter.finish()
                    }
                    synthesis
                }
                if (!t.isCancelled && !stats.cancelled) {
                    ui.update { it.copy(stats = stats, hasAudio = true, phase = "Playing…") }
                    audioPlayer.drain()
                } else {
                    ui.update { it.copy(stats = stats, hasAudio = false, phase = "Speech cancelled.") }
                }
            } catch (e: Throwable) {
                ui.update { it.copy(error = e.message ?: e.toString(), hasAudio = lastAudioFile?.isFile == true) }
            } finally {
                writer?.close()
                p?.stop()
                if (token === t) ui.update { it.copy(busy = false, phase = "") }
            }
        }
    }

    fun stop() {
        token?.cancel()
        player?.stop()
        player = null
        ui.update { it.copy(busy = false, phase = "") }
    }

    /** Returns the WAV that was written incrementally while the last utterance was generated. */
    fun shareIntent(): Intent? {
        val f = lastAudioFile?.takeIf { it.isFile } ?: return null
        val uri = FileProvider.getUriForFile(pocket, "${pocket.packageName}.files", f)
        return Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun onCleared() {
        stop()
        lastAudioFile?.delete()
        lastAudioFile = null
    }
}
