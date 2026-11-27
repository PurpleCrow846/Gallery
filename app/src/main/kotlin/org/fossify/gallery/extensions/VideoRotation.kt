package org.fossify.gallery.extensions

import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.toast
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.R
import org.fossify.gallery.helpers.RotationUtils
import org.fossify.gallery.helpers.VideoRotationSaver
import java.io.File

fun BaseSimpleActivity.saveRotatedVideoToFile(
    oldPath: String,
    newPath: String,
    addedDegrees: Int,
    showToasts: Boolean,
    callback: () -> Unit
) {
    if (RotationUtils.normalizeDegrees(addedDegrees) == 0) {
        callback.invoke()
        return
    }

    if (!RotationUtils.isLosslessRotationContainer(oldPath)) {
        if (showToasts) {
            toast(R.string.video_rotation_save_failed)
        }
        return
    }

    val tmpPath = "$recycleBinPath/.tmp_rotate_${newPath.getFilenameFromPath()}"
    val tmpFile = File(tmpPath)
    val tmpFileDirItem = FileDirItem(tmpPath, tmpPath.getFilenameFromPath())
    try {
        VideoRotationSaver.remuxWithAddedRotation(
            context = this,
            sourcePath = oldPath,
            destFile = tmpFile,
            addedDegrees = addedDegrees
        )

        val oldLastModified = File(oldPath).lastModified()
        copyFile(tmpPath, newPath)
        rescanPaths(arrayListOf(newPath))
        fileRotatedSuccessfully(newPath, oldLastModified)
        callback.invoke()
    } catch (_: Exception) {
        if (showToasts) {
            toast(R.string.video_rotation_save_failed)
        }
    } finally {
        tryDeleteFileDirItem(tmpFileDirItem, false, true)
    }
}
