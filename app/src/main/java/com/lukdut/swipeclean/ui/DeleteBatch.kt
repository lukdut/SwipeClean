package com.lukdut.swipeclean.ui

import com.lukdut.swipeclean.data.DeletionMode
import com.lukdut.swipeclean.data.MediaPhoto

// Android 16 limits each MediaStore confirmation to 2,000 URIs.
internal const val MEDIA_REQUEST_LIMIT = 2_000

/** Keep the original selection and mode fixed across system confirmation dialogs. */
internal class DeleteBatch(
    val mode: DeletionMode,
    val selection: List<MediaPhoto>,
    private val limit: Int = MEDIA_REQUEST_LIMIT,
    val offset: Int = 0
) {
    init {
        require(limit in 1..MEDIA_REQUEST_LIMIT)
    }

    val total = selection.size
    val photos = selection.subList(offset, minOf(offset + limit, total))

    fun next(): DeleteBatch? {
        val start = offset + photos.size
        return if (start < total) DeleteBatch(mode, selection, limit, start) else null
    }
}
