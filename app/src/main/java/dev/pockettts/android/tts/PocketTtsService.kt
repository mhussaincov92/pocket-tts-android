package dev.pockettts.android.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.Catalog
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SpeechRateProcessor
import dev.pockettts.core.Wav
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Makes the Android callback terminal exactly once. The framework requires done() after either
 * successful synthesis or an error, including failures detected before audio has started.
 */
internal class SynthesisCallbackCompletion(private val callback: SynthesisCallback) {
    private var finished = false

    fun finish() {
        if (finished) return
        finished = true
        callback.done()
    }

    fun fail(errorCode: Int) {
        if (finished) return
        try {
            callback.error(errorCode)
        } finally {
            finish()
        }
    }
}

/**
 * Captures a stop request even when it races with publishing the next synthesis token.
 * onStop() advances the generation; a request that began before that stop cancels itself
 * immediately after its token becomes visible.
 */
internal class SynthesisStopGate {
    private var generation = 0L
    private val activeTokens = LinkedHashSet<PocketTtsEngine.CancelToken>()

    @Synchronized
    fun snapshot(): Long = generation

    /**
     * Checks the request generation and records its token under the same lock used by stop().
     * A stop therefore cannot miss a token being published or let an older request publish one
     * after the stop. Tokens are service-scoped so onStop never cancels app-only Speak requests.
     */
    @Synchronized
    fun startIfCurrent(
        snapshot: Long,
        createToken: () -> PocketTtsEngine.CancelToken,
    ): PocketTtsEngine.CancelToken? {
        if (generation != snapshot) return null
        return createToken().also { activeTokens.add(it) }
    }

    @Synchronized
    fun stop() {
        generation += 1
        activeTokens.forEach(PocketTtsEngine.CancelToken::cancel)
    }

    @Synchronized
    fun finish(token: PocketTtsEngine.CancelToken) {
        activeTokens.remove(token)
    }
}

/** Thrown when Android rejects an audio packet for an output reason rather than stopping it. */
internal class SynthesisOutputException(
    message: String = "Android rejected a synthesized audio buffer.",
) : IllegalStateException(message)

/** A failure in the service-side audio conversion/filter callback, not a user stop. */
internal class SynthesisAudioProcessingException(cause: Throwable) :
    IllegalStateException("Failed to process synthesized audio.", cause)

/**
 * Runs service-side PCM processing and delivery as one guarded callback. The core engine waits
 * for its latent producer before returning; cancel first on callback failure so it does not keep
 * generating audio that the service can no longer consume.
 */
internal fun processAndDeliverSynthesisChunk(
    token: PocketTtsEngine.CancelToken,
    pcm: FloatArray,
    process: (FloatArray) -> FloatArray,
    deliver: (FloatArray) -> Unit,
) {
    try {
        deliver(process(pcm))
    } catch (failure: Throwable) {
        token.cancel()
        if (failure is SynthesisOutputException) throw failure
        throw SynthesisAudioProcessingException(failure)
    }
}

internal fun synthesisErrorCode(error: Throwable, tokenCancelled: Boolean): Int? =
    when {
        // Output failures cancel generation to release the model producer, but must still reach
        // Android as ERROR_OUTPUT rather than being mistaken for an ordinary user stop.
        error is SynthesisOutputException -> TextToSpeech.ERROR_OUTPUT
        // Processing failures also cancel the token to stop the producer, but remain errors.
        error is SynthesisAudioProcessingException -> TextToSpeech.ERROR_SYNTHESIS
        tokenCancelled -> null
        else -> TextToSpeech.ERROR_SYNTHESIS
    }

/** Delivers PCM bytes in framework-sized packets, preserving the distinction between stop and error. */
internal fun deliverSynthesisBytes(
    callback: SynthesisCallback,
    token: PocketTtsEngine.CancelToken,
    bytes: ByteArray,
    maxBufferSize: Int,
) {
    if (maxBufferSize <= 0) {
        token.cancel()
        throw SynthesisOutputException("Android supplied an invalid TTS audio buffer size.")
    }
    var offset = 0
    while (offset < bytes.size && !token.isCancelled) {
        val length = minOf(maxBufferSize, bytes.size - offset)
        when (callback.audioAvailable(bytes, offset, length)) {
            TextToSpeech.SUCCESS -> offset += length
            TextToSpeech.STOPPED -> {
                token.cancel()
                return
            }
            else -> {
                // The core engine waits for its producer thread to finish before returning from
                // synthesis. Cancel first, otherwise a broken audio sink can leave generation running.
                token.cancel()
                throw SynthesisOutputException("Android rejected a synthesized audio buffer.")
            }
        }
    }
}

