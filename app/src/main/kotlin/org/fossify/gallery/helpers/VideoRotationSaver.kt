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
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

object VideoRotationSaver {
    private const val DEFAULT_SAMPLE_BUFFER_BYTES = 2_097_152
    private const val MAX_SAMPLE_BUFFER_BYTES = 16_777_216

    fun readExistingRotation(context: Context, path: String): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            setRetrieverDataSource(retriever, context, path)
            val value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            RotationUtils.normalizeDegrees(value?.toIntOrNull() ?: 0)
        } catch (_: Exception) {
            0
        } finally {
            retriever.release()
        }
    }

    /**
     * Remux [sourcePath] into [destFile] without re-encoding, applying [addedDegrees]
     * on top of the source file's existing rotation metadata.
     */
    fun remuxWithAddedRotation(
        context: Context,
        sourcePath: String,
        destFile: File,
        addedDegrees: Int
    ) {
        if (!RotationUtils.isLosslessRotationContainer(sourcePath)) {
            throw IOException("Unsupported video container for lossless rotation")
        }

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
            var hasVideo = false
            var formatRotation = 0
            var maxInputSize = DEFAULT_SAMPLE_BUFFER_BYTES

            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) {
                    continue
                }

                if (mime.startsWith("video/")) {
                    hasVideo = true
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
                    extractor.selectTrack(index)
                    trackMap[index] = muxer.addTrack(format)
                } catch (_: Exception) {
                    // Skip tracks MediaMuxer cannot copy (rare codecs or metadata).
                }
            }

            if (!hasVideo || trackMap.isEmpty()) {
                throw IOException("No muxable video track found")
            }

            val existingRotation = firstNonZeroRotation(
                readExistingRotation(context, sourcePath),
                formatRotation
            )
            muxer.setOrientationHint(RotationUtils.combinedRotation(existingRotation, addedDegrees))
            muxer.start()
            started = true
            copySamples(extractor, muxer, trackMap, maxInputSize)
            muxer.stop()
            stopped = true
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

    private fun firstNonZeroRotation(retrieverRotation: Int, formatRotation: Int): Int {
        return if (retrieverRotation != 0) {
            retrieverRotation
        } else {
            RotationUtils.normalizeDegrees(formatRotation)
        }
    }

    private fun readFormatRotation(format: MediaFormat): Int {
        return if (format.containsKey(MediaFormat.KEY_ROTATION)) {
            format.getInteger(MediaFormat.KEY_ROTATION)
        } else {
            0
        }
    }

    private fun copySamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        trackMap: Map<Int, Int>,
        bufferSize: Int
    ) {
        val buffer = ByteBuffer.allocateDirect(bufferSize)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val sourceTrack = extractor.sampleTrackIndex
            if (sourceTrack < 0) {
                break
            }

            val destTrack = trackMap[sourceTrack]
            if (destTrack == null) {
                extractor.advance()
                continue
            }

            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) {
                break
            }

            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0)
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(destTrack, buffer, info)
            extractor.advance()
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
        val fileDescriptor: java.io.FileDescriptor,
        private val closeable: Closeable
    ) : Closeable {
        override fun close() {
            closeable.close()
        }
    }
}
