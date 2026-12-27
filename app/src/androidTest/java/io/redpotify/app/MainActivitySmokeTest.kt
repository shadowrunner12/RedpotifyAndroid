package io.redpotify.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesAndNavigatesBetweenTabsAndSettings() {
        composeRule.onNodeWithTag("tab_home").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_discover").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("tab_search").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("tab_library").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_settings").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
    }
}
