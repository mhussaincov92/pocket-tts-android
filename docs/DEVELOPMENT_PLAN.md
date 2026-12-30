# Development plan

The goal is a reliable, accessible Pocket TTS Android fork, not a general-purpose model platform.

## 1. Protect the working baseline

- Preserve upstream attribution and the existing ONNX inference engine.
- Keep personal recordings, generated audio, model weights, speaker embeddings, signing material and credentials out of Git.
- Keep CI build safeguards and repeatable emulator coverage. Do not treat a successful APK assembly as proof of real speech quality.
- Keep a known-good APK and record the model bundle and runtime used for handset measurements.
- Keep the Moto G55 as final physical-device acceptance only; do not use it for repeated development installs, wipes or data-changing experiments without explicit approval.

## 2. Voice creation and library — current implementation

- Support recording, importing audio and creating an editable copy of a Kyutai reference.
- Allow a reference capture/import duration from 1 to 60 seconds, defaulting to 20 seconds. The actual encoder conditioning duration is separately configurable per model.
- Preserve the decoded source recording separately from the processed model-ready reference. Older voices without a preserved source remain usable but cannot be reprocessed from a source that no longer exists.
- Keep consent checks, local storage, versioned `.pocketvoice` backups, model-specific embeddings and strict archive validation.
- Keep built-in preset visibility separate from the engine's internal fallback.
- Maintain TalkBack/SandFly labels, explanations, focus order and accessible error/progress feedback across the voice workflow.

## 3. Background and boot behaviour — next feature work

### 3a. Screen-off system TTS

- Preserve Android's existing `TextToSpeechService` playback callback.
- Verify speech started while the screen is locked and speech continuing when the screen turns off.
- Do not add an app-managed wake lock or foreground service without a reproduced device failure and a narrowly justified design.
- Complete the emulator checks first, then the physical Moto G55 acceptance checklist in `docs/SCREEN_OFF_TTS_ACCEPTANCE.md`.

### 3b. Opt-in Direct Boot cloned voice

- **Storage foundation started:** `DirectBootStore` can stage a complete selected model plus the validated minimal voice payload in device-protected storage. `VoiceStore.directBootPayload()` rejects missing/stale embeddings and excludes the original recording. This is not yet exposed in the UI or used by the TTS runtime.
- Add an explicit per-custom-voice opt-in, with at most one selected boot clone for each model/language.
- Copy—not move—the complete required model and the selected clone's validated processed reference/embedding into device-protected storage.
- Keep the original decoded recording, unrelated voices, voice backups and normal app preferences in credential-protected storage.
- Store only the minimum boot selection and data needed before first unlock.
- Make the pre-unlock TTS runtime use only device-protected files. Add a safe post-unlock transition back to normal storage.
- Do not mark the TTS service Direct-Boot-aware until startup, warm-up, language/voice resolution, synthesis, failure and unlock-transition paths are all covered.
- The design and acceptance contract are in `docs/DIRECT_BOOT_DESIGN.md`.

### 3c. In-app Reader lock-screen controls

- Treat Play, Pause, Resume, Skip and Stop controls as a separate media-session feature for the in-app Reader.
- Do not confuse these controls with the system TTS service, screen-off playback or Direct Boot.
- Keep the system TTS service usable by TalkBack/SandFly regardless of whether the Reader is running.

## 4. Runtime reliability and performance

- Measure time to first audio, sustained generation speed, memory, thermal behaviour and battery use on supported physical Android devices.
- Improve streaming, cancellation, audio continuity, pronunciation and long-utterance reliability without changing the supported model architecture.
- Keep model and voice cache eviction safe around active inference.
- Do not treat desktop benchmarks or an emulator as physical-device performance measurements.

## 5. Verification strategy

- Complete each feature coherently—including data flow, accessible UI, failure handling, recovery and documentation—before its comprehensive test campaign.
- Keep routine CI build safeguards running as changes are made. Defer broad adversarial and lifecycle testing until the feature tranche is complete.
- Then test voice creation/import/export/restore, malformed backups, storage exhaustion, interrupted operations, cache invalidation and recovery.
- For Direct Boot, test locked boot, before-first-unlock speech, multiple selected languages, invalid/missing snapshots, model changes, disable/removal, first unlock and subsequent ordinary screen locks.
- Test service lifecycle, cancellation, memory pressure, screen-off playback and TalkBack/SandFly accessibility.
- Keep test audio synthetic or appropriately licensed. Never put personal recordings in CI or repository files.
- Finish with physical-device acceptance on the Moto G55 only after emulator coverage passes and only with explicit approval for device changes.

## Explicitly out of scope

- Adding the 18M or 18M REFL model.
- Adding further model checkpoints, model families or alternative inference backends such as LiteRT.
- Replacing the current ONNX pipeline with a different production sampler or graph architecture.
- Building a general model-import platform.

The existing supported Pocket TTS bundle catalogue remains as it is. The project is focused on maintaining and improving that working experience.
