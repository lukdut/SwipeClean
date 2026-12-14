package com.lukdut.swipeclean.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import coil.ImageLoader
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Scale
import com.lukdut.swipeclean.data.MediaPhoto
import com.lukdut.swipeclean.data.reviewKey

/** A reused URI must never show a cached preview of a different revision. */
@Composable
internal fun MediaPhoto.imageRequest(): ImageRequest {
    val context = LocalContext.current
    return remember(context, this) {
        ImageRequest.Builder(context).data(uri).memoryCacheKey(reviewKey()).build()
    }
}

/** Key by revision, not slot. A prefetched photo keeps its in-flight request or decoded
 * image as it becomes the front card. Coil cancels requests that leave this window. */
@Composable
internal fun rememberSwipePreviews(
    current: MediaPhoto,
    upcoming: List<MediaPhoto>,
    attempt: Int,
    imageLoader: ImageLoader
): List<AsyncImagePainter> {
    val context = LocalContext.current
    val windowSize = LocalWindowInfo.current.containerSize
    val painters = ArrayList<AsyncImagePainter>(upcoming.size + 1)
    for (photo in listOf(current) + upcoming) {
        key(photo, windowSize, if (photo == current) attempt else 0) {
            val request = remember(context) {
                // Explicit size starts Coil decoding even before a preview is drawn.
                ImageRequest.Builder(context)
                    .data(photo.uri)
                    .size(windowSize.width.coerceAtLeast(1), windowSize.height.coerceAtLeast(1))
                    .scale(Scale.FIT)
                    .memoryCacheKey("swipe:${photo.reviewKey()}")
                    .build()
            }
            painters += rememberAsyncImagePainter(request, imageLoader)
        }
    }
    return painters
}