/**
 * The Android text-to-speech engine. Screen readers (TalkBack, Jieshuo, Commentary...), e-book
 * readers and any app using [TextToSpeech] reach Pocket TTS through this service.
 */
class PocketTtsService : TextToSpeechService() {
    private val app get() = application as PocketApp
    private val stopGate = SynthesisStopGate()
    @Volatile private var language = arrayOf("eng", "USA", "")

    override fun onCreate() {
        super.onCreate()
        // Warm up the model for the device language so the first utterance is quick.
        val loc = Locale.getDefault()
        thread(name = "pocket-tts-warmup", isDaemon = true) {
            runCatching {
                val b = bundleFor(loc.isO3Language) ?: app.models.installed().firstOrNull()?.id ?: return@thread
                val v = app.engines.resolveVoice(b, null) ?: return@thread
                app.engines.warmVoice(b, v)
            }.onFailure { Log.w(TAG, "warm-up failed", it) }
        }
    }

    // ------------------------------------------------------------------ languages

    /** The installed model for an ISO 639-2 language code, honouring the user's choice. */
    private fun bundleFor(iso3Lang: String?): String? {
        if (iso3Lang.isNullOrEmpty()) return null
        val installed = app.models.installed().filter { safeIso3(it.locale) == iso3Lang.lowercase() }
        if (installed.isEmpty()) return null
        val lang2 = installed.first().locale.language
        app.prefs.bundleForLanguage(lang2)?.let { pref -> installed.firstOrNull { it.id == pref }?.let { return it.id } }
        return installed.minByOrNull { it.layers }!!.id
    }

    private fun safeIso3(l: Locale) = runCatching { l.isO3Language }.getOrDefault("")
    private fun safeIso3Country(l: Locale) = runCatching { l.isO3Country }.getOrDefault("")

    private fun availability(lang: String?, country: String?): Int {
        val bundle = bundleFor(lang)
        if (bundle == null) {
            val known = Catalog.bundles.any { safeIso3(it.locale) == lang?.lowercase() }
            return if (known) TextToSpeech.LANG_MISSING_DATA else TextToSpeech.LANG_NOT_SUPPORTED
        }
        val spec = Catalog.bundle(bundle)!!
        return if (!country.isNullOrEmpty() && safeIso3Country(spec.locale).equals(country, true)) TextToSpeech.LANG_COUNTRY_AVAILABLE
        else TextToSpeech.LANG_AVAILABLE
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int = availability(lang, country)

    override fun onGetLanguage(): Array<String> = language

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val r = availability(lang, country)
        if (r >= TextToSpeech.LANG_AVAILABLE) {
            language = arrayOf(lang ?: "", country ?: "", variant ?: "")
            bundleFor(lang)?.let { b -> warm(b, app.engines.resolveVoice(b, null)) }
        }
        return r
    }

    // ------------------------------------------------------------------ voices

    private fun voiceName(bundle: String, voiceId: String) = "pocket-$bundle-${voiceId.replaceFirst(':', '-')}"

    private fun parseVoiceName(name: String?): Pair<String, String>? {
        if (name == null || !name.startsWith("pocket-")) return null
        val rest = name.removePrefix("pocket-")
        val spec = Catalog.bundles.sortedByDescending { it.id.length }.firstOrNull { rest.startsWith(it.id + "-") } ?: return null
        val v = rest.removePrefix(spec.id + "-").replaceFirst('-', ':')
        return spec.id to v
    }

    private fun toVoice(spec: BundleSpec, voiceId: String) = Voice(
        voiceName(spec.id, voiceId), spec.locale, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, false,
        setOf("pocket-tts", if (voiceId.startsWith("c:")) "custom" else "builtin"),
    )

