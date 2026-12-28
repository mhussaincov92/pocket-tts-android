package dev.pockettts.android.data

import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.VoicePrompt

/**
 * Coordinates model-specific voice conditioning while VoiceStore remains the durable owner of
 * source audio, processed references, metadata and cache files.
 *
 * Keeping this boundary explicit makes cache rules and rebuild behaviour independently testable
 * without mixing them into Compose screens or the ONNX inference engine.
 */
class VoiceConditioningManager(private val voices: VoiceStore) {
    fun customEmbedding(
        voiceId: String,
        bundle: String,
        engine: PocketTtsEngine,
        useCache: Boolean,
        forceRebuild: Boolean = false,
    ): VoicePrompt.Embedding = voices.customEmbedding(
        voiceId, bundle, engine, useCache = useCache, forceRebuild = forceRebuild,
    )

    fun builtinClipEmbedding(
        bundle: String,
        voiceKey: String,
        engine: PocketTtsEngine,
        useCache: Boolean,
    ): VoicePrompt.Embedding = voices.builtinClipPrompt(
        bundle, voiceKey, engine, useCache = useCache,
    )

    fun clearModelCache(bundle: String, preserveMetadata: Boolean = false) =
        voices.clearEmbeddingCache(bundle, preserveMetadata)

    fun cachedModelIds(voiceId: String): List<String> =
        voices.cachedEmbeddingBundles(voiceId)

    fun info(voiceId: String, bundle: String): VoiceStore.EmbeddingCacheMetadata? =
        voices.embeddingInfo(voiceId, bundle)

    fun reprocessFromOriginal(voiceId: String, options: ReferenceAudioOptions): ReferenceAudioResult =
        voices.reprocessCustomVoice(voiceId, options)

    fun encoderFingerprint(bundle: String, engine: PocketTtsEngine): String =
        voices.conditioningEncoderFingerprint(bundle, engine)

    fun encoderFingerprint(bundle: String, bundleDir: java.io.File, maxVoiceFrames: Int): String =
        voices.conditioningEncoderFingerprint(bundle, bundleDir, maxVoiceFrames)
}
