# Pocket Lens · offline Android assistant

The target is a stock Galaxy M42 running Android 11 or newer. The [engineering plan](M42_ASSISTANT_PLAN.md) describes the goals. This file tracks the actual builds. No root is needed.

## What is available

| Capability | Local APK | Full arm64 build |
|---|---|---|
| Ask, Saved and Models screens, typed input, device information | Included | Same |
| System camera or local image picker, downsampled preview | Included | Same |
| Saved text and opt-in image, search, reuse and delete | Included | Same |
| Time, notes, Clock timer handoff and inexact reminders | Included | Same |
| Speech input | Android 12+ with an installed on-device recognizer | Zipformer via sherpa-onnx |
| Speech playback | Installed English voice marked offline by Android | Piper via sherpa-onnx |
| Image questions and model selection | Unavailable | Requires native libraries and verified GGUF files |
| Evaluation | JVM checks with simulated responses | Debug photo replay with CSV export |
| Verification | APK assembled and signature checked | Kotlin and C++ compilation checked separately. Full linking, packaging and real inference pending. |

The Kotlin app uses Android Views, the system camera intent and SQLiteOpenHelper so the local edition can be built with already-installed SDK tools. Compose, CameraX, Room and dedicated OCR are outside this build. There is no INTERNET permission. User-selected saved items remain in private SQLite storage, including optional downsampled JPEGs. The camera app and Android speech services are separate applications. The local edition only requests the on-device recognition service. Where unavailable, use typing.

## Build and check locally

On this laptop from the project root, run

```sh
./tools/check-local.sh
./tools/build-local.sh
```

The scripts locate the JDK, Kotlin compiler and coroutines library bundled with the locally installed Gradle distribution. They also accept JAVA_HOME, GRADLE_HOME and ANDROID_HOME. Tested with JDK 17, Gradle 8.13's embedded compiler, SDK platform 36, build tools 36.0.0, Python 3.10 and zip. The local build invokes the SDK tools directly and signs with a development key in `build/debug.keystore`. Keep this key private and retain it for updates. This APK is for development.

The output is `build/local/PocketLens-local.apk`. Open it on the phone or install it from an authorized development laptop.

```sh
adb install -r build/local/PocketLens-local.apk
```

On **Ask**, try “What time is it?”, “Note buy resistors”, “Timer 2 minutes” or “Remind me in 5 minutes to check the board”. Confirm actions in the dialog. Clock handles timers. Reminders use local notifications, can arrive late and require notification access on Android 13+. **Speak** fills the input for review. **Send** submits it. **Read aloud** uses the latest answer or the current input when there is no answer. **Clear** detaches the photo and saved reference. **Save** asks before including the photo. **Saved** can attach one reference to a question.

## Full build with native inference and speech

This build requires network access on the development machine for initial provisioning. The current sandbox blocked GitHub, Hugging Face and Gradle downloads. These commands are the intended build path, pending a connected build and device test. Use JDK 17, Android SDK 36, an Android NDK and CMake, Git and Python 3.10+.

```sh
python3 tools/prepare-full.py
./gradlew -Pfull :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The Gradle build reuses the local debug signing key if present. Gradle without `-Pfull` selects the local edition. The preparation script caches the pinned [llama.cpp source](https://github.com/ggml-org/llama.cpp/commit/79513e8fbb9d1d668b5d5f085789576aa077b061), [sherpa-onnx Android AAR](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.23), speech archives, model metadata and GGUF downloads under ignored `vendor/`. It uses the older sherpa API for the Piper voice's espeak-ng data directory. The speech pack is generated from the release archives. Its hash and both GGUF pairs' publisher hashes are bundled in the full app. Review upstream licenses, release artifacts and revisions before distribution.

1. Copy `vendor/speech.zip` and the two downloaded 490M GGUF files to the phone over USB. The app does not download weights.
2. In **Models**, import the matching pair together and the speech ZIP separately. Keep the filenames unchanged. The app verifies lengths and SHA-256 values before activating private files.
3. In **Ask**, take or select a photo. Tap **Speak** and tap again to finish, or wait up to 15 seconds. Check the question, tap **Send** and use **Read aloud** or automatic speech. Turn off Wi-Fi and cellular data when testing offline operation.
4. To try [850M](https://huggingface.co/qvac/VisionPsy2-850M-GGUF), use the exact optional URLs printed by the preparation script. Import the pair, select a photo, then use **Try on current photo**. A complete nonempty answer commits the selection. Keep the [490M](https://huggingface.co/qvac/VisionPsy2-490M-GGUF) pair installed to switch back. Each request opens and closes one session. Cancellation stops further tokens after the active native call returns.

## Testing and evaluation

The [local checks](app/src/testDebug/java/com/personalassistant) cover routing, context bounds, model and speech imports, rollback, concurrent requests, cancellation, telemetry and simulated replay. The Python tests use tiny fixture archives to verify file selection, metadata and packaging. No benchmark scores are generated.

For a full debug build, name one photo per [worksheet](M42_EVALUATION.csv) case, such as `E01.jpg`. Select **Models → Replay**, choose the local photos, inspect answers and export metrics before leaving the screen. Repeat after switching profiles. CSV output includes case ID, profile, first visible text, completion time and error class. Photo decoding occurs before timing. Record reference scores and speech timing separately. No image, transcript or answer goes into the exported metrics.

A live run remains necessary to check permissions, notifications, camera orientation, speech, native model output, sustained RAM, thermal behavior and airplane-mode operation.
