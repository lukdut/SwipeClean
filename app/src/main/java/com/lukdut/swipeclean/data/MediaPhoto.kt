package com.lukdut.swipeclean.data

import android.net.Uri

data class MediaPhoto(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateAdded: Long,
    val size: Long,
    val dateModified: Long = 0,
    val dateTaken: Long = 0,
    val generationModified: Long = 0,
    val volumeName: String = "",
    val volumeVersion: String = ""
)

/** Keep the format of existing recommendation history and analysis records. */
fun MediaPhoto.feedbackKey(): String = "$id:$uri:$dateAdded:$dateModified:$size"

/** Generation numbers are scoped to a particular version of the MediaStore volume. */
fun MediaPhoto.reviewKey(): String = "${feedbackKey()}:$volumeName:$volumeVersion:$generationModified"

fun MediaPhoto.ageDays(atMillis: Long): Float? = dateTaken.takeIf { it > 0 && it <= atMillis }
    ?.let { (atMillis - it) / 86_400_000f }
