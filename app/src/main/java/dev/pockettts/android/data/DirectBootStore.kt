package dev.pockettts.android.data

import android.content.Context
import android.os.StatFs
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/**
 * Builds an optional, minimal Direct Boot snapshot in device-protected storage.
 *
 * This class does not make the TTS service Direct-Boot-aware. It only prepares and revokes
 * verified copies while the user is unlocked. The original voice recording is never copied.
 */
class DirectBootStore(context: Context) {
    private val deviceContext = context.createDeviceProtectedStorageContext()
    private val preferences = deviceContext.getSharedPreferences(
        "pocket_tts_direct_boot",
        Context.MODE_PRIVATE,
    )
    private val json = Json { ignoreUnknownKeys = false; prettyPrint = true }
    private val lock = Any()

    @Serializable
    private data class SnapshotManifest(
        val format: String = "pocket-tts-direct-boot",
        val version: Int = 1,
        val bundle: String,
        val voiceId: String,
        val modelFingerprint: String,
        val referenceFingerprint: String,
        val embeddingFingerprint: String,
        val encoderFingerprint: String,
        val createdAt: Long = System.currentTimeMillis(),
    )

    data class SnapshotResult(
        val bundle: String,
        val voiceId: String,
        val copiedBytes: Long,
        val deviceProtectedDirectory: String,
    )

    /** The selected custom voice, if its snapshot structure is present and recognised. */
    fun selectedVoice(bundle: String): String? = synchronized(lock) {
        val id = preferences.getString(key(bundle), null) ?: return@synchronized null
        if (snapshotStructureIsPresent(bundle, id)) "c:$id" else null
    }

    fun isPrepared(bundle: String, voiceId: String): Boolean =
        synchronized(lock) { snapshotStructureIsPresent(bundle, normaliseVoiceId(voiceId)) }

