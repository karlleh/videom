\# Android Mobile Video Editor Technical Specification



Status: proposed

Target: Android 15+ (API 35+), primary validation target Samsung Galaxy S25+ (arm64-v8a)

Repository: create a separate GitHub repository for the mobile project



\## 1. Objective



Create a native Android video editor with:



\- Import for one or more videos and audio files.

\- Preview and seek through a multi-track timeline.

\- Split, trim, move, and delete video and audio clips.

\- Playback-speed selection.

\- Independent mute controls for embedded video audio and imported audio.

\- MP4 export and, optionally, MP3 export.

\- Android scoped-storage support and compatibility with Samsung and third-party document providers.



Start this as an independent greenfield repository. Keep it mobile-only and choose Android-native data models, storage, media, and UI patterns.



\## 2. Product scope



\### 2.1 MVP



1\. Import videos and audio using the Android document picker.

2\. Preserve persistent read access where supported.

3\. Inspect duration and media streams.

4\. Display separate video and audio timeline tracks.

5\. Select clips and:

&#x20;  - split at the playhead;

&#x20;  - trim start/end;

&#x20;  - drag/reposition;

&#x20;  - delete.

6\. Provide undo for timeline edits, with a practical maximum such as 100 states.

7\. Provide timeline seek and 0.5x, 0.75x, 1x, 1.25x, 1.5x, and 2x playback.

8\. Provide independent mute controls for embedded video audio and imported audio.

9\. Export H.264/AAC MP4 with:

&#x20;  - progress;

&#x20;  - cancellation;

&#x20;  - source or 1080p maximum resolution policy;

&#x20;  - one conservative default quality preset.

10\. Save output through a user-selected destination or MediaStore Downloads.



\### 2.2 Phase 2



\- H.265 and AV1 when codec support is reliable.

\- Hardware/software encoder selection and capability probes.

\- Multiple video sources and clips.

\- Mixed timeline MP3 export.

\- Project save/load.

\- Thumbnails and waveforms.

\- Background export and foreground notifications.

\- Undo/redo.

\- 4K policy and storage/memory safeguards.



\### 2.3 Explicit exclusions



\- Wrappers for non-Android binaries or executables.

\- Non-touch interaction assumptions.

\- Vendor-specific GPU encoder assumptions.

\- Arbitrary external project-format interchange.

\- Legacy unrestricted external-storage access.



\## 3. Recommended implementation



Use a Kotlin + Jetpack Compose + AndroidX Media3 implementation.



\- Compose for touch-first UI and Android lifecycle integration.

\- Media3 ExoPlayer or a native preview controller for playback.

\- Android SAF APIs for document selection.

\- Android Media APIs or a controlled native pipeline for metadata/export.

\- Gradle version catalogs and Android Studio/NDK tooling.



For the MVP, prefer Android-native media APIs or Media3 Transformer. Use native FFmpeg only if a prototype demonstrates that Android APIs cannot meet the required timeline/export behavior.



\## 4. Architecture



Use MVVM with a pure Kotlin editor core.



```text

app/

&#x20; ui/

&#x20;   editor/

&#x20;   timeline/

&#x20;   player/

&#x20;   export/

&#x20; domain/

&#x20;   model/

&#x20;   timeline/

&#x20;   export/

&#x20; data/

&#x20;   media/

&#x20;   project/

&#x20; platform/

&#x20;   android/

media-android/

editor-core/

```



Suggested Gradle modules:



```text

:app

:editor-core

:media-android

```



Keep Android `Uri` values and framework types out of `editor-core` initially. The core can operate on source IDs and source-independent time values.



\### 4.1 UI



\- Compose screens and reusable components.

\- Collect `StateFlow` from `EditorViewModel`.

\- Keep media process, export, and `Uri` operations out of Composables.



\### 4.2 ViewModel



\- Holds UI/editor state.

\- Calls pure domain operations.

\- Receives media metadata and export events.



\### 4.3 Domain



\- Immutable project/edit models.

\- Pure split, trim, move, delete, validation, and timeline-duration operations.

\- Pure export-plan validation.



\### 4.4 Media Android



\- SAF operations.

\- Metadata.

\- Preview player.

\- Thumbnails/waveforms.

\- Export orchestration.



\### 4.5 Persistence



\- Room or DataStore for app state/projects.

\- Persist a `Uri` only with provider and permission recovery rules.



\## 5. Data model



Use timeline time in microseconds for calculations. Convert to seconds only at UI/media boundaries.



