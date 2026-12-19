# Offline personal assistant for the Samsung Galaxy M42 5G

**Engineering plan · 19 December 2026 · Android prototype · Device validation pending**

**Implementation status.** See the [build and verification notes](README.md) for the current APK. The local edition uses Android Views, system camera capture, SQLite and installed on-device speech services. The full build targets llama.cpp and sherpa-onnx 1.12.23 with a separately imported speech ZIP. The architecture and thresholds below describe the target. Native linking and handset validation are still open.

Build one foreground interaction first. Take a photo of a circuit board, press to speak, ask what a visible component does, then see and hear a short answer in airplane mode. A blurry image should produce a request for a closer view. The user can correct the transcript or save the result.

**Decision — Configuration A.** Ship VisionPsy2-490M first. Build one Android app and one in-process llama.cpp runtime that can also load the optional VisionPsy2-850M pair. The model choice belongs in Settings. Changing it must leave the camera, voice, tools, memory, UI and evaluation code intact.

**Stock Android is sufficient.** No root, bootloader unlock, custom ROM, on-phone development environment or server is required. USB debugging is optional for development. The app runs locally after installation and model import.

**Prototype assumptions** — English, one user, one photo per request, push-to-talk and short answers. Design for the 6 GB device and measure on the actual handset. The [490M tokenizer](https://huggingface.co/qvac/VisionPsy2-490M) prunes non-Latin vocabulary, including Devanagari. Test language support separately before promising Hindi or mixed-language use. Defer continuous video, wake words, autonomous actions, iOS and glasses hardware.

## 1. Model profiles and speech files

| Profile and source | Language model | Vision encoder and projector | Combined download |
|---|---|---|---|
| [490M · default](https://huggingface.co/qvac/VisionPsy2-490M-GGUF) | `VisionPsy2-490M-q4_k_m-imat.gguf` | `mmproj-VisionPsy2-490M-q8.gguf` | ~358 MB |
| [850M · optional](https://huggingface.co/qvac/VisionPsy2-850M-GGUF) | `VisionPsy2-850M-q4_k_m-imat.gguf` | `mmproj-VisionPsy2-850M-q8.gguf` | ~578 MB |

**Starting settings for both profiles** — Q4_K_M language weights with importance-matrix calibration, Q8 vision weights, CPU inference, 2,048-token context and up to 64 generated tokens. Start with two threads and compare four. Use one aspect-preserving image fitted within 512 × 512 for inference and let the model processor handle patch alignment and normalization. Keep the same prompt and limits when evaluating the upgrade. These are application limits, subject to M42 validation.

The sizes cover both GGUF files. Allow separate space for speech packs, the APK and import staging. Runtime RAM also includes the context, native buffers, camera and audio. The [published mobile tests](https://huggingface.co/blog/qvac/visionpsy2-blog) used other phones and the model cards identify Q4_0 as the latency comparison format. Measure the selected Q4_K_M files directly.

| Role | Selected model or file | Rationale |
|---|---|---|
| English speech to text | [sherpa-onnx-zipformer-small-en-2023-06-26](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/offline-transducer/zipformer-transducer-models.html) | Use the documented INT8 encoder and joiner, standard decoder and tokens.txt. Test the intended speaker's accent and electronics vocabulary. |
| End of speech, optional | [silero_vad.onnx](https://k2-fsa.github.io/sherpa/onnx/vad/silero-vad.html) | Add the 16 kHz sherpa export only if users need automatic stopping. Button release ends the first version's recording. |
| English speech output | [vits-piper-en_US-lessac-medium](https://k2-fsa.github.io/sherpa/onnx/tts/pretrained_models/vits.html) | Run locally in sherpa-onnx. Keep the voice, tokens and phonemizer data together. Test part numbers, units and abbreviations. |

Before distributing the app, record licenses and notices for both checkpoints, the native libraries, speech weights, voice and phonemizer data.

## 2. Build and deploy on an unrooted M42

[Samsung](https://news.samsung.com/in/samsung-launches-fastestmonster-galaxy-m42-5g-its-most-affordable-5g-smartphone-in-india) lists Snapdragon 750G, Android 11 at launch and 6 or 8 GB RAM. At setup record the current Android API level, supported ABIs, installed RAM excluding RAM Plus and free space. Verify `arm64-v8a` and the merged app minimum SDK. The actual handset has not been profiled.

1. **Build on the laptop.** Use Android Studio, Gradle, the [Android NDK and CMake](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md). Package a portable arm64 CPU build of llama.cpp, its [multimodal library](https://github.com/ggml-org/llama.cpp/blob/master/docs/multimodal.md), a small JNI bridge and the sherpa-onnx AAR inside the APK. Pin a tested llama.cpp revision supporting Qwen3.5, both projector files and the embedded templates. Avoid CPU instructions specific to the development machine or newer phones.
2. **Install the APK.** During development use Android Studio Run or [ADB on an authorized USB connection](https://developer.android.com/studio/run/device). For ordinary use, transfer a signed release APK and open it with Android’s package installer. Allow installation from that source if prompted. Keep the signing key and package ID stable for updates. No USB connection is needed at runtime.
3. **Provision the files once.** Download the two 490M files on the laptop and copy them to the phone via USB file transfer. Copy the generated `speech.zip` when adding voice. In Models use the [Android file picker](https://developer.android.com/training/data-storage/shared/documents-files) to select the local GGUF files and speech assets. Verify and copy them to private storage. The user can then remove the transfer copies. No broad storage permission or in-app download service is needed.
4. **Run offline.** Request camera and microphone access on first use. Disable Wi-Fi and cellular data, restart the app, take a photo, ask a question and listen to the answer. Check the merged manifest for unexpected network permissions. The optional 850M download is unnecessary at first launch.

The following commands are for development once the Android project exists. The setup screen can collect the same basic device information without ADB.

```sh
python3 tools/prepare-full.py
./gradlew -Pfull :app:assembleDebug
adb devices -l
adb shell getprop ro.product.model
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abilist
adb shell "head -n 5 /proc/meminfo"
adb shell df -h /data
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 3. High-level design

One Android app module, one foreground request at a time. Keep vendor-specific code behind small Kotlin interfaces. The same coordinator can later accept a JPEG from glasses.

```mermaid
flowchart TD
    UI["Compose · camera, chat, settings and saved items"] --> VM["ViewModel · request state and cancellation"]
    VM --> CAM["CameraSource · CameraX snapshot"]
    VM --> MIC["AudioRecord · push-to-talk"]
    MIC --> ASR["SpeechToText · sherpa-onnx"]
    ASR --> R["Coordinator · question, mode and optional image"]
    CAM --> R
    VM -->|Typed question| R
    H["Debug harness · fixed photos and questions"] -->|Replay in Ask mode| R
    R -->|Ask| V["VisionLanguageModel · Kotlin interface"]
    V --> N["JNI · llama.cpp and libmtmd"]
    P["Model store · active 490M or 850M pair"] --> N
    N -->|Stream| A["Answer text"]
    R -->|Read label| O["Bundled OCR · original crop"]
    R -->|Explicit command| C["Parse and confirm"]
    C --> T["Notes, clock or reminder"]
    O --> A
    T --> A
    A --> UI
    A --> S["SpeechSynthesizer · sherpa-onnx and AudioTrack"]
    UI -->|Save, search or delete| DB["Room and private image files"]
    SP["Private speech files"] -.-> ASR
    SP -.-> S
```

### One request from capture to playback

1. **Capture.** Bind Preview and ImageCapture to the foreground lifecycle. Capture a single JPEG, correct orientation and show the exact crop. Use a bounded decode for the VLM and keep a higher-resolution crop temporarily for label reading. Avoid expanding a full 48 MP frame to a bitmap. Release camera buffers promptly.
2. **Listen.** Stop playback before recording. Capture mono 16 kHz PCM16 with a proposed 15-second limit. Release the microphone, transcribe offline and expose the editable text. Empty or unintelligible speech offers retry or typing. Discard raw audio after use.
3. **Route.** Default to Ask. Read Label runs bundled OCR on a focused crop and displays the raw string. A user can include that string as evidence in a follow-up. Explicit Notes, Timer and Reminder commands bypass the VLM. Only direct user input can request actions. Text from a photo, saved note or generated answer cannot authorize one.
4. **Answer.** Create a fresh conversation per photo and send image bytes followed by the question. Render the embedded chat template with thinking disabled. Start with a 64-token output limit and a short instruction such as “Name the visible object and explain its likely function in two sentences. If the marking is unclear, say what closer view you need.” Reserve the image, template and output budget inside 2,048 tokens. Drop old context first. Avoid injecting the whole chat or memory database.
5. **Speak.** Stream text to the display. Once generation finishes, close the conversation and synthesize the answer locally. Support stop and replay. A synthesis failure leaves the text visible. A new request cancels playback and ignores stale callbacks.
6. **Remember only on request.** Save the corrected question and answer, with the image separately opt-in. Search saved items locally by keyword. A user can attach a selected item to a later question. Show what was included. Delete removes both row and associated file.

### Orchestration and model switching

| Component | Responsibility |
|---|---|
| Assistant coordinator | Own one request at a time. Track capture, transcription, routing, generation, playback, cancellation and recoverable errors. Pass the question and optional image to the same interface for both profiles. |
| Model store | Ship metadata for both supported pairs. Each profile records ID, pinned source revision, filenames, byte sizes, SHA-256 values, template settings, input limits and compatible runtime revision. Fill these from the exact release files before building. Only 490M needs to be installed. |
| VisionLanguageModel | Expose load, generate, cancel and close. Return streamed text, completion or a typed error. Hide model-specific formatting, multimodal processing and native handles behind the Kotlin interface. |
| llama.cpp adapter | Use a single worker off the UI thread. Load the selected GGUF and its matching mmproj. Use libmtmd for image embedding and llama.cpp for generation. Apply the bundled template in non-thinking mode. Confirm that visible output is nonempty before speech. |

**Import and switch.** Stage files under `noBackupFilesDir/models/<profile>/<revision>`. Match both against the app's trusted profile before loading. Reject missing, mixed, corrupted or unsupported pairs. A switch waits for an idle request queue, releases the old native context, clears image and token caches and loads the new pair. Persist the selection only after a successful image request. Keep the last working files on disk and restore the previous selection if loading or first use fails, including restart after an interrupted switch. Never hold two VLMs in RAM.

**Upgrade path.** When more visual accuracy is needed, import the 850M pair in Settings and select it for evaluation. The same APK can switch back to 490M. This assumes both pinned pairs pass compatibility tests with the shipped native runtime. New architectures or incompatible file revisions may need an app update.

**Memory policy.** Start with sequential ASR, VLM and speech synthesis. Initially release ASR before generation and the VLM before speech. Compare with keeping the VLM warm only if the integrated memory and thermal tests pass. On cancellation, signal the worker, discard stale callbacks and wait for native calls to unwind before freeing handles. Release idle resources when backgrounded or under memory pressure.

### Privacy and persistence

- **Privacy.** Request camera and microphone permissions only at use. Keep typing available if denied. Omit INTERNET and check the final merged manifest including optional OCR dependencies. Exclude saved content and Room from [cloud backup and transfer](https://developer.android.com/identity/data/autobackup). Clear temporary media on discard and clean stale files on next launch. Log timings and error codes without photos, audio, transcripts or answers.
- **Persistence.** Start with `Memory(id, createdAt, kind, question, body, imagePath?)` and `Reminder(id, dueAt, zoneId, body, state)`. Keep images outside SQLite. Use a stable request ID to avoid repeating actions on screen rotation. Maintain portable prompt text, model metadata and tool schemas for a later iOS client.

## 4. Android technology choices

These are the original target technologies. The current dependencies and build variants are defined in [app/build.gradle.kts](app/build.gradle.kts) and documented in the [README](README.md).

| Area | Choice | Implementation scope |
|---|---|---|
| Platform | Kotlin 2.4.0, Jetpack Compose [BOM 2026.09.00](https://developer.android.com/develop/ui/compose/bom?authuser=11), Material 3, ViewModel, StateFlow, coroutines | Single activity and app module. Select a [compatible Android Gradle plugin](https://developer.android.com/build/kotlin-support), Compose compiler and KSP. Target arm64 for this trial. |
| Camera | [CameraX 1.7.0](https://developer.android.com/jetpack/androidx/releases/camera) | camera-camera2, camera-lifecycle and camera-view. No continuous image analysis. |
| Multimodal | [llama.cpp](https://github.com/ggml-org/llama.cpp) and libmtmd, C++ via JNI, Android NDK and CMake | One arm64 runtime for both GGUF pairs. Verify image input, non-thinking template, cancellation, reloading and switching. |
| Voice | [sherpa-onnx-1.12.23.aar](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.23) | Standard Android release AAR, AudioRecord and AudioTrack. Verify the release checksum and arm64 libraries. Use the same runtime for both speech directions. |
| Optional label reading | [Bundled ML Kit Latin text recognition 16.0.1](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) | Use com.google.mlkit:text-recognition for offline first use. Test small markings separately. Leave out if offline packaging checks fail. |
| Storage | [Room 2.8.5](https://developer.android.com/jetpack/androidx/releases/room) with KSP and SQLite | Add at the memory milestone. Use private files for photos and the model store. |
| Actions | Android [Clock intents](https://developer.android.com/reference/kotlin/android/provider/AlarmClock), [AlarmManager](https://developer.android.com/develop/background-work/services/alarms), [notifications](https://developer.android.com/develop/ui/compose/notifications/notification-permission) | Confirm parsed values first. Use ACTION_SET_TIMER with SET_ALARM and handle a missing Clock app. Report handoff accurately. Use inexact local reminders with disclosed potential delays, handle notification denial and restore pending reminders after reboot. |

## 5. Evaluation harness and upgrade criteria

Use a debug-only replay mode in the app. Substitute a fixed JPEG and question for live input and call the same coordinator, preprocessing, model adapter and streaming path. Use paired recorded questions with consent for speech comparisons. Keep tools disabled during replay. Normal startup does not run a benchmark.

**Test inputs and outputs.** Map each worksheet case ID to an image and optional audio clip. Start each case with fresh conversation state. For every run save a local results file keyed by run ID, profile and case ID. Include the model and projector hashes, runtime commit, settings, timing events, errors, score and device metadata. Preserve failed cases in the report. Compare paired results side by side. Keep test photos and personal content out of exported metrics.

The [20-case worksheet](M42_EVALUATION.csv) specifies photos to collect and expected behavior. It contains no results. Freeze one set of original images and reference answers before comparing models. Use the same questions, orientation, crop, answer cap, prompt and sampling settings. Score visual grounding with typed prompts first to isolate speech errors.

**Protocol**

- Record device, OS, RAM, free storage, app version, file hash, vision and decoder backends, thread settings and battery state. Use fixed brightness and similar starting temperature. Distinguish the first run with empty caches from later process restarts.
- For each viable configuration, time three process starts, then run the 20 cases in order with fresh conversations. Report median and slowest times, plus individual failures. Compare early and late runs for throttling. Repeat the finalist with the 20 questions spoken by the intended user. Keep original transcriptions for scoring only with consent.
- Use a monotonic clock. Measure model initialization, ASR duration, submit-to-first-visible-text, submit-to-final-text, TTS startup and microphone-release-to-first-audible-speech. Include reloads in user-facing latency. Record output length. Separate runs with a retained engine from runs that reload it.
- Sample [dumpsys meminfo](https://developer.android.com/tools/dumpsys) during load, image processing, decoding and speech. Report maximum **observed** PSS and RSS separately, plus available system memory. Sampling can miss spikes and driver memory. Use Android Studio Profiler or Perfetto for CPU and available GPU counters. Mark unavailable counters unknown.
- Log [thermal status](https://developer.android.com/reference/android/os/PowerManager), battery temperature where exposed and battery change over a fixed unplugged session. Keep battery measurements separate from powered USB profiling. Compare against an equal-duration idle screen. Battery temperature is not chip temperature.

```sh
# Replace with the installed app's package name.
PACKAGE=com.personalassistant
adb shell dumpsys meminfo "$PACKAGE"
adb shell dumpsys thermalservice
adb shell dumpsys battery
```

**Proposed prototype thresholds** — These are product targets for discussion, with no measured M42 results yet.

| Measure | Initial pass condition | If it fails |
|---|---|---|
| Grounding | At least 16/20 correct against the worksheet, including all four uncertainty cases. No invented exact identifier on unreadable evidence. | Inspect crops and prompt. Retest with a closer view or dedicated OCR. Narrow unsupported tasks. |
| Visual latency | Median first visible text within 8 s of submission and complete answer within 20 s, including any per-turn setup. | Compare two and four CPU threads, check reload cost and retest with shorter answers. |
| Voice | At least 18/20 questions retain intent and critical details before manual edits. Report word error rate separately. Median release-to-audio within 25 s. | Identify ASR, generation or synthesis bottleneck and retest that stage. Keep editable text. |
| Stability | All 20 turns complete without crash, process kill, sustained memory growth or severe thermal state. Stop a run at severe heat. | Release cached engines, reduce input buffers or switch models. Repeat from a cooled device. |
| Offline and control | Cold launch after setup with radios off. Complete photo, voice, answer and playback. No action without user confirmation. | Block sign-off until dependencies, permissions or routing are corrected. |

**Upgrade rule.** Keep 490M as the default. When the 490M answers miss important details, replay the same cases with 850M. Recommend the upgrade only if it improves the number of correct answers, preserves all four uncertainty cases and passes the same latency, voice, stability and offline targets. Report the additional RAM and time per answer. If it fails, revert to 490M. If neither meets the target, document the unsupported cases and preserve local OCR, notes and voice without network fallback.

**Switch tests.** Exercise 490M → 850M → 490M in one APK, restart after each selection and check for stale answers or leaked native memory. Cover absent 850M files, a mixed projector pair, interrupted import, insufficient space, first-request failure and cancellation during generation. Verify the previous profile and saved memories survive each failed switch.

## 6. Delivery sequence

| Milestone | Build | Evidence needed to proceed |
|---|---|---|
| M0 · Feasibility | Profile phone, package native runtime, import 490M and ask about a local photo | Stock device loads the verified pair and produces an image-grounded answer offline |
| M1 · Camera | One Compose screen, CameraX, typed question and retake | Correctly oriented image, denied-permission handling and successful import recovery |
| M2 · Image answers | Streaming, cancel, model profiles, replay harness and optional Read Label | Complete typed worksheet on 490M. Exercise switching and rollback on the development build before enabling 850M for users |
| M3 · Listen | Push-to-talk and editable transcription | Spoken worksheet, intent score, word error rate and retry behavior |
| M4 · Speak | Offline synthesis and playback controls | **First demo.** Cold-launch in airplane mode, photograph a board, speak the question and hear the answer. Repeat 20 turns with memory and thermal checks. |
| M5 · Remember | Explicit save, search and delete | Saved items survive restart. Discarded media and deleted items cannot be retrieved through the app. |
| M6 · Act | Notes, timers and reminders with confirmation | Test ambiguous duration, cancellation, duplicate taps, denied notifications, reboot and instructions printed inside images. |
| M7 · Verify | Full offline regression on the actual phone | Record final model hashes, build, device variant, timings and known failures. Verify after reboot, interrupted import and loss of permissions. |

**Stop at M4 for the first prototype review.** Make the decision about memory and tools with the measured visual and speech results in hand. A good first demo answers a visible component question and asks for a closer view when it cannot read the marking.
