package dev.pockettts.android

import android.app.Application
import android.content.ComponentCallbacks2
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.android.data.VoiceConditioningManager
import dev.pockettts.android.engine.EngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process-wide singletons shared by the TTS service and the UI. */
class PocketApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var prefs: Prefs
        private set
    lateinit var voiceSettings: dev.pockettts.android.data.VoiceSettingsRepository
        private set
    lateinit var voices: VoiceStore
        private set
    lateinit var conditioning: VoiceConditioningManager
        private set
    lateinit var models: ModelStore
        private set
    lateinit var engines: EngineManager
        private set
    val directBoot = dev.pockettts.android.data.DirectBootStore(this)

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        voiceSettings = prefs
        voices = VoiceStore(this)
        conditioning = VoiceConditioningManager(voices)
        models = ModelStore(this, scope) { voices }
        engines = EngineManager(models, voices, prefs, voiceSettings, conditioning)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Do not block Android's main thread while ONNX sessions close. Under running-memory
        // pressure EngineManager drops idle models only, preserving any active screen-reader speech.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            scope.launch(Dispatchers.IO) { engines.trimMemory(level) }
        }
    }

    companion object {
        lateinit var instance: PocketApp
            private set
    }
}
