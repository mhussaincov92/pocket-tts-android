package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BundleConfigTest {
    @Test
    fun parsesGraphManifestAndDriftingSamplerConfiguration() {
        val config = BundleConfig.parse(
            """
            {
              "format": "pocket-tts-onnx",
              "version": 2,
              "model": "english_18m_refl_2026-10",
              "sample_rate": 24000,
              "frame_rate": 12.5,
              "frame_size": 1920,
              "dims": {
                "latent": 32,
                "conditioning": 64,
                "text_embedding": 512,
                "kv_heads": 8,
                "head_dim": 64,
                "layers": 6
              },
              "flow": { "type": "drifting", "decode_steps": 1 },
              "temperature": 0.3,
              "eos": {
                "threshold": -1.0,
                "min_frames": 6,
                "frames_after_eos": {
                  "max_short_words": 4,
                  "short": 5,
                  "long": 3
                }
              },
              "insert_bos_before_voice": true,
              "predefined_voices": ["alba"],
              "graphs": {
                "flow_lm_main": {
                  "states": [
                    {
                      "name": "state_offset",
                      "output": "out_state_offset",
                      "shape": [1],
                      "dtype": "int64",
                      "dynamic": {}
                    },
                    {
                      "name": "state_cache_0",
                      "output": "out_state_cache_0",
                      "shape": [2, 1, -1, 8, 64],
                      "dtype": "float32",
                      "dynamic": { "2": "cache_len" }
                    }
                  ]
                },
                "mimi_decoder": {
                  "states": [
                    {
                      "name": "state_step",
                      "output": "out_state_step",
                      "shape": [1],
                      "dtype": "int64",
                      "dynamic": {}
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        )

        assertEquals("english_18m_refl_2026-10", config.bundleName)
        assertEquals(FlowType.DRIFTING, config.flowType)
        assertEquals(24000, config.sampleRate)
        assertEquals(1920, config.samplesPerFrame)
        assertEquals(32, config.latentDim)
        assertEquals(512, config.conditioningDim)
        assertEquals(-1f, config.eosThreshold!!, 0f)
        assertEquals(0.3f, config.defaultTemperature!!, 0f)
        assertEquals("bos_before_voice.npy", config.bosBeforeVoiceFile)
        assertEquals(5, config.framesAfterEosFor("Hello there, friend."))
        assertEquals(3, config.framesAfterEosFor("This is a longer sentence with more than four words."))
        assertEquals(Int.MAX_VALUE, config.kvCacheLength)

        val cache = config.flowLmState.single { it.key == "cache" }
        assertEquals("state_cache_0", cache.inputName)
        assertEquals("out_state_cache_0", cache.outputName)
        assertEquals(-1L, cache.shape[2])
        assertEquals("flow_lm_main", cache.module)
        assertEquals("step", config.mimiState.single().key)
    }

    @Test
    fun oldLsdBundlesKeepTheirPreviousDefaults() {
        val config = BundleConfig.parse(
            """
            {
              "bundle_name": "english_2026-04",
              "sample_rate": 24000,
              "frame_rate": 12.5,
              "samples_per_frame": 1920,
              "latent_dim": 32,
              "conditioning_dim": 1024,
              "flow_lm_state_manifest": [
                {
                  "index": 0,
                  "input_name": "state_cache",
                  "output_name": "out_state_cache",
                  "module": "flow_lm",
                  "key": "cache",
                  "dtype": "float32",
                  "fill": "zeros",
                  "shape": [2, 1, 2048, 8, 64]
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals(FlowType.LSD, config.flowType)
        assertEquals(2048, config.kvCacheLength)
        assertEquals(1024, config.conditioningDim)
        assertTrue(config.framesAfterEosFor("Hello there.") == null)
    }

    @Test(expected = IllegalStateException::class)
    fun unknownSamplerTypeIsRejectedRatherThanSilentlyTreatedAsLsd() {
        BundleConfig.parse("""{"flow":{"type":"future_sampler"}}""")
    }
}
