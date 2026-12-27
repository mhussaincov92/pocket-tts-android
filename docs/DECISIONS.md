# Architecture decisions

## D001 — keep the existing Pocket TTS ONNX engine

The current ONNX inference engine is the only production backend. Optimisation work must preserve its existing model and execution path.

## D002 — do not expand the model catalogue

Keep the currently supported Pocket TTS language bundles. Do not add new model checkpoints or model families, including the October 2026 18M and 18M REFL variants.

## D003 — no alternative inference backend

LiteRT, GPU-specific inference, and other backend experiments are out of scope for this project.

## D004 — preserve audio-prompt voice cloning

A reference audio recording remains sufficient to create a custom voice. A typed transcript is not required.

## D005 — reference length is configurable from 1 to 20 seconds

The voice creation screen offers a maximum reference length from 1 to 20 seconds, defaulting to 20 seconds. The same limit applies to microphone recording and imported audio. The clone pipeline accepts at least one second of usable speech.

## D006 — private audio and voice data stay on-device

Personal reference audio, generated speech, speaker embeddings, and voice profiles are private local data. They must not be uploaded to GitHub, model hosts, analytics, or external inference services.

## D007 — accessibility and reliability come first

Preserve Android `TextToSpeechService`, TalkBack compatibility, streaming, cancellation, and reliable use on supported physical Android devices. Prefer small, testable improvements over new features.

## D008 — built-in voices can be hidden without removing the fallback

A user preference controls whether preset voices appear in the companion app and Android's advertised TTS voice list. Hiding them must not delete the files or prevent the TTS engine from using an internal fallback when no custom voice is available.

## D009 — custom voices have a portable backup format

Export and import use a versioned `.pocketvoice` archive. It contains the original reference WAV, voice metadata, and cached model-specific speaker embeddings in safetensors format. Import validates the archive and creates a new local voice ID; it never overwrites an existing voice. Backups leave the device only through an explicit user action.
