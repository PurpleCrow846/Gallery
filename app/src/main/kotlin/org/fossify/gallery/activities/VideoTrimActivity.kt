@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package org.fossify.gallery.activities

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.checkAppSideloading
import org.fossify.commons.extensions.internalStoragePath
import org.fossify.gallery.helpers.getPermissionToRequest
import org.fossify.gallery.extensions.tryDeleteFileDirItem
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.R
import org.fossify.gallery.databinding.ActivityVideoTrimBinding
import org.fossify.gallery.dialogs.SaveAsDialog
import org.fossify.gallery.extensions.copyFile
import org.fossify.gallery.extensions.ensureWritablePath
import org.fossify.gallery.extensions.openEditor
import org.fossify.gallery.helpers.RotationUtils
import org.fossify.gallery.helpers.VideoTrimUtils
import org.fossify.gallery.helpers.VideoTrimmer
import org.fossify.gallery.views.VideoTrimTimelineView
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

class VideoTrimActivity : SimpleActivity(), TextureView.SurfaceTextureListener {

    companion object {
        private const val PLAYHEAD_POLL_MS = 33L
        private const val THUMBNAIL_COUNT = 10
        private const val THUMBNAIL_TARGET_HEIGHT_PX = 120
    }

    private val binding by viewBinding(ActivityVideoTrimBinding::inflate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var sourcePath = ""
    private var sourceUri: Uri? = null
    private var exoPlayer: ExoPlayer? = null
    private var videoDurationMs = 0L
    private var trimStartMs = 0L
    private var trimEndMs = 0L
    private var videoWidth = 0
    private var videoHeight = 0
    private var isSaving = false
    private var isEditingWithThirdParty = false
    private var extractedBitmaps: List<Bitmap> = emptyList()

    private val isDestroyedFlag = AtomicBoolean(false)
    private val trimCancelled = AtomicBoolean(false)

    private val playheadUpdater = object : Runnable {
        override fun run() {
            val player = exoPlayer ?: return
            if (player.isPlaying) {
                val pos = player.currentPosition
                if (trimEndMs > trimStartMs && pos >= trimEndMs) {
                    player.seekTo(trimStartMs)
                    binding.trimTimeline.setPlayheadPosition(trimStartMs)
                } else {
                    binding.trimTimeline.setPlayheadPosition(pos)
                }
                mainHandler.postDelayed(this, PLAYHEAD_POLL_MS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(padBottomSystem = listOf(binding.trimControlsContainer))

        if (checkAppSideloading()) {
            return
        }

        sourcePath = intent.getStringExtra(REAL_FILE_PATH)
            ?: intent.data?.toString()
            ?: ""

        if (sourcePath.isEmpty()) {
            toast(R.string.video_trim_load_failed)
            finish()
            return
        }

        sourceUri = resolveSourceUri(sourcePath)
        setupUi()
        setupOptionsMenu()

        handlePermission(getPermissionToRequest()) { granted ->
            if (!granted) {
                toast(org.fossify.commons.R.string.no_storage_permissions)
                finish()
                return@handlePermission
            }
            initPlayer()
        }
    }

    override fun onResume() {
        super.onResume()
        isEditingWithThirdParty = false
        setupTopAppBar(binding.trimAppbar, NavigationIcon.Arrow)
        applyThemeColors()
    }

    override fun onPause() {
        super.onPause()
        pausePlayback()
    }

    override fun onStop() {
        super.onStop()
        if (isEditingWithThirdParty) {
            finish()
        }
    }

    override fun onDestroy() {
        isDestroyedFlag.set(true)
        trimCancelled.set(true)
        mainHandler.removeCallbacks(playheadUpdater)
        exoPlayer?.release()
        exoPlayer = null
        recycleThumbnails()
        super.onDestroy()
    }

    private fun resolveSourceUri(path: String): Uri {
        return when {
            path.startsWith("content://") || path.startsWith("file://") -> path.toUri()
            else -> Uri.fromFile(File(path))
        }
    }

    private fun setupUi() {
        binding.trimTextureView.surfaceTextureListener = this
        binding.trimPreviewContainer.setOnClickListener {
            if (!isSaving) {
                togglePlayback()
            }
        }
        binding.trimPlayPause.setOnClickListener {
            if (!isSaving) {
                togglePlayback()
            }
        }
        binding.trimCancelSave.setOnClickListener {
            trimCancelled.set(true)
        }

        binding.trimPreviewContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTextureViewSize()
        }

        binding.trimTimeline.listener = object : VideoTrimTimelineView.Listener {
            override fun onRangeChanged(startMs: Long, endMs: Long, draggingStart: Boolean) {
                trimStartMs = startMs
                trimEndMs = endMs
                updateTimeLabels()
                val seekTarget = if (draggingStart) startMs else endMs
                exoPlayer?.seekTo(seekTarget)
            }

            override fun onScrub(positionMs: Long) {
                exoPlayer?.seekTo(positionMs)
            }

            override fun onDragStateChanged(isDragging: Boolean) {
                if (isDragging) {
                    pausePlayback()
                }
            }
        }
    }

    private fun applyThemeColors() {
        val textColor = getProperTextColor()
        val primaryColor = getProperPrimaryColor()
        val bgColor = getProperBackgroundColor()

        binding.trimControlsContainer.setBackgroundColor(bgColor)
        binding.trimStartLabel.setTextColor(textColor)
        binding.trimEndLabel.setTextColor(textColor)
        binding.trimStartValue.setTextColor(textColor)
        binding.trimEndValue.setTextColor(textColor)
        binding.trimDurationLabel.setTextColor(textColor)
        binding.trimDurationValue.setTextColor(primaryColor)
        binding.trimPlayPause.setColorFilter(textColor)
        binding.trimTimeline.setAccentColor(primaryColor)
    }

    private fun setupOptionsMenu() {
        binding.trimToolbar.setOnMenuItemClickListener { menuItem ->
            if (isSaving) {
                return@setOnMenuItemClickListener true
            }
            when (menuItem.itemId) {
                R.id.save_as -> startSaveAsFlow()
                R.id.overwrite_original -> startOverwriteFlow()
                R.id.edit_with -> {
                    isEditingWithThirdParty = true
                    openEditor(sourcePath, forceChooser = true)
                }
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
    }

    private fun initPlayer() {
        val uri = sourceUri ?: return
        val player = ExoPlayer.Builder(this)
            .setSeekParameters(SeekParameters.EXACT)
            .build()
            .apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    false
                )
                setMediaItem(MediaItem.fromUri(uri))
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY && videoDurationMs <= 0L) {
                            val dur = duration
                            if (dur > 0L && dur != C.TIME_UNSET) {
                                onDurationReady(dur)
                            }
                        } else if (playbackState == Player.STATE_ENDED) {
                            seekTo(trimStartMs)
                            playWhenReady = false
                            updatePlayPauseIcon(false)
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updatePlayPauseIcon(isPlaying)
                        mainHandler.removeCallbacks(playheadUpdater)
                        if (isPlaying) {
                            mainHandler.post(playheadUpdater)
                        }
                    }

                    override fun onVideoSizeChanged(size: VideoSize) {
                        videoWidth = size.width
                        videoHeight = size.height
                        updateTextureViewSize()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        toast(R.string.video_trim_load_failed)
                    }
                })
                prepare()
            }

        exoPlayer = player
        if (binding.trimTextureView.isAvailable) {
            player.setVideoTextureView(binding.trimTextureView)
        }
    }

