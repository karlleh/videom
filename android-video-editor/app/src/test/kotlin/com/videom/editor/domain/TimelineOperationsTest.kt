package com.videom.editor.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TimelineOperationsTest {
    @Test
    fun splitMapsTimelinePositionToSourceTimeAtPlaybackSpeed() {
        val clip = videoClip(durationUs = 10_000_000L)

        val (first, second) = requireNotNull(TimelineOperations.split(clip, 3_000_000L, speed = 1.5))

        assertEquals(4_500_000L, first.sourceEndUs)
        assertEquals(4_500_000L, second.sourceStartUs)
        assertEquals(3_000_000L, second.timelinePositionUs)
        assertNotEquals(first.id, second.id)
    }

    @Test
    fun splitRejectsCutsTooCloseToEitherEdge() {
        val clip = videoClip(durationUs = 1_000_000L)

        assertNull(TimelineOperations.split(clip, 50_000L))
        assertNull(TimelineOperations.split(clip, 950_000L))
    }

    @Test
    fun trimStartPreservesTimelinePlaybackAndEnforcesMinimumRange() {
        val clip = videoClip(durationUs = 5_000_000L, timelinePositionUs = 2_000_000L)

        val trimmed = requireNotNull(TimelineOperations.trimStart(clip, 1_000_000L, speed = 2.0))

        assertEquals(2_500_000L, trimmed.timelinePositionUs)
        assertEquals(1_000_000L, trimmed.sourceStartUs)
        assertNull(TimelineOperations.trimStart(clip, 4_950_000L, speed = 1.0))
    }

    @Test
    fun projectDurationUsesLongestVideoOrAudioTrackAndPlaybackSpeed() {
        val project = EditorProject(
            videoClips = listOf(videoClip(durationUs = 2_000_000L)),
            audioClips = listOf(audioClip(durationUs = 3_000_000L, timelinePositionUs = 5_000_000L)),
            playbackSpeed = 0.5
        )

        assertEquals(11_000_000L, project.durationUs)
    }

    @Test
    fun sourceTimeMappingHonorsClipBoundsAndSpeed() {
        val clip = videoClip(durationUs = 5_000_000L, sourceStartUs = 1_000_000L, timelinePositionUs = 2_000_000L)

        assertEquals(2_500_000L, TimelineOperations.sourceTimeAt(clip, 3_000_000L, speed = 1.5))
        assertNull(TimelineOperations.sourceTimeAt(clip, 1_999_999L, speed = 1.0))
    }

    @Test
    fun moveAndDeleteValidateClipPositionAcrossTracks() {
        val video = videoClip(durationUs = 2_000_000L)
        val audio = audioClip(durationUs = 2_000_000L)
        val project = EditorProject(videoClips = listOf(video), audioClips = listOf(audio))

        assertNull(TimelineOperations.move(video, -1L))
        val withoutAudio = TimelineOperations.delete(project, audio.id)
        assertEquals(listOf(video), withoutAudio.videoClips)
        assertEquals(emptyList<AudioClip>(), withoutAudio.audioClips)
    }

    private fun videoClip(
        durationUs: Long,
        sourceStartUs: Long = 0L,
        timelinePositionUs: Long = 0L
    ) = VideoClip(
        uri = "content://video",
        name = "video.mp4",
        sourceDurationUs = durationUs,
        sourceStartUs = sourceStartUs,
        timelinePositionUs = timelinePositionUs
    )

    private fun audioClip(durationUs: Long, timelinePositionUs: Long = 0L) = AudioClip(
        uri = "content://audio",
        name = "audio.wav",
        sourceDurationUs = durationUs,
        timelinePositionUs = timelinePositionUs
    )
}
