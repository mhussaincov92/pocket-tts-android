package dev.pockettts.android.data

import android.content.Context
import dev.pockettts.android.audio.AudioDecoder
import dev.pockettts.core.Audio
import dev.pockettts.core.BundleConfig
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.VoicePrompt
import dev.pockettts.core.Wav
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** How a custom voice came to be. */
@Serializable
enum class VoiceOrigin {
    RECORDED,
    IMPORTED,
    LIBRARY,
    // Retained for existing saved voices and backups; new Remix creation is no longer offered.
    REMIX,
    // Retained for existing saved voices and backups; new Blend creation is no longer offered.
    BLEND,
}

/** A voice as listed in the UI and exposed to Android. */
data class VoiceConditioningInfo(
    val bundle: String,
    val inputDurationSeconds: Double,
    val embeddingFrames: Int,
    val frameRate: Double,
    val conditioningLimitFrames: Int,
    val encoderFingerprint: String,
)

/** Saved voice metadata and access to the app's local audio/embedding files. */
data class VoiceEntry(
    /** `b:<key>` for a built-in voice, `c:<uuid>` for a custom one. */
    val id: String,
    val name: String,
    val builtin: Boolean,
    val subtitle: String,
    val gender: String? = null,
    val createdAt: Long = 0,
)

/**
 * Built-in voices are model-specific transformer states downloaded per language.
 * Custom voices are stored as a pre-processing source recording, a model-ready reference audio
 * file, and a per-model cache of the speaker embedding computed from that reference.
 */
class VoiceStore(private val context: Context) {
    private val builtinRoot = File(context.filesDir, "voices/builtin")
    private val customRoot = File(context.filesDir, "voices/custom")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val encoderFingerprintCache = mutableMapOf<String, String>()
    private val _revision = MutableStateFlow(0)
    /** Bumps on every change of the voice list. */
    val revision: StateFlow<Int> = _revision

    @Serializable
    data class CustomMeta(
        val id: String,
        val name: String,
        val origin: VoiceOrigin,
        val note: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        val consent: Boolean = false,
        val processingOptions: ReferenceAudioOptions? = null,
    )

    @Serializable
    data class EmbeddingCacheMetadata(
        val bundle: String,
        val sourceFingerprint: String,
        val encoderFingerprint: String,
        val inputDurationSeconds: Double,
        val embeddingFrames: Int,
        val frameRate: Double,
        val embeddingFingerprint: String? = null,
        val updatedAt: Long = System.currentTimeMillis(),
    )

    private fun changed() { _revision.value++ }

    // ------------------------------------------------------------------ built-in

    /** A built-in voice's precomputed transformer state (Kyutai or repo voices). */
    fun builtinFile(bundle: String, key: String) = File(builtinRoot, "$bundle/$key.safetensors")

    /** A built-in voice's audio prompt, cloned on the phone (models without precomputed voices). */
    fun builtinClip(bundle: String, key: String): File? =
        File(builtinRoot, bundle).listFiles()?.firstOrNull { it.name.startsWith("$key.clip.") }

    /** Cached speaker embedding of a clip voice. */
    fun builtinClipEmbedding(bundle: String, key: String) = File(builtinRoot, "$bundle/$key.emb.safetensors")
    private fun builtinClipEmbeddingMetadata(bundle: String, key: String) =
        File(builtinRoot, "$bundle/$key.emb.json")

    fun hasBuiltin(bundle: String, key: String) = builtinFile(bundle, key).exists() || builtinClip(bundle, key) != null

    suspend fun downloadBuiltin(bundle: String, key: String) {
        if (hasBuiltin(bundle, key)) return
        val spec = Catalog.bundle(bundle) ?: error("Unknown model $bundle")
        val v = spec.voice(key) ?: error("Unknown voice $key for $bundle")
        val url = Catalog.voiceUrl(spec, v)
        val f = if (v.kind == BuiltinVoice.Kind.CLIP) {
            File(builtinRoot, "$bundle/$key.clip.${url.substringAfterLast('.').lowercase().take(5)}")
        } else builtinFile(bundle, key)
        Downloader.download(url, f) {}
        changed()
    }

