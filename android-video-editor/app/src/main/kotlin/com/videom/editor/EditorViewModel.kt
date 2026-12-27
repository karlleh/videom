package com.videom.editor

import android.app.Application
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.videom.editor.domain.AudioClip
import com.videom.editor.domain.EditorProject
import com.videom.editor.domain.TimelineClip
import com.videom.editor.domain.TimelineOperations
import com.videom.editor.domain.VideoClip
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

enum class ExportResolution(val label: String, val maxDimensionPx: Int?) {
    ORIGINAL("Original", null),
    FULL_HD("1080p", 1_080),
    HD("720p", 720),
    SD("480p", 480)
}

enum class ExportCompression(val label: String, val bitrateMultiplier: Double) {
    HIGH("High quality", 1.5),
    BALANCED("Balanced", 1.0),
    SMALL_FILE("Small file", 0.55)
}

data class EditorUiState(
    val project: EditorProject = EditorProject(),
    val selectedClipId: String? = null,
    val playheadUs: Long = 0L,
    val seekVersion: Long = 0L,
    val message: String = "Import video or audio to begin",
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
    val exportResolution: ExportResolution = ExportResolution.FULL_HD,
    val exportCompression: ExportCompression = ExportCompression.BALANCED
)

@OptIn(FlowPreview::class)
@UnstableApi
class EditorViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = _state.asStateFlow()
    private val undoStates = ArrayDeque<UndoSnapshot>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val preferences = application.getSharedPreferences(PREFERENCES_NAME, Application.MODE_PRIVATE)
    private var transformer: Transformer? = null
    private var stagingFile: File? = null
    private var exportCancelled = false
    private var progressRunnable: Runnable? = null

    init {
        restoreExportSettings()
        restoreProject()
        viewModelScope.launch {
            _state.map { Triple(it.project, it.playheadUs, it.selectedClipId) }
                .distinctUntilChanged()
                .debounce(500L)
                .collect { (project, playheadUs, selectedClipId) ->
                    preferences.edit {
                        putString(PROJECT_KEY, project.toJson())
                        putLong(PLAYHEAD_KEY, playheadUs)
                        putString(SELECTED_CLIP_KEY, selectedClipId)
                    }
                }
        }
    }

    fun saveProject(uri: Uri) {
        val projectSnapshot = _state.value.project
        viewModelScope.launch {
            try {
                val json = withContext(Dispatchers.Default) { projectSnapshot.toJson() }
                withContext(Dispatchers.IO) {
                    val output = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("The selected destination could not be opened.")
                    output.bufferedWriter(StandardCharsets.UTF_8).use { it.write(json) }
                }
                _state.value = _state.value.copy(message = "Project saved")
            } catch (error: Exception) {
                _state.value = _state.value.copy(message = "Could not save project: ${error.message ?: "destination unavailable"}")
            }
        }
    }

    fun loadProject(uri: Uri) {
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val project = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("The selected project file could not be opened.")
                    val json = input.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    JSONObject(json).toProject()
                }
                val permissions = context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
                val missingSources = allClips(project).any { it.uri !in permissions }
                val firstClip = allClips(project).firstOrNull()
                undoStates.clear()
                val previous = _state.value
                _state.value = previous.copy(
                    project = project,
                    selectedClipId = firstClip?.id,
                    playheadUs = 0L,
                    seekVersion = previous.seekVersion + 1,
                    message = if (missingSources) {
                        "Project loaded. Re-import any media whose document access is unavailable."
                    } else {
                        "Project loaded"
                    }
                )
            } catch (error: Exception) {
                _state.value = _state.value.copy(message = "Could not load project: ${error.message ?: "invalid project file"}")
            }
        }
    }

    fun importMedia(uris: List<Uri>, audioOnly: Boolean, hasTemporaryAccessOnly: Boolean = false) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            var imported = 0
            var lastError: String? = null
            for (uri in uris) {
                try {
                    val clip = withContext(Dispatchers.IO) { readClip(uri, audioOnly) }
                    var positionedClip: TimelineClip = clip
                    updateProject { project ->
                        when (clip) {
                            is VideoClip -> {
                                val videoClip = clip.copy(timelinePositionUs = project.durationUs)
                                positionedClip = videoClip
                                project.copy(videoClips = project.videoClips + videoClip)
                            }
                            is AudioClip -> {
                                val audioClip = clip.copy(timelinePositionUs = _state.value.playheadUs)
                                positionedClip = audioClip
                                project.copy(audioClips = project.audioClips + audioClip)
                            }
                        }
                    }
                    val state = _state.value
                    _state.value = state.copy(
                        selectedClipId = positionedClip.id,
                        playheadUs = positionedClip.timelinePositionUs,
                        seekVersion = state.seekVersion + 1
                    )
                    imported++
                } catch (error: Exception) {
                    lastError = error.message ?: "Unable to read selected media"
                }
            }
            val message = when {
                imported == 0 -> lastError ?: "No media was imported"
                hasTemporaryAccessOnly -> "$imported file${if (imported == 1) "" else "s"} imported. The document provider did not allow persistent access; re-import after restarting the app."
                lastError != null -> "$imported file${if (imported == 1) "" else "s"} imported; another file was skipped: $lastError"
                else -> "$imported file${if (imported == 1) "" else "s"} imported"
            }
            _state.value = _state.value.copy(message = message)
        }
    }

    fun selectClip(id: String) {
        val state = _state.value
        val clip = allClips(state.project).firstOrNull { it.id == id }
        _state.value = state.copy(
            selectedClipId = id,
            playheadUs = clip?.timelinePositionUs ?: state.playheadUs,
            seekVersion = state.seekVersion + 1
        )
    }

    fun seekTo(positionUs: Long) {
        val state = _state.value
        _state.value = state.copy(
            playheadUs = positionUs.coerceIn(0L, state.project.durationUs),
            seekVersion = state.seekVersion + 1
        )
    }

    fun updatePlaybackPosition(positionUs: Long) {
        val state = _state.value
        _state.value = state.copy(playheadUs = positionUs.coerceIn(0L, state.project.durationUs))
    }

    fun setPlaybackSpeed(speed: Double) {
        if (speed !in TimelineOperations.SUPPORTED_SPEEDS) return
        _state.value = _state.value.copy(
            project = _state.value.project.copy(playbackSpeed = speed),
            message = "Playback speed: ${speed}x"
        )
    }

    fun toggleEmbeddedMute() {
        val project = _state.value.project
        _state.value = _state.value.copy(project = project.copy(muteEmbeddedVideoAudio = !project.muteEmbeddedVideoAudio))
    }

    fun toggleAddedAudioMute() {
        val project = _state.value.project
        _state.value = _state.value.copy(project = project.copy(muteAddedAudio = !project.muteAddedAudio))
    }

    fun splitSelected() {
        val state = _state.value
        val videoClip = state.project.videoClips.firstOrNull { it.id == state.selectedClipId }
        val audioClip = state.project.audioClips.firstOrNull { it.id == state.selectedClipId }
        val pieces = videoClip?.let { TimelineOperations.split(it, state.playheadUs, state.project.playbackSpeed) }
            ?: audioClip?.let { TimelineOperations.split(it, state.playheadUs, state.project.playbackSpeed) }
        if (pieces == null) {
            _state.value = state.copy(message = "Move the playhead inside the selected clip")
            return
        }
        saveUndo(state)
        val project = if (videoClip != null) {
            state.project.copy(videoClips = state.project.videoClips.flatMap { clip ->
                if (clip.id == videoClip.id) pieces.filterIsInstance<VideoClip>() else listOf(clip)
            })
        } else {
            state.project.copy(audioClips = state.project.audioClips.flatMap { clip ->
                if (clip.id == audioClip?.id) pieces.filterIsInstance<AudioClip>() else listOf(clip)
            })
        }
        _state.value = state.copy(project = project, selectedClipId = pieces.last().id, message = "Clip split")
    }

    fun trimSelectedStart(forward: Boolean) = editSelectedClip("Trim start") { clip ->
        TimelineOperations.trimStart(
            clip,
            clip.sourceStartUs + if (forward) TRIM_STEP_US else -TRIM_STEP_US,
            _state.value.project.playbackSpeed
        )
    }

    fun trimSelectedEnd(shorten: Boolean) = editSelectedClip("Trim end") { clip ->
        TimelineOperations.trimEnd(clip, clip.sourceEndUs + if (shorten) -TRIM_STEP_US else TRIM_STEP_US)
    }

    fun moveClipTo(clipId: String, positionUs: Long) {
        val state = _state.value
        val clip = allClips(state.project).firstOrNull { it.id == clipId } ?: return
        val moved = TimelineOperations.move(clip, positionUs)
        if (moved == null) {
            _state.value = state.copy(message = "Clip cannot be moved before the start of the timeline")
            return
        }
        saveUndo(state)
        val project = when (moved) {
            is VideoClip -> state.project.copy(videoClips = state.project.videoClips.map { if (it.id == clipId) moved else it })
            is AudioClip -> state.project.copy(audioClips = state.project.audioClips.map { if (it.id == clipId) moved else it })
        }
        _state.value = state.copy(project = project, selectedClipId = clipId, message = "Clip moved")
    }

    fun deleteSelected() {
        val state = _state.value
        val selected = state.selectedClipId
        if (selected == null) {
            _state.value = state.copy(message = "Select a clip to delete")
            return
        }
        saveUndo(state)
        val project = TimelineOperations.delete(state.project, selected)
        _state.value = state.copy(
            project = project,
            selectedClipId = null,
            playheadUs = state.playheadUs.coerceAtMost(project.durationUs),
            seekVersion = state.seekVersion + 1,
            message = "Clip deleted"
        )
    }

    fun undo() {
        val previous = undoStates.removeLastOrNull()
        if (previous == null) {
            _state.value = _state.value.copy(message = "Nothing to undo")
            return
        }
        val state = _state.value
        _state.value = state.copy(
            project = previous.project,
            selectedClipId = previous.selectedClipId,
            playheadUs = previous.playheadUs.coerceAtMost(previous.project.durationUs),
            seekVersion = state.seekVersion + 1,
            message = "Edit undone"
        )
    }

    fun setExportResolution(resolution: ExportResolution) {
        preferences.edit { putString(EXPORT_RESOLUTION_KEY, resolution.name) }
        _state.value = _state.value.copy(exportResolution = resolution)
    }

    fun setExportCompression(compression: ExportCompression) {
        preferences.edit { putString(EXPORT_COMPRESSION_KEY, compression.name) }
        _state.value = _state.value.copy(exportCompression = compression)
    }

    fun startExport(destination: Uri) {
        val state = _state.value
        if (state.isExporting) return
        val project = state.project
        try {
            val composition = buildComposition(project, state.exportResolution)
            exportCancelled = false
            val output = File.createTempFile("videom-export-", ".mp4", getApplication<Application>().cacheDir)
            stagingFile = output
            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: androidx.media3.transformer.ExportResult) {
                    progressRunnable?.let { mainHandler.removeCallbacks(it) }
                    viewModelScope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                validateStagedMp4(output)
                                val resolver = getApplication<Application>().contentResolver
                                val outputStream = resolver.openOutputStream(destination, "wt")
                                    ?: throw IOException("Could not open the selected export destination")
                                val copiedBytes = output.inputStream().use { source ->
                                    outputStream.use { target -> source.copyTo(target) }
                                }
                                if (copiedBytes != output.length()) {
                                    throw IOException("The complete MP4 could not be written to the selected destination")
                                }
                            }
                            _state.value = _state.value.copy(isExporting = false, exportProgress = 1f, message = "MP4 saved")
                        } catch (error: Exception) {
                            _state.value = _state.value.copy(
                                isExporting = false,
                                message = "Export could not be finalized: ${error.message ?: "output write failed"}"
                            )
                        } finally {
                            output.delete()
                            stagingFile = null
                            transformer = null
                        }
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: androidx.media3.transformer.ExportResult,
                    exportException: androidx.media3.transformer.ExportException
                ) {
                    progressRunnable?.let { mainHandler.removeCallbacks(it) }
                    output.delete()
                    stagingFile = null
                    transformer = null
                    if (!exportCancelled) {
                        _state.value = _state.value.copy(
                            isExporting = false,
                            message = "Export failed: ${exportException.message ?: "unsupported media or encoder error"}"
                        )
                    }
                }
            }
            val encoderSettings = VideoEncoderSettings.Builder()
                .setBitrate(requestedVideoBitrate(project, state.exportResolution, state.exportCompression))
                .build()
            val encoderFactory = DefaultEncoderFactory.Builder(getApplication())
                .setRequestedVideoEncoderSettings(encoderSettings)
                .build()
            val activeTransformer = Transformer.Builder(getApplication())
                .setEncoderFactory(encoderFactory)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(listener)
                .build()
            transformer = activeTransformer
            _state.value = _state.value.copy(isExporting = true, exportProgress = 0f, message = "Export started")
            activeTransformer.start(composition, output.absolutePath)
            pollProgress(activeTransformer)
        } catch (error: Exception) {
            stagingFile?.delete()
            stagingFile = null
            transformer = null
            _state.value = _state.value.copy(isExporting = false, message = error.message ?: "Export could not be started")
        }
    }

    fun cancelExport() {
        val active = transformer ?: return
        exportCancelled = true
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        active.cancel()
        stagingFile?.delete()
        stagingFile = null
        transformer = null
        _state.value = _state.value.copy(isExporting = false, message = "Export cancelled")
    }

    private fun pollProgress(activeTransformer: Transformer) {
        val holder = ProgressHolder()
        val runnable = object : Runnable {
            override fun run() {
                if (transformer !== activeTransformer) return
                if (activeTransformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    _state.value = _state.value.copy(exportProgress = (holder.progress / 100f).coerceIn(0f, 1f))
                }
                mainHandler.postDelayed(this, 400L)
            }
        }
        progressRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun validateStagedMp4(file: File) {
        if (!file.isFile || file.length() == 0L) {
            throw IOException("The encoder produced an empty MP4")
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val hasVideoTrack = (0 until extractor.trackCount).any { index ->
                extractor.getTrackFormat(index)
                    .getString(android.media.MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            }
            if (!hasVideoTrack) throw IOException("The encoder output contains no video track")
        } finally {
            extractor.release()
        }
    }

    private fun buildComposition(project: EditorProject, resolution: ExportResolution): Composition {
        require(project.videoClips.isNotEmpty()) { "Add a video before exporting" }
        val videoClips = project.videoClips.sortedBy { it.timelinePositionUs }
        require(isContiguous(videoClips, project.playbackSpeed)) {
            "MP4 export currently requires video clips to form one continuous sequence. Move clips together and retry."
        }
        val audioClips = if (project.muteAddedAudio) emptyList() else project.audioClips.sortedBy { it.timelinePositionUs }
        if (audioClips.isNotEmpty()) {
            require(isContiguous(audioClips, project.playbackSpeed)) {
                "MP4 export currently requires added audio clips to form one continuous sequence starting at 00:00."
            }
        }
        val videoItems = videoClips.map {
            it.toEditedItem(
                project,
                includeVideo = true,
                includeAudio = !project.muteEmbeddedVideoAudio,
                exportResolution = resolution
            )
        }
        val sequences = mutableListOf(EditedMediaItemSequence(videoItems))
        if (audioClips.isNotEmpty()) {
            sequences.add(EditedMediaItemSequence(audioClips.map {
                it.toEditedItem(project, includeVideo = false, includeAudio = true, exportResolution = resolution)
            }))
        }
        return Composition.Builder(sequences).build()
    }

    private fun requestedVideoBitrate(
        project: EditorProject,
        resolution: ExportResolution,
        compression: ExportCompression
    ): Int {
        val sourceLongEdge = project.videoClips.maxOfOrNull { maxOf(it.width, it.height) }
            ?.takeIf { it > 0 } ?: 1_080
        val outputLongEdge = resolution.maxDimensionPx?.let { minOf(it, sourceLongEdge) } ?: sourceLongEdge
        val resolutionScale = outputLongEdge.toDouble() / 1_080.0
        return (6_000_000.0 * resolutionScale * resolutionScale * compression.bitrateMultiplier)
            .roundToInt()
            .coerceIn(500_000, 20_000_000)
    }

    private fun isContiguous(clips: List<TimelineClip>, speed: Double): Boolean {
        var expectedPositionUs = 0L
        for (clip in clips) {
            if (clip.timelinePositionUs != expectedPositionUs) return false
            expectedPositionUs += TimelineOperations.timelineDurationUs(clip.durationUs, speed)
        }
        return true
    }

    private fun TimelineClip.toEditedItem(
        project: EditorProject,
        includeVideo: Boolean,
        includeAudio: Boolean,
        exportResolution: ExportResolution
    ): EditedMediaItem {
        val mediaItem = MediaItem.Builder()
            .setUri(uri.toUri())
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(sourceStartUs / 1_000L)
                    .setEndPositionMs(sourceEndUs / 1_000L)
                    .build()
            )
            .build()
        val audioProcessors = if (project.playbackSpeed == 1.0) emptyList() else listOf(
            SonicAudioProcessor().apply { setSpeed(project.playbackSpeed.toFloat()) }
        )
        val videoEffects = buildList {
            if (project.playbackSpeed != 1.0) add(SpeedChangeEffect(project.playbackSpeed.toFloat()))
            val video = this@toEditedItem as? VideoClip
            if (video != null && video.width > 0 && video.height > 0) {
                val isRotated = video.rotationDegrees % 180 != 0
                val displayWidth = if (isRotated) video.height else video.width
                val displayHeight = if (isRotated) video.width else video.height
                val sourceLongEdge = maxOf(displayWidth, displayHeight)
                val targetLongEdge = exportResolution.maxDimensionPx?.let { minOf(it, sourceLongEdge) } ?: sourceLongEdge
                val scale = targetLongEdge.toFloat() / sourceLongEdge
                val outputWidth = (displayWidth * scale).roundToInt().coerceAtLeast(2)
                val outputHeight = (displayHeight * scale).roundToInt().coerceAtLeast(2)
                add(
                    Presentation.createForWidthAndHeight(
                        outputWidth,
                        outputHeight,
                        Presentation.LAYOUT_SCALE_TO_FIT
                    )
                )
            }
        }
        return EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(!includeAudio)
            .setRemoveVideo(!includeVideo)
            .setEffects(Effects(audioProcessors, videoEffects))
            .build()
    }

    private fun editSelectedClip(action: String, edit: (TimelineClip) -> TimelineClip?) {
        val state = _state.value
        val clip = allClips(state.project).firstOrNull { it.id == state.selectedClipId }
        if (clip == null) {
            _state.value = state.copy(message = "Select a clip first")
            return
        }
        val updated = edit(clip)
        if (updated == null) {
            _state.value = state.copy(message = "$action would exceed clip bounds")
            return
        }
        saveUndo(state)
        val project = when (updated) {
            is VideoClip -> state.project.copy(videoClips = state.project.videoClips.map { if (it.id == updated.id) updated else it })
            is AudioClip -> state.project.copy(audioClips = state.project.audioClips.map { if (it.id == updated.id) updated else it })
        }
        _state.value = state.copy(project = project, seekVersion = state.seekVersion + 1, message = "$action applied")
    }

    private fun updateProject(transform: (EditorProject) -> EditorProject) {
        val state = _state.value
        saveUndo(state)
        _state.value = state.copy(project = transform(state.project))
    }

    private fun saveUndo(state: EditorUiState) {
        undoStates.addLast(UndoSnapshot(state.project, state.selectedClipId, state.playheadUs))
        while (undoStates.size > TimelineOperations.MAX_UNDO_STATES) undoStates.removeFirst()
    }

    private fun readClip(uri: Uri, audioOnly: Boolean): TimelineClip {
        val context = getApplication<Application>()
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        try {
            retriever.setDataSource(context, uri)
            var durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1_000L
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Media"
            extractor.setDataSource(context, uri, null)
            var hasVideo = false
            var hasAudio = false
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.containsKey(android.media.MediaFormat.KEY_DURATION)) {
                    durationUs = maxOf(durationUs, format.getLong(android.media.MediaFormat.KEY_DURATION))
                }
                val mime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) hasVideo = true
                if (mime.startsWith("audio/")) hasAudio = true
            }
            require(durationUs > 0L) { "Media has no readable duration" }
            require(if (audioOnly) hasAudio else hasVideo) {
                if (audioOnly) "No audio track found" else "No video track found"
            }
            if (audioOnly) return AudioClip(uri = uri.toString(), name = name, sourceDurationUs = durationUs)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            return VideoClip(
                uri = uri.toString(), name = name, sourceDurationUs = durationUs,
                width = width, height = height, rotationDegrees = rotation, hasAudio = hasAudio
            )
        } catch (error: SecurityException) {
            throw IllegalStateException("File access expired. Re-import the file to restore access.", error)
        } finally {
            retriever.release()
            extractor.release()
        }
    }

    private fun restoreExportSettings() {
        val resolution = preferences.getString(EXPORT_RESOLUTION_KEY, null)
            ?.let { saved -> ExportResolution.values().firstOrNull { it.name == saved } }
            ?: ExportResolution.FULL_HD
        val compression = preferences.getString(EXPORT_COMPRESSION_KEY, null)
            ?.let { saved -> ExportCompression.values().firstOrNull { it.name == saved } }
            ?: ExportCompression.BALANCED
        _state.value = _state.value.copy(exportResolution = resolution, exportCompression = compression)
    }

    private fun restoreProject() {
        val saved = preferences.getString(PROJECT_KEY, null) ?: return
        try {
            val project = JSONObject(saved).toProject()
            val permissions = getApplication<Application>().contentResolver.persistedUriPermissions
                .map { it.uri.toString() }
                .toSet()
            val hasExpiredSource = allClips(project).any { it.uri !in permissions }
            val savedSelection = preferences.getString(SELECTED_CLIP_KEY, null)
            _state.value = _state.value.copy(
                project = project,
                selectedClipId = savedSelection?.takeIf { id -> allClips(project).any { it.id == id } },
                playheadUs = preferences.getLong(PLAYHEAD_KEY, 0L).coerceIn(0L, project.durationUs),
                seekVersion = 1L,
                message = if (hasExpiredSource) {
                    "Project restored. Re-import any media whose document access has expired."
                } else {
                    "Project restored"
                }
            )
        } catch (error: Exception) {
            _state.value = _state.value.copy(message = "Saved project could not be restored: ${error.message ?: "invalid project data"}")
        }
    }

    private fun EditorProject.toJson(): String = JSONObject()
        .put("formatVersion", PROJECT_FORMAT_VERSION)
        .put("speed", playbackSpeed)
        .put("muteVideo", muteEmbeddedVideoAudio)
        .put("muteAudio", muteAddedAudio)
        .put("videos", JSONArray().apply {
            videoClips.forEach { clip ->
                put(JSONObject()
                    .put("id", clip.id).put("uri", clip.uri).put("name", clip.name)
                    .put("sourceDurationUs", clip.sourceDurationUs).put("sourceStartUs", clip.sourceStartUs)
                    .put("sourceEndUs", clip.sourceEndUs).put("positionUs", clip.timelinePositionUs)
                    .put("width", clip.width).put("height", clip.height).put("rotation", clip.rotationDegrees)
                    .put("hasAudio", clip.hasAudio))
            }
        })
        .put("audio", JSONArray().apply {
            audioClips.forEach { clip ->
                put(JSONObject()
                    .put("id", clip.id).put("uri", clip.uri).put("name", clip.name)
                    .put("sourceDurationUs", clip.sourceDurationUs).put("sourceStartUs", clip.sourceStartUs)
                    .put("sourceEndUs", clip.sourceEndUs).put("positionUs", clip.timelinePositionUs))
            }
        })
        .toString()

    private fun JSONObject.toProject(): EditorProject {
        val formatVersion = if (has("formatVersion")) getInt("formatVersion") else PROJECT_FORMAT_VERSION
        require(formatVersion == PROJECT_FORMAT_VERSION) { "Unsupported project format version: $formatVersion" }
        val videos = getJSONArray("videos")
        val audios = getJSONArray("audio")
        return EditorProject(
            videoClips = List(videos.length()) { index ->
                val item = videos.getJSONObject(index)
                VideoClip(
                    id = item.getString("id"), uri = item.getString("uri"), name = item.getString("name"),
                    sourceDurationUs = item.getLong("sourceDurationUs"), sourceStartUs = item.getLong("sourceStartUs"),
                    sourceEndUs = item.getLong("sourceEndUs"), timelinePositionUs = item.getLong("positionUs"),
                    width = item.optInt("width"), height = item.optInt("height"), rotationDegrees = item.optInt("rotation"),
                    hasAudio = item.optBoolean("hasAudio")
                )
            },
            audioClips = List(audios.length()) { index ->
                val item = audios.getJSONObject(index)
                AudioClip(
                    id = item.getString("id"), uri = item.getString("uri"), name = item.getString("name"),
                    sourceDurationUs = item.getLong("sourceDurationUs"), sourceStartUs = item.getLong("sourceStartUs"),
                    sourceEndUs = item.getLong("sourceEndUs"), timelinePositionUs = item.getLong("positionUs")
                )
            },
            playbackSpeed = getDouble("speed"),
            muteEmbeddedVideoAudio = optBoolean("muteVideo"),
            muteAddedAudio = optBoolean("muteAudio")
        )
    }

    override fun onCleared() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        transformer?.cancel()
        stagingFile?.delete()
    }

    private fun allClips(project: EditorProject): List<TimelineClip> =
        project.videoClips.map { it as TimelineClip } + project.audioClips

    private data class UndoSnapshot(
        val project: EditorProject,
        val selectedClipId: String?,
        val playheadUs: Long
    )

    companion object {
        private const val TRIM_STEP_US = 500_000L
        private const val PREFERENCES_NAME = "editor_project"
        private const val PROJECT_KEY = "project_json"
        private const val PLAYHEAD_KEY = "playhead_us"
        private const val SELECTED_CLIP_KEY = "selected_clip_id"
        private const val EXPORT_RESOLUTION_KEY = "export_resolution"
        private const val EXPORT_COMPRESSION_KEY = "export_compression"
        private const val PROJECT_FORMAT_VERSION = 1
    }
}
