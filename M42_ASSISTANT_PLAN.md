# Offline personal assistant for the Samsung Galaxy M42 5G

**Engineering plan · 19 December 2026 · Android prototype · Device validation pending**

Build one foreground interaction first. Take a photo of a circuit board, press to speak, ask what a visible component does, then see and hear a short answer in airplane mode. A blurry image should produce a request for a closer view. The user can correct the transcript or save the result.

**Decision** — Start with the chat checkpoint [OpenGVLab/InternVL3-1B](https://huggingface.co/OpenGVLab/InternVL3-1B) through its [LiteRT-LM export](https://huggingface.co/litert-community/InternVL3-1B). Benchmark the exact file on the M42 before building the full assistant. Use one vision-language model (VLM) for both image questions and short text questions. No training, conversion, second resident language model or server is needed for this trial.

**Assumptions to validate** — English speech first, one user, one photo per request, short answers, push-to-talk and local file installation. Treat the 6 GB phone as the design target. The 8 GB variant gets the same defaults until measured. Defer continuous video, wake words, autonomous actions, iOS and glasses hardware.

## 1. Which weights to install

| Role | Selected model or file | Rationale |
|---|---|---|
| Vision and short chat | [InternVL3-1B.litertlm](https://huggingface.co/litert-community/InternVL3-1B/tree/main) | Combines an INT8 InternViT-300M vision encoder and projector with an INT4 Qwen2.5-0.5B decoder. One 448 × 448 image uses 256 visual tokens in the export's 2,048-token context. |
| Smaller alternative | [SmolVLM2-500M.litertlm](https://huggingface.co/litert-community/SmolVLM2-500M) | Image path of HuggingFaceTB/SmolVLM2-500M-Video-Instruct. About 363 MB, 512 × 512 input. Reuse LiteRT-LM and test the same original photos. Smaller storage does not guarantee lower peak RAM or faster responses. |
| English speech to text | [sherpa-onnx-zipformer-small-en-2023-06-26](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/offline-transducer/zipformer-transducer-models.html) | Use the documented INT8 encoder and joiner, standard decoder and tokens.txt. Test the intended speaker's accent and electronics vocabulary. |
| End of speech, optional | [silero_vad.onnx](https://k2-fsa.github.io/sherpa/onnx/vad/silero-vad.html) | Add the 16 kHz sherpa export only if users need automatic stopping. Button release ends the first version's recording. |
| English speech output | [vits-piper-en_US-lessac-medium](https://k2-fsa.github.io/sherpa/onnx/tts/pretrained_models/vits.html) | Run locally in sherpa-onnx. Keep the voice, tokens and phonemizer data together. Test part numbers, units and abbreviations. |

**File identity matters.** The [export notes](https://huggingface.co/litert-community/InternVL3-1B/blob/main/README.md) describe a replacement on 15 November 2026 under the same name. The [published manifest](https://huggingface.co/litert-community/InternVL3-1B/blob/main/litertlm_manifest.json) identifies the proposed artifact below. These are publisher values. No weights were downloaded or measured here.

```text
file     InternVL3-1B.litertlm
bytes    738902016
SHA-256  6ab8028669a549823fca784a622f980c36bd4414242af86ee96409344f597e26
```

Use the instruction-tuned checkpoint above. The separate `-Pretrained` checkpoint is for further training. The deployed file includes the tokenizer and image settings. Apply its built-in normalization once. The 739 MB download excludes working buffers, context cache, runtime, driver allocations and speech models.

**Alternatives.** [FastVLM-0.5B](https://huggingface.co/litert-community/FastVLM-0.5B) is a secondary experiment if quality warrants another comparison. Its card specifies Apple's research model license. The [generic Gemma 4 E2B file](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/main/gemma-4-E2B-it.litertlm) lists 2.48 GB at review time. Reserve it for a later device or a measured quality gap with sufficient memory. If both small VLMs fail, keep voice notes, timers and offline text reading available and explicitly mark visual reasoning unavailable.

**Distribution review.** The upstream InternVL card describes MIT terms and an Apache-2.0 Qwen component. The export labels itself Apache-2.0. Record upstream, export, speech weights, phonemizer, voice and library notices separately before distribution. English recognition and an English voice do not establish Hindi or mixed-language support. If required, test a multilingual recognizer and matching voice on a separate language set before accepting voice quality.

## 2. First decision — does this handset support the experience?

[Samsung's launch specification](https://news.samsung.com/in/samsung-launches-fastestmonster-galaxy-m42-5g-its-most-affordable-5g-smartphone-in-india) lists a Snapdragon 750G, 6 or 8 GB RAM, 128 GB storage and Android 11 at launch. The current OS, available memory, ABI and free space are unknown. The published model tests used newer phones. Their text decoding rates cannot predict a photo-to-speech delay on the M42.

### M0 · Profile and test the export before committing to the app

With USB debugging authorized on the intended phone, record the following. Select its serial with `adb -s SERIAL` if several devices appear.

```sh
adb devices -l
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abilist
adb shell getprop ro.soc.model
adb shell "head -n 5 /proc/meminfo"
adb shell df -h /data
```

Check for `arm64-v8a`. Confirm installed RAM in Settings, excluding RAM Plus. MemTotal is kernel-visible memory and MemAvailable varies with workload. A blank SoC property is inconclusive. Budget free space for source files, installed copies, temporary imports and runtime caches. Removing the Gallery copy after evaluation can recover space.

1. On Android 12 or later, use [Google AI Edge Gallery](https://github.com/google-ai-edge/gallery/releases). Check the downloaded model's SHA-256, import the local file, enable image support and open **Ask Image**. On [Android 11](https://github.com/google-ai-edge/gallery/issues/652), or if import fails, test the same file in a minimal Kotlin screen using the selected AAR after checking its merged minimum SDK and ABI. Record any compatibility failure separately from model quality.
2. Disable cellular data and Wi-Fi, force-stop the app and relaunch. Ask about a clear board, a common object and an unreadable label. Start a fresh conversation for every image. Repeat on CPU and, when available, GPU. Record the Gallery version and visible backend settings. Gallery may hide the vision backend.
3. If one path gives coherent visual answers without crashing, proceed to the instrumented Android screen. A Gallery failure alone cannot distinguish an import issue from a runtime issue. If neither Android path works with InternVL, try SmolVLM2 on the same images before adding other features.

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
    R -->|Ask| V["VisionLanguageModel · LiteRT-LM"]
    R -->|Read label| O["Bundled OCR · original crop"]
    R -->|Explicit command| C["Parse and confirm"]
    C --> T["Notes, clock or reminder"]
    V --> A["Answer text"]
    O --> A
    T --> A
    A --> UI
    A --> S["SpeechSynthesizer · sherpa-onnx and AudioTrack"]
    UI -->|Save, search or delete| DB["Room and private image files"]
    P["Verified private model files"] -.-> V
    P -.-> ASR
    P -.-> S
```

### One request from capture to playback

1. **Capture.** Bind Preview and ImageCapture to the foreground lifecycle. Capture a single JPEG, correct orientation and show the exact crop. Use a bounded decode for the VLM and keep a higher-resolution crop temporarily for label reading. Avoid expanding a full 48 MP frame to a bitmap. Release camera buffers promptly.
2. **Listen.** Stop playback before recording. Capture mono 16 kHz PCM16 with a proposed 15-second limit. Release the microphone, transcribe offline and expose the editable text. Empty or unintelligible speech offers retry or typing. Discard raw audio after use.
3. **Route.** Default to Ask. Read Label runs bundled OCR on a focused crop and displays the raw string. A user can include that string as evidence in a follow-up. Explicit Notes, Timer and Reminder commands bypass the VLM. Only direct user input can request actions. Text from a photo, saved note or generated answer cannot authorize one.
4. **Answer.** Create a fresh conversation per photo and send image bytes followed by the question. Use the export's chat template. Start with a 96-token output limit and a short instruction such as “Name the visible object and explain its likely function in two sentences. If the marking is unclear, say what closer view you need.” Reserve the image, template and output budget inside 2,048 tokens. Drop old context first. Avoid injecting the whole chat or memory database.
5. **Speak.** Stream text to the display. Once generation finishes, close the conversation and synthesize the answer locally. Support stop and replay. A synthesis failure leaves the text visible. A new request cancels playback and ignores stale callbacks.
6. **Remember only on request.** Save the corrected question and answer, with the image separately opt-in. Search saved items locally by keyword. A user can attach a selected item to a later question. Show what was included. Delete removes both row and associated file.

### Runtime and data boundaries

- **One inference queue.** Run native work off the UI thread. Start with CPU vision and CPU decoding. Compare CPU vision with GPU decoding using the [Kotlin API](https://github.com/google-ai-edge/LiteRT-LM/blob/main/docs/api/kotlin/getting_started.md) and its optional Android GPU library declarations. Keep CPU as the recovery option. After a GPU crash, offer a CPU restart and avoid automatic retry loops.
- **Memory policy.** Initially release ASR before generation and the VLM before TTS. Measure reload time. Only retain the VLM between turns if the integrated memory and thermal tests pass. Close native resources on cancellation after active calls unwind. Release idle engines when backgrounded or under memory pressure. Never load both VLMs together.
- **Local installation.** Import individual files or a prepared speech directory through Android's picker. Use a bundled manifest with role, version, immutable source revision, file paths, size, SHA-256, license and input settings. Verify all files in staging before activation. Reject incomplete or mismatched imports and keep the previous working set. Store models in noBackupFilesDir and rebuildable artifacts in cache. No in-app downloader or WorkManager dependency for the first demo.
- **Privacy.** Request camera and microphone permissions only at use. Keep typing available if denied. Omit INTERNET and check the final merged manifest including optional OCR dependencies. Exclude saved content and Room from [cloud backup and transfer](https://developer.android.com/identity/data/autobackup). Clear temporary media on discard and clean stale files on next launch. Log timings and error codes without photos, audio, transcripts or answers.
- **Persistence.** Start with `Memory(id, createdAt, kind, question, body, imagePath?)` and `Reminder(id, dueAt, zoneId, body, state)`. Keep images outside SQLite. Use a stable request ID to avoid repeating actions on screen rotation. Maintain portable prompt text, model metadata and tool schemas for a later iOS client.

## 4. Android technology choices

These are proposed starting pins for the Android build. Resolve them together in the first Gradle build and freeze the working set in `libs.versions.toml`. No build or handset compatibility test has been performed.

| Area | Choice | Implementation scope |
|---|---|---|
| Platform | Kotlin 2.4.0, Jetpack Compose [BOM 2026.09.00](https://developer.android.com/develop/ui/compose/bom?authuser=11), Material 3, ViewModel, StateFlow, coroutines | Single activity and app module. Select a [compatible Android Gradle plugin](https://developer.android.com/build/kotlin-support), Compose compiler and KSP. Target arm64 for this trial. |
| Camera | [CameraX 1.7.0](https://developer.android.com/jetpack/androidx/releases/camera) | camera-camera2, camera-lifecycle and camera-view. No continuous image analysis. |
| Multimodal | [com.google.ai.edge.litertlm:litertlm-android:0.19.0](https://github.com/google-ai-edge/LiteRT-LM/releases/tag/v0.19.0) | Match the export's published Android test release for the first comparison. The upstream test used a native executable. Verify AAR loading, image input, cancellation and repeat use independently. |
| Voice | [sherpa-onnx-2.0.4.aar](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4) | Standard Android release AAR, AudioRecord and AudioTrack. Verify the release checksum and arm64 libraries. Use the same runtime for both speech directions. |
| Optional label reading | [Bundled ML Kit Latin text recognition 16.0.1](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) | Use com.google.mlkit:text-recognition for offline first use. Test small markings separately. Leave out if offline packaging checks fail. |
| Storage | [Room 2.8.5](https://developer.android.com/jetpack/androidx/releases/room) with KSP and SQLite | Add at the memory milestone. Use private files for photos and the model store. |
| Actions | Android [Clock intents](https://developer.android.com/reference/kotlin/android/provider/AlarmClock), [AlarmManager](https://developer.android.com/develop/background-work/services/alarms), [notifications](https://developer.android.com/develop/ui/compose/notifications/notification-permission) | Confirm parsed values first. Use ACTION_SET_TIMER with SET_ALARM and handle a missing Clock app. Report handoff accurately. Use inexact local reminders with disclosed potential delays, handle notification denial and restore pending reminders after reboot. |

## 5. Benchmark and selection rules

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
| Visual latency | Median first visible text within 8 s of submission and complete answer within 20 s, including any per-turn setup. | Compare GPU decoder, shorten answers and test SmolVLM2. |
| Voice | At least 18/20 questions retain intent and critical details before manual edits. Report word error rate separately. Median release-to-audio within 25 s. | Identify ASR, generation or synthesis bottleneck and retest that stage. Keep editable text. |
| Stability | All 20 turns complete without crash, process kill, sustained memory growth or severe thermal state. Stop a run at severe heat. | Release cached engines, reduce input buffers or switch models. Repeat from a cooled device. |
| Offline and control | Cold launch after setup with radios off. Complete photo, voice, answer and playback. No action without user confirmation. | Block sign-off until dependencies, permissions or routing are corrected. |

**Selection rule.** Keep InternVL if it passes. Adopt GPU decoding only if stable, equally accurate and at least 15% faster in median end-to-end time than CPU, or if it is the only passing path. Test SmolVLM2 when InternVL misses a target. Apply identical thresholds. If neither passes, report which capability failed and retain the useful offline subset. Do not silently fall back to network inference.

## 6. Delivery sequence

| Milestone | Build | Evidence needed to proceed |
|---|---|---|
| M0 · Feasibility | Profile phone, verify weights, run the three-photo smoke test | Device record, working model and candidate backend, or documented failure and fallback result |
| M1 · Camera | One Compose screen, local import, CameraX, typed question and retake | Correctly oriented image, denied-permission handling and successful import recovery |
| M2 · Image answers | LiteRT-LM adapter, streamed text, cancel, timings and optional Read Label | Complete typed worksheet and select the model/backend using the rules above |
| M3 · Listen | Push-to-talk and editable transcription | Spoken worksheet, intent score, word error rate and retry behavior |
| M4 · Speak | Offline synthesis and playback controls | **First demo.** Cold-launch in airplane mode, photograph a board, speak the question and hear the answer. Repeat 20 turns with memory and thermal checks. |
| M5 · Remember | Explicit save, search and delete | Saved items survive restart. Discarded media and deleted items cannot be retrieved through the app. |
| M6 · Act | Notes, timers and reminders with confirmation | Test ambiguous duration, cancellation, duplicate taps, denied notifications, reboot and instructions printed inside images. |
| M7 · Verify | Full offline regression on the actual phone | Record final model hashes, build, device variant, timings and known failures. Verify after reboot, interrupted import and loss of permissions. |

**Stop at M4 for the first prototype review.** Make the decision about memory and tools with the measured visual and speech results in hand. A good first demo answers a visible component question and asks for a closer view when it cannot read the marking.