    private fun onDurationReady(durationMs: Long) {
        videoDurationMs = durationMs
        val range = VideoTrimUtils.clampRange(0L, durationMs, durationMs)
        trimStartMs = range.startMs
        trimEndMs = range.endMs
        binding.trimTimeline.setDuration(durationMs)
        updateTimeLabels()
        loadThumbnailsAsync(durationMs)
    }

    private fun loadThumbnailsAsync(durationMs: Long) {
        if (durationMs <= 0L) return
        ensureBackgroundThread {
            val bitmaps = ArrayList<Bitmap>(THUMBNAIL_COUNT)
            val retriever = MediaMetadataRetriever()
            try {
                when {
                    sourcePath.startsWith("content://") || sourcePath.startsWith("file://") -> {
                        retriever.setDataSource(this, sourcePath.toUri())
                    }
                    else -> retriever.setDataSource(sourcePath)
                }

                for (i in 0 until THUMBNAIL_COUNT) {
                    if (isDestroyedFlag.get()) break
                    val timeUs = ((durationMs * 1000L) * i) / THUMBNAIL_COUNT
                    val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (frame != null) {
                        val scaled = scaleDownBitmap(frame, THUMBNAIL_TARGET_HEIGHT_PX)
                        if (scaled !== frame) {
                            frame.recycle()
                        }
                        bitmaps.add(scaled)
                    }
                }
            } catch (_: Exception) {
                // Graceful fallback: timeline still works without thumbnails.
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }

            if (isDestroyedFlag.get()) {
                bitmaps.forEach { if (!it.isRecycled) it.recycle() }
                return@ensureBackgroundThread
            }

            runOnUiThread {
                if (isDestroyedFlag.get()) {
                    bitmaps.forEach { if (!it.isRecycled) it.recycle() }
                } else {
                    recycleThumbnails()
                    extractedBitmaps = bitmaps
                    binding.trimTimeline.setThumbnails(bitmaps)
                }
            }
        }
    }