    /**
     * Copies one complete model and one validated custom voice into device-protected storage.
     * Existing snapshots remain intact if staging or installation fails.
     *
     * [voiceId] is the custom voice's stored ID without the "c:" prefix.
     */
    fun enableVoice(
        bundle: String,
        voiceId: String,
        models: ModelStore,
        voices: VoiceStore,
        maxVoiceFrames: Int,
    ): SnapshotResult = synchronized(lock) {
        require(Catalog.bundle(bundle)?.canClone == true) {
            "This model does not support cloned voices."
        }
        val id = normaliseVoiceId(voiceId)
        require(models.isInstalled(bundle)) { "Download the selected model before preparing boot use." }
        require(maxVoiceFrames > 0) { "The speaker-conditioning limit is invalid." }

        val sourceModel = models.dir(bundle)
        require(sourceModel.isDirectory && File(sourceModel, ".complete").isFile) {
            "The selected model is not complete."
        }
        require(File(sourceModel, "bundle.json").isFile) {
            "The selected model is missing its bundle configuration."
        }

        val voicePayload = voices.directBootPayload(id, bundle, sourceModel, maxVoiceFrames)
        val modelBytes = directoryBytes(sourceModel)
        val voiceBytes = voicePayload.values.sumOf { it.length() }
        val requiredBytes = modelBytes + voiceBytes + MINIMUM_FREE_SPACE_RESERVE
        val availableBytes = StatFs(deviceContext.filesDir.absolutePath).availableBytes
        require(availableBytes >= requiredBytes) {
            "Not enough free device storage for a safe boot copy. Required about " +
                "${formatMb(requiredBytes)} MB; available ${formatMb(availableBytes)} MB."
        }

        val stage = File(deviceContext.filesDir, ".pocket-tts-boot-stage-${UUID.randomUUID()}")
        val stageModel = File(stage, "models/$bundle")
        val stageVoice = File(stage, "voices/custom/$id")
        val stageManifest = File(stage, "manifest.json")
        val targetModel = File(deviceContext.filesDir, "models/$bundle")
        val targetVoice = File(deviceContext.filesDir, "voices/custom/$id")
        val targetManifest = manifestFile(bundle)
        val previousVoiceId = preferences.getString(key(bundle), null)
        val backup = File(deviceContext.filesDir, ".pocket-tts-boot-backup-${UUID.randomUUID()}")
        val backupModel = File(backup, "models/$bundle")
        val backupVoice = File(backup, "voices/custom/$id")
        val backupManifest = File(backup, "manifest.json")
        var modelBackedUp = false
        var voiceBackedUp = false
        var manifestBackedUp = false
        var modelInstalled = false
        var voiceInstalled = false
        var manifestInstalled = false

        try {
            copyDirectory(sourceModel, stageModel)
            voicePayload.forEach { (name, source) ->
                val destination = File(stageVoice, name)
                destination.parentFile?.mkdirs()
                source.copyTo(destination, overwrite = false)
            }

            val modelFingerprint = fingerprintDirectory(stageModel)
            require(modelFingerprint == fingerprintDirectory(sourceModel)) {
                "The copied language model did not pass its integrity check."
            }
            val referenceFingerprint = sha256(File(stageVoice, "reference.wav"))
            val embeddingFingerprint = sha256(File(stageVoice, "emb_$bundle.safetensors"))
            val copiedMetadata = json.decodeFromString(
                VoiceStore.EmbeddingCacheMetadata.serializer(),
                File(stageVoice, "emb_$bundle.json").readText(),
            )
            require(copiedMetadata.sourceFingerprint == referenceFingerprint &&
                copiedMetadata.embeddingFingerprint == embeddingFingerprint
            ) { "The copied voice data did not pass its integrity check." }

            val manifest = SnapshotManifest(
                bundle = bundle,
                voiceId = id,
                modelFingerprint = modelFingerprint,
                referenceFingerprint = referenceFingerprint,
                embeddingFingerprint = embeddingFingerprint,
                encoderFingerprint = copiedMetadata.encoderFingerprint,
            )
            stageManifest.writeText(json.encodeToString(manifest))

            backupModel.parentFile?.mkdirs()
            backupVoice.parentFile?.mkdirs()
            backupManifest.parentFile?.mkdirs()
            if (targetModel.exists()) {
                move(targetModel, backupModel)
                modelBackedUp = true
            }
            if (targetVoice.exists()) {
                move(targetVoice, backupVoice)
                voiceBackedUp = true
            }
            if (targetManifest.exists()) {
                move(targetManifest, backupManifest)
                manifestBackedUp = true
            }

            move(stageModel, targetModel)
            modelInstalled = true
            move(stageVoice, targetVoice)
            voiceInstalled = true
            move(stageManifest, targetManifest)
            manifestInstalled = true

            check(preferences.edit().putString(key(bundle), id).commit()) {
                "The boot voice selection could not be saved."
            }

            backup.deleteRecursively()
            if (!previousVoiceId.isNullOrBlank() && previousVoiceId != id) {
                File(deviceContext.filesDir, "voices/custom/${normaliseVoiceId(previousVoiceId)}")
                    .deleteRecursively()
            }
            SnapshotResult(bundle, id, modelBytes + voiceBytes, deviceContext.filesDir.absolutePath)
        } catch (failure: Throwable) {
            if (manifestInstalled) targetManifest.delete()
            if (voiceInstalled) targetVoice.deleteRecursively()
            if (modelInstalled) targetModel.deleteRecursively()
            if (manifestBackedUp && backupManifest.exists()) move(backupManifest, targetManifest)
            if (voiceBackedUp && backupVoice.exists()) move(backupVoice, targetVoice)
            if (modelBackedUp && backupModel.exists()) move(backupModel, targetModel)
            throw failure
        } finally {
            stage.deleteRecursively()
            backup.deleteRecursively()
        }
    }

    /** Removes the boot-only copy; it never deletes the credential-protected source voice. */
    fun disableVoice(bundle: String): Boolean = synchronized(lock) {
        val oldId = preferences.getString(key(bundle), null) ?: return@synchronized false
        check(preferences.edit().remove(key(bundle)).commit()) {
            "The boot voice selection could not be removed."
        }
        File(deviceContext.filesDir, "voices/custom/${normaliseVoiceId(oldId)}").deleteRecursively()
        File(deviceContext.filesDir, "models/$bundle").deleteRecursively()
        manifestFile(bundle).delete()
        true
    }

