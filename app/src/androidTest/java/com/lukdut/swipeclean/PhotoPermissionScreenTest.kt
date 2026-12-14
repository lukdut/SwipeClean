package com.lukdut.swipeclean

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lukdut.swipeclean.ui.SwipeScreen
import com.lukdut.swipeclean.ui.theme.SwipeCleanTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoPermissionScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun noAccessAllowsExplicitRequestAndOpeningSettings() {
        var requests = 0
        var settings = 0
        compose.setContent {
            SwipeCleanTheme {
                PhotoPermissionScreen(onRequest = { requests++ }, onOpenSettings = { settings++ })
            }
        }
        compose.runOnIdle { assertEquals(0, requests) }
        compose.onNodeWithText("Предоставить доступ").performScrollTo().performClick()
        compose.onNodeWithText("Открыть настройки приложения").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, requests)
            assertEquals(1, settings)
        }
    }

    @Test fun partialAccessAllowsReselectionEvenWithAnEmptyQueue() {
        val partial = mutableStateOf(true)
        var requests = 0
        compose.setContent {
            SwipeCleanTheme {
                SwipeScreen(
                    viewModel = viewModel(),
                    onOpenTrash = {},
                    onOpenSettings = {},
                    onOpenAnalysis = {},
                    onReselectPhotos = if (partial.value) ({ requests++ }) else null
                )
            }
        }
        compose.onNodeWithText("Доступны только выбранные фото").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, requests) }
        compose.onNodeWithText("Изменить выбор").performClick()
        compose.runOnIdle {
            assertEquals(1, requests)
            partial.value = false
        }
        compose.onNodeWithText("Изменить выбор").assertDoesNotExist()
    }
}