    private fun scaleDownBitmap(source: Bitmap, targetHeight: Int): Bitmap {
        if (source.height <= targetHeight || source.height <= 0 || source.width <= 0) {
            return source
        }
        val ratio = targetHeight.toFloat() / source.height.toFloat()
        val targetWidth = (source.width * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    private fun recycleThumbnails() {
        extractedBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        extractedBitmaps = emptyList()
    }

    private fun updateTextureViewSize() {
        val containerW = binding.trimPreviewContainer.width
        val containerH = binding.trimPreviewContainer.height
        if (containerW <= 0 || containerH <= 0 || videoWidth <= 0 || videoHeight <= 0) return

        val (fitW, fitH) = RotationUtils.fittedVideoLayoutSize(
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            screenWidth = containerW,
            screenHeight = containerH,
            rotationDegrees = 0
        )
        val lp = binding.trimTextureView.layoutParams
        if (lp.width != fitW || lp.height != fitH) {
            lp.width = fitW
            lp.height = fitH
            binding.trimTextureView.layoutParams = lp
        }
    }

    private fun togglePlayback() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            pausePlayback()
        } else {
            val pos = player.currentPosition
            if (pos < trimStartMs || pos >= trimEndMs) {
                player.seekTo(trimStartMs)
            }
            player.play()
        }
    }

    private fun pausePlayback() {
        mainHandler.removeCallbacks(playheadUpdater)
        exoPlayer?.pause()
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        val icon = if (isPlaying) {
            org.fossify.commons.R.drawable.ic_pause_outline_vector
        } else {
            org.fossify.commons.R.drawable.ic_play_outline_vector
        }
        binding.trimPlayPause.setImageResource(icon)
    }

    private fun updateTimeLabels() {
        val range = VideoTrimUtils.TrimRange(trimStartMs, trimEndMs)
        binding.trimStartValue.text = VideoTrimUtils.formatTrimTime(range.startMs)
        binding.trimEndValue.text = VideoTrimUtils.formatTrimTime(range.endMs)
        binding.trimDurationValue.text = VideoTrimUtils.formatTrimTime(range.durationMs)
    }

    private fun startSaveAsFlow() {
        if (videoDurationMs <= 0L) {
            toast(R.string.video_trim_load_failed)
            return
        }
        pausePlayback()
        val suggestedPath = if (sourcePath.startsWith("content://")) {
            "${internalStoragePath}/DCIM/trimmed.mp4"
        } else {
            VideoTrimUtils.defaultTrimmedPath(sourcePath)
        }
        SaveAsDialog(this, suggestedPath, appendFilename = false) { destPath ->
            performTrimAndSave(destPath)
        }
    }

    private fun startOverwriteFlow() {
        if (videoDurationMs <= 0L) {
            toast(R.string.video_trim_load_failed)
            return
        }
        if (sourcePath.startsWith("content://")) {
            startSaveAsFlow()
            return
        }
        pausePlayback()
        ensureWritablePath(
            targetPath = sourcePath,
            confirmOverwrite = true
        ) { writablePath ->
            performTrimAndSave(writablePath)
        }
    }

    private fun performTrimAndSave(destPath: String) {
        if (isSaving) return
        isSaving = true
        trimCancelled.set(false)
        binding.trimProgressOverlay.beVisible()
        binding.trimProgressBar.progress = 0

        val startMs = trimStartMs
        val endMs = trimEndMs

        ensureBackgroundThread {
            val tmpPath = "$recycleBinPath/.tmp_trim_${System.currentTimeMillis()}_${destPath.getFilenameFromPath()}"
            val tmpFile = File(tmpPath)
            val tmpFileDirItem = FileDirItem(tmpPath, tmpPath.getFilenameFromPath())
            var succeeded = false
            var cancelled = false

            try {
                VideoTrimmer.trim(
                    context = this,
                    sourcePath = sourcePath,
                    destFile = tmpFile,
                    startMs = startMs,
                    endMs = endMs,
                    isCancelled = { trimCancelled.get() },
                    onProgress = { fraction ->
                        runOnUiThread {
                            if (!isDestroyedFlag.get()) {
                                binding.trimProgressBar.progress = (fraction * 100f).toInt().coerceIn(0, 100)
                            }
                        }
                    }
                )
                copyFile(tmpPath, destPath)
                rescanPaths(arrayListOf(destPath))
                succeeded = true
            } catch (_: CancellationException) {
                cancelled = true
            } catch (_: Exception) {
                succeeded = false
            } finally {
                tryDeleteFileDirItem(tmpFileDirItem, false, true)
            }

            runOnUiThread {
                isSaving = false
                if (isDestroyedFlag.get()) return@runOnUiThread
                binding.trimProgressOverlay.beGone()
                when {
                    succeeded -> {
                        toast(org.fossify.commons.R.string.file_saved)
                        setResult(RESULT_OK)
                        finish()
                    }
                    cancelled -> {
                        // User cancelled; stay in trimmer.
                    }
                    else -> {
                        toast(R.string.video_trim_save_failed)
                    }
                }
            }
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        exoPlayer?.setVideoTextureView(binding.trimTextureView)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        exoPlayer?.clearVideoTextureView(binding.trimTextureView)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
