package com.lukdut.swipeclean.data

import androidx.room.withTransaction
import com.lukdut.swipeclean.data.db.AppDatabase
import com.lukdut.swipeclean.data.db.PhotoAnalysisEntity
import com.lukdut.swipeclean.data.db.PhotoFeedbackEntity
import com.lukdut.swipeclean.data.db.PhotoReviewEntity
import com.lukdut.swipeclean.data.db.PhotoReviewStatus

// Leave space for additional parameters on SQLite builds limited to 999 bindings.
private const val SQL_BATCH_SIZE = 500

class PhotoFeedbackRepository(private val db: AppDatabase) {
    private val feedback = db.photoFeedbackDao()
    private val reviews = db.photoReviewDao()

    suspend fun review(photo: MediaPhoto, status: PhotoReviewStatus, now: Long = System.currentTimeMillis()) =
        db.withTransaction {
            reviews.upsert(PhotoReviewEntity(photo.id, status, now, photo.reviewKey()))
            // Preserve the actual producer version. Consumers filter by the active model.
            val cached = db.photoAnalysisDao().getById(photo.id)?.takeIf { it.matches(photo) &&
                it.embeddingVersion != null && PhotoEmbedding.decode(it.embedding, it.embedding?.size ?: 0) != null }
            val decision = if (status == PhotoReviewStatus.KEPT) FeedbackDecision.KEPT else FeedbackDecision.TRASH
            feedback.upsert(PhotoFeedbackEntity(photo.feedbackKey(), photo.id, decision,
                cached?.embedding, cached?.embeddingVersion, photo.ageDays(now), now))
            feedback.trim(decision.name)
        }

    /** A missing photo may just be outside the current permission scope. Only compare visible rows. */
    suspend fun reconcileReviews(photos: List<MediaPhoto>): Map<Long, PhotoReviewEntity> = db.withTransaction {
        val saved = reviews.getAll().associateBy { it.mediaStoreId }
        val valid = mutableMapOf<Long, PhotoReviewEntity>()
        val stale = mutableListOf<Long>()
        for (photo in photos) {
            val review = saved[photo.id] ?: continue
            val key = photo.reviewKey()
            when {
                review.photoKey == key -> valid[photo.id] = review
                // Upgrade a v4 keep decision once its old revision key can be checked.
                review.status == PhotoReviewStatus.KEPT && review.photoKey == photo.feedbackKey() -> {
                    val upgraded = review.copy(photoKey = key)
                    reviews.upsert(upgraded)
                    valid[photo.id] = upgraded
                }
                else -> stale.add(photo.id)
            }
        }
        stale.chunked(SQL_BATCH_SIZE).forEach { batch ->
            clearReviews(batch)
            db.photoAnalysisDao().deleteByIds(batch)
        }
        valid
    }

    private suspend fun clearReviews(batch: List<Long>) {
        reviews.deleteByIds(batch)
        feedback.undoTrash(batch)
    }

    suspend fun restore(ids: Collection<Long>) = db.withTransaction {
        ids.chunked(SQL_BATCH_SIZE).forEach { clearReviews(it) }
    }

    suspend fun undoReview(photo: MediaPhoto) = db.withTransaction {
        reviews.deleteById(photo.id)
        feedback.undoReview(photo.feedbackKey())
    }

    suspend fun resetProgress() = db.withTransaction {
        reviews.deleteAll()
        feedback.undoAllTrash()
    }

    suspend fun saveAnalysis(batch: List<PhotoAnalysisEntity>) = db.withTransaction {
        db.photoAnalysisDao().upsertAll(batch)
        for (entry in batch) {
            if (entry.embeddingVersion != null && PhotoEmbedding.decode(entry.embedding, entry.embedding?.size ?: 0) != null) {
                val key = "${entry.mediaStoreId}:${entry.uri}:${entry.dateAdded}:${entry.dateModified}:${entry.size}"
                // UPDATE only: a restore or 'forget history' must never be undone by an in-flight analysis.
                feedback.attachEmbedding(key, checkNotNull(entry.embedding), checkNotNull(entry.embeddingVersion))
            }
        }
    }

    suspend fun deleted(photos: List<MediaPhoto>) = confirmRemoval(photos, FeedbackDecision.DELETED)

    suspend fun systemTrashed(photos: List<MediaPhoto>) = confirmRemoval(photos, FeedbackDecision.SYSTEM_TRASH)

    private suspend fun confirmRemoval(photos: List<MediaPhoto>, decision: FeedbackDecision) =
        db.withTransaction {
            photos.chunked(SQL_BATCH_SIZE).forEach { batch ->
                val ids = batch.map { it.id }
                feedback.confirmRemoval(batch.map { it.feedbackKey() }, decision.name)
                reviews.deleteByIds(ids)
                db.photoAnalysisDao().deleteByIds(ids)
            }
            feedback.trim(decision.name)
        }

    suspend fun reconcilePendingSystemTrash(ids: Collection<Long>) = db.withTransaction {
        if (ids.isEmpty()) return@withTransaction
        // Recover an interrupted result callback only from rows positively identified as
        // trashed by MediaStore. A later explicit review takes precedence over recovery.
        val pending = ids.toSet().intersect(
            reviews.getIdsByStatus(PhotoReviewStatus.TRASH).toSet())
        pending.chunked(SQL_BATCH_SIZE).forEach { batch ->
            feedback.confirmSystemTrashByIds(batch)
            reviews.deleteByIds(batch)
            db.photoAnalysisDao().deleteByIds(batch)
        }
        if (pending.isNotEmpty()) feedback.trim(FeedbackDecision.SYSTEM_TRASH.name)
    }

    suspend fun reconcileSystemTrash(availableIds: Collection<Long>) = db.withTransaction {
        // Normal MediaStore queries exclude trashed files. A visible file has returned from
        // system trash; the earlier decision must no longer influence recommendations.
        // Match the ID because moving out of trash can change the file's revision key.
        availableIds.chunked(SQL_BATCH_SIZE).forEach { feedback.undoSystemTrash(it) }
    }
}
