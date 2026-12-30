# Architecture decisions

## D001 — keep the existing Pocket TTS ONNX engine

The current ONNX inference engine is the only production backend. Optimisation work must preserve its existing model and execution path.

## D002 — do not expand the model catalogue

Keep the currently supported Pocket TTS language bundles. Do not add new model checkpoints or model families, including the October 2026 18M and 18M REFL variants.

## D003 — no alternative inference backend

LiteRT, GPU-specific inference and other backend experiments are out of scope for this project.

## D004 — preserve audio-prompt voice cloning

A reference audio recording remains sufficient to create a custom voice. A typed transcript is not required.

## D005 — reference capture/import is configurable from 1 to 60 seconds

The voice creation workflow allows a maximum capture/import duration from 1 to 60 seconds, defaulting to 20 seconds. The model-specific conditioning duration is a separate setting. The clone pipeline accepts at least one second of usable speech.

## D006 — private audio and voice data stay on-device

Personal source recordings, processed reference audio, generated speech, speaker embeddings and voice profiles are private local data. They must not be uploaded to GitHub, model hosts, analytics or external inference services.

## D007 — accessibility and reliability come first

Preserve Android `TextToSpeechService`, TalkBack compatibility, streaming, cancellation and reliable use on supported physical Android devices. Prefer small, testable improvements over unrelated model features.

## D008 — built-in voices can be hidden without removing the fallback

A user preference controls whether preset voices appear in the companion app and Android's advertised TTS voice list. Hiding them must not delete the files or prevent the TTS engine from using an internal fallback when no custom voice is available.

## D009 — custom voices have a portable backup format

Export and import use a versioned `.pocketvoice` archive. It contains the processed reference audio, the original source when available, voice metadata and cached model-specific speaker embeddings in safetensors format. Import validates the archive and creates a new local voice ID; it never overwrites an existing voice. Backups leave the device only through an explicit user action.

## D010 — Direct Boot voice use is explicit and minimal

Direct Boot is an opt-in for a saved custom clone, with at most one selected voice per model/language. Enabling it creates a verified copy of the required model and minimum prepared voice data in device-protected storage. It never moves or copies the original decoded recording, unrelated voices or voice backups. Credential-protected storage remains authoritative. The TTS service must not be marked Direct-Boot-aware until the pre-unlock runtime and post-unlock transition are fully implemented and tested.

## D011 — system TTS, screen-off playback and Reader controls are separate

Android system TTS continues to use the platform synthesis callback. Screen-off playback is verified independently. Lock-screen Play/Pause/Resume/Skip/Stop controls, if added, belong to a separate in-app Reader media session and must not be conflated with the TTS engine or Direct Boot.
