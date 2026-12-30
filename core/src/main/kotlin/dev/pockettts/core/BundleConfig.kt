package dev.pockettts.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File

/** Sampling head used by a Pocket TTS ONNX bundle. */
enum class FlowType { LSD, DRIFTING }

/** How a recurrent state tensor of an exported ONNX graph is laid out and initialised. */
data class StateEntry(
    val index: Int,
    val inputName: String,
    val outputName: String,
    val module: String,
    val key: String,
    val dtype: String,
    val fill: String,
    val shape: LongArray,
) {
    val elementCount: Long get() = shape.fold(1L) { a, b -> a * b }
}

/** Metadata for both the original Pocket TTS export and graph-oriented manifests. */
data class BundleConfig(
    val bundleName: String,
    val language: String,
    val sampleRate: Int,
    val frameRate: Double,
    val samplesPerFrame: Int,
    val latentDim: Int,
    val conditioningDim: Int,
    val padWithSpacesForShortInputs: Boolean,
    val removeSemicolons: Boolean,
    val recommendedFramesAfterEos: Int?,
    val maxTokenPerChunk: Int,
    val insertBosBeforeVoice: Boolean,
    val bosBeforeVoiceFile: String?,
    val tokenizerFile: String,
    val predefinedVoices: List<String>,
    val flowLmState: List<StateEntry>,
    val mimiState: List<StateEntry>,
    val appendTerminalPunctuation: Boolean = true,
    val eosThreshold: Float? = null,
    val defaultTemperature: Float? = null,
    val lsdSteps: Long? = null,
    val flowType: FlowType = FlowType.LSD,
    val recommendedShortFramesAfterEos: Int? = null,
    val shortPromptMaxWords: Int = 4,
) {
    init {
        require(lsdSteps == null || lsdSteps > 0L) {
            "Model LSD steps must be a positive integer when specified."
        }
        require(recommendedFramesAfterEos == null || recommendedFramesAfterEos >= 0)
        require(recommendedShortFramesAfterEos == null || recommendedShortFramesAfterEos >= 0)
        require(shortPromptMaxWords >= 0)
    }

    /**
     * A dynamic-cache export has no fixed native length. Int.MAX_VALUE acts as an upper bound
     * for the existing cache-sizing policy; EngineManager selects the actual allocation.
     */
    val kvCacheLength: Int
        get() {
            val declared = flowLmState.firstOrNull { it.key == "cache" }?.shape?.getOrNull(2)?.toInt()
            return when {
                declared != null && declared > 0 -> declared
                declared != null && declared < 0 -> Int.MAX_VALUE
                else -> 1000
            }
        }

    fun framesAfterEosFor(text: String): Int? {
        val wordCount = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        return if (recommendedShortFramesAfterEos != null && wordCount <= shortPromptMaxWords) {
            recommendedShortFramesAfterEos
        } else {
            recommendedFramesAfterEos
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        const val OVERRIDES_FILE = "pocket_overrides.json"

        fun load(file: File): BundleConfig {
            val overrides = File(file.parentFile, OVERRIDES_FILE).takeIf { it.exists() }?.readText()
            return parse(file.readText(), overrides)
        }

        fun parse(text: String, overridesJson: String? = null): BundleConfig {
            val base = json.parseToJsonElement(text).jsonObject
            val extra = overridesJson?.let { json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
            val o = JsonObject(base + extra)
            val dims = o.obj("dims")
            val flow = o.obj("flow")
            val eos = o.obj("eos")
            val framesAfterEos = eos?.obj("frames_after_eos")
            val graphs = o.obj("graphs")
            val insertBos = o.bool("insert_bos_before_voice") ?: false
            val flowType = when (flow?.str("type")?.lowercase()) {
                null, "", "lsd" -> FlowType.LSD
                "drifting" -> FlowType.DRIFTING
                else -> error("Unsupported Pocket TTS flow type: ${flow?.str("type")}")
            }
            val legacyLmState = parseManifest(o["flow_lm_state_manifest"])
            val legacyMimiState = parseManifest(o["mimi_state_manifest"])

            return BundleConfig(
                bundleName = o.str("bundle_name") ?: o.str("model") ?: o.str("language") ?: "unknown",
                language = o.str("language") ?: o.str("model") ?: o.str("bundle_name") ?: "unknown",
                sampleRate = o.int("sample_rate") ?: 24000,
                frameRate = o.double("frame_rate") ?: 12.5,
                samplesPerFrame = o.int("samples_per_frame") ?: o.int("frame_size") ?: 1920,
                latentDim = dims?.int("latent") ?: o.int("latent_dim") ?: 32,
                conditioningDim = dims?.int("text_embedding") ?: o.int("conditioning_dim") ?: 1024,
                padWithSpacesForShortInputs = o.bool("pad_with_spaces_for_short_inputs") ?: false,
                removeSemicolons = o.bool("remove_semicolons") ?: false,
                recommendedFramesAfterEos = o.int("model_recommended_frames_after_eos")
                    ?: framesAfterEos?.int("long"),
                maxTokenPerChunk = o.int("max_token_per_chunk") ?: 50,
                insertBosBeforeVoice = insertBos,
                bosBeforeVoiceFile = o.str("bos_before_voice_file")
                    ?: if (insertBos) "bos_before_voice.npy" else null,
                tokenizerFile = o.str("tokenizer_file") ?: "tokenizer.model",
                predefinedVoices = (o["predefined_voices"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                flowLmState = legacyLmState.ifEmpty {
                    parseGraphManifest(graphs?.obj("flow_lm_main"), "flow_lm_main")
                },
                mimiState = legacyMimiState.ifEmpty {
                    parseGraphManifest(graphs?.obj("mimi_decoder"), "mimi_decoder")
                },
                appendTerminalPunctuation = o.bool("append_terminal_punctuation") ?: true,
                eosThreshold = o.double("eos_threshold")?.toFloat()
                    ?: eos?.double("threshold")?.toFloat(),
                defaultTemperature = o.double("default_temperature")?.toFloat()
                    ?: o.double("temperature")?.toFloat(),
                lsdSteps = o.long("lsd_steps"),
                flowType = flowType,
                recommendedShortFramesAfterEos = framesAfterEos?.int("short"),
                shortPromptMaxWords = framesAfterEos?.int("max_short_words") ?: 4,
            )
        }

        private fun parseManifest(e: JsonElement?): List<StateEntry> {
            if (e == null || e is JsonNull) return emptyList()
            return e.jsonArray.mapIndexed { index, item ->
                val m = item.jsonObject
                StateEntry(
                    index = m.int("index") ?: index,
                    inputName = m.str("input_name") ?: error("state entry without input_name"),
                    outputName = m.str("output_name") ?: error("state entry without output_name"),
                    module = m.str("module") ?: "",
                    key = m.str("key") ?: "",
                    dtype = m.str("dtype") ?: "float32",
                    fill = m.str("fill") ?: "zeros",
                    shape = m["shape"]!!.jsonArray.map { (it as JsonPrimitive).longOrNull ?: 0L }.toLongArray(),
                )
            }.sortedBy { it.index }
        }

        /** Parse named graph states while retaining -1 dynamic dimensions. */
        private fun parseGraphManifest(graph: JsonObject?, module: String): List<StateEntry> {
            val states = graph?.get("states") as? JsonArray ?: return emptyList()
            return states.mapIndexed { index, item ->
                val state = item.jsonObject
                val name = state.str("name") ?: error("$module state without a name")
                val output = state.str("output") ?: error("$module state without an output")
                val suffix = name.removePrefix("state_")
                val key = when {
                    suffix.startsWith("cache_") -> "cache"
                    suffix.startsWith("window_") -> "window"
                    suffix.startsWith("convtr_") -> "convtr"
                    suffix.startsWith("conv_") -> "conv"
                    suffix.startsWith("upsample_") -> "upsample"
                    else -> suffix
                }
                StateEntry(
                    index = index,
                    inputName = name,
                    outputName = output,
                    module = module,
                    key = key,
                    dtype = state.str("dtype") ?: "float32",
                    fill = "zeros",
                    shape = state["shape"]?.jsonArray
                        ?.map { (it as JsonPrimitive).longOrNull ?: 0L }?.toLongArray()
                        ?: error("$module state $name without a shape"),
                )
            }
        }

        private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
        private fun JsonObject.prim(k: String): JsonPrimitive? = this[k] as? JsonPrimitive
        private fun JsonObject.str(k: String) = prim(k)?.takeIf { it.isString }?.content
        private fun JsonObject.int(k: String) = prim(k)?.intOrNull
        private fun JsonObject.long(k: String) = prim(k)?.longOrNull
        private fun JsonObject.double(k: String) = prim(k)?.doubleOrNull
        private fun JsonObject.bool(k: String) = prim(k)?.booleanOrNull
    }
}
