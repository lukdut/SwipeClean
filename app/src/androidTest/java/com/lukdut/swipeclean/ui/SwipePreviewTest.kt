package com.lukdut.swipeclean.ui

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.SuccessResult
import coil.size.Size
import com.lukdut.swipeclean.data.MediaPhoto
import com.lukdut.swipeclean.data.PhotoQueue
import com.lukdut.swipeclean.ui.theme.SwipeCleanTheme
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwipePreviewTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val photos = (1L..6L).map { MediaPhoto(it, Uri.parse("content://test/$it"), "Фото $it", 1, 100) }
    private var queue by mutableStateOf(PhotoQueue(photos))
    private val decisions = mutableListOf<Long>()
    private val requests = CopyOnWriteArrayList<Pair<Uri, Size>>()
    private lateinit var loader: ImageLoader

    // No disk or memory cache: duplicate requests, even for an already decoded card, are observable.
    private fun show(prepare: suspend (Uri) -> Boolean) {
        loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                val uri = chain.request.data as Uri
                requests += uri to chain.size
                if (!prepare(uri)) ErrorResult(null, chain.request, IOException("Unreadable test photo"))
                else {
                    val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.BLACK)
                    SuccessResult(BitmapDrawable(context.resources, bitmap), chain.request, DataSource.MEMORY)
                }
            })
        }.build()
        compose.setContent {
            val current = checkNotNull(queue.current)
            val review = {
                decisions.add(current.id)
                queue = queue.advance()
            }
            SwipeCleanTheme {
                SwipeContent(
                    currentPhoto = current,
                    upcomingPhotos = queue.photos.drop(queue.index + 1).take(3),
                    progress = queue.index to queue.photos.size,
                    onDelete = review,
                    onKeep = review,
                    onDefer = { queue = queue.deferCurrent() },
                    imageLoader = loader
                )
            }
        }
    }

    @After fun close() {
        if (::loader.isInitialized) loader.shutdown()
    }

    private fun awaitReady() {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Удалить") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Оставить").assertIsEnabled()
    }

    private fun assertBlocked() {
        for (button in listOf("Оставить", "Удалить")) {
            compose.onNodeWithContentDescription(button).assertIsNotEnabled().performTouchInput { click() }
        }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onRoot().performTouchInput { swipeRight() }
        compose.runOnIdle { assertTrue(decisions.isEmpty()) }
    }

    @Test fun delayedPhotoIgnoresGesturesIncludingOneStartedBeforeItsFirstFrame() {
        val gate = CompletableDeferred<Unit>()
        show { uri ->
            if (uri == photos.first().uri) gate.await()
            true
        }
        compose.onNodeWithText("Загружаем фото…").assertIsDisplayed()
        assertBlocked()
        compose.onRoot().performTouchInput { down(Offset(width * 0.9f, centerY)) }
        gate.complete(Unit)
        awaitReady()
        compose.onRoot().performTouchInput { moveTo(Offset(width * 0.1f, centerY)); up() }
        compose.runOnIdle { assertTrue(decisions.isEmpty()) }
        // An actual black photo, once rendered, must still be reviewable.
        compose.onNodeWithContentDescription("Фото 1").performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(listOf(1L), decisions) }
    }

    @Test fun failureStaysBlockedUntilRetryRendersTheSamePhoto() {
        var fail = true
        show { uri -> uri != photos.first().uri || !fail }
        compose.onNodeWithText("Не удалось загрузить фото").assertIsDisplayed()
        assertBlocked()
        compose.runOnIdle { fail = false }
        compose.onNodeWithText("Повторить").performClick()
        awaitReady()
        compose.onNodeWithContentDescription("Оставить").performClick()
        compose.runOnIdle { assertEquals(listOf(1L), decisions) }
    }

    @Test fun deferringAFailedPhotoDoesNotKeepOrTrashIt() {
        show { it != photos.first().uri }
        compose.onNodeWithText("Отложить").performClick()
        awaitReady()
        compose.onNodeWithContentDescription("Фото 2").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(photos.first(), queue.photos.last())
            assertEquals(0, queue.index)
            assertTrue(decisions.isEmpty())
        }
    }

    @Test fun preloadStartsBeforeSwipeAndReusesBothInFlightAndReadyPhotos() {
        val second = CompletableDeferred<Unit>()
        show { uri ->
            if (uri == photos[1].uri) second.await()
            true
        }
        awaitReady()
        compose.waitUntil(5_000) { requests.size >= 4 }
        assertEquals(photos.take(4).map { it.uri }.toSet(), requests.map { it.first }.toSet())
        assertTrue(requests.all { it.second != Size.ORIGINAL })
        compose.onNodeWithContentDescription("Оставить").performClick()
        compose.onNodeWithText("Загружаем фото…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Удалить").assertIsNotEnabled()
        second.complete(Unit)
        awaitReady()
        compose.onNodeWithContentDescription("Удалить").performClick()
        awaitReady()
        compose.onNodeWithContentDescription("Фото 3").assertIsDisplayed()
        compose.waitUntil(5_000) { requests.size >= photos.size }
        compose.runOnIdle {
            assertEquals(listOf(1L, 2L), decisions)
            assertEquals(photos.map { it.uri }.sorted(), requests.map { it.first }.sorted())
        }
    }

    @Test fun revisionChangeAtTheSameUriBlocksReviewUntilNewPhotoRenders() {
        val updated = CompletableDeferred<Unit>()
        show { uri ->
            if (uri == photos.first().uri && requests.count { it.first == uri } > 1) updated.await()
            true
        }
        awaitReady()
        compose.runOnIdle {
            queue = PhotoQueue(listOf(photos.first().copy(generationModified = 2)) + photos.drop(1))
        }
        compose.onNodeWithText("Загружаем фото…").assertIsDisplayed()
        assertBlocked()
        updated.complete(Unit)
        awaitReady()
        assertEquals(2, requests.count { it.first == photos.first().uri })
    }
}
