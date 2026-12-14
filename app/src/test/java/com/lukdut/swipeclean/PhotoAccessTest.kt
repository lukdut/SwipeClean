package com.lukdut.swipeclean

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoAccessTest {
    @Test fun android11Through12OnlyRequestStorageReadAccess() {
        for (sdk in 30..32) {
            assertArrayEquals(arrayOf(READ_EXTERNAL_STORAGE), photoPermissions(sdk))
            assertEquals(PhotoAccess.FULL, resolvePhotoAccess(sdk) { it == READ_EXTERNAL_STORAGE })
            assertEquals(PhotoAccess.DENIED, resolvePhotoAccess(sdk) { it == READ_MEDIA_IMAGES })
        }
    }

    @Test fun android13RequestsOnlyImages() {
        assertArrayEquals(arrayOf(READ_MEDIA_IMAGES), photoPermissions(33))
        assertEquals(PhotoAccess.FULL, resolvePhotoAccess(33) { it == READ_MEDIA_IMAGES })
        assertEquals(PhotoAccess.DENIED, resolvePhotoAccess(33) { it != READ_MEDIA_IMAGES })
    }

    @Test fun android14AndAboveDistinguishPartialAccessFromFullAccessAndRevocation() {
        for (sdk in 34..36) {
            assertArrayEquals(arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED), photoPermissions(sdk))
            val grants = photoPermissions(sdk).toMutableSet()
            assertEquals(PhotoAccess.FULL, resolvePhotoAccess(sdk, grants::contains))
            grants.remove(READ_MEDIA_IMAGES)
            assertEquals(PhotoAccess.SELECTED, resolvePhotoAccess(sdk, grants::contains))
            grants.clear()
            assertEquals(PhotoAccess.DENIED, resolvePhotoAccess(sdk, grants::contains))
        }
    }
}
