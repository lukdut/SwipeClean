package com.lukdut.swipeclean.ui

import android.Manifest
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.lukdut.swipeclean.analysis.AnalysisCoordinator
import com.lukdut.swipeclean.data.DeletionMode
import com.lukdut.swipeclean.data.FeedbackDecision
import com.lukdut.swipeclean.data.MediaPhoto
import com.lukdut.swipeclean.data.PhotoSettings
import com.lukdut.swipeclean.data.SettingsRepository
import com.lukdut.swipeclean.data.db.AppDatabase
import com.lukdut.swipeclean.data.db.PhotoReviewStatus
import com.lukdut.swipeclean.data.feedbackKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class DeletionFlowTest {
    @Test
    fun firstUseAndCancellationPreserveThePhotoAndPendingReview() = Fixture().use { fixture ->
        val viewModel = fixture.viewModel
        assertEquals(DeletionMode.SYSTEM_TRASH, viewModel.settings.value.deletionMode)
        assertFalse(viewModel.settings.value.deletionModeConfirmed)

        fixture.onMain { viewModel.requestDelete(fixture.resolver) }
        assertTrue(viewModel.deletionModePrompt.value)
        assertFalse(viewModel.deletePreparation.value.running)
        assertNull(viewModel.pendingDeleteSender.value)
        fixture.assertStillPending()

        fixture.onMain { viewModel.dismissDeletionModePrompt() }
        assertFalse(viewModel.deletionModePrompt.value)
        assertFalse(SettingsRepository(fixture.preferences).load().deletionModeConfirmed)
        fixture.assertStillPending()

        fixture.onMain {
            viewModel.requestDelete(fixture.resolver)
            viewModel.confirmDeletionMode(DeletionMode.SYSTEM_TRASH, fixture.resolver)
        }
        fixture.awaitRequest()
        assertFalse(viewModel.deletionModePrompt.value)
        assertTrue(SettingsRepository(fixture.preferences).load().deletionModeConfirmed)
        // This is the same callback used when Android's confirmation is cancelled.
        fixture.onMain { viewModel.clearDeleteRequest() }
        fixture.assertStillPending()

        fixture.reopen()
        assertTrue(fixture.viewModel.settings.value.deletionModeConfirmed)
        assertEquals(DeletionMode.SYSTEM_TRASH, fixture.viewModel.settings.value.deletionMode)
        fixture.onMain { fixture.viewModel.requestDelete(fixture.resolver) }
        fixture.awaitRequest()
        assertFalse(fixture.viewModel.deletionModePrompt.value)
        fixture.onMain { fixture.viewModel.clearDeleteRequest() }
        fixture.assertStillPending()
    }

    @Test
    fun systemTrashRetainsTheFileAndExternalRestoreReturnsItToReview() = Fixture().use { fixture ->
        val viewModel = fixture.viewModel
        fixture.onMain {
            viewModel.requestDelete(fixture.resolver)
            viewModel.confirmDeletionMode(DeletionMode.SYSTEM_TRASH, fixture.resolver)
        }
        fixture.acceptSystemRequest { fixture.trashedState() == 1 }
        fixture.onMain { viewModel.onDeleteCompleted() }
        await {
            fixture.feedbackDecision() == FeedbackDecision.SYSTEM_TRASH &&
                viewModel.markedPhotos.value.none { it.id == fixture.photo.id }
        }
        assertEquals(1, fixture.trashedState())
        assertTrue(runBlocking {
            fixture.db.photoReviewDao().getAll().none { it.mediaStoreId == fixture.photo.id }
        })
        assertNull(runBlocking { fixture.db.photoAnalysisDao().getById(fixture.photo.id) })

        // The fixture belongs to this app, so it can emulate a restore performed by a gallery.
        assertEquals(1, fixture.resolver.update(fixture.uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) },
            Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }))
        fixture.onMain { viewModel.loadPhotos() }
        await {
            !viewModel.isLoading.value && fixture.feedbackDecision() == null &&
                viewModel.currentPhoto.value?.id == fixture.photo.id
        }
        assertEquals(0, fixture.trashedState())
    }

    @Test
    fun lostSystemCallbackCanBeRecovered() = Fixture().use { fixture ->
        fixture.onMain {
            fixture.viewModel.requestDelete(fixture.resolver)
            fixture.viewModel.confirmDeletionMode(DeletionMode.SYSTEM_TRASH, fixture.resolver)
        }
        fixture.acceptSystemRequest { fixture.trashedState() == 1 }
        // Simulate losing the process after Android moved the photo but before its result was
        // handled. The database still has the provisional review, and the old callback never runs.
        assertEquals(FeedbackDecision.TRASH, fixture.feedbackDecision())
        fixture.reopen(expectMarked = false)
        await { fixture.feedbackDecision() == FeedbackDecision.SYSTEM_TRASH }
        assertTrue(fixture.viewModel.markedPhotos.value.none { it.id == fixture.photo.id })
        assertTrue(runBlocking {
            fixture.db.photoReviewDao().getAll().none { it.mediaStoreId == fixture.photo.id }
        })
        assertEquals(1, fixture.trashedState())

        assertEquals(1, fixture.resolver.update(fixture.uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) },
            Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }))
        fixture.onMain { fixture.viewModel.loadPhotos() }
        await {
            !fixture.viewModel.isLoading.value && fixture.feedbackDecision() == null &&
                fixture.viewModel.currentPhoto.value?.id == fixture.photo.id
        }
        assertEquals(0, fixture.trashedState())
    }

    @Test
    fun explicitPermanentModeDeletesOnlyTheGeneratedFixture() = Fixture().use { fixture ->
        fixture.onMain {
            fixture.viewModel.setDeletionMode(DeletionMode.PERMANENT)
            fixture.viewModel.requestDelete(fixture.resolver)
        }
        assertFalse(fixture.viewModel.deletionModePrompt.value)
        fixture.acceptSystemRequest { fixture.trashedState() == null }
        fixture.onMain { fixture.viewModel.onDeleteCompleted() }
        await { fixture.feedbackDecision() == FeedbackDecision.DELETED }
        assertNull(fixture.trashedState())
        assertEquals(DeletionMode.PERMANENT, SettingsRepository(fixture.preferences).load().deletionMode)
    }

    @Test
    fun editedPhotoIsReturnedToReviewAfterReopening() = Fixture().use { fixture ->
        fixture.replaceContents()
        fixture.reopen(expectMarked = false)
        fixture.assertEditBackInQueue()
    }

    @Test
    fun reloadDoesNotReapplyAnInMemoryMarkToAnEdit() = Fixture().use { fixture ->
        fixture.replaceContents()
        fixture.onMain { fixture.viewModel.loadPhotos() }
        fixture.assertEditBackInQueue()
        fixture.reopen(expectMarked = false)
        fixture.assertEditBackInQueue()
    }

    @Test
    fun changedPhotoBlocksSystemTrashUntilReviewedAgain() =
        verifyEditBeforeRequest(DeletionMode.SYSTEM_TRASH)

    @Test
    fun changedPhotoBlocksPermanentDeletionUntilReviewedAgain() =
        verifyEditBeforeRequest(DeletionMode.PERMANENT)

    @Test
    fun aDelayedDialogCannotTargetAnEditMadeAfterPreparation() = Fixture().use { fixture ->
        val viewModel = fixture.viewModel
        fixture.onMain {
            viewModel.setDeletionMode(DeletionMode.PERMANENT)
            viewModel.requestDelete(fixture.resolver)
        }
        fixture.awaitRequest()
        val sender = checkNotNull(viewModel.pendingDeleteSender.value)
        fixture.replaceContents()
        runBlocking(Dispatchers.Main) { assertFalse(viewModel.claimDeleteRequest(sender)) }
        fixture.assertEditBackInQueue()
    }

    @Test
    fun batchesStayWithinAndroidLimitAndPreserveSelectionInBothModes() {
        val photos = (1L..4001L).map { id ->
            MediaPhoto(id, ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), "test", 0, 1)
        }
        for (mode in DeletionMode.entries) {
            val batches = generateSequence(DeleteBatch(mode, photos)) { it.next() }.toList()
            assertEquals(listOf(2000, 2000, 1), batches.map { it.photos.size })
            assertTrue(batches.all { it.mode == mode })
            assertEquals(photos, batches.flatMap { it.photos })
            assertNull(DeleteBatch(mode, photos.take(2000)).next())
        }
    }

    @Test
    fun cancellingSecondDialogPreservesOnlyUnconfirmedPhotosAcrossReopen() = Fixture().use { fixture ->
        val newer = fixture.markAnotherPhoto()
        val viewModel = fixture.viewModel
        fixture.onMain {
            viewModel.setDeletionMode(DeletionMode.SYSTEM_TRASH)
            // Exercise the real two-dialog flow with just two app-owned files.
            viewModel.requestDelete(fixture.resolver, batchSize = 1)
        }
        fixture.acceptSystemRequest { fixture.trashedState(newer.uri) == 1 }
        fixture.onMain {
            viewModel.onDeleteCompleted()
            // An Android 14+ permission refresh can overlap the commit of the first batch.
            viewModel.setAppVisible(true, partialAccess = true)
        }
        fixture.awaitRequest()
        fixture.onMain { viewModel.clearDeleteRequest() }
        await { !viewModel.isLoading.value && viewModel.markedPhotos.value == listOf(fixture.photo) }
        fixture.reopen()
        fixture.assertStillPending()
        assertEquals(1, fixture.trashedState(newer.uri))
        assertEquals(listOf(fixture.photo), fixture.viewModel.markedPhotos.value)
    }

    @Test
    fun oneEditedPhotoStopsTheWholeRequestAndLeavesOtherMarksIntact() = Fixture().use { fixture ->
        val unchanged = fixture.markAnotherPhoto()
        fixture.replaceContents()
        fixture.onMain {
            fixture.viewModel.setDeletionMode(DeletionMode.PERMANENT)
            // The edit belongs to the second batch. The first request must not launch.
            fixture.viewModel.requestDelete(fixture.resolver, batchSize = 1)
        }
        await { !fixture.viewModel.deletePreparation.value.running }
        assertNull(fixture.viewModel.pendingDeleteSender.value)
        assertFalse(fixture.viewModel.deletePreparation.value.error.isNullOrBlank())
        fixture.assertEditBackInQueue(remaining = listOf(unchanged))
        fixture.reopen(expectMarked = false)
        fixture.assertEditBackInQueue(remaining = listOf(unchanged))
    }

    private fun verifyEditBeforeRequest(mode: DeletionMode) = Fixture().use { fixture ->
        val viewModel = fixture.viewModel
        // Keep the old snapshot in memory, as when another app writes the file in the background.
        fixture.replaceContents()
        fixture.onMain {
            viewModel.setDeletionMode(mode)
            viewModel.requestDelete(fixture.resolver)
        }
        await { !viewModel.deletePreparation.value.running }
        assertNull(viewModel.pendingDeleteSender.value)
        assertFalse(viewModel.deletePreparation.value.error.isNullOrBlank())
        fixture.assertEditBackInQueue()

        val edited = checkNotNull(viewModel.currentPhoto.value)
        fixture.onMain { viewModel.markForDeletion() }
        await { viewModel.markedPhotos.value == listOf(edited) }
        fixture.onMain { viewModel.requestDelete(fixture.resolver) }
        fixture.awaitRequest()
        fixture.onMain { viewModel.clearDeleteRequest() }
        fixture.reopen()
        assertEquals(listOf(edited), fixture.viewModel.markedPhotos.value)
        assertEquals(0, fixture.trashedState())
    }

    @Test
    fun lossOfAccessHidesTheBasketButPreservesDecisionsForUnchangedPhotos() = Fixture().use { fixture ->
        val viewModel = fixture.viewModel
        fixture.onMain { viewModel.onAccessDenied() }
        await { viewModel.markedPhotos.value.isEmpty() && viewModel.markedCount.value == 0 }
        assertNull(viewModel.pendingDeleteSender.value)
        fixture.assertStillPending()

        fixture.onMain { viewModel.loadPhotos() }
        await { !viewModel.isLoading.value && viewModel.markedPhotos.value == listOf(fixture.photo) }
        fixture.assertStillPending()
    }

    private class Fixture : AutoCloseable {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val application = instrumentation.targetContext.applicationContext as Application
        val resolver = application.contentResolver
        val preferences = application.getSharedPreferences("photo_settings", Context.MODE_PRIVATE)
        val db = AppDatabase.getInstance(application)
        private val originalPreferences = preferences.all.toMap()
        private val originalTrashReviews = runBlocking {
            db.photoReviewDao().getAll().filter { it.status == PhotoReviewStatus.TRASH }
        }
        private val generated = mutableListOf<Uri>()
        private var store: ViewModelStore? = null
        val uri: Uri
        val photo: MediaPhoto
        lateinit var viewModel: AppViewModel

        init {
            instrumentation.uiAutomation.grantRuntimePermission(application.packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
                else Manifest.permission.READ_EXTERNAL_STORAGE)
            runBlocking {
                withContext(Dispatchers.Main) {
                    AnalysisCoordinator.pauseAndJoin()
                    AnalysisCoordinator.clearFinishedProgress()
                }
                // Preserve preexisting marks, and ensure no system request can include them.
                db.photoReviewDao().deleteAllByStatus(PhotoReviewStatus.TRASH)
            }
            SettingsRepository(preferences).save(PhotoSettings())
            uri = createPhoto()
            open()
            await { viewModel.currentPhoto.value != null }
            photo = checkNotNull(viewModel.currentPhoto.value)
            check(photo.id == ContentUris.parseId(uri)) { "Expected only the newly generated fixture" }
            onMain { viewModel.markForDeletion() }
            await { viewModel.markedPhotos.value.map { it.id } == listOf(photo.id) }
            assertStillPending()
        }

        private fun createPhoto(): Uri {
            val item = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "deletion-flow-${System.nanoTime()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SwipeCleanDeletionFlowTest")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            generated.add(item)
            writeBitmap(item, 8)
            return item
        }

        fun markAnotherPhoto(): MediaPhoto {
            val id = ContentUris.parseId(createPhoto())
            onMain { viewModel.loadPhotos() }
            await { !viewModel.isLoading.value && viewModel.currentPhoto.value?.id == id }
            val other = checkNotNull(viewModel.currentPhoto.value)
            onMain { viewModel.markForDeletion() }
            await { viewModel.markedPhotos.value.map { it.id }.toSet() == setOf(photo.id, id) }
            return other
        }

        private fun writeBitmap(item: Uri, side: Int) {
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            try {
                checkNotNull(resolver.openOutputStream(item, "wt")).use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            assertEquals(1, resolver.update(item, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
        }

        fun replaceContents() {
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }, null, null))
            writeBitmap(uri, 128)
            await {
                resolver.query(uri, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.SIZE),
                    null, null, null)?.use {
                    it.moveToFirst() && it.getLong(0) == photo.id && it.getLong(1) > photo.size
                } == true
            }
        }

        fun assertEditBackInQueue(remaining: List<MediaPhoto> = emptyList()) {
            await {
                !viewModel.isLoading.value && viewModel.markedPhotos.value == remaining &&
                    viewModel.currentPhoto.value?.let { it.id == photo.id && it.size > photo.size } == true
            }
            assertNull(viewModel.pendingDeleteSender.value)
            assertEquals(0, trashedState())
            assertNull(feedbackDecision())
            assertTrue(runBlocking {
                db.photoReviewDao().getAll().none { it.mediaStoreId == photo.id }
            })
        }

        fun onMain(action: () -> Unit) = instrumentation.runOnMainSync { action() }

        private fun open() {
            onMain {
                val newStore = ViewModelStore()
                store = newStore
                viewModel = ViewModelProvider(newStore,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(application))[AppViewModel::class.java]
                // No app Activity is visible, so automatic gallery analysis cannot start.
                viewModel.loadPhotos()
            }
            await { !viewModel.isLoading.value && !viewModel.modelState.value.initializing }
            assertNull(viewModel.loadError.value)
        }

        fun reopen(expectMarked: Boolean = true) {
            onMain { store?.clear(); store = null }
            open()
            await { viewModel.markedPhotos.value.any { it.id == photo.id } == expectMarked }
        }

        fun awaitRequest() = await {
            assertNull(viewModel.deletePreparation.value.error)
            viewModel.pendingDeleteSender.value != null && !viewModel.deletePreparation.value.running
        }

        fun acceptSystemRequest(completed: () -> Boolean) {
            awaitRequest()
            check(viewModel.markedPhotos.value.map { it.id }.toSet() == generated.map { ContentUris.parseId(it) }.toSet()) {
                "Refusing to launch a system request for anything except the generated fixture"
            }
            val sender = checkNotNull(viewModel.pendingDeleteSender.value)
            runBlocking(Dispatchers.Main) {
                assertTrue(viewModel.claimDeleteRequest(sender))
                assertFalse(viewModel.claimDeleteRequest(sender))
            }
            // ui-test-manifest already supplies this empty Activity in the debug APK. Android's
            // media confirmation requires a result caller, but no application screen is needed.
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.startIntentSenderForResult(checkNotNull(viewModel.pendingDeleteSender.value),
                        100, null, 0, 0, 0)
                }
                var accepted = false
                await {
                    if (completed()) true
                    else {
                        if (!accepted) {
                            val root = instrumentation.uiAutomation.rootInActiveWindow?.takeIf {
                                it.packageName?.toString()?.contains("providers.media") == true
                            }
                            val button = root?.let(::findAllowButton)
                            if (button != null) accepted = button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                        false
                    }
                }
            }
        }

        private fun findAllowButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            val id = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString().orEmpty()
            if (node.isClickable && node.isEnabled &&
                (id.endsWith(":id/button1") || id.endsWith(":id/allow_button") ||
                    text.lowercase() in setOf("allow", "move to trash", "move to bin", "delete", "разрешить",
                        "переместить в корзину", "удалить"))) return node
            repeat(node.childCount) { index ->
                node.getChild(index)?.let { child -> findAllowButton(child)?.let { return it } }
            }
            return null
        }

        fun trashedState(item: Uri = uri): Int? = resolver.query(item, arrayOf(MediaStore.MediaColumns.IS_TRASHED),
            Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }, null)
            ?.use { if (it.moveToFirst()) it.getInt(0) else null }

        fun feedbackDecision(): FeedbackDecision? = runBlocking {
            db.photoFeedbackDao().getByKey(photo.feedbackKey())?.decision
        }

        fun assertStillPending() {
            assertEquals(0, trashedState())
            await { feedbackDecision() == FeedbackDecision.TRASH }
            assertTrue(runBlocking {
                db.photoReviewDao().getAll().any {
                    it.mediaStoreId == photo.id && it.status == PhotoReviewStatus.TRASH
                }
            })
        }

        override fun close() {
            onMain { store?.clear(); store = null }
            runBlocking {
                for (item in generated) {
                    val id = ContentUris.parseId(item)
                    db.photoReviewDao().deleteById(id)
                    db.photoAnalysisDao().deleteByIds(listOf(id))
                    db.openHelper.writableDatabase.execSQL(
                        "DELETE FROM photo_feedback WHERE mediaStoreId = ?", arrayOf(id))
                }
                originalTrashReviews.forEach { db.photoReviewDao().upsert(it) }
            }
            // Only synthetic files created by this fixture are removed during cleanup.
            try {
                for (item in generated) {
                    if (trashedState(item) == null) continue
                    resolver.delete(item, Bundle().apply {
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    })
                }
            } finally {
                preferences.edit().apply {
                    clear()
                    originalPreferences.forEach { (key, value) ->
                        when (value) {
                            is String -> putString(key, value)
                            is Boolean -> putBoolean(key, value)
                            is Int -> putInt(key, value)
                            is Long -> putLong(key, value)
                            is Float -> putFloat(key, value)
                            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                        }
                    }
                }.commit()
            }
        }
    }

    companion object {
        private fun await(condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (!condition()) {
                check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for deletion flow" }
                SystemClock.sleep(25)
            }
        }
    }
}
