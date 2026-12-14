package com.lukdut.swipeclean.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lukdut.swipeclean.data.db.AppDatabase
import com.lukdut.swipeclean.data.db.PhotoAnalysisEntity
import com.lukdut.swipeclean.data.db.PhotoFeedbackEntity
import com.lukdut.swipeclean.data.db.PhotoReviewEntity
import com.lukdut.swipeclean.data.db.PhotoReviewStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashReviewTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun item(id: Long) = MediaPhoto(id, Uri.parse("content://media/external/images/media/$id"),
        "test-$id", 100, 1234, 200, generationModified = 41L)

    @Test fun changedGenerationResetsReviewCacheAndPendingFeedbackButPartialAccessPreservesHiddenRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = PhotoFeedbackRepository(db)
            val changed = item(1)
            val hidden = item(2)
            val kept = item(3)
            repository.review(changed, PhotoReviewStatus.TRASH)
            repository.review(hidden, PhotoReviewStatus.TRASH)
            repository.review(kept, PhotoReviewStatus.KEPT)
            repository.saveAnalysis(listOf(PhotoAnalysisEntity.from(changed, PhotoQuality(0f, 0f, 0f, 0f))))
            val updated = changed.copy(generationModified = 42L)
            assertEquals(changed.feedbackKey(), updated.feedbackKey())
            val visible = repository.reconcileReviews(listOf(updated, kept))
            assertEquals(setOf(kept.id), visible.keys)
            assertNull(db.photoAnalysisDao().getById(changed.id))
            assertNull(db.photoFeedbackDao().getByKey(changed.feedbackKey()))
            assertEquals(FeedbackDecision.TRASH, db.photoFeedbackDao().getByKey(hidden.feedbackKey())?.decision)
            val all = repository.reconcileReviews(listOf(changed, hidden, kept))
            assertEquals(setOf(hidden.id, kept.id), all.keys)
            assertEquals(hidden.reviewKey(), all.getValue(hidden.id).photoKey)
            assertEquals(PhotoReviewStatus.TRASH, all.getValue(hidden.id).status)
        } finally {
            db.close()
        }
    }

    @Test fun migratedKeepDecisionIsBoundToCurrentGenerationOnlyAfterRevisionMatches() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = PhotoFeedbackRepository(db)
            val kept = item(1)
            val changed = item(2)
            for (photo in listOf(kept, changed)) {
                db.photoReviewDao().upsert(PhotoReviewEntity(photo.id, PhotoReviewStatus.KEPT, 123, photo.feedbackKey()))
            }
            val valid = repository.reconcileReviews(listOf(kept, changed.copy(size = 5678)))
            assertEquals(setOf(kept.id), valid.keys)
            assertEquals(kept.reviewKey(), db.photoReviewDao().getAll().single().photoKey)
            assertTrue(repository.reconcileReviews(listOf(kept.copy(generationModified = 42L))).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test fun largeBasketUpdatesEveryBatchAcrossRestoreTrashAndDelete() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = PhotoFeedbackRepository(db)
            val photos = (1L..3003L).map(::item)
            db.withTransaction {
                photos.forEach { photo ->
                    db.photoReviewDao().upsert(PhotoReviewEntity(photo.id, PhotoReviewStatus.TRASH, 123, photo.reviewKey()))
                    db.photoFeedbackDao().upsert(PhotoFeedbackEntity(photo.feedbackKey(), photo.id,
                        FeedbackDecision.TRASH, null, null, null, 123))
                }
                db.photoAnalysisDao().upsertAll(photos.map { PhotoAnalysisEntity.from(it, PhotoQuality(0f, 0f, 0f, 0f)) })
            }
            val (restored, trashed, deleted) = photos.chunked(1001)
            repository.restore(restored.map { it.id })
            repository.systemTrashed(trashed)
            repository.deleted(deleted)
            assertTrue(db.photoReviewDao().getAll().isEmpty())
            assertEquals(restored.map { it.id }.toSet(), db.photoAnalysisDao().getAll().map { it.mediaStoreId }.toSet())
            val feedback = db.photoFeedbackDao().observeAll().first().associate { it.mediaStoreId to it.decision }
            assertEquals(2002, feedback.size)
            assertTrue(trashed.all { feedback[it.id] == FeedbackDecision.SYSTEM_TRASH })
            assertTrue(deleted.all { feedback[it.id] == FeedbackDecision.DELETED })
        } finally {
            db.close()
        }
    }

    @Test fun trashTimeSurvivesForgettingFeedbackAndChangesWhenAddedAgain() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = PhotoFeedbackRepository(db)
            val photo = item(1)
            repository.review(photo, PhotoReviewStatus.TRASH, 1_000)
            db.photoFeedbackDao().deleteAll()
            assertEquals(1_000L, db.photoReviewDao().getAll().single().reviewedAt)

            repository.restore(listOf(photo.id))
            assertTrue(db.photoReviewDao().getAll().isEmpty())
            repository.review(photo, PhotoReviewStatus.TRASH, 2_000)
            assertEquals(2_000L, db.photoReviewDao().getAll().single().reviewedAt)
        } finally {
            db.close()
        }
    }
}
