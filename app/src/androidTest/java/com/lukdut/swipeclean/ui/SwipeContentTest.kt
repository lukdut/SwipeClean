package com.lukdut.swipeclean.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Size
import com.lukdut.swipeclean.data.MediaPhoto
import com.lukdut.swipeclean.data.reviewKey
import com.lukdut.swipeclean.ui.theme.SwipeCleanTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwipeContentTest {
    @get:Rule
    val compose = createComposeRule()

    private val photos = mutableListOf<MediaPhoto>()
    private val reviewed = mutableListOf<Pair<Long, Boolean>>()

    @Before
    fun preparePhotos() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
        try {
            for (id in 1L..5L) {
                val file = File.createTempFile("swipe-", ".png", context.cacheDir)
                bitmap.eraseColor(Color.rgb(id.toInt() * 40, 100, 160))
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                val photo = MediaPhoto(id, Uri.fromFile(file), "Photo $id", 0L, file.length())
                photos += photo
                // Preload real images as SwipeScreen does, keeping I/O outside the timed gestures.
                val request = ImageRequest.Builder(context).data(photo.uri).size(Size.ORIGINAL)
                    .memoryCacheKey("swipe:${photo.reviewKey()}").build()
                check(context.imageLoader.execute(request) is SuccessResult)
            }
        } finally {
            bitmap.recycle()
        }
    }

    @After
    fun removePhotos() {
        photos.forEach { File(checkNotNull(it.uri.path)).delete() }
    }

    @Test
    fun pinchZoomsAndPansWithoutReviewing() {
        showPhotos()

        pinchPhoto(startRadius = 0.1f, endRadius = 0.25f)
        assertScale(id = 1, percent = 250)
        swipePhoto(id = 1, keep = true)
        swipePhoto(id = 1, keep = false)

        compose.runOnIdle {
            assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed)
        }
        assertScale(id = 1, percent = 250)
    }

    @Test
    fun zoomOutRestoresSwipeOnlyAfterAllFingersLift() {
        showPhotos()
        pinchPhoto(startRadius = 0.1f, endRadius = 0.25f)

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            down(0, Offset(width * 0.1f, centerY))
            down(1, Offset(width * 0.9f, centerY))
            updatePointerTo(0, Offset(width * 0.49f, centerY))
            updatePointerTo(1, Offset(width * 0.51f, centerY))
            move()
            up(1)
            moveTo(0, Offset(width * 0.95f, centerY))
            up(0)
        }
        nextFrame()
        assertScale(id = 1, percent = 100)
        compose.runOnIdle { assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed) }

        swipePhoto(id = 1, keep = true)
        compose.runOnIdle { assertEquals(listOf(1L to true), reviewed) }
    }

    @Test
    fun addingSecondFingerCancelsPendingReview() {
        showPhotos()

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            down(0, Offset(width * 0.1f, centerY))
            moveTo(0, Offset(width * 0.7f, centerY))
            down(1, Offset(width * 0.9f, centerY))
            updatePointerTo(0, Offset(width * 0.6f, centerY))
            updatePointerTo(1, Offset(width * 0.95f, centerY))
            move()
            up(1)
            moveTo(0, Offset(width * 0.95f, centerY))
            up(0)
        }
        compose.mainClock.advanceTimeBy(1_000)

        assertScale(id = 1, percent = 175)
        compose.runOnIdle {
            assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed)
        }
    }

    @Test
    fun twoFingerPanAtOriginalSizeDoesNotReviewPhoto() {
        showPhotos()

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            pinch(
                start0 = Offset(width * 0.1f, centerY),
                end0 = Offset(width * 0.6f, centerY),
                start1 = Offset(width * 0.3f, centerY),
                end1 = Offset(width * 0.8f, centerY),
                durationMillis = 96
            )
        }
        nextFrame()
        assertScale(id = 1, percent = 100)
        compose.runOnIdle {
            assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed)
        }
        swipePhoto(id = 1, keep = false)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
    }

    @Test
    fun zoomIsLimitedAndResetsForNextPhotoAndUndo() {
        showPhotos()
        pinchPhoto(startRadius = 0.02f, endRadius = 0.4f)
        assertScale(id = 1, percent = 500)

        compose.onNodeWithContentDescription("Оставить").performClick()
        nextFrame()
        assertScale(id = 2, percent = 100)
        compose.onNodeWithContentDescription("Отменить последнее действие").performClick()
        nextFrame()
        assertScale(id = 1, percent = 100)

        awaitReviewActions()
        swipePhoto(id = 1, keep = false)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
    }

    @Test
    fun onlySingleFingerTapResetsZoomAndRestoresSwipe() {
        showPhotos()
        pinchPhoto(startRadius = 0.1f, endRadius = 0.25f)
        swipePhoto(id = 1, keep = true)
        assertScale(id = 1, percent = 250)

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            down(0, Offset(width * 0.4f, centerY))
            down(1, Offset(width * 0.6f, centerY))
            up(1)
            up(0)
        }
        nextFrame()
        assertScale(id = 1, percent = 250)
        compose.onNodeWithContentDescription("Photo 1").performTouchInput { click() }
        nextFrame()
        assertScale(id = 1, percent = 100)
        compose.runOnIdle { assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed) }

        swipePhoto(id = 1, keep = true)
        compose.runOnIdle { assertEquals(listOf(1L to true), reviewed) }
    }

    @Test
    fun resetTapToleratesSmallFingerMovement() {
        showPhotos()
        pinchPhoto(startRadius = 0.1f, endRadius = 0.25f)

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            down(center)
            moveBy(Offset(1f, 1f))
            up()
        }
        nextFrame()
        assertScale(id = 1, percent = 100)

        swipePhoto(id = 1, keep = false)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
    }

    @Test
    fun tapAtOriginalScaleKeepsPhotoAndAllowsSwipe() {
        showPhotos()

        compose.onNodeWithContentDescription("Photo 1").performTouchInput { click() }
        nextFrame()
        assertScale(id = 1, percent = 100)
        compose.runOnIdle { assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed) }

        swipePhoto(id = 1, keep = false)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
    }

    @Test
    fun cancelledSwipeDoesNotReviewPhoto() {
        showPhotos()

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            down(Offset(width * 0.1f, centerY))
            moveTo(Offset(width * 0.9f, centerY))
            cancel()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed) }

        swipePhoto(id = 1, keep = true)
        compose.runOnIdle { assertEquals(listOf(1L to true), reviewed) }
    }

    @Test
    fun consecutiveSwipesAdvanceBeforeExitAnimationsFinish() {
        showPhotos()

        swipePhoto(id = 1, keep = true)
        compose.runOnIdle { assertEquals(listOf(1L to true), reviewed) }

        awaitReviewActions()
        swipePhoto(id = 2, keep = false)
        compose.runOnIdle {
            assertEquals(listOf(1L to true, 2L to false), reviewed)
        }
        compose.onNodeWithText("3 / 5").assertExists()

        // Finishing either old animation must not review another photo.
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(listOf(1L to true, 2L to false), reviewed)
        }
    }

    @Test
    fun consecutiveButtonActionsAdvanceBeforeExitAnimationsFinish() {
        showPhotos()

        compose.onNodeWithContentDescription("Оставить").performClick()
        nextFrame()
        // The preloaded photo is drawn underneath the outgoing card.
        compose.onNodeWithContentDescription("Photo 2").assertExists()
        compose.onNodeWithContentDescription("Удалить").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(1L to true), reviewed) }
        awaitReviewActions()
        compose.onNodeWithContentDescription("Удалить").performClick()
        nextFrame()

        compose.runOnIdle {
            assertEquals(listOf(1L to true, 2L to false), reviewed)
        }
        compose.onNodeWithText("3 / 5").assertExists()
    }

    @Test
    fun newSwipeInterruptsReturnAnimation() {
        showPhotos()

        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            swipe(center, center + Offset(width * 0.2f, height * 0.1f), durationMillis = 48)
        }
        nextFrame()
        compose.runOnIdle { assertEquals(emptyList<Pair<Long, Boolean>>(), reviewed) }

        swipePhoto(id = 1, keep = false)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
    }

    @Test
    fun samePhotoCanOnlyBeReviewedOnce() {
        showPhotos(advancePhoto = false)

        compose.onNodeWithContentDescription("Оставить").performClick()
        compose.onNodeWithContentDescription("Удалить").performClick()
        compose.mainClock.advanceTimeBy(1_000)

        compose.runOnIdle { assertEquals(listOf(1L to true), reviewed) }
    }

    @Test
    fun undoReturnsDismissedPhotoBeforeItsAnimationFinishesAndAllowsChangingDecision() {
        showPhotos()
        compose.onNodeWithContentDescription("Отменить последнее действие").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Оставить").performClick()
        nextFrame()
        compose.onNodeWithContentDescription("Отменить последнее действие").performClick()
        nextFrame()
        compose.onNodeWithText("1 / 5").assertExists()
        compose.onNodeWithContentDescription("Отменить последнее действие").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Photo 1").assertExists()
        awaitReviewActions()
        compose.onNodeWithContentDescription("Удалить").performClick()
        nextFrame()
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(listOf(1L to false), reviewed) }
        compose.onNodeWithText("2 / 5").assertExists()
    }

    private fun showPhotos(advancePhoto: Boolean = true) {
        compose.setContent {
            var index by remember { mutableIntStateOf(0) }
            var canUndo by remember { mutableStateOf(false) }
            fun review(keep: Boolean) {
                reviewed += photos[index].id to keep
                canUndo = true
                if (advancePhoto) index++
            }

            SwipeCleanTheme {
                SwipeContent(
                    currentPhoto = photos[index],
                    upcomingPhotos = photos.drop(index + 1).take(3),
                    progress = index to photos.size,
                    onDelete = { review(false) },
                    onKeep = { review(true) },
                    canUndo = canUndo,
                    onUndo = {
                        reviewed.removeAt(reviewed.lastIndex)
                        index--
                        canUndo = reviewed.isNotEmpty()
                    }
                )
            }
        }
        awaitReviewActions()
        compose.mainClock.autoAdvance = false
    }

    private fun awaitReviewActions() {
        val start = compose.mainClock.currentTime
        val buttons = (hasContentDescription("Удалить") or hasContentDescription("Оставить")) and isEnabled()
        compose.waitUntil(timeoutMillis = 5_000) {
            val ready = compose.onAllNodes(buttons).fetchSemanticsNodes().size == 2
            if (!ready && !compose.mainClock.autoAdvance) compose.mainClock.advanceTimeByFrame()
            ready
        }
        if (!compose.mainClock.autoAdvance) {
            // Leave time for the second gesture and undo before the 280 ms exit animation ends.
            assertTrue("Preloaded photo took too long to become actionable", compose.mainClock.currentTime - start < 128)
        }
    }

    private fun swipePhoto(id: Long, keep: Boolean) {
        compose.onNodeWithContentDescription("Photo $id").performTouchInput {
            val startX = if (keep) width * 0.1f else width * 0.9f
            val endX = if (keep) width * 0.9f else width * 0.1f
            swipe(Offset(startX, centerY), Offset(endX, centerY), durationMillis = 48)
        }
        nextFrame()
    }

    private fun pinchPhoto(startRadius: Float, endRadius: Float) {
        compose.onNodeWithContentDescription("Photo 1").performTouchInput {
            pinch(
                start0 = center - Offset(width * startRadius, 0f),
                end0 = center - Offset(width * endRadius, 0f),
                start1 = center + Offset(width * startRadius, 0f),
                end1 = center + Offset(width * endRadius, 0f),
                durationMillis = 96
            )
        }
        nextFrame()
    }

    private fun assertScale(id: Long, percent: Int) {
        compose.onNodeWithContentDescription("Photo $id").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Масштаб: $percent%")
        )
    }

    private fun nextFrame() {
        // Recompose and start animations, without waiting for their 280 ms duration.
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }
}
