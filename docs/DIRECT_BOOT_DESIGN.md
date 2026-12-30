# Direct Boot voice support — design and acceptance

## Status

**Storage foundation in progress; not available to users yet.** `DirectBootStore` now has the first device-protected snapshot-copy implementation and `VoiceStore` can validate the minimum voice files needed for it. The UI does not expose this yet, the TTS runtime does not read these copies, and the service is deliberately not marked `android:directBootAware`.

The pre-unlock runtime, lifecycle transition, accessible opt-in UI and full acceptance tests are still outstanding. Do not claim that cloned-voice speech works before first unlock. This work is separate from ordinary screen-off playback.

## What Direct Boot means

Android has two different storage states:

- **Credential-protected storage (CE)** is the normal app storage. It becomes available after the user first unlocks the device following a restart and remains available while the device is subsequently locked.
- **Device-protected storage (DE)** is available after verified boot but before the first unlock. It is not protected by the user's PIN, pattern or password.

Direct Boot is only the period after restart and before the first successful unlock. Turning the screen off, locking the phone after it has already been unlocked, and using Battery Saver are not Direct Boot.

Android requires a component to be declared Direct-Boot-aware before it can be started in this period. A Direct-Boot-aware component must use a device-protected context for data needed before unlock. The ordinary component context does not automatically switch its file and preference APIs to DE storage.

