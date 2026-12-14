package com.lukdut.swipeclean.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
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
