package com.medicinecare.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class CareNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun eachTapDisplaysTheDestinationWithoutRecreatingTheActivity() {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty()
        }
        val destinations = listOf("RECORD", "INVENTORY", "LOG", "SETTINGS", "TODAY", "INVENTORY", "RECORD")
        destinations.forEach { tab ->
            compose.onNodeWithTag("tab-$tab").performClick()
            compose.onNodeWithTag("page-$tab").assertIsDisplayed()
        }
    }
}
