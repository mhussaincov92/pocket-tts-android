# Pocket TTS for Android — project scope

This is an independently maintained community fork based on [Glowing-Radiant/pocket-tts-android](https://github.com/Glowing-Radiant/pocket-tts-android).

The purpose of this repository is to maintain a dependable, accessible, on-device Pocket TTS experience for Android across supported devices.

## Product scope

- Keep the existing Pocket TTS ONNX inference engine and its current supported language-bundle catalogue.
- Do not add new model checkpoints or model families, including the October 2026 18M and 18M REFL variants.
- Do not add LiteRT, GPU, or other alternative inference backends.
- Keep the existing Android `TextToSpeechService` so TalkBack, other screen readers, e-book readers, and Android apps can use the engine.
- Preserve one-shot voice cloning from a reference recording or imported audio. A typed transcript must never be required.
- Let the user choose a reference length from 1 to 20 seconds, defaulting to 20 seconds.
- Let users hide built-in preset voices from app screens and Android's advertised TTS voice list without removing the engine's internal fallback.
- Support explicit export and import of portable custom-voice backups containing the source WAV, metadata, and compatible model-specific speaker-embedding safetensors.
- Keep reference recordings, generated speech, speaker embeddings, and voice profiles on the device. Never upload personal voice data to external services.
- Prioritise reliability, streaming, cancellation, pronunciation, battery use, memory use, and accessibility over adding more features.

## Development boundaries

- Keep the current ONNX engine as the only production inference backend.
- Do not replace the existing engine or change model architecture as part of routine optimisation.
- Use supported physical Android devices for real-world performance and accessibility checks.
- Keep model weights, personal audio, voice profiles, exported voice backups, signing keys, and credentials out of Git.
- Work in small, reviewable changes and retain a known-good build throughout.

This is an independent community fork. It is not affiliated with or endorsed by the original project authors, Kyutai, Google, or Motorola.
