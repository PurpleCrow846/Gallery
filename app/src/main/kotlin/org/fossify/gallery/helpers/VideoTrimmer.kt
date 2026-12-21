package org.fossify.gallery.helpers

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import androidx.core.net.toUri
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

object VideoTrimmer {
    private const val DEFAULT_SAMPLE_BUFFER_BYTES = 2_097_152
    private const val MAX_SAMPLE_BUFFER_BYTES = 16_777_216

    /**
     * Losslessly trims [sourcePath] to the range [startMs, endMs] and writes an MP4 to [destFile].
     * Preserves video rotation and location metadata and aligns audio/video to the actual
     * starting video sync frame so A/V stays in sync.
     */
    fun trim(
        context: Context,
        sourcePath: String,
        destFile: File,
        startMs: Long,
        endMs: Long,
        isCancelled: () -> Boolean = { false },
        onProgress: ((Float) -> Unit)? = null
    ) {
        if (!VideoTrimUtils.isLosslessTrimContainer(sourcePath)) {
            throw IOException("Unsupported video container for lossless trimming")
        }
        if (endMs <= startMs || startMs < 0L) {
            throw IOException("Invalid trim range: $startMs..$endMs")
        }

        val startUs = startMs * 1000L
        val endUs = endMs * 1000L
        val metadata = readMetadata(context, sourcePath)

        val source = openSource(context, sourcePath)
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        var stopped = false

        try {
            extractor.setDataSource(source.fileDescriptor)
            destFile.parentFile?.mkdirs()
            if (destFile.exists() && !destFile.delete()) {
                throw IOException("Unable to replace temporary output file")
            }

            muxer = MediaMuxer(destFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = LinkedHashMap<Int, Int>()
            var videoSourceTrack = -1
            var formatRotation = 0
            var maxInputSize = DEFAULT_SAMPLE_BUFFER_BYTES

            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) {
                    continue
                }

                if (mime.startsWith("video/") && videoSourceTrack < 0) {
                    formatRotation = readFormatRotation(format)
                    if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                        format.setInteger(MediaFormat.KEY_ROTATION, 0)
                    }
                }

                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    val trackMax = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                    if (trackMax > maxInputSize) {
                        maxInputSize = trackMax.coerceAtMost(MAX_SAMPLE_BUFFER_BYTES)
                    }
                }

