package dev.pockettts.android.engine

import android.util.Log
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.android.data.VoiceSettingsRepository
import dev.pockettts.android.data.VoiceConditioningManager
import dev.pockettts.core.BundleConfig
import dev.pockettts.core.EngineOptions
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.PocketTtsVoiceEncoder
import dev.pockettts.core.Audio
import dev.pockettts.core.VoiceEncodingResult
import dev.pockettts.core.kvCacheLengthForVoicePrompt
import java.io.File
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.SynthesisStats
import dev.pockettts.core.VoicePrompt
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.ceil

/**
 * Owns the loaded models and their conditioned voices. The two most recently used models stay
 * in memory (~250 MB each), so a bilingual user can switch, e.g. English TalkBack and a Hindi
 * article, without reloading. Shared by the system TTS service and the companion app; a new job
 * pre-empts the previous one so a screen reader never waits behind the playground.
 */
class EngineManager(
    private val models: ModelStore,
    private val voices: VoiceStore,
    private val prefs: Prefs,
    private val voiceSettings: VoiceSettingsRepository = prefs,
    private val conditioning: VoiceConditioningManager = VoiceConditioningManager(voices),
) {
    private class Loaded(val engine: PocketTtsEngine) {
        // Access-ordered LRU. Trimming is explicit so an active utterance's KV tensors are never
        // closed merely because another voice was conditioned.
        val voices = LinkedHashMap<String, PocketTtsEngine.ConditionedVoice>(4, 0.75f, true)
    }

    /** Guards [loaded]; never held while a model loads or speaks. */
    private val lock = Any()
    private val loaded = LinkedHashMap<String, Loaded>(4, 0.75f, true)
    /** One lock per model, held while it loads or conditions a voice. */
    private val bundleLocks = ConcurrentHashMap<String, Any>()
    @Volatile private var current: PocketTtsEngine.CancelToken? = null

    /** Prevents a voice's cached tensors being replaced while that same voice is speaking. */
    private val maintenanceLock = ReentrantLock()
    private val maintenanceChanged = maintenanceLock.newCondition()
    /** Serialises maintenance operations while leaving ordinary speech on different voices concurrent. */
    private val maintenanceOperationLock = ReentrantLock()
    /** Session/tensor cleanup runs away from Android's speech callback thread. */
    private val memoryMaintenanceExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pocket-tts-memory-maintenance").apply { isDaemon = true }
    }
    private val activeVoiceUses = HashMap<String, Int>()
    /** Active voice ids per model: the same saved voice can be cached in several languages. */
    private val activeBundleVoiceUses = HashMap<String, MutableMap<String, Int>>()
    private val activeBundleUses = HashMap<String, Int>()
    /** Per-thread nesting lets a protected voice-studio task call normal synthesis without deadlocking. */
    private val bundleUseDepth = ThreadLocal.withInitial { HashMap<String, Int>() }

    private fun enterBundleUse(bundle: String) {
        val depths = bundleUseDepth.get()
        depths[bundle] = (depths[bundle] ?: 0) + 1
    }

    private fun leaveBundleUse(bundle: String) {
        val depths = bundleUseDepth.get()
        val remaining = (depths[bundle] ?: 1) - 1
        if (remaining <= 0) depths.remove(bundle) else depths[bundle] = remaining
        if (depths.isEmpty()) bundleUseDepth.remove()
    }

    private fun alreadyUsingBundleOnThisThread(bundle: String): Boolean =
        (bundleUseDepth.get()[bundle] ?: 0) > 0
    /** The real synthesis tokens, grouped by voice so maintenance can stop system TTS as well as Speak. */
    private val activeVoiceTokens = HashMap<String, MutableSet<PocketTtsEngine.CancelToken>>()
    /** Tokens grouped by model so releasing one language cannot cancel another model's speech. */
    private val activeBundleTokens = HashMap<String, MutableMap<PocketTtsEngine.CancelToken, Int>>()
    private val voicesUnderMaintenance = HashSet<String>()
    private val bundlesUnderMaintenance = HashSet<String>()
    /** Blocks new model work while all loaded/active model sessions are being released. */
    private var allBundlesUnderMaintenance = false
    @Volatile private var pendingMemoryTrimLevel = 0
    /** Tracks nested maintenance calls so a settings update can safely call release(bundle). */
    private val bundleMaintenanceDepth = ThreadLocal.withInitial { HashMap<String, Int>() }

    private fun registerBundleToken(bundle: String, token: PocketTtsEngine.CancelToken) {
        val tokens = activeBundleTokens.getOrPut(bundle) { HashMap() }
        tokens[token] = (tokens[token] ?: 0) + 1
    }

    private fun unregisterBundleToken(bundle: String, token: PocketTtsEngine.CancelToken) {
        activeBundleTokens[bundle]?.let { tokens ->
            val remaining = (tokens[token] ?: 1) - 1
            if (remaining <= 0) tokens.remove(token) else tokens[token] = remaining
            if (tokens.isEmpty()) activeBundleTokens.remove(bundle)
        }
    }

    private fun isBundleMaintenanceOwner(bundle: String): Boolean =
        (bundleMaintenanceDepth.get()[bundle] ?: 0) > 0

    private fun enterBundleMaintenance(bundle: String) {
        val depths = bundleMaintenanceDepth.get()
        depths[bundle] = (depths[bundle] ?: 0) + 1
    }

    private fun leaveBundleMaintenance(bundle: String) {
        val depths = bundleMaintenanceDepth.get()
        val remaining = (depths[bundle] ?: 1) - 1
        if (remaining <= 0) depths.remove(bundle) else depths[bundle] = remaining
        if (depths.isEmpty()) bundleMaintenanceDepth.remove()
    }

    private fun beginVoiceUse(
        voiceId: String,
        bundle: String,
        token: PocketTtsEngine.CancelToken? = null,
    ) = maintenanceLock.withLock {
        while ((allBundlesUnderMaintenance && !alreadyUsingBundleOnThisThread(bundle)) ||
            voiceId in voicesUnderMaintenance ||
            (bundle in bundlesUnderMaintenance && !alreadyUsingBundleOnThisThread(bundle))
        ) {
            try {
                maintenanceChanged.await()
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("Interrupted while waiting for voice maintenance to finish.", interrupted)
            }
        }
        activeVoiceUses[voiceId] = (activeVoiceUses[voiceId] ?: 0) + 1
        val bundleVoices = activeBundleVoiceUses.getOrPut(bundle) { HashMap() }
        bundleVoices[voiceId] = (bundleVoices[voiceId] ?: 0) + 1
        activeBundleUses[bundle] = (activeBundleUses[bundle] ?: 0) + 1
        enterBundleUse(bundle)
        if (token != null) {
            activeVoiceTokens.getOrPut(voiceId) { HashSet() }.add(token)
            registerBundleToken(bundle, token)
        }
    }

    private fun beginBundleUse(bundle: String, token: PocketTtsEngine.CancelToken? = null) =
        maintenanceLock.withLock {
            while ((allBundlesUnderMaintenance && !alreadyUsingBundleOnThisThread(bundle)) ||
                (bundle in bundlesUnderMaintenance && !alreadyUsingBundleOnThisThread(bundle))
            ) {
                try {
                    maintenanceChanged.await()
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IllegalStateException("Interrupted while waiting for model maintenance to finish.", interrupted)
                }
            }
            activeBundleUses[bundle] = (activeBundleUses[bundle] ?: 0) + 1
            enterBundleUse(bundle)
            if (token != null) registerBundleToken(bundle, token)
        }

    private fun endBundleUse(bundle: String, token: PocketTtsEngine.CancelToken? = null) {
        val becameIdle = maintenanceLock.withLock {
            if (token != null) unregisterBundleToken(bundle, token)
            val remaining = (activeBundleUses[bundle] ?: 1) - 1
            if (remaining <= 0) activeBundleUses.remove(bundle) else activeBundleUses[bundle] = remaining
            leaveBundleUse(bundle)
            maintenanceChanged.signalAll()
            remaining <= 0
        }
        if (becameIdle) scheduleMemoryMaintenance(bundle)
    }

    /**
     * Protects model work that is not a saved-voice utterance, such as encoding a new recording
     * or previewing a draft voice. A model-wide settings change waits for this operation too.
     */
    fun <T> withBundleUse(
        bundle: String,
        token: PocketTtsEngine.CancelToken? = null,
        operation: () -> T,
    ): T {
        beginBundleUse(bundle, token)
        try {
            if (token?.isCancelled == true) throw IllegalStateException("Cancelled")
            return operation()
        } finally {
            endBundleUse(bundle, token)
        }
    }

    private fun endVoiceUse(
        voiceId: String,
        bundle: String,
        token: PocketTtsEngine.CancelToken? = null,
    ) {
        val becameIdle = maintenanceLock.withLock {
            if (token != null) {
                activeVoiceTokens[voiceId]?.let { tokens ->
                    tokens.remove(token)
                    if (tokens.isEmpty()) activeVoiceTokens.remove(voiceId)
                }
                unregisterBundleToken(bundle, token)
            }
            val remaining = (activeVoiceUses[voiceId] ?: 1) - 1
            if (remaining <= 0) activeVoiceUses.remove(voiceId) else activeVoiceUses[voiceId] = remaining
            activeBundleVoiceUses[bundle]?.let { bundleVoices ->
                val voiceRemaining = (bundleVoices[voiceId] ?: 1) - 1
                if (voiceRemaining <= 0) bundleVoices.remove(voiceId)
                else bundleVoices[voiceId] = voiceRemaining
                if (bundleVoices.isEmpty()) activeBundleVoiceUses.remove(bundle)
            }
            val bundleRemaining = (activeBundleUses[bundle] ?: 1) - 1
            if (bundleRemaining <= 0) activeBundleUses.remove(bundle) else activeBundleUses[bundle] = bundleRemaining
            leaveBundleUse(bundle)
            maintenanceChanged.signalAll()
            bundleRemaining <= 0
        }
        if (becameIdle) {
            evictIdleVoices(bundle)
            evictIdleModels()
            applyPendingMemoryTrim()
        }
    }

    /**
     * Stops and waits for synthesis using this voice before replacing its audio or embedding.
     * It cancels the actual tokens registered by synthesis, including Android system-TTS requests;
     * it does not assume the app's most recently-created Speak token belongs to this voice.
     * New requests for this same voice wait until [operation] finishes; other voices remain usable.
     */
    fun <T> withVoiceMaintenance(voiceId: String, operation: () -> T): T =
        maintenanceOperationLock.withLock {
            var claimed = false
            try {
                val tokensToCancel = maintenanceLock.withLock {
                    check(voicesUnderMaintenance.add(voiceId)) { "This voice is already being updated." }
                    claimed = true
                    activeVoiceTokens[voiceId]?.toList().orEmpty()
                }
                tokensToCancel.forEach { it.cancel() }
                maintenanceLock.withLock {
                    try {
                        while ((activeVoiceUses[voiceId] ?: 0) > 0) maintenanceChanged.await()
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IllegalStateException("Interrupted while waiting for voice playback to stop.", interrupted)
                    }
                }
                forgetVoice(voiceId)
                operation()
            } finally {
                if (claimed) maintenanceLock.withLock {
                    voicesUnderMaintenance.remove(voiceId)
                    maintenanceChanged.signalAll()
                }
            }
        }

    /**
     * Serialises a model-wide settings/cache change against every active use of that model.
     * Active speech for this model is cancelled; new work for it waits until [operation] finishes.
     */
    fun <T> withBundleMaintenance(bundle: String, operation: () -> T): T {
        if (isBundleMaintenanceOwner(bundle)) {
            enterBundleMaintenance(bundle)
            try {
                return operation()
            } finally {
                leaveBundleMaintenance(bundle)
            }
        }
        return maintenanceOperationLock.withLock {
            var claimed = false
            var entered = false
            try {
                val tokensToCancel = maintenanceLock.withLock {
                    check(bundlesUnderMaintenance.add(bundle)) { "This model is already being updated." }
                    claimed = true
                    activeBundleTokens[bundle]?.keys?.toList().orEmpty()
                }
                tokensToCancel.forEach { it.cancel() }
                maintenanceLock.withLock {
                    try {
                        while ((activeBundleUses[bundle] ?: 0) > 0) maintenanceChanged.await()
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IllegalStateException("Interrupted while waiting for model use to stop.", interrupted)
                    }
                }
                enterBundleMaintenance(bundle)
                entered = true
                operation()
            } finally {
                if (entered) leaveBundleMaintenance(bundle)
                if (claimed) maintenanceLock.withLock {
                    bundlesUnderMaintenance.remove(bundle)
                    maintenanceChanged.signalAll()
                }
            }
        }
    }

    fun isLoaded(bundle: String): Boolean = synchronized(lock) { bundle in loaded }

    private fun bundleLock(bundle: String) = bundleLocks.getOrPut(bundle) { Any() }

    private fun loadedOrNull(bundle: String): Loaded? = synchronized(lock) { loaded[bundle] }

    private fun load(bundle: String): Loaded {
        loadedOrNull(bundle)?.let { return it }
        synchronized(bundleLock(bundle)) {
            loadedOrNull(bundle)?.let { return it }
            require(models.isInstalled(bundle)) { "Model $bundle is not installed" }
            val modelConfig = BundleConfig.load(File(models.dir(bundle), "bundle.json"))
            val maxVoiceFrames = voiceSettings.conditioningMaxFrames(bundle, modelConfig.frameRate)
            // Size the transformer's KV cache for this model's selected conditioning duration.
            // Short-reference users do not pay the memory cost of a 60-second prompt; longer
            // prompts use adaptive text chunking if the ONNX export caps the cache size.
            val bosFrames = if (modelConfig.insertBosBeforeVoice) 1 else 0
            val kvCacheLength = kvCacheLengthForVoicePrompt(
                nativeKvCacheLength = modelConfig.kvCacheLength,
                maxVoiceFrames = maxVoiceFrames,
                bosFrames = bosFrames,
                maxTokensPerChunk = modelConfig.maxTokenPerChunk,
                frameRate = modelConfig.frameRate,
            )
            val opts = EngineOptions(
                maxVoiceFrames = maxVoiceFrames,
                kvCacheLength = kvCacheLength,
                lmThreads = prefs.lmThreads.coerceIn(1, 8),
                decoderThreads = 2,
                decoderPrecision = if (prefs.int8Decoder) EngineOptions.Precision.INT8 else EngineOptions.Precision.FP32,
                // Measured on a Snapdragon 7s Gen 3: XNNPACK cuts decoder time ~20%.
                decoderXnnpack = true,
            )
            val e = PocketTtsEngine(models.dir(bundle), opts)
            Log.i(TAG, "Loaded $bundle in ${e.loadMs} ms")
            val l = Loaded(e)
            // The caller holds an active bundle-use guard, so this engine is protected while
            // loading. Existing active models may temporarily take us above the cache target.
            // Idle models are evicted when a bundle-use guard next finishes.
            synchronized(lock) { loaded[bundle] = l }
            return l
        }
    }

    /** Prepares a voice without allowing its cached tensors to be replaced mid-load. */
    fun warmVoice(bundle: String, voiceId: String) {
        beginVoiceUse(voiceId, bundle)
        try {
            voice(bundle, voiceId)
        } finally {
            endVoiceUse(voiceId, bundle)
        }
    }

    /** Loads (or returns) the engine of [bundle]. Blocking: call off the main thread. */
    fun engine(bundle: String): PocketTtsEngine = load(bundle).engine

    /**
     * Creates a speaker embedding with only the model's Mimi encoder loaded. The full speech
     * stack is released first to reduce peak memory while cloning; new speech waits until encoding
     * finishes, then reloads the normal engine when needed.
     */
    fun encodeVoice(
        bundle: String,
        audio: Audio,
        maxSeconds: Double,
        maxFrames: Int,
        token: PocketTtsEngine.CancelToken? = null,
    ): VoiceEncodingResult = withBundleMaintenance(bundle) {
        require(models.isInstalled(bundle)) { "Model $bundle is not installed" }
        check(token?.isCancelled != true) { "Cancelled" }
        val victim = synchronized(lock) { loaded.remove(bundle) }
        victim?.let(::closeLoaded)
        check(token?.isCancelled != true) { "Cancelled" }
        PocketTtsVoiceEncoder(models.dir(bundle), prefs.lmThreads.coerceIn(1, 2)).use { encoder ->
            val result = encoder.encodeVoiceWithInfo(audio, maxSeconds, maxFrames)
            check(token?.isCancelled != true) { "Cancelled" }
            result
        }
    }

    /** Conditions (or returns the cached) voice [voiceId] for [bundle]. Blocking. */
    fun voice(bundle: String, voiceId: String): PocketTtsEngine.ConditionedVoice {
        val l = load(bundle)
        synchronized(lock) { l.voices[voiceId] }?.let { return it }
        synchronized(bundleLock(bundle)) {
            synchronized(lock) { l.voices[voiceId] }?.let { return it }
            val eng = l.engine
            val prompt: VoicePrompt = when {
                voiceId.startsWith("b:") -> {
                    val key = voiceId.removePrefix("b:")
                    val f = voices.builtinFile(bundle, key)
                    when {
                        f.exists() -> VoicePrompt.State.load(f)
                        voices.builtinClip(bundle, key) != null -> conditioning.builtinClipEmbedding(
                            bundle, key, eng,
                            useCache = voiceSettings.conditioningCacheEnabled(bundle),
                        )
                        else -> error("Voice $key is not downloaded for $bundle")
                    }
                }
                voiceId.startsWith("c:") -> conditioning.customEmbedding(
                    voiceId.removePrefix("c:"), bundle, eng,
                    useCache = voiceSettings.conditioningCacheEnabled(bundle),
                )
                else -> error("Unknown voice $voiceId")
            }
            val t0 = System.nanoTime()
            val cv = eng.conditionVoice(prompt)
            Log.i(TAG, "Conditioned $voiceId for $bundle in ${(System.nanoTime() - t0) / 1_000_000} ms")
            synchronized(lock) { l.voices[voiceId] = cv }
            evictIdleVoices(bundle)
            return cv
        }
    }

    /**
     * Explicitly regenerates a custom voice embedding and replaces its in-memory conditioned state.
     * Call from a worker thread: encoder inference can take noticeable time on a phone.
     */
    fun recondition(bundle: String, voiceId: String) {
        require(voiceId.startsWith("c:")) { "Only saved custom voices can be reconditioned." }
        withVoiceMaintenance(voiceId) {
            // Acquire the model-use guard only after the maintenance-operation lock. Reversing
            // this order lets a model-wide update wait on this use while this call waits on it.
            withBundleUse(bundle) {
                val loadedModel = load(bundle)
                synchronized(bundleLock(bundle)) {
                    synchronized(lock) { loadedModel.voices.remove(voiceId)?.close() }
                    val embedding = conditioning.customEmbedding(
                        voiceId.removePrefix("c:"), bundle, loadedModel.engine,
                        useCache = voiceSettings.conditioningCacheEnabled(bundle),
                        forceRebuild = true,
                    )
                    val conditioned = loadedModel.engine.conditionVoice(embedding)
                    synchronized(lock) { loadedModel.voices[voiceId] = conditioned }
                }
            }
        }
    }

    /** Condition an ad-hoc prompt (previews while creating a voice). Caller must close it. */
    fun conditionTransient(bundle: String, prompt: VoicePrompt): PocketTtsEngine.ConditionedVoice =
        withBundleUse(bundle) { engine(bundle).conditionVoice(prompt) }

    /** Drops the cached state of a voice in every loaded model, e.g. after it was deleted. */
    fun forgetVoice(voiceId: String) = synchronized(lock) {
        loaded.values.forEach { it.voices.remove(voiceId)?.close() }
    }

    /** Picks the voice to use for [bundle]: [requested] if usable, else the default, else any. */
    fun resolveVoice(bundle: String, requested: String?): String? {
        if (requested != null && voices.exists(bundle, requested)) return requested
        val saved = prefs.defaultVoice(bundle)?.takeIf { voices.exists(bundle, it) }
        if (saved != null && (prefs.showBuiltinVoices || saved.startsWith("c:"))) return saved
        if (!prefs.showBuiltinVoices) {
            voices.voicesFor(bundle, includeBuiltins = false).firstOrNull()?.id?.let { return it }
        }
        val def = "b:" + Catalog.defaultVoiceFor(bundle)
        if (voices.exists(bundle, def)) return def
        return voices.voicesFor(bundle, includeBuiltins = prefs.showBuiltinVoices).firstOrNull()?.id
            ?: def.takeIf { voices.exists(bundle, it) }
            ?: voices.voicesFor(bundle, includeBuiltins = true).firstOrNull()?.id
    }

    /** Starts a job, cancelling whatever was speaking before. */
    @Synchronized
    fun newJob(): PocketTtsEngine.CancelToken {
        val t = PocketTtsEngine.CancelToken()
        current?.cancel()
        current = t
        return t
    }

    @Synchronized
    fun cancelCurrent() { current?.cancel() }

    fun synthesize(
        bundle: String,
        voiceId: String,
        text: String,
        params: SynthesisParams,
        token: PocketTtsEngine.CancelToken,
        onAudio: (FloatArray) -> Unit,
    ): SynthesisStats {
        beginVoiceUse(voiceId, bundle, token)
        try {
            if (token.isCancelled) return SynthesisStats(0, 0, 0.0, -1, 0, true)
            val v = voice(bundle, voiceId)
            if (token.isCancelled) return SynthesisStats(0, 0, 0.0, -1, 0, true)
            return v.engine.synthesize(text, v, params, token, onAudio = onAudio)
        } finally {
            endVoiceUse(voiceId, bundle, token)
        }
    }

    /** Unloads one model, or all of them (settings changed, model deleted, memory pressure). */
    fun release(bundle: String? = null) {
        if (bundle == null) {
            // Establish a process-wide barrier first, so a warm-up or new utterance cannot start
            // on a model that was missed by a snapshot of the loaded-model map.
            cancelCurrent()
            maintenanceOperationLock.withLock {
                var claimed = false
                try {
                    val tokensToCancel = maintenanceLock.withLock {
                        check(!allBundlesUnderMaintenance) { "All models are already being released." }
                        allBundlesUnderMaintenance = true
                        claimed = true
                        activeBundleTokens.values.flatMap { it.keys }.distinct()
                    }
                    tokensToCancel.forEach { it.cancel() }
                    maintenanceLock.withLock {
                        try {
                            while (activeBundleUses.values.any { it > 0 }) maintenanceChanged.await()
                        } catch (interrupted: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw IllegalStateException("Interrupted while waiting for model use to stop.", interrupted)
                        }
                    }
                    val victims = synchronized(lock) {
                        loaded.values.toList().also { loaded.clear() }
                    }
                    victims.forEach(::closeLoaded)
                } finally {
                    if (claimed) maintenanceLock.withLock {
                        allBundlesUnderMaintenance = false
                        maintenanceChanged.signalAll()
                    }
                }
            }
            return
        }
        withBundleMaintenance(bundle) {
            val victim = synchronized(lock) { loaded.remove(bundle) }
            victim?.let(::closeLoaded)
        }
    }

    /**
     * Reacts to genuine running-memory pressure without interrupting active speech. A low warning
     * releases one idle least-recently-used model; a critical warning releases every idle model.
     */
    fun trimMemory(level: Int) {
        // UI_HIDDEN (20) only means the activity disappeared; it is not a memory-pressure signal.
        // Ignore that notification so the screen-reader service can keep its warmed model.
        val severity = when {
            level == TRIM_MEMORY_RUNNING_LOW -> 1
            level == TRIM_MEMORY_RUNNING_CRITICAL -> 2
            level >= TRIM_MEMORY_BACKGROUND -> 2
            else -> return
        }
        val requestedLevel = if (severity == 1) TRIM_MEMORY_RUNNING_LOW else TRIM_MEMORY_RUNNING_CRITICAL
        maintenanceLock.withLock {
            pendingMemoryTrimLevel = maxOf(pendingMemoryTrimLevel, requestedLevel)
        }
        applyPendingMemoryTrim()
    }

    /** Retries a deferred trim when a previously busy model becomes idle. */
    private fun applyPendingMemoryTrim() {
        val level = maintenanceLock.withLock { pendingMemoryTrimLevel }
        if (level == 0) return
        val loadedBundles = synchronized(lock) { loaded.keys.toList() }
        val idle = maintenanceLock.withLock {
            loadedBundles.filter { (activeBundleUses[it] ?: 0) == 0 && it !in bundlesUnderMaintenance }
        }
        val targets = if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            idle
        } else {
            idle.take(1)
        }
        targets.forEach { releaseIfIdle(it) }
        maintenanceLock.withLock {
            val hasActiveModels =
                activeBundleUses.values.any { it > 0 } || bundlesUnderMaintenance.isNotEmpty()
            if (!hasActiveModels && pendingMemoryTrimLevel == level) pendingMemoryTrimLevel = 0
        }
    }

    /** Marks an idle model unavailable before closing it, so a new request waits and reloads cleanly. */
    private fun releaseIfIdle(bundle: String) {
        maintenanceOperationLock.withLock {
            val claimed = maintenanceLock.withLock {
                if ((activeBundleUses[bundle] ?: 0) != 0 || !bundlesUnderMaintenance.add(bundle)) {
                    false
                } else true
            }
            if (!claimed) return
            try {
                val victim = synchronized(lock) { loaded.remove(bundle) }
                victim?.let(::closeLoaded)
            } finally {
                maintenanceLock.withLock {
                    bundlesUnderMaintenance.remove(bundle)
                    maintenanceChanged.signalAll()
                }
            }
        }
    }

    /** Schedules potentially slow native-session/tensor cleanup away from TTS callbacks. */
    private fun scheduleMemoryMaintenance(bundle: String) {
        memoryMaintenanceExecutor.execute {
            evictIdleVoices(bundle)
            evictIdleModels()
            applyPendingMemoryTrim()
        }
    }

    /**
     * Keeps the most recently used three conditioned voices when possible, but never closes a
     * voice whose KV cache is being used by an active utterance. Busy caches may temporarily
     * exceed the target and are trimmed when the utterance finishes.
     */
    private fun evictIdleVoices(bundle: String) {
        val toClose = maintenanceLock.withLock {
            val activeVoiceIds = activeBundleVoiceUses[bundle]?.filterValues { it > 0 }?.keys.orEmpty()
            synchronized(lock) {
                val model = loaded[bundle] ?: return@withLock emptyList()
                val removed = ArrayList<PocketTtsEngine.ConditionedVoice>()
                while (model.voices.size > MAX_VOICES) {
                    val candidate = model.voices.keys.firstOrNull { it !in activeVoiceIds } ?: break
                    model.voices.remove(candidate)?.let(removed::add)
                }
                removed
            }
        }
        toClose.forEach { it.close() }
    }

    /**
     * Enforces the two-model cache target without evicting a model during synthesis, encoding,
     * warm-up or draft preview. If every loaded model is busy, temporary overflow is safer than
     * closing an active ONNX encoder/session.
     */
    private fun evictIdleModels() {
        maintenanceOperationLock.withLock {
            while (true) {
                val candidate = maintenanceLock.withLock {
                    val keys = synchronized(lock) { loaded.keys.toList() }
                    if (keys.size <= MAX_ENGINES) null
                    else keys.firstOrNull {
                        (activeBundleUses[it] ?: 0) == 0 && it !in bundlesUnderMaintenance
                    }?.also { bundlesUnderMaintenance.add(it) }
                } ?: break
                try {
                    val victim = synchronized(lock) { loaded.remove(candidate) }
                    victim?.let(::closeLoaded)
                } finally {
                    maintenanceLock.withLock {
                        bundlesUnderMaintenance.remove(candidate)
                        maintenanceChanged.signalAll()
                    }
                }
            }
        }
    }

    private fun closeLoaded(l: Loaded) {
        // Engine.close() takes the engine's synthesis/conditioning lock and waits for an
        // in-flight ONNX operation to finish. Close conditioned voice tensors only afterwards;
        // closing them first can race with synthesis still reading their KV-cache tensors.
        l.engine.close()
        synchronized(lock) { l.voices.values.toList().also { l.voices.clear() } }.forEach { it.close() }
    }

    companion object {
        private const val TAG = "EngineManager"
        private const val MAX_VOICES = 3
        private const val MAX_ENGINES = 2
        // Android ComponentCallbacks2 memory-trim levels.
        private const val TRIM_MEMORY_RUNNING_LOW = 10
        private const val TRIM_MEMORY_RUNNING_CRITICAL = 15
        private const val TRIM_MEMORY_BACKGROUND = 40
    }
}