    fun deleteBuiltin(bundle: String, key: String) {
        builtinFile(bundle, key).delete()
        builtinClip(bundle, key)?.delete()
        builtinClipEmbedding(bundle, key).delete()
        builtinClipEmbeddingMetadata(bundle, key).delete()
        changed()
    }

    /** Decodes any reference clip (WAV directly, other formats with Android's decoders). */
    fun readClip(f: File): Audio =
        if (f.name.endsWith(".wav")) Wav.read(f) else AudioDecoder.decode(context, android.net.Uri.fromFile(f))

    /**
     * Speaker embedding of a downloaded clip voice. Persistent reuse is optional and accepted
     * only when the clip, encoder, conditioning limit and cached tensor all still match.
     */
    fun builtinClipPrompt(
        bundle: String,
        key: String,
        engine: PocketTtsEngine,
        useCache: Boolean = true,
    ): VoicePrompt.Embedding {
        val cache = builtinClipEmbedding(bundle, key)
        val metadataFile = builtinClipEmbeddingMetadata(bundle, key)
        val clip = builtinClip(bundle, key) ?: error("Voice $key is not downloaded for $bundle")
        val sourceFingerprint = "${sha256(clip)}:reference-recipe=${ReferenceAudioProcessor.RECIPE_VERSION}"
        val encoderId = encoderFingerprint(bundle, engine)
        if (useCache && cache.isFile && metadataFile.isFile) {
            val metadata = runCatching {
                json.decodeFromString(EmbeddingCacheMetadata.serializer(), metadataFile.readText())
            }.getOrNull()
            val cached = runCatching { VoicePrompt.Embedding.load(cache) }.getOrNull()
            if (metadata != null && cached != null &&
                metadata.bundle == bundle &&
                metadata.sourceFingerprint == sourceFingerprint &&
                metadata.encoderFingerprint == encoderId &&
                metadata.embeddingFrames == cached.frames &&
                metadata.embeddingFingerprint == sha256(cache) &&
                cached.dim == engine.config.conditioningDim
            ) return cached
        }

        cache.delete()
        val encoded = engine.encodeVoiceWithInfo(prepareReference(readClip(clip)))
        val embedding = encoded.embedding
        if (useCache) embedding.save(cache)
        val metadata = EmbeddingCacheMetadata(
            bundle = bundle,
            sourceFingerprint = sourceFingerprint,
            encoderFingerprint = encoderId,
            inputDurationSeconds = encoded.inputDurationSeconds,
            embeddingFrames = embedding.frames,
            frameRate = encoded.frameRate,
            embeddingFingerprint = cache.takeIf { useCache && it.isFile }?.let(::sha256),
        )
        metadataFile.writeText(json.encodeToString(EmbeddingCacheMetadata.serializer(), metadata))
        return embedding
    }

    // ------------------------------------------------------------------ custom

    private fun customDir(id: String) = File(customRoot, id)

    @Serializable
    private data class BackupManifest(
        val format: String,
        val version: Int,
        val voice: CustomMeta,
        val embeddingBundles: List<String>,
        val hasOriginalRecording: Boolean = false,
        val embeddingMetadataBundles: List<String> = emptyList(),
    )

