# Drifting Pocket TTS ONNX support

## Why this is separate from the existing model path

The existing Android engine consumes the original LSD sampler interface:
c, s, t, x -> flow_dir, and integrates the flow direction over one or more Euler intervals.

The community export of Kyutai's english_18m_refl_2026-10 checkpoint uses a drifting sampler:
c, x -> latent. The Gaussian noise input is already scaled by the square root of temperature,
and the graph returns the latent directly. Supplying LSD time tensors or integrating the output
would be incorrect.

## What this branch adds

- Reads the export's graph-oriented bundle.json state manifests alongside the original app manifest.
- Preserves dynamic KV-cache dimensions and sizes them using the existing per-voice cache policy.
- Reads nested flow.type, model temperature, EOS threshold and short/long EOS-tail defaults.
- Dispatches to the direct drifting sampler for drifting bundles while leaving the existing LSD path unchanged.
- Adds JVM tests for the new manifest and backwards compatibility with the legacy LSD manifest.

## Still required before adding a model to the download catalogue

- Pin the exact Hugging Face model revision and file hashes; do not download from a moving main branch.
- Verify every ONNX graph with the Android ONNX Runtime version used by this app. The published export
  was validated with ONNX Runtime for Web, not this Android build.
- Parse or deliberately replace the export's voices.bin PTVB1 preset-state container. It is not the
  same thing as the app's existing Safetensors voice state or its on-device voice-encoder embedding.
- Run a real-device synthesis comparison for pronunciation, audio quality, time-to-first-audio,
  speed and peak memory.
- Only then add the checkpoint to the app's model picker.

## Attribution and use

The 18.2M checkpoint is Kyutai's model, released under CC BY 4.0. The ONNX conversion is a separate
community export. Preserve both attributions and the model's use policy. Voice cloning still requires
explicit lawful consent; generated audio must not be presented deceptively as a genuine recording.
