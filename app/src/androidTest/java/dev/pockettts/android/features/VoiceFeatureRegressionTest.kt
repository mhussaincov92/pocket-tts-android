package dev.pockettts.android.features

import android.content.Context
import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.ReferenceAudioOptions
import dev.pockettts.android.data.ReferenceAudioProfile
import dev.pockettts.android.data.ReferenceNormalisationMode
import dev.pockettts.android.data.ReferenceAudioProcessor
import dev.pockettts.android.data.VoiceConditioningInfo
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.android.data.VoiceEncodingMemoryPolicy
import dev.pockettts.android.audio.StreamingWavWriter
import dev.pockettts.android.engine.EngineManager
import dev.pockettts.android.tts.SynthesisCallbackCompletion
import dev.pockettts.android.tts.SynthesisAudioProcessingException
import dev.pockettts.android.tts.processAndDeliverSynthesisChunk
import dev.pockettts.android.tts.SynthesisOutputException
import dev.pockettts.android.tts.SynthesisStopGate
import dev.pockettts.android.tts.synthesisErrorCode
import dev.pockettts.android.tts.deliverSynthesisBytes
import dev.pockettts.android.tts.systemSynthesisParams
import dev.pockettts.android.ui.SpeakUi
import dev.pockettts.android.ui.SpeakViewModel
import dev.pockettts.core.Audio
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.VoicePrompt
import dev.pockettts.core.Wav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

/**
 * Regression coverage for this fork's additions only:
 * - versioned .pocketvoice import/export and archive validation;
 * - cached model-specific speaker embeddings in backups;
 * - built-in voice visibility preferences and hidden-preset fallback.
 *
 * These tests deliberately do not repeat the upstream ONNX, tokenizer, synthesis or benchmark
 * suites. They use synthetic local audio and never download models or upload voice data.
 */