Official platform guidance:
- [Support Direct Boot mode](https://developer.android.com/privacy-and-security/direct-boot)
- [Android service manifest element](https://developer.android.com/guide/topics/manifest/service-element)

## User-visible behaviour

1. The user can opt in a saved **custom cloned voice** for pre-unlock speech.
2. There is at most one selected cloned voice for each installed model/language. Different languages may each have their own selected voice.
3. The selected clone takes priority over the normal preset/default voice while the device is still before first unlock.
4. The choice is explicit and reversible. Turning it off removes its DE copy and boot selection.
5. If the required model or voice snapshot is missing, damaged or out of date, the service must fail gracefully and must not try to read CE storage before unlock.
6. After the first unlock, normal CE-backed voices, preferences and model files become available again.

This feature is for a voice the user has already saved. It does not record audio, import files, download models or create a clone during Direct Boot.

## Data boundary

The source voice remains in credential-protected storage. Enabling boot use creates a **copy**; it never moves or edits the source.

| Data | Normal CE storage | DE boot copy |
|---|---|---|
| Original decoded recording (`original.wav`) | Keep | **Never copy** |
| Other source/private recordings and exported backups | Keep | **Never copy** |
| Processed model reference (`reference.wav`) | Keep | Copy only if the runtime's cache-validation path requires it |
| Model-specific speaker embedding (`emb_<model>.safetensors`) | Keep | Copy the validated embedding |
| Embedding identity metadata | Keep | Copy the minimum metadata needed to validate the embedding |
| Selected voice ID and model/language mapping | Keep the user's normal settings | Store the minimum boot selection |
| Required language model files and bundle metadata | Keep | Copy the complete selected model bundle |
| Notes, unrelated preferences and other voice data | Keep | Do not copy unless a demonstrated runtime dependency requires it |

The current copy implementation includes the complete selected model folder and only `meta.json`, `reference.wav`, `emb_<model>.safetensors` and its matching `.json` cache metadata for the selected clone. It deliberately excludes `original.wav`. A full pre-unlock TTS runtime must still verify that these files are sufficient on device.

The device-protected snapshot must contain only what the pre-unlock TTS engine needs. In particular, it must not contain the user's original recording, a complete voice backup, unrelated custom voices, or an unselected model.

A cached embedding must be checked against the processed reference, model encoder and tensor identity before it is copied. If no valid embedding exists, Pocket TTS must generate and verify it while CE storage is available, before enabling boot use. It must not silently fall back to copying the original recording.

## Storage and update rules

- Use `createDeviceProtectedStorageContext()` and a dedicated DE directory. Do not move all existing app files or migrate the entire normal preferences file.
- Copy only a selected model and its selected voice data. The model copy must include every required ONNX graph, external weight file, tokenizer, bundle configuration and the complete marker.
- The current snapshot-store foundation builds a model and voice copy in a temporary staging directory, checks available space, verifies model/reference/embedding fingerprints, and rolls back handled installation failures. Crash-recovery journalling and generation-safe runtime switching remain outstanding before this can be treated as crash-safe.
- Use a versioned boot manifest containing the model ID, language, voice ID, file fingerprints and snapshot format version. Reject unknown versions and incomplete snapshots.
- Check available storage before copying. Explain the additional space required in plain language and allow cancellation.
- Replacing a voice, changing its prepared reference, changing/removing the model, or updating incompatible model files invalidates the corresponding boot snapshot. Rebuild it only after the user is unlocked and the user has chosen to keep boot use enabled.
- Disabling boot use removes the DE copy and its selection without deleting or changing the CE voice.
- App backup/restore must not treat the DE snapshot as the source of truth. Rebuild it from CE data only after unlock and explicit re-enablement.

## Runtime rules

1. Before creating storage-backed services, check `UserManager.isUserUnlocked()`.
2. While locked, initialise the TTS runtime using DE-backed `Prefs`, `ModelStore` and `VoiceStore` instances only. The DE model list must expose only complete copied bundles.
3. The pre-unlock runtime resolves the boot-selected custom voice for the requested language/model. It must not consult the CE voice list or CE default-voice preference.
4. Do not set `android:directBootAware="true"` on the TTS service until every pre-unlock startup, warm-up, language lookup, voice lookup, synthesis and error path has been audited for CE access.
5. On `ACTION_USER_UNLOCKED`, switch the process to the normal CE-backed runtime safely. Do not close an engine or voice tensor while synthesis is using it. Let active speech finish or cancel it through the existing stop path, then release DE sessions and initialise the regular stores.
6. A process that starts after unlock must use CE storage normally. A normal post-unlock screen lock must not switch the app back to the restricted boot runtime.
7. Do not use a wake lock or foreground service as a substitute for the Direct Boot storage/runtime work.

## Accessibility requirements

- The setting belongs with the saved custom voice and must have a clear accessible name such as **Use this cloned voice before first unlock**.
- TalkBack/SandFly must announce whether boot use is on or off, which model/language it applies to, and whether a valid copy is ready.
- The enable action must explain that a small working copy of the selected model and processed voice data is stored where it is available before the phone's first unlock. It must explicitly say that the original recording is not copied.
- Progress, failure, low-storage and removal states must be announced without relying on colour, icons or transient visual-only messages.
- The user must be able to turn the setting off without opening a file manager or losing the original saved voice.

## Acceptance checklist

| Scenario | Expected result |
|---|---|
| Reboot, before first unlock, selected clone and model copied | Screen-reader TTS uses the selected clone without opening the app UI or unlocking CE storage |
| Reboot, before first unlock, no boot voice selected | Service reports missing/unavailable data cleanly; it does not try to open CE files |
| Reboot, before first unlock, two languages selected | Each language resolves to its own configured boot clone and model |
| Boot copy missing, corrupt or incomplete | No crash, no partial speech, no CE access; clear unavailable result |
| Model update or changed encoder | Stale snapshot is rejected and is not silently used |
| User unlocks while speech is active | No tensor/session is closed while in use; the runtime transitions safely |
| Phone is locked again after first unlock | Normal CE runtime continues to work |
| User disables boot use | DE copy is removed; CE clone and original recording remain unchanged |
| Low storage or interrupted copy | Old valid snapshot remains or boot use remains disabled; no partial snapshot is advertised as ready |
| App update/reinstall/backup restore | No assumption that the DE snapshot is authoritative; user data remains safe |
| TalkBack/SandFly navigation | Toggle, explanation, progress, readiness and errors are fully announced |

The main automated test target is an Android emulator with repeatable locked-boot and first-unlock transitions. The physical Moto G55 check is the final acceptance step only after emulator coverage passes. It must not be used as a development test bed or have its data changed without explicit approval.

## Separate feature: in-app Reader lock-screen controls

A future in-app Reader may have Play, Pause, Resume, Skip and Stop controls on the lock screen. That is a media-session/playback-notification feature and is separate from:

- the system TTS engine speaking for TalkBack/SandFly;
- normal screen-off playback of an active TTS utterance; and
- Direct Boot support before first unlock.

Reader controls must be designed and tested as their own feature. They must not be implemented by adding controls to the Android TTS service or by keeping the app awake unnecessarily.