                try {
                    val muxerTrack = muxer.addTrack(format)
                    trackMap[index] = muxerTrack
                    if (mime.startsWith("video/") && videoSourceTrack < 0) {
                        videoSourceTrack = index
                    }
                } catch (_: Exception) {
                    // Skip tracks MediaMuxer cannot copy (rare codecs or metadata).
                }
            }

            if (videoSourceTrack < 0 || trackMap.isEmpty()) {
                throw IOException("No muxable video track found")
            }

            // Seek using only the video track first to find the exact sync frame at/before startUs.
            extractor.selectTrack(videoSourceTrack)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val actualVideoSyncUs = if (extractor.sampleTrackIndex == videoSourceTrack) {
                extractor.sampleTime
            } else {
                null
            }
            val baseUs = VideoTrimUtils.resolveBaseTimestampUs(startUs, actualVideoSyncUs)

            // Select all remaining muxable tracks (e.g., audio) and seek to the shared baseUs.
            for (trackIndex in trackMap.keys) {
                if (trackIndex != videoSourceTrack) {
                    extractor.selectTrack(trackIndex)
                }
            }
            extractor.seekTo(baseUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val rotation = if (metadata.rotation != 0) metadata.rotation else RotationUtils.normalizeDegrees(formatRotation)
            muxer.setOrientationHint(rotation)
            metadata.location?.let { (lat, lon) ->
                try {
                    muxer.setLocation(lat, lon)
                } catch (_: Exception) {
                }
            }

            muxer.start()
            started = true

            val videoSamplesWritten = copyTrimmedSamples(
                extractor = extractor,
                muxer = muxer,
                trackMap = trackMap,
                videoSourceTrack = videoSourceTrack,
                baseUs = baseUs,
                endUs = endUs,
                bufferSize = maxInputSize,
                isCancelled = isCancelled,
                onProgress = onProgress
            )

            if (videoSamplesWritten == 0) {
                throw IOException("No video samples found in selected trim range")
            }

            muxer.stop()
            stopped = true
            onProgress?.invoke(1f)
        } catch (error: Exception) {
            if (destFile.exists()) {
                destFile.delete()
            }
            throw error
        } finally {
            extractor.release()
            try {
                if (started && !stopped) {
                    muxer?.stop()
                }
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            source.close()
        }
    }

    private fun copyTrimmedSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        trackMap: Map<Int, Int>,
        videoSourceTrack: Int,
        baseUs: Long,
        endUs: Long,
        bufferSize: Int,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?
    ): Int {
        val buffer = ByteBuffer.allocateDirect(bufferSize)
        val info = MediaCodec.BufferInfo()
        val finishedTracks = HashSet<Int>(trackMap.size)
        val spanUs = (endUs - baseUs).coerceAtLeast(1L)
        var videoSamplesWritten = 0
        var lastReportedPercent = -1

        while (finishedTracks.size < trackMap.size) {
            if (isCancelled()) {
                throw CancellationException("Trim cancelled")
            }

            val sourceTrack = extractor.sampleTrackIndex
            if (sourceTrack < 0) {
                break
            }

            val destTrack = trackMap[sourceTrack]
            if (destTrack == null || sourceTrack in finishedTracks) {
                extractor.advance()
                continue
            }

            val sampleTimeUs = extractor.sampleTime
            if (sampleTimeUs < 0L) {
                extractor.advance()
                continue
            }

            if (sampleTimeUs > endUs) {
                finishedTracks.add(sourceTrack)
                extractor.unselectTrack(sourceTrack)
                continue
            }

            if (!VideoTrimUtils.shouldIncludeSample(sampleTimeUs, baseUs, endUs)) {
                extractor.advance()
                continue
            }

            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) {
                finishedTracks.add(sourceTrack)
                extractor.unselectTrack(sourceTrack)
                continue
            }

            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = VideoTrimUtils.normalizePresentationTimeUs(sampleTimeUs, baseUs)
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(destTrack, buffer, info)

            if (sourceTrack == videoSourceTrack) {
                videoSamplesWritten++
                if (onProgress != null) {
                    val progress = ((sampleTimeUs - baseUs).toFloat() / spanUs.toFloat()).coerceIn(0f, 1f)
                    val percent = (progress * 100f).toInt()
                    if (percent != lastReportedPercent) {
                        lastReportedPercent = percent
                        onProgress(progress)
                    }
                }
            }

            extractor.advance()
        }

        return videoSamplesWritten
    }

    private data class VideoMetadata(
        val rotation: Int,
        val location: Pair<Float, Float>?
    )

    private fun readMetadata(context: Context, path: String): VideoMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            setRetrieverDataSource(retriever, context, path)
            val rotVal = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            val rotation = RotationUtils.normalizeDegrees(rotVal?.toIntOrNull() ?: 0)
            val locVal = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            val location = VideoTrimUtils.parseIso6709Location(locVal)
            VideoMetadata(rotation, location)
        } catch (_: Exception) {
            VideoMetadata(0, null)
        } finally {
            retriever.release()
        }
    }

    private fun readFormatRotation(format: MediaFormat): Int {
        return if (format.containsKey(MediaFormat.KEY_ROTATION)) {
            format.getInteger(MediaFormat.KEY_ROTATION)
        } else {
            0
        }
    }

    private fun setRetrieverDataSource(
        retriever: MediaMetadataRetriever,
        context: Context,
        path: String
    ) {
        when {
            path.startsWith("content://") || path.startsWith("file://") -> {
                retriever.setDataSource(context, path.toUri())
            }

            else -> retriever.setDataSource(path)
        }
    }

    private fun openSource(context: Context, path: String): SourceDescriptor {
        if (path.startsWith("content://")) {
            val pfd = context.contentResolver.openFileDescriptor(path.toUri(), "r")
                ?: throw IOException("Unable to open $path")
            return SourceDescriptor(pfd.fileDescriptor, pfd)
        }

        if (path.startsWith("file://")) {
            val filePath = path.toUri().path ?: path.removePrefix("file://")
            val stream = FileInputStream(filePath)
            return SourceDescriptor(stream.fd, stream)
        }

        return try {
            val stream = FileInputStream(path)
            SourceDescriptor(stream.fd, stream)
        } catch (error: Exception) {
            val pfd = context.contentResolver.openFileDescriptor(path.toUri(), "r")
                ?: throw error
            SourceDescriptor(pfd.fileDescriptor, pfd)
        }
    }

    private class SourceDescriptor(
        val fileDescriptor: FileDescriptor,
        private val closeable: Closeable
    ) : Closeable {
        override fun close() {
            closeable.close()
        }
    }
}