@RunWith(AndroidJUnit4::class)
class VoiceFeatureRegressionTest {
    private lateinit var context: Context
    private lateinit var voices: VoiceStore
    private lateinit var prefs: Prefs

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "voices").deleteRecursively()
        context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
            .edit().clear().commit()
        voices = VoiceStore(context)
        prefs = Prefs(context)
    }

    @After
    fun tearDown() {
        File(context.filesDir, "voices").deleteRecursively()
        context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.cacheDir.listFiles().orEmpty()
            .filter { it.name.startsWith("voice-import-") || it.name.startsWith("voice-feature-") }
            .forEach { it.deleteRecursively() }
    }

    @Test
    fun voiceCloneMemoryRetryPlanOffersShorterSamplesWithoutRepeatingLengths() {
        assertEquals(listOf(60, 45, 30, 20, 15, 10, 5), VoiceEncodingMemoryPolicy.retryLengths(60))
        assertEquals(listOf(30, 20, 15, 10, 5), VoiceEncodingMemoryPolicy.retryLengths(30))
        assertTrue(VoiceEncodingMemoryPolicy.isMemoryAllocationFailure(OutOfMemoryError("test")))
        assertTrue(VoiceEncodingMemoryPolicy.isMemoryAllocationFailure(IllegalStateException("std::bad_alloc")))
        assertFalse(VoiceEncodingMemoryPolicy.isMemoryAllocationFailure(IllegalStateException("unsupported audio format")))
    }

    @Test
    fun conditioningPreferencesAllowSixtySecondReferences() {
        prefs.setConditioningMaxSeconds("fixture", 60.0)
        assertEquals(60.0, prefs.conditioningMaxSeconds("fixture"), 0.001)
        assertEquals(750, prefs.conditioningMaxFrames("fixture", 12.5))
        assertEquals(60.0, ReferenceAudioOptions(maxReferenceSeconds = 60.0).maxReferenceSeconds, 0.001)
    }

    @Test
    fun voiceBackupPreservesSixtySecondSourceAndReferenceRecordings() {
        val audio = syntheticAudio(60.0)
        val id = voices.createCustom(
            name = "Long reference fixture",
            origin = VoiceOrigin.RECORDED,
            note = "Sixty-second source test",
            reference = audio,
            consent = true,
            originalRecording = audio,
        )
        val importedId = voices.importCustom(ByteArrayInputStream(export(id)))
        assertEquals(60.0, voices.referenceAudio(importedId).durationSec, 0.01)
        assertEquals(60.0, voices.originalRecordingAudio(importedId)!!.durationSec, 0.01)
    }

    @Test
    fun exportImportRoundTripPreservesVoiceAndCreatesFreshId() {
        val sourceId = createVoice(name = "Majestic Sample", note = "Created for the test", durationSec = 1.25)
        val archive = export(sourceId)

        val importedId = voices.importCustom(ByteArrayInputStream(archive))

        assertFalse("Import must never reuse the source voice ID", sourceId == importedId)
        val imported = voices.customMeta(importedId)
        assertNotNull(imported)
        assertEquals("Majestic Sample", imported!!.name)
        assertEquals("Created for the test", imported.note)
        assertEquals(VoiceOrigin.IMPORTED, imported.origin)
        assertTrue(imported.consent)
        assertEquals(1.25, voices.referenceAudio(importedId).durationSec, 0.001)
        assertEquals(2, voices.customMetas().size)
    }

    @Test
    fun legacyBlendAndRemixVoiceOriginsRemainImportableFromBackups() {
        listOf(VoiceOrigin.REMIX, VoiceOrigin.BLEND).forEach { origin ->
            val sourceId = voices.createCustom(
                name = "Legacy ${origin.name.lowercase()} voice",
                origin = origin,
                note = "Previously saved voice",
                reference = syntheticAudio(1.0),
                consent = true,
            )
            val importedId = voices.importCustom(ByteArrayInputStream(export(sourceId)))
            assertEquals(origin, voices.customMeta(importedId)!!.origin)
            assertTrue(voices.referenceFile(importedId).isFile)
        }
    }

    @Test
    fun exportedArchiveMarksWhenOriginalRecordingIsUnavailable() {
        val id = createVoice()
        val archive = export(id)
        val entries = archiveEntries(archive)

        assertTrue(entries.contains("manifest.json"))
        assertTrue(entries.contains("reference.wav"))
        assertEquals(2, entries.size)
        val manifest = String(entries.getValue("manifest.json"), Charsets.UTF_8)
        assertTrue(manifest.contains("\"format\": \"pocket-tts-voice\""))
        assertTrue(manifest.contains("\"version\": 3"))
        assertFalse(manifest.contains("\"hasOriginalRecording\": true"))
        assertTrue(String(entries.getValue("reference.wav"), Charsets.US_ASCII).startsWith("RIFF"))
    }

    @Test
    fun newVoiceKeepsOriginalDecodedRecordingSeparateAndRestoresItFromBackup() {
        val original = Audio(FloatArray(24_000) { if (it < 12_000) 0.12f else 0.24f }, 24_000)
        val processed = Audio(FloatArray(12_000) { 0.45f }, 24_000)
        val id = voices.createCustom(
            name = "Source preservation fixture",
            origin = VoiceOrigin.RECORDED,
            note = "Separate source and prepared reference",
            reference = processed,
            consent = true,
            originalRecording = original,
        )

        val restoredSource = voices.originalRecordingAudio(id)
        assertNotNull(restoredSource)
        assertEquals(1.0, restoredSource!!.durationSec, 0.001)
        assertEquals(0.12f, restoredSource.samples[0], 0.0001f)
        assertEquals(0.45f, voices.referenceAudio(id).samples[0], 0.0001f)

        val archive = export(id)
        val entries = archiveEntries(archive)
        assertTrue(entries.contains("original.wav"))
        val manifest = String(entries.getValue("manifest.json"), Charsets.UTF_8)
        assertTrue(manifest.contains("\"version\": 3"))
        assertTrue(manifest.contains("\"hasOriginalRecording\": true"))

        val importedId = voices.importCustom(ByteArrayInputStream(archive))
        val importedSource = voices.originalRecordingAudio(importedId)
        assertNotNull(importedSource)
        assertEquals(1.0, importedSource!!.durationSec, 0.001)
        assertEquals(0.12f, importedSource.samples[0], 0.0001f)
        assertEquals(0.45f, voices.referenceAudio(importedId).samples[0], 0.0001f)
    }

    @Test
    fun versionThreeBackupPreservesVerifiedEmbeddingMetadata() {
        val bundle = Catalog.bundles.first { it.canClone }.id
        val embedding = VoicePrompt.Embedding(
            3, 4, floatArrayOf(
                0.1f, 0.2f, 0.3f, 0.4f,
                0.5f, 0.6f, 0.7f, 0.8f,
                0.9f, 1.0f, 1.1f, 1.2f,
            ),
        )
        val info = VoiceConditioningInfo(
            bundle = bundle,
            inputDurationSeconds = 1.5,
            embeddingFrames = 3,
            frameRate = 12.5,
            conditioningLimitFrames = 200,
            encoderFingerprint = "fixture-encoder-fingerprint",
        )
        val sourceId = voices.createCustom(
            name = "Cache metadata fixture",
            origin = VoiceOrigin.RECORDED,
            note = "Verified model cache metadata",
            reference = syntheticAudio(1.5),
            consent = true,
            bundle = bundle,
            embedding = embedding,
            conditioningInfo = info,
        )

        val entries = archiveEntries(export(sourceId))
        assertTrue(entries.contains("embeddings/$bundle.safetensors"))
        assertTrue(entries.contains("embeddings/$bundle.json"))

        val importedId = voices.importCustom(ByteArrayInputStream(export(sourceId)))
        val importedInfo = voices.embeddingInfo(importedId, bundle)
        assertNotNull(importedInfo)
        assertEquals("fixture-encoder-fingerprint", importedInfo!!.encoderFingerprint)
        assertEquals(3, importedInfo.embeddingFrames)
        assertTrue(voices.cachedEmbeddingBundles(importedId).contains(bundle))
    }

    @Test
    fun versionOneBackupRemainsImportableWithoutInventingAnOriginalRecording() {
        val id = voices.importCustom(ByteArrayInputStream(zip(
            "manifest.json" to manifest(version = 1),
            "reference.wav" to wavBytes(),
        )))

        assertNotNull(voices.customMeta(id))
        assertTrue(voices.referenceFile(id).isFile)
        assertEquals(null, voices.originalRecordingAudio(id))
    }

    @Test
    fun embeddingCacheIsExportedAndRestoredForItsModelOnly() {
        val bundle = Catalog.bundles.first { it.canClone }.id
        val expected = VoicePrompt.Embedding(3, 4, floatArrayOf(
            0.1f, 0.2f, 0.3f, 0.4f,
            0.5f, 0.6f, 0.7f, 0.8f,
            0.9f, 1.0f, 1.1f, 1.2f,
        ))
        val sourceId = createVoice(bundle = bundle, embedding = expected)
        val entries = archiveEntries(export(sourceId))
        assertTrue(entries.contains("embeddings/$bundle.safetensors"))

        val importedId = voices.importCustom(ByteArrayInputStream(export(sourceId)))
        val restoredFile = File(context.filesDir, "voices/custom/$importedId/emb_$bundle.safetensors")
        assertTrue(restoredFile.isFile)
        val restored = VoicePrompt.Embedding.load(restoredFile)
        assertEquals(expected.frames, restored.frames)
        assertEquals(expected.dim, restored.dim)
        assertTrue(expected.data.contentEquals(restored.data))
    }

    @Test
    fun importedNameAndNoteAreBounded() {
        val id = voices.importCustom(ByteArrayInputStream(zip(
            "manifest.json" to manifest(name = "N".repeat(90), note = "n".repeat(600)),
            "reference.wav" to wavBytes(),
        )))
        val meta = voices.customMeta(id)!!
        assertEquals(64, meta.name.length)
        assertEquals(500, meta.note.length)
    }

    @Test
    fun exportRejectsVoiceWhoseSourceRecordingIsMissing() {
        val id = createVoice()
        voices.referenceFile(id).delete()
        val error = runCatching { export(id) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("reference recording"))
    }

    @Test
    fun exportSkipsUnrecognisedFilesFromVoiceFolder() {
        val id = createVoice()
        val folder = File(context.filesDir, "voices/custom/$id")
        File(folder, "unexpected.txt").writeText("not part of a voice backup")
        File(folder, "emb_not-a-supported-model.safetensors").writeBytes(byteArrayOf(1, 2, 3))
        val entries = archiveEntries(export(id))
        assertFalse(entries.contains("unexpected.txt"))
        assertFalse(entries.keys.any { it.contains("not-a-supported-model") })
    }

    @Test
    fun migratesPreviouslyStoredIntSamplerStepsToLong() {
        context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
            .edit().putInt("sys_lsd_steps", 256).commit()

        val migrated = Prefs(context)

        assertEquals(256L, migrated.systemLsdSteps)
        assertEquals(256L, context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
            .getLong("sys_lsd_steps", -1L))
    }

    @Test
    fun systemLsdOverrideDefaultsOffAndPersistsMaximumPositiveInteger() {
        assertFalse(prefs.systemLsdStepsEnabled)
        assertEquals(1L, prefs.systemLsdSteps)

        prefs.systemLsdStepsEnabled = true
        prefs.systemLsdSteps = Long.MAX_VALUE

        val reloaded = Prefs(context)
        assertTrue(reloaded.systemLsdStepsEnabled)
        assertEquals(Long.MAX_VALUE, reloaded.systemLsdSteps)
    }

    @Test(expected = IllegalArgumentException::class)
    fun systemLsdPreferenceRejectsZero() {
        prefs.systemLsdSteps = 0
    }

    @Test(expected = IllegalArgumentException::class)
    fun systemLsdPreferenceRejectsNegativeValues() {
        prefs.systemLsdSteps = -1
    }

    @Test
    fun systemTtsModelLookupFailureStillFinishesTheAndroidSynthesisCallback() {
        val callback = RecordingTtsCallback()
        val completion = SynthesisCallbackCompletion(callback)
        val lookupFailure = IllegalStateException("Model metadata could not be read")
        val errorCode = synthesisErrorCode(lookupFailure, tokenCancelled = false)

        assertEquals(TextToSpeech.ERROR_SYNTHESIS, errorCode)
        completion.fail(errorCode!!)

        assertEquals(
            listOf("error:${TextToSpeech.ERROR_SYNTHESIS}", "done"),
            callback.events,
        )
    }

    @Test
    fun systemTtsErrorAlwaysFinishesTheAndroidSynthesisCallback() {
        val callback = RecordingTtsCallback()
        val completion = SynthesisCallbackCompletion(callback)

        completion.fail(TextToSpeech.ERROR_NOT_INSTALLED_YET)
        completion.finish()

        assertEquals(
            listOf("error:${TextToSpeech.ERROR_NOT_INSTALLED_YET}", "done"),
            callback.events,
        )
    }

    @Test
    fun systemTtsCompletionIsReportedOnlyOnce() {
        val callback = RecordingTtsCallback()
        val completion = SynthesisCallbackCompletion(callback)

        completion.finish()
        completion.finish()

        assertEquals(listOf("done"), callback.events)
    }

    @Test
    fun systemTtsStopOnlyCancelsServiceOwnedTokens() {
        val gate = SynthesisStopGate()
        val serviceToken = gate.startIfCurrent(gate.snapshot()) { PocketTtsEngine.CancelToken() }!!
        val appSpeakToken = PocketTtsEngine.CancelToken()

        gate.stop()

        assertTrue(serviceToken.isCancelled)
        assertFalse("Stopping Android TTS must not cancel the app-only Speak request", appSpeakToken.isCancelled)
    }

    @Test
    fun finishedSystemTtsTokensAreNotCancelledByLaterStops() {
        val gate = SynthesisStopGate()
        val token = gate.startIfCurrent(gate.snapshot()) { PocketTtsEngine.CancelToken() }!!

        gate.finish(token)
        gate.stop()

        assertFalse(token.isCancelled)
    }

    @Test
    fun systemTtsAudioDeliverySplitsPacketsToFrameworkBufferLimit() {
        val callback = RecordingTtsCallback()
        val token = PocketTtsEngine.CancelToken()

        deliverSynthesisBytes(callback, token, ByteArray(10), maxBufferSize = 4)

        assertEquals(listOf("audio:4", "audio:4", "audio:2"), callback.events)
        assertFalse(token.isCancelled)
    }

    @Test
    fun systemTtsAudioDeliveryTreatsFrameworkStopAsCancellation() {
        val callback = RecordingTtsCallback(audioResult = TextToSpeech.STOPPED)
        val token = PocketTtsEngine.CancelToken()

        deliverSynthesisBytes(callback, token, ByteArray(10), maxBufferSize = 4)

        assertEquals(listOf("audio:4"), callback.events)
        assertTrue(token.isCancelled)
    }

    @Test
    fun systemTtsAudioDeliveryReportsOutputErrorsWithoutCallingThemStops() {
        val callback = RecordingTtsCallback(audioResult = TextToSpeech.ERROR)
        val token = PocketTtsEngine.CancelToken()

        val failure = runCatching {
            deliverSynthesisBytes(callback, token, ByteArray(10), maxBufferSize = 4)
        }.exceptionOrNull()

        assertTrue(failure is SynthesisOutputException)
        assertTrue("An output failure must stop the model producer", token.isCancelled)
        assertEquals(listOf("audio:4"), callback.events)
        assertEquals(TextToSpeech.ERROR_OUTPUT, synthesisErrorCode(failure!!, token.isCancelled))
    }

    @Test
    fun systemTtsInvalidOutputBufferLimitCancelsGeneration() {
        val callback = RecordingTtsCallback()
        val token = PocketTtsEngine.CancelToken()
        val failure = runCatching {
            deliverSynthesisBytes(callback, token, byteArrayOf(1), maxBufferSize = 0)
        }.exceptionOrNull()

        assertTrue(failure is SynthesisOutputException)
        assertTrue(token.isCancelled)
        assertEquals(TextToSpeech.ERROR_OUTPUT, synthesisErrorCode(failure!!, token.isCancelled))
    }

    @Test
    fun systemTtsProcessingFailureCancelsProducerAndRemainsSynthesisError() {
        val token = PocketTtsEngine.CancelToken()
        var delivered = false
        val failure = runCatching {
            processAndDeliverSynthesisChunk(
                token = token,
                pcm = floatArrayOf(0.1f, 0.2f),
                process = { throw IllegalStateException("pitch processing failed") },
                deliver = { delivered = true },
            )
        }.exceptionOrNull()

        assertTrue(failure is SynthesisAudioProcessingException)
        assertTrue("A failed processing callback must stop model generation", token.isCancelled)
        assertFalse("Audio must not be delivered after processing fails", delivered)
        assertEquals(TextToSpeech.ERROR_SYNTHESIS, synthesisErrorCode(failure!!, token.isCancelled))
    }

    @Test
    fun systemTtsProcessingWrapperPreservesOutputFailureClassification() {
        val token = PocketTtsEngine.CancelToken()
        val failure = runCatching {
            processAndDeliverSynthesisChunk(
                token = token,
                pcm = floatArrayOf(0.1f),
                process = { it },
                deliver = { throw SynthesisOutputException() },
            )
        }.exceptionOrNull()

        assertTrue(failure is SynthesisOutputException)
        assertTrue(token.isCancelled)
        assertEquals(TextToSpeech.ERROR_OUTPUT, synthesisErrorCode(failure!!, token.isCancelled))
    }

    @Test
    fun ordinaryCancellationDoesNotBecomeAnOutputError() {
        assertNull(synthesisErrorCode(IllegalStateException("Cancelled"), tokenCancelled = true))
    }

    @Test
    fun concurrentEngineJobsLeaveOnlyTheMostRecentJobActive() {
        val manager = engineManager()
        val workerCount = 24
        val ready = CountDownLatch(workerCount)
        val start = CountDownLatch(1)
        val jobs = Collections.synchronizedList(mutableListOf<PocketTtsEngine.CancelToken>())
        val executor = Executors.newFixedThreadPool(workerCount)
        try {
            val futures = (0 until workerCount).map {
                executor.submit {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS)) { "Timed out waiting to start concurrent jobs." }
                    jobs.add(manager.newJob())
                }
            }
            assertTrue("All job workers should be ready", ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }

            assertEquals(1, jobs.count { !it.isCancelled })
            manager.cancelCurrent()
            assertTrue(jobs.all { it.isCancelled })
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun systemTtsStopBetweenLookupAndTokenCreationPreventsStartingAJob() {
        val gate = SynthesisStopGate()
        val requestGeneration = gate.snapshot()
        val created = AtomicInteger()

        gate.stop()
        val token = gate.startIfCurrent(requestGeneration) {
            created.incrementAndGet()
            PocketTtsEngine.CancelToken()
        }

        assertNull(token)
        assertEquals(0, created.get())
    }

    @Test
    fun systemTtsStopCannotMissATokenBeingPublished() {
        val gate = SynthesisStopGate()
        val requestGeneration = gate.snapshot()
        val entered = CountDownLatch(1)
        val finishCreate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val starting = executor.submit<PocketTtsEngine.CancelToken?> {
                gate.startIfCurrent(requestGeneration) {
                    PocketTtsEngine.CancelToken().also {
                        entered.countDown()
                        check(finishCreate.await(5, TimeUnit.SECONDS))
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val stopping = executor.submit {
                gate.stop()
            }
            finishCreate.countDown()
            val token = starting.get(5, TimeUnit.SECONDS)
            stopping.get(5, TimeUnit.SECONDS)

            assertNotNull(token)
            assertTrue(token!!.isCancelled)
        } finally {
            finishCreate.countDown()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun systemSpeechParameterMappingUsesModelDefaultUntilOverrideIsEnabled() {
        prefs.systemTemperature = 0.65f
        prefs.systemLsdSteps = Long.MAX_VALUE
        val defaults = systemSynthesisParams(prefs, "same text", 1.25f)

        assertNull(defaults.lsdSteps)
        assertEquals(0.65f, defaults.temperature, 0f)
        assertEquals(1.25f, defaults.playbackRate, 0f)
        assertEquals("same text".hashCode().toLong(), defaults.seed)

        prefs.systemLsdStepsEnabled = true
        prefs.systemDeterministic = false
        prefs.systemEosThresholdEnabled = true
        prefs.systemEosThreshold = -5.5f
        prefs.systemFramesAfterEosEnabled = true
        prefs.systemFramesAfterEos = 4
        prefs.systemMinFramesBeforeEosEnabled = true
        prefs.systemMinFramesBeforeEos = 9
        prefs.systemNoiseClampEnabled = true
        prefs.systemNoiseClamp = 2.25f
        prefs.systemMaxTokensPerChunkEnabled = true
        prefs.systemMaxTokensPerChunk = 32
        prefs.systemFirstChunkFrames = 3
        prefs.systemMaxChunkFrames = 24
        val overridden = systemSynthesisParams(prefs, "same text", 1.25f)

        assertEquals(Long.MAX_VALUE, overridden.lsdSteps)
        assertNull(overridden.seed)
        assertEquals(-5.5f, overridden.eosThreshold!!, 0f)
        assertEquals(4, overridden.framesAfterEos)
        assertEquals(9, overridden.minFramesBeforeEos)
        assertEquals(2.25f, overridden.noiseClamp!!, 0f)
        assertEquals(32, overridden.maxTokensPerChunk)
        assertEquals(3, overridden.firstChunkFrames)
        assertEquals(24, overridden.maxChunkFrames)
    }

    @Test
    fun speakViewModelPassesModelDefaultOrMaximumCustomLsdSteps() {
        val viewModel = SpeakViewModel(context.applicationContext as android.app.Application)

        val modelDefault = viewModel.params(
            SpeakUi(lsdSteps = Long.MAX_VALUE, customLsdSteps = false),
        )
        val maximumOverride = viewModel.params(
            SpeakUi(lsdSteps = Long.MAX_VALUE, customLsdSteps = true),
        )
        val fullyConfigured = viewModel.params(
            SpeakUi(
                eosThresholdEnabled = true,
                eosThreshold = -6.0f,
                minFramesBeforeEos = 10,
                noiseClampEnabled = true,
                noiseClamp = 1.5f,
                maxTokensPerChunkEnabled = true,
                maxTokensPerChunk = 24,
                firstChunkFrames = 3,
                maxChunkFrames = 20,
            ),
        )

        assertNull(modelDefault.lsdSteps)
        assertEquals(Long.MAX_VALUE, maximumOverride.lsdSteps)
        assertEquals(-6.0f, fullyConfigured.eosThreshold!!, 0f)
        assertEquals(10, fullyConfigured.minFramesBeforeEos)
        assertEquals(1.5f, fullyConfigured.noiseClamp!!, 0f)
        assertEquals(24, fullyConfigured.maxTokensPerChunk)
        assertEquals(3, fullyConfigured.firstChunkFrames)
        assertEquals(20, fullyConfigured.maxChunkFrames)
    }

    @Test
    fun presetVisibilityDefaultsToShownAndPersistsWhenHidden() {
        assertTrue(prefs.showBuiltinVoices)
        val before = prefs.changes.value
        prefs.showBuiltinVoices = false
        assertFalse(prefs.showBuiltinVoices)
        assertEquals(before + 1, prefs.changes.value)
        assertFalse(Prefs(context).showBuiltinVoices)
    }

    @Test
    fun hidingBuiltinsLeavesCustomVoicesVisibleInVoiceStore() {
        val spec = Catalog.bundles.first { it.canClone }
        val key = spec.voices.first().key
        val builtin = voices.builtinFile(spec.id, key)
        builtin.parentFile!!.mkdirs()
        builtin.writeBytes(byteArrayOf(1, 2, 3))
        val customId = createVoice()

        assertTrue(voices.voicesFor(spec.id, includeBuiltins = true).any { it.builtin })
        val hidden = voices.voicesFor(spec.id, includeBuiltins = false)
        assertFalse(hidden.any { it.builtin })
        assertTrue(hidden.any { it.id == "c:$customId" && !it.builtin })
    }

    @Test
    fun hiddenPresetRemainsAnInternalFallbackWhenNoCustomVoiceExists() {
        val spec = Catalog.bundles.first { it.canClone }
        val defaultKey = Catalog.defaultVoiceFor(spec.id)
        val defaultFile = voices.builtinFile(spec.id, defaultKey)
        defaultFile.parentFile!!.mkdirs()
        defaultFile.writeBytes(byteArrayOf(1, 2, 3))
        prefs.showBuiltinVoices = false

        val manager = engineManager()
        assertEquals("b:$defaultKey", manager.resolveVoice(spec.id, null))
        assertTrue(voices.voicesFor(spec.id, includeBuiltins = false).isEmpty())
    }

    @Test
    fun hiddenPresetPrefersAnAvailableCustomVoiceOverInternalFallback() {
        val spec = Catalog.bundles.first { it.canClone }
        val defaultKey = Catalog.defaultVoiceFor(spec.id)
        val defaultFile = voices.builtinFile(spec.id, defaultKey)
        defaultFile.parentFile!!.mkdirs()
        defaultFile.writeBytes(byteArrayOf(1, 2, 3))
        val customId = createVoice()
        prefs.showBuiltinVoices = false

        assertEquals("c:$customId", engineManager().resolveVoice(spec.id, null))
    }

    @Test
    fun savedCustomVoiceRemainsStoredEvenWhenSelectedModelCannotClone() {
        val id = createVoice()
        val unsupported = Catalog.bundles.first { !it.canClone }

        assertNotNull(voices.customMeta(id))
        assertTrue(voices.customMetas().any { it.id == id })
        assertTrue(voices.voicesFor(unsupported.id, includeBuiltins = false).isEmpty())
    }

    @Test
    fun importRejectsMissingManifest() {
        assertImportRejected(zip("reference.wav" to wavBytes()))
    }

    @Test
    fun importRejectsMissingReferenceRecording() {
        assertImportRejected(zip("manifest.json" to manifest()))
    }

    @Test
    fun importRejectsUnknownBackupFormat() {
        assertImportRejected(
            zip("manifest.json" to manifest(format = "other-app"), "reference.wav" to wavBytes()),
            "version is not supported",
        )
    }

    @Test
    fun importRejectsUnsupportedBackupVersion() {
        assertImportRejected(
            zip("manifest.json" to manifest(version = 99), "reference.wav" to wavBytes()),
            "version is not supported",
        )
    }

    @Test
    fun importRejectsPathTraversalBeforeWritingFiles() {
        assertImportRejected(zip(
            "manifest.json" to manifest(),
            "reference.wav" to wavBytes(),
            "../escaped.txt" to "must not escape staging".toByteArray(),
        ))
        assertFalse(File(context.cacheDir, "escaped.txt").exists())
    }

    @Test
    fun importRejectsUnexpectedFilesAndManifestEntryMismatches() {
        assertImportRejected(zip(
            "manifest.json" to manifest(),
            "reference.wav" to wavBytes(),
            "unexpected.txt" to byteArrayOf(1),
        ), "unsupported file")
        assertImportRejected(zip(
            "manifest.json" to manifest(),
            "reference.wav" to wavBytes(),
            "embeddings/extra.safetensors" to byteArrayOf(1),
        ), "do not match its manifest")
    }

    @Test
    fun importRejectsUnknownEmbeddingBundle() {
        val unknown = "not-a-real-model"
        val embedding = embeddingBytes()
        assertImportRejected(zip(
            "manifest.json" to manifest(bundles = listOf(unknown)),
            "reference.wav" to wavBytes(),
            "embeddings/$unknown.safetensors" to embedding,
        ), "unsupported model")
    }

    @Test
    fun importRejectsMalformedSafetensorsEmbedding() {
        val bundle = Catalog.bundles.first { it.canClone }.id
        assertImportRejected(zip(
            "manifest.json" to manifest(bundles = listOf(bundle)),
            "reference.wav" to wavBytes(),
            "embeddings/$bundle.safetensors" to "not a safetensors file".toByteArray(),
        ))
    }

    @Test
    fun importRejectsReferenceShorterThanHalfASecond() {
        assertImportRejected(zip(
            "manifest.json" to manifest(),
            "reference.wav" to wavBytes(durationSec = 0.49),
        ), "unsupported length")
    }

    @Test
    fun importRejectsInvalidWaveData() {
        assertImportRejected(zip(
            "manifest.json" to manifest(),
            "reference.wav" to byteArrayOf(1, 2, 3, 4),
        ))
    }

    @Test
    fun importRejectsManifestLargerThan256KiB() {
        assertImportRejected(zip(
            "manifest.json" to manifest(note = "n".repeat(256 * 1024)),
            "reference.wav" to wavBytes(),
        ), "manifest is too large")
    }

    @Test
    fun importRejectsMoreThan128ArchiveEntries() {
        val entries = mutableListOf(
            "manifest.json" to manifest(),
            "reference.wav" to wavBytes(),
        )
        // Directories are ZIP entries too, and the importer counts them towards its 128-entry cap.
        repeat(127) { entries += "directory-$it/" to byteArrayOf() }
        assertImportRejected(zip(*entries.toTypedArray()), "too many files")
    }


    @Test
    fun importRejectsSingleExpandedEntryOver32MiB() {
        val oversized = ByteArray(32 * 1024 * 1024 + 1)
        assertImportRejected(zip(
            "manifest.json" to manifest(),
            "reference.wav" to oversized,
        ), "too large to import safely")
    }

    @Test
    fun importRejectsTotalExpandedArchiveOver64MiB() {
        val models = Catalog.bundles.filter { it.canClone }.take(2).map { it.id }
        assertEquals("The catalogue must supply two clone-capable models for this fixture", 2, models.size)
        val largeEntry = ByteArray(22 * 1024 * 1024)
        assertImportRejected(zip(
            "manifest.json" to manifest(bundles = models),
            "reference.wav" to largeEntry,
            "embeddings/${models[0]}.safetensors" to largeEntry,
            "embeddings/${models[1]}.safetensors" to largeEntry,
        ), "too large to import safely")
    }

    @Test
    fun failedImportDoesNotOverwriteOrRemoveAnExistingVoice() {
        val existing = createVoice(name = "Keep me")
        assertImportRejected(
            zip("manifest.json" to manifest(version = 99), "reference.wav" to wavBytes()),
            "version is not supported",
        )
        assertEquals("Keep me", voices.customMeta(existing)!!.name)
        assertEquals(1, voices.customMetas().size)
    }

    @Test
    fun referenceProcessorTrimsOnlyLongEdgeSilenceAndKeepsSourceUntouched() {
        val sampleRate = 24_000
        val sourceSamples = FloatArray(sampleRate * 4) { index ->
            if (index < sampleRate || index >= sampleRate * 3) 0f
            else (0.1 * sin(2.0 * PI * 440.0 * (index - sampleRate) / sampleRate)).toFloat()
        }
        val source = Audio(sourceSamples, sampleRate)
        val before = source.samples.copyOf()
        val result = ReferenceAudioProcessor.process(
            source,
            ReferenceAudioOptions(
                trimSilence = true,
                silenceThresholdDb = -40f,
                minimumSilenceMs = 200,
                retainedPaddingMs = 100,
                normalise = false,
            ),
        )

        assertEquals(4.0, result.sourceDurationSeconds, 0.001)
        assertEquals(2.2, result.retainedDurationSeconds, 0.03)
        assertEquals(24_000, result.audio.sampleRate)
        assertTrue(before.contentEquals(source.samples))
        assertEquals(0f, source.samples.first(), 0f)
    }

    @Test
    fun referenceProcessorHonoursNormalisationModeAndMaximumDuration() {
        val source = syntheticAudio(3.0)
        val peak = ReferenceAudioProcessor.process(
            source,
            ReferenceAudioOptions(
                trimSilence = false,
                maxReferenceSeconds = 1.5,
                normalise = true,
                normalisationMode = ReferenceNormalisationMode.PEAK,
            ),
        )
        assertEquals(1.5, peak.retainedDurationSeconds, 0.001)
        assertEquals(0.9f, peak.audio.samples.maxOf { kotlin.math.abs(it) }, 0.0001f)

        val average = ReferenceAudioProcessor.process(
            source,
            ReferenceAudioOptions(
                trimSilence = false,
                maxReferenceSeconds = 3.0,
                normalise = true,
                normalisationMode = ReferenceNormalisationMode.AVERAGE,
            ),
        )
        val rms = kotlin.math.sqrt(average.audio.samples.map { it.toDouble() * it.toDouble() }.average())
        assertTrue("Average normalisation should move RMS towards its target.", kotlin.math.abs(rms - 0.12) < 0.02)
    }

    @Test
    fun referenceProfilesAreStartingPointsAndCustomValuesRemainEditable() {
        val defaults = ReferenceAudioOptions()
        val original = defaults.withProfile(ReferenceAudioProfile.ORIGINAL)
        assertFalse(original.trimSilence)
        assertFalse(original.normalise)
        assertFalse(original.noiseReductionEnabled)
        assertFalse(original.enhancementEnabled)

        val enhanced = defaults.withProfile(ReferenceAudioProfile.ENHANCED)
        assertTrue(enhanced.trimSilence)
        assertTrue(enhanced.normalise)
        assertTrue(enhanced.noiseReductionEnabled)
        assertTrue(enhanced.enhancementEnabled)

        val custom = enhanced.copy(profile = ReferenceAudioProfile.CUSTOM, trimSilence = false, noiseReductionStrength = 0.2f)
        assertEquals(ReferenceAudioProfile.CUSTOM, custom.profile)
        assertFalse(custom.trimSilence)
        assertEquals(0.2f, custom.noiseReductionStrength, 0f)
    }

    @Test
    fun twentySecondReferenceCanBePreparedAndConditioningLimitUsesActualModelFrameRate() {
        val source = Audio(FloatArray(24_000 * 22) { 0.1f }, 24_000)
        val options = ReferenceAudioOptions(
            maxReferenceSeconds = 20.0,
            trimSilence = false,
            normalise = false,
        )
        val prepared = ReferenceAudioProcessor.process(source, options)
        assertEquals(20.0, prepared.retainedDurationSeconds, 0.001)
        prefs.setConditioningMaxSeconds("en-twenty", 20.0)
        assertEquals(250, prefs.conditioningMaxFrames("en-twenty", 12.5))
        assertEquals(20.0, prefs.conditioningMaxSeconds("en-twenty"), 0.001)
    }

    @Test
    fun streamingWavWriterBuildsTwentySecondsWithoutCollectingPacketsInOneAudioArray() {
        val file = File(context.cacheDir, "voice-feature-streaming-${System.nanoTime()}.wav")
        try {
            val oneSecond = FloatArray(24_000) { 0.1f }
            StreamingWavWriter(file, 24_000).use { writer ->
                repeat(20) { writer.write(oneSecond) }
                writer.finish()
            }
            val decoded = Wav.read(file)
            assertEquals(20.0, decoded.durationSec, 0.001)
            assertEquals(0.1, decoded.samples.first().toDouble(), 0.001)
        } finally {
            file.delete()
        }
    }

    @Test
    fun conditioningAndReferenceOptionsPersistPerModel() {
        val options = ReferenceAudioOptions().copy(
            trimSilence = false,
            normalise = false,
            noiseReductionEnabled = true,
            noiseReductionStrength = 0.35f,
        )
        prefs.setReferenceProcessingOptions(options)
        prefs.setConditioningMaxSeconds("en-test", 12.0)
        prefs.setConditioningCacheEnabled("en-test", false)

        val reloaded = Prefs(context)
        assertEquals(options, reloaded.referenceProcessingOptions())
        assertEquals(12.0, reloaded.conditioningMaxSeconds("en-test"), 0.001)
        assertEquals(150, reloaded.conditioningMaxFrames("en-test", 12.5))
        reloaded.setConditioningMaxSeconds("en-fractional", 16.1)
        assertEquals(202, reloaded.conditioningMaxFrames("en-fractional", 12.5))
        assertFalse(reloaded.conditioningCacheEnabled("en-test"))
    }

    @Test
    fun conditioningCacheClearRemovesCustomAndBuiltinTensorsWithoutDeletingMetadataWhenRequested() {
        val bundle = Catalog.bundles.first { it.canClone }.id
        val voiceId = createVoice()
        val customDirectory = File(context.filesDir, "voices/custom/$voiceId")
        val customTensor = File(customDirectory, "emb_$bundle.safetensors").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val customMetadata = File(customDirectory, "emb_$bundle.json").apply { writeText("metadata") }
        val builtinDirectory = File(context.filesDir, "voices/builtin/$bundle").apply { mkdirs() }
        val builtinTensor = File(builtinDirectory, "fixture.emb.safetensors").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val builtinMetadata = File(builtinDirectory, "fixture.emb.json").apply { writeText("metadata") }

        voices.clearEmbeddingCache(bundle, preserveMetadata = true)

        assertFalse(customTensor.exists())
        assertFalse(builtinTensor.exists())
        assertTrue(customMetadata.exists())
        assertTrue(builtinMetadata.exists())

        // A setting change such as a new conditioning limit invalidates both tensor and sidecar.
        customTensor.writeBytes(byteArrayOf(1))
        builtinTensor.writeBytes(byteArrayOf(2))
        voices.clearEmbeddingCache(bundle)

        assertFalse(customMetadata.exists())
        assertFalse(builtinMetadata.exists())
    }

    @Test
    fun reprocessingUsesPreservedSourceAndInvalidatesSavedModelEmbedding() {
        val bundle = Catalog.bundles.first { it.canClone }.id
        val original = syntheticAudio(2.0)
        val reference = syntheticAudio(2.0)
        val fakeEmbedding = VoicePrompt.Embedding(4, 4, FloatArray(16) { it / 100f })
        val id = voices.createCustom(
            name = "Reprocess fixture",
            origin = VoiceOrigin.IMPORTED,
            note = "Original must survive",
            reference = reference,
            consent = true,
            bundle = bundle,
            embedding = fakeEmbedding,
            originalRecording = original,
            processingOptions = ReferenceAudioOptions(),
        )
        assertTrue(voices.cachedEmbeddingBundles(id).contains(bundle))
        val originalBefore = voices.originalRecordingAudio(id)!!.samples.copyOf()

        val newOptions = ReferenceAudioOptions(
            profile = ReferenceAudioProfile.CUSTOM,
            maxReferenceSeconds = 1.5,
            trimSilence = false,
            normalise = false,
        )
        val result = voices.reprocessCustomVoice(id, newOptions)

        assertEquals(1.5, result.retainedDurationSeconds, 0.001)
        assertEquals(1.5, voices.referenceAudio(id).durationSec, 0.001)
        assertTrue(originalBefore.contentEquals(voices.originalRecordingAudio(id)!!.samples))
        assertFalse(voices.cachedEmbeddingBundles(id).contains(bundle))
        assertEquals(newOptions, voices.customMeta(id)!!.processingOptions)
    }

    @Test
    fun legacyVoiceWithoutOriginalCannotBeReprocessed() {
        val id = createVoice()
        val failure = runCatching {
            voices.reprocessCustomVoice(id, ReferenceAudioOptions())
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message.orEmpty().contains("no preserved source recording"))
    }

    private fun createVoice(
        name: String = "Feature test voice",
        note: String = "Synthetic fixture",
        durationSec: Double = 1.0,
        bundle: String? = null,
        embedding: VoicePrompt.Embedding? = null,
    ): String = voices.createCustom(
        name = name,
        origin = VoiceOrigin.IMPORTED,
        note = note,
        reference = syntheticAudio(durationSec),
        consent = true,
        bundle = bundle,
        embedding = embedding,
    )

    private fun syntheticAudio(durationSec: Double): Audio {
        val count = (24_000 * durationSec).toInt()
        val samples = FloatArray(count) { index ->
            (0.15 * sin(2.0 * PI * 440.0 * index / 24_000.0)).toFloat()
        }
        return Audio(samples, 24_000)
    }

    private fun wavBytes(durationSec: Double = 1.0): ByteArray =
        ByteArrayOutputStream().use { out ->
            Wav.write(out, syntheticAudio(durationSec))
            out.toByteArray()
        }

    private fun manifest(
        format: String = "pocket-tts-voice",
        version: Int = 1,
        name: String = "Backup voice",
        note: String = "Backup fixture",
        bundles: List<String> = emptyList(),
    ): ByteArray {
        val models = bundles.joinToString(",") { "\"$it\"" }
        return """{"format":"$format","version":$version,"voice":{"id":"source-id","name":"$name","origin":"IMPORTED","note":"$note","createdAt":12345,"consent":true},"embeddingBundles":[$models]}"""
            .toByteArray(Charsets.UTF_8)
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().use { output ->
            ZipOutputStream(output).use { archive ->
                entries.forEach { (name, bytes) ->
                    archive.putNextEntry(ZipEntry(name))
                    archive.write(bytes)
                    archive.closeEntry()
                }
            }
            output.toByteArray()
        }

    private fun export(id: String): ByteArray =
        ByteArrayOutputStream().use { output ->
            voices.exportCustom(id, output)
            output.toByteArray()
        }

    private fun archiveEntries(bytes: ByteArray): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (!entry.isDirectory) entries[entry.name] = input.readBytes()
                input.closeEntry()
            }
        }
        return entries
    }

    private fun embeddingBytes(): ByteArray {
        val file = File(context.cacheDir, "voice-feature-embedding.safetensors")
        VoicePrompt.Embedding(2, 4, FloatArray(8) { it / 10f }).save(file)
        return file.readBytes().also { file.delete() }
    }

    private fun engineManager(): EngineManager {
        val models = ModelStore(
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        ) { voices }
        return EngineManager(models, voices, prefs)
    }

    private fun assertImportRejected(archive: ByteArray, messagePart: String? = null) {
        val beforeIds = voices.customMetas().map { it.id to it.name }.toSet()
        val failure = runCatching {
            voices.importCustom(ByteArrayInputStream(archive))
        }.exceptionOrNull()
        assertNotNull("The malformed backup should be rejected", failure)
        if (messagePart != null) {
            assertTrue(
                "Expected rejection mentioning '$messagePart', got: ${failure!!.message}",
                failure!!.message.orEmpty().contains(messagePart, ignoreCase = true),
            )
        }
        assertEquals(
            "A rejected import must not add, remove or modify saved voices",
            beforeIds,
            voices.customMetas().map { it.id to it.name }.toSet(),
        )
        assertTrue(
            "Temporary import staging directories must be removed",
            context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("voice-import-") },
        )
    }
}

private class RecordingTtsCallback(
    private val audioResult: Int = TextToSpeech.SUCCESS,
) : SynthesisCallback {
    val events = mutableListOf<String>()

    override fun start(sampleRateInHz: Int, audioFormat: Int, channelCount: Int): Int {
        events += "start"
        return TextToSpeech.SUCCESS
    }

    override fun audioAvailable(buffer: ByteArray, offset: Int, length: Int): Int {
        events += "audio:$length"
        return audioResult
    }

    override fun done(): Int {
        events += "done"
        return TextToSpeech.SUCCESS
    }

    override fun error() {
        events += "error"
    }

    override fun error(errorCode: Int) {
        events += "error:$errorCode"
    }

    override fun getMaxBufferSize(): Int = 4096
    override fun hasStarted(): Boolean = "start" in events
    override fun hasFinished(): Boolean = "done" in events
}

