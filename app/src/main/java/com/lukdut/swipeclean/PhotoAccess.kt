package com.lukdut.swipeclean

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.annotation.SuppressLint

internal enum class PhotoAccess { DENIED, SELECTED, FULL }

// The caller passes SDK_INT explicitly so tests can cover each Android version.
@SuppressLint("InlinedApi")
internal fun photoPermissions(sdk: Int): Array<String> = when {
    sdk >= 34 -> arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
    sdk >= 33 -> arrayOf(READ_MEDIA_IMAGES)
    else -> arrayOf(READ_EXTERNAL_STORAGE)
}

internal fun resolvePhotoAccess(sdk: Int, granted: (String) -> Boolean): PhotoAccess {
    val permissions = photoPermissions(sdk)
    return when {
        granted(permissions.first()) -> PhotoAccess.FULL
        permissions.getOrNull(1)?.let(granted) == true -> PhotoAccess.SELECTED
        else -> PhotoAccess.DENIED
    }
}