```kotlin

data class VideoSource(

&#x20;   val id: SourceId,

&#x20;   val uri: Uri,

&#x20;   val displayName: String,

&#x20;   val durationUs: Long,

&#x20;   val width: Int,

&#x20;   val height: Int,

&#x20;   val frameRate: Double?,

&#x20;   val rotationDegrees: Int,

&#x20;   val hasAudio: Boolean,

)



data class AudioSource(

&#x20;   val id: SourceId,

&#x20;   val uri: Uri,

&#x20;   val displayName: String,

&#x20;   val durationUs: Long,

)



data class VideoClip(

&#x20;   val id: ClipId,

&#x20;   val sourceId: SourceId,

&#x20;   val sourceStartUs: Long,

&#x20;   val sourceEndUs: Long,

&#x20;   val timelinePositionUs: Long,

)



data class AudioClip(

&#x20;   val id: ClipId,

&#x20;   val sourceId: SourceId,

&#x20;   val sourceStartUs: Long,

&#x20;   val sourceEndUs: Long,

&#x20;   val timelinePositionUs: Long,

)



data class EditorProject(

&#x20;   val videoSources: List<VideoSource>,

&#x20;   val audioSources: List<AudioSource>,

&#x20;   val videoClips: List<VideoClip>,

&#x20;   val audioClips: List<AudioClip>,

&#x20;   val playbackSpeed: Double,

&#x20;   val muteEmbeddedVideoAudio: Boolean,

&#x20;   val muteAddedAudio: Boolean,

)

```



Android `Uri` may remain platform-specific unless the core module is deliberately made Android-aware.



\## 6. Timeline semantics



\- `sourceStartUs`/`sourceEndUs` define source bounds.

\- `timelinePositionUs` defines the clip start on the timeline.

\- Timeline duration of a source range at playback speed:



&#x20; `(sourceEndUs - sourceStartUs) / playbackSpeed`



\- Timeline duration is the maximum of all video/audio clip positions plus their timeline durations.

\- Source time for timeline time `t`:



&#x20; `sourceStartUs + (t - timelinePositionUs) \* playbackSpeed`



\- Empty timeline regions should render safely (for example, black video/silence for preview/export).

\- No clip may have a negative position or non-positive source duration.

\- Source end must not exceed source duration.

\- Playback speed must be in the supported allowlist or be rejected.



Use integer microseconds and round consistently. Do not use floating-point values for invariant checks.



\## 7. User interactions



\- \*\*Import video:\*\* document picker and metadata validation.

\- \*\*Add video:\*\* append a source clip to the timeline.

\- \*\*Add audio:\*\* place at the current playhead.

\- \*\*Select:\*\* show handles and context actions.

\- \*\*Split:\*\* split a selected/active clip at the playhead when inside clip bounds.

\- \*\*Trim:\*\* drag start/end handles with minimum-duration and source-bound checks.

\- \*\*Move:\*\* drag horizontally at the current timeline zoom.

\- \*\*Seek:\*\* ruler or track tap.

\- \*\*Undo:\*\* restore recent split, trim, move, or delete operations.

\- \*\*Mute:\*\* independently control embedded video audio and added audio.

\- \*\*Export:\*\* format, resolution/quality, estimated time/size, and destination.



Touch targets should be at least 48dp. Support portrait and landscape. Validate edge-to-edge layout, gesture navigation, large fonts, and display-density changes.



\## 8. Preview



Use Media3 ExoPlayer or an Android native preview controller for MVP.



The preview controller should:



1\. Map timeline time to active clips.

2\. Seek the relevant source.

3\. Swap source players/media sources when the active clip changes.

4\. Apply global speed.

5\. Apply mute policies.



If reliable source switching is unavailable in the selected preview stack, prototype a custom native preview path. Keep preview and export mutable state separate.



For added audio, compose offset audio media sources or use a dedicated synchronized audio player for MVP. Document limitations clearly.



Handle:



\- activity/process lifecycle;

\- audio focus;

\- headphones/Bluetooth changes;

\- app backgrounding;

\- pause/seek;

\- player disposal;

\- URI permission loss.



\## 9. Media metadata



Use `MediaMetadataRetriever`, `MediaExtractor`, or `MediaStore`/SAF APIs. Run metadata work off the main thread and bound retriever operations.



Initial metadata:



\- duration;

\- width/height;

\- rotation;

\- frame rate if available;

\- presence of video/audio;

\- MIME/codec;

\- file size.



Fallback behavior:



\- metadata failure: show an actionable error;

\- unknown frame rate: use 30 fps for UI only;

\- unknown rotation: normalize before preview/export;

\- unsupported input: offer a transcode/import workflow in later phases.



Do not treat 0-byte or unknown-duration URIs as valid clips.



\## 10. Export design



Create an export-plan boundary:



