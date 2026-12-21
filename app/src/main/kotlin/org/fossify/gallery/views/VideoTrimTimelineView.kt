package org.fossify.gallery.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import org.fossify.gallery.helpers.VideoTrimUtils
import kotlin.math.abs

class VideoTrimTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onRangeChanged(startMs: Long, endMs: Long, draggingStart: Boolean)
        fun onScrub(positionMs: Long)
        fun onDragStateChanged(isDragging: Boolean)
    }

    private enum class DragTarget {
        NONE, START_HANDLE, END_HANDLE, PLAYHEAD
    }

    var listener: Listener? = null

    private var totalDurationMs = 0L
    private var startMs = 0L
    private var endMs = 0L
    private var playheadMs = 0L
    private var dragTarget = DragTarget.NONE
    private var thumbnails: List<Bitmap> = emptyList()

    private val density = resources.displayMetrics.density
    private val handleWidthPx = 16f * density
    private val touchSlopRadiusPx = 36f * density
    private val borderThicknessPx = 3f * density
    private val cornerRadiusPx = 6f * density
    private val playheadWidthPx = 3f * density

    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A2A2A")
        style = Paint.Style.FILL
    }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA000000")
        style = Paint.Style.FILL
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF9800")
        style = Paint.Style.FILL
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val playheadStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99000000")
        style = Paint.Style.FILL
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val trackRect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val handleRect = RectF()

    fun setAccentColor(color: Int) {
        accentPaint.color = color
        invalidate()
    }

    fun setDuration(durationMs: Long) {
        totalDurationMs = durationMs.coerceAtLeast(0L)
        val clamped = VideoTrimUtils.clampRange(0L, totalDurationMs, totalDurationMs)
        startMs = clamped.startMs
        endMs = clamped.endMs
        playheadMs = startMs
        invalidate()
    }

    fun setRange(newStartMs: Long, newEndMs: Long) {
        val clamped = VideoTrimUtils.clampRange(newStartMs, newEndMs, totalDurationMs)
        startMs = clamped.startMs
        endMs = clamped.endMs
        playheadMs = playheadMs.coerceIn(startMs, endMs)
        invalidate()
    }

    fun setPlayheadPosition(positionMs: Long) {
        if (dragTarget == DragTarget.NONE) {
            playheadMs = positionMs.coerceIn(startMs, endMs)
            invalidate()
        }
    }

    fun setThumbnails(bitmaps: List<Bitmap>) {
        thumbnails = bitmaps
        invalidate()
    }

    fun getStartMs(): Long = startMs
    fun getEndMs(): Long = endMs

    private fun trackLeft(): Float = paddingLeft + handleWidthPx
    private fun trackRight(): Float = (width - paddingRight - handleWidthPx).coerceAtLeast(trackLeft() + 1f)
    private fun trackTop(): Float = paddingTop.toFloat() + 4f * density
    private fun trackBottom(): Float = (height - paddingBottom).toFloat() - 4f * density

    private fun msToX(ms: Long): Float {
        if (totalDurationMs <= 0L) return trackLeft()
        val fraction = (ms.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
        return trackLeft() + fraction * (trackRight() - trackLeft())
    }

    private fun xToMs(x: Float): Long {
        if (totalDurationMs <= 0L) return 0L
        val left = trackLeft()
        val span = (trackRight() - left).coerceAtLeast(1f)
        val fraction = ((x - left) / span).coerceIn(0f, 1f)
        return (fraction * totalDurationMs).toLong()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val left = trackLeft()
        val right = trackRight()
        val top = trackTop()
        val bottom = trackBottom()
        if (right <= left || bottom <= top) return

        trackRect.set(left, top, right, bottom)
        canvas.drawRoundRect(trackRect, cornerRadiusPx, cornerRadiusPx, trackBgPaint)

        // Draw filmstrip thumbnails
        if (thumbnails.isNotEmpty()) {
            val cellWidth = (right - left) / thumbnails.size.toFloat()
            thumbnails.forEachIndexed { index, bitmap ->
                if (!bitmap.isRecycled) {
                    val cellLeft = left + index * cellWidth
                    val cellRight = cellLeft + cellWidth
                    dstRect.set(cellLeft, top, cellRight, bottom)
                    computeCenterCropSrcRect(bitmap.width, bitmap.height, dstRect.width(), dstRect.height(), srcRect)
                    canvas.drawBitmap(bitmap, srcRect, dstRect, thumbPaint)
                }
            }
        }

        val startX = msToX(startMs)
        val endX = msToX(endMs)

        // Dim regions outside [startMs, endMs]
        if (startX > left) {
            canvas.drawRect(left, top, startX, bottom, dimPaint)
        }
        if (endX < right) {
            canvas.drawRect(endX, top, right, bottom, dimPaint)
        }

        // Top and bottom accent bars spanning the selected range
        canvas.drawRect(startX, top, endX, top + borderThicknessPx, accentPaint)
        canvas.drawRect(startX, bottom - borderThicknessPx, endX, bottom, accentPaint)

        // Left trim handle
        handleRect.set(startX - handleWidthPx, top, startX, bottom)
        canvas.drawRoundRect(handleRect, cornerRadiusPx, cornerRadiusPx, accentPaint)
        drawHandleGrip(canvas, handleRect)

        // Right trim handle
        handleRect.set(endX, top, endX + handleWidthPx, bottom)
        canvas.drawRoundRect(handleRect, cornerRadiusPx, cornerRadiusPx, accentPaint)
        drawHandleGrip(canvas, handleRect)

        // Playhead indicator
        val playX = msToX(playheadMs).coerceIn(startX, endX)
        val halfPlay = playheadWidthPx / 2f
        canvas.drawRect(
            playX - halfPlay - density,
            top - 2f * density,
            playX + halfPlay + density,
            bottom + 2f * density,
            playheadStrokePaint
        )
        canvas.drawRect(
            playX - halfPlay,
            top - 2f * density,
            playX + halfPlay,
            bottom + 2f * density,
            playheadPaint
        )
    }

    private fun drawHandleGrip(canvas: Canvas, rect: RectF) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val halfLen = (rect.height() * 0.22f).coerceAtLeast(6f * density)
        canvas.drawLine(cx, cy - halfLen, cx, cy + halfLen, gripPaint)
    }

    private fun computeCenterCropSrcRect(
        bmpW: Int,
        bmpH: Int,
        dstW: Float,
        dstH: Float,
        out: Rect
    ) {
        if (bmpW <= 0 || bmpH <= 0 || dstW <= 0f || dstH <= 0f) {
            out.set(0, 0, bmpW.coerceAtLeast(0), bmpH.coerceAtLeast(0))
            return
        }
        val bmpAspect = bmpW.toFloat() / bmpH.toFloat()
        val dstAspect = dstW / dstH
        if (bmpAspect > dstAspect) {
            val cropW = (bmpH * dstAspect).toInt().coerceIn(1, bmpW)
            val left = (bmpW - cropW) / 2
            out.set(left, 0, left + cropW, bmpH)
        } else {
            val cropH = (bmpW / dstAspect).toInt().coerceIn(1, bmpH)
            val top = (bmpH - cropH) / 2
            out.set(0, top, bmpW, top + cropH)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (totalDurationMs <= 0L) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val startHandleCenter = msToX(startMs) - handleWidthPx / 2f
                val endHandleCenter = msToX(endMs) + handleWidthPx / 2f
                val distStart = abs(x - startHandleCenter)
                val distEnd = abs(x - endHandleCenter)

                dragTarget = when {
                    distStart <= touchSlopRadiusPx && distStart <= distEnd -> DragTarget.START_HANDLE
                    distEnd <= touchSlopRadiusPx -> DragTarget.END_HANDLE
                    x in (msToX(startMs) - density * 8f)..(msToX(endMs) + density * 8f) -> DragTarget.PLAYHEAD
                    else -> DragTarget.NONE
                }

                if (dragTarget != DragTarget.NONE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    listener?.onDragStateChanged(true)
                    handleDragMove(x)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragTarget != DragTarget.NONE) {
                    handleDragMove(event.x)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragTarget != DragTarget.NONE) {
                    dragTarget = DragTarget.NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    listener?.onDragStateChanged(false)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleDragMove(x: Float) {
        val targetMs = xToMs(x)
        when (dragTarget) {
            DragTarget.START_HANDLE -> {
                val range = VideoTrimUtils.moveStartHandle(targetMs, endMs, totalDurationMs)
                if (range.startMs != startMs || range.endMs != endMs) {
                    startMs = range.startMs
                    endMs = range.endMs
                    playheadMs = startMs
                    invalidate()
                    listener?.onRangeChanged(startMs, endMs, draggingStart = true)
                }
            }

            DragTarget.END_HANDLE -> {
                val range = VideoTrimUtils.moveEndHandle(startMs, targetMs, totalDurationMs)
                if (range.startMs != startMs || range.endMs != endMs) {
                    startMs = range.startMs
                    endMs = range.endMs
                    playheadMs = endMs
                    invalidate()
                    listener?.onRangeChanged(startMs, endMs, draggingStart = false)
                }
            }

            DragTarget.PLAYHEAD -> {
                val clamped = targetMs.coerceIn(startMs, endMs)
                if (clamped != playheadMs) {
                    playheadMs = clamped
                    invalidate()
                    listener?.onScrub(clamped)
                }
            }

            DragTarget.NONE -> Unit
        }
    }
}
