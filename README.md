# Pocket TTS for Android

This repository is an independent fork of [Glowing-Radiant's Pocket TTS for Android](https://github.com/Glowing-Radiant/pocket-tts-android). It builds on that project's implementation and retains its MIT licence and notices; changes made in this fork are maintained separately. It is not affiliated with or endorsed by Kyutai or the original project maintainers.

## Project origin and attribution

This Android application is derived from [Glowing-Radiant's open-source Pocket TTS for Android project](https://github.com/Glowing-Radiant/pocket-tts-android). The initial Android application source in this fork came from that repository; the starting upstream source revision recorded for this copy is `401555ac99ee4369933c1fc8aa8427ac69a585f3`.

This repository is **not the original Android port** and does not claim authorship of the upstream implementation. It retains the upstream MIT licence and notices. This public repository is a clean-history publication of a later maintained fork; the original private development repository retains the longer working history.

Changes maintained in this fork include the configurable 1–60 second voice-reference capture/import limit, hiding built-in presets while retaining an internal speech fallback, portable `.pocketvoice` custom-voice backups, and archive validation for safe import. These changes build on the upstream Android application rather than replacing or erasing its contribution.

The underlying Pocket TTS model is by [Kyutai](https://github.com/kyutai-labs/pocket-tts); the Android ONNX model export is by [KevinAHM](https://huggingface.co/KevinAHM/pocket-tts-onnx). Model weights, bundled voice assets, and third-party model exports retain their own attribution and licence terms. See [UPSTREAM_ATTRIBUTION.md](docs/UPSTREAM_ATTRIBUTION.md).

An unofficial, fully on-device Android port of [Kyutai's Pocket TTS](https://github.com/kyutai-labs/pocket-tts):

* **A system text-to-speech engine**: pick it in *Settings → Accessibility → Text-to-speech output* and
  TalkBack, other screen readers, e-book readers and any app using `TextToSpeech` speak with it.
  It streams audio, so speech starts after a couple of 80 ms frames. It honours the speech rate and
  pitch that TalkBack sends, using a pitch-preserving time stretch, and it exposes every voice as an
  Android `Voice`.
* **A companion app** for playing with the model:
  * **Speak**: a playground for generation settings, including temperature, optional custom LSD
    steps, end-of-speech threshold and padding, minimum frames before ending, noise clamp, random
    seed, text chunk size, first audio packet size, decoder batch size, speed and pitch. Model
    defaults remain available for optional overrides. Every advanced setting has plain-language
    help and a screen-reader label. LSD overrides accept any positive signed 64-bit integer up to
    9,223,372,036,854,775,807. There is no smaller app-imposed ceiling, but very high values can
    make generation extraordinarily slow and exceed useful Float32 sampler-time precision.
  * **Voices**: the 27 Kyutai voices (downloaded on demand) plus your own voices:
    * **Record**: choose a capture limit from 1 to 60 seconds (20 seconds by default). The original decoded recording is retained separately from the processed model reference. Consent is required.
    * **Import**: choose audio from any supported file; only the selected first 1–60 seconds are decoded and retained as the source, then processed into a separate model reference. The decoder downmixes straight into a bounded mono buffer rather than keeping a second full interleaved audio copy in memory. Decoding can be cancelled.
    * **Prepare a reference**: choose Original, Clean or Enhanced as a starting point, then edit silence trimming, silence threshold and padding, peak or average-RMS normalisation, lightweight noise gating and gentle enhancement independently. These settings are shared across models because each saved voice has one prepared reference recording. They do not alter existing voices until you choose to reprocess one from its preserved source.
    * **Conditioning**: each model has its own maximum encoder duration (1–60 seconds; 16 seconds by default), converted using that model's actual frame rate and rounded up to a complete frame. When the selected recording is longer than the current model limit, the clone dialog offers an accessible **Use all N seconds for cloning** action. It explains that increasing the limit may take longer and use more memory, then stops speech using that model, clears derived embedding caches and applies the new setting. You can also change the limit under Voice preparation and conditioning settings. Cache reuse checks the source audio, encoder and saved tensor identity.
    * **Longer-reference handling**: the encoder reports the actual duration it receives. The clone encoder is loaded on its own while a voice is created; the full text-generation, transformer and decoder sessions are released first to reduce peak memory. The transformer cache is sized for the selected conditioning duration, up to the model export's native limit. If that cache is still tight, Pocket TTS reduces the text chunk size enough to leave room for the voice and generated audio rather than silently cutting the utterance short. If the encoder reports a memory-allocation failure, the app retries with progressively shorter samples (45, 30, 20, 15, 10, then 5 seconds where applicable). The review screen announces the actual shorter duration and keeps the complete selected original recording so it can be reprocessed later.
    * **Processing limits**: noise reduction is a simple gate, not studio denoising, and can soften quiet syllables. Enhancement is a gentle high-pass filter and compressor, not AI voice restoration, and may change vocal tone. Original skips optional cleanup but still converts audio to the mono 24 kHz format required by the model.
    * **Kyutai library**: clone the public source clip of a built-in voice to create an editable
      custom voice.
    * New voice creation stays focused on recording a person's voice, importing a recording, or
      making an editable copy of a Kyutai reference. Experimental Blend and Remix creation have
      been removed; previously saved Blend and Remix voices remain usable and their backups remain
      importable.
    * Star a voice to make it the system default for that language.
    * Hide built-in preset voices from the app and Android's advertised TTS voice list; the engine keeps an internal fallback.
    * Export a **Pocket Voice backup** and import it later. Version-3 backups retain the decoded source recording and processed reference when available, plus voice details, model-specific speaker-embedding files and verified cache-identity metadata. Version-1 and version-2 backups remain importable; older cached embeddings without identity metadata are rebuilt safely on first use. Imported media is decoded to mono audio by Android before the app processes it. Older saved voices and legacy backups only have the processed reference, so they are not labelled as having an untouched source recording.
      These are this Android app's encoder embeddings; they are not interchangeable with the full transformer-state files produced by Kyutai's Python `pocket-tts export-voice` command.
  * **Models**: download or delete language models. See the table below.
  * **Settings**: system speech-generation temperature, custom sampler and stopping controls,
    text chunking, first packet and decoder batch sizes, consistent delivery (seeded by the text),
    screen-reader speed, transformer threads, decoder precision, and a link to Android's system
    TTS settings. Optional values can be left at the model/engine default. Custom LSD values accept
    any positive signed 64-bit integer; high values can take a very long time and are not guaranteed
    to improve speech quality.

Speech processing and voice storage stay on the phone. Network use is for downloading model files and preset voices; voice backups leave the phone only when the user explicitly exports or shares one.

### Memory use and audio buffering

Pocket TTS keeps the most recently used two model sessions and three conditioned voice states per model when those items are idle. It does not evict a model or voice tensor while an utterance, encoder operation or voice preview is using it. If every cached model/voice is busy, the cache may temporarily exceed those targets and is trimmed when work finishes.

Android memory-pressure callbacks are handled off the UI/TTS callback thread. Idle models can be released; active screen-reader speech is allowed to finish. Hiding the app window alone is not treated as a low-memory warning.

Speak writes its shareable WAV as audio is generated instead of keeping the entire utterance in a list of PCM arrays and then concatenating another full-size copy. Voice imports are decoded only up to the selected duration, directly into bounded mono audio. A new voice intentionally keeps both the decoded source and its processed reference so the user can audition them and reprocess later; for a 60-second clip, the two audio buffers are still retained while the draft is being reviewed. A single ONNX voice-encoder call cannot be interrupted midway, so cancellation takes effect immediately before or after that call, not inside it. The selected 60-second mono 24 kHz source buffer is about 5.5 MiB as Float32 audio; this is only the source buffer, not a measurement of total app memory or encoder peak usage. Longer cloning has not yet been profiled on a physical handset.

## Versioning

The first public APK is planned as **0.1.0**. The version scheme is:

- Bug-fix-only releases increment the patch number: 0.1.1, 0.1.2.
- Feature releases increment the minor number: 0.2.0, 0.3.0.
- A substantially larger milestone can move to 1.0.0.
- After 1.0.0, bug fixes use 1.0.1, 1.0.2 and feature releases use 1.1.0, 1.2.0.
- Android's internal `versionCode` increases for every published APK, regardless of the displayed version.

The release workflow only publishes a tagged APK after the core tests, signing-secret checks and release-certificate verification succeed.

## Languages

| Language | Model | Voices | Cloning |
|---|---|---|---|
| English | Kyutai `english_2026-04` (ONNX by KevinAHM) | 27 Kyutai voices | yes |
| German, Spanish, Italian, Portuguese | Kyutai, 6-layer and 24-layer | 27 Kyutai voices | yes |
| French | Kyutai, 24-layer | 27 Kyutai voices | yes |
| Dutch | Kyutai (ONNX by lineofflight) | 27 Kyutai voices | no (no encoder in the export) |
| Hindi | [Saryps Labs](https://huggingface.co/saryps-labs/pocket-tts-hindi), CC BY 4.0 | Kyutai clips, cloned on the phone | yes |
| Tamil | [Prasad Vittaldev](https://huggingface.co/prasadvittaldev/pocket-tts-tamil-onnx-int4), CC BY 4.0, int4 | Geetha | yes |
| Telugu | [Prasad Vittaldev](https://huggingface.co/prasadvittaldev/pocket-tts-telugu-female-syspin), MIT, int4 | Syspin (one fixed voice) | no effect |
| Basque | [itzune](https://huggingface.co/itzune/pocket-tts-basque-onnx), CC BY 4.0 | Maider, Antton, Nahia, Ane, Aitor | yes |
| Indonesian | [anak10thn](https://huggingface.co/anak10thn/pocket-tts-indonesian), CC BY 4.0 | 4 Common Voice speakers (CC0) | yes |

The existing Pocket TTS language bundles come from several exporters. They remain supported as they are; this fork is not adding new model checkpoints (including the 18M/REFL variants) or alternative inference backends. Work stays focused on making the current ONNX engine reliable and accessible:

* **State manifests:** read from `bundle.json` when it has one, otherwise inferred from the graph
  inputs (zero-filled, as PocketTTS.cpp does).
* **Graph formats:** float16 KV caches, int4 (`MatMulNBits`) transformers, and external
  `.onnx.data` weights.
* **Tokenizers:** SentencePiece unigram, and also BPE with the `nmt_nfkc` normalizer. The
  normalizer is implemented with its precompiled double-array char map, so token ids match
  `sentencepiece` exactly.
* **Per-model tuning:** end-of-speech thresholds of −1 for Hindi and −6 for Indonesian, and no
  added final period where the model wasn't trained with one.

Not included:

* [Pravega](https://huggingface.co/dheeyantra/pravega-pocket-tts) covers 20 languages,
  including Bengali, Marathi and Gujarati, but its licence is research-only.
* Greek and some other exports ship without a voice encoder or voices.

## How it works

```
text ─► SentencePiece (Kotlin port) ─► text_conditioner.onnx ─┐
voice: Kyutai state .safetensors │ mimi_encoder.onnx(clip) ───┤
                                                              ▼
            flow_lm_main.onnx (6-layer transformer, KV cache) ── per 80 ms frame ──►
            flow_lm_flow.onnx (LSD/flow sampler head) ─► 32-d latent ─► mimi_decoder.onnx ─► 24 kHz PCM
```

* `core/` is a pure Kotlin/JVM library with no Android dependency. It contains the tokenizer,
  the text chunking (a port of `text_chunking.py`), the safetensors and npy readers, the ONNX
  Runtime pipeline, the resampler, and a Sonic-style speed and pitch processor. Because it does
  not depend on Android, it is tested on the desktop.
* `app/` is the Android app. It holds the `TextToSpeechService`, the model and voice stores, and
  the Compose UI.
* The ONNX graphs come from
  [KevinAHM/pocket-tts-onnx](https://huggingface.co/KevinAHM/pocket-tts-onnx). Downloads are
  pinned to a commit, and the app uses the int8 transformer and the fp32 Mimi decoder. The int8
  decoder quantises activations on every call, so its output depends on how frames are batched.
  The fp32 decoder streams bit-exactly.
* The transformer runs on a background thread while the caller's thread decodes and plays. Frames
  are decoded as soon as they exist, in batches of 2 → 3 → 5 → 8 → 12 frames, and every call can
  be cancelled between frames. TalkBack interrupts speech constantly, so cancellation matters.

## Performance

These figures are inherited from the original Glowing-Radiant project. They were measured on a
Snapdragon 7s Gen 3 phone (motorola edge 70 fusion), using the English model and reading a 15 s
paragraph. They are not measurements of this fork on a target handset and have not been re-verified
against the current fork. Treat them as historical upstream results, not a performance claim
for this build.

| | Before tuning | Now |
|---|---|---|
| Generation speed | 1.17× real time | 1.64× real time |
| Time to first audio | 487 ms | 242 ms |
| Silent gaps at 1× rate | 1.07 s | none |
| Silent gaps at 2× rate | 5.0 s | 2.85 s |

What changed:

* **Smaller KV cache.** The transformer's cache is re-declared to match the configured voice length, with a 512-position minimum and the model export's native size as the upper bound. `OnnxShapePatcher` changes the dimensions in place, records the current size so it can be resized again when the duration changes, and does not copy the large ONNX weights. The output should remain bit-identical; longer prompts leave less room for text/audio, so adaptive text chunking makes those chunks smaller.
* **No spin-waiting.** ONNX Runtime's thread pools no longer busy-wait between ops. The
  transformer and the decoder run concurrently, so spinning pools were stealing cores from
  each other.
* **XNNPACK decoder.** The Mimi decoder runs on the XNNPACK execution provider.
* **Adaptive decoder batches.** Every decoder call has a large fixed cost. The batch size now
  depends on how much audio is buffered ahead of playback: small when playback is about to run
  dry, up to 16 frames when it is comfortably ahead.

The rest of each step is mostly per-op overhead, from about 1,500 small, dynamically shaped
ops. Performance work in this fork stays focused on the existing Pocket TTS ONNX pipeline and
measured results on the target phone, rather than adding another model implementation.



### Screen-off, Direct Boot and Reader controls

Screen-off system TTS, Direct Boot before the first unlock after a restart, and in-app Reader lock-screen media controls are three separate behaviours. Screen-off system TTS is documented in [SCREEN_OFF_TTS_ACCEPTANCE.md](docs/SCREEN_OFF_TTS_ACCEPTANCE.md). Direct Boot voice support is **planned but not implemented**; its privacy boundary and acceptance requirements are in [DIRECT_BOOT_DESIGN.md](docs/DIRECT_BOOT_DESIGN.md). The TTS service is not yet declared Direct-Boot-aware. Reader media controls, if added, will be a separate media-session feature.

## Screen-off and lock-screen TTS

The Android system TTS service uses the platform synthesis playback callback. The expected screen-off behaviour and the physical Moto G55 acceptance checklist are documented in [SCREEN_OFF_TTS_ACCEPTANCE.md](docs/SCREEN_OFF_TTS_ACCEPTANCE.md). Physical-device verification is still required before claiming that every power mode works.

## Verification

`./gradlew :core:test` checks the Kotlin pipeline against an independent Python / onnxruntime
reference, given `POCKET_TTS_BUNDLE` (a bundle directory that also holds `alba.safetensors`) and
`POCKET_TTS_GOLDEN`:

* Token IDs match `sentencepiece` exactly, including byte fallback, emoji, and leading spaces.
* The voice encoder matches within 2e-7.
* The latents and audio are bit-identical when the reference uses the same onnxruntime version
  as the app (`onnxruntime` in `gradle/libs.versions.toml`).
* The time stretcher keeps pitch at 0.6× to 3.5× speed, and the pitch shift keeps duration.

Whisper transcribes the generated speech correctly, including at 2× speed.

`./gradlew :app:connectedDebugAndroidTest` runs on a phone. It downloads the English model,
measures latency and speed, clones a voice, and drives the real system `TextToSpeech` service.

The fork-specific voice-library regression suite is separate:

```
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.pockettts.android.features.VoiceFeatureRegressionTest,dev.pockettts.android.features.VoiceFeatureUiRegressionTest
```

It runs the fork-specific regression classes for `.pocketvoice` backup/import, reference processing, 60-second source/conditioning behaviour, memory fallback policy and adaptive transformer-cache sizing, streaming WAV export, built-in-voice visibility and Compose screen controls. It uses synthetic audio and requires no downloaded model; it does not replace the upstream ONNX, tokenizer, synthesis or benchmark instrumentation tests. GitHub Actions runs these classes on an Android 16 (API 36) emulator when the relevant feature code changes.

## Install

**This fork has no published APK release yet.** When one is published, the signed APK and its
SHA-256 checksum will be listed on this repository's
[GitHub Releases page](https://github.com/mhussaincov92/pocket-tts-android/releases).
Do not use the upstream project's APK as though it were a release of this fork. Until the first
fork release is available, build from this repository using the instructions below.

After installation, enable it in *Settings → Accessibility → Text-to-speech output*, and download a language model
from the app's **Models** tab before the first use. arm64-v8a and x86_64 are included; the APK is
about 44 MB and models are downloaded on demand.

## Build

JDK 17+ and the Android SDK (API 36) are needed:

```
./gradlew :app:assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

Without signing credentials, this task falls back to Android's debug key; use that for local
testing only. To sign locally with your own key, copy `keystore.properties.example` to
`keystore.properties` (git-ignored) and fill it in, or set `POCKET_TTS_KEYSTORE`,
`POCKET_TTS_KEYSTORE_PASSWORD`, `POCKET_TTS_KEY_ALIAS` and `POCKET_TTS_KEY_PASSWORD` in the
environment.

For GitHub Releases, configure the repository Actions secrets `POCKET_TTS_KEYSTORE_BASE64`,
`POCKET_TTS_KEYSTORE_PASSWORD`, `POCKET_TTS_KEY_PASSWORD`, `POCKET_TTS_KEY_ALIAS`, and
`POCKET_TTS_EXPECTED_CERT_SHA256` before creating a release tag. See [release signing setup](docs/RELEASE_SIGNING.md) for the PowerShell and GitHub CLI instructions. The expected SHA-256 must match
the certificate for this fork's own release key, not the inherited upstream certificate.

## Licences and use

Pocket TTS code is MIT and its weights are CC BY 4.0 (Kyutai). The ONNX export is by KevinAHM.
The built-in voices come from `kyutai/tts-voices`; see that repository for their licences.

Kyutai's terms prohibit two kinds of use:

* Cloning a voice without the speaker's explicit consent.
* Presenting generated audio as a real recording, or any other deceptive use.