```text

EditorProject + ExportRequest

&#x20; -> ExportPlan

&#x20; -> Android ExportEngine

&#x20; -> progress/cancel events

&#x20; -> MediaStore/SAF output

```



Suggested interfaces:



```kotlin

interface ExportEngine {

&#x20;   suspend fun probeCapabilities(): ExportCapabilities

&#x20;   fun export(request: ExportRequest, sink: ExportSink): Flow<ExportEvent>

&#x20;   suspend fun cancel(jobId: ExportJobId)

}



sealed interface ExportEvent {

&#x20;   data class Progress(val fraction: Float, val etaMs: Long?) : ExportEvent

&#x20;   data object Completed : ExportEvent

&#x20;   data class Failed(val code: ExportErrorCode, val message: String) : ExportEvent

&#x20;   data object Cancelled : ExportEvent

}

```



\### 10.1 MP4 MVP



Initial output policy:



\- container: MP4;

\- video: H.264;

\- audio: AAC;

\- hardware H.264 preferred, software fallback;

\- source or 1080p maximum;

\- source frame rate or 30 fps if unknown;

\- one conservative quality preset.



An export plan should explicitly represent:



\- source URI and source time range;

\- timeline position;

\- speed;

\- rotation;

\- audio inclusion/mute;

\- target resolution/frame rate;

\- gaps;

\- output codec/profile/quality.



Engine options:



\- \*\*Media3 Transformer:\*\* evaluate for MVP simplicity and timeline composition support.

\- \*\*Android MediaCodec/MediaMuxer:\*\* useful for controlled native Android encoding.

\- \*\*Native FFmpeg:\*\* useful for complex multi-source timelines/gaps/audio mixing, but requires NDK/JNI packaging.



For each option, prototype:



\- two clips from two sources;

\- a gap;

\- audio mixing;

\- 1.5x speed;

\- portrait/rotated source;

\- cancel/restart.



Android hardware codec availability is not universal. Probe encoders and fall back. Do not assume particular vendor encoders.



If native FFmpeg is bundled:



\- package arm64-v8a;

\- use CMake/NDK and JNI;

\- map SAF URIs to file descriptors/content streams;

\- expose progress/cancellation;

\- document native ABI and third-party licenses;

\- consider other ABIs only for an explicitly stated compatibility requirement.



\### 10.2 MP3 MVP



Keep MP3 export disabled until timeline mixing, gaps, trim, and speed can be implemented correctly. Alternatively, support one clearly documented added-audio subset. Do not claim timeline parity unless tested.



\## 11. Export-engine evaluation



\### Option A: Media3 Transformer



Candidate for MVP. Verify support for required:



\- trims;

\- source composition;

\- speed;

\- rotation;

\- gaps/black;

\- audio mixing;

\- cancellation.



\### Option B: FFmpeg native arm64



Candidate for complex filter graphs. Requires:



\- NDK wrapper;

\- URI/file-descriptor mapping;

\- temp-file policy;

\- progress/cancellation bridge;

\- licensing/compliance work.



\### Option C: MediaCodec/MediaMuxer



Candidate for a custom Android-native implementation. Requires:



\- decoder/encoder timestamp handling;

\- frame scheduling;

\- audio mixing;

\- muxer track management;

\- encoder-format/color handling.



\## 12. Storage and permissions



\- Use SAF `ACTION\_OPEN\_DOCUMENT`/`ACTION\_CREATE\_DOCUMENT` for user-selected files.

\- Use `READ\_MEDIA\_VIDEO`/`READ\_MEDIA\_AUDIO` only if MediaStore browsing is required.

\- Request runtime media permissions only for that UX.

\- Avoid broad legacy external-storage access.

\- Use persistable read permission where supported.

\- Save to Downloads or a user-selected SAF destination.

\- Temporary files: app cache or export staging directory; clean reliably.

\- Do not persist raw filesystem paths as the only content reference.

\- Follow foreground data/background restrictions for exports.



\## 13. Background export



Use a foreground `Service` or WorkManager foreground implementation for exports that may continue outside the app.



\- persistent notification with progress/cancel;

\- foreground-service policy;

\- service shutdown only after terminal state;

\- process-death or interrupted-export behavior;

\- progress in Room/DataStore/UI;

\- no assumptions about always-on connectivity or CPU/network availability.



Use WorkManager for deferrable exports and a foreground service for immediate user-requested exports.



\## 14. Project structure



Example repository layout:



```text

android-video-editor/

&#x20; app/

&#x20;   src/main/

&#x20;     AndroidManifest.xml

&#x20;     kotlin/

&#x20;       ui/

&#x20;       editor/

&#x20;       platform/

&#x20; editor-core/

&#x20;   src/main/kotlin/

&#x20;     model/

&#x20;     timeline/

&#x20;     export/

&#x20; media-android/

&#x20;   src/main/

&#x20;     kotlin/

&#x20;     jni/

&#x20; gradle/libs.versions.toml

&#x20; settings.gradle.kts

&#x20; build.gradle.kts

```



