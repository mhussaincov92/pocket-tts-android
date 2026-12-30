# Screen-off and lock-screen TTS acceptance

## Scope

This checklist covers Pocket TTS when Android uses it as the **system TextToSpeech engine** for TalkBack, SandFly or another accessibility service. It does not claim that the in-app Speak playground is a background media player.

A locked display and a suspended device are related but different states. The checks below cover both starting speech after the screen has been locked and allowing speech that is already playing to continue after the display turns off.

## What the code and Android platform currently do

- The app registers `.tts.PocketTtsService` with the `android.intent.action.TTS_SERVICE` action and the Android TTS engine metadata in `app/src/main/AndroidManifest.xml`.
- `PocketTtsService.onSynthesizeText()` sends generated PCM to the supplied Android `SynthesisCallback`. It does not create a separate app-owned playback service for system TTS.
- Android's `TextToSpeechService` supplies a playback callback. Its `start()` queues a `SynthesisPlaybackQueueItem`, which uses the platform `BlockingAudioTrack`; incoming audio buffers are passed to that track and the item stops/releases the track when playback completes.
- Android's background-work guidance says that when an app is playing audio, the audio system sets and manages the wake lock. Developers should not add a second manual wake lock for that playback path.
- The app currently does not declare `android.permission.WAKE_LOCK`, acquire a `PowerManager.WakeLock`, or start a foreground service for system TTS.

References:
- [Android: choose the right API to keep the device awake](https://developer.android.com/develop/background-work/background-tasks/awake)
- [Android: set a wake lock](https://developer.android.com/develop/background-work/background-tasks/awake/wakelock/set)
- [AOSP TextToSpeechService](https://android.googlesource.com/platform/frameworks/base/+/HEAD/core/java/android/speech/tts/TextToSpeechService.java)
- [AOSP PlaybackSynthesisCallback](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/speech/tts/PlaybackSynthesisCallback.java)
- [AOSP SynthesisPlaybackQueueItem](https://android.googlesource.com/platform/frameworks/base/+/HEAD/core/java/android/speech/tts/SynthesisPlaybackQueueItem.java)

## Engineering decision

**Do not add an app-managed partial wake lock just to keep system TTS playing.** The system TTS callback hands audio to Android's playback track, and Android documents that the audio system handles the playback wake lock. A second lock would add battery cost and a new release/leak risk without evidence that it fixes the reported behaviour.

Do not add a foreground service solely for screen-off TTS either. First prove a real device failure and identify whether it occurs before the first audio buffer, during active playback, or because the device's battery-management policy restricts the app.

There is one important point that source inspection cannot settle: Pocket TTS resolves the model and voice before it calls `callback.start()`. On a cold service/model start, the platform playback track is therefore not queued until after that preparation. The first-audio path must be tested with the display already locked, as well as turning the display off during ongoing speech.

## Moto G55 manual acceptance

**Status: not yet run on physical hardware.** An emulator regression test is not a substitute for this check.

Prerequisites:
- Install the Pocket TTS build under test and select it in Android's Text-to-speech output settings.
- Download the English model before testing, so the test does not depend on network access.
- Enable the screen reader used for the test.
- Keep the same model and voice selected throughout the run.

| Check | Action | Expected result |
|---|---|---|
| Normal baseline | Start a 20–30 second screen-reader utterance with the display on. | Speech starts and finishes normally. |
| Lock during speech | Start a longer utterance, then press the power button once to turn the display off and lock the phone. | Speech continues without waking the display. |
| Start while locked | Lock the phone first, then use the screen reader's normal focus/navigation action to request speech. | Speech starts while the display remains off. |
| Cold first-audio path | After a normal app/process restart (do not clear app data), lock the phone and request speech with the model already downloaded. | The first utterance starts without requiring the app window to be opened. |
| Stop and interrupt | While speech is playing, use the screen reader's normal stop/interruption action. | Audio stops promptly; the next utterance can start normally. |
| Repeat requests | Request several utterances in succession while still locked. | No stuck queue, duplicated audio or silent service state. |
| Battery Saver | Repeat the lock/start/stop checks with Android Battery Saver enabled. | Record whether behaviour changes. |
| Ultra Power Saver | Repeat separately with Motorola Ultra Power Saver enabled, if available. | Record whether behaviour changes; do not assume this mode treats all apps equally. |

Record the Android build, selected screen reader, Pocket TTS commit/build, power mode, whether the model was warm or cold, and the exact point at which speech failed (before the first sound, mid-utterance, or after a stop).

## Optional diagnostics

These commands are for a developer/test session with USB debugging already enabled. They are observational only; they do not change app data or device settings.

```powershell
adb shell dumpsys power
adb shell dumpsys audio
```

Capture the output once while locked and speech is active, then again after speech has stopped. The purpose is to check that audio playback completes and no Pocket TTS-owned wake lock remains held. Android may show system/audio-owned locks during active playback; those are not evidence of an app leak.

## Acceptance gate

Do not describe screen-off/lock-screen behaviour as physically verified until the Moto G55 checks above pass. If failure occurs only during the cold first-audio path, investigate the model/voice preparation and first-buffer timing before considering a narrowly scoped wake lock. Any future wake lock must be bounded, cancellation-safe, reference-counted for concurrent requests, and proven to release on every success, error and stop path.


## Direct Boot is a separate acceptance target

The checks above cover normal system TTS with the display locked or off after the device has been unlocked. They do **not** test Direct Boot before the first unlock after a restart.

Direct Boot requires an explicit device-protected copy of the selected model and cloned voice data, with the original source recording kept in credential-protected storage. It also requires the TTS service to avoid credential-protected files until unlock. The feature is not implemented and the manifest service is not yet marked `android:directBootAware`. See [DIRECT_BOOT_DESIGN.md](DIRECT_BOOT_DESIGN.md) for the data boundary, runtime requirements and separate acceptance checklist.

In-app Reader lock-screen buttons are also separate: they require a media-session design and are not supplied by the system TTS synthesis callback.
