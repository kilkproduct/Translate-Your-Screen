package com.translatescreen

import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivationUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun startIsUnavailableUntilTheSelectedOfflinePackIsInstalled() {
        compose.onNodeWithText("Language pair").assertExists()
        compose.onNodeWithText("Start translation").assertIsNotEnabled()
        compose.onNodeWithText("pack is not installed.", substring = true).assertExists()
    }
}
