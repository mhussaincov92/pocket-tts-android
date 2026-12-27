# Development plan

The goal is a reliable, accessible Pocket TTS Android fork, not a general-purpose model platform.

## 1. Protect the working baseline

- Preserve upstream attribution and the existing ONNX inference engine. This public repository intentionally starts with a clean Git history.
- Keep personal recordings, generated audio, model weights, speaker embeddings, signing material, and credentials out of Git.
- Build the existing application and run the core tests before making inference changes.
- Keep a known-good APK and record the model bundle and runtime used for handset measurements.

## 2. Make voice cloning straightforward

- Support microphone recording and imported audio.
- Let the user select a maximum reference length from 1 to 20 seconds; default to 20 seconds.
- Apply the selected limit consistently to recording and imported audio.
- Accept recordings of at least one second, while explaining that a longer, clean sample usually gives the encoder more useful speech.
- Keep reference audio local and continue cloning directly from audio without requiring a transcript.
- Preserve consent checks and the existing local voice-storage behaviour.
- Let users hide built-in preset voices in the app and Android voice enumeration while retaining the internal TTS fallback.
- Export and import a versioned `.pocketvoice` archive with the reference WAV, voice metadata, and cached model-specific safetensors embeddings.
- Validate archive contents, reject unsupported or oversized files, and import under a new ID without overwriting saved voices.

## 3. Improve the existing engine on supported physical Android devices

- Measure time to first audio, sustained generation speed, memory, thermal behaviour, and battery use.
- Improve streaming, cancellation, audio continuity, and long-utterance reliability without changing the model architecture.
- Keep the Android TTS service and TalkBack behaviour working.
- Use controlled comparisons and repeatable tests; do not treat desktop benchmarks as handset results.

## 4. Regression and accessibility checks

- Run core Kotlin tests and build the debug APK for each code change.
- Test the recording and import limits, short-recording validation, voice saving, and playback.
- Run the dedicated `VoiceFeatureRegressionTest` emulator suite for backup round-trips, malformed/oversized archive rejection, cached-embedding preservation, hidden built-in voice selection, and internal fallback behaviour. Keep this fork-specific suite separate from upstream ONNX, tokenizer, synthesis, and benchmark tests.
- Add UI/service integration coverage for the visible menu and Android voice enumeration when those components are refactored behind testable interfaces.
- Test the Android TTS service with TalkBack and other screen-reader use cases on a physical Android device.
- Keep any test recordings synthetic or appropriately licensed. Never put personal voice recordings in CI or repository files.

## Explicitly out of scope

- Adding the 18M or 18M REFL model.
- Adding further model checkpoints, model families, or alternative inference backends such as LiteRT.
- Replacing the current ONNX pipeline with a different sampler or graph architecture.
- Building a general model-import platform.

The existing supported Pocket TTS bundle catalogue remains as it is. The project is focused on maintaining and improving that working experience.
