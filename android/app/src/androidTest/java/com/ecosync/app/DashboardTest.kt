package com.ecosync.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.io.File

class DashboardTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    // Capture only the app surface when explicitly requested during visual review.
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("preview") != "true") return
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        File(ui.activity.cacheDir, "review-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test
    fun homeAndSettingsNavigation() {
        ui.onNodeWithText("Home").assertIsSelected()
        ui.waitUntil(12_000) {
            ui.onAllNodesWithText("Mac controls").fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText("Connect your Mac").fetchSemanticsNodes().isNotEmpty()
        }
        capture("home")
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Permissions").assertIsDisplayed()
        capture("settings")
        ui.onNodeWithText("Home").performClick().assertIsSelected()
    }
}
