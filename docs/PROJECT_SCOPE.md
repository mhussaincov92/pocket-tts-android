# Pocket TTS for Android — project scope

This is an independently maintained community fork based on [Glowing-Radiant/pocket-tts-android](https://github.com/Glowing-Radiant/pocket-tts-android).

The purpose of this repository is to maintain a dependable, accessible, on-device Pocket TTS experience for Android across supported devices.

## Product scope

- Keep the existing Pocket TTS ONNX inference engine and its current supported language-bundle catalogue.
- Do not add new model checkpoints or model families, including the October 2026 18M and 18M REFL variants.
- Do not add LiteRT, GPU or other alternative inference backends.
- Keep the existing Android `TextToSpeechService` so TalkBack, other screen readers, e-book readers and Android apps can use the engine.
- Preserve one-shot voice cloning from a reference recording or imported audio. A typed transcript must never be required.
- Support 1–60 second reference capture/import, defaulting to 20 seconds; keep each model's actual speaker-conditioning limit separately configurable.
- Keep the decoded source recording separate from the processed model reference so users can audition and reprocess it.
- Let users hide built-in preset voices from app screens and Android's advertised TTS voice list without removing the engine's internal fallback.
- Support explicit export and import of portable custom-voice backups with versioned metadata and compatible model-specific speaker embeddings.
- Keep reference recordings, original source audio, generated speech, speaker embeddings and voice profiles on the device. Never upload personal voice data to external services.
- Add opt-in Direct Boot support for a selected saved cloned voice per model/language. Copy only the minimum prepared model/voice data required into device-protected storage; never move or copy the original source recording there.
- Verify normal screen-off system TTS separately from Direct Boot.
- Consider lock-screen media controls for the in-app Reader as a distinct media-session feature, separate from Android system TTS.
- Prioritise reliability, streaming, cancellation, pronunciation, battery use, memory use and accessibility.

## Development boundaries

- Keep the current ONNX engine as the only production inference backend.
- Do not replace the existing engine or change model architecture as part of routine optimisation.
- Use supported physical Android devices for real-world performance and accessibility checks.
- Keep model weights, personal audio, voice profiles, exported voice backups, signing keys and credentials out of Git.
- Keep device-protected storage minimal and explicitly opt-in. The credential-protected copy remains the authoritative voice library.
- Work in small, reviewable changes and retain a known-good build throughout.

This is an independent community fork. It is not affiliated with or endorsed by the original project authors, Kyutai, Google or Motorola.
