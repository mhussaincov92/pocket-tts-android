# Public repository baseline

## Source snapshot

- Upstream project: `Glowing-Radiant/pocket-tts-android`
- Upstream URL: https://github.com/Glowing-Radiant/pocket-tts-android
- Original working branch at the time of the clean publication snapshot: `main`
- Upstream starting commit: `401555ac99ee4369933c1fc8aa8427ac69a585f3`
- This public repository begins with a fresh Git history; the private development repository retains its separate history.
- Original application code is MIT-licensed. Model weights, voice assets, and community model exports have separate licences and must be tracked independently.

## Existing application architecture

- `app/` contains the Android application, Compose UI, model and voice stores, and the Android `TextToSpeechService`.
- `core/` is a Kotlin/JVM inference library that can be tested on the desktop.
- The existing inference pipeline uses ONNX Runtime.
- The engine supports INT8/FP32 model selection, configurable thread counts, KV-cache shape patching, streaming audio generation, and cancellation.
- The app currently enables XNNPACK for the Mimi decoder. The inspected engine code does not configure NNAPI or a LiteRT GPU backend.
- Custom voices are stored under Android app-private files. The original `VoiceStore` keeps the reference WAV as the source of truth and caches model-specific speaker embeddings.

## Existing verification

- `./gradlew :core:test` runs the core unit and optional model-backed golden tests.
- `./gradlew :app:assembleDebug` builds the Android debug APK.
- Android instrumentation tests include on-device benchmarking, language checks, and synthesis/service tests.
- The upstream GitHub Actions CI workflow runs the core tests and assembles the debug APK. It does not currently run the Android instrumentation suite.

## Important baseline rule

Do not remove or rewrite the ONNX engine, voice store, or `TextToSpeechService` merely to make an accelerator prototype work. Keep experimental code isolated until it has passed the same functional and audio-quality checks as the baseline.
