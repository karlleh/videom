package com.videom.editor

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.videom.editor.domain.TimelineClip
import com.videom.editor.domain.TimelineOperations
import com.videom.editor.domain.VideoClip
import com.videom.editor.ui.theme.VideomTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@UnstableApi
class MainActivity : ComponentActivity() {
    private val editorViewModel: EditorViewModel by lazy {
        androidx.lifecycle.ViewModelProvider(this)[EditorViewModel::class.java]
    }

    private val importVideos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val temporaryOnly = !persistReadPermissions(uris)
        editorViewModel.importMedia(uris, audioOnly = false, hasTemporaryAccessOnly = temporaryOnly)
    }
    private val importAudio = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val temporaryOnly = !persistReadPermissions(uris)
        editorViewModel.importMedia(uris, audioOnly = true, hasTemporaryAccessOnly = temporaryOnly)
    }
    private val createExport = registerForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        if (uri != null) editorViewModel.startExport(uri)
    }
    private val saveProject = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) editorViewModel.saveProject(uri)
    }
    private val loadProject = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) editorViewModel.loadProject(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            VideomTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    EditorScreen(
                        viewModel = editorViewModel,
                        onImportVideo = { importVideos.launch(arrayOf("video/*")) },
                        onImportAudio = { importAudio.launch(arrayOf("audio/*")) },
                        onSaveProject = { saveProject.launch("Videom-project.json") },
                        onLoadProject = { loadProject.launch(arrayOf("application/json", "text/*")) },
                        onExport = { createExport.launch("Videom-export.mp4") }
                    )
                }
            }
        }
    }

    private fun persistReadPermissions(uris: List<Uri>): Boolean {
        var allPersisted = true
        uris.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                allPersisted = false
            }
        }
        return allPersisted
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
private fun EditorScreen(
    viewModel: EditorViewModel,
    onImportVideo: () -> Unit,
    onImportAudio: () -> Unit,
    onSaveProject: () -> Unit,
    onLoadProject: () -> Unit,
    onExport: () -> Unit
) {
    val state by viewModel.state.collectAsState()
    val project = state.project
    var isSpeedMenuExpanded by remember { mutableStateOf(false) }
    var isResolutionMenuExpanded by remember { mutableStateOf(false) }
    var isCompressionMenuExpanded by remember { mutableStateOf(false) }
    val selectedVideo = project.videoClips.firstOrNull { clip ->
        state.playheadUs >= clip.timelinePositionUs &&
            state.playheadUs < clip.timelinePositionUs + TimelineOperations.timelineDurationUs(clip.durationUs, project.playbackSpeed)
    }

    Column(
        modifier = Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Videom", style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onImportVideo, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add video") }
            OutlinedButton(onClick = onImportAudio, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add audio") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onSaveProject, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Save project")
            }
            OutlinedButton(onClick = onLoadProject, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Load project")
            }
        }
        Text(state.message, style = MaterialTheme.typography.bodyMedium)

        if (selectedVideo == null || state.isExporting) {
            Box(
                modifier = Modifier.fillMaxWidth().height(220.dp).background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                val previewMessage = when {
                    state.isExporting -> "Preview paused during export"
                    project.videoClips.isEmpty() -> "Import a video to preview"
                    else -> "Empty timeline"
                }
                Text(previewMessage, color = Color.White)
            }
        } else {
            PreviewPlayer(
                clip = selectedVideo,
                audioClips = project.audioClips,
                playheadUs = state.playheadUs,
                seekVersion = state.seekVersion,
                speed = project.playbackSpeed,
                muteEmbeddedAudio = project.muteEmbeddedVideoAudio,
                muteAddedAudio = project.muteAddedAudio,
                onPlaybackPosition = viewModel::updatePlaybackPosition
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${formatTime(state.playheadUs)} / ${formatTime(project.durationUs)}", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            Text("${project.playbackSpeed}x")
        }
        Slider(
            value = state.playheadUs.toFloat(),
            onValueChange = { viewModel.seekTo(it.toLong()) },
            valueRange = 0f..project.durationUs.coerceAtLeast(1L).toFloat(),
            enabled = project.durationUs > 0L
        )

        Text("Timeline", style = MaterialTheme.typography.titleLarge)
        TrackRow("VIDEO", project.videoClips, state.selectedClipId, project.durationUs, Color(0xFF6750A4), viewModel::selectClip, viewModel::moveClipTo)
        TrackRow("AUDIO", project.audioClips, state.selectedClipId, project.durationUs, Color(0xFF137C73), viewModel::selectClip, viewModel::moveClipTo)

        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = viewModel::splitSelected) { Text("Split") }
            OutlinedButton(onClick = { viewModel.trimSelectedStart(true) }) { Text("Trim start") }
            OutlinedButton(onClick = { viewModel.trimSelectedEnd(true) }) { Text("Trim end") }
            OutlinedButton(onClick = viewModel::deleteSelected) { Text("Delete") }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.trimSelectedStart(false) }) { Text("Extend start") }
            OutlinedButton(onClick = { viewModel.trimSelectedEnd(false) }) { Text("Extend end") }
            OutlinedButton(onClick = viewModel::undo) { Text("Undo") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Speed")
            Box {
                OutlinedButton(onClick = { isSpeedMenuExpanded = true }) {
                    Text("${project.playbackSpeed}x")
                }
                DropdownMenu(
                    expanded = isSpeedMenuExpanded,
                    onDismissRequest = { isSpeedMenuExpanded = false }
                ) {
                    listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0).forEach { speed ->
                        DropdownMenuItem(
                            text = { Text("${speed}x") },
                            onClick = {
                                viewModel.setPlaybackSpeed(speed)
                                isSpeedMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = viewModel::toggleEmbeddedMute) {
                Text(if (project.muteEmbeddedVideoAudio) "Unmute video audio" else "Mute video audio")
            }
            OutlinedButton(onClick = viewModel::toggleAddedAudioMute) {
                Text(if (project.muteAddedAudio) "Unmute added audio" else "Mute added audio")
            }
        }
        Text("Export settings", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Resolution", modifier = Modifier.width(88.dp))
            Box {
                OutlinedButton(
                    onClick = { isResolutionMenuExpanded = true },
                    enabled = !state.isExporting
                ) {
                    Text(state.exportResolution.label)
                }
                DropdownMenu(
                    expanded = isResolutionMenuExpanded,
                    onDismissRequest = { isResolutionMenuExpanded = false }
                ) {
                    ExportResolution.values().forEach { resolution ->
                        DropdownMenuItem(
                            text = { Text(resolution.label) },
                            onClick = {
                                viewModel.setExportResolution(resolution)
                                isResolutionMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Compression", modifier = Modifier.width(88.dp))
            Box {
                OutlinedButton(
                    onClick = { isCompressionMenuExpanded = true },
                    enabled = !state.isExporting
                ) {
                    Text(state.exportCompression.label)
                }
                DropdownMenu(
                    expanded = isCompressionMenuExpanded,
                    onDismissRequest = { isCompressionMenuExpanded = false }
                ) {
                    ExportCompression.values().forEach { compression ->
                        DropdownMenuItem(
                            text = { Text(compression.label) },
                            onClick = {
                                viewModel.setExportCompression(compression)
                                isCompressionMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }
        if (state.isExporting) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(progress = { state.exportProgress }, modifier = Modifier.size(32.dp))
                Text("Exporting MP4 ${(state.exportProgress * 100).roundToInt()}%")
                OutlinedButton(onClick = viewModel::cancelExport) { Text("Cancel") }
            }
        } else {
            Button(onClick = onExport, enabled = project.videoClips.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Export MP4")
            }
        }
        Text("MP4 export uses H.264/AAC with the selected resolution and compression.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun TrackRow(
    title: String,
    clips: List<TimelineClip>,
    selectedClipId: String?,
    projectDurationUs: Long,
    color: Color,
    onSelect: (String) -> Unit,
    onMove: (String, Long) -> Unit
) {
    val density = LocalDensity.current.density
    val scaleDpPerSecond = 40f
    val contentWidth = (projectDurationUs / 1_000_000f * scaleDpPerSecond).coerceAtLeast(320f).dp
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium)
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Box(modifier = Modifier.width(contentWidth).height(64.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                clips.forEach { clip ->
                    var dragOffset by remember(clip.id) { mutableStateOf(0f) }
                    val left = (clip.timelinePositionUs / 1_000_000f * scaleDpPerSecond).dp
                    val width = (clip.durationUs / 1_000_000f * scaleDpPerSecond).coerceIn(64f, 4_000f).dp
                    Box(
                        modifier = Modifier
                            .offset(x = left)
                            .width(width)
                            .height(56.dp)
                            .align(Alignment.CenterStart)
                            .padding(horizontal = 2.dp)
                            .graphicsLayer { translationX = dragOffset }
                            .background(if (clip.id == selectedClipId) MaterialTheme.colorScheme.tertiary else color)
                            .clickable { onSelect(clip.id) }
                            .pointerInput(clip.id, clip.timelinePositionUs) {
                                var distance = 0f
                                detectDragGestures(
                                    onDragEnd = {
                                        val deltaUs = (distance / density / scaleDpPerSecond * 1_000_000L).toLong()
                                        onMove(clip.id, (clip.timelinePositionUs + deltaUs).coerceAtLeast(0L))
                                        dragOffset = 0f
                                    },
                                    onDragCancel = { dragOffset = 0f }
                                ) { change, dragAmount ->
                                    distance += dragAmount.x
                                    dragOffset = distance
                                    change.consume()
                                }
                            }
                            .padding(8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(clip.name, color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewPlayer(
    clip: VideoClip,
    audioClips: List<com.videom.editor.domain.AudioClip>,
    playheadUs: Long,
    seekVersion: Long,
    speed: Double,
    muteEmbeddedAudio: Boolean,
    muteAddedAudio: Boolean,
    onPlaybackPosition: (Long) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(clip.id) { ExoPlayer.Builder(context).build() }
    val audioPlayer = remember { ExoPlayer.Builder(context).build() }
    val activeAudioClip = audioClips.firstOrNull { audioClip ->
        playheadUs >= audioClip.timelinePositionUs &&
            playheadUs < audioClip.timelinePositionUs + TimelineOperations.timelineDurationUs(audioClip.durationUs, speed)
    }
    var isVideoPlaying by remember { mutableStateOf(false) }

    LaunchedEffect(player, clip.id, clip.sourceStartUs, clip.sourceEndUs) {
        player.setMediaItem(clip.toPreviewMediaItem())
        player.prepare()
    }
    LaunchedEffect(player, clip.id, seekVersion) {
        val relativeUs = (playheadUs - clip.timelinePositionUs).coerceAtLeast(0L)
        val sourceUs = (clip.sourceStartUs + relativeUs * speed).toLong().coerceIn(clip.sourceStartUs, clip.sourceEndUs)
        player.seekTo((sourceUs - clip.sourceStartUs) / 1_000L)
    }
    LaunchedEffect(player, speed) { player.playbackParameters = PlaybackParameters(speed.toFloat()) }
    LaunchedEffect(player, muteEmbeddedAudio) { player.volume = if (muteEmbeddedAudio) 0f else 1f }
    LaunchedEffect(audioPlayer, activeAudioClip?.id, activeAudioClip?.sourceStartUs, activeAudioClip?.sourceEndUs) {
        if (activeAudioClip == null) {
            audioPlayer.stop()
            audioPlayer.clearMediaItems()
        } else {
            audioPlayer.setMediaItem(activeAudioClip.toPreviewMediaItem())
            audioPlayer.prepare()
        }
    }
    LaunchedEffect(audioPlayer, activeAudioClip?.id, seekVersion, speed) {
        activeAudioClip?.let { audioClip ->
            val relativeUs = (playheadUs - audioClip.timelinePositionUs).coerceAtLeast(0L)
            val sourceUs = (audioClip.sourceStartUs + relativeUs * speed).toLong().coerceIn(audioClip.sourceStartUs, audioClip.sourceEndUs)
            audioPlayer.seekTo((sourceUs - audioClip.sourceStartUs) / 1_000L)
        }
    }
    LaunchedEffect(player, isVideoPlaying) {
        player.playWhenReady = isVideoPlaying
    }
    LaunchedEffect(audioPlayer, activeAudioClip?.id, isVideoPlaying, muteAddedAudio) {
        audioPlayer.volume = if (muteAddedAudio) 0f else 1f
        audioPlayer.playWhenReady = isVideoPlaying && activeAudioClip != null && !muteAddedAudio
        audioPlayer.playbackParameters = PlaybackParameters(speed.toFloat())
    }

    DisposableEffect(player, lifecycleOwner) {
        val playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isVideoPlaying = isPlaying
            }
        }
        player.addListener(playerListener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                player.pause()
                audioPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.removeListener(playerListener)
            player.release()
            audioPlayer.release()
        }
    }
    LaunchedEffect(player, clip.id, speed, onPlaybackPosition) {
        while (true) {
            delay(100L)
            if (player.isPlaying) {
                val relativeSourceUs = player.currentPosition * 1_000L
                val relativeTimelineUs = (relativeSourceUs / speed).toLong()
                onPlaybackPosition((clip.timelinePositionUs + relativeTimelineUs).coerceAtLeast(0L))
            }
        }
    }
    AndroidView(
        factory = { PlayerView(it).apply { this.player = player; useController = true } },
        update = { it.player = player },
        modifier = Modifier.fillMaxWidth().height(220.dp)
    )
}

private fun TimelineClip.toPreviewMediaItem(): MediaItem = MediaItem.Builder()
    .setUri(uri.toUri())
    .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(sourceStartUs / 1_000L)
            .setEndPositionMs(sourceEndUs / 1_000L)
            .build()
    )
    .build()

private fun formatTime(timeUs: Long): String {
    val totalSeconds = timeUs.coerceAtLeast(0L) / 1_000_000L
    return "%02d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}
