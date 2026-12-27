# Videom

Native Android video editor targeting Android 15+ (API 35+) and based on `APP_REQUIREMENTS_SPECIFICATION.md`.

## Implemented MVP

- Compose editor with edge-to-edge system-bar insets and portrait/landscape scrolling.
- SAF import of multiple video or audio documents, metadata/track validation, and persistent URI permissions where providers support them.
- Video preview with timeline seeking, playback speeds from 0.5x to 2x, independent embedded-video and added-audio mute, and lifecycle cleanup.
- Separate video/audio timeline tracks with selection, drag repositioning, split, trim/extend, delete, and up to 100 undo snapshots.
- Autosaved project/timeline state using app-private preferences, plus versioned JSON project save/load through SAF. Loading checks for missing persisted source grants; project files retain URI references and do not copy media, so media may need to be re-imported on another device.
- MP4 export through AndroidX Media3 Transformer to a user-selected SAF destination, H.264/AAC, progress, cancellation, and a 1080p maximum for larger sources.
- JVM tests for timeline split, trim, duration, source-time mapping, move validation, and deletion.

## Export limitations

The current Media3 Composition adapter exports continuous video sequences. It reports an actionable error instead of silently changing timing when video clips contain gaps/overlaps or when added-audio clips do not form one continuous sequence starting at 00:00. Background/foreground-service export, process-death recovery of active exports, MP3 export, and waveforms/thumbnails remain out of scope for this MVP.

## Open and install

1. Install Android Studio with Android SDK Platform 37 and Build Tools 36.0.0. Use JDK 17 or newer.
2. Open `android-video-editor/` in Android Studio.
3. Allow Gradle sync to download the Android plugin and dependencies.
4. Connect an Android 15+ device or start an API 37 emulator.
5. Run the `app` configuration.

For command-line builds, use `gradlew.bat assembleDebug`. The wrapper downloads Gradle 9.9.4 on first use. Install the resulting APK from `app\build\outputs\apk\debug\app-debug.apk`.
