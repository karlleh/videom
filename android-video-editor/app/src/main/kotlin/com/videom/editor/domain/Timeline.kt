package com.videom.editor.domain

import java.util.UUID

sealed interface TimelineClip {
    val id: String
    val uri: String
    val name: String
    val sourceDurationUs: Long
    val sourceStartUs: Long
    val sourceEndUs: Long
    val timelinePositionUs: Long
    val durationUs: Long get() = sourceEndUs - sourceStartUs
}

data class VideoClip(
    override val id: String = UUID.randomUUID().toString(),
    override val uri: String,
    override val name: String,
    override val sourceDurationUs: Long,
    override val sourceStartUs: Long = 0,
    override val sourceEndUs: Long = sourceDurationUs,
    override val timelinePositionUs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val rotationDegrees: Int = 0,
    val hasAudio: Boolean = false
) : TimelineClip {
    init { validateClip(this) }
}

data class AudioClip(
    override val id: String = UUID.randomUUID().toString(),
    override val uri: String,
    override val name: String,
    override val sourceDurationUs: Long,
    override val sourceStartUs: Long = 0,
    override val sourceEndUs: Long = sourceDurationUs,
    override val timelinePositionUs: Long = 0
) : TimelineClip {
    init { validateClip(this) }
}

data class EditorProject(
    val videoClips: List<VideoClip> = emptyList(),
    val audioClips: List<AudioClip> = emptyList(),
    val playbackSpeed: Double = 1.0,
    val muteEmbeddedVideoAudio: Boolean = false,
    val muteAddedAudio: Boolean = false
) {
    init { require(playbackSpeed in TimelineOperations.SUPPORTED_SPEEDS) }

    val durationUs: Long
        get() = (videoClips.map { it as TimelineClip } + audioClips)
            .maxOfOrNull { it.timelinePositionUs + TimelineOperations.timelineDurationUs(it.durationUs, playbackSpeed) }
            ?: 0L
}

object TimelineOperations {
    const val MINIMUM_CLIP_DURATION_US = 100_000L
    const val MAX_UNDO_STATES = 100
    val SUPPORTED_SPEEDS = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)

    fun timelineDurationUs(sourceDurationUs: Long, speed: Double): Long {
        val (numerator, denominator) = speedRatio(speed)
        return sourceDurationUs * denominator / numerator
    }

    fun split(clip: VideoClip, playheadUs: Long, speed: Double = 1.0): List<VideoClip>? {
        return splitClip(clip, playheadUs, speed)?.let { pieces ->
            pieces.map { it as VideoClip }
        }
    }

    fun split(clip: AudioClip, playheadUs: Long, speed: Double): List<AudioClip>? {
        return splitClip(clip, playheadUs, speed)?.let { pieces ->
            pieces.map { it as AudioClip }
        }
    }

    private fun splitClip(clip: TimelineClip, playheadUs: Long, speed: Double): List<TimelineClip>? {
        val (numerator, denominator) = speedRatioOrNull(speed) ?: return null
        val sourceOffset = (playheadUs - clip.timelinePositionUs) * numerator / denominator
        if (sourceOffset < MINIMUM_CLIP_DURATION_US || clip.durationUs - sourceOffset < MINIMUM_CLIP_DURATION_US) return null
        val splitSource = clip.sourceStartUs + sourceOffset
        val first: TimelineClip
        val second: TimelineClip
        when (clip) {
            is VideoClip -> {
                first = clip.copy(sourceEndUs = splitSource)
                second = clip.copy(id = UUID.randomUUID().toString(), sourceStartUs = splitSource, timelinePositionUs = playheadUs)
            }
            is AudioClip -> {
                first = clip.copy(sourceEndUs = splitSource)
                second = clip.copy(id = UUID.randomUUID().toString(), sourceStartUs = splitSource, timelinePositionUs = playheadUs)
            }
        }
        return listOf(first, second)
    }

    fun trimStart(clip: TimelineClip, newStartUs: Long, speed: Double): TimelineClip? {
        val (numerator, denominator) = speedRatioOrNull(speed) ?: return null
        if (newStartUs < clip.sourceStartUs + MINIMUM_CLIP_DURATION_US ||
            newStartUs > clip.sourceEndUs - MINIMUM_CLIP_DURATION_US) return null
        val removedTimelineUs = (newStartUs - clip.sourceStartUs) * denominator / numerator
        return withBounds(clip, newStartUs, clip.sourceEndUs, clip.timelinePositionUs + removedTimelineUs)
    }

    fun trimEnd(clip: TimelineClip, newEndUs: Long): TimelineClip? {
        if (newEndUs - clip.sourceStartUs < MINIMUM_CLIP_DURATION_US || newEndUs > clip.sourceDurationUs) return null
        return withBounds(clip, clip.sourceStartUs, newEndUs, clip.timelinePositionUs)
    }

    fun move(clip: TimelineClip, newPositionUs: Long): TimelineClip? =
        if (newPositionUs < 0) null else withBounds(clip, clip.sourceStartUs, clip.sourceEndUs, newPositionUs)

    fun delete(project: EditorProject, clipId: String): EditorProject = project.copy(
        videoClips = project.videoClips.filterNot { it.id == clipId },
        audioClips = project.audioClips.filterNot { it.id == clipId }
    )

    fun sourceTimeAt(clip: TimelineClip, timelineTimeUs: Long, speed: Double): Long? {
        val (numerator, denominator) = speedRatioOrNull(speed) ?: return null
        val clipDurationUs = timelineDurationUs(clip.durationUs, speed)
        if (timelineTimeUs < clip.timelinePositionUs || timelineTimeUs >= clip.timelinePositionUs + clipDurationUs) return null
        return clip.sourceStartUs + (timelineTimeUs - clip.timelinePositionUs) * numerator / denominator
    }

    fun duration(clips: List<VideoClip>): Long =
        clips.maxOfOrNull { it.timelinePositionUs + it.durationUs } ?: 0L

    private fun speedRatio(speed: Double): Pair<Long, Long> =
        speedRatioOrNull(speed) ?: throw IllegalArgumentException("Unsupported playback speed")

    private fun speedRatioOrNull(speed: Double): Pair<Long, Long>? = when (speed) {
        0.5 -> 1L to 2L
        0.75 -> 3L to 4L
        1.0 -> 1L to 1L
        1.25 -> 5L to 4L
        1.5 -> 3L to 2L
        2.0 -> 2L to 1L
        else -> null
    }

    private fun withBounds(clip: TimelineClip, startUs: Long, endUs: Long, positionUs: Long): TimelineClip = when (clip) {
        is VideoClip -> clip.copy(sourceStartUs = startUs, sourceEndUs = endUs, timelinePositionUs = positionUs)
        is AudioClip -> clip.copy(sourceStartUs = startUs, sourceEndUs = endUs, timelinePositionUs = positionUs)
    }
}

private fun validateClip(clip: TimelineClip) {
    require(clip.timelinePositionUs >= 0) { "Timeline position cannot be negative" }
    require(clip.sourceStartUs >= 0) { "Source start cannot be negative" }
    require(clip.sourceEndUs > clip.sourceStartUs) { "Source range must be positive" }
    require(clip.sourceDurationUs > 0 && clip.sourceEndUs <= clip.sourceDurationUs) { "Source end exceeds duration" }
}
