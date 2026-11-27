package org.fossify.gallery.helpers

object RotationUtils {
    const val DEGREES_0 = 0
    const val DEGREES_90 = 90
    const val DEGREES_180 = 180
    const val DEGREES_270 = 270
    const val FULL_CIRCLE_DEGREES = 360

    private val losslessContainerExtensions = setOf("mp4", "m4v", "mov", "3gp", "3gpp")

    fun normalizeDegrees(degrees: Int): Int {
        val remainder = degrees % FULL_CIRCLE_DEGREES
        return if (remainder < DEGREES_0) {
            remainder + FULL_CIRCLE_DEGREES
        } else {
            remainder
        }
    }

    fun combinedRotation(existingRotation: Int, delta: Int): Int {
        return normalizeDegrees(existingRotation + delta)
    }

    fun shouldSwapAspectRatio(degrees: Int): Boolean {
        val normalized = normalizeDegrees(degrees)
        return normalized == DEGREES_90 || normalized == DEGREES_270
    }

    /**
     * Layout width and height of an unrotated TextureView so that after [rotationDegrees]
     * the visual fits inside [screenWidth] x [screenHeight] without clipping or stretching.
     */
    fun fittedVideoLayoutSize(
        videoWidth: Int,
        videoHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        rotationDegrees: Int
    ): Pair<Int, Int> {
        if (videoWidth <= 0 || videoHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            return screenWidth.coerceAtLeast(1) to screenHeight.coerceAtLeast(1)
        }

        val swap = shouldSwapAspectRatio(rotationDegrees)
        val availableWidth = if (swap) screenHeight else screenWidth
        val availableHeight = if (swap) screenWidth else screenHeight
        val videoProportion = videoWidth.toFloat() / videoHeight.toFloat()
        val availableProportion = availableWidth.toFloat() / availableHeight.toFloat()

        return if (videoProportion > availableProportion) {
            val height = (availableWidth.toFloat() / videoProportion).toInt().coerceAtLeast(1)
            availableWidth to height
        } else {
            val width = (videoProportion * availableHeight.toFloat()).toInt().coerceAtLeast(1)
            width to availableHeight
        }
    }

    fun isLosslessRotationContainer(path: String): Boolean {
        val extension = path.substringAfterLast('.', "").lowercase()
        return extension in losslessContainerExtensions
    }
}