Start with `:app` and extract modules when boundaries are stable.



\## 15. Dependencies



Use a Gradle version catalog and:



\- Kotlin and coroutines;

\- AndroidX Core/KTX, Activity, Lifecycle;

\- Compose and Navigation;

\- Material 3;

\- Media3 ExoPlayer/Transformer;

\- Room or DataStore;

\- WorkManager;

\- NDK/CMake only if native media is required.



Run Android lint and dependency checks in CI.



\## 16. Error handling



Recommended error codes:



\- URI\_PERMISSION\_LOST

\- SOURCE\_NOT\_FOUND

\- UNSUPPORTED\_CONTAINER

\- UNSUPPORTED\_CODEC

\- NO\_VIDEO\_TRACK

\- NO\_ENCODER

\- ENCODER\_INITIALIZATION\_FAILED

\- OUTPUT\_CREATION\_FAILED

\- INSUFFICIENT\_STORAGE

\- EXPORT\_CANCELLED

\- PROCESS\_DIED

\- UNKNOWN



Show concise messages and retry options where appropriate. Advanced details may include an export diagnostic ID.



Do not silently continue after invalid timeline or export-plan data.



\## 17. Security and privacy



\- Process media locally.

\- Request only required permissions.

\- Avoid copying all selected content unless needed.

\- Redact URIs in logs.

\- Add telemetry only with consent and a privacy policy.

\- Sand-box and clean native/JNI staging files.

\- Include all third-party licenses and required source/compliance notices.



\## 18. Testing



\### 18.1 JVM/unit tests



\- split at start/middle/end;

\- trim minimum/invalid bounds;

\- move and delete;

\- timeline duration;

\- source mapping;

\- speed;

\- mute;

\- undo snapshots;

\- export-plan validation.



\### 18.2 Android instrumentation tests



\- SAF import/save;

\- persistable URI recovery;

\- permission loss;

\- orientation/process recreation;

\- preview seek/source switching;

\- encoder capability;

\- foreground export cancel/completion;

\- low-storage behavior;

\- Samsung S25+ portrait/rotated/4K smoke tests.



\### 18.3 Media fixtures



Use locally generated or appropriately licensed fixtures:



\- H.264/AAC MP4;

\- HEVC MP4;

\- portrait video with rotation metadata;

\- MP4 with no audio;

\- odd dimensions;

\- MOV;

\- MP3/WAV;

\- optional MKV/WebM;

\- optional 4K, 10-bit, and variable-frame-rate samples.



Do not commit proprietary or unlicensed media.



\## 19. Acceptance criteria



MVP is complete when:



\- the app installs on the target arm64 device and starts cold;

\- users can SAF-import supported MP4/MOV/MP3/WAV files;

\- split, trim, move, delete, and undo behave deterministically;

\- speed and mute controls affect preview;

\- preview synchronization remains within the validated target;

\- MP4 export completes and the output opens from Android Gallery/Files;

\- export is cancellable and reports progress;

\- process recreation does not corrupt project/export state;

\- broad storage permission is not required for SAF flows;

\- invalid media and low-storage cases produce actionable errors;

\- 1080p and 4K source smoke tests pass.



Set a measured preview-sync tolerance per engine; do not promise a value without device testing.



\## 20. Implementation milestones



\### Milestone 1: Android shell and import



\- Compose shell;

\- SAF import/save;

\- metadata;

\- in-memory project.



\### Milestone 2: Domain/timeline



\- core types;

\- split/trim/move/delete;

\- undo;

\- tests.



\### Milestone 3: Preview



\- preview controller;

\- timeline seek;

\- speed/mute;

\- lifecycle/audio focus.



\### Milestone 4: Export MVP



\- choose engine;

\- export-plan prototype;

\- two-source/gap/audio/speed test;

\- progress/cancel/output.



\### Milestone 5: Hardening



\- foreground export;

\- process recreation;

\- low-storage/permission cases;

\- Samsung device validation;

\- release setup.



\## 21. Recommended initial decisions



Record decisions for:



1\. API-level floor.

2\. MVP format/codec support.

3\. Export engine.

4\. MP3 MVP scope.

5\. Project persistence scope.

6\. 4K support policy.

7\. Supported ABI set.



For the fastest credible mobile MVP, create a separate Android repository and implement: SAF/import → pure timeline core → preview → MP4 export. Defer native FFmpeg until an export prototype proves that Android APIs cannot meet the MVP.