    /** Writes a portable .pocketvoice ZIP containing the prepared reference, optional source WAV, metadata and embeddings. */
    fun exportCustom(id: String, output: OutputStream) {
        val meta = customMeta(id) ?: error("Voice $id was not found")
        val reference = referenceFile(id).takeIf { it.isFile } ?: error("Voice $id has no reference recording")
        val originalRecording = originalRecordingFile(id).takeIf { it.isFile }
        val embeddings = customDir(id).listFiles().orEmpty().mapNotNull { file ->
            if (!file.name.startsWith("emb_") || !file.name.endsWith(".safetensors")) return@mapNotNull null
            val bundle = file.name.removePrefix("emb_").removeSuffix(".safetensors")
            if (Catalog.bundle(bundle)?.canClone == true && file.isFile) bundle to file else null
        }.sortedBy { it.first }
        val embeddingMetadata = embeddings.mapNotNull { (bundle, tensorFile) ->
            val metadataFile = embeddingMetadataFile(id, bundle)
            val metadata = runCatching {
                json.decodeFromString(EmbeddingCacheMetadata.serializer(), metadataFile.readText())
            }.getOrNull()
            if (metadata != null &&
                metadata.bundle == bundle &&
                metadata.sourceFingerprint == sha256(reference) &&
                metadata.embeddingFingerprint == sha256(tensorFile)
            ) bundle to metadataFile else null
        }
        val manifest = BackupManifest(
            format = "pocket-tts-voice",
            version = 3,
            voice = meta,
            embeddingBundles = embeddings.map { it.first },
            hasOriginalRecording = originalRecording != null,
            embeddingMetadataBundles = embeddingMetadata.map { it.first },
        )
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(json.encodeToString(BackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            fun addFile(entryName: String, file: File) {
                zip.putNextEntry(ZipEntry(entryName))
                file.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            addFile("reference.wav", reference)
            originalRecording?.let { addFile("original.wav", it) }
            embeddings.forEach { (bundle, file) -> addFile("embeddings/$bundle.safetensors", file) }
            embeddingMetadata.forEach { (bundle, file) -> addFile("embeddings/$bundle.json", file) }
        }
    }

    /** Imports a validated .pocketvoice backup under a fresh local ID; it never overwrites a voice. */
    fun importCustom(input: InputStream): String {
        val staging = File(context.cacheDir, "voice-import-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val extracted = linkedMapOf<String, File>()
            var totalBytes = 0L
            var entryCount = 0
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= 128) { "The backup contains too many files." }
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    val name = entry.name
                    val safe = name == "manifest.json" || name == "reference.wav" || name == "original.wav" ||
                        Regex("embeddings/[A-Za-z0-9_.-]+\\.(safetensors|json)").matches(name)
                    require(safe) { "The backup contains an unsupported file: $name" }
                    require(name !in extracted) { "The backup contains a duplicate file: $name" }
                    val target = File(staging, name).apply { parentFile?.mkdirs() }
                    var entryBytes = 0L
                    FileOutputStream(target).buffered().use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            entryBytes += count
                            totalBytes += count
                            require(entryBytes <= 32L * 1024 * 1024 && totalBytes <= 64L * 1024 * 1024) {
                                "The backup is too large to import safely."
                            }
                            out.write(buffer, 0, count)
                        }
                    }
                    extracted[name] = target
                    zip.closeEntry()
                }
            }

            val manifestFile = extracted["manifest.json"] ?: error("This is not a Pocket TTS voice backup.")
            val reference = extracted["reference.wav"] ?: error("The backup is missing its original recording.")
            require(manifestFile.length() <= 256L * 1024) { "The backup manifest is too large." }
            val manifest = json.decodeFromString(BackupManifest.serializer(), manifestFile.readText())
            require(manifest.format == "pocket-tts-voice" && manifest.version in 1..3) {
                "This Pocket TTS voice backup version is not supported."
            }
            // Version 1 backups contain only the prepared reference. Never pretend that it is
            // the untouched source recording when importing a legacy archive.
            val hasOriginalRecording = manifest.version >= 2 && manifest.hasOriginalRecording
            require(manifest.embeddingBundles.size <= 62) { "The backup lists too many model embeddings." }
            require(manifest.embeddingBundles.distinct().size == manifest.embeddingBundles.size) {
                "The backup lists the same model embedding more than once."
            }
            require(manifest.embeddingMetadataBundles.size <= 62 &&
                manifest.embeddingMetadataBundles.distinct().size == manifest.embeddingMetadataBundles.size &&
                manifest.embeddingMetadataBundles.all { it in manifest.embeddingBundles } &&
                (manifest.version >= 3 || manifest.embeddingMetadataBundles.isEmpty())
            ) {
                "The backup lists invalid embedding metadata entries."
            }
            val expectedEntries = setOf("manifest.json", "reference.wav") +
                manifest.embeddingBundles.map { "embeddings/$it.safetensors" } +
                manifest.embeddingMetadataBundles.map { "embeddings/$it.json" } +
                if (hasOriginalRecording) setOf("original.wav") else emptySet()
            require(extracted.keys == expectedEntries) { "The backup contents do not match its manifest." }

            val audio = Wav.read(reference)
            require(audio.durationSec in 0.5..60.5) { "The reference recording has an unsupported length." }
            val originalRecording = if (hasOriginalRecording) {
                val source = extracted["original.wav"] ?: error("The backup is missing its original recording.")
                val sourceAudio = Wav.read(source)
                require(sourceAudio.durationSec in 0.5..60.5) { "The original recording has an unsupported length." }
                source
            } else null
            val validatedEmbeddings = manifest.embeddingBundles.associateWith { bundle ->
                require(Catalog.bundle(bundle)?.canClone == true) { "The backup contains an embedding for an unsupported model: $bundle" }
                val embeddingFile = extracted.getValue("embeddings/$bundle.safetensors")
                val embedding = VoicePrompt.Embedding.load(embeddingFile)
                require(embedding.frames in 1..2048 && embedding.dim in 1..4096) {
                    "The saved embedding for $bundle is invalid."
                }
                embedding
            }
            for (bundle in manifest.embeddingMetadataBundles) {
                val metadataFile = extracted.getValue("embeddings/$bundle.json")
                require(metadataFile.length() <= 256L * 1024) { "Embedding metadata for $bundle is too large." }
                val metadata = json.decodeFromString(EmbeddingCacheMetadata.serializer(), metadataFile.readText())
                val embeddingFile = extracted.getValue("embeddings/$bundle.safetensors")
                val embedding = validatedEmbeddings.getValue(bundle)
                require(
                    metadata.bundle == bundle &&
                        metadata.sourceFingerprint == sha256(reference) &&
                        metadata.embeddingFingerprint == sha256(embeddingFile) &&
                        metadata.embeddingFrames == embedding.frames &&
                        metadata.encoderFingerprint.isNotBlank() &&
                        metadata.inputDurationSeconds.isFinite() &&
                        metadata.inputDurationSeconds > 0.0 &&
                        metadata.frameRate.isFinite() &&
                        metadata.frameRate > 0.0
                ) {
                    "Embedding metadata for $bundle does not match the backup contents."
                }
            }

            val id = UUID.randomUUID().toString().substring(0, 8)
            val destination = customDir(id)
            check(!destination.exists()) { "A voice with the generated ID already exists; please import again." }
            destination.mkdirs()
            try {
                reference.copyTo(File(destination, "reference.wav"))
                originalRecording?.copyTo(File(destination, "original.wav"))
                manifest.embeddingBundles.forEach { bundle ->
                    extracted.getValue("embeddings/$bundle.safetensors")
                        .copyTo(File(destination, "emb_$bundle.safetensors"))
                }
                manifest.embeddingMetadataBundles.forEach { bundle ->
                    extracted.getValue("embeddings/$bundle.json")
                        .copyTo(embeddingMetadataFile(id, bundle))
                }
                val importedMeta = manifest.voice.copy(
                    id = id,
                    name = manifest.voice.name.trim().take(64).ifEmpty { "Imported voice $id" },
                    note = manifest.voice.note.take(500),
                )
                File(destination, "meta.json").writeText(json.encodeToString(CustomMeta.serializer(), importedMeta))
            } catch (t: Throwable) {
                destination.deleteRecursively()
                throw t
            }
            changed()
            return id
        } finally {
            staging.deleteRecursively()
        }
    }
    fun referenceFile(id: String) = File(customDir(id), "reference.wav")
    /** The decoded source clip before trimming, resampling or normalisation; absent on legacy voices. */
    fun originalRecordingFile(id: String) = File(customDir(id), "original.wav")
    fun originalRecordingAudio(id: String): Audio? =
        originalRecordingFile(id).takeIf { it.isFile }?.let { Wav.read(it) }

    private fun embeddingFile(id: String, bundle: String) = File(customDir(id), "emb_$bundle.safetensors")
    private fun embeddingMetadataFile(id: String, bundle: String) = File(customDir(id), "emb_$bundle.json")

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * A content fingerprint for the encoder export, bundle configuration and conditioning limit.
     * Hashes large model files once per file version; subsequent voice use reuses that digest.
     */
    fun conditioningEncoderFingerprint(bundle: String, engine: PocketTtsEngine): String =
        conditioningEncoderFingerprint(bundle, engine.bundleDir, engine.options.maxVoiceFrames)

    /** Fingerprints the encoder without requiring the full speech-generation engine to be loaded. */
    fun conditioningEncoderFingerprint(bundle: String, bundleDir: File, maxVoiceFrames: Int): String {
        require(bundleDir.name == bundle) { "The encoder does not belong to the selected model." }
        require(maxVoiceFrames > 0) { "The voice-conditioning limit must be positive." }
        val config = File(bundleDir, "bundle.json")
        val encoder = listOf("mimi_encoder.onnx", "mimi_encoder_int8.onnx", "mimi_encoder_int4.onnx")
            .map { File(bundleDir, it) }.firstOrNull { it.isFile }
            ?: error("The selected model does not contain a voice encoder.")
        val cacheKey = listOf(
            config.canonicalPath, config.length(), config.lastModified(),
            encoder.canonicalPath, encoder.length(), encoder.lastModified(),
            maxVoiceFrames,
        ).joinToString("|")
        return synchronized(encoderFingerprintCache) {
            encoderFingerprintCache[cacheKey] ?: (
                "${bundle}:" + sha256(config) + ":" + encoder.name + ":" +
                    sha256(encoder) + ":maxFrames=" + maxVoiceFrames
            ).also { encoderFingerprintCache[cacheKey] = it }
        }
    }

    private fun encoderFingerprint(bundle: String, engine: PocketTtsEngine): String =
        conditioningEncoderFingerprint(bundle, engine)

    fun embeddingInfo(id: String, bundle: String): EmbeddingCacheMetadata? = runCatching {
        json.decodeFromString(EmbeddingCacheMetadata.serializer(), embeddingMetadataFile(id, bundle).readText())
    }.getOrNull()

    fun cachedEmbeddingBundles(id: String): List<String> =
        customDir(id).listFiles().orEmpty()
            .filter { it.name.startsWith("emb_") && it.name.endsWith(".safetensors") }
            .map { it.name.removePrefix("emb_").removeSuffix(".safetensors") }
            .filter { Catalog.bundle(it) != null }
            .sorted()

    /** Disables persistent reuse by deleting derived tensors, never source or processed WAVs. */
    fun clearEmbeddingCache(bundle: String, preserveMetadata: Boolean = false) {
        customRoot.listFiles().orEmpty().forEach { directory ->
            File(directory, "emb_${bundle}.safetensors").delete()
            if (!preserveMetadata) File(directory, "emb_${bundle}.json").delete()
        }
        val builtins = File(builtinRoot, bundle)
        builtins.listFiles().orEmpty().forEach { file ->
            if (file.name.endsWith(".emb.safetensors") ||
                (!preserveMetadata && file.name.endsWith(".emb.json"))
            ) file.delete()
        }
    }

    private fun invalidateEmbeddingCaches(id: String) {
        customDir(id).listFiles().orEmpty().forEach { file ->
            if (file.name.startsWith("emb_") &&
                (file.name.endsWith(".safetensors") || file.name.endsWith(".json"))
            ) file.delete()
        }
    }

    fun customMetas(): List<CustomMeta> =
        (customRoot.listFiles() ?: emptyArray()).mapNotNull { d ->
            runCatching { json.decodeFromString(CustomMeta.serializer(), File(d, "meta.json").readText()) }.getOrNull()
                ?.takeIf { referenceFile(it.id).exists() }
        }.sortedByDescending { it.createdAt }

    fun customMeta(id: String): CustomMeta? = runCatching {
        json.decodeFromString(CustomMeta.serializer(), File(customDir(id), "meta.json").readText())
    }.getOrNull()


    /**
     * Returns only the minimum validated files needed to use this custom voice before first unlock.
     * The original decoded recording is deliberately excluded from this payload.
     */
    fun directBootPayload(
        id: String,
        bundle: String,
        bundleDir: File,
        maxVoiceFrames: Int,
    ): Map<String, File> {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "The saved voice ID is invalid." }
        require(Catalog.bundle(bundle)?.canClone == true) { "This model cannot use cloned voices." }
        require(bundleDir.name == bundle && bundleDir.isDirectory) { "The selected model folder is missing." }

        val meta = customMeta(id) ?: error("The saved voice could not be read.")
        require(meta.id == id && meta.consent) {
            "This voice does not have the required saved consent record."
        }

        val reference = referenceFile(id).takeIf { it.isFile }
            ?: error("The saved voice has no processed reference recording.")
        val embedding = embeddingFile(id, bundle).takeIf { it.isFile }
            ?: error("A saved speaker embedding must be prepared before boot use can be enabled.")
        val metadataFile = embeddingMetadataFile(id, bundle).takeIf { it.isFile }
            ?: error("The speaker embedding has no validation metadata.")

        val metadata = json.decodeFromString(
            EmbeddingCacheMetadata.serializer(),
            metadataFile.readText(),
        )
        val tensor = VoicePrompt.Embedding.load(embedding)
        val expectedEncoder = conditioningEncoderFingerprint(bundle, bundleDir, maxVoiceFrames)
        val modelConfig = BundleConfig.load(File(bundleDir, "bundle.json"))

        require(metadata.bundle == bundle) { "The speaker embedding belongs to a different model." }
        require(metadata.sourceFingerprint == sha256(reference)) {
            "The speaker embedding is out of date for this voice reference."
        }
        require(metadata.encoderFingerprint == expectedEncoder) {
            "The speaker embedding was created by a different model encoder or conditioning limit."
        }
        require(metadata.embeddingFingerprint == sha256(embedding)) {
            "The speaker embedding file does not match its saved identity."
        }
        require(metadata.embeddingFrames == tensor.frames && tensor.dim == modelConfig.conditioningDim) {
            "The speaker embedding has incompatible dimensions."
        }
        require(metadata.inputDurationSeconds.isFinite() && metadata.inputDurationSeconds > 0.0) {
            "The speaker embedding contains invalid duration information."
        }

        return linkedMapOf(
            "meta.json" to File(customDir(id), "meta.json"),
            "reference.wav" to reference,
            "emb_$bundle.safetensors" to embedding,
            "emb_$bundle.json" to metadataFile,
        )
    }

    /** Removes only this voice's persistent derived tensor; source and reference audio are untouched. */
    fun removeCustomEmbeddingCache(id: String, bundle: String) {
        embeddingFile(id, bundle).delete()
        embeddingMetadataFile(id, bundle).delete()
    }

    /**
     * Saves a new custom voice from a reference recording. If [embedding] was already computed
     * for [bundle] it is cached right away.
     */
    fun createCustom(
        name: String, origin: VoiceOrigin, note: String, reference: Audio, consent: Boolean,
        bundle: String? = null, embedding: VoicePrompt.Embedding? = null,
        originalRecording: Audio? = null,
        processingOptions: ReferenceAudioOptions? = null,
        conditioningInfo: VoiceConditioningInfo? = null,
        cacheEmbedding: Boolean = true,
    ): String {
        originalRecording?.let {
            require(it.durationSec in 0.5..60.5) { "The original recording must be between 0.5 and 60.5 seconds." }
        }
        val id = UUID.randomUUID().toString().substring(0, 8)
        val dir = customDir(id).apply { mkdirs() }
        try {
            Wav.write(referenceFile(id), reference)
            originalRecording?.let { Wav.write(originalRecordingFile(id), it) }
            if (bundle != null && embedding != null) {
                val cacheFile = embeddingFile(id, bundle)
                if (cacheEmbedding) embedding.save(cacheFile)
                else cacheFile.delete()
                conditioningInfo?.takeIf { it.bundle == bundle }?.let { info ->
                    val metadata = EmbeddingCacheMetadata(
                        bundle = bundle,
                        sourceFingerprint = sha256(referenceFile(id)),
                        encoderFingerprint = info.encoderFingerprint,
                        inputDurationSeconds = info.inputDurationSeconds,
                        embeddingFrames = info.embeddingFrames,
                        frameRate = info.frameRate,
                        embeddingFingerprint = cacheFile.takeIf { cacheEmbedding && it.isFile }?.let(::sha256),
                    )
                    embeddingMetadataFile(id, bundle).writeText(
                        json.encodeToString(EmbeddingCacheMetadata.serializer(), metadata),
                    )
                }
            }
            File(dir, "meta.json").writeText(
                json.encodeToString(
                    CustomMeta.serializer(),
                    CustomMeta(
                        id, name.trim().ifEmpty { "Voice $id" }, origin, note,
                        consent = consent, processingOptions = processingOptions,
                    ),
                ),
            )
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
        changed()
        return id
    }

    fun rename(id: String, name: String) {
        val m = customMeta(id) ?: return
        File(customDir(id), "meta.json").writeText(json.encodeToString(CustomMeta.serializer(), m.copy(name = name)))
        changed()
    }

    fun deleteCustom(id: String) { customDir(id).deleteRecursively(); changed() }

    fun referenceAudio(id: String): Audio = Wav.read(referenceFile(id))

    /**
     * Reuses an embedding only when both the processed reference and encoder identity match.
     * Legacy backups without this metadata are safely re-encoded once.
     */
    fun customEmbedding(
        id: String,
        bundle: String,
        engine: PocketTtsEngine,
        useCache: Boolean = true,
        forceRebuild: Boolean = false,
    ): VoicePrompt.Embedding {
        val f = embeddingFile(id, bundle)
        val metadataFile = embeddingMetadataFile(id, bundle)
        val reference = referenceFile(id)
        require(reference.isFile) { "The saved voice has no processed reference recording." }
        val sourceFingerprint = sha256(reference)
        val encoderId = encoderFingerprint(bundle, engine)

        if (useCache && !forceRebuild && f.isFile && metadataFile.isFile) {
            val metadata = runCatching {
                json.decodeFromString(EmbeddingCacheMetadata.serializer(), metadataFile.readText())
            }.getOrNull()
            val cached = runCatching { VoicePrompt.Embedding.load(f) }.getOrNull()
            if (metadata != null && cached != null &&
                metadata.bundle == bundle &&
                metadata.sourceFingerprint == sourceFingerprint &&
                metadata.encoderFingerprint == encoderId &&
                metadata.embeddingFrames == cached.frames &&
                metadata.embeddingFingerprint == sha256(f) &&
                cached.dim == engine.config.conditioningDim
            ) return cached
        }

        f.delete()
        val encoded = engine.encodeVoiceWithInfo(referenceAudio(id))
        val embedding = encoded.embedding
        require(embedding.dim == engine.config.conditioningDim) {
            "The voice encoder returned an incompatible embedding."
        }
        val metadata = EmbeddingCacheMetadata(
            bundle = bundle,
            sourceFingerprint = sourceFingerprint,
            encoderFingerprint = encoderId,
            inputDurationSeconds = encoded.inputDurationSeconds,
            embeddingFrames = embedding.frames,
            frameRate = encoded.frameRate,
        )
        if (useCache) embedding.save(f) else f.delete()
        val cacheMetadata = metadata.copy(
            embeddingFingerprint = f.takeIf { useCache && it.isFile }?.let(::sha256),
        )
        metadataFile.writeText(json.encodeToString(EmbeddingCacheMetadata.serializer(), cacheMetadata))
        return embedding
    }

    /**
     * Rebuilds a model-ready reference from the preserved decoded source and invalidates every
     * model-specific embedding. Legacy voices without original.wav cannot be reprocessed.
     */
    fun reprocessCustomVoice(id: String, options: ReferenceAudioOptions): ReferenceAudioResult {
        val source = originalRecordingAudio(id)
            ?: error("This older voice has no preserved source recording, so it cannot be reprocessed.")
        val result = ReferenceAudioProcessor.process(source, options)
        require(result.retainedDurationSeconds >= 1.0) {
            "At least one second of audio must remain after processing."
        }
        val destination = referenceFile(id)
        val temporary = File(customDir(id), "reference.wav.tmp")
        val backup = File(customDir(id), "reference.wav.previous")
        try {
            Wav.write(temporary, result.audio)
            if (destination.exists() && !destination.renameTo(backup)) {
                error("Could not safely prepare the old reference for replacement.")
            }
            if (!temporary.renameTo(destination)) {
                backup.takeIf { it.exists() }?.renameTo(destination)
                error("Could not install the newly processed reference.")
            }
            backup.delete()
            invalidateEmbeddingCaches(id)
            val meta = customMeta(id)
            if (meta != null) {
                File(customDir(id), "meta.json").writeText(
                    json.encodeToString(CustomMeta.serializer(), meta.copy(processingOptions = options)),
                )
            }
            changed()
            return result
        } finally {
            temporary.delete()
            if (backup.exists() && !destination.exists()) backup.renameTo(destination)
            backup.delete()
        }
    }

    fun prepareReference(audio: Audio, maxSec: Double = 20.0): Audio =
        ReferenceAudioProcessor.process(
            audio,
            ReferenceAudioOptions(maxReferenceSeconds = maxSec),
        ).audio

    fun prepareReference(audio: Audio, options: ReferenceAudioOptions): ReferenceAudioResult =
        ReferenceAudioProcessor.process(audio, options)

    // ------------------------------------------------------------------ listing

    /**
     * Voices usable with [bundle]: its downloaded built-ins, then every custom voice (custom
     * voices need the model's voice encoder).
     */
    fun voicesFor(bundle: String, includeBuiltins: Boolean = true): List<VoiceEntry> {
        val spec = Catalog.bundle(bundle) ?: return emptyList()
        val builtins = if (includeBuiltins) spec.voices.filter { hasBuiltin(bundle, it.key) }.map {
            VoiceEntry("b:${it.key}", it.label, true, "Built-in · ${it.gender}", it.gender)
        } else emptyList()
        if (!spec.canClone) return builtins
        val custom = customMetas().map {
            VoiceEntry("c:${it.id}", it.name, false, describe(it), null, it.createdAt)
        }
        return builtins + custom
    }

    fun displayName(id: String, bundle: String? = null): String = when {
        id.startsWith("b:") -> {
            val key = id.removePrefix("b:")
            bundle?.let { Catalog.bundle(it)?.voice(key)?.label }
                ?: Catalog.bundles.firstNotNullOfOrNull { it.voice(key) }?.label ?: key
        }
        id.startsWith("c:") -> customMeta(id.removePrefix("c:"))?.name ?: id
        else -> id
    }

    fun exists(bundle: String, id: String): Boolean = when {
        id.startsWith("b:") -> hasBuiltin(bundle, id.removePrefix("b:"))
        id.startsWith("c:") -> Catalog.bundle(bundle)?.canClone == true && referenceFile(id.removePrefix("c:")).exists()
        else -> false
    }

    private fun describe(m: CustomMeta) = when (m.origin) {
        VoiceOrigin.RECORDED -> "Cloned from a recording"
        VoiceOrigin.IMPORTED -> "Cloned from an audio file"
        VoiceOrigin.LIBRARY -> "Cloned from Kyutai's voice library"
        VoiceOrigin.REMIX -> "Remixed voice"
        VoiceOrigin.BLEND -> "Blended voice"
    } + if (m.note.isNotBlank()) " · ${m.note}" else ""

}