    /** Full integrity check intended for a boot-time validation step, not a per-utterance lookup. */
    fun verifySnapshot(bundle: String): Boolean = synchronized(lock) {
        val id = preferences.getString(key(bundle), null) ?: return@synchronized false
        val manifest = runCatching {
            json.decodeFromString(SnapshotManifest.serializer(), manifestFile(bundle).readText())
        }.getOrNull() ?: return@synchronized false
        if (manifest.format != "pocket-tts-direct-boot" || manifest.version != 1 ||
            manifest.bundle != bundle || manifest.voiceId != id
        ) return@synchronized false

        val model = File(deviceContext.filesDir, "models/$bundle")
        val voice = File(deviceContext.filesDir, "voices/custom/$id")
        if (!File(model, ".complete").isFile ||
            !File(voice, "meta.json").isFile ||
            !File(voice, "reference.wav").isFile ||
            !File(voice, "emb_$bundle.safetensors").isFile ||
            !File(voice, "emb_$bundle.json").isFile
        ) return@synchronized false

        runCatching {
            fingerprintDirectory(model) == manifest.modelFingerprint &&
                sha256(File(voice, "reference.wav")) == manifest.referenceFingerprint &&
                sha256(File(voice, "emb_$bundle.safetensors")) == manifest.embeddingFingerprint
        }.getOrDefault(false)
    }

    private fun snapshotStructureIsPresent(bundle: String, id: String): Boolean {
        if (!bundle.matches(Regex("[A-Za-z0-9._-]{1,80}")) ||
            !id.matches(Regex("[A-Za-z0-9_-]{1,64}"))
        ) return false
        val manifest = runCatching {
            json.decodeFromString(SnapshotManifest.serializer(), manifestFile(bundle).readText())
        }.getOrNull() ?: return false
        if (manifest.format != "pocket-tts-direct-boot" || manifest.version != 1 ||
            manifest.bundle != bundle || manifest.voiceId != id
        ) return false
        val model = File(deviceContext.filesDir, "models/$bundle")
        val voice = File(deviceContext.filesDir, "voices/custom/$id")
        return File(model, ".complete").isFile &&
            File(model, "bundle.json").isFile &&
            File(voice, "meta.json").isFile &&
            File(voice, "reference.wav").isFile &&
            File(voice, "emb_$bundle.safetensors").isFile &&
            File(voice, "emb_$bundle.json").isFile
    }

    private fun manifestFile(bundle: String) =
        File(deviceContext.filesDir, "direct_boot/$bundle.json")

    private fun key(bundle: String): String {
        require(bundle.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "The model ID is invalid." }
        return "boot_voice_$bundle"
    }

    private fun normaliseVoiceId(value: String): String {
        val id = value.removePrefix("c:")
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "The saved voice ID is invalid." }
        return id
    }

    private fun copyDirectory(source: File, destination: File) {
        require(source.isDirectory) { "The selected model folder is missing." }
        val canonicalRoot = source.canonicalFile
        source.walkTopDown().forEach { file ->
            val canonical = file.canonicalFile
            require(canonical.path == canonicalRoot.path ||
                canonical.path.startsWith(canonicalRoot.path + File.separator)
            ) { "The model folder contains a file outside its own directory." }
            val relative = file.relativeTo(source)
            val target = if (relative.path.isEmpty()) destination else File(destination, relative.path)
            if (file.isDirectory) {
                check(target.mkdirs() || target.isDirectory) { "Could not create the boot model folder." }
            } else {
                target.parentFile?.mkdirs()
                file.copyTo(target, overwrite = false)
            }
        }
    }

    private fun move(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        if (!source.renameTo(destination)) {
            throw IOException("Could not safely publish the Direct Boot snapshot.")
        }
    }

    private fun directoryBytes(directory: File): Long =
        directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun fingerprintDirectory(directory: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val root = directory.canonicalFile
        directory.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(directory).path }.forEach { file ->
            val canonical = file.canonicalFile
            require(canonical.path.startsWith(root.path + File.separator)) {
                "The model folder contains a file outside its own directory."
            }
            digest.update(file.relativeTo(directory).path.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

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

    private fun formatMb(bytes: Long): String = "%.1f".format(bytes / (1024.0 * 1024.0))

    companion object {
        private const val MINIMUM_FREE_SPACE_RESERVE = 16L * 1024 * 1024
    }
}