    override fun onGetVoices(): List<Voice> = app.models.installed().flatMap { spec ->
        app.voices.voicesFor(spec.id, includeBuiltins = app.prefs.showBuiltinVoices).map { toVoice(spec, it.id) }
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        val (b, v) = parseVoiceName(voiceName) ?: return TextToSpeech.ERROR
        return if (app.models.isInstalled(b) && app.voices.exists(b, v)) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int {
        val (b, v) = parseVoiceName(voiceName) ?: return TextToSpeech.ERROR
        if (!app.models.isInstalled(b) || !app.voices.exists(b, v)) return TextToSpeech.ERROR
        warm(b, v)
        return TextToSpeech.SUCCESS
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        val b = bundleFor(lang) ?: return null
        val v = app.engines.resolveVoice(b, null) ?: return null
        // With presets hidden, do not advertise the internal fallback as a selectable voice.
        if (!app.prefs.showBuiltinVoices && v.startsWith("b:")) return null
        return voiceName(b, v)
    }

    private fun warm(bundle: String, voice: String?) {
        if (voice == null) return
        thread(name = "pocket-tts-load", isDaemon = true) {
            runCatching { app.engines.warmVoice(bundle, voice) }.onFailure { Log.w(TAG, "load failed", it) }
        }
    }

    // ------------------------------------------------------------------ synthesis

    override fun onStop() {
        // Cancel all system-TTS requests, but do not cancel an unrelated app-only Speak request.
        stopGate.stop()
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        // Capture before model/voice lookup; onStop() may race with token creation below.
        val stopGeneration = stopGate.snapshot()
        val completion = SynthesisCallbackCompletion(callback)
        var token: PocketTtsEngine.CancelToken? = null
        try {
            val text = (request.charSequenceText ?: request.text ?: "").toString()
            val requested = parseVoiceName(request.voiceName)?.takeIf { app.models.isInstalled(it.first) }
            val bundle = requested?.first ?: bundleFor(request.language) ?: bundleFor(language[0])
                ?: app.models.installed().firstOrNull()?.id
            if (bundle == null) {
                completion.fail(TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }
            val voice = app.engines.resolveVoice(bundle, requested?.second)
            if (voice == null) {
                completion.fail(TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }

            val activeToken = stopGate.startIfCurrent(stopGeneration) { app.engines.newJob() }
            if (activeToken == null) {
                // Android stopped this request while we were resolving its model or voice.
                completion.finish()
                return
            }
            token = activeToken

            val startResult = callback.start(24000, AudioFormat.ENCODING_PCM_16BIT, 1)
            if (startResult != TextToSpeech.SUCCESS) {
                activeToken.cancel()
                if (startResult == TextToSpeech.ERROR) {
                    completion.fail(TextToSpeech.ERROR_OUTPUT)
                } else {
                    // STOPPED means the client no longer needs this utterance, not that synthesis failed.
                    completion.finish()
                }
                return
            }
            if (text.isBlank()) {
                completion.finish()
                return
            }

            val prefs = app.prefs
            val processor = SpeechRateProcessor(24000).apply {
                speed = (request.speechRate / 100f) * prefs.systemRateScale
                pitch = request.pitch / 100f
            }
            val params = systemSynthesisParams(prefs, text, processor.speed)
            val maxBuf = callback.maxBufferSize
            if (maxBuf <= 0) {
                activeToken.cancel()
                throw SynthesisOutputException("Android supplied an invalid TTS audio buffer size.")
            }

            fun send(pcm: FloatArray) {
                if (pcm.isEmpty() || activeToken.isCancelled) return
                deliverSynthesisBytes(callback, activeToken, Wav.toPcm16(pcm), maxBuf)
            }

            val stats = app.engines.synthesize(bundle, voice, text, params, activeToken) { pcm ->
                processAndDeliverSynthesisChunk(activeToken, pcm, processor::process, ::send)
            }
            send(processor.flush())
            // Utterance text can contain private screen content; never include it in logs.
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Synthesis completed: $stats")
            // The framework needs a terminal callback even when onStop() cancelled this request.
            completion.finish()
        } catch (t: Throwable) {
            val errorCode = synthesisErrorCode(t, token?.isCancelled == true)
            when (errorCode) {
                TextToSpeech.ERROR_OUTPUT -> Log.e(TAG, "audio output failed", t)
                TextToSpeech.ERROR_SYNTHESIS -> Log.e(TAG, "synthesis failed", t)
            }
            if (errorCode != null) completion.fail(errorCode) else completion.finish()
        } finally {
            token?.let(stopGate::finish)
        }
    }

    companion object { private const val TAG = "PocketTtsService" }
}
