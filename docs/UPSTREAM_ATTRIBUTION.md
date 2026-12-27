# Upstream origin and attribution

## Android application origin

This project is an independent fork of **[Glowing-Radiant/pocket-tts-android](https://github.com/Glowing-Radiant/pocket-tts-android)**.

The initial Android application code and architecture in this repository came from that upstream project. The starting source revision recorded when this fork was established is:

`401555ac99ee4369933c1fc8aa8427ac69a585f3`

The current public repository is a clean-history publication of a later maintained fork. Its one-commit publication history is intentional: it avoids exposing the older private development branches and unrelated experiments. The original private development repository retains the longer working history.

This repository does not claim to be the original Android port, nor does it claim authorship of the upstream implementation. The upstream project's copyright and MIT licence notices are retained. Changes maintained in this fork include:

- A configurable 1–20 second maximum for recording or importing voice-reference audio.
- A setting to hide built-in preset voices from the companion UI and Android's advertised TTS voice list, while retaining an internal fallback for speech.
- Portable, versioned `.pocketvoice` custom-voice backups containing the original reference WAV, metadata and cached model-specific speaker embeddings.
- Validation of backup archives and import under a fresh voice ID without overwriting existing voices.

These additions build on the upstream Android app; they do not replace the original contribution.

## Other upstream components and assets

The Android app is built around **[Kyutai Pocket TTS](https://github.com/kyutai-labs/pocket-tts)**. The ONNX export used by the Android app is published by **[KevinAHM](https://huggingface.co/KevinAHM/pocket-tts-onnx)**.

The language catalogue also references community model exports and voice recordings from separate repositories. Their authorship, attribution and licence terms remain separate from the Android application's MIT licence. Consult the model repository and the in-app model credit for the licence applicable to each model and voice asset before redistributing those files.

## Relationship and trademarks

This fork is independently maintained. It is not affiliated with, endorsed by, or an official release of Glowing-Radiant, Kyutai, KevinAHM, or the maintainers of the referenced community model repositories. Names and links are provided for attribution and identification.
