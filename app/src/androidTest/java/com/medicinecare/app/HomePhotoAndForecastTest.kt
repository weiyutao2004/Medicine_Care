package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class HomePhotoAndForecastTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun homePhotosCanBeLockedWithoutLockingDetailsAndStockShowsARunoutDate() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        val now = LocalDateTime.now().withSecond(0).withNano(0)
        val photo = Attachment(name = "主页测试原图", kind = AttachmentKind.PHOTO)
        val medicine = Medicine(name = "主页测试药", unit = "片", stock = BigDecimal("2"), attachments = listOf(photo),
            plan = Plan(dose = BigDecimal.ONE, times = listOf(now.toLocalTime()), start = now.toLocalDate()))
        val thumbnails = compose.onAllNodesWithContentDescription("${medicine.name}照片")
        try {
            runBlocking { store.update { CareState(medicines = listOf(medicine), remindersEnabled = false) } }
            compose.waitUntil(15_000) { thumbnails.fetchSemanticsNodes().isNotEmpty() }
            thumbnails.onFirst().assert(hasClickAction()).performTouchInput { click() }
            compose.onNodeWithTag("photo-viewer").assertIsDisplayed()
            compose.onNodeWithContentDescription("返回记录").performTouchInput { click() }

            tab("INVENTORY")
            compose.onNodeWithText("可吃 2 天").performScrollTo().assertIsDisplayed()
            val tomorrow = now.toLocalDate().plusDays(1)
            val cutoff = tomorrow.plusDays(1)
            val date = (if (cutoff.year == now.year) "" else "${cutoff.year}年") + cutoff.format(dateLabel)
            val starts = (if (tomorrow.year == now.year) "" else "${tomorrow.year}年") + tomorrow.format(dateLabel)
            compose.onNodeWithText("${date}预计用完").performScrollTo().assertIsDisplayed()
            runBlocking {
                store.update { current ->
                    val dose = current.tasksOn(now.toLocalDate()).single()
                    current.take(dose, dose.amount, now, now)
                }
            }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("可吃 1 天").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("可吃 1 天").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("${date}预计用完").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("从 $starts 起算").performScrollTo().assertIsDisplayed()

            tab("SETTINGS")
            tap("管理员入口")
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("135790")
            compose.onAllNodes(hasSetTextAction())[1].performTextInput("135790")
            tap("设置并进入")
            compose.waitUntil(45_000) { compose.onAllNodesWithText("应用设置").fetchSemanticsNodes().isNotEmpty() }
            tap("应用设置")
            compose.onNodeWithText("防误触模式").performScrollTo().performTouchInput { click() }
            compose.waitUntil(15_000) { store.state.value?.homePhotoTouchLocked == true }

            tab("TODAY")
            compose.waitUntil(15_000) { thumbnails.fetchSemanticsNodes().isNotEmpty() }
            thumbnails.onFirst().assert(!hasClickAction()).performTouchInput { click() }
            compose.onNodeWithTag("photo-viewer").assertDoesNotExist()
            compose.onNodeWithText("查看药品").performScrollTo().performTouchInput { click() }
            compose.onNode(hasText(medicine.name) and hasClickAction() and hasAnyAncestor(isDialog()))
                .performTouchInput { click() }
            compose.onNodeWithText("查看照片 · ${photo.name}").performScrollTo().performTouchInput { click() }
            compose.onNodeWithTag("photo-viewer").assertIsDisplayed()
        } finally {
            runBlocking { store.update { original } }
            prefs.edit().clear().apply()
        }
    }

    private fun tap(label: String) {
        compose.onNodeWithText(label).performTouchInput { click() }
    }

    private fun tab(id: String) {
        compose.onNodeWithTag("tab-$id").performTouchInput { click() }
    }
}
