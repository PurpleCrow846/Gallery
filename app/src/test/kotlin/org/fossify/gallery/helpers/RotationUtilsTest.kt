package org.fossify.gallery.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RotationUtilsTest {

    @Test
    fun normalizeDegrees_wrapsAroundFullCircle() {
        assertEquals(0, RotationUtils.normalizeDegrees(0))
        assertEquals(90, RotationUtils.normalizeDegrees(90))
        assertEquals(180, RotationUtils.normalizeDegrees(180))
        assertEquals(270, RotationUtils.normalizeDegrees(270))
        assertEquals(0, RotationUtils.normalizeDegrees(360))
        assertEquals(90, RotationUtils.normalizeDegrees(450))
        assertEquals(270, RotationUtils.normalizeDegrees(-90))
        assertEquals(180, RotationUtils.normalizeDegrees(-180))
        assertEquals(90, RotationUtils.normalizeDegrees(-270))
        assertEquals(0, RotationUtils.normalizeDegrees(-360))
    }

    @Test
    fun combinedRotation_stepsRightAndWrapsToZero() {
        var degrees = 0
        degrees = RotationUtils.combinedRotation(degrees, RotationUtils.DEGREES_90)
        assertEquals(90, degrees)
        degrees = RotationUtils.combinedRotation(degrees, RotationUtils.DEGREES_90)
        assertEquals(180, degrees)
        degrees = RotationUtils.combinedRotation(degrees, RotationUtils.DEGREES_90)
        assertEquals(270, degrees)
        degrees = RotationUtils.combinedRotation(degrees, RotationUtils.DEGREES_90)
        assertEquals(0, degrees)
    }

    @Test
    fun combinedRotation_addsExistingOrientationAndDelta() {
        assertEquals(180, RotationUtils.combinedRotation(90, 90))
        assertEquals(0, RotationUtils.combinedRotation(270, 90))
        assertEquals(90, RotationUtils.combinedRotation(0, 450))
        assertEquals(0, RotationUtils.combinedRotation(90, 270))
        assertEquals(180, RotationUtils.combinedRotation(90, -270))
        assertEquals(90, RotationUtils.combinedRotation(-90, 180))
    }

    @Test
    fun shouldSwapAspectRatio_onlyAtOddRightAngles() {
        assertFalse(RotationUtils.shouldSwapAspectRatio(0))
        assertTrue(RotationUtils.shouldSwapAspectRatio(90))
        assertFalse(RotationUtils.shouldSwapAspectRatio(180))
        assertTrue(RotationUtils.shouldSwapAspectRatio(270))
        assertFalse(RotationUtils.shouldSwapAspectRatio(360))
        assertTrue(RotationUtils.shouldSwapAspectRatio(-90))
        assertTrue(RotationUtils.shouldSwapAspectRatio(450))
    }

    @Test
    fun fittedVideoLayoutSize_portraitScreenLandscapeVideo() {
        val (width0, height0) = RotationUtils.fittedVideoLayoutSize(
            videoWidth = 1920,
            videoHeight = 1080,
            screenWidth = 1080,
            screenHeight = 1920,
            rotationDegrees = 0
        )
        assertEquals(1080, width0)
        assertEquals(607, height0)

        val (width90, height90) = RotationUtils.fittedVideoLayoutSize(
            videoWidth = 1920,
            videoHeight = 1080,
            screenWidth = 1080,
            screenHeight = 1920,
            rotationDegrees = 90
        )
        assertEquals(1920, width90)
        assertEquals(1080, height90)

        val (width180, height180) = RotationUtils.fittedVideoLayoutSize(
            videoWidth = 1920,
            videoHeight = 1080,
            screenWidth = 1080,
            screenHeight = 1920,
            rotationDegrees = 180
        )
        assertEquals(width0, width180)
        assertEquals(height0, height180)

        val (width270, height270) = RotationUtils.fittedVideoLayoutSize(
            videoWidth = 1920,
            videoHeight = 1080,
            screenWidth = 1080,
            screenHeight = 1920,
            rotationDegrees = 270
        )
        assertEquals(width90, width270)
        assertEquals(height90, height270)
    }

    @Test
    fun fittedVideoLayoutSize_rotatedVisualFitsScreen() {
        val cases = listOf(
            Quadruple(1920, 1080, 1920, 1080),
            Quadruple(1920, 1080, 1080, 1920),
            Quadruple(1080, 1920, 1080, 1920),
            Quadruple(1080, 1920, 1920, 1080),
            Quadruple(640, 480, 1080, 1920)
        )

        for (screenAndVideo in cases) {
            val videoWidth = screenAndVideo.first
            val videoHeight = screenAndVideo.second
            val screenWidth = screenAndVideo.third
            val screenHeight = screenAndVideo.fourth
            for (degrees in listOf(0, 90, 180, 270, 360, -90)) {
                val (layoutWidth, layoutHeight) = RotationUtils.fittedVideoLayoutSize(
                    videoWidth = videoWidth,
                    videoHeight = videoHeight,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    rotationDegrees = degrees
                )
                val visualWidth = if (RotationUtils.shouldSwapAspectRatio(degrees)) {
                    layoutHeight
                } else {
                    layoutWidth
                }
                val visualHeight = if (RotationUtils.shouldSwapAspectRatio(degrees)) {
                    layoutWidth
                } else {
                    layoutHeight
                }
                assertTrue(
                    "visual overflow at $degrees for ${videoWidth}x$videoHeight on ${screenWidth}x$screenHeight: ${visualWidth}x$visualHeight",
                    visualWidth <= screenWidth && visualHeight <= screenHeight
                )
                val expectedSwap = RotationUtils.shouldSwapAspectRatio(degrees)
                val visualAspect = visualWidth.toFloat() / visualHeight.toFloat()
                val sourceAspect = if (expectedSwap) {
                    videoHeight.toFloat() / videoWidth.toFloat()
                } else {
                    videoWidth.toFloat() / videoHeight.toFloat()
                }
                val aspectDelta = kotlin.math.abs(visualAspect - sourceAspect)
                assertTrue("aspect stretched at $degrees: $visualAspect vs $sourceAspect", aspectDelta < 0.02f)
            }
        }
    }

    @Test
    fun isLosslessRotationContainer_acceptsMp4AndMov() {
        assertTrue(RotationUtils.isLosslessRotationContainer("/sdcard/DCIM/a.mp4"))
        assertTrue(RotationUtils.isLosslessRotationContainer("clip.MOV"))
        assertTrue(RotationUtils.isLosslessRotationContainer("clip.m4v"))
        assertTrue(RotationUtils.isLosslessRotationContainer("clip.3gp"))
        assertFalse(RotationUtils.isLosslessRotationContainer("clip.mkv"))
        assertFalse(RotationUtils.isLosslessRotationContainer("clip.webm"))
        assertFalse(RotationUtils.isLosslessRotationContainer("clip.avi"))
    }

    private data class Quadruple(
        val first: Int,
        val second: Int,
        val third: Int,
        val fourth: Int
    )
}
