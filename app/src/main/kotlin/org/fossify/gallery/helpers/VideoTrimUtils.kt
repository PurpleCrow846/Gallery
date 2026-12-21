package org.fossify.gallery.helpers

import java.util.Locale

object VideoTrimUtils {
    const val MIN_TRIM_DURATION_MS = 500L

    private val iso6709Regex = Regex("^([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)")

    data class TrimRange(val startMs: Long, val endMs: Long) {
        val durationMs: Long
            get() = (endMs - startMs).coerceAtLeast(0L)
    }

    fun clampRange(
        startMs: Long,
        endMs: Long,
        totalDurationMs: Long,
        minDurationMs: Long = MIN_TRIM_DURATION_MS
    ): TrimRange {
        if (totalDurationMs <= 0L) {
            return TrimRange(0L, 0L)
        }
        val effectiveMin = minDurationMs.coerceIn(0L, totalDurationMs)
        val clampedStart = startMs.coerceIn(0L, (totalDurationMs - effectiveMin).coerceAtLeast(0L))
        val clampedEnd = endMs.coerceIn((clampedStart + effectiveMin).coerceAtMost(totalDurationMs), totalDurationMs)
        return TrimRange(clampedStart, clampedEnd)
    }

    fun moveStartHandle(
        newStartMs: Long,
        currentEndMs: Long,
        totalDurationMs: Long,
        minDurationMs: Long = MIN_TRIM_DURATION_MS
    ): TrimRange {
        if (totalDurationMs <= 0L) {
            return TrimRange(0L, 0L)
        }
        val effectiveMin = minDurationMs.coerceIn(0L, totalDurationMs)
        val safeEnd = currentEndMs.coerceIn(effectiveMin, totalDurationMs)
        val maxStart = (safeEnd - effectiveMin).coerceAtLeast(0L)
        val safeStart = newStartMs.coerceIn(0L, maxStart)
        return TrimRange(safeStart, safeEnd)
    }

    fun moveEndHandle(
        currentStartMs: Long,
        newEndMs: Long,
        totalDurationMs: Long,
        minDurationMs: Long = MIN_TRIM_DURATION_MS
    ): TrimRange {
        if (totalDurationMs <= 0L) {
            return TrimRange(0L, 0L)
        }
        val effectiveMin = minDurationMs.coerceIn(0L, totalDurationMs)
        val safeStart = currentStartMs.coerceIn(0L, (totalDurationMs - effectiveMin).coerceAtLeast(0L))
        val minEnd = (safeStart + effectiveMin).coerceAtMost(totalDurationMs)
        val safeEnd = newEndMs.coerceIn(minEnd, totalDurationMs)
        return TrimRange(safeStart, safeEnd)
    }

    /**
     * Resolves the shared A/V base presentation timestamp in microseconds.
     * Uses the actual video sync keyframe timestamp when available so audio and video
     * start together with zero drift.
     */
    fun resolveBaseTimestampUs(requestedStartUs: Long, actualVideoSyncUs: Long?): Long {
        val chosen = actualVideoSyncUs?.takeIf { it >= 0L } ?: requestedStartUs
        return chosen.coerceAtLeast(0L)
    }

    fun shouldIncludeSample(sampleTimeUs: Long, baseUs: Long, endUs: Long): Boolean {
        if (endUs < baseUs) return false
        return sampleTimeUs in baseUs..endUs
    }

    fun normalizePresentationTimeUs(sampleTimeUs: Long, baseUs: Long): Long {
        return (sampleTimeUs - baseUs).coerceAtLeast(0L)
    }

    fun defaultTrimmedPath(sourcePath: String): String {
        val trimmed = sourcePath.trimEnd('/')
        val lastSlash = trimmed.lastIndexOf('/')
        val dir = if (lastSlash >= 0) trimmed.substring(0, lastSlash + 1) else ""
        val filename = if (lastSlash >= 0) trimmed.substring(lastSlash + 1) else trimmed
        if (filename.isEmpty()) {
            return "${dir}trimmed.mp4"
        }
        val dotAt = filename.lastIndexOf('.')
        return if (dotAt > 0) {
            val base = filename.substring(0, dotAt)
            val ext = filename.substring(dotAt)
            "${dir}${base}_trimmed$ext"
        } else {
            "${dir}${filename}_trimmed"
        }
    }

    fun formatTrimTime(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val tenths = (safeMs % 1000L) / 100L
        val totalSeconds = safeMs / 1000L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3600L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d.%d", hours, minutes, seconds, tenths)
        } else {
            String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
        }
    }

    fun isLosslessTrimContainer(path: String): Boolean {
        if (path.startsWith("content://")) {
            return true
        }
        return RotationUtils.isLosslessRotationContainer(path)
    }

    fun parseIso6709Location(isoString: String?): Pair<Float, Float>? {
        if (isoString.isNullOrBlank()) return null
        val match = iso6709Regex.find(isoString.trim()) ?: return null
        val lat = match.groupValues[1].toFloatOrNull() ?: return null
        val lon = match.groupValues[2].toFloatOrNull() ?: return null
        if (lat < -90f || lat > 90f || lon < -180f || lon > 180f) return null
        return lat to lon
    }
}
