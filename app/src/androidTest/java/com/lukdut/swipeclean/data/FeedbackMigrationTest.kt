package com.lukdut.swipeclean.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lukdut.swipeclean.data.db.AppDatabase
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedbackMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun upgradeResetsUnversionedTrashAndRecoversOnlyUnambiguousKeepDecisions() {
        val name = "review-revision-migration-test"
        helper.createDatabase(name, 4).apply {
            execSQL("""INSERT INTO photo_review VALUES
                (1, 'TRASH', 100), (2, 'KEPT', 200), (3, 'KEPT', 300),
                (4, 'TRASH', 400), (5, 'KEPT', 500)""")
            execSQL("""INSERT INTO photo_feedback VALUES
                ('pending', 1, 'TRASH', NULL, NULL, NULL, 100),
                ('matching', 2, 'KEPT', NULL, NULL, NULL, 200),
                ('older', 3, 'KEPT', NULL, NULL, NULL, 299),
                ('ambiguous1', 5, 'KEPT', NULL, NULL, NULL, 500),
                ('ambiguous2', 5, 'KEPT', NULL, NULL, NULL, 500),
                ('confirmed', 6, 'DELETED', NULL, NULL, NULL, 600),
                ('trashed', 7, 'SYSTEM_TRASH', NULL, NULL, NULL, 700)""")
            close()
        }
        helper.runMigrationsAndValidate(name, 5, true, AppDatabase.MIGRATION_4_5).use { db ->
            db.query("SELECT mediaStoreId, status, reviewedAt, photoKey FROM photo_review").use {
                assertTrue(it.moveToFirst())
                assertEquals(2L, it.getLong(0))
                assertEquals("KEPT", it.getString(1))
                assertEquals(200L, it.getLong(2))
                assertEquals("matching", it.getString(3))
                assertFalse(it.moveToNext())
            }
            db.query("SELECT photoKey FROM photo_feedback ORDER BY mediaStoreId, photoKey").use {
                val remaining = buildList { while (it.moveToNext()) add(it.getString(0)) }
                assertEquals(listOf("matching", "older", "ambiguous1", "ambiguous2", "confirmed", "trashed"), remaining)
            }
        }
    }

    @Test fun upgradeRecoversReviewTimesAndPreservesPhotosWithoutFeedback() {
        helper.createDatabase("trash-order-migration-test", 3).apply {
            execSQL("INSERT INTO photo_review VALUES (1, 'TRASH'), (2, 'TRASH'), (3, 'KEPT')")
            execSQL("""INSERT INTO photo_feedback VALUES
                ('first', 1, 'TRASH', NULL, NULL, NULL, 100),
                ('second', 1, 'TRASH', NULL, NULL, NULL, 200),
                ('obsolete', 1, 'KEPT', NULL, NULL, NULL, 300),
                ('kept', 3, 'KEPT', NULL, NULL, NULL, 400)""")
            close()
        }
        helper.runMigrationsAndValidate("trash-order-migration-test", 4, true, AppDatabase.MIGRATION_3_4).use { db ->
            db.query("SELECT mediaStoreId, status, reviewedAt FROM photo_review ORDER BY mediaStoreId").use {
                assertTrue(it.moveToNext())
                assertEquals(1L, it.getLong(0))
                assertEquals("TRASH", it.getString(1))
                assertEquals(200L, it.getLong(2))
                assertTrue(it.moveToNext())
                assertEquals(2L, it.getLong(0))
                assertEquals("TRASH", it.getString(1))
                assertEquals(0L, it.getLong(2))
                assertTrue(it.moveToNext())
                assertEquals(3L, it.getLong(0))
                assertEquals("KEPT", it.getString(1))
                assertEquals(400L, it.getLong(2))
                assertFalse(it.moveToNext())
            }
        }
    }

    @Test fun upgradePreservesQualityAndCreatesPendingFeedbackForExistingDecisions() {
        helper.createDatabase("feedback-migration-test", 2).apply {
            execSQL("INSERT INTO photo_review VALUES (1, 'KEPT')")
            execSQL("INSERT INTO photo_analysis VALUES (1, 'content://media/1', 100, 200, 1234, 1, 0.2, 0.0, 0.0, 0.0)")
            close()
        }
        helper.runMigrationsAndValidate("feedback-migration-test", 3, true, AppDatabase.MIGRATION_2_3).use { db ->
            db.query("SELECT blur, embedding, embeddingVersion FROM photo_analysis").use {
                assertTrue(it.moveToFirst())
                assertEquals(0.2f, it.getFloat(0), 0.001f)
                assertTrue(it.isNull(1))
                assertTrue(it.isNull(2))
            }
            db.query("SELECT photoKey, decision, ageDays FROM photo_feedback").use {
                assertTrue(it.moveToFirst())
                assertEquals("1:content://media/1:100:200:1234", it.getString(0))
                assertEquals("KEPT", it.getString(1))
                assertTrue(it.isNull(2))
            }
        }
    }
}
