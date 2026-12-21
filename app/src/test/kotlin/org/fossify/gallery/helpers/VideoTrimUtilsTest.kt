package org.fossify.gallery.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTrimUtilsTest {

    @Test
    fun clampRange_validAndOutOfBounds() {
        assertEquals(VideoTrimUtils.TrimRange(1000L, 5000L), VideoTrimUtils.clampRange(1000L, 5000L, 10000L))
        assertEquals(VideoTrimUtils.TrimRange(0L, 10000L), VideoTrimUtils.clampRange(-500L, 20000L, 10000L))
        assertEquals(VideoTrimUtils.TrimRange(0L, 0L), VideoTrimUtils.clampRange(0L, 5000L, 0L))
        assertEquals(VideoTrimUtils.TrimRange(0L, 0L), VideoTrimUtils.clampRange(0L, 5000L, -100L))
    }

    @Test
    fun clampRange_enforcesMinimumDuration() {
        val range = VideoTrimUtils.clampRange(4000L, 4100L, 10000L)
        assertEquals(4000L, range.startMs)
        assertEquals(4500L, range.endMs)
        assertEquals(500L, range.durationMs)
    }

    @Test
    fun clampRange_shortVideoUnderMinDurationUsesFullLength() {
        val range = VideoTrimUtils.clampRange(0L, 300L, 300L)
        assertEquals(0L, range.startMs)
        assertEquals(300L, range.endMs)
        assertEquals(300L, range.durationMs)
    }

    @Test
    fun moveStartHandle_respectsEndAndMinDuration() {
        val moved = VideoTrimUtils.moveStartHandle(newStartMs = 4800L, currentEndMs = 5000L, totalDurationMs = 10000L)
        assertEquals(4500L, moved.startMs)
        assertEquals(5000L, moved.endMs)

        val clampedZero = VideoTrimUtils.moveStartHandle(newStartMs = -200L, currentEndMs = 5000L, totalDurationMs = 10000L)
        assertEquals(0L, clampedZero.startMs)
        assertEquals(5000L, clampedZero.endMs)
    }

    @Test
    fun moveEndHandle_respectsStartAndMinDuration() {
        val moved = VideoTrimUtils.moveEndHandle(currentStartMs = 4000L, newEndMs = 4200L, totalDurationMs = 10000L)
        assertEquals(4000L, moved.startMs)
        assertEquals(4500L, moved.endMs)

        val clampedMax = VideoTrimUtils.moveEndHandle(currentStartMs = 4000L, newEndMs = 15000L, totalDurationMs = 10000L)
        assertEquals(4000L, clampedMax.startMs)
        assertEquals(10000L, clampedMax.endMs)
    }

    @Test
    fun resolveBaseTimestampUs_prefersActualVideoSyncFrame() {
        assertEquals(1_800_000L, VideoTrimUtils.resolveBaseTimestampUs(2_000_000L, 1_800_000L))
        assertEquals(2_000_000L, VideoTrimUtils.resolveBaseTimestampUs(2_000_000L, null))
        assertEquals(2_000_000L, VideoTrimUtils.resolveBaseTimestampUs(2_000_000L, -1L))
        assertEquals(0L, VideoTrimUtils.resolveBaseTimestampUs(-500L, null))
    }

    @Test
    fun shouldIncludeSample_andNormalizePresentationTimeUs() {
        val baseUs = 1_800_000L
        val endUs = 5_000_000L

        assertFalse(VideoTrimUtils.shouldIncludeSample(1_799_999L, baseUs, endUs))
        assertTrue(VideoTrimUtils.shouldIncludeSample(1_800_000L, baseUs, endUs))
        assertTrue(VideoTrimUtils.shouldIncludeSample(3_000_000L, baseUs, endUs))
        assertTrue(VideoTrimUtils.shouldIncludeSample(5_000_000L, baseUs, endUs))
        assertFalse(VideoTrimUtils.shouldIncludeSample(5_000_001L, baseUs, endUs))

        assertEquals(0L, VideoTrimUtils.normalizePresentationTimeUs(1_800_000L, baseUs))
        assertEquals(1_200_000L, VideoTrimUtils.normalizePresentationTimeUs(3_000_000L, baseUs))
        assertEquals(0L, VideoTrimUtils.normalizePresentationTimeUs(1_000_000L, baseUs))
    }

    @Test
    fun defaultTrimmedPath_generatesExpectedFilenames() {
        assertEquals(
            "/storage/emulated/0/DCIM/Camera/VID_001_trimmed.mp4",
            VideoTrimUtils.defaultTrimmedPath("/storage/emulated/0/DCIM/Camera/VID_001.mp4")
        )
        assertEquals(
            "/storage/emulated/0/Movies/my.trip.clip_trimmed.mov",
            VideoTrimUtils.defaultTrimmedPath("/storage/emulated/0/Movies/my.trip.clip.mov")
        )
        assertEquals(
            "clip_trimmed.mp4",
            VideoTrimUtils.defaultTrimmedPath("clip.mp4")
        )
        assertEquals(
            "/tmp/noext_trimmed",
            VideoTrimUtils.defaultTrimmedPath("/tmp/noext")
        )
    }

    @Test
    fun formatTrimTime_formatsSubSecondAndHours() {
        assertEquals("00:00.0", VideoTrimUtils.formatTrimTime(0L))
        assertEquals("00:00.0", VideoTrimUtils.formatTrimTime(-50L))
        assertEquals("00:05.3", VideoTrimUtils.formatTrimTime(5340L))
        assertEquals("01:23.7", VideoTrimUtils.formatTrimTime(83790L))
        assertEquals("1:02:03.4", VideoTrimUtils.formatTrimTime(3723450L))
    }

    @Test
    fun isLosslessTrimContainer_acceptsMp4FamilyAndContentUris() {
        assertTrue(VideoTrimUtils.isLosslessTrimContainer("/sdcard/a.mp4"))
        assertTrue(VideoTrimUtils.isLosslessTrimContainer("/sdcard/a.MOV"))
        assertTrue(VideoTrimUtils.isLosslessTrimContainer("/sdcard/a.m4v"))
        assertTrue(VideoTrimUtils.isLosslessTrimContainer("/sdcard/a.3gp"))
        assertTrue(VideoTrimUtils.isLosslessTrimContainer("content://media/external/video/media/42"))
        assertFalse(VideoTrimUtils.isLosslessTrimContainer("/sdcard/a.mkv"))
        assertFalse(VideoTrimUtils.isLosslessTrimContainer("/sdcard/a.webm"))
    }

    @Test
    fun parseIso6709Location_parsesValidCoordinates() {
        val (lat, lon) = VideoTrimUtils.parseIso6709Location("+43.7315-079.7624/")!!
        assertEquals(43.7315f, lat, 0.0001f)
        assertEquals(-79.7624f, lon, 0.0001f)

        val (lat2, lon2) = VideoTrimUtils.parseIso6709Location("+37.421998-122.084000+10.5/")!!
        assertEquals(37.422f, lat2, 0.001f)
        assertEquals(-122.084f, lon2, 0.001f)

        assertNull(VideoTrimUtils.parseIso6709Location(null))
        assertNull(VideoTrimUtils.parseIso6709Location(""))
        assertNull(VideoTrimUtils.parseIso6709Location("+99.0000-079.0000/"))
    }
}
