package dev.pockettts.core

import java.io.File

/** What a voice is conditioned on. */
sealed class VoicePrompt {
    /**
     * Speaker embedding sequence `[frames, dim]` produced by the Mimi encoder (+ speaker
     * projection) from a reference recording. Small, editable, and model-specific.
     */
    class Embedding(val frames: Int, val dim: Int, val data: FloatArray) : VoicePrompt() {
        init { require(data.size == frames * dim) { "Embedding size mismatch: ${data.size} != $frames x $dim" } }

        fun save(file: File, metadata: Map<String, String> = emptyMap()) {
            Safetensors.write(file, mapOf(KEY to RawTensor.ofFloats(longArrayOf(1, frames.toLong(), dim.toLong()), data)), metadata)
        }

        /** Keeps at most [maxFrames] frames (the prompt shares the KV cache with the text and audio). */
        fun truncated(maxFrames: Int): Embedding =
            if (frames <= maxFrames) this else Embedding(maxFrames, dim, data.copyOf(maxFrames * dim))

        companion object {
            const val KEY = "speaker_embedding"

            fun load(file: File): Embedding {
                val t = Safetensors.read(file)[KEY] ?: error("$file has no '$KEY' tensor")
                val dim = t.shape.last().toInt()
                val frames = (t.elementCount / dim).toInt()
                return Embedding(frames, dim, t.floats())
            }
        }
    }

    /**
     * A precomputed transformer state ("model state" safetensors, as exported by
     * `pocket-tts export-voice` and shipped for the predefined voices). Keys look like
     * `transformer.layers.0.self_attn/cache`.
     */
    class State(val tensors: Map<String, RawTensor>) : VoicePrompt() {
        companion object {
            fun load(file: File) = State(Safetensors.read(file))
        }
    }
}
