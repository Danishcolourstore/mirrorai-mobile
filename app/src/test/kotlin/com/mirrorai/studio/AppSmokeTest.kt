package com.mirrorai.studio

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mirrorai.studio.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Starts the real app on a simulated phone and walks the first screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensOnSignIn() {
        compose.onNodeWithText("Every frame", substring = true).assertIsDisplayed()
        compose.onNodeWithText("SIGN IN").assertExists()
    }

    @Test
    fun cameraTestModeShowsFtpSettingsAndFrames() {
        compose.onNodeWithText("TEST CAMERA ONLY").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("CAMERA TEST").assertIsDisplayed()
        compose.onNodeWithText("ENTER THESE IN YOUR CAMERA", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("mirror").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("START RELAY").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("FRAMES").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Frames").assertIsDisplayed()
    }

    @Test
    fun settingsOpensFromSignIn() {
        compose.onNodeWithText("SERVER").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithText("MIRRORAI SERVER").assertIsDisplayed()
    }
}
